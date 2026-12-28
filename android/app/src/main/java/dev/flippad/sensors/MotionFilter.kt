package dev.flippad.sensors

import android.view.Surface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin motion conditioning filter for gyroscope and tilt-steering input.
 *
 * Processing pipeline per axis:
 * 1. Sanitize non-finite values and subtract the calibrated zero-offset.
 * 2. Apply deadzone so small hand tremor does not drift the cursor or steering.
 * 3. Rescale remaining deflection smoothly to [0, 1].
 * 4. Apply exponential response curve (`mag^exponent`).
 * 5. Apply optional anti-deadzone offset so game engines with built-in deadzones respond immediately.
 * 6. Scale by sensitivity and clamp strictly to [-1f, 1f].
 */
data class MotionFilterConfig(
    val deadzone: Float = 0.04f,
    val antiDeadzone: Float = 0.0f,
    val exponent: Float = 1.35f,
    val sensitivity: Float = 1.0f,
    val maxInputRange: Float = 1.0f,
    val invertX: Boolean = false,
    val invertY: Boolean = false,
)

/** Coordinate frame used to project 3-axis gyroscope rate into 2D aim `(yaw, pitch)`. */
enum class GyroSpace(val label: String) {
    /** Gravity-projected yaw (drops pitch X bleed) + pure local pitch (`yawRelaxFactor = 1.41f`). */
    PLAYER("PLAYER"),
    /** Direct screen-aligned `(gyroY, gyroX)` — zero gravity error on handhelds. */
    LOCAL("LOCAL"),
    /** Full gravity-aligned world yaw + side-reduced pitch (`GamepadMotion.hpp` v10). */
    WORLD("WORLD"),
}

/** Angular-velocity smoothing mode for air-mouse and FPS gyro aiming. */
enum class GyroFilterMode(val label: String) {
    /** Derivative-free radial speed-adaptive filter (fixes 1€ velocity-domain mismatch). */
    ISOTROPIC_ADAPTIVE("ADAPTIVE"),
    /** Classic per-axis One-Euro filter (Casiez et al., CHI 2012). */
    ONE_EURO("1-EURO"),
    /** JoyShockMapper tiered smoothing: full box average < T/2, blend [T/2, T], raw >= T. */
    TIERED_JSM("TIERED"),
    /** Unfiltered calibrated angular velocity. */
    RAW("RAW"),
}

/** Directional snapping divisions for Flick Stick (`FlickStickHelper`). */
enum class FlickSnapMode(val divisions: Int) {
    NONE(0),
    SNAP_4(4),
    SNAP_8(8),
}

/** Steering-plane extraction strategy for tilt steering. */
enum class SteeringPlaneMode(val label: String) {
    /** Integrates `-omega_corr,z` and smoothly anchors to gravity `atan2(gx, -gy) - theta0` with flatness & pitch-rate gates. */
    GRAVITY_HYBRID("HYBRID"),
    /** Direct gravity projection `atan2(gx, -gy) - theta0` blended smoothly to twist near horizontal. */
    GRAVITY_WHEEL("WHEEL"),
    /** Body-frame quaternion swing-twist around screen-normal Z with continuous unwrap (bed/reclined safe). */
    FREE_AXIS_3D("3D FREE"),
}

/** Low-latency smoothing filter used for tilt steering angles. */
enum class TiltFilterMode(val label: String) {
    /** Gyro-velocity-driven 1st-order One-Euro filter with counter-steer / return-to-center boost. */
    GYRO_ONE_EURO("1€ GYRO"),
    /** Accela-inspired nonlinear deadzone/velocity spline smoothing (quiet straights, fast whips). */
    ACCELA("ACCELA"),
    /** Unfiltered calibrated steering angle. */
    RAW("RAW"),
}

/** Steering response curve applied after inner deadzone normalization. */
enum class SteeringCurveType(val label: String) {
    /** Power / gamma curve `u^exponent`. */
    POWER("POWER"),
    /** Blended power + cubic Hermite S-curve `(1 - mix)*u^exp + mix*(u^2*(3 - 2u))`. */
    S_CURVE("S-CURVE"),
    /** Pure linear `u` (direct 1:1 wheel feel). */
    LINEAR("LINEAR"),
}

/**
 * Discrete-time One-Euro Filter (Casiez, Roussel & Vogel, CHI 2012).
 * Uses low cutoff frequency during slow micro-movements to eliminate hand tremor,
 * and dynamically raises cutoff linearly with derivative magnitude so fast flicks and
 * counter-steering have near-zero latency.
 */
class OneEuroFilter(
    private val minCutoff: Float = 1.0f,
    private val beta: Float = 0.04f,
    private val dCutoff: Float = 1.0f,
) {
    private var xPrev = 0f
    private var dxPrev = 0f
    private var lastTimestampNs = 0L
    private var initialized = false

    fun filter(value: Float, timestampNs: Long): Float {
        if (!value.isFinite()) return xPrev
        if (!initialized) {
            xPrev = value
            dxPrev = 0f
            lastTimestampNs = timestampNs
            initialized = true
            return value
        }
        // Drop duplicate or backwards timestamps so derivative/cutoff never spikes
        if (timestampNs <= lastTimestampNs) return xPrev
        val dt = ((timestampNs - lastTimestampNs) * 1e-9f).coerceAtMost(0.2f)
        if (!dt.isFinite() || dt <= 0f) return xPrev
        lastTimestampNs = timestampNs

        val dx = (value - xPrev) / dt
        val aD = alpha(dCutoff, dt)
        val edx = aD * dx + (1f - aD) * dxPrev
        dxPrev = edx

        val cutoff = (minCutoff + beta * abs(edx)).coerceAtLeast(1e-3f)
        val a = alpha(cutoff, dt)
        val filtered = a * value + (1f - a) * xPrev
        xPrev = filtered
        return filtered
    }

    fun reset(initialValue: Float = 0f) {
        xPrev = initialValue
        dxPrev = 0f
        lastTimestampNs = 0L
        initialized = false
    }

    private fun alpha(cutoffHz: Float, dtSec: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoffHz.coerceAtLeast(1e-3f))
        return 1f / (1f + tau / dtSec)
    }
}

/**
 * Zero-allocation isotropic radial speed-adaptive filter for 2D angular velocity `(wx, wy)` in deg/s.
 *
 * Fixes two critical failure modes of applying classic per-axis 1€ directly to angular velocity:
 * 1. **Steady-tracking lag**: drives cutoff primarily from radial speed magnitude `||ω||₂` rather
 *    than only `dω/dt`, keeping a constant 40°/s strafe-track responsive (~14 ms instead of ~227 ms).
 * 2. **Anisotropy & tap-shock bypass**: shares a single scalar cutoff across X and Y and clamps the
 *    acceleration term `||dω/dt||₂ <= maxAccDegPerSec2` so diagonals never bow and tap impulses
 *    cannot blow cutoff wide open.
 */
class IsotropicSpeedFilter2D(
    @Volatile var minCutoff: Float = 1.0f,
    @Volatile var betaVel: Float = 0.25f,
    @Volatile var betaAccel: Float = 0.004f,
    @Volatile var dCutoff: Float = 1.5f,
    @Volatile var maxAccDegPerSec2: Float = 500f,
) {
    var outX: Float = 0f
        private set
    var outY: Float = 0f
        private set

    private var edx = 0f
    private var edy = 0f
    private var lastTimestampNs = 0L
    private var initialized = false

    fun filter(wx: Float, wy: Float, timestampNs: Long) {
        if (!wx.isFinite() || !wy.isFinite()) return
        if (!initialized) {
            outX = wx
            outY = wy
            edx = 0f
            edy = 0f
            lastTimestampNs = timestampNs
            initialized = true
            return
        }
        if (timestampNs <= lastTimestampNs) return
        val dt = ((timestampNs - lastTimestampNs) * 1e-9f).coerceAtMost(0.2f)
        if (!dt.isFinite() || dt <= 0f) return
        lastTimestampNs = timestampNs

        val rawDx = (wx - outX) / dt
        val rawDy = (wy - outY) / dt
        val aD = alpha(dCutoff, dt)
        edx = aD * rawDx + (1f - aD) * edx
        edy = aD * rawDy + (1f - aD) * edy

        val mag = hypot(wx, wy)
        val accCap = maxAccDegPerSec2.coerceAtLeast(0f)
        val accMag = min(hypot(edx, edy), accCap)
        val fc = (
            minCutoff.coerceAtLeast(1e-3f) +
                betaVel.coerceAtLeast(0f) * mag +
                betaAccel.coerceAtLeast(0f) * accMag
            ).coerceAtLeast(1e-3f)
        val a = alpha(fc, dt)
        outX = a * wx + (1f - a) * outX
        outY = a * wy + (1f - a) * outY
    }

    fun reset(initialX: Float = 0f, initialY: Float = 0f) {
        outX = if (initialX.isFinite()) initialX else 0f
        outY = if (initialY.isFinite()) initialY else 0f
        edx = 0f
        edy = 0f
        lastTimestampNs = 0L
        initialized = false
    }

    private fun alpha(cutoffHz: Float, dtSec: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoffHz.coerceAtLeast(1e-3f))
        return 1f / (1f + tau / dtSec)
    }
}

/**
 * Zero-allocation JoyShockMapper tiered smoothing filter (`GYRO_SMOOTH_THRESHOLD` / `GYRO_SMOOTH_TIME`).
 *
 * Uses a preallocated circular buffer over [smoothTimeSec] (up to [MAX_SAMPLES] samples):
 * - Below `T / 2`: 100% smoothed box average.
 * - Between `T / 2` and `T`: linear blend from box average to raw input.
 * - At or above `T`: **0% smoothing (pure raw)** for zero-lag flicks and tracking.
 */
class TieredSmoothingFilter2D(
    @Volatile var thresholdDegPerSec: Float = 4.0f,
    @Volatile var smoothTimeSec: Float = 0.125f,
) {
    var outX: Float = 0f
        private set
    var outY: Float = 0f
        private set

    private val bufX = FloatArray(MAX_SAMPLES)
    private val bufY = FloatArray(MAX_SAMPLES)
    private val bufTs = LongArray(MAX_SAMPLES)
    private var head = 0
    private var count = 0
    private var lastTimestampNs = 0L
    private var initialized = false

    fun filter(wx: Float, wy: Float, timestampNs: Long) {
        if (!wx.isFinite() || !wy.isFinite()) return
        if (initialized && timestampNs <= lastTimestampNs) return
        lastTimestampNs = timestampNs
        initialized = true

        bufX[head] = wx
        bufY[head] = wy
        bufTs[head] = timestampNs
        val newestIdx = head
        head = (head + 1) % MAX_SAMPLES
        if (count < MAX_SAMPLES) count++

        val thresh = thresholdDegPerSec.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        if (thresh <= 1e-5f) {
            outX = wx
            outY = wy
            return
        }

        val speed = hypot(wx, wy)
        if (speed >= thresh) {
            outX = wx
            outY = wy
            return
        }

        val windowNs = (smoothTimeSec.takeIf { it.isFinite() }?.coerceIn(0.01f, 0.5f) ?: 0.125f) * 1e9f
        val windowNsLong = windowNs.toLong()
        var sumX = 0f
        var sumY = 0f
        var used = 0
        var idx = newestIdx
        for (i in 0 until count) {
            if (timestampNs - bufTs[idx] > windowNsLong) break
            sumX += bufX[idx]
            sumY += bufY[idx]
            used++
            idx = if (idx == 0) MAX_SAMPLES - 1 else idx - 1
        }
        val avgX = if (used > 0) sumX / used else wx
        val avgY = if (used > 0) sumY / used else wy

        val halfThresh = thresh * 0.5f
        if (speed <= halfThresh) {
            outX = avgX
            outY = avgY
        } else {
            val w = ((speed - halfThresh) / halfThresh).coerceIn(0f, 1f)
            outX = avgX + w * (wx - avgX)
            outY = avgY + w * (wy - avgY)
        }
    }

    fun reset() {
        head = 0
        count = 0
        lastTimestampNs = 0L
        initialized = false
        outX = 0f
        outY = 0f
    }

    companion object {
        const val MAX_SAMPLES = 64
    }
}

/**
 * Causal zero-allocation Hampel / MAD outlier spike filter (Davies & Gather 1993).
 *
 * Excises single-sample chassis tap impulses without smearing energy into subsequent samples
 * and without adding lookahead delay. Keeps raw values in the sliding window so genuine fast
 * steps break through cleanly.
 */
class HampelFilter1D(
    windowSize: Int = 5,
    @Volatile var kappa: Float = 3.5f,
    @Volatile var floor: Float = 0.14f,
) {
    private val n = windowSize.coerceIn(3, 9)
    private val mid = n / 2
    private val ring = FloatArray(n)
    private val scratch = FloatArray(n)
    private val devScratch = FloatArray(n)
    private var head = 0
    private var count = 0

    fun filter(x: Float): Float {
        if (!x.isFinite()) return if (count > 0) ring[(head - 1 + n) % n] else 0f
        ring[head] = x
        head = (head + 1) % n
        if (count < n) {
            count++
            return x
        }

        for (i in 0 until n) scratch[i] = ring[i]
        insertionSort(scratch, n)
        val median = scratch[mid]

        for (i in 0 until n) devScratch[i] = abs(ring[i] - median)
        insertionSort(devScratch, n)
        val mad = devScratch[mid]
        val sigma = max(MAD_SCALE * mad, floor.coerceAtLeast(1e-5f))
        return if (abs(x - median) > kappa.coerceAtLeast(1f) * sigma) median else x
    }

    fun reset() {
        head = 0
        count = 0
        for (i in 0 until n) {
            ring[i] = 0f
            scratch[i] = 0f
            devScratch[i] = 0f
        }
    }

    private fun insertionSort(arr: FloatArray, len: Int) {
        for (i in 1 until len) {
            val key = arr[i]
            var j = i - 1
            while (j >= 0 && arr[j] > key) {
                arr[j + 1] = arr[j]
                j--
            }
            arr[j + 1] = key
        }
    }

    companion object {
        private const val MAD_SCALE = 1.4826f
    }
}

