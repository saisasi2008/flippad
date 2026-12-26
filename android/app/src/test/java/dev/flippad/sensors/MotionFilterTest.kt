package dev.flippad.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class MotionFilterTest {

    @Test
    fun deadzoneZeroesSmallInputs() {
        val filter = MotionFilter(
            MotionFilterConfig(
                deadzone = 0.1f,
                antiDeadzone = 0f,
                exponent = 1f,
                sensitivity = 1f,
            )
        )
        assertEquals(0f, filter.filterAxis(0.0f), 1e-6f)
        assertEquals(0f, filter.filterAxis(0.05f), 1e-6f)
        assertEquals(0f, filter.filterAxis(-0.1f), 1e-6f)
        assertTrue(filter.filterAxis(0.11f) > 0f)
        assertTrue(filter.filterAxis(-0.11f) < 0f)
    }

    @Test
    fun antiDeadzoneJumpsPastInnerThreshold() {
        val filter = MotionFilter(
            MotionFilterConfig(
                deadzone = 0.05f,
                antiDeadzone = 0.2f,
                exponent = 1f,
                sensitivity = 1f,
            )
        )
        assertEquals(0f, filter.filterAxis(0.04f), 1e-6f)
        val justOutside = filter.filterAxis(0.051f)
        assertTrue("Expected >= 0.2 but got $justOutside", justOutside >= 0.2f)
        val negOutside = filter.filterAxis(-0.051f)
        assertTrue("Expected <= -0.2 but got $negOutside", negOutside <= -0.2f)
    }

    @Test
    fun exponentialCurveShapesMidrange() {
        val linear = MotionFilter(MotionFilterConfig(deadzone = 0f, exponent = 1f, sensitivity = 1f))
        val exp2 = MotionFilter(MotionFilterConfig(deadzone = 0f, exponent = 2f, sensitivity = 1f))
        val linMid = linear.filterAxis(0.5f)
        val expMid = exp2.filterAxis(0.5f)
        assertEquals(0.5f, linMid, 1e-5f)
        assertEquals(0.25f, expMid, 1e-5f)
        assertEquals(1f, exp2.filterAxis(1f), 1e-5f)
    }

    @Test
    fun calibrationOffsetIsSubtractedBeforeFiltering() {
        val filter = MotionFilter(MotionFilterConfig(deadzone = 0.05f, exponent = 1f, sensitivity = 1f))
        filter.setCalibrationOffset(0.25f, -0.30f)
        val (rx, ry) = filter.filter(0.26f, -0.29f)
        assertEquals(0f, rx, 1e-5f)
        assertEquals(0f, ry, 1e-5f)

        val (mx, my) = filter.filter(0.75f, -0.80f)
        assertTrue(mx > 0.4f)
        assertTrue(my < -0.4f)

        filter.clearCalibration()
        assertEquals(0f, filter.offsetX, 1e-6f)
        assertEquals(0f, filter.offsetY, 1e-6f)
    }

    @Test
    fun outputsAreClampedAndNonFiniteSanitized() {
        val filter = MotionFilter(
            MotionFilterConfig(
                deadzone = 0f,
                antiDeadzone = 0.1f,
                exponent = 1f,
                sensitivity = 5f,
            )
        )
        assertEquals(1f, filter.filterAxis(10f), 1e-6f)
        assertEquals(-1f, filter.filterAxis(-10f), 1e-6f)
        assertEquals(0f, filter.filterAxis(Float.NaN), 1e-6f)
        assertEquals(0f, filter.filterAxis(Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(0f, filter.filterAxis(Float.NEGATIVE_INFINITY), 1e-6f)
    }

    @Test
    fun invertFlagFlipsSign() {
        val filter = MotionFilter(
            MotionFilterConfig(deadzone = 0f, exponent = 1f, sensitivity = 1f, invertX = true, invertY = false)
        )
        val (x, y) = filter.filter(0.4f, 0.4f)
        assertTrue(abs(x + 0.4f) < 1e-5f)
        assertTrue(abs(y - 0.4f) < 1e-5f)
    }

    @Test
    fun biasCalibratorAveragesTargetSampleCount() {
        val cal = MotionFilter.BiasCalibrator(targetSamples = 3)
        assertNull(cal.addSample(0.1f, -0.2f))
        assertNull(cal.addSample(0.2f, -0.4f))
        val avg = cal.addSample(0.3f, -0.6f)
        assertEquals(0.2f, avg!!.first, 1e-5f)
        assertEquals(-0.4f, avg.second, 1e-5f)
        assertTrue(cal.isCollecting)
    }

    @Test
    fun oneEuroFilterDampsMicroTremorWhileTrackingFastFlicks() {
        val f = OneEuroFilter(minCutoff = 1.0f, beta = 0.08f, dCutoff = 1.0f)
        var t = 1_000_000_000L
        // Initialize at 0
        assertEquals(0f, f.filter(0f, t), 1e-6f)
        // Small tremor at 100Hz (+0.2 / -0.2) should be damped strongly
        t += 10_000_000L
        val damped = f.filter(0.2f, t)
        assertTrue("Expected tremor to be damped below 0.05, got $damped", damped < 0.05f)
        // Fast flick to 40.0 should respond rapidly due to beta
        t += 10_000_000L
        val flick = f.filter(40f, t)
        assertTrue("Expected fast flick response > 15.0, got $flick", flick > 15f)
    }

    @Test
    fun tighteningDampsMicroMotionWithoutHardZeroCutoff() {
        val (tx, ty) = MotionMath.applyTightening(0.05f, 0f, threshold = 0.1f)
        assertEquals(0.025f, tx, 1e-5f)
        assertEquals(0f, ty, 1e-5f)
        // Above threshold is untouched 1:1
        val (fx, fy) = MotionMath.applyTightening(0.5f, 0f, threshold = 0.1f)
        assertEquals(0.5f, fx, 1e-5f)
        assertEquals(0f, fy, 1e-5f)
    }

    @Test
    fun steeringCurveAppliesStepFreeDeadzoneAndFullLock() {
        assertEquals(0f, MotionMath.applySteeringCurve(2.0f, maxAngleDeg = 38f, deadzoneDeg = 2.5f), 1e-6f)
        assertEquals(1f, MotionMath.applySteeringCurve(38f, maxAngleDeg = 38f, deadzoneDeg = 2.5f), 1e-5f)
        assertEquals(-1f, MotionMath.applySteeringCurve(-50f, maxAngleDeg = 38f, deadzoneDeg = 2.5f), 1e-5f)
        val gentle = MotionMath.applySteeringCurve(4.0f, maxAngleDeg = 38f, deadzoneDeg = 2.5f)
        assertTrue("Expected gentle turn-in > 0 and < 0.1, got $gentle", gentle > 0f && gentle < 0.1f)
    }

    @Test
    fun quaternionSwingTwistExtractsExactZRotationWithoutGimbalLock() {
        val qRef = floatArrayOf(1f, 0f, 0f, 0f)
        val deg = 30.0
        val halfRad = (deg * PI / 180.0) / 2.0
        val qCurr = floatArrayOf(cos(halfRad).toFloat(), 0f, 0f, sin(halfRad).toFloat())
        val twistDeg = MotionMath.extractRelativeZTwistRad(qRef, qCurr) * (180f / PI.toFloat())
        assertEquals(30f, twistDeg, 1e-3f)

        // Hemisphere flip (-qCurr) must yield identical angle!
        val qFlipped = floatArrayOf(-qCurr[0], -qCurr[1], -qCurr[2], -qCurr[3])
        val flippedDeg = MotionMath.extractRelativeZTwistRad(qRef, qFlipped) * (180f / PI.toFloat())
        assertEquals(30f, flippedDeg, 1e-3f)
    }
}
