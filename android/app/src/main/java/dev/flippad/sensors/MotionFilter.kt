package dev.flippad.sensors

import android.view.Surface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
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

/**
 * Discrete-time One-Euro Filter (Casiez, Roussel & Vogel, CHI 2012).
 * Uses low cutoff frequency during slow micro-movements to eliminate hand tremor,
 * and dynamically raises cutoff linearly with angular speed so fast flicks and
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
 * Pure math utilities for gimbal-lock-free gyro aiming and tilt steering.
 */
object MotionMath {
    private const val TWO_PI = (2.0 * PI).toFloat()
    const val RAD_TO_DEG = (180.0 / PI).toFloat()
    const val DEG_TO_RAD = (PI / 180.0).toFloat()
    const val DEFAULT_YAW_RELAX_FACTOR = 1.41f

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
     * [prevUnwrappedDeg] so downstream [OneEuroFilter] never snaps linearly through 0 deg.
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
     * Step-free rescaled deadzone + response curve + game anti-deadzone compensation for
     * smartphone tilt steering.
     *
     * Pipeline order (critical):
     * 1. Inner deadzone & normalize to `u ∈ [0, 1]`.
     * 2. Apply response curve `u^exponent` BEFORE anti-deadzone (never after, or `a^γ`
     *    re-introduces the deadzone!).
     * 3. Lift non-zero output into `[antiDeadzone, 1.0]` with an optional smooth cubic ramp
     *    over [blendWidth] so small 2–4° tilts overcome XInput's ~24% inner deadzone cleanly.
     *
     * Filter the raw angle with [OneEuroFilter] BEFORE calling this function.
     */
    fun applySteeringCurve(
        angleDeg: Float,
        maxAngleDeg: Float = 38f,
        deadzoneDeg: Float = 1.5f,
        exponent: Float = 1.15f,
        antiDeadzone: Float = 0.0f,
        blendWidth: Float = 0.03f,
    ): Float {
        if (!angleDeg.isFinite()) return 0f
        val maxA = maxAngleDeg.coerceAtLeast(5f)
        val dz = (deadzoneDeg / maxA).coerceIn(0f, 0.5f)
        val v = (angleDeg / maxA).coerceIn(-1f, 1f)
        val mag = abs(v)
        if (mag <= dz) return 0f
        val u = ((mag - dz) / (1f - dz)).coerceIn(0f, 1f)
        val exp = exponent.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.15f
        val curved = u.toDouble().pow(exp.toDouble()).toFloat()
        val anti = antiDeadzone.takeIf { it.isFinite() }?.coerceIn(0f, 0.45f) ?: 0f
        val shaped = if (anti > 0f) {
            val lifted = anti + (1f - anti) * curved
            val bw = blendWidth.takeIf { it.isFinite() }?.coerceIn(0f, 0.15f) ?: 0f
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
        return (sign(v) * shaped).coerceIn(-1f, 1f)
    }

    /**
     * Converts angular velocity (`deg/s`) to radial Right-Stick deflection `[-1, 1]` for
     * games that reject simultaneous mouse+gamepad input.
     */
    fun gyroRateToRightStick(
        yawDegPerSec: Float,
        pitchDegPerSec: Float,
        maxTurnRateDegPerSec: Float = 90f,
        antiDeadzone: Float = 0.24f,
        curveGamma: Float = 1.0f,
        maxOutput: Float = 0.98f,
    ): Pair<Float, Float> {
        if (!yawDegPerSec.isFinite() || !pitchDegPerSec.isFinite()) return 0f to 0f
        val mag = hypot(yawDegPerSec, pitchDegPerSec)
        if (mag <= 1e-4f) return 0f to 0f
        val maxRate = maxTurnRateDegPerSec.coerceAtLeast(15f)
        val u = (mag / maxRate).coerceIn(0f, 1f)
        val gamma = curveGamma.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.0f
        val curved = if (abs(gamma - 1f) < 1e-3f) u else u.toDouble().pow(1.0 / gamma.toDouble()).toFloat()
        val anti = antiDeadzone.takeIf { it.isFinite() }?.coerceIn(0f, 0.45f) ?: 0f
        val cap = maxOutput.coerceIn(0.5f, 1f)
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
