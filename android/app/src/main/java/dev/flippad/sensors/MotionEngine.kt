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
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Low-latency hardware motion engine for:
 * - Gyro Air-Mouse & FPS Gyro Aim (Player-Space gravity-projected yaw + local pitch in deg/s,
 *   3-axis device-frame stillness-gated bias calibration, One-Euro adaptive smoothing + tightening,
 *   zero-boxing primitive listener on dedicated HandlerThread off Main UI thread)
 * - Gimbal-lock-free Tilt Steering (Quaternion Swing-Twist from TYPE_GAME_ROTATION_VECTOR,
 *   or pitch-invariant negated atan2 gravity projection from TYPE_GRAVITY / TYPE_ACCELEROMETER)
 *
 * Strictly splits air-mouse availability (`hardwareGyro || gameRotSensor`) from tilt-steering
 * availability (`gameRotSensor || gravitySensor || accelSensor`) so accelerometer-only devices
 * never advertise or emit broken horizontal-only air-mouse deltas.
 */
class MotionEngine(
    context: Context,
    private val filter: MotionFilter = MotionFilter(),
) : SensorEventListener {

    enum class SensorKind(val label: String) {
        NONE("NO SENSOR"),
        GYROSCOPE("GYROSCOPE"),
        GAME_ROTATION_VECTOR("ROT VECTOR"),
        ACCELEROMETER("TILT-ONLY"),
    }

    enum class SensorHealth(val label: String) {
        NO_SENSOR("NO SENSOR"),
        REGISTER_FAILED("REG FAIL"),
        UNRELIABLE("UNRELIABLE"),
        NO_DATA("STALLED"),
        CALIBRATING("CALIBRATING"),
        OK("OK"),
    }

    enum class CalibrationEvent {
        DONE,
        MOVED_ABORTED,
        RECENTERED,
    }

    /** Zero-boxing primitive callback invoked directly on the `FlipPad-Sensors` HandlerThread. */
    fun interface MotionDeltaListener {
        fun onMotionDelta(degX: Float, degY: Float)
    }

    /** Zero-boxing direct steering callback bypassing Main UI thread & Compose VSync (~16-33ms faster). */
    fun interface SteeringListener {
        fun onSteering(steer: Float, angleDeg: Float)
    }

    fun interface CalibrationListener {
        fun onCalibrationEvent(event: CalibrationEvent)
    }

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private val hardwareGyro: Sensor?
    private val gameRotSensor: Sensor?
    private val gravitySensor: Sensor?
    private val accelSensor: Sensor?
    val sensorKind: SensorKind

    val airMouseAvailable: Boolean
        get() = hardwareGyro != null || gameRotSensor != null

    val tiltSteeringAvailable: Boolean
        get() = gameRotSensor != null || gravitySensor != null || accelSensor != null

    val isAvailable: Boolean
        get() = airMouseAvailable || tiltSteeringAvailable

    private val lifecycleLock = Any()
    private val stateLock = Any()

    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null
    private var activeAirMouse = false
    private var activeTiltSteering = false

    @Volatile
    private var deltaListener: MotionDeltaListener? = null

    @Volatile
    private var steeringListener: SteeringListener? = null

    @Volatile
    private var calibrationListener: CalibrationListener? = null

    private val _steeringAngle = MutableStateFlow(0f)
    val steeringAngle: StateFlow<Float> = _steeringAngle.asStateFlow()

    private val _steeringAngleDeg = MutableStateFlow(0f)
    val steeringAngleDeg: StateFlow<Float> = _steeringAngleDeg.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _sensorHealth = MutableStateFlow(SensorHealth.NO_SENSOR)
    val sensorHealth: StateFlow<SensorHealth> = _sensorHealth.asStateFlow()

    // One-Euro filters tuned for deg/s angular velocity (Casiez CHI 2012 + GyroWiki):
    // low minCutoff kills resting tremor; moderate beta locks near 1:1 on fast flicks.
    private val aimFilterX = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
    private val aimFilterY = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
    private val steerAngleFilter = OneEuroFilter(minCutoff = 1.2f, beta = 0.03f, dCutoff = 1.0f)

    // 3-axis raw device-frame gyro bias calibrator (rad/s) with stillness variance gate
    private val calibrator = MotionFilter.BiasCalibrator3Axis(
        targetSamples = CALIBRATION_SAMPLE_COUNT,
        maxStdDevRadPerSec = CALIBRATION_MAX_STDDEV_RAD_S,
    )
    private val gyroBiasDev = FloatArray(3)
    private val candidateBiasDev = FloatArray(3)
    private var calibrationRequested = false

    @Volatile
    private var activeDeadzoneDegPerSec: Float = filter.config.deadzone

    @Volatile
    private var activeTiltMaxAngleDeg: Float = 38f

    @Volatile
    private var activeTiltDeadzoneDeg: Float = 1.5f

    @Volatile
    private var activeTiltAntiDeadzone: Float = 0.22f

    @Volatile
    private var activeTiltExponent: Float = 1.15f

    @Volatile
    private var activeGyroAccel: Float = 1.0f

    private var lastGyroTsNs = 0L
    private var lastRotTsNs = 0L
    private var lastGravTsNs = 0L
    private var lastSteerEmitNs = 0L
    private var lastEmittedSteer = 0f
    private var lastUnwrappedSteerDeg = 0f
    private var hasUnwrappedSteer = false

    @Volatile
    private var cachedRotation = Surface.ROTATION_0

    @Volatile
    private var lastEventElapsedMs = 0L

    private var gyroUnreliable = false
    private var attitudeUnreliable = false
    private var pendingDeltaX = 0f
    private var pendingDeltaY = 0f
    private var hasPendingSteer = false
    private var pendingSteer = 0f
    private var pendingSteerDeg = 0f

    // Pre-allocated quaternion, rotation-delta & gravity buffers (zero heap alloc inside onSensorChanged)
    private val qCurr = FloatArray(4)
    private val qPrev = FloatArray(4)
    private val qRef = FloatArray(4)
    private val deltaRotVec = FloatArray(3)
    private var hasPrevQuat = false
    private var hasRefQuat = false

    // Normalized gravity vector in screen-aligned coordinates for Player-Space yaw projection
    private var gravX = 0f
    private var gravY = 0f
    private var gravZ = 1f
    private var hasGravity = false

    // Filtered accelerometer gravity fallback (low-pass alpha = 0.82)
    private var lpAx = 0f
    private var lpAy = 0f
    private var lpAz = 9.81f
    private var hasLpAccel = false
    private var gravZeroAngleRad = 0f
    private var hasGravZero = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val nextRot = readCurrentDisplayRotation()
            synchronized(stateLock) {
                if (nextRot != cachedRotation) {
                    cachedRotation = nextRot
                    // Automatic re-zero on ROTATION_90 <-> ROTATION_270 flips (keeps 3-axis gyro bias!)
                    resetOrientationLocked()
                }
            }
        }
    }

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val handler: Handler?
            synchronized(lifecycleLock) {
                if (!_isRunning.value) return
                handler = sensorHandler
            }
            val nowMs = SystemClock.elapsedRealtime()
            val stalled = lastEventElapsedMs > 0L && (nowMs - lastEventElapsedMs) > WATCHDOG_TIMEOUT_MS
            if (stalled) {
                val shouldEmitStall = synchronized(stateLock) {
                    if (!calibrationRequested) {
                        lastEmittedSteer = 0f
                        _steeringAngle.value = 0f
                        true
                    } else {
                        false
                    }
                }
                if (shouldEmitStall) {
                    _sensorHealth.value = SensorHealth.NO_DATA
                }
            }
            handler?.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    init {
        val rawGyro = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val uncalGyro = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
        val rotVec = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val grav = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val realGyro = rawGyro != null && isLikelyRealHardwareGyro(
            name = rawGyro.name.orEmpty(),
            vendor = rawGyro.vendor.orEmpty(),
            hasUncalGyro = uncalGyro != null,
            hasRotVec = rotVec != null,
        )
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
        _sensorHealth.value = if (isAvailable) SensorHealth.OK else SensorHealth.NO_SENSOR
    }

    fun setMotionDeltaListener(listener: MotionDeltaListener?) {
        deltaListener = listener
    }

    fun setSteeringListener(listener: SteeringListener?) {
        steeringListener = listener
    }

    fun setCalibrationListener(listener: CalibrationListener?) {
        calibrationListener = listener
    }

    fun updateConfig(
        sensitivity: Float,
        deadzoneDegPerSec: Float,
        invertX: Boolean = filter.config.invertX,
        invertY: Boolean = filter.config.invertY,
        tiltMaxAngleDeg: Float = activeTiltMaxAngleDeg,
        tiltDeadzoneDeg: Float = activeTiltDeadzoneDeg,
        antiDeadzone: Float = activeTiltAntiDeadzone,
        exponent: Float = activeTiltExponent,
        gyroAccel: Float = activeGyroAccel,
    ) {
        activeDeadzoneDegPerSec = deadzoneDegPerSec.takeIf { it.isFinite() }?.coerceIn(0f, 10f) ?: 1.5f
        activeTiltMaxAngleDeg = tiltMaxAngleDeg.takeIf { it.isFinite() }?.coerceIn(15f, 90f) ?: 38f
        activeTiltDeadzoneDeg = tiltDeadzoneDeg.takeIf { it.isFinite() }?.coerceIn(0f, 15f) ?: 1.5f
        activeTiltAntiDeadzone = antiDeadzone.takeIf { it.isFinite() }?.coerceIn(0f, 0.45f) ?: 0.22f
        activeTiltExponent = exponent.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.15f
        activeGyroAccel = gyroAccel.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: 1.0f
        filter.config = filter.config.copy(
            sensitivity = sensitivity,
            deadzone = activeDeadzoneDegPerSec,
            antiDeadzone = activeTiltAntiDeadzone,
            exponent = activeTiltExponent,
            invertX = invertX,
            invertY = invertY,
        )
    }

    /**
     * Starts sensor streaming on a dedicated background HandlerThread at 100Hz (10,000 us,
     * floor 5,001 us so rate stays strictly < 200Hz and API 31+ safe without
     * HIGH_SAMPLING_RATE_SENSORS).
     *
     * Registers only the sensors needed for the active role (e.g. skips `hardwareGyro` when
     * driving tilt-steering only in RACING preset).
     * Returns `true` if registration succeeded.
     */
    fun start(
        includeAirMouse: Boolean = airMouseAvailable,
        includeTiltSteering: Boolean = tiltSteeringAvailable,
        samplingPeriodUs: Int = 10_000,
    ): Boolean {
        val mgr = sensorManager ?: run {
            _sensorHealth.value = SensorHealth.NO_SENSOR
            return false
        }
        val wantAirMouse = includeAirMouse && airMouseAvailable
        val wantTilt = includeTiltSteering && tiltSteeringAvailable
        if (!wantAirMouse && !wantTilt) {
            stop()
            if (!isAvailable) _sensorHealth.value = SensorHealth.NO_SENSOR
            return false
        }

        synchronized(lifecycleLock) {
            if (_isRunning.value && activeAirMouse == wantAirMouse && activeTiltSteering == wantTilt) {
                return true
            }
            if (_isRunning.value) {
                unregisterAllLocked(mgr)
            }

            val thread = sensorThread ?: HandlerThread(
                "FlipPad-Sensors",
                Process.THREAD_PRIORITY_URGENT_DISPLAY,
            ).also {
                it.start()
                sensorThread = it
                sensorHandler = Handler(it.looper)
            }
            val handler = sensorHandler ?: Handler(thread.looper).also { sensorHandler = it }

            synchronized(stateLock) {
                cachedRotation = readCurrentDisplayRotation()
                resetInternalStateLocked()
            }

            val period = clampSamplingPeriodUs(samplingPeriodUs)
            var primaryOk = true
            var anyRegistered = false

            if (wantAirMouse) {
                when {
                    hardwareGyro != null -> {
                        val ok = mgr.registerListener(this, hardwareGyro, period, 0, handler)
                        if (!ok) {
                            primaryOk = false
                        } else {
                            anyRegistered = true
                            val attSensor = gameRotSensor ?: gravitySensor ?: accelSensor
                            if (attSensor != null) {
                                val attPeriod = if (wantTilt) period else 16_000
                                mgr.registerListener(this, attSensor, attPeriod, 0, handler)
                            }
                        }
                    }
                    gameRotSensor != null -> {
                        val ok = mgr.registerListener(this, gameRotSensor, period, 0, handler)
                        if (!ok) primaryOk = false else anyRegistered = true
                    }
                    else -> primaryOk = false
                }
            } else {
                // Tilt-steering only (e.g. RACING preset): never wake hardware gyro!
                val tiltSensor = gameRotSensor ?: gravitySensor ?: accelSensor
                if (tiltSensor != null) {
                    val ok = mgr.registerListener(this, tiltSensor, period, 0, handler)
                    if (!ok) primaryOk = false else anyRegistered = true
                } else {
                    primaryOk = false
                }
            }

            if (!primaryOk || !anyRegistered) {
                mgr.unregisterListener(this)
                activeAirMouse = false
                activeTiltSteering = false
                _isRunning.value = false
                _steeringAngle.value = 0f
                _sensorHealth.value = SensorHealth.REGISTER_FAILED
                return false
            }

            activeAirMouse = wantAirMouse
            activeTiltSteering = wantTilt
            lastEventElapsedMs = SystemClock.elapsedRealtime()
            _isRunning.value = true
            _sensorHealth.value = SensorHealth.OK

            runCatching {
                displayManager?.registerDisplayListener(displayListener, handler)
            }
            handler.removeCallbacks(watchdogRunnable)
            handler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)
            return true
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            sensorHandler?.removeCallbacks(watchdogRunnable)
            sensorManager?.let { unregisterAllLocked(it) }
            activeAirMouse = false
            activeTiltSteering = false
            _isRunning.value = false
            lastEventElapsedMs = 0L
        }
        synchronized(stateLock) {
            resetInternalStateLocked()
        }
        _steeringAngle.value = 0f
        _steeringAngleDeg.value = 0f
        if (!isAvailable) {
            _sensorHealth.value = SensorHealth.NO_SENSOR
        } else if (_sensorHealth.value != SensorHealth.REGISTER_FAILED) {
            _sensorHealth.value = SensorHealth.OK
        }
    }

    /**
     * Starts a stillness-gated 3-axis raw device-frame gyro bias calibration (~300ms at 100Hz).
     * When running without hardware gyro (rotation-vector or tilt-only), snaps orientation immediately.
     */
    fun calibrateGyroBias() {
        var emitRecentered = false
        val action = Runnable {
            synchronized(stateLock) {
                if (hardwareGyro != null && activeAirMouse) {
                    calibrator.reset()
                    calibrationRequested = true
                    aimFilterX.reset(0f)
                    aimFilterY.reset(0f)
                    _sensorHealth.value = SensorHealth.CALIBRATING
                } else {
                    resetOrientationLocked()
                    emitRecentered = true
                }
            }
            if (emitRecentered) {
                calibrationListener?.onCalibrationEvent(CalibrationEvent.RECENTERED)
            }
        }
        postOrRun(action)
    }

    /**
     * Instant 1-tap orientation recenter (snaps `qRef` / `gravZeroAngleRad` and resets filters)
     * without touching 3-axis gyro bias or requiring the phone to be held still.
     */
    fun recenterOrientation() {
        val action = Runnable {
            synchronized(stateLock) {
                resetOrientationLocked()
            }
            calibrationListener?.onCalibrationEvent(CalibrationEvent.RECENTERED)
        }
        postOrRun(action)
    }

    /** Kept for backward compatibility; runs bias calibration when hardware gyro is active. */
    fun calibrate() = calibrateGyroBias()

    fun release() {
        stop()
        synchronized(lifecycleLock) {
            sensorThread?.quitSafely()
            sensorThread = null
            sensorHandler = null
        }
        deltaListener = null
        steeringListener = null
        calibrationListener = null
    }

    private fun unregisterAllLocked(mgr: SensorManager) {
        mgr.unregisterListener(this)
        runCatching {
            displayManager?.unregisterDisplayListener(displayListener)
        }
    }

    private fun postOrRun(action: Runnable) {
        val handler = synchronized(lifecycleLock) {
            if (_isRunning.value) sensorHandler else null
        }
        if (handler != null) {
            handler.post(action)
        } else {
            action.run()
        }
    }

    private fun resetInternalStateLocked() {
        lastGyroTsNs = 0L
        lastRotTsNs = 0L
        lastGravTsNs = 0L
        lastSteerEmitNs = 0L
        lastEmittedSteer = 0f
        lastUnwrappedSteerDeg = 0f
        hasUnwrappedSteer = false
        hasPrevQuat = false
        hasRefQuat = false
        hasGravity = false
        hasLpAccel = false
        hasGravZero = false
        gravX = 0f; gravY = 0f; gravZ = 1f
        aimFilterX.reset(0f)
        aimFilterY.reset(0f)
        steerAngleFilter.reset(0f)
        calibrator.reset()
        calibrationRequested = false
        gyroBiasDev[0] = 0f; gyroBiasDev[1] = 0f; gyroBiasDev[2] = 0f
        filter.clearCalibration()
        gyroUnreliable = false
        attitudeUnreliable = false
    }

    private fun resetOrientationLocked() {
        hasRefQuat = false
        hasPrevQuat = false
        hasGravZero = false
        hasGravity = false
        lastUnwrappedSteerDeg = 0f
        hasUnwrappedSteer = false
        lastRotTsNs = 0L
        lastGravTsNs = 0L
        lastGyroTsNs = 0L
        aimFilterX.reset(0f)
        aimFilterY.reset(0f)
        steerAngleFilter.reset(0f)
        lastEmittedSteer = 0f
        _steeringAngle.value = 0f
        _steeringAngleDeg.value = 0f
    }

    private fun readCurrentDisplayRotation(): Int {
        return runCatching {
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        }.getOrDefault(Surface.ROTATION_0)
    }

    private fun updateHealthFromFlagsLocked() {
        val next = when {
            calibrationRequested -> SensorHealth.CALIBRATING
            (activeAirMouse && gyroUnreliable) || (activeTiltSteering && attitudeUnreliable) ->
                SensorHealth.UNRELIABLE
            else -> SensorHealth.OK
        }
        _sensorHealth.value = next
    }

    override fun onSensorChanged(event: SensorEvent) {
        lastEventElapsedMs = SystemClock.elapsedRealtime()
        val emitDegX: Float
        val emitDegY: Float
        val emitSteerNow: Boolean
        val emitSteerVal: Float
        val emitSteerDeg: Float
        var calEvent: CalibrationEvent? = null
        synchronized(stateLock) {
            if (_sensorHealth.value == SensorHealth.NO_DATA) {
                updateHealthFromFlagsLocked()
            }
            when (event.sensor.type) {
                Sensor.TYPE_GYROSCOPE -> {
                    calEvent = handleHardwareGyroLocked(event)
                }
                Sensor.TYPE_GAME_ROTATION_VECTOR -> handleGameRotationVectorLocked(event)
                Sensor.TYPE_GRAVITY -> handleGravityVectorLocked(event, isRawAccel = false)
                Sensor.TYPE_ACCELEROMETER -> handleGravityVectorLocked(event, isRawAccel = true)
            }
            emitDegX = pendingDeltaX
            emitDegY = pendingDeltaY
            pendingDeltaX = 0f
            pendingDeltaY = 0f
            emitSteerNow = hasPendingSteer
            emitSteerVal = pendingSteer
            emitSteerDeg = pendingSteerDeg
            hasPendingSteer = false
        }
        calEvent?.let { calibrationListener?.onCalibrationEvent(it) }
        if (emitSteerNow) {
            steeringListener?.onSteering(emitSteerVal, emitSteerDeg)
        }
        if (emitDegX != 0f || emitDegY != 0f) {
            deltaListener?.onMotionDelta(emitDegX, emitDegY)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor == null) return
        val unreliable = accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE
        synchronized(stateLock) {
            if (sensor.type == Sensor.TYPE_GYROSCOPE) {
                gyroUnreliable = unreliable
            } else {
                attitudeUnreliable = unreliable
                if (unreliable) {
                    lastEmittedSteer = 0f
                    _steeringAngle.value = 0f
                }
            }
            if (_isRunning.value) {
                updateHealthFromFlagsLocked()
            }
        }
    }

    private fun handleHardwareGyroLocked(event: SensorEvent): CalibrationEvent? {
        if (!activeAirMouse || event.values.size < 3) return null
        val rawGx = event.values[0]
        val rawGy = event.values[1]
        val rawGz = event.values[2]
        if (!rawGx.isFinite() || !rawGy.isFinite() || !rawGz.isFinite()) return null

        // Drop duplicate or backwards timestamps
        val prevTs = lastGyroTsNs
        if (prevTs != 0L && event.timestamp <= prevTs) return null
        lastGyroTsNs = event.timestamp

        if (gyroUnreliable) return null

        // 3-axis raw device-frame bias calibration BEFORE remapToScreen & Player-Space projection
        if (calibrationRequested) {
            return when (calibrator.addSample(rawGx, rawGy, rawGz, candidateBiasDev)) {
                MotionFilter.BiasCalibrator3Axis.Status.COLLECTING -> null
                MotionFilter.BiasCalibrator3Axis.Status.STABLE -> {
                    System.arraycopy(candidateBiasDev, 0, gyroBiasDev, 0, 3)
                    calibrationRequested = false
                    updateHealthFromFlagsLocked()
                    CalibrationEvent.DONE
                }
                MotionFilter.BiasCalibrator3Axis.Status.MOVING -> {
                    // Abort without overwriting previous bias so permanent drift is never locked
                    calibrationRequested = false
                    updateHealthFromFlagsLocked()
                    CalibrationEvent.MOVED_ABORTED
                }
            }
        }

        if (prevTs == 0L) return null
        val dt = ((event.timestamp - prevTs) * 1e-9f).coerceAtMost(0.1f)
        if (!dt.isFinite() || dt <= 0f) return null

        // Subtract rotation-invariant 3-axis device-frame bias BEFORE remapping to screen
        val calGx = rawGx - gyroBiasDev[0]
        val calGy = rawGy - gyroBiasDev[1]
        val calGz = rawGz - gyroBiasDev[2]

        val (sx, sy, sz) = MotionMath.remapToScreen(calGx, calGy, calGz, cachedRotation)

        // Player-Space yaw (drops screen X to avoid pitch bleed) + pure local pitch (-sx)
        val yawDegPerSec = MotionMath.playerSpaceYawRate(
            sy = sy,
            sz = sz,
            gravY = gravY,
            gravZ = gravZ,
            hasGravity = hasGravity,
        ) * MotionMath.RAD_TO_DEG
        val pitchDegPerSec = -sx * MotionMath.RAD_TO_DEG

        // Adaptive One-Euro filtering in deg/s
        val smoothYaw = aimFilterX.filter(yawDegPerSec, event.timestamp)
        val smoothPitch = aimFilterY.filter(pitchDegPerSec, event.timestamp)

        // Tightening threshold directly in deg/s (decoupled from normalized stick deadzone)
        val (ty, tp) = MotionMath.applyTightening(smoothYaw, smoothPitch, activeDeadzoneDegPerSec)
        val (ay, ap) = MotionMath.applyGyroAcceleration(ty, tp, maxMultiplier = activeGyroAccel)

        val outYaw = if (filter.config.invertX) -ay else ay
        val outPitch = if (filter.config.invertY) -ap else ap

        // Emit angular displacement in degrees (unclamped so fast flicks never saturate)
        val degX = outYaw * dt
        val degY = outPitch * dt
        if (abs(degX) > 1e-4f || abs(degY) > 1e-4f) {
            pendingDeltaX = degX
            pendingDeltaY = degY
        }
        return null
    }

    private fun handleGameRotationVectorLocked(event: SensorEvent) {
        if (event.values.size < 3) return
        val prevTs = lastRotTsNs
        if (prevTs != 0L && event.timestamp <= prevTs) return
        lastRotTsNs = event.timestamp

        if (attitudeUnreliable) return

        SensorManager.getQuaternionFromVector(qCurr, event.values)
        val rot = cachedRotation

        // Extract gravity vector in device coords from unit quaternion [w, x, y, z]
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

        // Instant 1-tap reference quaternion capture
        if (!hasRefQuat) {
            System.arraycopy(qCurr, 0, qRef, 0, 4)
            hasRefQuat = true
            System.arraycopy(qCurr, 0, qPrev, 0, 4)
            hasPrevQuat = true
            lastUnwrappedSteerDeg = 0f
            hasUnwrappedSteer = true
            steerAngleFilter.reset(0f)
            if (activeTiltSteering) {
                emitSteeringThrottledLocked(0f, event.timestamp)
            }
            return
        }

        if (activeTiltSteering) {
            // Gimbal-lock-free Tilt Steering via Quaternion Swing-Twist around screen-normal Z
            val twistRad = MotionMath.extractRelativeZTwistRad(qRef, qCurr)
            val wrappedRawDeg = -twistRad * MotionMath.RAD_TO_DEG
            filterAndEmitSteeringLocked(wrappedRawDeg, event.timestamp)
        }

        // If no hardware gyro is present and air-mouse is active, derive angular rate from
        // exact axis-angle quaternion delta `qDelta = qPrev* x qCurr`
        if (hardwareGyro == null && activeAirMouse) {
            if (!hasPrevQuat) {
                System.arraycopy(qCurr, 0, qPrev, 0, 4)
                hasPrevQuat = true
                return
            }
            MotionMath.exactDeltaRotationVectorRad(
                pw = qPrev[0], px = qPrev[1], py = qPrev[2], pz = qPrev[3],
                cw = qw, cx = qx, cy = qy, cz = qz,
                out = deltaRotVec,
            )
            System.arraycopy(qCurr, 0, qPrev, 0, 4)

            if (prevTs == 0L) return
            val dt = ((event.timestamp - prevTs) * 1e-9f).coerceAtMost(0.1f)
            if (!dt.isFinite() || dt <= 0f) return

            val (dsx, dsy, dsz) = MotionMath.remapToScreen(deltaRotVec[0], deltaRotVec[1], deltaRotVec[2], rot)
            val yawDegPerSec = MotionMath.playerSpaceYawRate(
                sy = dsy / dt,
                sz = dsz / dt,
                gravY = gravY,
                gravZ = gravZ,
                hasGravity = true,
            ) * MotionMath.RAD_TO_DEG
            val pitchDegPerSec = (-dsx / dt) * MotionMath.RAD_TO_DEG

            val smoothYaw = aimFilterX.filter(yawDegPerSec, event.timestamp)
            val smoothPitch = aimFilterY.filter(pitchDegPerSec, event.timestamp)
            val (ty, tp) = MotionMath.applyTightening(smoothYaw, smoothPitch, activeDeadzoneDegPerSec)
            val (ay, ap) = MotionMath.applyGyroAcceleration(ty, tp, maxMultiplier = activeGyroAccel)

            val outYaw = if (filter.config.invertX) -ay else ay
            val outPitch = if (filter.config.invertY) -ap else ap

            val degX = outYaw * dt
            val degY = outPitch * dt
            if (abs(degX) > 1e-4f || abs(degY) > 1e-4f) {
                pendingDeltaX = degX
                pendingDeltaY = degY
            }
        }
    }

    private fun handleGravityVectorLocked(event: SensorEvent, isRawAccel: Boolean) {
        if (event.values.size < 3) return
        val prevTs = lastGravTsNs
        if (prevTs != 0L && event.timestamp <= prevTs) return
        lastGravTsNs = event.timestamp

        if (attitudeUnreliable) return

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

        val (sgx, sgy, sgz) = MotionMath.remapToScreen(gx, gy, gz, cachedRotation)
        val gNorm = sqrt(sgx * sgx + sgy * sgy + sgz * sgz).coerceAtLeast(1e-4f)
        gravX = sgx / gNorm
        gravY = sgy / gNorm
        gravZ = sgz / gNorm
        hasGravity = true

        // If TYPE_GAME_ROTATION_VECTOR drives steering, only refresh gravity for Player-Space
        if (gameRotSensor != null || !activeTiltSteering) return

        // Flat-on-table singularity guard
        if (hypot(sgx, sgy) < 1.5f) return

        val rawAngleRad = kotlin.math.atan2(sgx.toDouble(), sgy.toDouble()).toFloat()
        if (!hasGravZero) {
            gravZeroAngleRad = rawAngleRad
            hasGravZero = true
            lastUnwrappedSteerDeg = 0f
            hasUnwrappedSteer = true
            steerAngleFilter.reset(0f)
            emitSteeringThrottledLocked(0f, event.timestamp)
            return
        }

        // Negated angle so CW/right turn maps to +lx (matching quaternion -twistRad!)
        val relRad = MotionMath.gravitySteerAngleRad(sgx, sgy, gravZeroAngleRad)
        filterAndEmitSteeringLocked(relRad * MotionMath.RAD_TO_DEG, event.timestamp)
        // NOTE: Never emit fake horizontal-only angle-as-velocity air-mouse deltas here!
    }

    private fun filterAndEmitSteeringLocked(wrappedRawDeg: Float, timestampNs: Long) {
        val unwrappedDeg = if (!hasUnwrappedSteer) {
            hasUnwrappedSteer = true
            wrappedRawDeg
        } else {
            MotionMath.unwrapAngleDegDelta(lastUnwrappedSteerDeg, wrappedRawDeg)
        }
        lastUnwrappedSteerDeg = unwrappedDeg
        val filteredUnwrapped = steerAngleFilter.filter(unwrappedDeg, timestampNs)
        val filteredWrappedDeg = MotionMath.wrapAngleRad(filteredUnwrapped * MotionMath.DEG_TO_RAD) *
            MotionMath.RAD_TO_DEG
        val steer = MotionMath.applySteeringCurve(
            angleDeg = filteredWrappedDeg,
            maxAngleDeg = activeTiltMaxAngleDeg,
            deadzoneDeg = activeTiltDeadzoneDeg,
            exponent = activeTiltExponent,
            antiDeadzone = activeTiltAntiDeadzone,
            blendWidth = 0.03f,
        )
        emitSteeringThrottledLocked(steer, timestampNs, filteredWrappedDeg)
    }

    private fun emitSteeringThrottledLocked(steer: Float, timestampNs: Long, rawDeg: Float = 0f) {
        val clamped = steer.coerceIn(-1f, 1f)
        val isZeroSnap = clamped == 0f && lastEmittedSteer != 0f
        val elapsedNs = timestampNs - lastSteerEmitNs
        // 250Hz (4ms) direct-path steering emission bypassing Compose VSync
        if (isZeroSnap || (elapsedNs >= 4_000_000L && abs(clamped - lastEmittedSteer) >= 0.003f)) {
            val cleanDeg = if (clamped == 0f && abs(rawDeg) < activeTiltDeadzoneDeg) 0f else rawDeg
            lastSteerEmitNs = timestampNs
            lastEmittedSteer = clamped
            _steeringAngle.value = clamped
            _steeringAngleDeg.value = cleanDeg
            hasPendingSteer = true
            pendingSteer = clamped
            pendingSteerDeg = cleanDeg
        }
    }

    companion object {
        const val CALIBRATION_SAMPLE_COUNT = 30
        const val CALIBRATION_MAX_STDDEV_RAD_S = 0.03f
        const val MIN_SAMPLING_PERIOD_US = 5_001
        const val WATCHDOG_INTERVAL_MS = 750L
        const val WATCHDOG_TIMEOUT_MS = 1_500L

        /** Floor at 5,001 us (strictly < 200Hz) to stay API 31+ safe without HIGH_SAMPLING_RATE_SENSORS. */
        internal fun clampSamplingPeriodUs(requestedUs: Int): Int =
            requestedUs.coerceAtLeast(MIN_SAMPLING_PERIOD_US)

        /**
         * Detects explicit pseudo/virtual/emulated gyro sensors while avoiding falsely
         * downgrading genuine older hardware phones that omit TYPE_GYROSCOPE_UNCALIBRATED.
         */
        internal fun isLikelyRealHardwareGyro(
            name: String,
            vendor: String,
            hasUncalGyro: Boolean,
            hasRotVec: Boolean,
        ): Boolean {
            val nameVendor = "$name $vendor".lowercase()
            if (nameVendor.contains("pseudo") ||
                nameVendor.contains("virtual") ||
                nameVendor.contains("dummy") ||
                nameVendor.contains("emulat")
            ) {
                return false
            }
            if (!hasUncalGyro && hasRotVec && (
                    nameVendor.contains("ak09918") ||
                        nameVendor.contains("fusion") ||
                        nameVendor.contains("soft")
                    )
            ) {
                return false
            }
            return true
        }
    }
}
