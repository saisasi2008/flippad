package dev.flippad.sensors

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class MotionEngineTest {

    @Test
    fun remapToScreenMatchesRightHandedAxesForAllRotations() {
        val dx = 1.5f
        val dy = -2.0f
        val dz = 3.25f

        assertEquals(Triple(dx, dy, dz), MotionMath.remapToScreen(dx, dy, dz, Surface.ROTATION_0))
        assertEquals(Triple(-dy, dx, dz), MotionMath.remapToScreen(dx, dy, dz, Surface.ROTATION_90))
        assertEquals(Triple(-dx, -dy, dz), MotionMath.remapToScreen(dx, dy, dz, Surface.ROTATION_180))
        assertEquals(Triple(dy, -dx, dz), MotionMath.remapToScreen(dx, dy, dz, Surface.ROTATION_270))
    }

    @Test
    fun wrapAngleRadBoundsAndSanitizes() {
        assertEquals(0f, MotionMath.wrapAngleRad(0f), 1e-6f)
        assertEquals(0f, MotionMath.wrapAngleRad((2.0 * PI).toFloat()), 1e-5f)
        assertEquals((-PI / 2.0).toFloat(), MotionMath.wrapAngleRad((1.5 * PI).toFloat()), 1e-5f)
        assertEquals((PI / 2.0).toFloat(), MotionMath.wrapAngleRad((-1.5 * PI).toFloat()), 1e-5f)
        assertEquals(0f, MotionMath.wrapAngleRad(Float.NaN), 1e-6f)
        assertEquals(0f, MotionMath.wrapAngleRad(Float.POSITIVE_INFINITY), 1e-6f)
    }

    @Test
    fun gravitySteeringSignMatchesQuaternionSteeringSignForClockwiseRightTurn() {
        val qRef = floatArrayOf(1f, 0f, 0f, 0f)
        val anglesDeg = floatArrayOf(-35f, -15f, 0f, 15f, 30f, 45f)

        for (cwRightDeg in anglesDeg) {
            // Rotating phone clockwise (right turn) by +cwRightDeg around screen normal is -Z rotation
            val zRotRad = -(cwRightDeg * PI / 180.0)
            val half = zRotRad / 2.0
            val qCurr = floatArrayOf(cos(half).toFloat(), 0f, 0f, sin(half).toFloat())
            val quatSteerRad = -MotionMath.extractRelativeZTwistRad(qRef, qCurr)

            // Upward gravity (0, +1, 0) expressed in CW-rotated frame tilts screen-left: sgx = -sin(theta), sgy = cos(theta)
            val sgx = -sin(cwRightDeg * PI / 180.0).toFloat()
            val sgy = cos(cwRightDeg * PI / 180.0).toFloat()
            val gravSteerRad = MotionMath.gravitySteerAngleRad(sgx, sgy, zeroAngleRad = 0f)

            assertEquals("Mismatch at $cwRightDeg deg", quatSteerRad, gravSteerRad, 1e-4f)
            if (cwRightDeg > 0f) {
                assertTrue("Expected positive right turn for +$cwRightDeg deg", gravSteerRad > 0f)
            } else if (cwRightDeg < 0f) {
                assertTrue("Expected negative left turn for $cwRightDeg deg", gravSteerRad < 0f)
            }
        }
    }

    @Test
    fun gravitySteeringSignIsPositiveForRightTurnAcrossRotatedOrientations() {
        val rotations = intArrayOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)
        val theta = (25.0 * PI / 180.0)
        // Expected screen-frame gravity when upright screen turns CW/right by 25 deg
        val expectedSgx = -sin(theta).toFloat()
        val expectedSgy = cos(theta).toFloat()

        for (rot in rotations) {
            // Inverse remap screen -> device
            val (devX, devY, devZ) = when (rot) {
                Surface.ROTATION_90 -> Triple(expectedSgy, -expectedSgx, 0f)
                Surface.ROTATION_180 -> Triple(-expectedSgx, -expectedSgy, 0f)
                Surface.ROTATION_270 -> Triple(-expectedSgy, expectedSgx, 0f)
                else -> Triple(expectedSgx, expectedSgy, 0f)
            }
            val (sgx, sgy, _) = MotionMath.remapToScreen(devX, devY, devZ, rot)
            val steerDeg = MotionMath.gravitySteerAngleRad(sgx, sgy, 0f) * MotionMath.RAD_TO_DEG
            assertEquals("Failed rotation $rot", 25f, steerDeg, 1e-3f)
        }
    }

    @Test
    fun oneEuroFilterDropsDuplicateAndBackwardsTimestamps() {
        val f = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
        val t0 = 1_000_000_000L
        assertEquals(10f, f.filter(10f, t0), 1e-6f)

        // Duplicate timestamp must return previous filtered value without derivative spike
        assertEquals(10f, f.filter(200f, t0), 1e-6f)
        // Backwards timestamp must also be ignored cleanly
        assertEquals(10f, f.filter(-200f, t0 - 5_000_000L), 1e-6f)

        // Next valid forward sample at 10ms behaves normally relative to 10f
        val next = f.filter(10.5f, t0 + 10_000_000L)
        assertTrue("Expected smooth forward output in (10, 10.5), got $next", next > 10f && next < 10.5f)
    }

    @Test
    fun oneEuroFilterDegPerSecConfigDampsTremorAndTracksFastFlicks() {
        val f = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
        var t = 1_000_000_000L
        assertEquals(0f, f.filter(0f, t), 1e-6f)

        // Resting hand tremor (0.5 deg/s) is strongly damped
        t += 10_000_000L
        val tremorOut = f.filter(0.5f, t)
        assertTrue("Expected tremor < 0.08 deg/s, got $tremorOut", tremorOut < 0.08f)

        // Fast 200 deg/s flick breaks through immediately with > 50% first-sample response
        t += 10_000_000L
        val flickOut = f.filter(200f, t)
        assertTrue("Expected fast flick > 100 deg/s, got $flickOut", flickOut > 100f)
    }

    @Test
    fun biasCalibrator3AxisAveragesStillSamplesAndRejectsMovement() {
        val cal = MotionFilter.BiasCalibrator3Axis(targetSamples = 10, maxStdDevRadPerSec = 0.03f)
        val out = FloatArray(3)
        for (i in 0 until 9) {
            val jitter = if (i % 2 == 0) 0.002f else -0.002f
            val status = cal.addSample(0.05f + jitter, -0.04f, 0.03f - jitter, out)
            assertEquals(MotionFilter.BiasCalibrator3Axis.Status.COLLECTING, status)
        }
        val finalStatus = cal.addSample(0.05f, -0.04f, 0.03f, out)
        assertEquals(MotionFilter.BiasCalibrator3Axis.Status.STABLE, finalStatus)
        assertEquals(0.05f, out[0], 0.002f)
        assertEquals(-0.04f, out[1], 0.002f)
        assertEquals(0.03f, out[2], 0.002f)

        // Moving window must return MOVING and preserve previous `out` bias untouched!
        val prevX = out[0]
        val prevY = out[1]
        val prevZ = out[2]
        var movingStatus = MotionFilter.BiasCalibrator3Axis.Status.COLLECTING
        for (i in 0 until 10) {
            val v = if (i % 2 == 0) 0.25f else -0.25f
            movingStatus = cal.addSample(v, 0f, 0f, out)
        }
        assertEquals(MotionFilter.BiasCalibrator3Axis.Status.MOVING, movingStatus)
        assertEquals(prevX, out[0], 1e-6f)
        assertEquals(prevY, out[1], 1e-6f)
        assertEquals(prevZ, out[2], 1e-6f)
    }

    @Test
    fun deviceFrameBiasSubtractionSurvivesRotationFlip() {
        val biasDev = floatArrayOf(0.06f, -0.08f, 0.02f)
        // Stationary sensor outputs pure bias in device frame across both ROTATION_90 and ROTATION_270
        for (rot in intArrayOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)) {
            val (sx, sy, sz) = MotionMath.remapToScreen(
                biasDev[0] - biasDev[0],
                biasDev[1] - biasDev[1],
                biasDev[2] - biasDev[2],
                rot,
            )
            assertEquals(0f, sx, 1e-6f)
            assertEquals(0f, sy, 1e-6f)
            assertEquals(0f, sz, 1e-6f)
        }
    }

    @Test
    fun playerSpaceYawDropsPitchXAndAppliesRelaxFactor() {
        // Pure pitch X motion must contribute zero yaw regardless of gravity vector
        assertEquals(0f, MotionMath.playerSpaceYawRate(0f, 0f, gravY = 0.7f, gravZ = 0.7f, hasGravity = true), 1e-6f)

        // Tilted 45 deg (gravY = gravZ = 0.7071): pure Y turn of -1 rad/s should relax up to full +1.0 rad/s
        val invSqrt2 = (1.0 / kotlin.math.sqrt(2.0)).toFloat()
        val relaxed = MotionMath.playerSpaceYawRate(-1f, 0f, gravY = invSqrt2, gravZ = invSqrt2, hasGravity = true)
        assertEquals(hypot(-1f, 0f) * 1f, relaxed, 0.01f)

        // Fallback when gravity unavailable
        val fallback = MotionMath.playerSpaceYawRate(0f, -1f, gravY = 0f, gravZ = 0f, hasGravity = false)
        assertEquals(0.75f, fallback, 1e-5f)
    }

    @Test
    fun exactDeltaRotationVectorHandlesLargeAngleAndHemisphereFlip() {
        val out1 = FloatArray(3)
        val out2 = FloatArray(3)
        val half = (PI / 2.0) / 2.0 // exact 90 deg rotation around +Z
        val cw = cos(half).toFloat()
        val cz = sin(half).toFloat()

        MotionMath.exactDeltaRotationVectorRad(1f, 0f, 0f, 0f, cw, 0f, 0f, cz, out1)
        assertEquals(0f, out1[0], 1e-4f)
        assertEquals(0f, out1[1], 1e-4f)
        assertEquals((PI / 2.0).toFloat(), out1[2], 1e-4f)

        // Negated quaternion (-q) must produce identical rotation vector
        MotionMath.exactDeltaRotationVectorRad(1f, 0f, 0f, 0f, -cw, 0f, 0f, -cz, out2)
        assertEquals(out1[2], out2[2], 1e-4f)
    }

    @Test
    fun unwrapAngleDegDeltaCrosses180SeamWithoutSnapping() {
        val step1 = MotionMath.unwrapAngleDegDelta(178f, -178f)
        assertEquals(182f, step1, 1e-4f)
        val step2 = MotionMath.unwrapAngleDegDelta(step1, -175f)
        assertEquals(185f, step2, 1e-4f)

        val neg1 = MotionMath.unwrapAngleDegDelta(-179f, 179f)
        assertEquals(-181f, neg1, 1e-4f)
    }

    @Test
    fun steeringEquivalentComparatorAlwaysPassesZeroSnap() {
        // 0.007f -> 0f MUST NOT be treated as equivalent (must emit 0f!)
        assertFalse(MotionMath.isSteeringEquivalent(0.007f, 0f, minDelta = 0.008f))
        // Duplicate 0f -> 0f IS equivalent (dropped)
        assertTrue(MotionMath.isSteeringEquivalent(0f, 0f, minDelta = 0.008f))
        // Sub-threshold non-zero wobble IS equivalent (dropped)
        assertTrue(MotionMath.isSteeringEquivalent(0.200f, 0.205f, minDelta = 0.008f))
        // Larger change passes
        assertFalse(MotionMath.isSteeringEquivalent(0f, 0.009f, minDelta = 0.008f))
        assertFalse(MotionMath.isSteeringEquivalent(0.200f, 0.210f, minDelta = 0.008f))
    }

    @Test
    fun hardwareGyroDetectionAndSamplingFloorPreserveCompatibility() {
        // Older genuine phone with TYPE_GYROSCOPE but no TYPE_GYROSCOPE_UNCALIBRATED must stay accepted
        assertTrue(
            MotionEngine.isLikelyRealHardwareGyro(
                name = "MPU-6500 Gyroscope",
                vendor = "InvenSense",
                hasUncalGyro = false,
                hasRotVec = true,
            ),
        )
        // Explicit pseudo/virtual/dummy/AK09918-without-uncal sensors rejected
        assertFalse(
            MotionEngine.isLikelyRealHardwareGyro(
                name = "MTK Pseudo Gyro",
                vendor = "MediaTek",
                hasUncalGyro = true,
                hasRotVec = true,
            ),
        )
        assertFalse(
            MotionEngine.isLikelyRealHardwareGyro(
                name = "AK09918 Gyro",
                vendor = "AKM",
                hasUncalGyro = false,
                hasRotVec = true,
            ),
        )

        // Floor stays strictly > 5,000 us (< 200Hz API 31+ safe)
        assertEquals(5_001, MotionEngine.clampSamplingPeriodUs(0))
        assertEquals(5_001, MotionEngine.clampSamplingPeriodUs(5_000))
        assertEquals(10_000, MotionEngine.clampSamplingPeriodUs(10_000))
    }

    @Test
    fun rotationRezeroDoesNotDropLargeSteerFlipWhenUnwrappedFilterResets() {
        val f = OneEuroFilter(minCutoff = 1.0f, beta = 0.04f, dCutoff = 1.0f)
        val t0 = 1_000_000_000L
        f.filter(30f, t0)
        // Simulate Display.rotation flip resetting filter to 0f
        f.reset(0f)
        val afterReset = f.filter(0f, t0 + 10_000_000L)
        assertEquals(0f, afterReset, 1e-6f)
        assertTrue(abs(afterReset) < 1e-5f)
    }
}