/**
 * Zero-allocation RBJ cookbook biquad notch filter (Direct Form II Transposed).
 * Suppresses tap chassis resonance (~25 Hz) and aliased LRA haptic hum (170-230 Hz @ 200 Hz -> 30 Hz)
 * with only ~2.5-3.0 ms phase lag inside the 1-4 Hz steering band.
 */
class BiquadNotchFilter(
    @Volatile var centerHz: Float = 25.0f,
    @Volatile var q: Float = 2.2f,
) {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1 = 0f
    private var z2 = 0f
    private var lastFs = -1f
    private var lastF0 = -1f
    private var lastQ = -1f
    private var initialized = false

    fun filter(x: Float, fsHz: Float): Float {
        if (!x.isFinite()) return 0f
        val fs = fsHz.takeIf { it.isFinite() }?.coerceIn(20f, 1000f) ?: return x
        val f0 = centerHz.takeIf { it.isFinite() }?.coerceAtLeast(5f) ?: return x
        // Nyquist safety guard: cleanly bypass when notch center approaches/exceeds Nyquist (e.g. 50/60 Hz fallback).
        if (f0 >= 0.40f * fs) {
            if (initialized) reset()
            return x
        }
        val qVal = q.takeIf { it.isFinite() }?.coerceIn(0.5f, 12f) ?: 2.2f
        if (abs(fs - lastFs) > 1.0f || abs(f0 - lastF0) > 0.25f || abs(qVal - lastQ) > 0.05f) {
            updateCoeffs(f0, qVal, fs)
        }
        if (!initialized) {
            z1 = (1f - b0) * x
            z2 = (b2 - a2) * x
            initialized = true
            return x
        }
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return if (y.isFinite()) y else x
    }

    fun reset() {
        z1 = 0f
        z2 = 0f
        initialized = false
    }

    private fun updateCoeffs(f0: Float, qVal: Float, fs: Float) {
        val w0 = (2.0 * PI * f0) / fs
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * qVal)
        val invA0 = 1.0 / (1.0 + alpha)
        b0 = invA0.toFloat()
        b1 = (-2.0 * cosW0 * invA0).toFloat()
        b2 = b0
        a1 = b1
        a2 = ((1.0 - alpha) * invA0).toFloat()
        lastFs = fs
        lastF0 = f0
        lastQ = qVal
    }
}

/**
 * Zero-allocation 2nd-order Butterworth LPF (DF2T) with fixed-rate coefficient management
 * used inside [Vqf6DFusion] for inertial-frame accel filtering and rest detection.
 */
private class FixedBw2LowPass3D(private var tauSec: Float) {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var coeffDt = -1.0
    private var coeffTau = -1.0
    private var z1x = 0.0; private var z2x = 0.0
    private var z1y = 0.0; private var z2y = 0.0
    private var z1z = 0.0; private var z2z = 0.0
    private var sumX = 0.0; private var sumY = 0.0; private var sumZ = 0.0
    private var warmTime = 0.0
    private var warmCount = 0
    private var initialized = false
    var outX = 0f; private set
    var outY = 0f; private set
    var outZ = 0f; private set

    fun setTau(nextTau: Float) {
        tauSec = nextTau.coerceIn(0.05f, 30f)
    }

    fun filter(x: Float, y: Float, z: Float, dtSec: Float, nominalDtSec: Double, warmupSec: Double = 0.5) {
        val tau = tauSec.toDouble()
        if (coeffDt <= 0.0 || abs(nominalDtSec - coeffDt) / coeffDt > 0.12 || abs(tau - coeffTau) > 1e-3) {
            updateCoeffs(tau, nominalDtSec)
        }
        val dx = x.toDouble(); val dy = y.toDouble(); val dz = z.toDouble()
        if (!initialized) {
            warmCount++
            warmTime += dtSec.toDouble()
            sumX += dx; sumY += dy; sumZ += dz
            val mx = sumX / warmCount
            val my = sumY / warmCount
            val mz = sumZ / warmCount
            outX = mx.toFloat(); outY = my.toFloat(); outZ = mz.toFloat()
            if (warmTime >= warmupSec) {
                z1x = (1.0 - b0) * mx; z2x = (b2 - a2) * mx
                z1y = (1.0 - b0) * my; z2y = (b2 - a2) * my
                z1z = (1.0 - b0) * mz; z2z = (b2 - a2) * mz
                initialized = true
            }
            return
        }
        val yx = b0 * dx + z1x; z1x = b1 * dx - a1 * yx + z2x; z2x = b2 * dx - a2 * yx
        val yy = b0 * dy + z1y; z1y = b1 * dy - a1 * yy + z2y; z2y = b2 * dy - a2 * yy
        val yz = b0 * dz + z1z; z1z = b1 * dz - a1 * yz + z2z; z2z = b2 * dz - a2 * yz
        outX = if (yx.isFinite()) yx.toFloat() else x
        outY = if (yy.isFinite()) yy.toFloat() else y
        outZ = if (yz.isFinite()) yz.toFloat() else z
    }

    fun reset() {
        z1x = 0.0; z2x = 0.0
        z1y = 0.0; z2y = 0.0
        z1z = 0.0; z2z = 0.0
        sumX = 0.0; sumY = 0.0; sumZ = 0.0
        warmTime = 0.0
        warmCount = 0
        initialized = false
        outX = 0f; outY = 0f; outZ = 0f
    }

    private fun updateCoeffs(tau: Double, dt: Double) {
        val fc = (SQRT2 / (2.0 * PI * tau)).coerceIn(0.005, 0.42 / dt)
        val k = kotlin.math.tan(PI * fc * dt)
        val k2 = k * k
        val norm = 1.0 / (1.0 + SQRT2 * k + k2)
        b0 = k2 * norm
        b1 = 2.0 * b0
        b2 = b0
        a1 = 2.0 * (k2 - 1.0) * norm
        a2 = (1.0 - SQRT2 * k + k2) * norm
        coeffDt = dt
        coeffTau = tau
    }

    companion object {
        private const val SQRT2 = 1.4142135623730951
    }
}

/**
 * Clean original Kotlin implementation of magnetic-free 6D IMU orientation & bias fusion
 * based on Laidig & Seel (2023), *Information Fusion* 91:187-204 (arXiv:2203.17024).
 *
 * Units:
 * - Gyroscope input `(wx, wy, wz)`: **rad/s** in screen-aligned frame S (+x right, +y up, +z out).
 * - Accelerometer input `(ax, ay, az)`: **m/s²** in screen-aligned frame S (specific force, upward at rest).
 * - Output quaternion `qSE`: `[w, x, y, z]` transforming vectors from S into 6D world frame E (+z up).
 * - Output gravity unit vector `(gravDownX, gravDownY, gravDownZ)`: points **down** in frame S
 *   (so upright phone has `(0, -1, 0)` and CW right turn gives `gravDownX > 0`).
 *
 * Handles variable Android callback rates safely by tracking smoothed `nominalDt` and only
 * recomputing fixed-rate BW2 coefficients when rate shifts >12%.
 */
