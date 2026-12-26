package dev.flippad.sensors

import android.view.Surface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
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
        val dt = ((timestampNs - lastTimestampNs) * 1e-9f).coerceIn(1e-4f, 0.2f)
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
     * Step-free rescaled deadzone + mild power curve for smooth smartphone tilt steering.
     * Filter the raw angle with [OneEuroFilter] BEFORE calling this function.
     */
    fun applySteeringCurve(
        angleDeg: Float,
        maxAngleDeg: Float = 38f,
        deadzoneDeg: Float = 2.5f,
        exponent: Float = 1.35f,
    ): Float {
        if (!angleDeg.isFinite()) return 0f
        val maxA = maxAngleDeg.coerceAtLeast(5f)
        val dz = (deadzoneDeg / maxA).coerceIn(0f, 0.5f)
        val v = (angleDeg / maxA).coerceIn(-1f, 1f)
        val mag = abs(v)
        if (mag <= dz) return 0f
        val u = ((mag - dz) / (1f - dz)).coerceIn(0f, 1f)
        val curved = u.toDouble().pow(exponent.coerceIn(0.5f, 3.0f).toDouble()).toFloat()
        return (sign(v) * curved).coerceIn(-1f, 1f)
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
}
