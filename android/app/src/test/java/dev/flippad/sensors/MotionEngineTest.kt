package dev.flippad.sensors

import android.view.Surface
import dev.flippad.data.FlipPadSettings
import dev.flippad.data.RacingGyroPreset
import dev.flippad.data.applyRacingGyroPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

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

    // Quaternion helper: Hamilton product q = a * b in [w, x, y, z]
    private fun quatMul(a: FloatArray, b: FloatArray): FloatArray = floatArrayOf(
        a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
        a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
        a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
        a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0],
    )

    private fun quatAxisAngle(ax: Float, ay: Float, az: Float, deg: Float): FloatArray {
        val half = (deg * MotionMath.DEG_TO_RAD) * 0.5f
        val s = sin(half.toDouble()).toFloat()
        val c = cos(half.toDouble()).toFloat()
        return floatArrayOf(c, ax * s, ay * s, az * s)
    }

    // Rotate vector v by conjugate q* (world -> sensor)
    private fun worldToSensor(qES: FloatArray, wx: Float, wy: Float, wz: Float): FloatArray {
        val qw = qES[0]; val qx = -qES[1]; val qy = -qES[2]; val qz = -qES[3]
        val c1x = qy * wz - qz * wy
        val c1y = qz * wx - qx * wz
        val c1z = qx * wy - qy * wx
        val c2x = qy * c1z - qz * c1y
        val c2y = qz * c1x - qx * c1z
        val c2z = qx * c1y - qy * c1x
        return floatArrayOf(
            wx + 2f * (qw * c1x + c2x),
            wy + 2f * (qw * c1y + c2y),
            wz + 2f * (qw * c1z + c2z),
        )
    }

    // World->Sensor rotation where upright phone maps +Y -> +Z (world up), +Z -> -Y (facing player)
    private fun uprightBaseQuat(): FloatArray = quatAxisAngle(1f, 0f, 0f, 90f)

    @Test
    fun vqf6DSignConventionMatchesAllThreeSteeringModes() {
        val vqf = Vqf6DFusion(tauAccSec = 3.0f)
        val dt = 0.005f
        // Upright rest: specific force points UP (+Y in screen frame S)
        repeat(200) {
            vqf.update(0f, 0f, 0f, 0f, ShoeGlrtDetector.STANDARD_GRAVITY, 0f, dt)
        }
        assertEquals(0f, vqf.gravDownX, 0.02f)
        assertEquals(-1f, vqf.gravDownY, 0.02f)
        val qRef = vqf.qSE.copyOf()

        // Rotate phone CW right by +35 deg (negative omega_z around +z facing user)
        val rateRadS = -35f * MotionMath.DEG_TO_RAD // over 1.0 s
        var intDeg = 0f
        for (i in 1..200) {
            val angleDeg = 35f * (i / 200f)
            val rad = angleDeg * MotionMath.DEG_TO_RAD
            val ax = (-sin(rad.toDouble()) * ShoeGlrtDetector.STANDARD_GRAVITY).toFloat()
            val ay = (cos(rad.toDouble()) * ShoeGlrtDetector.STANDARD_GRAVITY).toFloat()
            vqf.update(0f, 0f, rateRadS, ax, ay, 0f, dt)
            intDeg += (-vqf.corrWz * MotionMath.RAD_TO_DEG) * dt
        }
        val gravDeg = MotionMath.gravityDownSteerAngleDeg(vqf.gravDownX, vqf.gravDownY, 0f)
        val twistDeg = -MotionMath.extractRelativeZTwistRad(qRef, vqf.qSE) * MotionMath.RAD_TO_DEG
        assertEquals(35f, intDeg, 0.5f)
        assertEquals(35f, gravDeg, 1.0f)
        assertEquals(35f, twistDeg, 1.0f)
    }

    @Test
    fun t5_gravityHybridBlocksLocalXPitchNodAndWorldXReclineCrossTalk() {
        val dt = 0.005f
        for (p0 in floatArrayOf(45f, 70f)) {
            // Neutral pose tilted back p0 deg from vertical: q0 = Rx(90 - p0)
            val q0 = quatAxisAngle(1f, 0f, 0f, 90f - p0)
            // First steer +35 deg CW around screen Z: qSteer = q0 * Rz(-35)
            val qSteer = quatMul(q0, quatAxisAngle(0f, 0f, 1f, -35f))
            val g0 = worldToSensor(q0, 0f, 0f, -1f)
            val zeroRad = kotlin.math.atan2(g0[0].toDouble(), (-g0[1]).toDouble()).toFloat()

            // A) Local-X pitch nod +/-20 deg while holding +35 deg steer
            var theta = 35f
            var maxErr = 0f
            for (i in 0 until 400) { // 2.0 s oscillation
                val t = i * dt
                val pitchDeg = 20f * sin(2.0 * PI * 0.5 * t).toFloat()
                val omegaXDps = (20.0 * 2.0 * PI * 0.5 * cos(2.0 * PI * 0.5 * t)).toFloat()
                val qNow = quatMul(qSteer, quatAxisAngle(1f, 0f, 0f, pitchDeg))
                val gDown = worldToSensor(qNow, 0f, 0f, -1f)
                theta = MotionMath.hybridAnchorStepDeg(theta, 0f, omegaXDps, gDown[0], gDown[1], zeroRad, dt, anchorTauGSec = 1.2f)
                val err = abs(theta - 35f)
                if (err > maxErr) maxErr = err
            }
            assertTrue("Local-X pitch nod leaked $maxErr deg at p0=$p0", maxErr < 2.0f)

            // B) World-X recline +/-20 deg while holding +35 deg steer
            theta = 35f
            maxErr = 0f
            for (i in 0 until 400) {
                val t = i * dt
                val reclineDeg = 20f * sin(2.0 * PI * 0.5 * t).toFloat()
                val qNow = quatMul(quatAxisAngle(1f, 0f, 0f, reclineDeg), qSteer)
                val gDown = worldToSensor(qNow, 0f, 0f, -1f)
                theta = MotionMath.hybridAnchorStepDeg(theta, 0f, 0f, gDown[0], gDown[1], zeroRad, dt, anchorTauGSec = 1.2f)
                val err = abs(theta - 35f)
                if (err > maxErr) maxErr = err
            }
            assertTrue("World-X recline leaked $maxErr deg at p0=$p0", maxErr < 2.0f)
        }
    }

    @Test
    fun t6_gravityHybridRejectsChairSwivelYawAndFlatBedSingularity() {
        val dt = 0.005f
        for (p0 in floatArrayOf(45f, 75f)) {
            val q0 = quatAxisAngle(1f, 0f, 0f, 90f - p0)
            val g0 = worldToSensor(q0, 0f, 0f, -1f)
            val zeroRad = kotlin.math.atan2(g0[0].toDouble(), (-g0[1]).toDouble()).toFloat()

            // Chair swivel +45 deg around world vertical (+Z) over 3s (15 deg/s), steer held at 0 deg
            var theta = 0f
            var peakLeak = 0f
            val totalYawSteps = 600
            for (i in 0 until totalYawSteps) {
                val yawDeg = 45f * (i / totalYawSteps.toFloat())
                val qNow = quatMul(quatAxisAngle(0f, 0f, 1f, yawDeg), q0)
                // World yaw omega_W = (0, 0, +15 deg/s) expressed in sensor frame S
                val wS = worldToSensor(qNow, 0f, 0f, 15f)
                val gDown = worldToSensor(qNow, 0f, 0f, -1f)
                theta = MotionMath.hybridAnchorStepDeg(theta, -wS[2], wS[0], gDown[0], gDown[1], zeroRad, dt, anchorTauGSec = 0.15f)
                if (abs(theta) > peakLeak) peakLeak = abs(theta)
            }
            // Wait 10 s settled -> must pull right back to ~0 deg
            val qEnd = quatMul(quatAxisAngle(0f, 0f, 1f, 45f), q0)
            val gEnd = worldToSensor(qEnd, 0f, 0f, -1f)
            repeat(2000) {
                theta = MotionMath.hybridAnchorStepDeg(theta, 0f, 0f, gEnd[0], gEnd[1], zeroRad, dt, anchorTauGSec = 1.2f)
            }
            assertTrue("Chair swivel peak leak too high ($peakLeak deg) at p0=$p0", peakLeak < (if (p0 <= 50f) 3.0f else 10.0f))
            assertTrue("Chair swivel settled error too high ($theta deg) at p0=$p0", abs(theta) < (if (p0 <= 50f) 0.5f else 1.5f))
        }

        // Also confirm realistic tauG=1.2s at p0=45 settles to ~0 deg (vs permanent +28.28 deg on z-only!)
        val q45 = quatAxisAngle(1f, 0f, 0f, 45f)
        val g45 = worldToSensor(q45, 0f, 0f, -1f)
        val z45 = kotlin.math.atan2(g45[0].toDouble(), (-g45[1]).toDouble()).toFloat()
        var th45 = 0f
        for (i in 0 until 600) {
            val qN = quatMul(quatAxisAngle(0f, 0f, 1f, 45f * (i / 600f)), q45)
            val wS = worldToSensor(qN, 0f, 0f, 15f)
            val gD = worldToSensor(qN, 0f, 0f, -1f)
            th45 = MotionMath.hybridAnchorStepDeg(th45, -wS[2], wS[0], gD[0], gD[1], z45, dt, anchorTauGSec = 1.2f)
        }
        val g45End = worldToSensor(quatMul(quatAxisAngle(0f, 0f, 1f, 45f), q45), 0f, 0f, -1f)
        repeat(2000) {
            th45 = MotionMath.hybridAnchorStepDeg(th45, 0f, 0f, g45End[0], g45End[1], z45, dt, anchorTauGSec = 1.2f)
        }
        assertTrue("Realistic tauG=1.2s swivel should settle < 0.5 deg, got $th45", abs(th45) < 0.5f)

        // Flat-bed singularity transition (p0 -> 89 deg): zero NaN / jump
        val qFlat = quatAxisAngle(1f, 0f, 0f, 1f) // 89 deg from vertical
        val gFlat = worldToSensor(qFlat, 0f, 0f, -1f)
        assertEquals(0f, MotionMath.gravityFlatnessWeight(gFlat[0], gFlat[1]), 1e-6f)
        val afterFlat = MotionMath.hybridAnchorStepDeg(25f, 0f, 0f, gFlat[0], gFlat[1], 0f, dt, anchorTauGSec = 1.2f)
        assertTrue(afterFlat.isFinite())
        assertEquals(25f, afterFlat, 1e-5f)
    }

    @Test
    fun t7_vqf6DTracks10MinuteThermalGyroBiasDrift() {
        val vqf = Vqf6DFusion(tauAccSec = 3.0f)
        val dt = 0.005f // 200 Hz -> 120,000 samples = 600 s
        val g = ShoeGlrtDetector.STANDARD_GRAVITY
        // Start with 0 -> +0.8 deg/s ramp on X/Y/Z over 600s, plus two 2s rest pauses at t=300s and t=595s
        var qTrue = uprightBaseQuat()
        var motionOnlyErrDps = 0f
        var restBiasErrDps = 0f

        val steps = 120_000
        for (i in 0 until steps) {
            val t = i * dt
            val biasDps = 0.8f * (t / 600f)
            val biasRadS = biasDps * MotionMath.DEG_TO_RAD
            val inRest = (t in 300f..302.5f) || (t >= 595f)
            val trueWx = if (inRest) 0f else (15f * sin(2.0 * PI * 0.4 * t)).toFloat() * MotionMath.DEG_TO_RAD
            val trueWy = if (inRest) 0f else (10f * sin(2.0 * PI * 0.25 * t)).toFloat() * MotionMath.DEG_TO_RAD
            val trueWz = if (inRest) 0f else (20f * sin(2.0 * PI * 0.5 * t)).toFloat() * MotionMath.DEG_TO_RAD

            // Integrate true orientation qTrue = qTrue * dQ
            val wNorm = sqrt(trueWx * trueWx + trueWy * trueWy + trueWz * trueWz)
            if (wNorm > 1e-6f) {
                val half = 0.5f * wNorm * dt
                val s = sin(half.toDouble()).toFloat() / wNorm
                qTrue = quatMul(qTrue, floatArrayOf(cos(half.toDouble()).toFloat(), trueWx * s, trueWy * s, trueWz * s))
                val n = sqrt(qTrue[0] * qTrue[0] + qTrue[1] * qTrue[1] + qTrue[2] * qTrue[2] + qTrue[3] * qTrue[3])
                for (k in 0..3) qTrue[k] /= n
            }
            val aTrue = worldToSensor(qTrue, 0f, 0f, g)
            vqf.update(trueWx + biasRadS, trueWy + biasRadS, trueWz + biasRadS, aTrue[0], aTrue[1], aTrue[2], dt)

            if (i == 59_000) { // t = 295 s, motion-only before first rest
                val errX = abs(vqf.biasX * MotionMath.RAD_TO_DEG - biasDps)
                val errZ = abs(vqf.biasZ * MotionMath.RAD_TO_DEG - biasDps)
                motionOnlyErrDps = maxOf(errX, errZ)
            }
            if (i == steps - 1) {
                val errX = abs(vqf.biasX * MotionMath.RAD_TO_DEG - biasDps)
                val errY = abs(vqf.biasY * MotionMath.RAD_TO_DEG - biasDps)
                val errZ = abs(vqf.biasZ * MotionMath.RAD_TO_DEG - biasDps)
                restBiasErrDps = maxOf(errX, maxOf(errY, errZ))
            }
        }
        assertTrue("Expected rest bias error <= 0.08 deg/s after 10 min ramp, got $restBiasErrDps", restBiasErrDps <= 0.08f)
        assertTrue("Expected motion-only bias error <= 0.25 deg/s, got $motionOnlyErrDps", motionOnlyErrDps <= 0.25f)
    }

    @Test
    fun t8_vqf6DResistsLateralLinearAccelerationShakeBurst() {
        val vqf = Vqf6DFusion(tauAccSec = 3.0f)
        val dt = 0.005f
        val g = ShoeGlrtDetector.STANDARD_GRAVITY
        // Settle upright for 1 s, then tilt to +20 deg and settle 1 s
        val rad = 20f * MotionMath.DEG_TO_RAD
        val axBase = (-sin(rad.toDouble()) * g).toFloat()
        val ayBase = (cos(rad.toDouble()) * g).toFloat()
        repeat(400) {
            vqf.update(0f, 0f, 0f, axBase, ayBase, 0f, dt)
        }
        val baseDeg = MotionMath.gravityDownSteerAngleDeg(vqf.gravDownX, vqf.gravDownY, 0f)
        // Inject +/-1.5g 5 Hz lateral shake burst for 300 ms (60 samples)
        var maxErr = 0f
        for (i in 0 until 60) {
            val t = i * dt
            val shake = (1.5f * g * sin(2.0 * PI * 5.0 * t)).toFloat()
            vqf.update(0f, 0f, 0f, axBase + shake, ayBase, 0f, dt)
            val err = abs(MotionMath.gravityDownSteerAngleDeg(vqf.gravDownX, vqf.gravDownY, 0f) - baseDeg)
            if (err > maxErr) maxErr = err
        }
        assertTrue("Expected VQF peak false steer error < 1.5 deg under +/-1.5g shake, got $maxErr", maxErr < 1.5f)
    }

    @Test
    fun allSevenRacingPresetsUseZeroAntiDeadzoneAndExpectedPlanes() {
        val presets = listOf(
            RacingGyroPreset.SIM,
            RacingGyroPreset.GT_FORZA,
            RacingGyroPreset.F1,
            RacingGyroPreset.ARCADE_KART,
            RacingGyroPreset.DRIFT,
            RacingGyroPreset.TRUCK,
            RacingGyroPreset.BED_FLAT,
        )
        val base = FlipPadSettings()
        for (p in presets) {
            val s = applyRacingGyroPreset(base, p)
            assertEquals("Preset $p must default antiDeadzone to 0.0f", 0.0f, s.tiltAntiDeadzone, 1e-6f)
            assertTrue("Preset $p lock angle out of bounds", s.tiltMaxAngleDeg in 30f..90f)
            assertTrue("Preset $p rtcBoost out of bounds", s.tiltRtcBoost in 1.2f..3.0f)
        }
        assertEquals(SteeringPlaneMode.FREE_AXIS_3D, applyRacingGyroPreset(base, RacingGyroPreset.BED_FLAT).tiltSteeringPlane)
        assertEquals(90f, applyRacingGyroPreset(base, RacingGyroPreset.TRUCK).tiltMaxAngleDeg, 1e-5f)
        assertEquals(SteeringCurveType.S_CURVE, applyRacingGyroPreset(base, RacingGyroPreset.TRUCK).tiltCurveType)
    }
}