class Vqf6DFusion(
    @Volatile var tauAccSec: Float = 3.0f,
    private val restMinTSec: Float = 1.5f,
    private val restThGyrRadS: Float = 2.0f * MotionMath.DEG_TO_RAD,
    private val restThAccMs2: Float = 0.5f,
    private val biasSigmaInitRadS: Float = 0.5f * MotionMath.DEG_TO_RAD,
    private val biasSigmaRestRadS: Float = 0.03f * MotionMath.DEG_TO_RAD,
    private val biasSigmaMotionRadS: Float = 0.10f * MotionMath.DEG_TO_RAD,
    private val biasForgettingTimeSec: Float = 100.0f,
    private val biasClipRadS: Float = 5.0f * MotionMath.DEG_TO_RAD,
    private val disturbanceThreshMs2: Float = 3.5f,
) {
    // Strapdown gyro quaternion I <- S, and inclination correction E <- I
    private var gqw = 1.0; private var gqx = 0.0; private var gqy = 0.0; private var gqz = 0.0
    private var aqw = 1.0; private var aqx = 0.0; private var aqy = 0.0; private var aqz = 0.0

    // Combined 6D orientation E <- S in [w, x, y, z]
    val qSE = FloatArray(4).apply { this[0] = 1f }

    // Downward gravity unit vector in screen frame S
    var gravDownX: Float = 0f; private set
    var gravDownY: Float = -1f; private set
    var gravDownZ: Float = 0f; private set

    // Bias-corrected angular rate in rad/s (screen frame S)
    var corrWx: Float = 0f; private set
    var corrWy: Float = 0f; private set
    var corrWz: Float = 0f; private set

    // Estimated 3-axis gyro bias in rad/s (screen frame S)
    var biasX: Float = 0f; private set
    var biasY: Float = 0f; private set
    var biasZ: Float = 0f; private set

    var isResting: Boolean = false; private set
    var isInitialized: Boolean = false; private set

    // Diagonal bias covariance P_i (rad/s)^2
    private var pVarX = 0.0
    private var pVarY = 0.0
    private var pVarZ = 0.0

    private val accInertialLp = FixedBw2LowPass3D(tauAccSec)
    private val restGyrLp = FixedBw2LowPass3D(0.5f)
    private val restAccLp = FixedBw2LowPass3D(0.5f)

    private var nominalDt = 0.005
    private var restTimerSec = 0f
    private var elapsedSec = 0f
    private var accFastInitDone = false
    private var accLpValid = false
    private var motionBiasAccumX = 0.0
    private var motionBiasAccumY = 0.0
    private var motionBiasAccumZ = 0.0
    private var motionBiasDtSum = 0.0

    init {
        val p0 = (biasSigmaInitRadS.toDouble()) * (biasSigmaInitRadS.toDouble())
        pVarX = p0; pVarY = p0; pVarZ = p0
    }

    fun setInitialBiasRadPerSec(bx: Float, by: Float, bz: Float) {
        biasX = bx.takeIf { it.isFinite() }?.coerceIn(-biasClipRadS, biasClipRadS) ?: 0f
        biasY = by.takeIf { it.isFinite() }?.coerceIn(-biasClipRadS, biasClipRadS) ?: 0f
        biasZ = bz.takeIf { it.isFinite() }?.coerceIn(-biasClipRadS, biasClipRadS) ?: 0f
    }

    fun reset() {
        gqw = 1.0; gqx = 0.0; gqy = 0.0; gqz = 0.0
        aqw = 1.0; aqx = 0.0; aqy = 0.0; aqz = 0.0
        qSE[0] = 1f; qSE[1] = 0f; qSE[2] = 0f; qSE[3] = 0f
        gravDownX = 0f; gravDownY = -1f; gravDownZ = 0f
        corrWx = 0f; corrWy = 0f; corrWz = 0f
        accInertialLp.reset()
        restGyrLp.reset()
        restAccLp.reset()
        restTimerSec = 0f
        elapsedSec = 0f
        nominalDt = 0.005
        accFastInitDone = false
        accLpValid = false
        isResting = false
        isInitialized = false
        motionBiasAccumX = 0.0; motionBiasAccumY = 0.0; motionBiasAccumZ = 0.0
        motionBiasDtSum = 0.0
        val p0 = biasSigmaInitRadS.toDouble() * biasSigmaInitRadS.toDouble()
        pVarX = p0; pVarY = p0; pVarZ = p0
    }

    fun update(
        wxRawRadS: Float,
        wyRawRadS: Float,
        wzRawRadS: Float,
        axMs2: Float,
        ayMs2: Float,
        azMs2: Float,
        dtSec: Float,
    ) {
        if (!wxRawRadS.isFinite() || !wyRawRadS.isFinite() || !wzRawRadS.isFinite() ||
            !axMs2.isFinite() || !ayMs2.isFinite() || !azMs2.isFinite() ||
            !dtSec.isFinite() || dtSec <= 0f
        ) {
            return
        }
        val dt = dtSec.coerceIn(0.0005f, 0.05f)
        val dtD = dt.toDouble()
        if (!isInitialized) {
            nominalDt = dtD
            isInitialized = true
        } else {
            nominalDt += 0.05 * (dtD - nominalDt)
        }
        elapsedSec += dt

        // 1. Subtract current gyro bias & integrate strapdown quaternion I <- S
        val wx = wxRawRadS - biasX
        val wy = wyRawRadS - biasY
        val wz = wzRawRadS - biasZ
        corrWx = wx; corrWy = wy; corrWz = wz

        val wNorm = sqrt((wx * wx + wy * wy + wz * wz).toDouble())
        val angle = wNorm * dtD
        val dqw: Double; val dqx: Double; val dqy: Double; val dqz: Double
        if (angle > 1e-6) {
            val half = 0.5 * angle
            val s = sin(half) / wNorm
            dqw = cos(half); dqx = wx * s; dqy = wy * s; dqz = wz * s
        } else {
            dqw = 1.0; dqx = 0.5 * wx * dtD; dqy = 0.5 * wy * dtD; dqz = 0.5 * wz * dtD
        }
        val ngw = gqw * dqw - gqx * dqx - gqy * dqy - gqz * dqz
        val ngx = gqw * dqx + gqx * dqw + gqy * dqz - gqz * dqy
        val ngy = gqw * dqy - gqx * dqz + gqy * dqw + gqz * dqx
        val ngz = gqw * dqz + gqx * dqy - gqy * dqx + gqz * dqw
        val gn = sqrt(ngw * ngw + ngx * ngx + ngy * ngy + ngz * ngz).coerceAtLeast(1e-12)
        gqw = ngw / gn; gqx = ngx / gn; gqy = ngy / gn; gqz = ngz / gn

        // 2. Rest detection (sensor-frame BW2 reference @ tau=0.5s)
        restGyrLp.filter(wxRawRadS, wyRawRadS, wzRawRadS, dt, nominalDt, warmupSec = 0.15)
        restAccLp.filter(axMs2, ayMs2, azMs2, dt, nominalDt, warmupSec = 0.15)
        val gDev = sqrt(
            (wxRawRadS - restGyrLp.outX).let { it * it } +
                (wyRawRadS - restGyrLp.outY).let { it * it } +
                (wzRawRadS - restGyrLp.outZ).let { it * it }
        )
        val aDev = sqrt(
            (axMs2 - restAccLp.outX).let { it * it } +
                (ayMs2 - restAccLp.outY).let { it * it } +
                (azMs2 - restAccLp.outZ).let { it * it }
        )
        val maxLpGyr = max(abs(restGyrLp.outX), max(abs(restGyrLp.outY), abs(restGyrLp.outZ)))
        if (elapsedSec > 0.15f && gDev < restThGyrRadS && aDev < restThAccMs2 && maxLpGyr < biasClipRadS) {
            restTimerSec += dt
        } else {
            restTimerSec = 0f
        }
        isResting = restTimerSec >= restMinTSec

        // 3. Rotate specific force into inertial frame I and BW2 low-pass filter (disturbance gated)
        val aNorm = sqrt((axMs2 * axMs2 + ayMs2 * ayMs2 + azMs2 * azMs2).toDouble())
        val disturbed = abs(aNorm - ShoeGlrtDetector.STANDARD_GRAVITY.toDouble()) > disturbanceThreshMs2.toDouble()
        if (aNorm > 1.0) {
            val ax = axMs2.toDouble(); val ay = ayMs2.toDouble(); val az = azMs2.toDouble()
            // Rotate v by gq: v' = v + 2*w*(q_v x v) + 2*(q_v x (q_v x v))
            val cx1 = gqy * az - gqz * ay
            val cy1 = gqz * ax - gqx * az
            val cz1 = gqx * ay - gqy * ax
            val cx2 = gqy * cz1 - gqz * cy1
            val cy2 = gqz * cx1 - gqx * cz1
            val cz2 = gqx * cy1 - gqy * cx1
            val aix = (ax + 2.0 * (gqw * cx1 + cx2)).toFloat()
            val aiy = (ay + 2.0 * (gqw * cy1 + cy2)).toFloat()
            val aiz = (az + 2.0 * (gqw * cz1 + cz2)).toFloat()

            // Fast startup convergence on initial samples; freeze/slow LP during violent linear shocks
            val effectiveTau = when {
                !accFastInitDone && elapsedSec < 0.5f -> 0.25f
                else -> tauAccSec
            }
            if (elapsedSec >= 0.5f) accFastInitDone = true
            accInertialLp.setTau(effectiveTau)
            if (!disturbed || !accLpValid) {
                accInertialLp.filter(aix, aiy, aiz, dt, nominalDt, warmupSec = 0.5)
                accLpValid = true
            }
        }

        // 4. Trig-free inclination correction into world frame E (+z vertical up)
        var deltaEx = 0.0
        var deltaEy = 0.0
        if (accLpValid) {
            val lpx = accInertialLp.outX.toDouble()
            val lpy = accInertialLp.outY.toDouble()
            val lpz = accInertialLp.outZ.toDouble()
            val lpNorm = sqrt(lpx * lpx + lpy * lpy + lpz * lpz)
            if (lpNorm > 1.0) {
                val c1x = aqy * lpz - aqz * lpy
                val c1y = aqz * lpx - aqx * lpz
                val c1z = aqx * lpy - aqy * lpx
                val c2x = aqy * c1z - aqz * c1y
                val c2y = aqz * c1x - aqx * c1z
                val c2z = aqx * c1y - aqy * c1x
                val aex = (lpx + 2.0 * (aqw * c1x + c2x)) / lpNorm
                val aey = (lpy + 2.0 * (aqw * c1y + c2y)) / lpNorm
                val aez = (lpz + 2.0 * (aqw * c1z + c2z)) / lpNorm

                val qwCorr: Double
                val qxCorr: Double
                val qyCorr: Double
                if (aez <= -0.999999) {
                    qwCorr = 0.0; qxCorr = 1.0; qyCorr = 0.0
                } else {
                    qwCorr = sqrt(max(0.0, 0.5 * (aez + 1.0)))
                    val inv2w = 0.5 / qwCorr.coerceAtLeast(1e-6)
                    qxCorr = aey * inv2w
                    qyCorr = -aex * inv2w
                }
                val naw = qwCorr * aqw - qxCorr * aqx - qyCorr * aqy
                val nax = qwCorr * aqx + qxCorr * aqw + qyCorr * aqz
                val nay = qwCorr * aqy - qxCorr * aqz + qyCorr * aqw
                val naz = qwCorr * aqz + qxCorr * aqy - qyCorr * aqx
                val an = sqrt(naw * naw + nax * nax + nay * nay + naz * naz).coerceAtLeast(1e-12)
                aqw = naw / an; aqx = nax / an; aqy = nay / an; aqz = naz / an

                // Inclination correction angle vector (E frame) for motion bias observation
                deltaEx = 2.0 * qxCorr
                deltaEy = 2.0 * qyCorr
            }
        }

        // 5. Combined 6D quaternion qSE = aq * gq
        val cw = aqw * gqw - aqx * gqx - aqy * gqy - aqz * gqz
        val cx = aqw * gqx + aqx * gqw + aqy * gqz - aqz * gqy
        val cy = aqw * gqy - aqx * gqz + aqy * gqw + aqz * gqx
        val cz = aqw * gqz + aqx * gqy - aqy * gqx + aqz * gqw
        val cn = sqrt(cw * cw + cx * cx + cy * cy + cz * cz).coerceAtLeast(1e-12)
        val sw = cw / cn; val sx = cx / cn; val sy = cy / cn; val sz = cz / cn
        qSE[0] = sw.toFloat(); qSE[1] = sx.toFloat(); qSE[2] = sy.toFloat(); qSE[3] = sz.toFloat()

        // Gravity unit vector pointing DOWN in screen frame S: qSE* * [0, 0, -1] * qSE
        val gxDown = -2.0 * (sx * sz - sw * sy)
        val gyDown = -2.0 * (sy * sz + sw * sx)
        val gzDown = -(sw * sw - sx * sx - sy * sy + sz * sz)
        val gdn = sqrt(gxDown * gxDown + gyDown * gyDown + gzDown * gzDown).coerceAtLeast(1e-6)
        gravDownX = (gxDown / gdn).toFloat()
        gravDownY = (gyDown / gdn).toFloat()
        gravDownZ = (gzDown / gdn).toFloat()

        // 6. Dual-mode Kalman gyro bias estimation (process noise + rest update + motion update)
        val qStep = ((biasSigmaMotionRadS * biasSigmaMotionRadS).toDouble() / biasForgettingTimeSec.toDouble()) * dtD
        pVarX += qStep; pVarY += qStep; pVarZ += qStep

        if (isResting) {
            val rVar = biasSigmaRestRadS.toDouble() * biasSigmaRestRadS.toDouble()
            val ex = (restGyrLp.outX - biasX).toDouble().coerceIn(-biasClipRadS.toDouble(), biasClipRadS.toDouble())
            val ey = (restGyrLp.outY - biasY).toDouble().coerceIn(-biasClipRadS.toDouble(), biasClipRadS.toDouble())
            val ez = (restGyrLp.outZ - biasZ).toDouble().coerceIn(-biasClipRadS.toDouble(), biasClipRadS.toDouble())
            val kx = pVarX / (pVarX + rVar)
            val ky = pVarY / (pVarY + rVar)
            val kz = pVarZ / (pVarZ + rVar)
            biasX = (biasX + kx * ex).toFloat().coerceIn(-biasClipRadS, biasClipRadS)
            biasY = (biasY + ky * ey).toFloat().coerceIn(-biasClipRadS, biasClipRadS)
            biasZ = (biasZ + kz * ez).toFloat().coerceIn(-biasClipRadS, biasClipRadS)
            pVarX *= (1.0 - kx)
            pVarY *= (1.0 - ky)
            pVarZ *= (1.0 - kz)
            // Reset motion bias accumulator while resting
            motionBiasAccumX = 0.0; motionBiasAccumY = 0.0; motionBiasAccumZ = 0.0
            motionBiasDtSum = 0.0
        } else if (accFastInitDone && !disturbed) {
            // Project inclination correction rate (-deltaE / dt) back into sensor frame S:
            // qSE* * [0, -deltaEx, -deltaEy, 0] * qSE
            val rx = -deltaEx / dtD
            val ry = -deltaEy / dtD
            val c1x = (-sy) * 0.0 - (-sz) * ry
            val c1y = (-sz) * rx - (-sx) * 0.0
            val c1z = (-sx) * ry - (-sy) * rx
            val c2x = (-sy) * c1z - (-sz) * c1y
            val c2y = (-sz) * c1x - (-sx) * c1z
            val c2z = (-sx) * c1y - (-sy) * c1x
            val bMeasSx = rx + 2.0 * (sw * c1x + c2x)
            val bMeasSy = ry + 2.0 * (sw * c1y + c2y)
            val bMeasSz = 2.0 * (sw * c1z + c2z)

            motionBiasAccumX += bMeasSx * dtD
            motionBiasAccumY += bMeasSy * dtD
            motionBiasAccumZ += bMeasSz * dtD
            motionBiasDtSum += dtD

            if (motionBiasDtSum >= 0.10) {
                // Only observe components orthogonal to gravity (unobservable vertical axis protected!)
                val invSum = 1.0 / motionBiasDtSum
                val errX = (motionBiasAccumX * invSum).coerceIn(-biasClipRadS.toDouble(), biasClipRadS.toDouble())
                val errY = (motionBiasAccumY * invSum).coerceIn(-biasClipRadS.toDouble(), biasClipRadS.toDouble())
                val errZ = (motionBiasAccumZ * invSum).coerceIn(-biasClipRadS.toDouble(), biasClipRadS.toDouble())
                val obsX = (1.0 - (gxDown / gdn) * (gxDown / gdn)).coerceIn(0.0, 1.0)
                val obsY = (1.0 - (gyDown / gdn) * (gyDown / gdn)).coerceIn(0.0, 1.0)
                val obsZ = (1.0 - (gzDown / gdn) * (gzDown / gdn)).coerceIn(0.0, 1.0)
                val rMotion = (biasSigmaMotionRadS.toDouble() * biasSigmaMotionRadS.toDouble()) * 16.0
                val kx = (obsX * pVarX) / (obsX * pVarX + rMotion)
                val ky = (obsY * pVarY) / (obsY * pVarY + rMotion)
                val kz = (obsZ * pVarZ) / (obsZ * pVarZ + rMotion)
                biasX = (biasX + kx * errX).toFloat().coerceIn(-biasClipRadS, biasClipRadS)
                biasY = (biasY + ky * errY).toFloat().coerceIn(-biasClipRadS, biasClipRadS)
                biasZ = (biasZ + kz * errZ).toFloat().coerceIn(-biasClipRadS, biasClipRadS)
                pVarX *= (1.0 - kx * 0.5)
                pVarY *= (1.0 - ky * 0.5)
                pVarZ *= (1.0 - kz * 0.5)
                motionBiasAccumX = 0.0; motionBiasAccumY = 0.0; motionBiasAccumZ = 0.0
                motionBiasDtSum = 0.0
            }
        }
    }
}

/**
 * Gyro-velocity-driven 1st-order One-Euro Filter with counter-steer / return-to-center asymmetry.
 *
 * Eliminates both the 80 ms derivative LPF delay and DF2T biquad state-bump transients by driving
 * `fc = clamp((minCutoffHz + beta * max(0, |omegaSteer| - tremorGateDps)) * gAsym, minCutoffHz, maxCutoffHz)`
 * directly from MEMS angular velocity `omegaSteer = -omega_corr,z` (deg/s).
 * Boosts cutoff by [rtcBoost] (1.5x-2.5x) when moving toward center or reversing sign.
 */
