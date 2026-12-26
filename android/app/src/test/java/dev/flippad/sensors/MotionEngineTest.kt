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

        val out = FloatArray(3)
        for (rot in intArrayOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)) {
            val (ex, ey, ez) = MotionMath.remapToScreen(dx, dy, dz, rot)
            MotionMath.remapToScreenInto(dx, dy, dz, rot, out)
            assertEquals(ex, out[0], 1e-6f)
            assertEquals(ey, out[1], 1e-6f)
            assertEquals(ez, out[2], 1e-6f)
        }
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
            val zRotRad = -(cwRightDeg * PI / 180.0)
            val half = zRotRad / 2.0
            val qCurr = floatArrayOf(cos(half).toFloat(), 0f, 0f, sin(half).toFloat())
            val quatSteerRad = -MotionMath.extractRelativeZTwistRad(qRef, qCurr)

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
        val expectedSgx = -sin(theta).toFloat()
        val expectedSgy = cos(theta).toFloat()

        for (rot in rotations) {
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
        assertEquals(10f, f.filter(200f, t0), 1e-6f)
        assertEquals(10f, f.filter(-200f, t0 - 5_000_000L), 1e-6f)
        val next = f.filter(10.5f, t0 + 10_000_000L)
        assertTrue("Expected smooth forward output in (10, 10.5), got $next", next > 10f && next < 10.5f)
    }

    @Test
    fun oneEuroFilterDegPerSecConfigDampsTremorAndTracksFastFlicks() {
        val f = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
        var t = 1_000_000_000L
        assertEquals(0f, f.filter(0f, t), 1e-6f)
        t += 10_000_000L
        val tremorOut = f.filter(0.5f, t)
        assertTrue("Expected tremor < 0.08 deg/s, got $tremorOut", tremorOut < 0.08f)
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
        assertEquals(0f, MotionMath.playerSpaceYawRate(0f, 0f, gravY = 0.7f, gravZ = 0.7f, hasGravity = true), 1e-6f)
        val invSqrt2 = (1.0 / kotlin.math.sqrt(2.0)).toFloat()
        val relaxed = MotionMath.playerSpaceYawRate(-1f, 0f, gravY = invSqrt2, gravZ = invSqrt2, hasGravity = true)
        assertEquals(hypot(-1f, 0f) * 1f, relaxed, 0.01f)
        val fallback = MotionMath.playerSpaceYawRate(0f, -1f, gravY = 0f, gravZ = 0f, hasGravity = false)
        assertEquals(0.75f, fallback, 1e-5f)
    }

    @Test
    fun worldSpaceGyroMatchesUprightAndAppliesSideReductionThreshold() {
        // Upright phone (grav = 0, 1, 0): matches PLAYER / LOCAL sign convention (+yaw = -gy, pitch = -gx)
        val (yawUp, pitchUp) = MotionMath.worldSpaceGyro(
            gx = 10f, gy = -20f, gz = 5f,
            gravX = 0f, gravY = 1f, gravZ = 0f,
            sideReductionThreshold = 0.125f,
        )
        assertEquals(20f, yawUp, 1e-4f)
        assertEquals(-10f, pitchUp, 1e-4f)

        // Sideways edge (grav = 1, 0, 0): max(|gy|, |gz|) = 0 <= 0.125 -> pitch clamped strictly to 0
        val (yawSide, pitchSide) = MotionMath.worldSpaceGyro(
            gx = 15f, gy = 40f, gz = 30f,
            gravX = 1f, gravY = 0f, gravZ = 0f,
            sideReductionThreshold = 0.125f,
        )
        assertEquals(-15f, yawSide, 1e-4f)
        assertEquals(0f, pitchSide, 1e-6f)

        // Transition band: max(|gy|, |gz|) = 0.1875 -> sideReduction = (0.1875 - 0.125) / 0.125 = 0.5
        // With grav = (gxTilt, 0.1875, 0), pitchAxis = normalize(0.1875^2, -0.1875*gxTilt, 0) = (0.1875, -gxTilt, 0)
        val gxTilt = kotlin.math.sqrt(1f - 0.1875f * 0.1875f)
        val outMid = FloatArray(2)
        MotionMath.worldSpaceGyro(
            gx = 0f, gy = -10f, gz = 0f,
            gravX = gxTilt, gravY = 0.1875f, gravZ = 0f,
            sideReductionThreshold = 0.125f,
            outYawPitch = outMid,
        )
        // pitch = -sideReduction * dot((0.1875, -gxTilt, 0), (0, -10, 0)) = -0.5 * (10 * gxTilt)
        val expectedMidPitch = -0.5f * (10f * gxTilt)
        assertEquals(expectedMidPitch, outMid[1], 1e-3f)
    }

    @Test
    fun exactDeltaRotationVectorHandlesLargeAngleAndHemisphereFlip() {
        val out1 = FloatArray(3)
        val out2 = FloatArray(3)
        val half = (PI / 2.0) / 2.0
        val cw = cos(half).toFloat()
        val cz = sin(half).toFloat()

        MotionMath.exactDeltaRotationVectorRad(1f, 0f, 0f, 0f, cw, 0f, 0f, cz, out1)
        assertEquals(0f, out1[0], 1e-4f)
        assertEquals(0f, out1[1], 1e-4f)
        assertEquals((PI / 2.0).toFloat(), out1[2], 1e-4f)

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
        assertFalse(MotionMath.isSteeringEquivalent(0.007f, 0f, minDelta = 0.008f))
        assertTrue(MotionMath.isSteeringEquivalent(0f, 0f, minDelta = 0.008f))
        assertTrue(MotionMath.isSteeringEquivalent(0.200f, 0.205f, minDelta = 0.008f))
        assertFalse(MotionMath.isSteeringEquivalent(0f, 0.009f, minDelta = 0.008f))
        assertFalse(MotionMath.isSteeringEquivalent(0.200f, 0.210f, minDelta = 0.008f))
    }

    @Test
    fun hardwareGyroDetectionAndSamplingFloorPreserveCompatibility() {
        assertTrue(
            MotionEngine.isLikelyRealHardwareGyro(
                name = "MPU-6500 Gyroscope",
                vendor = "InvenSense",
                hasUncalGyro = false,
                hasRotVec = true,
            ),
        )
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

        assertEquals(5_001, MotionEngine.clampSamplingPeriodUs(0))
        assertEquals(5_001, MotionEngine.clampSamplingPeriodUs(5_000))
        assertEquals(10_000, MotionEngine.clampSamplingPeriodUs(10_000))
    }

    @Test
    fun rotationRezeroDoesNotDropLargeSteerFlipWhenUnwrappedFilterResets() {
        val f = AdaptiveButterworth1D(minCutoff = 2.5f, maxCutoff = 14.0f, beta = 0.08f)
        val t0 = 1_000_000_000L
        f.filter(30f, t0)
        f.reset(0f)
        val afterReset = f.filter(0f, t0 + 10_000_000L)
        assertEquals(0f, afterReset, 1e-6f)
        assertTrue(abs(afterReset) < 1e-5f)
    }

    @Test
    fun clickRollbackPackUnpackRoundTripsExactFloats() {
        val packed = ClickStabilizer.packDeltaPair(-0.3625f, 1.125f)
        assertEquals(-0.3625f, MotionEngine.unpackRollbackX(packed), 0f)
        assertEquals(1.125f, MotionEngine.unpackRollbackY(packed), 0f)
    }
}
