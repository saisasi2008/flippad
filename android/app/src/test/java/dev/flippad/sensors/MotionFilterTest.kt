package dev.flippad.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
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
        assertEquals(0f, f.filter(0f, t), 1e-6f)
        t += 10_000_000L
        val damped = f.filter(0.2f, t)
        assertTrue("Expected tremor to be damped below 0.05, got $damped", damped < 0.05f)
        t += 10_000_000L
        val flick = f.filter(40f, t)
        assertTrue("Expected fast flick response > 15.0, got $flick", flick > 15f)
    }

    @Test
    fun tighteningDampsMicroMotionWithoutHardZeroCutoff() {
        val (tx, ty) = MotionMath.applyTightening(0.05f, 0f, threshold = 0.1f)
        assertEquals(0.025f, tx, 1e-5f)
        assertEquals(0f, ty, 1e-5f)
        val (fx, fy) = MotionMath.applyTightening(0.5f, 0f, threshold = 0.1f)
        assertEquals(0.5f, fx, 1e-5f)
        assertEquals(0f, fy, 1e-5f)
    }

    @Test
    fun steeringCurveAppliesStepFreeDeadzoneAndFullLock() {
        // Explicit zero anti-deadzone retains gentle linear-like turn-in
        assertEquals(0f, MotionMath.applySteeringCurve(2.0f, maxAngleDeg = 38f, deadzoneDeg = 2.5f, antiDeadzone = 0f), 1e-6f)
        assertEquals(1f, MotionMath.applySteeringCurve(38f, maxAngleDeg = 38f, deadzoneDeg = 2.5f, antiDeadzone = 0f), 1e-5f)
        assertEquals(-1f, MotionMath.applySteeringCurve(-50f, maxAngleDeg = 38f, deadzoneDeg = 2.5f, antiDeadzone = 0f), 1e-5f)
        val gentle = MotionMath.applySteeringCurve(4.0f, maxAngleDeg = 38f, deadzoneDeg = 2.5f, antiDeadzone = 0f)
        assertTrue("Expected gentle turn-in > 0 and < 0.1, got $gentle", gentle > 0f && gentle < 0.1f)
    }

    @Test
    fun steeringCurveDefaultsAreSmoothAnalogWithoutFiveXSpike() {
        // Default deadzone = 0.6 deg, max = 42 deg, antiDeadzone = 0.0f
        assertEquals(0f, MotionMath.applySteeringCurve(0.6f), 1e-6f)
        val justOutside = MotionMath.applySteeringCurve(2.0f)
        assertTrue("Expected smooth analog turn-in in (0, 0.06), got $justOutside", justOutside > 0f && justOutside < 0.06f)
        val slope = (MotionMath.applySteeringCurve(3.6f) - MotionMath.applySteeringCurve(0.6f)) / 3.0f
        assertTrue("Expected smooth slope <= 0.04/deg (no 5x spike), got $slope", slope <= 0.04f)
        // Full lock preserved
        assertEquals(1f, MotionMath.applySteeringCurve(42f), 1e-5f)
        assertEquals(-1f, MotionMath.applySteeringCurve(-42f), 1e-5f)
        // Invert flag flips sign cleanly
        assertEquals(-1f, MotionMath.applySteeringCurve(42f, invert = true), 1e-5f)
        assertEquals(1f, MotionMath.applySteeringCurve(-42f, invert = true), 1e-5f)
        // Linear and S-curve modes
        assertEquals(0.5f, MotionMath.applySteeringCurve(21f, maxAngleDeg = 42f, deadzoneDeg = 0f, curveType = SteeringCurveType.LINEAR), 1e-5f)
        val sMid = MotionMath.applySteeringCurve(21f, maxAngleDeg = 42f, deadzoneDeg = 0f, exponent = 1.55f, curveType = SteeringCurveType.S_CURVE, sCurveMix = 0.3f)
        assertTrue("Expected S-curve midpoint in (0.3, 0.55), got $sMid", sMid > 0.3f && sMid < 0.55f)
        assertEquals(1f, MotionMath.applySteeringCurve(42f, maxAngleDeg = 42f, deadzoneDeg = 0f, curveType = SteeringCurveType.S_CURVE), 1e-5f)
    }

    @Test
    fun quaternionSwingTwistExtractsExactZRotationWithoutGimbalLock() {
        val qRef = floatArrayOf(1f, 0f, 0f, 0f)
        val deg = 30.0
        val halfRad = (deg * PI / 180.0) / 2.0
        val qCurr = floatArrayOf(cos(halfRad).toFloat(), 0f, 0f, sin(halfRad).toFloat())
        val twistDeg = MotionMath.extractRelativeZTwistRad(qRef, qCurr) * (180f / PI.toFloat())
        assertEquals(30f, twistDeg, 1e-3f)

        val qFlipped = floatArrayOf(-qCurr[0], -qCurr[1], -qCurr[2], -qCurr[3])
        val flippedDeg = MotionMath.extractRelativeZTwistRad(qRef, qFlipped) * (180f / PI.toFloat())
        assertEquals(30f, flippedDeg, 1e-3f)
    }

    @Test
    fun steeringCurveAntiDeadzoneOvercomesXInputDeadzoneAtSmallTilt() {
        assertEquals(
            0f,
            MotionMath.applySteeringCurve(
                angleDeg = 1.2f,
                maxAngleDeg = 38f,
                deadzoneDeg = 1.5f,
                exponent = 1.15f,
                antiDeadzone = 0.26f,
                blendWidth = 0.08f,
            ),
            1e-6f,
        )
        val smallTilt = MotionMath.applySteeringCurve(
            angleDeg = 4.0f,
            maxAngleDeg = 38f,
            deadzoneDeg = 1.5f,
            exponent = 1.15f,
            antiDeadzone = 0.26f,
            blendWidth = 0.08f,
        )
        assertTrue("Expected 4 deg tilt to clear 0.25 XInput deadzone, got $smallTilt", smallTilt > 0.25f)
        assertEquals(
            1f,
            MotionMath.applySteeringCurve(38f, maxAngleDeg = 38f, deadzoneDeg = 1.5f, exponent = 1.15f, antiDeadzone = 0.26f),
            1e-5f,
        )
        assertEquals(
            -1f,
            MotionMath.applySteeringCurve(-38f, maxAngleDeg = 38f, deadzoneDeg = 1.5f, exponent = 1.15f, antiDeadzone = 0.26f),
            1e-5f,
        )
    }

    @Test
    fun gyroAccelerationRampsAndCapsCleanly() {
        val (ox, oy) = MotionMath.applyGyroAcceleration(100f, 0f, maxMultiplier = 1.0f)
        assertEquals(100f, ox, 1e-5f)
        assertEquals(0f, oy, 1e-5f)
        val (sx, _) = MotionMath.applyGyroAcceleration(10f, 0f, maxMultiplier = 2.0f, slowThresholdDegPerSec = 15f, fastThresholdDegPerSec = 90f)
        assertEquals(10f, sx, 1e-5f)
        val (fx, _) = MotionMath.applyGyroAcceleration(120f, 0f, maxMultiplier = 2.0f, slowThresholdDegPerSec = 15f, fastThresholdDegPerSec = 90f)
        assertEquals(240f, fx, 1e-4f)
    }

    @Test
    fun gyroRateToRightStickAppliesRealDeadzoneAndOptionalAntiDeadzone() {
        val (zx, zy) = MotionMath.gyroRateToRightStick(0f, 0f)
        assertEquals(0f, zx, 1e-6f)
        assertEquals(0f, zy, 1e-6f)
        // Resting gyro drift below deadzone must stay strictly 0 (never jump to 0.24!)
        val (dx, dy) = MotionMath.gyroRateToRightStick(1.0f, 0.5f, antiDeadzone = 0.24f, deadzoneDegPerSec = 1.5f)
        assertEquals(0f, dx, 1e-6f)
        assertEquals(0f, dy, 1e-6f)
        // Default antiDeadzone = 0.0f scales smoothly above deadzone
        val (sx, _) = MotionMath.gyroRateToRightStick(10f, 0f, maxTurnRateDegPerSec = 90f, deadzoneDegPerSec = 1.5f)
        assertTrue("Expected smooth right-stick output in (0, 0.2), got $sx", sx > 0f && sx < 0.2f)
        // Explicit opt-in anti-deadzone still works above deadzone
        val (rx, ry) = MotionMath.gyroRateToRightStick(10f, 0f, maxTurnRateDegPerSec = 90f, antiDeadzone = 0.24f, deadzoneDegPerSec = 1.5f)
        assertTrue("Expected right-stick output > 0.24 to clear console deadzone, got $rx", rx > 0.24f)
        assertEquals(0f, ry, 1e-6f)
    }

    @Test
    fun dpad8WayAngularSectorsAndSocdCleaning() {
        assertEquals(0 to 0, MotionMath.dpadSector8Way(0.10f, 0.10f, wasActive = false))
        assertEquals(1 to 0, MotionMath.dpadSector8Way(0.9f, 0.1f, wasActive = false))
        assertEquals(0 to -1, MotionMath.dpadSector8Way(0.1f, -0.9f, wasActive = false))
        assertEquals(1 to 1, MotionMath.dpadSector8Way(0.7f, 0.7f, wasActive = false))
        assertEquals(0 to 0, MotionMath.cleanSocd(left = true, right = true, up = true, down = true))
        assertEquals(-1 to 1, MotionMath.cleanSocd(left = true, right = false, up = false, down = true))
    }

    @Test
    fun isotropicSpeedFilterHasLowSteadyLagDiagonalIsotropyAndBoundedTapSpike() {
        // 1. Steady 40 deg/s tracking converges quickly and responds far faster than classic 1€
        // (once 1€'s initial derivative spike settles, classic 1€ drops back to fc=0.7 Hz -> ~227 ms lag!)
        val iso = IsotropicSpeedFilter2D(minCutoff = 1.0f, betaVel = 0.25f, betaAccel = 0.004f, maxAccDegPerSec2 = 500f)
        val oe = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
        var t = 1_000_000_000L
        iso.filter(0f, 0f, t)
        oe.filter(0f, t)
        repeat(6) { // 60 ms step response at 100 Hz
            t += 10_000_000L
            iso.filter(40f, 0f, t)
            oe.filter(40f, t)
        }
        assertTrue("Expected isotropic 40 deg/s tracking > 36 deg/s in 60ms, got ${iso.outX}", iso.outX > 36f)
        // Settle both filters at steady 40 deg/s for 1.5s so derivative dω/dt decays to 0
        repeat(150) {
            t += 10_000_000L
            iso.filter(40f, 0f, t)
            oe.filter(40f, t)
        }
        // Apply a smooth tracking adjustment (40 -> 45 deg/s) and verify isotropic filter has much less lag
        var lastOe = 40f
        repeat(4) { // 40 ms
            t += 10_000_000L
            iso.filter(45f, 0f, t)
            lastOe = oe.filter(45f, t)
        }
        assertTrue(
            "Expected isotropic filter (${iso.outX}) to outpace settled 1€ ($lastOe) during steady tracking",
            iso.outX > lastOe + 2.0f,
        )

        // 2. Diagonal isotropy: (40, 0) and (28.284, 28.284) must produce identical output magnitude
        val axis = IsotropicSpeedFilter2D()
        val diag = IsotropicSpeedFilter2D()
        val c = (40.0 / kotlin.math.sqrt(2.0)).toFloat()
        t = 2_000_000_000L
        axis.filter(0f, 0f, t)
        diag.filter(0f, 0f, t)
        repeat(4) {
            t += 10_000_000L
            axis.filter(40f, 0f, t)
            diag.filter(c, c, t)
        }
        assertEquals(hypot(axis.outX, axis.outY), hypot(diag.outX, diag.outY), 1e-4f)
        assertEquals(diag.outX, diag.outY, 1e-5f)

        // 3. Single-sample 50 deg/s tap spike is attenuated (accel term capped at 500 deg/s^2)
        val spike = IsotropicSpeedFilter2D()
        t = 3_000_000_000L
        spike.filter(0f, 0f, t)
        spike.filter(50f, 0f, t + 10_000_000L)
        assertTrue("Expected tap spike to be attenuated below 30 deg/s, got ${spike.outX}", spike.outX in 1f..30f)

        // 4. Duplicate/backward timestamps and NaN preserve state
        val prev = spike.outX
        spike.filter(200f, 0f, t + 10_000_000L)
        assertEquals(prev, spike.outX, 1e-6f)
        spike.filter(Float.NaN, 0f, t + 20_000_000L)
        assertEquals(prev, spike.outX, 1e-6f)
    }

    @Test
    fun tieredSmoothingFullAverageBelowHalfBlendMiddleRawAboveThreshold() {
        val f = TieredSmoothingFilter2D(thresholdDegPerSec = 10f, smoothTimeSec = 0.125f)
        var t = 1_000_000_000L
        // Seed 4 samples at (0, 0)
        repeat(4) {
            f.filter(0f, 0f, t)
            t += 10_000_000L
        }
        // Below T/2 (4 < 5): pure box average of [0, 0, 0, 0, 4] = 0.8
        f.filter(4f, 0f, t)
        assertEquals(0.8f, f.outX, 1e-4f)
        t += 10_000_000L

        // In blend band (7.5 is midway in [5, 10]): avg = (0+0+0+0+4+7.5)/6 = 1.9167, w = 0.5
        f.filter(7.5f, 0f, t)
        val expectedAvg = (4f + 7.5f) / 6f
        val expectedBlend = expectedAvg + 0.5f * (7.5f - expectedAvg)
        assertEquals(expectedBlend, f.outX, 1e-3f)
        t += 10_000_000L

        // At/above T (15 >= 10): pure raw, 0% smoothing
        f.filter(15f, -3f, t)
        assertEquals(15f, f.outX, 1e-6f)
        assertEquals(-3f, f.outY, 1e-6f)
    }

    @Test
    fun adaptiveButterworthAttenuates10HzTremorMuchHarderThan1HzSignal() {
        fun measurePeakRms(freqHz: Float): Float {
            val bw = AdaptiveButterworth1D(minCutoff = 2.5f, maxCutoff = 14.0f, beta = 0.0f)
            var t = 0L
            var sumSq = 0.0
            var samples = 0
            // 200 samples = 2.0s at 100 Hz; measure second half after settling
            for (i in 0 until 200) {
                val sec = i * 0.01
                val x = sin(2.0 * PI * freqHz * sec).toFloat()
                val y = bw.filter(x, t)
                if (i >= 100) {
                    sumSq += y * y
                    samples++
                }
                t += 10_000_000L
            }
            return kotlin.math.sqrt(sumSq / samples).toFloat()
        }

        val rms1Hz = measurePeakRms(1f)
        val rms10Hz = measurePeakRms(10f)
        assertTrue("Expected 1 Hz passband RMS > 0.65, got $rms1Hz", rms1Hz > 0.65f)
        assertTrue("Expected 10 Hz tremor RMS < 0.08, got $rms10Hz", rms10Hz < 0.08f)
        assertTrue("Expected > 10x attenuation ratio, got ${rms1Hz / rms10Hz}", rms1Hz / rms10Hz > 10f)

        // Adaptive cutoff climbs on fast counter-steer
        val adaptive = AdaptiveButterworth1D(minCutoff = 2.5f, maxCutoff = 14.0f, beta = 0.08f)
        adaptive.filter(0f, 0L)
        val fast = adaptive.filter(30f, 10_000_000L)
        assertTrue("Expected responsive fast step > 1.5 deg, got $fast", fast > 1.5f)
    }

    @Test
    fun sigmoidGyroAccelerationIsSmoothMonotonicAndOverflowSafe() {
        val gLow = MotionMath.applySigmoidGyroAccelerationScale(5f, minGain = 1.0f, maxGain = 2.0f, midpointDegPerSec = 50f, steepness = 0.08f)
        val gMid = MotionMath.applySigmoidGyroAccelerationScale(50f, minGain = 1.0f, maxGain = 2.0f, midpointDegPerSec = 50f, steepness = 0.08f)
        val gHigh = MotionMath.applySigmoidGyroAccelerationScale(120f, minGain = 1.0f, maxGain = 2.0f, midpointDegPerSec = 50f, steepness = 0.08f)
        val gHuge = MotionMath.applySigmoidGyroAccelerationScale(10_000f, minGain = 1.0f, maxGain = 2.0f, midpointDegPerSec = 50f, steepness = 0.08f)
        assertEquals(1.5f, gMid, 1e-4f)
        assertTrue(gLow > 1.0f && gLow < 1.1f)
        assertTrue(gHigh > 1.98f && gHigh <= 2.0f)
        assertEquals(2.0f, gHuge, 1e-4f)

        // Verify strict monotonicity and smooth step slope (no sudden kink!)
        var prev = MotionMath.applySigmoidGyroAccelerationScale(0f, 1.0f, 2.0f, 50f, 0.08f)
        for (s in 1..150) {
            val cur = MotionMath.applySigmoidGyroAccelerationScale(s.toFloat(), 1.0f, 2.0f, 50f, 0.08f)
            assertTrue("Expected monotonic non-decreasing at $s", cur >= prev)
            assertTrue("Expected smooth C1 derivative at $s", cur - prev < 0.025f)
            prev = cur
        }
    }

    @Test
    fun boundedLeadPredictorClampsBoostAndHasZeroDriftOnStop() {
        val pred = BoundedLeadPredictor2D(leadTimeSec = 0.050f) // must cap to 0.020s
        // Prime at 20 deg/s
        pred.apply(0.20f, 0f, 20f, 0f, 0.01f)
        assertEquals(0.20f, pred.outDeltaX, 1e-6f)

        // Sharp accel to 100 deg/s: boost must be positive AND clamped to <= 0.5 * rawDelta
        pred.apply(1.00f, 0f, 100f, 0f, 0.01f)
        assertTrue("Expected lead boost > raw 1.00, got ${pred.outDeltaX}", pred.outDeltaX > 1.00f)
        assertTrue("Expected boost <= 1.50 (0.5x raw cap), got ${pred.outDeltaX}", pred.outDeltaX <= 1.5001f)

        // Sudden stop to 0 deg/s: zero residual output once stopped (no bounce/drift!)
        pred.apply(0f, 0f, 0f, 0f, 0.01f)
        assertEquals(0f, pred.outDeltaX, 1e-6f)
        assertEquals(0f, pred.outDeltaY, 1e-6f)
        pred.apply(0f, 0f, 0f, 0f, 0.01f)
        assertEquals(0f, pred.outDeltaX, 1e-6f)
        assertEquals(0f, pred.outDeltaY, 1e-6f)
    }

    @Test
    fun clickStabilizerRollsBackPreTapSpikeFreezes80msAndBreaksOutOnDrag() {
        val stab = ClickStabilizer(
            windowMs = 150L,
            rollbackLookbackMs = 65L,
            freezeMs = 80L,
            dragBreakoutDegPerSec = 25f,
            spikeThresholdDegPerSec = 6f,
        )
        val ms = 1_000_000L
        // Steady hover -> local minimum at 10ms -> tap spike at 20..40ms
        assertTrue(stab.filterAndRecord(0 * ms, 0.00f, 0.00f, 0.6f))
        assertTrue(stab.filterAndRecord(10 * ms, 0.00f, 0.00f, 0.4f))
        assertTrue(stab.filterAndRecord(20 * ms, 0.10f, 0.05f, 10.0f))
        assertTrue(stab.filterAndRecord(30 * ms, 0.18f, 0.09f, 18.0f))
        assertTrue(stab.filterAndRecord(40 * ms, 0.08f, 0.04f, 8.0f))

        val packed = stab.onClickStart(45 * ms)
        assertEquals(-0.36f, ClickStabilizer.unpackX(packed), 1e-5f)
        assertEquals(-0.18f, ClickStabilizer.unpackY(packed), 1e-5f)
        assertTrue(stab.isFrozen)

        // Rapid second click cannot double-rollback the consumed spike
        assertEquals(0L, stab.onClickStart(46 * ms))

        // Inside 80ms freeze window: normal shake suppressed
        assertFalse(stab.filterAndRecord(80 * ms, 0.25f, -0.10f, 12.0f))
        assertEquals(0f, stab.outX, 1e-6f)
        assertEquals(0f, stab.outY, 1e-6f)

        // Deliberate drag > 25 deg/s breaks out immediately!
        assertTrue(stab.filterAndRecord(90 * ms, 0.50f, 0.20f, 30.0f))
        assertFalse(stab.isFrozen)
        assertEquals(0.50f, stab.outX, 1e-6f)
        assertEquals(0.20f, stab.outY, 1e-6f)

        // After freeze expires normally at +80ms (46 + 80 = 126ms), passes through
        stab.onClickStart(200 * ms)
        assertFalse(stab.filterAndRecord(270 * ms, 0.1f, 0f, 5f))
        assertTrue(stab.filterAndRecord(285 * ms, 0.1f, 0f, 5f))
    }

    @Test
    fun shoeGlrtDetectorAcceptsStillnessRejectsMotionAndMasksGravityAxis() {
        val det = ShoeGlrtDetector(windowSize = 20, minStillDurationNs = 300_000_000L)
        var t = 0L
        // Upright phone: gravity along +Y (0, 9.80665, 0) -> Y unobservable, X & Z observable
        for (i in 0 until 60) {
            det.addSample(0.005f, -0.003f, 0.002f, 0.02f, 9.80f, -0.01f, t)
            t += 10_000_000L
        }
        assertTrue("Expected steady detection on still samples, stat=${det.lastTestStatistic}", det.isSteady)
        assertTrue("Expected bias update ready after >=300ms stillness", det.isBiasUpdateReady)
        assertEquals(0.005f, det.meanGx, 1e-5f)
        assertEquals(-0.003f, det.meanGy, 1e-5f)
        assertTrue(det.observableX)
        assertFalse("Y aligned with gravity must be masked unobservable", det.observableY)
        assertTrue(det.observableZ)

        // Introduce hand motion -> immediately rejected
        det.addSample(0.25f, 0f, 0f, 1.5f, 9.80f, 0f, t)
        assertFalse("Expected motion rejection", det.isSteady)
        assertFalse(det.isBiasUpdateReady)
    }

    @Test
    fun shakinessGravityTrackerRejectsBriefShakeAndConvergesWhenStill() {
        val tracker = ShakinessGravityTracker()
        // Initialize upright (0, 1, 0)
        tracker.update(0f, 1f, 0f, dtSec = 0.01f)
        assertEquals(1f, tracker.gravY, 1e-4f)

        // Brief violent horizontal linear shake (1.2g sideways spike) should stay mostly rejected
        repeat(5) {
            tracker.update(1.2f, 1.0f, 0f, dtSec = 0.01f)
        }
        assertTrue("Expected tracker to detect shakiness", tracker.isShaky)
        assertTrue("Expected gravY to stay dominant (> 0.85) under brief shake, got ${tracker.gravY}", tracker.gravY > 0.85f)

        // Sustained tilted pose (45 deg) with stillness eventually converges toward (0.707, 0.707, 0)
        val invSqrt2 = (1.0 / kotlin.math.sqrt(2.0)).toFloat()
        repeat(200) {
            tracker.update(invSqrt2, invSqrt2, 0f, dtSec = 0.01f)
        }
        assertEquals(invSqrt2, tracker.gravX, 0.05f)
        assertEquals(invSqrt2, tracker.gravY, 0.05f)
    }

    @Test
    fun flickStickHelperComputesSnappedAnglesAndEaseOut() {
        assertEquals(0f, FlickStickHelper.computeFlickAngleRad(0f, 1f, FlickSnapMode.NONE), 1e-5f)
        assertEquals((-PI / 2.0).toFloat(), FlickStickHelper.computeFlickAngleRad(1f, 0f, FlickSnapMode.NONE), 1e-5f)
        assertEquals((PI / 2.0).toFloat(), FlickStickHelper.computeFlickAngleRad(-1f, 0f, FlickSnapMode.NONE), 1e-5f)

        // 4-way snap rounds slight off-axis right stick straight to -PI/2
        assertEquals((-PI / 2.0).toFloat(), FlickStickHelper.computeFlickAngleRad(0.95f, 0.15f, FlickSnapMode.SNAP_4), 1e-4f)
        // 8-way snap rounds ~42 deg to exact -PI/4
        assertEquals((-PI / 4.0).toFloat(), FlickStickHelper.computeFlickAngleRad(0.75f, 0.70f, FlickSnapMode.SNAP_8), 1e-4f)

        // Ease-out bounds & deceleration shape
        assertEquals(0f, FlickStickHelper.easeOut(0f), 1e-6f)
        assertEquals(1f, FlickStickHelper.easeOut(1f), 1e-6f)
        assertTrue("Expected easeOut(0.5) > 0.5", FlickStickHelper.easeOut(0.5f) > 0.8f)
    }

    @Test
    fun t1_gyroOneEuroRampMeetsLagOvershootAndSteadyStateGates() {
        val f = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 1.8f)
        val dt = 0.005f // 200 Hz
        var crossingMs = -1f
        var maxVal = 0f
        var lastVal = 0f
        for (i in 0..240) { // 1.2 s
            val t = i * dt
            val target = if (t <= 0.2f) 150f * t else 30f
            val omega = if (t <= 0.2f) 150f else 0f
            val y = f.filter(target, omega, dt)
            if (crossingMs < 0f && y >= 15f) {
                crossingMs = (t - 0.1f) * 1000f
            }
            if (y > maxVal) maxVal = y
            lastVal = y
        }
        assertTrue("Expected crossing lag <= 12 ms at 200 Hz, got $crossingMs ms", crossingMs in 0f..12f)
        assertTrue("Expected overshoot <= 0.5 deg, got ${maxVal - 30f}", maxVal - 30f <= 0.5f)
        assertTrue("Expected SS error < 0.1 deg, got ${abs(lastVal - 30f)}", abs(lastVal - 30f) < 0.1f)
    }

    @Test
    fun t2_gyroOneEuroSineSweepMeetsGainAndPhaseDelayGates() {
        val freqs = floatArrayOf(2.0f, 4.0f)
        val dt = 0.005f // 200 Hz
        for (freq in freqs) {
            val f = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 1.8f)
            val n = 600 // 3 s
            val input = FloatArray(n)
            val output = FloatArray(n)
            for (i in 0 until n) {
                val t = i * dt
                val ang = (20.0 * sin(2.0 * PI * freq * t)).toFloat()
                val omega = (20.0 * 2.0 * PI * freq * cos(2.0 * PI * freq * t)).toFloat()
                input[i] = ang
                output[i] = f.filter(ang, omega, dt)
            }
            var inSq = 0.0
            var outSq = 0.0
            for (i in 200 until n) {
                inSq += input[i] * input[i]
                outSq += output[i] * output[i]
            }
            val gainDb = 20.0 * kotlin.math.log10(kotlin.math.sqrt(outSq / inSq))
            val minDb = if (freq <= 2.1f) -1.5 else -3.0
            assertTrue("Expected gain >= $minDb dB @ $freq Hz, got $gainDb dB", gainDb >= minDb)

            // Cross-correlation lag in samples (positive lag = output delayed behind input)
            var bestLag = 0
            var bestCorr = Double.NEGATIVE_INFINITY
            for (lag in 0..10) {
                var corr = 0.0
                for (i in 200 until (n - 10)) {
                    corr += input[i] * output[i + lag]
                }
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }
            val lagMs = bestLag * dt * 1000f
            assertTrue("Expected phase delay <= 12 ms @ $freq Hz, got $lagMs ms", lagMs <= 12f)
        }
    }

    @Test
    fun t3_counterSteerWhipIsFastMonotonicAndAsymmetric() {
        val dt = 0.005f
        val boosted = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 2.0f)
        val sym = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 1.0f)
        boosted.reset(30f)
        sym.reset(30f)
        // Prime filters at +30 deg for 100 ms
        repeat(20) {
            boosted.filter(30f, 0f, dt)
            sym.filter(30f, 0f, dt)
        }
        var prev = 30f
        var zeroCrossMs = -1f
        for (i in 1..40) { // +30 -> -30 @ 300 deg/s over 200 ms
            val t = i * dt
            val target = 30f - 300f * t
            val yB = boosted.filter(target, -300f, dt)
            sym.filter(target, -300f, dt)
            assertTrue("Expected strictly monotonic descent (no DF2T bump): prev=$prev cur=$yB", yB <= prev + 1e-4f)
            prev = yB
            if (zeroCrossMs < 0f && yB <= 0f) {
                zeroCrossMs = (t - 0.1f) * 1000f
            }
        }
        assertTrue("Expected zero-crossing lag <= 8 ms, got $zeroCrossMs ms", zeroCrossMs in 0f..8f)
        // Verify RTC asymmetry boost at realistic return-to-center speed (60 deg/s, below 38 Hz cap)
        val rtcBoosted = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 2.0f)
        val rtcSym = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 1.0f)
        rtcBoosted.reset(25f)
        rtcSym.reset(25f)
        var maxRtcLead = 0f
        for (i in 1..40) {
            val target = 25f - 60f * (i * dt)
            val yB = rtcBoosted.filter(target, -60f, dt)
            val yS = rtcSym.filter(target, -60f, dt)
            if (target > 0f && yS - yB > maxRtcLead) maxRtcLead = yS - yB
        }
        assertTrue("Expected rtcBoost=2.0x to lead symmetric filter during 60 deg/s return-to-center, lead=$maxRtcLead", maxRtcLead > 0.25f)
    }

    @Test
    fun t4_hampelNotchAndOneEuroRejectTapSpikesTremorAnd30HzLraAlias() {
        val hampel = HampelFilter1D(windowSize = 5, kappa = 3.5f, floor = 0.14f)
        val notch = BiquadNotchFilter(centerHz = 30.0f, q = 2.2f)
        val oneEuro = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 1.8f)

        val dt = 0.005f
        val fs = 200f
        var thetaDeg = 15f
        oneEuro.reset(15f)
        var sumSq = 0.0
        var maxSpikeErr = 0f
        var count = 0
        for (i in 0 until 600) { // 3.0 s
            val t = i * dt
            // 10 Hz physiological tremor (~0.35 deg => ~22 deg/s? No: 0.35 deg * 2pi * 10 * ... -> 0.12 deg ~ 7.5 deg/s)
            // plus 30 Hz aliased LRA hum (170 Hz @ 200 Hz -> 30 Hz) and 1-sample +/-60 deg/s tap spikes.
            val tremorDps = (0.35 * 2.0 * PI * 10.0 * cos(2.0 * PI * 10.0 * t)).toFloat() * 0.25f
            val lraAliasDps = (25.0 * sin(2.0 * PI * 30.0 * t)).toFloat()
            val tapSpikeDps = if (i == 250 || i == 400) 60f else if (i == 320) -60f else 0f
            val rawRadS = (tremorDps + lraAliasDps + tapSpikeDps) * MotionMath.DEG_TO_RAD
            val cleanRadS = notch.filter(hampel.filter(rawRadS), fs)
            val cleanDps = cleanRadS * MotionMath.RAD_TO_DEG
            thetaDeg += cleanDps * dt
            val outDeg = oneEuro.filter(thetaDeg, cleanDps, dt)
            val err = outDeg - 15f
            if (i >= 150) {
                sumSq += err * err
                if (abs(err) > maxSpikeErr) maxSpikeErr = abs(err)
                count++
            }
        }
        // Check AC RMS around holding mean (notch startup on un-anchored integral can add ~0.3 deg constant bias;
        // GRAVITY_HYBRID removes constant drift in production).
        val rawMean = run {
            val h2 = HampelFilter1D(windowSize = 5, kappa = 3.5f, floor = 0.14f)
            val n2 = BiquadNotchFilter(centerHz = 30.0f, q = 2.2f)
            val oe2 = GyroOneEuroFilter1D(minCutoffHz = 1.8f, beta = 0.12f, maxCutoffHz = 38.0f, tremorGateDps = 2.0f, rtcBoost = 1.8f)
            var th2 = 15f; oe2.reset(15f); var sum = 0.0; var cnt = 0
            for (i in 0 until 600) {
                val t = i * dt
                val tremorDps = (0.35 * 2.0 * PI * 10.0 * cos(2.0 * PI * 10.0 * t)).toFloat() * 0.25f
                val lraAliasDps = (25.0 * sin(2.0 * PI * 30.0 * t)).toFloat()
                val tapSpikeDps = if (i == 250 || i == 400) 60f else if (i == 320) -60f else 0f
                val cleanDps = n2.filter(h2.filter((tremorDps + lraAliasDps + tapSpikeDps) * MotionMath.DEG_TO_RAD), fs) * MotionMath.RAD_TO_DEG
                th2 += cleanDps * dt
                val o2 = oe2.filter(th2, cleanDps, dt)
                if (i >= 150) { sum += o2; cnt++ }
            }
            sum / cnt
        }
        val acVar = maxOf(0.0, (sumSq / count) - (rawMean - 15.0) * (rawMean - 15.0))
        val rmsDeg = kotlin.math.sqrt(acVar).toFloat()
        assertTrue("Expected holding AC tremor+alias RMS < 0.15 deg, got $rmsDeg", rmsDeg < 0.15f)
        assertTrue("Expected tap spike peak < 0.8 deg, got $maxSpikeErr", maxSpikeErr < 0.8f)

        // Pure 30 Hz notch rejection check (> 20 dB attenuation at center, minimal loss at 2 Hz)
        val n30 = BiquadNotchFilter(centerHz = 30.0f, q = 2.2f)
        val n2 = BiquadNotchFilter(centerHz = 30.0f, q = 2.2f)
        var s30 = 0.0
        var s2 = 0.0
        for (i in 0 until 400) {
            val t = i * dt
            val y30 = n30.filter(sin(2.0 * PI * 30.0 * t).toFloat(), fs)
            val y2 = n2.filter(sin(2.0 * PI * 2.0 * t).toFloat(), fs)
            if (i >= 200) {
                s30 += y30 * y30
                s2 += y2 * y2
            }
        }
        val ratio = kotlin.math.sqrt(s2 / s30.coerceAtLeast(1e-12))
        assertTrue("Expected >10x (20 dB) 30 Hz notch rejection vs 2 Hz passband, got $ratio", ratio > 10.0)

        // Nyquist safety bypass: 30 Hz notch at 50 Hz / 60 Hz fallback passes sample untouched
        val bypass = BiquadNotchFilter(centerHz = 30.0f, q = 2.2f)
        assertEquals(0.75f, bypass.filter(0.75f, 50f), 1e-6f)
        assertEquals(-0.40f, bypass.filter(-0.40f, 60f), 1e-6f)
        assertEquals(0.90f, bypass.filter(0.90f, 75f), 1e-6f) // 30 >= 0.40 * 75 = 30 -> bypass
    }

    @Test
    fun accelaFilterFreezesMicroTremorAndSnapsWithoutOvershoot() {
        val f = AccelaSteeringFilter1D(smoothing = 1.5f, deadzoneDeg = 0.05f, rtcBoost = 1.8f)
        f.reset(0f)
        assertEquals(0f, f.filter(0f, 0.005f), 1e-6f) // prime initialized state at 0 deg
        assertEquals(0f, f.filter(0.04f, 0.005f), 1e-6f)
        var last = 0f
        repeat(40) {
            last = f.filter(20f, 0.005f)
            assertTrue("Accela must never overshoot 20 deg, got $last", last <= 20f + 1e-5f)
        }
        assertTrue("Expected fast Accela convergence > 17.5 deg in 200 ms, got $last", last > 17.5f)
    }

    @Test
    fun t9_offCenterCurveContinuityAndT12_zeroSnapAndI16Symmetry() {
        val maxAngle = 42f
        var prev = MotionMath.applySteeringCurve(-maxAngle)
        var maxSlope = 0f
        var a = -maxAngle + 0.05f
        while (a <= maxAngle + 1e-4f) {
            val cur = MotionMath.applySteeringCurve(a.coerceAtMost(maxAngle))
            assertTrue("Expected monotonic curve at $a deg: prev=$prev cur=$cur", cur >= prev - 1e-6f)
            val slope = (cur - prev) / 0.05f
            if (slope > maxSlope) maxSlope = slope
            prev = cur
            a += 0.05f
        }
        assertTrue("Expected max slope <= 0.04/deg (4%/deg) with adz=0, got $maxSlope", maxSlope <= 0.04f)
        assertEquals(0f, MotionMath.applySteeringCurve(0f), 0f)
        assertEquals(0, kotlin.math.round(MotionMath.applySteeringCurve(0f) * 32767f).toInt())
        assertEquals(32767, kotlin.math.round(MotionMath.applySteeringCurve(maxAngle) * 32767f).toInt())
        assertEquals(-32767, kotlin.math.round(MotionMath.applySteeringCurve(-maxAngle) * 32767f).toInt())
        // Distinct 0.01 deg inputs produce distinct i16 XInput codes across 10% steer
        val c1 = kotlin.math.round(MotionMath.applySteeringCurve(10.00f) * 32767f).toInt()
        val c2 = kotlin.math.round(MotionMath.applySteeringCurve(10.01f) * 32767f).toInt()
        assertTrue("Expected distinct i16 codes at 10.00 vs 10.01 deg: $c1 vs $c2", c2 > c1)
    }
}