class GyroOneEuroFilter1D(
    @Volatile var minCutoffHz: Float = 1.8f,
    @Volatile var beta: Float = 0.12f,
    @Volatile var maxCutoffHz: Float = 38.0f,
    @Volatile var tremorGateDps: Float = 2.0f,
    @Volatile var rtcBoost: Float = 1.8f,
) {
    private var yPrev = 0f
    private var dEst = 0f
    private var initialized = false

    fun filter(angleDeg: Float, omegaSteerDps: Float, dtSec: Float): Float {
        if (!angleDeg.isFinite()) return yPrev
        if (!initialized) {
            yPrev = angleDeg
            dEst = 0f
            initialized = true
            return angleDeg
        }
        if (!dtSec.isFinite() || dtSec <= 0f) return yPrev
        val dt = dtSec.coerceIn(0.0005f, 0.2f)

        val omega = if (omegaSteerDps.isFinite()) {
            omegaSteerDps
        } else {
            val rawD = (angleDeg - yPrev) / dt
            val aD = alpha(12f, dt)
            dEst = aD * rawD + (1f - aD) * dEst
            dEst
        }
        val gate = tremorGateDps.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 2.0f
        val omegaEff = max(0f, abs(omega) - gate)
        val isCounterSteer = (yPrev * omega < 0f) && (abs(omega) > COUNTER_STEER_THRESHOLD_DPS)
        val asym = if (isCounterSteer) rtcBoost.takeIf { it.isFinite() }?.coerceIn(1.0f, 4.0f) ?: 1.0f else 1.0f

        val fcLow = minCutoffHz.takeIf { it.isFinite() }?.coerceAtLeast(0.25f) ?: 1.8f
        val fcHigh = max(fcLow, maxCutoffHz.takeIf { it.isFinite() } ?: 38.0f)
        val betaVal = beta.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0.12f
        val fc = ((fcLow + betaVal * omegaEff) * asym).coerceIn(fcLow, fcHigh)
        val a = alpha(fc, dt)
        val y = a * angleDeg + (1f - a) * yPrev
        yPrev = if (y.isFinite()) y else angleDeg
        return yPrev
    }

    fun reset(initialDeg: Float = 0f) {
        yPrev = if (initialDeg.isFinite()) initialDeg else 0f
        dEst = 0f
        initialized = false
    }

    private fun alpha(cutoffHz: Float, dtSec: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoffHz.coerceAtLeast(1e-3f))
        return (1f / (1f + tau / dtSec)).coerceIn(0f, 1f)
    }

    companion object {
        private const val COUNTER_STEER_THRESHOLD_DPS = 8.0f
    }
}

/**
 * Accela-inspired nonlinear deadzone/velocity spline steering filter (opentrack ISC concept).
 * Holds micro-tremor rock-still near zero error while snapping rapidly on fast counter-steer whips.
 * Single-tick step is strictly capped to `|err|` so overshoot is impossible.
 */
class AccelaSteeringFilter1D(
    @Volatile var smoothing: Float = 1.5f,
    @Volatile var deadzoneDeg: Float = 0.05f,
    @Volatile var rtcBoost: Float = 1.8f,
) {
    private var yPrev = 0f
    private var initialized = false

    fun filter(targetDeg: Float, dtSec: Float): Float {
        if (!targetDeg.isFinite()) return yPrev
        if (!initialized) {
            yPrev = targetDeg
            initialized = true
            return targetDeg
        }
        if (!dtSec.isFinite() || dtSec <= 0f) return yPrev
        val dt = dtSec.coerceIn(0.0005f, 0.2f)
        val err = targetDeg - yPrev
        val absErr = abs(err)
        val dz = deadzoneDeg.takeIf { it.isFinite() }?.coerceIn(0f, 1.0f) ?: 0.05f
        if (absErr <= dz) return yPrev

        val sm = smoothing.takeIf { it.isFinite() }?.coerceIn(0.1f, 4.0f) ?: 1.5f
        val scaled = (absErr - dz) / sm
        val baseRate = evalSpline(scaled)
        val asym = if (yPrev * err < 0f) rtcBoost.takeIf { it.isFinite() }?.coerceIn(1.0f, 4.0f) ?: 1.0f else 1.0f
        val step = min(absErr, baseRate * asym * dt)
        yPrev += sign(err) * step
        return yPrev
    }

    fun reset(initialDeg: Float = 0f) {
        yPrev = if (initialDeg.isFinite()) initialDeg else 0f
        initialized = false
    }

    private fun evalSpline(x: Float): Float {
        if (x <= 0f) return 0f
        for (i in 1 until KNOT_X.size) {
            if (x <= KNOT_X[i]) {
                val t = (x - KNOT_X[i - 1]) / (KNOT_X[i] - KNOT_X[i - 1])
                return KNOT_Y[i - 1] + t * (KNOT_Y[i] - KNOT_Y[i - 1])
            }
        }
        val last = KNOT_X.lastIndex
        val slope = (KNOT_Y[last] - KNOT_Y[last - 1]) / (KNOT_X[last] - KNOT_X[last - 1])
        return KNOT_Y[last] + (x - KNOT_X[last]) * slope
    }

    companion object {
        private val KNOT_X = floatArrayOf(0f, 0.5f, 1.0f, 1.5f, 2.5f, 5.0f, 8.0f, 9.0f)
        private val KNOT_Y = floatArrayOf(0f, 0.4f, 1.5f, 8.0f, 35.0f, 100.0f, 200.0f, 300.0f)
    }
}

/**
 * Zero-allocation speed-adaptive 2nd-order Butterworth low-pass filter (Direct Form II Transposed).
 * Provides `-12 dB/oct` rolloff to cut 4–12 Hz physiological hand tremor twice as sharply as a
 * 1st-order EMA while adapting cutoff upward on rapid counter-steering (default `2.5 -> 14 Hz`).
 */
class AdaptiveButterworth1D(
    @Volatile var minCutoff: Float = 2.5f,
    @Volatile var maxCutoff: Float = 14.0f,
    @Volatile var beta: Float = 0.08f,
    @Volatile var dCutoff: Float = 2.0f,
) {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1 = 0f
    private var z2 = 0f
    private var yPrev = 0f
    private var eSpeed = 0f
    private var lastFc = -1f
    private var lastFs = -1f
    private var lastTimestampNs = 0L
    private var initialized = false

    fun filter(value: Float, timestampNs: Long): Float {
        if (!value.isFinite()) return yPrev
        if (!initialized) {
            val initFc = minCutoff.coerceIn(0.5f, 0.42f * NOMINAL_FS_HZ)
            updateCoeffs(initFc, NOMINAL_FS_HZ)
            z1 = (1f - b0) * value
            z2 = (b2 - a2) * value
            yPrev = value
            eSpeed = 0f
            lastTimestampNs = timestampNs
            initialized = true
            return value
        }
        if (timestampNs <= lastTimestampNs) return yPrev
        val dt = ((timestampNs - lastTimestampNs) * 1e-9f).coerceIn(0.001f, 0.2f)
        if (!dt.isFinite() || dt <= 0f) return yPrev
        lastTimestampNs = timestampNs

        val fs = (1f / dt).coerceIn(10f, 1000f)
        val rawSpeed = abs(value - yPrev) / dt
        val tauD = 1f / (2f * PI.toFloat() * dCutoff.coerceAtLeast(1e-3f))
        val aD = 1f / (1f + tauD / dt)
        eSpeed = aD * rawSpeed + (1f - aD) * eSpeed

        val fcLow = minCutoff.coerceAtLeast(0.25f)
        val fcHigh = max(fcLow, maxCutoff).coerceAtMost(0.42f * fs)
        val fc = (fcLow + beta.coerceAtLeast(0f) * eSpeed).coerceIn(fcLow.coerceAtMost(fcHigh), fcHigh)
        if (abs(fc - lastFc) > 0.05f || abs(fs - lastFs) > 1.0f) {
            updateCoeffs(fc, fs)
        }

        val y = b0 * value + z1
        z1 = b1 * value - a1 * y + z2
        z2 = b2 * value - a2 * y
        yPrev = if (y.isFinite()) y else value
        return yPrev
    }

    fun reset(initialValue: Float = 0f) {
        val clean = if (initialValue.isFinite()) initialValue else 0f
        yPrev = clean
        eSpeed = 0f
        z1 = 0f
        z2 = 0f
        lastFc = -1f
        lastFs = -1f
        lastTimestampNs = 0L
        initialized = false
    }

    private fun updateCoeffs(fc: Float, fs: Float) {
        val clampedFc = fc.coerceIn(0.1f, 0.42f * fs)
        val w0 = (2.0 * PI * clampedFc / fs)
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 * INV_SQRT2 // Q = 1 / sqrt(2) -> Butterworth
        val invA0 = 1.0 / (1.0 + alpha)
        val oneMinusCos = 1.0 - cosW0
        b0 = (oneMinusCos * 0.5 * invA0).toFloat()
        b1 = (oneMinusCos * invA0).toFloat()
        b2 = b0
        a1 = (-2.0 * cosW0 * invA0).toFloat()
        a2 = ((1.0 - alpha) * invA0).toFloat()
        lastFc = clampedFc
        lastFs = fs
    }

    companion object {
        private const val NOMINAL_FS_HZ = 100f
        private const val INV_SQRT2 = 0.7071067811865475
    }
}

/**
 * Zero-allocation isotropic speed-adaptive 2nd-order Butterworth filter for 2D signals.
 * Both axes share identical biquad coefficients driven by radial derivative magnitude.
 */
class AdaptiveButterworth2D(
    @Volatile var minCutoff: Float = 2.5f,
    @Volatile var maxCutoff: Float = 14.0f,
    @Volatile var beta: Float = 0.08f,
    @Volatile var dCutoff: Float = 2.0f,
) {
    var outX: Float = 0f
        private set
    var outY: Float = 0f
        private set

    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1x = 0f
    private var z2x = 0f
    private var z1y = 0f
    private var z2y = 0f
    private var eSpeed = 0f
    private var lastFc = -1f
    private var lastFs = -1f
    private var lastTimestampNs = 0L
    private var initialized = false

    fun filter(x: Float, y: Float, timestampNs: Long) {
        if (!x.isFinite() || !y.isFinite()) return
        if (!initialized) {
            val initFc = minCutoff.coerceIn(0.5f, 0.42f * NOMINAL_FS_HZ)
            updateCoeffs(initFc, NOMINAL_FS_HZ)
            z1x = (1f - b0) * x
            z2x = (b2 - a2) * x
            z1y = (1f - b0) * y
            z2y = (b2 - a2) * y
            outX = x
            outY = y
            eSpeed = 0f
            lastTimestampNs = timestampNs
            initialized = true
            return
        }
        if (timestampNs <= lastTimestampNs) return
        val dt = ((timestampNs - lastTimestampNs) * 1e-9f).coerceIn(0.001f, 0.2f)
        if (!dt.isFinite() || dt <= 0f) return
        lastTimestampNs = timestampNs

        val fs = (1f / dt).coerceIn(10f, 1000f)
        val rawSpeed = hypot(x - outX, y - outY) / dt
        val tauD = 1f / (2f * PI.toFloat() * dCutoff.coerceAtLeast(1e-3f))
        val aD = 1f / (1f + tauD / dt)
        eSpeed = aD * rawSpeed + (1f - aD) * eSpeed

        val fcLow = minCutoff.coerceAtLeast(0.25f)
        val fcHigh = max(fcLow, maxCutoff).coerceAtMost(0.42f * fs)
        val fc = (fcLow + beta.coerceAtLeast(0f) * eSpeed).coerceIn(fcLow.coerceAtMost(fcHigh), fcHigh)
        if (abs(fc - lastFc) > 0.05f || abs(fs - lastFs) > 1.0f) {
            updateCoeffs(fc, fs)
        }

        val yx = b0 * x + z1x
        z1x = b1 * x - a1 * yx + z2x
        z2x = b2 * x - a2 * yx
        val yy = b0 * y + z1y
        z1y = b1 * y - a1 * yy + z2y
        z2y = b2 * y - a2 * yy
        outX = if (yx.isFinite()) yx else x
        outY = if (yy.isFinite()) yy else y
    }

    fun reset(initialX: Float = 0f, initialY: Float = 0f) {
        outX = if (initialX.isFinite()) initialX else 0f
        outY = if (initialY.isFinite()) initialY else 0f
        z1x = 0f; z2x = 0f; z1y = 0f; z2y = 0f
        eSpeed = 0f
        lastFc = -1f
        lastFs = -1f
        lastTimestampNs = 0L
        initialized = false
    }

    private fun updateCoeffs(fc: Float, fs: Float) {
        val clampedFc = fc.coerceIn(0.1f, 0.42f * fs)
        val w0 = (2.0 * PI * clampedFc / fs)
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 * INV_SQRT2
        val invA0 = 1.0 / (1.0 + alpha)
        val oneMinusCos = 1.0 - cosW0
        b0 = (oneMinusCos * 0.5 * invA0).toFloat()
        b1 = (oneMinusCos * invA0).toFloat()
        b2 = b0
        a1 = (-2.0 * cosW0 * invA0).toFloat()
        a2 = ((1.0 - alpha) * invA0).toFloat()
        lastFc = clampedFc
        lastFs = fs
    }

    companion object {
        private const val NOMINAL_FS_HZ = 100f
        private const val INV_SQRT2 = 0.7071067811865475
    }
}

/**
 * Zero-drift bounded lead predictor for relative delta streams (Wi-Fi/USB latency compensation).
 *
 * Applies `delta_out = delta_raw + tau_eff * (omega_k - omega_{k-1})` where:
 * - `tau_eff = min(leadTimeSec, 0.020f) * smoothstep(mag, 8, 35) * exp(-decelDamp * max(0, -dMagDt))`
 * - Total boost magnitude is clamped strictly to `<= 0.5f * |delta_raw|`.
 * Produces zero residual output once stopped (no permanent drift or bounce).
 */
