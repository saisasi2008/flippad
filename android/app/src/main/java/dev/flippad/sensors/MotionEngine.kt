package dev.flippad.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Low-latency, zero-FPS-drop hardware motion engine for:
 * - Gyro Air-Mouse & FPS Gyro Aim (Player-Space gravity-projected yaw/roll + local pitch,
 *   One-Euro adaptive smoothing + tightening, dedicated HandlerThread off Main UI thread)
 * - Gimbal-lock-free Tilt Steering (Quaternion Swing-Twist from TYPE_GAME_ROTATION_VECTOR,
 *   or pitch-invariant atan2 gravity projection from TYPE_GRAVITY / TYPE_ACCELEROMETER)
 *
 * Automatically detects budget OEM pseudo-gyros (e.g., MediaTek AK09918-pseudo-gyro)
 * and prefers smooth sensor-fused TYPE_GAME_ROTATION_VECTOR / TYPE_GRAVITY instead.
 */
class MotionEngine(
    context: Context,
    private val filter: MotionFilter = MotionFilter(),
) : SensorEventListener {

    enum class SensorKind { NONE, GYROSCOPE, GAME_ROTATION_VECTOR, ACCELEROMETER }

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private val hardwareGyro: Sensor?
    private val gameRotSensor: Sensor?
    private val gravitySensor: Sensor?
    private val accelSensor: Sensor?
    val sensorKind: SensorKind

    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null

    private val _motionDeltas = MutableSharedFlow<Pair<Float, Float>>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val motionDeltas: Flow<Pair<Float, Float>> = _motionDeltas.asSharedFlow()

    private val _steeringAngle = MutableStateFlow(0f)
    val steeringAngle: StateFlow<Float> = _steeringAngle.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    // Adaptive One-Euro filters (zero tremor at low speed, zero lag on fast flicks/counter-steering)
    private val aimFilterX = OneEuroFilter(minCutoff = 1.5f, beta = 0.08f, dCutoff = 1.0f)
    private val aimFilterY = OneEuroFilter(minCutoff = 1.5f, beta = 0.08f, dCutoff = 1.0f)
    private val steerAngleFilter = OneEuroFilter(minCutoff = 1.0f, beta = 0.04f, dCutoff = 1.0f)

    private val calibrator = MotionFilter.BiasCalibrator(targetSamples = 25)
    @Volatile
    private var calibrationRequested = false
    @Volatile
    private var activeDeadzone: Float = filter.config.deadzone

    @Volatile
    private var lastGyroTsNs = 0L
    @Volatile
    private var lastRotTsNs = 0L
    @Volatile
    private var lastSteerEmitNs = 0L
    @Volatile
    private var lastEmittedSteer = 0f

    // Pre-allocated quaternion & gravity buffers (zero heap allocation inside onSensorChanged)
    private val qCurr = FloatArray(4)
    private val qPrev = FloatArray(4)
    private val qRef = FloatArray(4)
    private var hasPrevQuat = false
    private var hasRefQuat = false

    // Normalized gravity vector in screen-aligned coordinates for Player-Space yaw projection
    @Volatile
    private var gravX = 0f
    @Volatile
    private var gravY = 0f
    @Volatile
    private var gravZ = 1f
    @Volatile
    private var hasGravity = false

    // Filtered accelerometer gravity fallback (low-pass alpha = 0.82)
    private var lpAx = 0f
    private var lpAy = 0f
    private var lpAz = 9.81f
    private var hasLpAccel = false
    private var gravZeroAngleRad = 0f
    private var hasGravZero = false

    init {
        val rawGyro = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val uncalGyro = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
        val rotVec = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val grav = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val realGyro = isLikelyRealHardwareGyro(rawGyro, uncalGyro, rotVec)
        hardwareGyro = if (realGyro) rawGyro else null
        gameRotSensor = rotVec
        gravitySensor = grav
        accelSensor = accel

        sensorKind = when {
            hardwareGyro != null -> SensorKind.GYROSCOPE
            gameRotSensor != null -> SensorKind.GAME_ROTATION_VECTOR
            gravitySensor != null || accelSensor != null -> SensorKind.ACCELEROMETER
            else -> SensorKind.NONE
        }
    }

    private fun isLikelyRealHardwareGyro(
        gyro: Sensor?,
        uncalGyro: Sensor?,
        rotVec: Sensor?,
    ): Boolean {
        if (gyro == null) return false
        val nameVendor = "${gyro.name} ${gyro.vendor}".lowercase()
        if (nameVendor.contains("pseudo") ||
            nameVendor.contains("virtual") ||
            nameVendor.contains("dummy") ||
            nameVendor.contains("emulat")
        ) {
            return false
        }
        // On some budget MediaTek phones, TYPE_GYROSCOPE_UNCALIBRATED is absent when emulated
        if (uncalGyro == null && rotVec != null) {
            return false
        }
        return true
    }

    val isAvailable: Boolean
        get() = sensorKind != SensorKind.NONE

    fun updateConfig(
        sensitivity: Float,
        deadzone: Float,
        antiDeadzone: Float = filter.config.antiDeadzone,
        exponent: Float = filter.config.exponent,
    ) {
        activeDeadzone = deadzone.coerceIn(0f, 0.35f)
        filter.config = filter.config.copy(
            sensitivity = sensitivity,
            deadzone = deadzone,
            antiDeadzone = antiDeadzone,
            exponent = exponent,
        )
    }

    /**
     * Starts sensor streaming on a dedicated background HandlerThread at 100Hz (10,000 us,
     * safely <= 200Hz so Android 12+ never throws SecurityException without HIGH_SAMPLING_RATE_SENSORS).
     */
    fun start(samplingPeriodUs: Int = 10_000) {
        val mgr = sensorManager ?: return
        if (!isAvailable || _isRunning.value) return

        val thread = sensorThread ?: HandlerThread(
            "FlipPad-Sensors",
            Process.THREAD_PRIORITY_MORE_FAVORABLE,
        ).also {
            it.start()
            sensorThread = it
            sensorHandler = Handler(it.looper)
        }
        val handler = sensorHandler ?: Handler(thread.looper).also { sensorHandler = it }

        resetInternalState()

        val period = samplingPeriodUs.coerceAtLeast(5_000)
        when (sensorKind) {
            SensorKind.GYROSCOPE -> {
                hardwareGyro?.let { mgr.registerListener(this, it, period, 0, handler) }
                // Register game rotation vector (or gravity/accel) alongside gyro for absolute tilt steering + Player Space
                val attSensor = gameRotSensor ?: gravitySensor ?: accelSensor
                attSensor?.let { mgr.registerListener(this, it, 16_000, 0, handler) }
            }
            SensorKind.GAME_ROTATION_VECTOR -> {
                gameRotSensor?.let { mgr.registerListener(this, it, period, 0, handler) }
            }
            SensorKind.ACCELEROMETER -> {
                val tiltSensor = gravitySensor ?: accelSensor
                tiltSensor?.let { mgr.registerListener(this, it, period, 0, handler) }
            }
            SensorKind.NONE -> return
        }
        _isRunning.value = true
    }

    fun stop() {
        val mgr = sensorManager
        if (mgr != null && _isRunning.value) {
            mgr.unregisterListener(this)
        }
        _isRunning.value = false
        resetInternalState()
        _steeringAngle.value = 0f
    }

    fun calibrate() {
        val action = Runnable {
            calibrator.reset()
            calibrationRequested = true
            hasRefQuat = false
            hasPrevQuat = false
            hasGravZero = false
            aimFilterX.reset(0f)
            aimFilterY.reset(0f)
            steerAngleFilter.reset(0f)
            lastEmittedSteer = 0f
            _steeringAngle.value = 0f
        }
        val handler = sensorHandler
        if (_isRunning.value && handler != null) {
            handler.post(action)
        } else {
            action.run()
        }
    }

    fun release() {
        stop()
        sensorThread?.quitSafely()
        sensorThread = null
        sensorHandler = null
    }

    private fun resetInternalState() {
        lastGyroTsNs = 0L
        lastRotTsNs = 0L
        lastSteerEmitNs = 0L
        lastEmittedSteer = 0f
        hasPrevQuat = false
        hasRefQuat = false
        hasGravity = false
        hasLpAccel = false
        hasGravZero = false
        aimFilterX.reset(0f)
        aimFilterY.reset(0f)
        steerAngleFilter.reset(0f)
        calibrator.reset()
    }

    private fun currentDisplayRotation(): Int {
        return runCatching {
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        }.getOrDefault(Surface.ROTATION_0)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> handleHardwareGyro(event)
            Sensor.TYPE_GAME_ROTATION_VECTOR -> handleGameRotationVector(event)
            Sensor.TYPE_GRAVITY -> handleGravityVector(event, isRawAccel = false)
            Sensor.TYPE_ACCELEROMETER -> handleGravityVector(event, isRawAccel = true)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) {
            lastEmittedSteer = 0f
            _steeringAngle.value = 0f
        }
    }

    private fun handleHardwareGyro(event: SensorEvent) {
        if (event.values.size < 3) return
        val rot = currentDisplayRotation()
        // Remap device angular velocity (rad/s) into current screen coordinates
        val (sx, sy, sz) = MotionMath.remapToScreen(
            event.values[0],
            event.values[1],
            event.values[2],
            rot,
        )

        // Player-Space yaw (combines screen Y-yaw and Z-roll guided by gravity) + pure local pitch (sx)
        val rawYawRate: Float = if (hasGravity) {
            val worldYaw = sy * gravY + sz * gravZ
            val combinedMag = hypot(sy, sz)
            // yawRelaxFactor = 1.41f (+/-45 deg freedom buffer from GyroWiki / GamepadMotionHelpers)
            val playerYaw = sign(worldYaw) * min(abs(worldYaw) * 1.41f, combinedMag)
            -playerYaw
        } else {
            // Fallback when gravity not yet sampled: blend Z and Y cleanly
            -(sz * 0.75f + sy * 0.66f)
        }
        val rawPitchRate = -sx

        if (calibrationRequested) {
            lastGyroTsNs = event.timestamp
            val bias = calibrator.addSample(rawYawRate, rawPitchRate)
            if (bias != null) {
                filter.setCalibrationOffset(bias.first, bias.second)
                calibrationRequested = false
            }
            return
        }

        val prevTs = lastGyroTsNs
        lastGyroTsNs = event.timestamp
        if (prevTs == 0L) return
        val dt = ((event.timestamp - prevTs) * 1e-9f).coerceIn(0.001f, 0.1f)

        val calYaw = rawYawRate - filter.offsetX
        val calPitch = rawPitchRate - filter.offsetY

        // Adaptive One-Euro filtering (zero jitter at rest, zero lag on flicks)
        val smoothYaw = aimFilterX.filter(calYaw, event.timestamp)
        val smoothPitch = aimFilterY.filter(calPitch, event.timestamp)

        // Tightening threshold (smooth quadratic damping below threshold instead of hard cutoff snap)
        val tightThreshold = activeDeadzone.coerceIn(0f, 0.25f) * 1.5f
        val (ty, tp) = MotionMath.applyTightening(smoothYaw, smoothPitch, tightThreshold)

        // Emit angular displacement in degrees (unclamped so fast 180-deg flicks never hit a ceiling!)
        val degX = ty * dt * (180f / PI.toFloat())
        val degY = tp * dt * (180f / PI.toFloat())
        if (abs(degX) > 1e-4f || abs(degY) > 1e-4f) {
            _motionDeltas.tryEmit(degX to degY)
        }
    }

    private fun handleGameRotationVector(event: SensorEvent) {
        SensorManager.getQuaternionFromVector(qCurr, event.values)
        val rot = currentDisplayRotation()

        // Extract gravity vector in device coords from unit quaternion [w, x, y, z]:
        // World +Z (up) rotated into device frame -> normalize to screen coords for Player Space
        val qw = qCurr[0]; val qx = qCurr[1]; val qy = qCurr[2]; val qz = qCurr[3]
        val devGx = 2f * (qx * qz - qw * qy)
        val devGy = 2f * (qy * qz + qw * qx)
        val devGz = qw * qw - qx * qx - qy * qy + qz * qz
        val (sgx, sgy, sgz) = MotionMath.remapToScreen(devGx, devGy, devGz, rot)
        val gNorm = sqrt(sgx * sgx + sgy * sgy + sgz * sgz).coerceAtLeast(1e-4f)
        gravX = sgx / gNorm
        gravY = sgy / gNorm
        gravZ = sgz / gNorm
        hasGravity = true

        // 1-tap Recenter reference quaternion
        if (!hasRefQuat || (calibrationRequested && hardwareGyro == null)) {
            System.arraycopy(qCurr, 0, qRef, 0, 4)
            hasRefQuat = true
            if (hardwareGyro == null) {
                System.arraycopy(qCurr, 0, qPrev, 0, 4)
                hasPrevQuat = true
                lastRotTsNs = event.timestamp
                calibrationRequested = false
                steerAngleFilter.reset(0f)
                emitSteeringThrottled(0f, event.timestamp)
                return
            }
        }

        // Gimbal-lock-free Tilt Steering via Quaternion Swing-Twist around screen-normal Z axis
        val twistRad = MotionMath.extractRelativeZTwistRad(qRef, qCurr)
        val rawDeg = -twistRad * (180f / PI.toFloat())
        val filteredDeg = steerAngleFilter.filter(rawDeg, event.timestamp)
        val steer = MotionMath.applySteeringCurve(
            angleDeg = filteredDeg,
            maxAngleDeg = 38f,
            deadzoneDeg = 2.5f,
            exponent = 1.35f,
        )
        emitSteeringThrottled(steer, event.timestamp)

        // If no real hardware gyro exists (e.g. pseudo-gyro), derive smooth gyro aim
        // from quaternion incremental delta qDelta = qPrev* x qCurr (zero gimbal lock!)
        if (hardwareGyro == null) {
            if (!hasPrevQuat) {
                System.arraycopy(qCurr, 0, qPrev, 0, 4)
                hasPrevQuat = true
                lastRotTsNs = event.timestamp
                return
            }
            // Enforce hemisphere continuity so q and -q never flip signs
            val dot = qPrev[0] * qw + qPrev[1] * qx + qPrev[2] * qy + qPrev[3] * qz
            val signFlip = if (dot < 0f) -1f else 1f
            val cw = qw * signFlip; val cx = qx * signFlip; val cy = qy * signFlip; val cz = qz * signFlip

            // qDelta = qPrev* * qCurr -> small-angle rotation vector in device coords ≈ 2 * (dx, dy, dz) rad
            val pw = qPrev[0]; val px = -qPrev[1]; val py = -qPrev[2]; val pz = -qPrev[3]
            val dqx = pw * cx + px * cw + py * cz - pz * cy
            val dqy = pw * cy - px * cz + py * cw + pz * cx
            val dqz = pw * cz + px * cy - py * cx + pz * cw
            System.arraycopy(qCurr, 0, qPrev, 0, 4)

            val prevTs = lastRotTsNs
            lastRotTsNs = event.timestamp
            if (prevTs == 0L) return
            val dt = ((event.timestamp - prevTs) * 1e-9f).coerceIn(0.001f, 0.1f)

            val (dsx, dsy, dsz) = MotionMath.remapToScreen(2f * dqx, 2f * dqy, 2f * dqz, rot)
            val rateYaw = -(dsy * gravY + dsz * gravZ) / dt
            val ratePitch = -dsx / dt

            val smoothYaw = aimFilterX.filter(rateYaw, event.timestamp)
            val smoothPitch = aimFilterY.filter(ratePitch, event.timestamp)
            val tightThreshold = activeDeadzone.coerceIn(0f, 0.25f) * 1.5f
            val (ty, tp) = MotionMath.applyTightening(smoothYaw, smoothPitch, tightThreshold)

            val degX = ty * dt * (180f / PI.toFloat())
            val degY = tp * dt * (180f / PI.toFloat())
            if (abs(degX) > 1e-4f || abs(degY) > 1e-4f) {
                _motionDeltas.tryEmit(degX to degY)
            }
        }
    }

    private fun handleGravityVector(event: SensorEvent, isRawAccel: Boolean) {
        if (event.values.size < 3) return
        val gx: Float
        val gy: Float
        val gz: Float
        if (isRawAccel) {
            if (!hasLpAccel) {
                lpAx = event.values[0]; lpAy = event.values[1]; lpAz = event.values[2]
                hasLpAccel = true
            } else {
                val alpha = 0.82f
                lpAx = alpha * lpAx + (1f - alpha) * event.values[0]
                lpAy = alpha * lpAy + (1f - alpha) * event.values[1]
                lpAz = alpha * lpAz + (1f - alpha) * event.values[2]
            }
            gx = lpAx; gy = lpAy; gz = lpAz
        } else {
            gx = event.values[0]; gy = event.values[1]; gz = event.values[2]
        }

        val rot = currentDisplayRotation()
        val (sgx, sgy, sgz) = MotionMath.remapToScreen(gx, gy, gz, rot)
        val gNorm = sqrt(sgx * sgx + sgy * sgy + sgz * sgz).coerceAtLeast(1e-4f)
        gravX = sgx / gNorm
        gravY = sgy / gNorm
        gravZ = sgz / gNorm
        hasGravity = true

        // If TYPE_GAME_ROTATION_VECTOR is already driving steering, only update gravity for Player Space
        if (gameRotSensor != null) return

        // Pitch-invariant gravity-plane projection: atan2(sgx, sgy) cancels cos(pitch)!
        val planeMag = hypot(sgx, sgy)
        if (planeMag < 1.5f) {
            // Flat-on-table singularity guard: hold steady instead of snapping atan2
            return
        }
        val rawAngleRad = atan2(sgx.toDouble(), sgy.toDouble()).toFloat()
        if (!hasGravZero || calibrationRequested) {
            gravZeroAngleRad = rawAngleRad
            hasGravZero = true
            if (hardwareGyro == null) calibrationRequested = false
            steerAngleFilter.reset(0f)
            emitSteeringThrottled(0f, event.timestamp)
            return
        }

        val relRad = MotionMath.wrapAngleRad(rawAngleRad - gravZeroAngleRad)
        val filteredDeg = steerAngleFilter.filter(relRad * (180f / PI.toFloat()), event.timestamp)
        val steer = MotionMath.applySteeringCurve(
            angleDeg = filteredDeg,
            maxAngleDeg = 38f,
            deadzoneDeg = 2.5f,
            exponent = 1.35f,
        )
        emitSteeringThrottled(steer, event.timestamp)

        // Fallback air-mouse only if no gyro AND no game rotation vector
        if (hardwareGyro == null) {
            if (abs(steer) > 0.02f) {
                _motionDeltas.tryEmit((steer * 0.45f) to 0f)
            }
        }
    }

    /**
     * Caps steering StateFlow UI emissions to ~60Hz (16ms) so Compose never recomposes faster
     * than display refresh, while always emitting exact 0f immediately when centered.
     */
    private fun emitSteeringThrottled(steer: Float, timestampNs: Long) {
        val clamped = steer.coerceIn(-1f, 1f)
        val isZeroSnap = clamped == 0f && lastEmittedSteer != 0f
        val elapsedNs = timestampNs - lastSteerEmitNs
        if (isZeroSnap || (elapsedNs >= 16_000_000L && abs(clamped - lastEmittedSteer) >= 0.004f)) {
            lastSteerEmitNs = timestampNs
            lastEmittedSteer = clamped
            _steeringAngle.value = clamped
        }
    }
}