class BoundedLeadPredictor2D(
    @Volatile var leadTimeSec: Float = 0f,
    private val lowSpeedDegPerSec: Float = 8f,
    private val highSpeedDegPerSec: Float = 35f,
    private val decelDamp: Float = 0.003f,
) {
    var outDeltaX: Float = 0f
        private set
    var outDeltaY: Float = 0f
        private set

    private var prevOmegaX = 0f
    private var prevOmegaY = 0f
    private var initialized = false

    fun apply(deltaX: Float, deltaY: Float, omegaX: Float, omegaY: Float, dtSec: Float) {
        if (!deltaX.isFinite() || !deltaY.isFinite() || !omegaX.isFinite() || !omegaY.isFinite() ||
            !dtSec.isFinite() || dtSec <= 0f
        ) {
            outDeltaX = 0f
            outDeltaY = 0f
            return
        }
        val tauBase = leadTimeSec.takeIf { it.isFinite() }?.coerceIn(0f, MAX_LEAD_TIME_SEC) ?: 0f
        if (!initialized || tauBase <= 1e-5f) {
            prevOmegaX = omegaX
            prevOmegaY = omegaY
            initialized = true
            outDeltaX = deltaX
            outDeltaY = deltaY
            return
        }

        val mag = hypot(omegaX, omegaY)
        val prevMag = hypot(prevOmegaX, prevOmegaY)
        val dMagDt = (mag - prevMag) / dtSec
        val span = (highSpeedDegPerSec - lowSpeedDegPerSec).coerceAtLeast(1e-3f)
        val t = ((mag - lowSpeedDegPerSec) / span).coerceIn(0f, 1f)
        val speedGate = t * t * (3f - 2f * t)
        val decelArg = (-decelDamp.coerceAtLeast(0f) * max(0f, -dMagDt)).coerceAtLeast(-20f)
        val tauEff = tauBase * speedGate * exp(decelArg)

        var bx = tauEff * (omegaX - prevOmegaX)
        var by = tauEff * (omegaY - prevOmegaY)
        val rawMag = hypot(deltaX, deltaY)
        val boostMag = hypot(bx, by)
        val maxBoost = MAX_BOOST_RATIO * rawMag
        if (boostMag > maxBoost) {
            if (maxBoost <= 1e-6f || boostMag <= 1e-6f) {
                bx = 0f
                by = 0f
            } else {
                val scale = maxBoost / boostMag
                bx *= scale
                by *= scale
            }
        }

        prevOmegaX = omegaX
        prevOmegaY = omegaY
        outDeltaX = deltaX + bx
        outDeltaY = deltaY + by
    }

    fun reset() {
        prevOmegaX = 0f
        prevOmegaY = 0f
        outDeltaX = 0f
        outDeltaY = 0f
        initialized = false
    }

    companion object {
        const val MAX_LEAD_TIME_SEC = 0.020f
        const val MAX_BOOST_RATIO = 0.5f
    }
}

/**
 * Heisenberg click-shake stabilizer (Wolf et al. CHI 2020 + Qiu et al. arXiv:2602.01061v1).
 *
 * Maintains a zero-allocation 150 ms ring buffer of recent `(tsNs, dx, dy, speed)`. On click down:
 * 1. Walks back up to [rollbackLookbackMs] (65 ms) to the last local minimum of speed if a tap
 *    spike preceded confirmation, returning the negated compensating `(rollbackX, rollbackY)`.
 * 2. Freezes cursor deltas for [freezeMs] (80 ms), automatically breaking out early if angular
 *    speed exceeds [dragBreakoutDegPerSec] (25°/s) so drag-and-drop stays responsive.
 */
class ClickStabilizer(
    private val windowMs: Long = 150L,
    private val rollbackLookbackMs: Long = 65L,
    private val freezeMs: Long = 80L,
    private val dragBreakoutDegPerSec: Float = 25f,
    private val spikeThresholdDegPerSec: Float = 6f,
) {
    var rollbackX: Float = 0f
        private set
    var rollbackY: Float = 0f
        private set
    var outX: Float = 0f
        private set
    var outY: Float = 0f
        private set
    var isFrozen: Boolean = false
        private set

    private val tsBuf = LongArray(BUFFER_CAPACITY)
    private val dxBuf = FloatArray(BUFFER_CAPACITY)
    private val dyBuf = FloatArray(BUFFER_CAPACITY)
    private val speedBuf = FloatArray(BUFFER_CAPACITY)
    private var head = 0
    private var count = 0
    private var freezeUntilNs = 0L

    /**
     * Filters one delta sample through the click-freeze gate and records non-frozen samples
     * in the rollback buffer. Returns `true` if the sample passed through, `false` if frozen.
     * Reads outputs from [outX] and [outY] (zero heap allocation).
     */
    fun filterAndRecord(tsNs: Long, dx: Float, dy: Float, speedDegPerSec: Float): Boolean {
        if (!dx.isFinite() || !dy.isFinite() || !speedDegPerSec.isFinite()) {
            outX = 0f
            outY = 0f
            return false
        }
        if (isFrozen) {
            if (tsNs >= freezeUntilNs || speedDegPerSec > dragBreakoutDegPerSec) {
                isFrozen = false
                freezeUntilNs = 0L
            } else {
                outX = 0f
                outY = 0f
                return false
            }
        }
        tsBuf[head] = tsNs
        dxBuf[head] = dx
        dyBuf[head] = dy
        speedBuf[head] = speedDegPerSec
        head = (head + 1) % BUFFER_CAPACITY
        if (count < BUFFER_CAPACITY) count++
        outX = dx
        outY = dy
        return true
    }

    /**
     * Triggers pre-tap velocity-drop rollback + click-freeze window.
     * Populates [rollbackX] and [rollbackY] and returns them packed into a `Long`
     * (decode via [unpackX] / [unpackY]).
     */
    fun onClickStart(nowNs: Long): Long {
        rollbackX = 0f
        rollbackY = 0f

        val lookbackNs = rollbackLookbackMs.coerceIn(0L, windowMs) * 1_000_000L
        val windowNs = windowMs.coerceAtLeast(1L) * 1_000_000L
        if (count > 0 && lookbackNs > 0L) {
            val newestIdx = (head - 1 + BUFFER_CAPACITY) % BUFFER_CAPACITY
            var idx = newestIdx
            var minSpeed = Float.POSITIVE_INFINITY
            var peakSpeed = 0f
            var minStepBack = -1
            var seenDescent = false
            var validCount = 0

            for (step in 0 until count) {
                val age = nowNs - tsBuf[idx]
                if (age < 0L) {
                    idx = (idx - 1 + BUFFER_CAPACITY) % BUFFER_CAPACITY
                    continue
                }
                if (age > lookbackNs || age > windowNs) break
                val s = speedBuf[idx]
                if (!seenDescent) {
                    if (s >= peakSpeed) {
                        peakSpeed = s
                        minSpeed = s
                        minStepBack = step
                    } else {
                        seenDescent = true
                        minSpeed = s
                        minStepBack = step
                    }
                } else {
                    if (s > peakSpeed) {
                        // Climbed past an earlier minor bump into the real spike peak
                        peakSpeed = s
                        minSpeed = s
                        minStepBack = step
                        seenDescent = false
                    } else if (s <= minSpeed) {
                        minSpeed = s
                        minStepBack = step
                    } else {
                        // Speed rose again after passing a local minimum behind the tap spike.
                        break
                    }
                }
                validCount++
                idx = (idx - 1 + BUFFER_CAPACITY) % BUFFER_CAPACITY
            }

            val isTapSpike = validCount >= 2 &&
                minStepBack > 0 &&
                peakSpeed >= spikeThresholdDegPerSec &&
                (peakSpeed - minSpeed) >= spikeThresholdDegPerSec * 0.6f &&
                minSpeed < peakSpeed * 0.5f

            if (isTapSpike) {
                var sumX = 0f
                var sumY = 0f
                var walkIdx = newestIdx
                for (step in 0 until minStepBack) {
                    val age = nowNs - tsBuf[walkIdx]
                    if (age >= 0L && age <= lookbackNs && age <= windowNs) {
                        sumX += dxBuf[walkIdx]
                        sumY += dyBuf[walkIdx]
                    }
                    walkIdx = (walkIdx - 1 + BUFFER_CAPACITY) % BUFFER_CAPACITY
                }
                rollbackX = -sumX
                rollbackY = -sumY
                // Consume history so rapid double-clicks cannot double-undo the same spike
                head = 0
                count = 0
            }
        }

        if (freezeMs > 0L) {
            freezeUntilNs = nowNs + freezeMs * 1_000_000L
            isFrozen = true
        }
        return packDeltaPair(rollbackX, rollbackY)
    }

    fun reset() {
        head = 0
        count = 0
        freezeUntilNs = 0L
        isFrozen = false
        rollbackX = 0f
        rollbackY = 0f
        outX = 0f
        outY = 0f
    }

    companion object {
        const val BUFFER_CAPACITY = 32

        fun packDeltaPair(x: Float, y: Float): Long {
            val xb = x.toRawBits().toLong() shl 32
            val yb = y.toRawBits().toLong() and 0xFFFF_FFFFL
            return xb or yb
        }

        fun unpackX(packed: Long): Float = Float.fromBits((packed ushr 32).toInt())

        fun unpackY(packed: Long): Float = Float.fromBits((packed and 0xFFFF_FFFFL).toInt())
    }
}

/**
 * Zero-allocation Skog et al. (IEEE TBME 2010) SHOE GLRT continuous runtime ZARU detector.
 *
 * Evaluates joint accelerometer variance + gyroscope energy over a circular window of `W` samples:
 * `T_n = (1 / W) * Σ( ||a_k - g * unit(mean(a))||² / σ_a² + ||ω_k||² / σ_ω² ) < gamma`
 * Also reports gravity-axis observability masks (`|g_axis| <= 0.7f`, Solà 2017 / GMH) for
 * tilt-based bias estimation.
 */
class ShoeGlrtDetector(
    windowSize: Int = 30,
    private val sigmaAccel: Float = 0.20f,
    private val sigmaGyro: Float = 0.015f,
    private val gamma: Float = 4.0f,
    private val gravityNorm: Float = STANDARD_GRAVITY,
    private val minStillDurationNs: Long = 500_000_000L,
    private val observabilityAxisLimit: Float = 0.7f,
) {
    private val effectiveWindow = windowSize.coerceIn(MIN_WINDOW, MAX_WINDOW)
    private val gxBuf = FloatArray(effectiveWindow)
    private val gyBuf = FloatArray(effectiveWindow)
    private val gzBuf = FloatArray(effectiveWindow)
    private val axBuf = FloatArray(effectiveWindow)
    private val ayBuf = FloatArray(effectiveWindow)
    private val azBuf = FloatArray(effectiveWindow)
    private var head = 0
    private var count = 0
    private var lastTimestampNs = 0L
    private var stillStartNs = 0L
    private var initialized = false

    var isSteady: Boolean = false
        private set
    var isBiasUpdateReady: Boolean = false
        private set
    var lastTestStatistic: Float = Float.POSITIVE_INFINITY
        private set
    var meanGx: Float = 0f
        private set
    var meanGy: Float = 0f
        private set
    var meanGz: Float = 0f
        private set
    var observableX: Boolean = false
        private set
    var observableY: Boolean = false
        private set
    var observableZ: Boolean = false
        private set
    var observabilityMask: Int = 0
        private set

    /**
     * Adds a gyro sample `(gx, gy, gz)` in rad/s and accel/gravity sample `(ax, ay, az)` in m/s².
     * Returns `true` when the SHOE GLRT test deems the window steady.
     */
    fun addSample(
        gx: Float,
        gy: Float,
        gz: Float,
        ax: Float,
        ay: Float,
        az: Float,
        timestampNs: Long,
    ): Boolean {
        if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite() ||
            !ax.isFinite() || !ay.isFinite() || !az.isFinite()
        ) {
            return isSteady
        }
        if (initialized && timestampNs <= lastTimestampNs) return isSteady
        lastTimestampNs = timestampNs
        initialized = true

        gxBuf[head] = gx
        gyBuf[head] = gy
        gzBuf[head] = gz
        axBuf[head] = ax
        ayBuf[head] = ay
        azBuf[head] = az
        head = (head + 1) % effectiveWindow
        if (count < effectiveWindow) count++

        if (count < effectiveWindow) {
            isSteady = false
            isBiasUpdateReady = false
            lastTestStatistic = Float.POSITIVE_INFINITY
            stillStartNs = 0L
            return false
        }

        var sumAx = 0.0
        var sumAy = 0.0
        var sumAz = 0.0
        var sumGx = 0.0
        var sumGy = 0.0
        var sumGz = 0.0
        for (i in 0 until effectiveWindow) {
            sumAx += axBuf[i]
            sumAy += ayBuf[i]
            sumAz += azBuf[i]
            sumGx += gxBuf[i]
            sumGy += gyBuf[i]
            sumGz += gzBuf[i]
        }
        val invW = 1.0 / effectiveWindow
        val mAx = sumAx * invW
        val mAy = sumAy * invW
        val mAz = sumAz * invW
        val mGx = (sumGx * invW).toFloat()
        val mGy = (sumGy * invW).toFloat()
        val mGz = (sumGz * invW).toFloat()
        meanGx = mGx
        meanGy = mGy
        meanGz = mGz

        val aNorm = sqrt(mAx * mAx + mAy * mAy + mAz * mAz)
        if (aNorm < 1e-3) {
            isSteady = false
            isBiasUpdateReady = false
            lastTestStatistic = Float.POSITIVE_INFINITY
            stillStartNs = 0L
            return false
        }
        val ux = mAx / aNorm
        val uy = mAy / aNorm
        val uz = mAz / aNorm

        // Gravity-axis observability mask (Solà 2017 / GMH): |g_axis| <= 0.7
        val limit = observabilityAxisLimit.coerceIn(0.1f, 1.0f)
        observableX = abs(ux).toFloat() <= limit
        observableY = abs(uy).toFloat() <= limit
        observableZ = abs(uz).toFloat() <= limit
        observabilityMask =
            (if (observableX) 1 else 0) or
                (if (observableY) 2 else 0) or
                (if (observableZ) 4 else 0)

        val gTargetX = gravityNorm * ux
        val gTargetY = gravityNorm * uy
        val gTargetZ = gravityNorm * uz
        val invVarA = 1.0 / max(1e-6, (sigmaAccel * sigmaAccel).toDouble())
        val invVarG = 1.0 / max(1e-8, (sigmaGyro * sigmaGyro).toDouble())

        var accStat = 0.0
        for (i in 0 until effectiveWindow) {
            val dax = axBuf[i] - gTargetX
            val day = ayBuf[i] - gTargetY
            val daz = azBuf[i] - gTargetZ
            val aErrSq = dax * dax + day * day + daz * daz
            val gxVal = gxBuf[i].toDouble()
            val gyVal = gyBuf[i].toDouble()
            val gzVal = gzBuf[i].toDouble()
            val gSq = gxVal * gxVal + gyVal * gyVal + gzVal * gzVal
            accStat += aErrSq * invVarA + gSq * invVarG
        }

        val stat = (accStat * invW).toFloat()
        lastTestStatistic = stat
        val steadyNow = stat.isFinite() && stat < gamma
        isSteady = steadyNow
        if (steadyNow) {
            if (stillStartNs == 0L) stillStartNs = timestampNs
            isBiasUpdateReady = (timestampNs - stillStartNs) >= minStillDurationNs
        } else {
            stillStartNs = 0L
            isBiasUpdateReady = false
        }
        return steadyNow
    }

    fun reset() {
        head = 0
        count = 0
        lastTimestampNs = 0L
        stillStartNs = 0L
        initialized = false
        isSteady = false
        isBiasUpdateReady = false
        lastTestStatistic = Float.POSITIVE_INFINITY
        meanGx = 0f
        meanGy = 0f
        meanGz = 0f
        observableX = false
        observableY = false
        observableZ = false
        observabilityMask = 0
    }

    companion object {
        const val MIN_WINDOW = 10
        const val MAX_WINDOW = 50
        const val STANDARD_GRAVITY = 9.80665f
    }
}

/**
 * Shakiness-gated gravity tracker matching `GamepadMotionHelpers` (`Motion::Update`) v10.
 * Used for raw-accelerometer fallback devices so linear hand shakes do not corrupt tilt steering.
 */
class ShakinessGravityTracker(
    private val shortSteadinessHalfTimeSec: Float = 0.25f,
    private val stillSpeed: Float = 1.0f,
    private val shakySpeed: Float = 0.1f,
    private val shakinessLow: Float = 0.01f,
    private val shakinessHigh: Float = 0.4f,
) {
    var gravX: Float = 0f
        private set
    var gravY: Float = 1f
        private set
    var gravZ: Float = 0f
        private set
    var shakiness: Float = 0f
        private set

    private var smoothAx = 0f
    private var smoothAy = 1f
    private var smoothAz = 0f
    private var initialized = false

    val isShaky: Boolean
        get() = shakiness > 0.1f

    /**
     * Updates gravity estimate in `g` units using raw accelerometer reading `(axG, ayG, azG)`.
     * Optional gyro rotation delta `(dRotXRad, dRotYRad, dRotZRad)` rotates the prior state
     * inversely before comparing against the new accelerometer sample.
     */
    fun update(
        axG: Float,
        ayG: Float,
        azG: Float,
        dtSec: Float,
        dRotXRad: Float = 0f,
        dRotYRad: Float = 0f,
        dRotZRad: Float = 0f,
    ) {
        if (!axG.isFinite() || !ayG.isFinite() || !azG.isFinite() || !dtSec.isFinite() || dtSec <= 0f) return
        val aLen = sqrt(axG * axG + ayG * ayG + azG * azG)
        if (aLen < 1e-3f) return
        val dt = dtSec.coerceAtMost(0.2f)

        if (!initialized) {
            gravX = axG / aLen
            gravY = ayG / aLen
            gravZ = azG / aLen
            smoothAx = axG
            smoothAy = ayG
            smoothAz = azG
            shakiness = 0f
            initialized = true
            return
        }

        // Rotate prior grav and smoothA by inverse small rotation delta (-dRot)
        val rotAngle = sqrt(dRotXRad * dRotXRad + dRotYRad * dRotYRad + dRotZRad * dRotZRad)
        if (rotAngle.isFinite() && rotAngle > 1e-6f) {
            val kx = -dRotXRad / rotAngle
            val ky = -dRotYRad / rotAngle
            val kz = -dRotZRad / rotAngle
            val cosA = cos(rotAngle)
            val sinA = sin(rotAngle)
            val oneMinusCos = 1f - cosA

            val gvDot = kx * gravX + ky * gravY + kz * gravZ
            val gcx = ky * gravZ - kz * gravY
            val gcy = kz * gravX - kx * gravZ
            val gcz = kx * gravY - ky * gravX
            gravX = gravX * cosA + gcx * sinA + kx * gvDot * oneMinusCos
            gravY = gravY * cosA + gcy * sinA + ky * gvDot * oneMinusCos
            gravZ = gravZ * cosA + gcz * sinA + kz * gvDot * oneMinusCos

            val avDot = kx * smoothAx + ky * smoothAy + kz * smoothAz
            val acx = ky * smoothAz - kz * smoothAy
            val acy = kz * smoothAx - kx * smoothAz
            val acz = kx * smoothAy - ky * smoothAx
            smoothAx = smoothAx * cosA + acx * sinA + kx * avDot * oneMinusCos
            smoothAy = smoothAy * cosA + acy * sinA + ky * avDot * oneMinusCos
            smoothAz = smoothAz * cosA + acz * sinA + kz * avDot * oneMinusCos
        }

        val halfTime = shortSteadinessHalfTimeSec.coerceAtLeast(1e-3f)
        val decay = exp((-LN2 * dt / halfTime).toDouble()).toFloat()
        val dax = axG - smoothAx
        val day = ayG - smoothAy
        val daz = azG - smoothAz
        val diff = sqrt(dax * dax + day * day + daz * daz)
        shakiness = max(shakiness * decay, diff)

        val smoothAlpha = 1f - decay
        smoothAx += dax * smoothAlpha
        smoothAy += day * smoothAlpha
        smoothAz += daz * smoothAlpha

        val span = (shakinessHigh - shakinessLow).coerceAtLeast(1e-4f)
        val t = ((shakiness - shakinessLow) / span).coerceIn(0f, 1f)
        val speed = stillSpeed + (shakySpeed - stillSpeed) * t

        val nx = axG / aLen
        val ny = ayG / aLen
        val nz = azG / aLen
        val ex = nx - gravX
        val ey = ny - gravY
        val ez = nz - gravZ
        val errLen = sqrt(ex * ex + ey * ey + ez * ez)
        if (errLen > 1e-5f) {
            val minRate = if (errLen > 0.25f) 0.05f else 0.01f
            val maxStep = max(errLen * speed * dt * 8f, minRate * dt)
            val stepFrac = (maxStep / errLen).coerceIn(0f, 1f)
            gravX += ex * stepFrac
            gravY += ey * stepFrac
            gravZ += ez * stepFrac
            val gLen = sqrt(gravX * gravX + gravY * gravY + gravZ * gravZ).coerceAtLeast(1e-5f)
            gravX /= gLen
            gravY /= gLen
            gravZ /= gLen
        }
    }

    fun reset() {
        gravX = 0f
        gravY = 1f
        gravZ = 0f
        smoothAx = 0f
        smoothAy = 1f
        smoothAz = 0f
        shakiness = 0f
        initialized = false
    }

    companion object {
        private const val LN2 = 0.6931471805599453
    }
}

/**
 * Flick Stick geometry helper (GyroWiki / JoyShockMapper) ready for FPS snap-turning.
 * Uses right-hand CCW-positive yaw angle `atan2(-sx, sy)` with `+Y = forward/up`, `+X = right`.
 */
object FlickStickHelper {
    const val FLICK_TIME_SEC = 0.10f

    fun computeFlickAngleRad(
        sx: Float,
        sy: Float,
        snapMode: FlickSnapMode = FlickSnapMode.NONE,
    ): Float {
        if (!sx.isFinite() || !sy.isFinite()) return 0f
        if (hypot(sx, sy) < 1e-4f) return 0f
        val raw = atan2((-sx).toDouble(), sy.toDouble()).toFloat()
        if (snapMode.divisions <= 0) return raw
        val step = ((2.0 * PI) / snapMode.divisions).toFloat()
        val snapped = kotlin.math.round(raw / step) * step
        return MotionMath.wrapAngleRad(snapped)
    }

    /** Smooth cubic ease-out over normalized progress `t ∈ [0, 1]`. */
    fun easeOut(t: Float): Float {
        if (!t.isFinite()) return 1f
        val c = t.coerceIn(0f, 1f)
        val inv = 1f - c
        return 1f - inv * inv * inv
    }

    /** Incremental angle slice to emit between normalized ticks `prevProgress -> nextProgress`. */
    fun flickDeltaRad(totalAngleRad: Float, prevProgress: Float, nextProgress: Float): Float {
        if (!totalAngleRad.isFinite()) return 0f
        return totalAngleRad * (easeOut(nextProgress) - easeOut(prevProgress))
    }
}

/**
 * Pure math utilities for gimbal-lock-free gyro aiming and tilt steering.
 */
object MotionMath {
    private const val TWO_PI = (2.0 * PI).toFloat()
    const val RAD_TO_DEG = (180.0 / PI).toFloat()
    const val DEG_TO_RAD = (PI / 180.0).toFloat()
    const val DEFAULT_YAW_RELAX_FACTOR = 1.41f
    const val DEFAULT_SIDE_REDUCTION_THRESHOLD = 0.125f

    /**
     * GyroWiki / GamepadMotionHelpers Player-Space yaw projection (drops screen X to prevent
     * pitch-into-yaw bleed), with +/-45 deg freedom buffer (`yawRelaxFactor = 1.41f`) capped
     * by the Euclidean norm `hypot(sy, sz)`. Sign maps right-turn (CW around gravity) to +.
     */
    fun playerSpaceYawRate(
        sy: Float,
        sz: Float,
        gravY: Float,
        gravZ: Float,
        hasGravity: Boolean,
        yawRelaxFactor: Float = DEFAULT_YAW_RELAX_FACTOR,
    ): Float {
        if (!sy.isFinite() || !sz.isFinite()) return 0f
        if (!hasGravity || !gravY.isFinite() || !gravZ.isFinite()) {
            return -(sz * 0.75f + sy * 0.66f)
        }
        val worldYaw = sy * gravY + sz * gravZ
        val combinedMag = hypot(sy, sz)
        val playerYaw = sign(worldYaw) * min(abs(worldYaw) * yawRelaxFactor.coerceAtLeast(1f), combinedMag)
        return -playerYaw
    }

    /**
     * `GamepadMotion.hpp` v10 World-Space gyro projection with side-reduction pitch protection.
     * Writes `(yaw, pitch)` into [outYawPitch] (size >= 2) with zero heap allocation, matching
     * FlipPad's sign convention (`+yaw` = turn right/CW around gravity, `-sx` = upright pitch).
     */
    fun worldSpaceGyro(
        gx: Float,
        gy: Float,
        gz: Float,
        gravX: Float,
        gravY: Float,
        gravZ: Float,
        sideReductionThreshold: Float = DEFAULT_SIDE_REDUCTION_THRESHOLD,
        outYawPitch: FloatArray,
    ) {
        if (outYawPitch.size < 2) return
        if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite() ||
            !gravX.isFinite() || !gravY.isFinite() || !gravZ.isFinite()
        ) {
            outYawPitch[0] = 0f
            outYawPitch[1] = 0f
            return
        }
        val gNorm = sqrt(gravX * gravX + gravY * gravY + gravZ * gravZ)
        if (!gNorm.isFinite() || gNorm < 1e-5f) {
            outYawPitch[0] = -gy
            outYawPitch[1] = -gx
            return
        }
        val ugx = gravX / gNorm
        val ugy = gravY / gNorm
        val ugz = gravZ / gNorm

        val worldYaw = -(ugx * gx + ugy * gy + ugz * gz)
        val thresh = sideReductionThreshold.takeIf { it.isFinite() }?.coerceAtLeast(1e-4f)
            ?: DEFAULT_SIDE_REDUCTION_THRESHOLD
        val sideReduction = ((max(abs(ugy), abs(ugz)) - thresh) / thresh).coerceIn(0f, 1f)
        val px = 1f - ugx * ugx
        val py = -ugy * ugx
        val pz = -ugz * ugx
        val pNorm = sqrt(px * px + py * py + pz * pz)
        val pitch = if (pNorm > 1e-5f) {
            -sideReduction * ((px * gx + py * gy + pz * gz) / pNorm)
        } else {
            0f
        }
        outYawPitch[0] = worldYaw
        outYawPitch[1] = pitch
    }

    /** Convenience returning `(yaw, pitch)` for `worldSpaceGyro`. */
    fun worldSpaceGyro(
        gx: Float,
        gy: Float,
        gz: Float,
        gravX: Float,
        gravY: Float,
        gravZ: Float,
        sideReductionThreshold: Float = DEFAULT_SIDE_REDUCTION_THRESHOLD,
    ): Pair<Float, Float> {
        val buf = FloatArray(2)
        worldSpaceGyro(gx, gy, gz, gravX, gravY, gravZ, sideReductionThreshold, buf)
        return buf[0] to buf[1]
    }

    /**
     * Signed gravity/accel tilt-steering angle (radians) matching [extractRelativeZTwistRad]
     * negated (`-twistRad`): steering right (CW) tilts upward gravity screen-left (`sgx < 0`),
     * so negating `wrapAngleRad(atan2(sgx, sgy) - zeroAngleRad)` maps CW/right turn to `+`.
     */
    fun gravitySteerAngleRad(sgx: Float, sgy: Float, zeroAngleRad: Float): Float {
        if (!sgx.isFinite() || !sgy.isFinite() || !zeroAngleRad.isFinite()) return 0f
        val rawAngleRad = atan2(sgx.toDouble(), sgy.toDouble()).toFloat()
        return -wrapAngleRad(rawAngleRad - zeroAngleRad)
    }

    /**
     * Unwraps a steering angle in degrees continuously across the +/-180 deg seam relative to
     * [prevUnwrappedDeg] so downstream filters never snap linearly through 0 deg.
     */
    fun unwrapAngleDegDelta(prevUnwrappedDeg: Float, nextWrappedDeg: Float): Float {
        if (!prevUnwrappedDeg.isFinite() || !nextWrappedDeg.isFinite()) return 0f
        val deltaDeg = wrapAngleRad((nextWrappedDeg - prevUnwrappedDeg) * DEG_TO_RAD) * RAD_TO_DEG
        return prevUnwrappedDeg + deltaDeg
    }

    /**
     * Equivalence comparator for Compose `distinctUntilChanged` that ALWAYS lets exact `0f`
     * pass when transitioning from a non-zero steering value (prevents stuck `0.007f -> 0f`).
     */
    fun isSteeringEquivalent(prev: Float, next: Float, minDelta: Float = 0.008f): Boolean {
        if (next == 0f && prev != 0f) return false
        return abs(next - prev) < minDelta
    }

    /**
     * Computes exact relative axis-angle rotation vector (radians) for `qDelta = qPrev* x qCurr`
     * using `angle = 2 * atan2(|v|, w)` with hemisphere continuity (`dot < 0` flip).
     * Writes `(rx, ry, rz)` into [out] (size >= 3) without heap allocation.
     */
    fun exactDeltaRotationVectorRad(
        pw: Float,
        px: Float,
        py: Float,
        pz: Float,
        cw: Float,
        cx: Float,
        cy: Float,
        cz: Float,
        out: FloatArray,
    ) {
        if (out.size < 3) return
        if (!pw.isFinite() || !px.isFinite() || !py.isFinite() || !pz.isFinite() ||
            !cw.isFinite() || !cx.isFinite() || !cy.isFinite() || !cz.isFinite()
        ) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return
        }
        val dot = pw * cw + px * cx + py * cy + pz * cz
        val signFlip = if (dot < 0f) -1f else 1f
        val scw = cw * signFlip
        val scx = cx * signFlip
        val scy = cy * signFlip
        val scz = cz * signFlip

        // Conjugate of qPrev = (pw, -px, -py, -pz)
        val ipx = -px
        val ipy = -py
        val ipz = -pz
        var dqw = pw * scw - ipx * scx - ipy * scy - ipz * scz
        var dqx = pw * scx + ipx * scw + ipy * scz - ipz * scy
        var dqy = pw * scy - ipx * scz + ipy * scw + ipz * scx
        var dqz = pw * scz + ipx * scy - ipy * scx + ipz * scw

        if (dqw < 0f) {
            dqw = -dqw
            dqx = -dqx
            dqy = -dqy
            dqz = -dqz
        }
        val vNorm = sqrt(dqx * dqx + dqy * dqy + dqz * dqz)
        val scale = if (vNorm > 1e-6f) {
            (2f * atan2(vNorm.toDouble(), dqw.toDouble()).toFloat()) / vNorm
        } else {
            2f
        }
        out[0] = dqx * scale
        out[1] = dqy * scale
        out[2] = dqz * scale
    }

    /**
     * Jibb Smart's Tightening Threshold: scales micro-tremor speeds smoothly toward 0
     * via `v * (|v| / T)` below `threshold`, avoiding hard-deadzone stop-start snapping.
     */
    fun applyTightening(vx: Float, vy: Float, threshold: Float): Pair<Float, Float> {
        if (!vx.isFinite() || !vy.isFinite()) return 0f to 0f
        if (threshold <= 1e-5f) return vx to vy
        val mag = hypot(vx, vy)
        if (mag <= 1e-6f) return 0f to 0f
        return if (mag < threshold) {
            val scale = mag / threshold
            (vx * scale) to (vy * scale)
        } else {
            vx to vy
        }
    }

    /**
     * Zero-allocation scalar gain for the generalized logistic (sigmoid) acceleration curve
     * (Nancel et al., CHI 2013): `gMin + (gMax - gMin) / (1 + exp(-steepness * (speed - midpoint)))`.
     */
    fun applySigmoidGyroAccelerationScale(
        speedDegPerSec: Float,
        minGain: Float = 1.0f,
        maxGain: Float = 1.0f,
        midpointDegPerSec: Float = 50f,
        steepness: Float = 0.08f,
    ): Float {
        if (!speedDegPerSec.isFinite()) return 1.0f
        val gMin = minGain.takeIf { it.isFinite() }?.coerceIn(0.2f, 3.0f) ?: 1.0f
        val gMax = maxGain.takeIf { it.isFinite() }?.coerceIn(gMin, 4.0f) ?: gMin
        if (abs(gMax - gMin) <= 1e-4f) return gMin
        val k = steepness.takeIf { it.isFinite() }?.coerceIn(0.001f, 2.0f) ?: 0.08f
        val v0 = midpointDegPerSec.takeIf { it.isFinite() }?.coerceIn(1f, 500f) ?: 50f
        val z = (-k * (speedDegPerSec.coerceAtLeast(0f) - v0)).coerceIn(-40f, 40f)
        return gMin + (gMax - gMin) / (1f + exp(z))
    }

    /**
     * Smooth C∞ generalized logistic (sigmoid) velocity acceleration (Nancel et al., CHI 2013).
     * Eliminates slope kinks present in piecewise linear acceleration ramps.
     */
    fun applySigmoidGyroAcceleration(
        vx: Float,
        vy: Float,
        minGain: Float = 1.0f,
        maxGain: Float = 1.0f,
        midpointDegPerSec: Float = 50f,
        steepness: Float = 0.08f,
    ): Pair<Float, Float> {
        if (!vx.isFinite() || !vy.isFinite()) return 0f to 0f
        val speed = hypot(vx, vy)
        val scale = applySigmoidGyroAccelerationScale(
            speedDegPerSec = speed,
            minGain = minGain,
            maxGain = maxGain,
            midpointDegPerSec = midpointDegPerSec,
            steepness = steepness,
        )
        return (vx * scale) to (vy * scale)
    }

    /**
     * Jibb Smart's capped linear velocity acceleration ramp (GyroWiki / JoyShockMapper):
     * stays 1:1 below [slowThresholdDegPerSec], ramps linearly up to [maxMultiplier] at
     * [fastThresholdDegPerSec], and caps cleanly so flicks remain repeatable.
     */
    fun applyGyroAcceleration(
        vx: Float,
        vy: Float,
        maxMultiplier: Float = 1.0f,
        slowThresholdDegPerSec: Float = 15f,
        fastThresholdDegPerSec: Float = 90f,
    ): Pair<Float, Float> {
        if (!vx.isFinite() || !vy.isFinite()) return 0f to 0f
        val mult = maxMultiplier.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: 1.0f
        if (mult <= 1.001f) return vx to vy
        val speed = hypot(vx, vy)
        if (speed <= slowThresholdDegPerSec) return vx to vy
        val span = (fastThresholdDegPerSec - slowThresholdDegPerSec).coerceAtLeast(1f)
        val t = ((speed - slowThresholdDegPerSec) / span).coerceIn(0f, 1f)
        val scale = 1f + (mult - 1f) * t
        return (vx * scale) to (vy * scale)
    }

    /**
     * Smooth cubic Hermite interpolation on `[edge0, edge1]`.
     */
    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (!x.isFinite()) return 0f
        val span = (edge1 - edge0).takeIf { abs(it) > 1e-6f } ?: return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Steering-wheel angle (deg) from **downward** gravity vector `(gxDown, gyDown)` in screen
     * frame S (+x right, +y up, +z out). Neutral upright has `(0, -1, 0)`; CW right turn gives
     * `gxDown > 0`, returning `+deg`.
     */
    fun gravityDownSteerAngleDeg(gxDown: Float, gyDown: Float, zeroAngleRad: Float): Float {
        if (!gxDown.isFinite() || !gyDown.isFinite() || !zeroAngleRad.isFinite()) return 0f
        val rawRad = atan2(gxDown.toDouble(), (-gyDown).toDouble()).toFloat()
        return wrapAngleRad(rawRad - zeroAngleRad) * RAD_TO_DEG
    }

    /**
     * Flatness fade weight from `|g_xy|` (`10° -> 25°` tilt from horizontal: `0.174..0.423`).
     * Eliminates `atan2(0, 0)` singularity when holding phone nearly flat in bed.
     */
    fun gravityFlatnessWeight(gxDown: Float, gyDown: Float): Float {
        if (!gxDown.isFinite() || !gyDown.isFinite()) return 0f
        return smoothstep(0.174f, 0.423f, hypot(gxDown, gyDown))
    }

    /**
     * Local-X pitch-nod gate (`6..20 °/s`). Prevents nodding the phone toward/away from your
     * face while holding steering lock from kicking the steering angle via gravity projection.
     */
    fun pitchRateGateWeight(omegaXDps: Float): Float {
        if (!omegaXDps.isFinite()) return 0f
        return 1f - smoothstep(6f, 20f, abs(omegaXDps))
    }

    /**
     * One step of `GRAVITY_HYBRID` steering-plane extraction:
     * integrates `-omega_corr,z` (0° lag, 0° pitch-nod kick) and anchors slowly toward
     * `atan2(gxDown, -gyDown) - zeroAngleRad` gated by flatness fade and local-X pitch rate.
     */
    fun hybridAnchorStepDeg(
        prevAngleDeg: Float,
        omegaSteerDps: Float,
        omegaXDps: Float,
        gxDown: Float,
        gyDown: Float,
        zeroAngleRad: Float,
        dtSec: Float,
        anchorTauGSec: Float = 1.2f,
    ): Float {
        if (!prevAngleDeg.isFinite() || !dtSec.isFinite() || dtSec <= 0f) return prevAngleDeg
        val dt = dtSec.coerceIn(0.0005f, 0.1f)
        val integrated = prevAngleDeg + (if (omegaSteerDps.isFinite()) omegaSteerDps * dt else 0f)
        val tauG = anchorTauGSec.takeIf { it.isFinite() }?.coerceAtLeast(0.1f) ?: return integrated
        val wFlat = gravityFlatnessWeight(gxDown, gyDown)
        val wPitch = pitchRateGateWeight(omegaXDps)
        val gate = wFlat * wPitch
        if (gate <= 1e-4f) return integrated
        val thetaGrav = gravityDownSteerAngleDeg(gxDown, gyDown, zeroAngleRad)
        val diffDeg = wrapAngleRad((thetaGrav - integrated) * DEG_TO_RAD) * RAD_TO_DEG
        val alphaG = gate * (1f - exp((-dt / tauG).toDouble()).toFloat())
        return integrated + alphaG * diffDeg
    }

    /**
     * Step-free rescaled deadzone + response curve + optional anti-deadzone compensation for
     * smartphone tilt steering.
     *
     * Defaults `antiDeadzone = 0.0f` for true analog outputs (BT HID, ViGEm/XInput, DSU) to avoid
     * off-center gain spikes. Raise opt-in `antiDeadzone` (5-22%) only for legacy games or binary
     * keyboard fallbacks; smoothstep blending defaults to `blendWidth = 0.12f`.
     */
    fun applySteeringCurve(
        angleDeg: Float,
        maxAngleDeg: Float = 42f,
        deadzoneDeg: Float = 0.6f,
        exponent: Float = 1.25f,
        antiDeadzone: Float = 0.0f,
        blendWidth: Float = 0.12f,
        invert: Boolean = false,
        curveType: SteeringCurveType = SteeringCurveType.POWER,
        sCurveMix: Float = 0.30f,
    ): Float {
        if (!angleDeg.isFinite()) return 0f
        val maxA = maxAngleDeg.takeIf { it.isFinite() }?.coerceAtLeast(5f) ?: 42f
        val dzRaw = deadzoneDeg.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0.6f
        val dz = (dzRaw / maxA).coerceIn(0f, 0.5f)
        val v = (angleDeg / maxA).coerceIn(-1f, 1f)
        val mag = abs(v)
        if (mag <= dz) return 0f
        val u = ((mag - dz) / (1f - dz)).coerceIn(0f, 1f)
        val exp = exponent.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.25f
        val curved = when (curveType) {
            SteeringCurveType.LINEAR -> u
            SteeringCurveType.POWER -> u.toDouble().pow(exp.toDouble()).toFloat()
            SteeringCurveType.S_CURVE -> {
                val p = u.toDouble().pow(exp.toDouble()).toFloat()
                val s = u * u * (3f - 2f * u)
                val mix = sCurveMix.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.30f
                (1f - mix) * p + mix * s
            }
        }
        val anti = antiDeadzone.takeIf { it.isFinite() }?.coerceIn(0f, 0.45f) ?: 0f
        val shaped = if (anti > 0f) {
            val lifted = anti + (1f - anti) * curved
            val bw = blendWidth.takeIf { it.isFinite() }?.coerceIn(0f, 0.25f) ?: 0.12f
            if (bw > 1e-4f && u < bw) {
                val t = (u / bw).coerceIn(0f, 1f)
                val w = t * t * (3f - 2f * t)
                w * lifted
            } else {
                lifted
            }
        } else {
            curved
        }
        val signed = sign(v) * shaped
        return (if (invert) -signed else signed).coerceIn(-1f, 1f)
    }

    /**
     * Converts angular velocity (`deg/s`) to radial Right-Stick deflection `[-1, 1]` for
     * games that reject simultaneous mouse+gamepad input.
     * Applies a real radial [deadzoneDegPerSec] so resting drift stays strictly `0f`.
     */
    fun gyroRateToRightStick(
        yawDegPerSec: Float,
        pitchDegPerSec: Float,
        maxTurnRateDegPerSec: Float = 90f,
        antiDeadzone: Float = 0.0f,
        curveGamma: Float = 1.0f,
        maxOutput: Float = 0.98f,
        deadzoneDegPerSec: Float = 1.5f,
    ): Pair<Float, Float> {
        if (!yawDegPerSec.isFinite() || !pitchDegPerSec.isFinite()) return 0f to 0f
        val mag = hypot(yawDegPerSec, pitchDegPerSec)
        val dz = deadzoneDegPerSec.takeIf { it.isFinite() }?.coerceIn(0f, 15f) ?: 1.5f
        if (mag <= dz || mag <= 1e-4f) return 0f to 0f
        val maxRate = maxTurnRateDegPerSec.takeIf { it.isFinite() }?.coerceAtLeast(dz + 15f) ?: (dz + 90f)
        val u = ((mag - dz) / (maxRate - dz)).coerceIn(0f, 1f)
        val gamma = curveGamma.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.0f
        val curved = if (abs(gamma - 1f) < 1e-3f) u else u.toDouble().pow(1.0 / gamma.toDouble()).toFloat()
        val anti = antiDeadzone.takeIf { it.isFinite() }?.coerceIn(0f, 0.45f) ?: 0f
        val cap = maxOutput.takeIf { it.isFinite() }?.coerceIn(0.5f, 1f) ?: 0.98f
        val outMag = (anti + curved * (cap - anti)).coerceIn(0f, cap)
        return ((yawDegPerSec / mag) * outMag) to ((pitchDegPerSec / mag) * outMag)
    }

    /**
     * Tournament-standard SOCD (Simultaneous Opposing Cardinal Directions) cleaner:
     * Left+Right -> Neutral (0), Up+Down -> Neutral (0).
     */
    fun cleanSocd(left: Boolean, right: Boolean, up: Boolean, down: Boolean): Pair<Int, Int> {
        val dx = when {
            left && right -> 0
            left -> -1
            right -> 1
            else -> 0
        }
        val dy = when {
            up && down -> 0
            up -> -1
            down -> 1
            else -> 0
        }
        return dx to dy
    }

    /**
     * True 8-way trig-free angular-sector D-Pad classifier (`tan(22.5°) = 0.41421356`)
     * with circular center deadzone hysteresis (`dzEnter` / `dzExit`).
     */
    fun dpadSector8Way(
        nx: Float,
        ny: Float,
        wasActive: Boolean,
        dzEnter: Float = 0.22f,
        dzExit: Float = 0.16f,
    ): Pair<Int, Int> {
        if (!nx.isFinite() || !ny.isFinite()) return 0 to 0
        val r = hypot(nx, ny)
        val dz = if (wasActive) dzExit else dzEnter
        if (r < dz) return 0 to 0
        val ax = abs(nx)
        val ay = abs(ny)
        val k = 0.41421356f // tan(22.5°) -> equal 45° cardinal & diagonal sectors
        return when {
            ax * k >= ay -> (if (nx > 0f) 1 else -1) to 0
            ay * k >= ax -> 0 to (if (ny > 0f) 1 else -1)
            else -> (if (nx > 0f) 1 else -1) to (if (ny > 0f) 1 else -1)
        }
    }

    /**
     * Wraps an angle difference in radians cleanly into [-PI, +PI].
     */
    fun wrapAngleRad(angle: Float): Float {
        if (!angle.isFinite()) return 0f
        return atan2(sin(angle.toDouble()), cos(angle.toDouble())).toFloat()
    }

    /**
     * Right-handed device-to-screen axis remap for TYPE_GYROSCOPE / TYPE_GRAVITY / TYPE_ACCELEROMETER.
     */
    fun remapToScreen(dx: Float, dy: Float, dz: Float, displayRotation: Int): Triple<Float, Float, Float> =
        when (displayRotation) {
            Surface.ROTATION_90 -> Triple(-dy, dx, dz)
            Surface.ROTATION_180 -> Triple(-dx, -dy, dz)
            Surface.ROTATION_270 -> Triple(dy, -dx, dz)
            else -> Triple(dx, dy, dz)
        }

    /** Zero-allocation device-to-screen remap writing `(sx, sy, sz)` into [out] (size >= 3). */
    fun remapToScreenInto(dx: Float, dy: Float, dz: Float, displayRotation: Int, out: FloatArray) {
        if (out.size < 3) return
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return
        }
        when (displayRotation) {
            Surface.ROTATION_90 -> {
                out[0] = -dy; out[1] = dx; out[2] = dz
            }
            Surface.ROTATION_180 -> {
                out[0] = -dx; out[1] = -dy; out[2] = dz
            }
            Surface.ROTATION_270 -> {
                out[0] = dy; out[1] = -dx; out[2] = dz
            }
            else -> {
                out[0] = dx; out[1] = dy; out[2] = dz
            }
        }
    }

    /**
     * Computes relative rotation `qRel = qRef* x qCurr` (unit quaternions in [w, x, y, z] order)
     * and extracts the signed Swing-Twist angle (radians) around the screen-normal Z axis (0, 0, 1).
     * Immune to Euler gimbal lock and pitch/yaw coupling even when leaning back or lying down.
     */
    fun extractRelativeZTwistRad(qRef: FloatArray, qCurr: FloatArray): Float {
        if (qRef.size < 4 || qCurr.size < 4) return 0f
        // Conjugate of qRef: (w, -x, -y, -z)
        val rw = qRef[0]
        val rx = -qRef[1]
        val ry = -qRef[2]
        val rz = -qRef[3]

        val cw = qCurr[0]
        val cx = qCurr[1]
        val cy = qCurr[2]
        val cz = qCurr[3]
        if (!rw.isFinite() || !rx.isFinite() || !ry.isFinite() || !rz.isFinite() ||
            !cw.isFinite() || !cx.isFinite() || !cy.isFinite() || !cz.isFinite()
        ) {
            return 0f
        }

        // Hamilton product qRel = qRef* * qCurr
        var w = rw * cw - rx * cx - ry * cy - rz * cz
        var z = rw * cz + rx * cy - ry * cx + rz * cw

        // Shortest-path hemisphere continuity
        if (w < 0f) {
            w = -w
            z = -z
        }
        val norm = sqrt(w * w + z * z)
        if (norm < 1e-6f) return 0f
        val angle = 2f * atan2(z / norm, w / norm)
        return if (angle > PI) angle - TWO_PI else if (angle < -PI) angle + TWO_PI else angle
    }
}

class MotionFilter(
    @Volatile
    var config: MotionFilterConfig = MotionFilterConfig(),
) {
    @Volatile
    var offsetX: Float = 0f
        private set

    @Volatile
    var offsetY: Float = 0f
        private set

    fun setCalibrationOffset(x: Float, y: Float) {
        offsetX = if (x.isFinite()) x else 0f
        offsetY = if (y.isFinite()) y else 0f
    }

    fun clearCalibration() {
        offsetX = 0f
        offsetY = 0f
    }

    fun filter(rawX: Float, rawY: Float): Pair<Float, Float> {
        val fx = filterAxis(rawX, offsetX, config.invertX)
        val fy = filterAxis(rawY, offsetY, config.invertY)
        return fx to fy
    }

    fun filterAxis(raw: Float, offset: Float = 0f, invert: Boolean = false): Float {
        if (!raw.isFinite()) return 0f
        val cleanOffset = if (offset.isFinite()) offset else 0f
        val range = config.maxInputRange.coerceAtLeast(1e-4f)
        val deadzone = config.deadzone.coerceIn(0f, 0.95f)
        val antiDeadzone = config.antiDeadzone.coerceIn(0f, 0.9f)
        val exponent = config.exponent.coerceIn(0.25f, 4.0f)
        val sensitivity = config.sensitivity.coerceIn(0f, 10f)

        val centered = (raw - cleanOffset) / range
        val mag = abs(centered)
        if (mag <= deadzone) return 0f

        val normalized = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val curved = normalized.toDouble().pow(exponent.toDouble()).toFloat()
        val withAntiDeadzone = if (antiDeadzone > 0f) {
            antiDeadzone + (1f - antiDeadzone) * curved
        } else {
            curved
        }
        val scaled = (withAntiDeadzone * sensitivity).coerceIn(0f, 1f)
        val signed = scaled * sign(centered)
        val result = if (invert) -signed else signed
        return result.coerceIn(-1f, 1f)
    }

    /**
     * Collects recent raw samples to compute a stable mean bias offset during calibration.
     */
    class BiasCalibrator(private val targetSamples: Int = 24) {
        private var sumX = 0.0
        private var sumY = 0.0
        private var count = 0

        val isCollecting: Boolean
            get() = count < targetSamples

        fun reset() {
            sumX = 0.0
            sumY = 0.0
            count = 0
        }

        /**
         * Adds a sample and returns the averaged `(offsetX, offsetY)` once enough samples
         * have been gathered, or `null` while still collecting.
         */
        fun addSample(x: Float, y: Float): Pair<Float, Float>? {
            if (!x.isFinite() || !y.isFinite()) return null
            sumX += x
            sumY += y
            count++
            if (count >= targetSamples) {
                val avg = (sumX / count).toFloat() to (sumY / count).toFloat()
                reset()
                return avg
            }
            return null
        }
    }

    /**
     * Zero-allocation 3-axis raw device-frame gyro bias calibrator with stillness variance gate.
     * Collects `(gx, gy, gz)` in rad/s BEFORE screen remap / Player-Space projection so offsets
     * stay invariant across phone tilts and `ROTATION_90` <-> `ROTATION_270` flips.
     */
    class BiasCalibrator3Axis(
        private val targetSamples: Int = 30,
        private val maxStdDevRadPerSec: Float = 0.03f,
    ) {
        enum class Status { COLLECTING, STABLE, MOVING }

        private var sumX = 0.0
        private var sumY = 0.0
        private var sumZ = 0.0
        private var sumSqX = 0.0
        private var sumSqY = 0.0
        private var sumSqZ = 0.0
        private var count = 0

        val isCollecting: Boolean
            get() = count > 0 && count < targetSamples

        fun reset() {
            sumX = 0.0; sumY = 0.0; sumZ = 0.0
            sumSqX = 0.0; sumSqY = 0.0; sumSqZ = 0.0
            count = 0
        }

        /**
         * Adds a raw device-frame sample (rad/s). When [targetSamples] are collected:
         * - If per-axis stddev is strictly `< maxStdDevRadPerSec`, writes `(meanX, meanY, meanZ)`
         *   into [outBias] (size >= 3) and returns [Status.STABLE].
         * - Otherwise leaves [outBias] untouched and returns [Status.MOVING].
         */
        fun addSample(gx: Float, gy: Float, gz: Float, outBias: FloatArray? = null): Status {
            if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite()) return Status.COLLECTING
            val dx = gx.toDouble()
            val dy = gy.toDouble()
            val dz = gz.toDouble()
            sumX += dx; sumY += dy; sumZ += dz
            sumSqX += dx * dx; sumSqY += dy * dy; sumSqZ += dz * dz
            count++
            if (count < targetSamples) return Status.COLLECTING

            val n = count.toDouble()
            val mx = sumX / n
            val my = sumY / n
            val mz = sumZ / n
            val sx = sqrt(max(0.0, sumSqX / n - mx * mx))
            val sy = sqrt(max(0.0, sumSqY / n - my * my))
            val sz = sqrt(max(0.0, sumSqZ / n - mz * mz))
            val maxStd = max(sx, max(sy, sz))
            reset()

            return if (maxStd.isFinite() && maxStd < maxStdDevRadPerSec.toDouble()) {
                if (outBias != null && outBias.size >= 3) {
                    outBias[0] = mx.toFloat()
                    outBias[1] = my.toFloat()
                    outBias[2] = mz.toFloat()
                }
                Status.STABLE
            } else {
                Status.MOVING
            }
        }
    }
}
