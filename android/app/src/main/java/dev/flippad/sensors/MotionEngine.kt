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
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Low-latency hardware motion engine for:
 * - Gyro Air-Mouse & FPS Gyro Aim (`TYPE_GYROSCOPE_UNCALIBRATED` with live factory/temp bias
 *   when available, `PLAYER` / `LOCAL` / `WORLD` gyro spaces, isotropic speed-adaptive / 1€ /
 *   JSM tiered / raw filtering, smooth sigmoid acceleration, bounded zero-drift lead prediction,
 *   continuous Skog 2010 SHOE GLRT runtime ZARU bias tracking, Heisenberg click-freeze + pre-tap
 *   velocity-drop rollback, trigger-pull dampening, and optional auto-sleep when flat on desk)
 * - Gimbal-lock-free Tilt Steering (Quaternion Swing-Twist from `TYPE_GAME_ROTATION_VECTOR` with
 *   finite/norm guards, or `ShakinessGravityTracker` fallback from raw accel, smoothed through a
 *   speed-adaptive 2nd-order Butterworth filter with `-12 dB/oct` tremor rolloff)
 * - Raw calibrated IMU streaming (`MotionSampleListener`) for zero-driver Cemuhook DSU output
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

    /** Zero-boxing primitive IMU callback for Cemuhook DSU streaming (accel in g, gyro in deg/s). */
    fun interface MotionSampleListener {
        fun onMotionSample(
            tsUs: Long,
            axG: Float,
            ayG: Float,
            azG: Float,
            gxDps: Float,
            gyDps: Float,
            gzDps: Float,
        )
    }

    fun interface CalibrationListener {
        fun onCalibrationEvent(event: CalibrationEvent)
    }

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private val hardwareGyro: Sensor?
    private val usesUncalGyro: Boolean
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
    @Volatile
    private var activeAirMouse = false

    @Volatile
    private var activeTiltSteering = false

    @Volatile
    private var activeExtraAccelForDsu = false
    @Volatile
    private var gameRotRegistered = false
    private var activeSamplingPeriodUs = 10_000

    @Volatile
    private var deltaListener: MotionDeltaListener? = null

    @Volatile
    private var steeringListener: SteeringListener? = null

    @Volatile
    private var motionSampleListener: MotionSampleListener? = null

    @Volatile
    private var calibrationListener: CalibrationListener? = null

    private val _steeringAngle = MutableStateFlow(0f)
    val steeringAngle: StateFlow<Float> = _steeringAngle.asStateFlow()

    private val _steeringAngleDeg = MutableStateFlow(0f)
    val steeringAngleDeg: StateFlow<Float> = _steeringAngleDeg.asStateFlow()

    @Volatile
    private var currentSteeringValue = 0f

    @Volatile
    private var currentSteeringDegValue = 0f

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _sensorHealth = MutableStateFlow(SensorHealth.NO_SENSOR)
    val sensorHealth: StateFlow<SensorHealth> = _sensorHealth.asStateFlow()

    // Adaptive smoothing filters (zero heap allocation on hot sensor path)
    private val isoAimFilter = IsotropicSpeedFilter2D(
        minCutoff = 1.0f,
        betaVel = 0.25f,
        betaAccel = 0.004f,
        dCutoff = 1.5f,
        maxAccDegPerSec2 = 500f,
    )
    private val aimFilterX = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
    private val aimFilterY = OneEuroFilter(minCutoff = 0.7f, beta = 0.015f, dCutoff = 1.5f)
    private val tieredAimFilter = TieredSmoothingFilter2D(
        thresholdDegPerSec = 4.0f,
        smoothTimeSec = 0.125f,
    )
    private val vqf = Vqf6DFusion(tauAccSec = 3.0f)
    private val hampelGyroX = HampelFilter1D(windowSize = 5, kappa = 3.5f, floor = 0.14f)
    private val hampelGyroY = HampelFilter1D(windowSize = 5, kappa = 3.5f, floor = 0.14f)
    private val hampelGyroZ = HampelFilter1D(windowSize = 5, kappa = 3.5f, floor = 0.14f)
    private val notchGyroZ = BiquadNotchFilter(centerHz = 25.0f, q = 2.2f)
    private val gyroOneEuroSteer = GyroOneEuroFilter1D()
    private val accelaSteer = AccelaSteeringFilter1D()
    private val leadPredictor = BoundedLeadPredictor2D(leadTimeSec = 0f)
    private val clickStabilizer = ClickStabilizer()
    private val shoeDetector = ShoeGlrtDetector(
        windowSize = 30,
        sigmaAccel = 0.20f,
        sigmaGyro = 0.015f,
        gamma = 4.0f,
        minStillDurationNs = ZARU_MIN_STILL_NS,
    )
    private val gravityTracker = ShakinessGravityTracker()

    // 3-axis raw device-frame gyro bias calibrator (rad/s) with stillness variance gate.
    // `gyroBiasDev` is intentionally preserved across stop()/start() so persisted/learned bias
    // survives tab switches, OLED dim, and reconnects; call `clearGyroBias()` to wipe.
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
    private var activeTiltMaxAngleDeg: Float = 42f

    @Volatile
    private var activeTiltDeadzoneDeg: Float = 0.6f

    @Volatile
    private var activeTiltAntiDeadzone: Float = DEFAULT_TILT_ANTI_DEADZONE

    @Volatile
    private var activeTiltExponent: Float = 1.25f

    @Volatile
    private var activeTiltCurveType: SteeringCurveType = SteeringCurveType.POWER

    @Volatile
    private var activeTiltSCurveMix: Float = 0.0f

    @Volatile
    private var activeTiltInvertSteer: Boolean = false

    @Volatile
    private var activeTiltSteeringPlane: SteeringPlaneMode = SteeringPlaneMode.GRAVITY_HYBRID

    @Volatile
    private var activeTiltFilterMode: TiltFilterMode = TiltFilterMode.GYRO_ONE_EURO

    @Volatile
    private var activeTiltMinCutoffHz: Float = 1.8f

    @Volatile
    private var activeTiltBeta: Float = 0.12f

    @Volatile
    private var activeTiltMaxCutoffHz: Float = 38.0f

    @Volatile
    private var activeTiltTremorGateDps: Float = 2.0f

    @Volatile
    private var activeTiltRtcBoost: Float = 1.8f

    @Volatile
    private var activeTiltAnchorTauGSec: Float = 1.2f

    @Volatile
    private var activeTiltVqfTauAccSec: Float = 3.0f

    @Volatile
    private var activeTiltNotchEnabled: Boolean = true

    @Volatile
    private var activeTiltNotchFreqHz: Float = 25.0f

    @Volatile
    private var activeTiltNotchQ: Float = 2.5f

    @Volatile
    private var activeTiltLeadCompMs: Float = 6.0f

    @Volatile
    private var activeGyroAccel: Float = 1.0f

    @Volatile
    private var activeGyroSpace: GyroSpace = GyroSpace.PLAYER

    @Volatile
    private var activeGyroFilterMode: GyroFilterMode = GyroFilterMode.ISOTROPIC_ADAPTIVE

    @Volatile
    private var activeVerticalScale: Float = DEFAULT_VERTICAL_SCALE

    @Volatile
    private var activeSmoothThresholdDegPerSec: Float = DEFAULT_SMOOTH_THRESHOLD_DPS

    @Volatile
    private var activeLeadCompMs: Float = 0f

    @Volatile
    private var activeTriggerDampening: Float = 0f

    @Volatile
    private var activeClickFreezeEnabled: Boolean = true

    @Volatile
    private var activeAutoSleepFlat: Boolean = false

    @Volatile
    private var triggerHeld: Boolean = false

    @Volatile
    private var autoSleeping: Boolean = false

    private var lastGyroTsNs = 0L
    private var lastRotTsNs = 0L
    private var lastGravTsNs = 0L
    private var lastAccelTsNs = 0L
    private var lastSteerEmitNs = 0L
    private var lastZaruUpdateNs = 0L
    private var lastEmittedSteer = 0f
    private var lastUnwrappedSteerDeg = 0f
    private var hasUnwrappedSteer = false
    private var hybridSteerDeg = 0f
    private var lastSteerFilterTsNs = 0L
    private var emaGyroFsHz = 200f
    @Volatile
    private var activeVqfTilt = false
    private var dRotAccX = 0f
    private var dRotAccY = 0f
    private var dRotAccZ = 0f

    // 300 ms stillness-gated neutral capture so qRef/theta0 never locks mid-lift on start.
    private var neutralCapturePending = false
    private var neutralCaptureStartNs = 0L
    private var neutralSumGx = 0.0
    private var neutralSumGy = 0.0
    private var neutralSumGz = 0.0
    private var neutralSumQw = 0.0
    private var neutralSumQx = 0.0
    private var neutralSumQy = 0.0
    private var neutralSumQz = 0.0
    private var neutralSampleCount = 0

    @Volatile
    private var lastGyroDtSecValue = 0.01f

    @Volatile
    private var cachedRotation = Surface.ROTATION_0

    // Per-sensor watchdog timestamps (prevents stuck OK/CALIBRATING when one sensor dies)
    @Volatile
    private var lastGyroEventMs = 0L

    @Volatile
    private var lastAttitudeEventMs = 0L

    private var gyroUnreliable = false
    private var attitudeUnreliable = false
    private var pendingDeltaX = 0f
    private var pendingDeltaY = 0f
    private var hasPendingSteer = false
    private var pendingSteer = 0f
    private var pendingSteerDeg = 0f
    private var hasPendingSample = false
    private var pendingSampleTsUs = 0L
    private var pendingSampleAxG = 0f
    private var pendingSampleAyG = 0f
    private var pendingSampleAzG = 0f
    private var pendingSampleGxDps = 0f
    private var pendingSampleGyDps = 0f
    private var pendingSampleGzDps = 0f

    // Pre-allocated buffers (zero heap alloc inside onSensorChanged)
    private val qCurr = FloatArray(4)
    private val qPrev = FloatArray(4)
    private val qRef = FloatArray(4)
    private val deltaRotVec = FloatArray(3)
    private val remapBuf = FloatArray(3)
    private val worldYawPitch = FloatArray(2)
    private var hasPrevQuat = false
    private var hasRefQuat = false

    // Normalized gravity vector in screen-aligned coordinates (and device frame for SHOE fallback)
    private var gravX = 0f
    private var gravY = 0f
    private var gravZ = 1f
    private var devGravX = 0f
    private var devGravY = 0f
    private var devGravZ = 1f
    private var hasGravity = false

    // Latest raw accel/gravity sample in device frame (m/s^2) for SHOE GLRT & DSU streaming
    private var lastDevAxMs2 = 0f
    private var lastDevAyMs2 = 0f
    private var lastDevAzMs2 = ShoeGlrtDetector.STANDARD_GRAVITY
    private var hasLiveAccelSample = false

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
                    // Automatic re-zero on ROTATION_90 <-> ROTATION_270 flips waits for stillness (keeps 3-axis bias).
                    resetOrientationLocked(waitForCalm = true)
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
            val gyroStalled = activeAirMouse && hardwareGyro != null &&
                lastGyroEventMs > 0L && (nowMs - lastGyroEventMs) > WATCHDOG_TIMEOUT_MS
            val rotAirMouseStalled = activeAirMouse && hardwareGyro == null &&
                lastAttitudeEventMs > 0L && (nowMs - lastAttitudeEventMs) > WATCHDOG_TIMEOUT_MS
            val attStalled = activeTiltSteering &&
                lastAttitudeEventMs > 0L && (nowMs - lastAttitudeEventMs) > WATCHDOG_TIMEOUT_MS

            if (gyroStalled || rotAirMouseStalled || attStalled) {
                var emitCalAbort = false
                synchronized(stateLock) {
                    if (gyroStalled && calibrationRequested) {
                        calibrationRequested = false
                        calibrator.reset()
                        emitCalAbort = true
                    }
                    if (attStalled || rotAirMouseStalled) {
                        lastEmittedSteer = 0f
                        currentSteeringValue = 0f
                        currentSteeringDegValue = 0f
                        _steeringAngle.value = 0f
                        _steeringAngleDeg.value = 0f
                    }
                    _sensorHealth.value = SensorHealth.NO_DATA
                }
                if (emitCalAbort) {
                    calibrationListener?.onCalibrationEvent(CalibrationEvent.MOVED_ABORTED)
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

        val uncalReal = uncalGyro != null && isLikelyRealHardwareGyro(
            name = uncalGyro.name.orEmpty(),
            vendor = uncalGyro.vendor.orEmpty(),
            hasUncalGyro = true,
            hasRotVec = rotVec != null,
        )
        val rawReal = rawGyro != null && isLikelyRealHardwareGyro(
            name = rawGyro.name.orEmpty(),
            vendor = rawGyro.vendor.orEmpty(),
            hasUncalGyro = uncalGyro != null,
            hasRotVec = rotVec != null,
        )
        when {
            uncalReal -> {
                hardwareGyro = uncalGyro
                usesUncalGyro = true
            }
            rawReal -> {
                hardwareGyro = rawGyro
                usesUncalGyro = false
            }
            else -> {
                hardwareGyro = null
                usesUncalGyro = false
            }
        }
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

    /**
     * Registers or clears a raw calibrated IMU sample listener for Cemuhook DSU streaming.
     * Dynamically registers/unregisters `TYPE_ACCELEROMETER` / `TYPE_GRAVITY` alongside gyro
     * only while non-null.
     */
    fun setMotionSampleListener(listener: MotionSampleListener?) {
        val wantExtra = listener != null
        motionSampleListener = listener
        synchronized(lifecycleLock) {
            val mgr = sensorManager ?: return
            val handler = sensorHandler ?: return
            if (!_isRunning.value || !activeAirMouse) return
            if (wantExtra && !activeExtraAccelForDsu && !activeVqfTilt && gameRotSensor != null) {
                val extra = accelSensor ?: gravitySensor
                if (extra != null) {
                    val ok = mgr.registerListener(this, extra, activeSamplingPeriodUs, 0, handler)
                    if (ok) activeExtraAccelForDsu = true
                }
            } else if (!wantExtra && activeExtraAccelForDsu) {
                val extra = accelSensor ?: gravitySensor
                if (extra != null) {
                    mgr.unregisterListener(this, extra)
                }
                activeExtraAccelForDsu = false
            }
        }
    }

    fun setCalibrationListener(listener: CalibrationListener?) {
        calibrationListener = listener
    }

    /** Live steering value `[-1, 1]` readable without Compose VSync latency. */
    fun currentSteering(): Float = currentSteeringValue

    /** Live steering angle in degrees readable without Compose VSync latency. */
    fun currentSteeringDeg(): Float = currentSteeringDegValue

    /** Latest hardware gyroscope inter-sample delta in seconds (true sensor clock). */
    fun lastGyroDtSec(): Float = lastGyroDtSecValue

    /** Indicates whether auto-sleep-flat mode is currently suppressing resting air-mouse deltas. */
    fun isAutoSleeping(): Boolean = autoSleeping

    /** Signals ADS/trigger hold for trigger-pull shake dampening (`0f..0.9f`). */
    fun setTriggerHeld(held: Boolean) {
        triggerHeld = held
    }

    /** Returns the current 3-axis device-frame gyro bias in deg/s (for `FlipPadPrefs` persistence). */
    fun getGyroBiasDegPerSec(): FloatArray {
        val out = FloatArray(3)
        copyGyroBiasDegPerSec(out)
        return out
    }

    /** Zero-allocation copy of the current 3-axis device-frame gyro bias in deg/s into [out]. */
    fun copyGyroBiasDegPerSec(out: FloatArray) {
        if (out.size < 3) return
        synchronized(stateLock) {
            out[0] = gyroBiasDev[0] * MotionMath.RAD_TO_DEG
            out[1] = gyroBiasDev[1] * MotionMath.RAD_TO_DEG
            out[2] = gyroBiasDev[2] * MotionMath.RAD_TO_DEG
        }
    }

    /** Restores a persisted 3-axis device-frame gyro bias (deg/s) without overwriting on `stop()`. */
    fun setInitialGyroBias(bxDegPerSec: Float, byDegPerSec: Float, bzDegPerSec: Float) {
        val bx = sanitizeBiasDegPerSec(bxDegPerSec) * MotionMath.DEG_TO_RAD
        val by = sanitizeBiasDegPerSec(byDegPerSec) * MotionMath.DEG_TO_RAD
        val bz = sanitizeBiasDegPerSec(bzDegPerSec) * MotionMath.DEG_TO_RAD
        synchronized(stateLock) {
            gyroBiasDev[0] = bx
            gyroBiasDev[1] = by
            gyroBiasDev[2] = bz
            MotionMath.remapToScreenInto(bx, by, bz, cachedRotation, remapBuf)
            vqf.setInitialBiasRadPerSec(remapBuf[0], remapBuf[1], remapBuf[2])
            shoeDetector.reset()
        }
    }

    /** Explicitly clears the stored 3-axis gyro bias and resets runtime ZARU state. */
    fun clearGyroBias() {
        synchronized(stateLock) {
            gyroBiasDev[0] = 0f
            gyroBiasDev[1] = 0f
            gyroBiasDev[2] = 0f
            vqf.setInitialBiasRadPerSec(0f, 0f, 0f)
            shoeDetector.reset()
            lastZaruUpdateNs = 0L
        }
    }

    /**
     * Triggers Heisenberg click-freeze (80 ms, auto-breaking out above 25°/s) and pre-tap
     * velocity-drop rollback. Returns packed `(rollbackXDeg, rollbackYDeg)` — decode with
     * [unpackRollbackX] / [unpackRollbackY] (zero boxing) and emit right before button-down.
     */
    fun onClickStart(): Long {
        if (!activeClickFreezeEnabled) return 0L
        synchronized(stateLock) {
            val nowNs = if (lastGyroTsNs > 0L) lastGyroTsNs else if (lastRotTsNs > 0L) {
                lastRotTsNs
            } else {
                SystemClock.elapsedRealtimeNanos()
            }
            return clickStabilizer.onClickStart(nowNs)
        }
    }

    /** Zero-boxing out-array overload of [onClickStart]. */
    fun onClickStart(outRollback: FloatArray) {
        if (outRollback.size < 2) return
        val packed = onClickStart()
        outRollback[0] = ClickStabilizer.unpackX(packed)
        outRollback[1] = ClickStabilizer.unpackY(packed)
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
        gyroSpace: GyroSpace = activeGyroSpace,
        gyroFilterMode: GyroFilterMode = activeGyroFilterMode,
        verticalScale: Float = activeVerticalScale,
        smoothThresholdDegPerSec: Float = activeSmoothThresholdDegPerSec,
        leadCompMs: Float = activeLeadCompMs,
        triggerDampening: Float = activeTriggerDampening,
        clickFreezeEnabled: Boolean = activeClickFreezeEnabled,
        autoSleepFlat: Boolean = activeAutoSleepFlat,
        tiltCurveType: SteeringCurveType = activeTiltCurveType,
        tiltSCurveMix: Float = activeTiltSCurveMix,
        tiltInvertSteer: Boolean = activeTiltInvertSteer,
        tiltSteeringPlane: SteeringPlaneMode = activeTiltSteeringPlane,
        tiltFilterMode: TiltFilterMode = activeTiltFilterMode,
        tiltMinCutoffHz: Float = activeTiltMinCutoffHz,
        tiltBeta: Float = activeTiltBeta,
        tiltMaxCutoffHz: Float = activeTiltMaxCutoffHz,
        tiltTremorGateDps: Float = activeTiltTremorGateDps,
        tiltRtcBoost: Float = activeTiltRtcBoost,
        tiltAnchorTauGSec: Float = activeTiltAnchorTauGSec,
        tiltVqfTauAccSec: Float = activeTiltVqfTauAccSec,
        tiltNotchEnabled: Boolean = activeTiltNotchEnabled,
        tiltNotchFreqHz: Float = activeTiltNotchFreqHz,
        tiltNotchQ: Float = activeTiltNotchQ,
        tiltLeadCompMs: Float = activeTiltLeadCompMs,
    ) {
        activeDeadzoneDegPerSec = deadzoneDegPerSec.takeIf { it.isFinite() }?.coerceIn(0f, 10f) ?: 1.5f
        activeTiltMaxAngleDeg = tiltMaxAngleDeg.takeIf { it.isFinite() }?.coerceIn(15f, 90f) ?: 42f
        activeTiltDeadzoneDeg = tiltDeadzoneDeg.takeIf { it.isFinite() }?.coerceIn(0f, 15f) ?: 0.6f
        activeTiltAntiDeadzone = antiDeadzone.takeIf { it.isFinite() }?.coerceIn(0f, 0.45f)
            ?: DEFAULT_TILT_ANTI_DEADZONE
        activeTiltExponent = exponent.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.25f
        activeTiltCurveType = tiltCurveType
        activeTiltSCurveMix = tiltSCurveMix.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.0f
        activeTiltInvertSteer = tiltInvertSteer
        activeTiltSteeringPlane = tiltSteeringPlane
        activeTiltFilterMode = tiltFilterMode
        activeTiltMinCutoffHz = tiltMinCutoffHz.takeIf { it.isFinite() }?.coerceIn(0.5f, 10f) ?: 1.8f
        activeTiltBeta = tiltBeta.takeIf { it.isFinite() }?.coerceIn(0f, 0.5f) ?: 0.12f
        activeTiltMaxCutoffHz = tiltMaxCutoffHz.takeIf { it.isFinite() }?.coerceIn(8f, 60f) ?: 38.0f
        activeTiltTremorGateDps = tiltTremorGateDps.takeIf { it.isFinite() }?.coerceIn(0f, 10f) ?: 2.0f
        activeTiltRtcBoost = tiltRtcBoost.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.5f) ?: 1.8f
        activeTiltAnchorTauGSec = tiltAnchorTauGSec.takeIf { it.isFinite() }?.coerceIn(0.3f, 5.0f) ?: 1.2f
        activeTiltVqfTauAccSec = tiltVqfTauAccSec.takeIf { it.isFinite() }?.coerceIn(1.0f, 8.0f) ?: 3.0f
        activeTiltNotchEnabled = tiltNotchEnabled
        activeTiltNotchFreqHz = tiltNotchFreqHz.takeIf { it.isFinite() }?.coerceIn(10f, 45f) ?: 25.0f
        activeTiltNotchQ = tiltNotchQ.takeIf { it.isFinite() }?.coerceIn(0.5f, 8.0f) ?: 2.2f
        activeTiltLeadCompMs = tiltLeadCompMs.takeIf { it.isFinite() }?.coerceIn(0f, 12f) ?: 0.0f
        activeGyroAccel = gyroAccel.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: 1.0f
        activeGyroSpace = gyroSpace
        activeGyroFilterMode = gyroFilterMode
        activeVerticalScale = verticalScale.takeIf { it.isFinite() }?.coerceIn(0.4f, 1.6f)
            ?: DEFAULT_VERTICAL_SCALE
        activeSmoothThresholdDegPerSec = smoothThresholdDegPerSec.takeIf { it.isFinite() }
            ?.coerceIn(0f, 40f) ?: DEFAULT_SMOOTH_THRESHOLD_DPS
        activeLeadCompMs = leadCompMs.takeIf { it.isFinite() }?.coerceIn(0f, 20f) ?: 0f
        activeTriggerDampening = triggerDampening.takeIf { it.isFinite() }?.coerceIn(0f, 0.9f) ?: 0f
        activeClickFreezeEnabled = clickFreezeEnabled
        activeAutoSleepFlat = autoSleepFlat

        vqf.tauAccSec = activeTiltVqfTauAccSec
        notchGyroZ.centerHz = activeTiltNotchFreqHz
        notchGyroZ.q = activeTiltNotchQ
        gyroOneEuroSteer.minCutoffHz = activeTiltMinCutoffHz
        gyroOneEuroSteer.beta = activeTiltBeta
        gyroOneEuroSteer.maxCutoffHz = activeTiltMaxCutoffHz
        gyroOneEuroSteer.tremorGateDps = activeTiltTremorGateDps
        gyroOneEuroSteer.rtcBoost = activeTiltRtcBoost
        accelaSteer.rtcBoost = activeTiltRtcBoost

        tieredAimFilter.thresholdDegPerSec = activeSmoothThresholdDegPerSec
        leadPredictor.leadTimeSec = activeLeadCompMs * 0.001f
        synchronized(stateLock) {
            filter.config = filter.config.copy(
                sensitivity = sensitivity,
                deadzone = activeDeadzoneDegPerSec,
                antiDeadzone = activeTiltAntiDeadzone,
                exponent = activeTiltExponent,
                invertX = invertX,
                invertY = invertY,
            )
        }
    }

    /**
     * Starts sensor streaming on a dedicated background HandlerThread at 100Hz (10,000 us,
     * floor 5,001 us so rate stays strictly < 200Hz and API 31+ safe without
     * HIGH_SAMPLING_RATE_SENSORS).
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
            activeSamplingPeriodUs = period
            var primaryOk = true
            var anyRegistered = false
            var extraAccelRegistered = false
            var useVqfTilt = false
            var rotVecRegistered = false

            fun registerSafe(sensor: Sensor, requestedPeriodUs: Int): Boolean = try {
                mgr.registerListener(this, sensor, requestedPeriodUs, 0, handler)
            } catch (_: SecurityException) {
                mgr.registerListener(this, sensor, 10_000, 0, handler)
            }

            if (wantAirMouse) {
                when {
                    hardwareGyro != null -> {
                        val ok = registerSafe(hardwareGyro, period)
                        if (!ok) {
                            primaryOk = false
                        } else {
                            anyRegistered = true
                            val rawAcc = accelSensor ?: gravitySensor
                            if (wantTilt && rawAcc != null) {
                                val accOk = registerSafe(rawAcc, period)
                                if (accOk) {
                                    useVqfTilt = true
                                } else if (gameRotSensor != null) {
                                    rotVecRegistered = registerSafe(gameRotSensor, period)
                                }
                            } else {
                                val attPeriod = if (wantTilt) period else 16_000
                                if (gameRotSensor != null) {
                                    rotVecRegistered = registerSafe(gameRotSensor, attPeriod)
                                    if (!rotVecRegistered && rawAcc != null) {
                                        registerSafe(rawAcc, attPeriod)
                                    }
                                } else if (rawAcc != null) {
                                    registerSafe(rawAcc, attPeriod)
                                }
                                if (motionSampleListener != null && rotVecRegistered && rawAcc != null) {
                                    extraAccelRegistered = registerSafe(rawAcc, period)
                                }
                            }
                        }
                    }
                    gameRotSensor != null -> {
                        val ok = registerSafe(gameRotSensor, period)
                        if (!ok) {
                            primaryOk = false
                        } else {
                            rotVecRegistered = true
                            anyRegistered = true
                            if (motionSampleListener != null) {
                                val extra = accelSensor ?: gravitySensor
                                if (extra != null) {
                                    extraAccelRegistered = registerSafe(extra, period)
                                }
                            }
                        }
                    }
                    else -> primaryOk = false
                }
            } else {
                // Tilt-steering only: prefer raw hardwareGyro + accel for magnetic-free VQF 6D fusion!
                val rawAcc = accelSensor ?: gravitySensor
                if (hardwareGyro != null && rawAcc != null) {
                    val gOk = registerSafe(hardwareGyro, period)
                    val aOk = registerSafe(rawAcc, period)
                    if (!gOk || !aOk) {
                        if (gOk) mgr.unregisterListener(this, hardwareGyro)
                        if (aOk) mgr.unregisterListener(this, rawAcc)
                        val fallback = gameRotSensor ?: rawAcc
                        val fOk = registerSafe(fallback, period)
                        if (!fOk) {
                            primaryOk = false
                        } else {
                            anyRegistered = true
                            rotVecRegistered = (fallback === gameRotSensor)
                        }
                    } else {
                        useVqfTilt = true
                        anyRegistered = true
                    }
                } else {
                    val tiltSensor = gameRotSensor ?: rawAcc
                    if (tiltSensor != null) {
                        val ok = registerSafe(tiltSensor, period)
                        if (!ok) {
                            primaryOk = false
                        } else {
                            anyRegistered = true
                            rotVecRegistered = (tiltSensor === gameRotSensor)
                        }
                    } else {
                        primaryOk = false
                    }
                }
            }

            if (!primaryOk || !anyRegistered) {
                mgr.unregisterListener(this)
                activeAirMouse = false
                activeTiltSteering = false
                activeVqfTilt = false
                activeExtraAccelForDsu = false
                gameRotRegistered = false
                _isRunning.value = false
                currentSteeringValue = 0f
                currentSteeringDegValue = 0f
                _steeringAngle.value = 0f
                _steeringAngleDeg.value = 0f
                _sensorHealth.value = SensorHealth.REGISTER_FAILED
                return false
            }

            activeAirMouse = wantAirMouse
            activeTiltSteering = wantTilt
            activeVqfTilt = useVqfTilt
            activeExtraAccelForDsu = extraAccelRegistered
            gameRotRegistered = rotVecRegistered
            val nowMs = SystemClock.elapsedRealtime()
            lastGyroEventMs = if ((wantAirMouse || useVqfTilt) && hardwareGyro != null) nowMs else 0L
            lastAttitudeEventMs = if (wantTilt || (wantAirMouse && hardwareGyro == null)) nowMs else 0L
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
            activeVqfTilt = false
            activeExtraAccelForDsu = false
            gameRotRegistered = false
            _isRunning.value = false
            lastGyroEventMs = 0L
            lastAttitudeEventMs = 0L
        }
        synchronized(stateLock) {
            resetInternalStateLocked()
        }
        currentSteeringValue = 0f
        currentSteeringDegValue = 0f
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
                    isoAimFilter.reset(0f, 0f)
                    aimFilterX.reset(0f)
                    aimFilterY.reset(0f)
                    tieredAimFilter.reset()
                    leadPredictor.reset()
                    clickStabilizer.reset()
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
        motionSampleListener = null
        calibrationListener = null
    }

    private fun unregisterAllLocked(mgr: SensorManager) {
        mgr.unregisterListener(this)
        runCatching {
            displayManager?.unregisterDisplayListener(displayListener)
        }
    }

    private fun postOrRun(action: Runnable) {
        val posted = synchronized(lifecycleLock) {
            val handler = if (_isRunning.value) sensorHandler else null
            if (handler != null) {
                handler.post(action)
                true
            } else {
                false
            }
        }
        if (!posted) {
            action.run()
        }
    }

    private fun resetInternalStateLocked() {
        lastGyroTsNs = 0L
        lastRotTsNs = 0L
        lastGravTsNs = 0L
        lastAccelTsNs = 0L
        lastSteerEmitNs = 0L
        lastZaruUpdateNs = 0L
        lastEmittedSteer = 0f
        lastUnwrappedSteerDeg = 0f
        hasUnwrappedSteer = false
        hybridSteerDeg = 0f
        lastSteerFilterTsNs = 0L
        emaGyroFsHz = 200f
        dRotAccX = 0f; dRotAccY = 0f; dRotAccZ = 0f
        neutralCapturePending = true
        neutralCaptureStartNs = 0L
        neutralSumGx = 0.0; neutralSumGy = 0.0; neutralSumGz = 0.0
        neutralSumQw = 0.0; neutralSumQx = 0.0; neutralSumQy = 0.0; neutralSumQz = 0.0
        neutralSampleCount = 0
        lastGyroDtSecValue = 0.01f
        hasPrevQuat = false
        hasRefQuat = false
        hasGravity = false
        hasLiveAccelSample = false
        hasGravZero = false
        gravX = 0f; gravY = 0f; gravZ = 1f
        devGravX = 0f; devGravY = 0f; devGravZ = 1f
        lastDevAxMs2 = 0f; lastDevAyMs2 = 0f; lastDevAzMs2 = ShoeGlrtDetector.STANDARD_GRAVITY
        vqf.reset()
        MotionMath.remapToScreenInto(gyroBiasDev[0], gyroBiasDev[1], gyroBiasDev[2], cachedRotation, remapBuf)
        vqf.setInitialBiasRadPerSec(remapBuf[0], remapBuf[1], remapBuf[2])
        hampelGyroX.reset()
        hampelGyroY.reset()
        hampelGyroZ.reset()
        notchGyroZ.reset()
        gyroOneEuroSteer.reset(0f)
        accelaSteer.reset(0f)
        isoAimFilter.reset(0f, 0f)
        aimFilterX.reset(0f)
        aimFilterY.reset(0f)
        tieredAimFilter.reset()
        leadPredictor.reset()
        clickStabilizer.reset()
        shoeDetector.reset()
        gravityTracker.reset()
        calibrator.reset()
        calibrationRequested = false
        autoSleeping = false
        // NOTE: Intentionally preserve `gyroBiasDev` across stop()/start()! Call `clearGyroBias()` explicitly.
        filter.clearCalibration()
        gyroUnreliable = false
        attitudeUnreliable = false
        currentSteeringValue = 0f
        currentSteeringDegValue = 0f
        hasPendingSample = false
    }

    private fun resetOrientationLocked(waitForCalm: Boolean = false) {
        hasRefQuat = false
        hasPrevQuat = false
        hasGravZero = false
        hasGravity = false
        lastUnwrappedSteerDeg = 0f
        hasUnwrappedSteer = false
        hybridSteerDeg = 0f
        lastSteerFilterTsNs = 0L
        emaGyroFsHz = 200f
        dRotAccX = 0f; dRotAccY = 0f; dRotAccZ = 0f
        neutralCapturePending = waitForCalm
        neutralCaptureStartNs = 0L
        neutralSumGx = 0.0; neutralSumGy = 0.0; neutralSumGz = 0.0
        neutralSumQw = 0.0; neutralSumQx = 0.0; neutralSumQy = 0.0; neutralSumQz = 0.0
        neutralSampleCount = 0
        lastRotTsNs = 0L
        lastGravTsNs = 0L
        lastGyroTsNs = 0L
        vqf.reset()
        MotionMath.remapToScreenInto(gyroBiasDev[0], gyroBiasDev[1], gyroBiasDev[2], cachedRotation, remapBuf)
        vqf.setInitialBiasRadPerSec(remapBuf[0], remapBuf[1], remapBuf[2])
        hampelGyroX.reset()
        hampelGyroY.reset()
        hampelGyroZ.reset()
        gyroOneEuroSteer.reset(0f)
        accelaSteer.reset(0f)
        notchGyroZ.reset()
        isoAimFilter.reset(0f, 0f)
        aimFilterX.reset(0f)
        aimFilterY.reset(0f)
        tieredAimFilter.reset()
        leadPredictor.reset()
        clickStabilizer.reset()
        autoSleeping = false
        lastEmittedSteer = 0f
        currentSteeringValue = 0f
        currentSteeringDegValue = 0f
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

    private fun areActiveSensorsFreshLocked(nowMs: Long): Boolean {
        val gyroFresh = !activeAirMouse || hardwareGyro == null ||
            (lastGyroEventMs > 0L && (nowMs - lastGyroEventMs) <= WATCHDOG_TIMEOUT_MS)
        val attNeeded = activeTiltSteering || (activeAirMouse && hardwareGyro == null)
        val attFresh = !attNeeded ||
            (lastAttitudeEventMs > 0L && (nowMs - lastAttitudeEventMs) <= WATCHDOG_TIMEOUT_MS)
        return gyroFresh && attFresh
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!_isRunning.value) return
        val nowMs = SystemClock.elapsedRealtime()
        val emitDegX: Float
        val emitDegY: Float
        val emitSteerNow: Boolean
        val emitSteerVal: Float
        val emitSteerDeg: Float
        val emitSampleNow: Boolean
        val sTsUs: Long
        val sAx: Float
        val sAy: Float
        val sAz: Float
        val sGx: Float
        val sGy: Float
        val sGz: Float
        var calEvent: CalibrationEvent? = null
        synchronized(stateLock) {
            if (!_isRunning.value) return
            when (event.sensor.type) {
                Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> {
                    lastGyroEventMs = nowMs
                    if (_sensorHealth.value == SensorHealth.NO_DATA && areActiveSensorsFreshLocked(nowMs)) {
                        updateHealthFromFlagsLocked()
                    }
                    calEvent = handleHardwareGyroLocked(event)
                }
                Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                    lastAttitudeEventMs = nowMs
                    if (_sensorHealth.value == SensorHealth.NO_DATA && areActiveSensorsFreshLocked(nowMs)) {
                        updateHealthFromFlagsLocked()
                    }
                    handleGameRotationVectorLocked(event)
                }
                Sensor.TYPE_GRAVITY -> {
                    lastAttitudeEventMs = nowMs
                    if (_sensorHealth.value == SensorHealth.NO_DATA && areActiveSensorsFreshLocked(nowMs)) {
                        updateHealthFromFlagsLocked()
                    }
                    handleGravityVectorLocked(event, isRawAccel = false)
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    lastAttitudeEventMs = nowMs
                    if (_sensorHealth.value == SensorHealth.NO_DATA && areActiveSensorsFreshLocked(nowMs)) {
                        updateHealthFromFlagsLocked()
                    }
                    handleGravityVectorLocked(event, isRawAccel = true)
                }
            }
            emitDegX = pendingDeltaX
            emitDegY = pendingDeltaY
            pendingDeltaX = 0f
            pendingDeltaY = 0f
            emitSteerNow = hasPendingSteer
            emitSteerVal = pendingSteer
            emitSteerDeg = pendingSteerDeg
            hasPendingSteer = false
            emitSampleNow = hasPendingSample
            sTsUs = pendingSampleTsUs
            sAx = pendingSampleAxG
            sAy = pendingSampleAyG
            sAz = pendingSampleAzG
            sGx = pendingSampleGxDps
            sGy = pendingSampleGyDps
            sGz = pendingSampleGzDps
            hasPendingSample = false
        }
        calEvent?.let { calibrationListener?.onCalibrationEvent(it) }
        if (emitSteerNow) {
            steeringListener?.onSteering(emitSteerVal, emitSteerDeg)
        }
        if (emitSampleNow) {
            motionSampleListener?.onMotionSample(sTsUs, sAx, sAy, sAz, sGx, sGy, sGz)
        }
        if (emitDegX != 0f || emitDegY != 0f) {
            deltaListener?.onMotionDelta(emitDegX, emitDegY)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor == null) return
        val unreliable = accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE
        var emitCalAbort = false
        synchronized(stateLock) {
            if (sensor.type == Sensor.TYPE_GYROSCOPE ||
                sensor.type == Sensor.TYPE_GYROSCOPE_UNCALIBRATED
            ) {
                gyroUnreliable = unreliable
                if (unreliable && calibrationRequested) {
                    calibrationRequested = false
                    calibrator.reset()
                    emitCalAbort = true
                }
            } else {
                attitudeUnreliable = unreliable
                if (unreliable) {
                    lastEmittedSteer = 0f
                    currentSteeringValue = 0f
                    currentSteeringDegValue = 0f
                    _steeringAngle.value = 0f
                    _steeringAngleDeg.value = 0f
                }
            }
            if (_isRunning.value) {
                updateHealthFromFlagsLocked()
            }
        }
        if (emitCalAbort) {
            calibrationListener?.onCalibrationEvent(CalibrationEvent.MOVED_ABORTED)
        }
    }

    private fun handleHardwareGyroLocked(event: SensorEvent): CalibrationEvent? {
        val wantGyro = activeAirMouse || (activeTiltSteering && activeVqfTilt)
        if (!wantGyro || event.values.size < 3) return null
        val rawGx = event.values[0]
        val rawGy = event.values[1]
        val rawGz = event.values[2]
        if (!rawGx.isFinite() || !rawGy.isFinite() || !rawGz.isFinite()) return null

        // Subtract HAL factory + temperature drift bias when TYPE_GYROSCOPE_UNCALIBRATED is active
        val compGx: Float
        val compGy: Float
        val compGz: Float
        if (usesUncalGyro && event.values.size >= 6) {
            val bx = if (event.values[3].isFinite()) event.values[3] else 0f
            val by = if (event.values[4].isFinite()) event.values[4] else 0f
            val bz = if (event.values[5].isFinite()) event.values[5] else 0f
            compGx = rawGx - bx
            compGy = rawGy - by
            compGz = rawGz - bz
        } else {
            compGx = rawGx
            compGy = rawGy
            compGz = rawGz
        }

        val prevTs = lastGyroTsNs
        if (prevTs != 0L && event.timestamp <= prevTs) return null
        lastGyroTsNs = event.timestamp

        if (gyroUnreliable) return null

        // 3-axis raw device-frame bias calibration BEFORE remapToScreen & space projection
        if (calibrationRequested) {
            return when (calibrator.addSample(compGx, compGy, compGz, candidateBiasDev)) {
                MotionFilter.BiasCalibrator3Axis.Status.COLLECTING -> null
                MotionFilter.BiasCalibrator3Axis.Status.STABLE -> {
                    gyroBiasDev[0] = candidateBiasDev[0].coerceIn(-MAX_BIAS_RAD_S, MAX_BIAS_RAD_S)
                    gyroBiasDev[1] = candidateBiasDev[1].coerceIn(-MAX_BIAS_RAD_S, MAX_BIAS_RAD_S)
                    gyroBiasDev[2] = candidateBiasDev[2].coerceIn(-MAX_BIAS_RAD_S, MAX_BIAS_RAD_S)
                    MotionMath.remapToScreenInto(gyroBiasDev[0], gyroBiasDev[1], gyroBiasDev[2], cachedRotation, remapBuf)
                    vqf.setInitialBiasRadPerSec(remapBuf[0], remapBuf[1], remapBuf[2])
                    shoeDetector.reset()
                    lastZaruUpdateNs = 0L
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
        val dt = ((event.timestamp - prevTs) * 1e-9f).coerceIn(0.0005f, 0.1f)
        if (!dt.isFinite() || dt <= 0f) return null
        lastGyroDtSecValue = dt

        // Subtract persistent 3-axis device-frame residual bias for aim pipeline
        val calGx = compGx - gyroBiasDev[0]
        val calGy = compGy - gyroBiasDev[1]
        val calGz = compGz - gyroBiasDev[2]
        if (!activeVqfTilt && activeTiltSteering && accelSensor != null) {
            dRotAccX += calGx * dt
            dRotAccY += calGy * dt
            dRotAccZ += calGz * dt
        } else {
            dRotAccX = 0f; dRotAccY = 0f; dRotAccZ = 0f
        }

        val axMs2 = if (hasLiveAccelSample) lastDevAxMs2 else devGravX * ShoeGlrtDetector.STANDARD_GRAVITY
        val ayMs2 = if (hasLiveAccelSample) lastDevAyMs2 else devGravY * ShoeGlrtDetector.STANDARD_GRAVITY
        val azMs2 = if (hasLiveAccelSample) lastDevAzMs2 else devGravZ * ShoeGlrtDetector.STANDARD_GRAVITY

        // Optional Cemuhook DSU raw IMU sample callback — always use GYRO event timestamp (µs)!
        if (motionSampleListener != null) {
            MotionMath.remapToScreenInto(calGx, calGy, calGz, cachedRotation, remapBuf)
            pendingSampleGxDps = remapBuf[0] * MotionMath.RAD_TO_DEG
            pendingSampleGyDps = remapBuf[1] * MotionMath.RAD_TO_DEG
            pendingSampleGzDps = remapBuf[2] * MotionMath.RAD_TO_DEG
            val invG = 1f / ShoeGlrtDetector.STANDARD_GRAVITY
            MotionMath.remapToScreenInto(axMs2 * invG, ayMs2 * invG, azMs2 * invG, cachedRotation, remapBuf)
            pendingSampleTsUs = event.timestamp / 1000L
            pendingSampleAxG = remapBuf[0]
            pendingSampleAyG = remapBuf[1]
            pendingSampleAzG = remapBuf[2]
            hasPendingSample = true
        }

        // Next-gen magnetic-free VQF 6D tilt steering (skips aim-gyro pipeline when air-mouse is off!)
        if (activeTiltSteering && activeVqfTilt) {
            val instFs = (1f / dt).coerceIn(20f, 500f)
            emaGyroFsHz += 0.05f * (instFs - emaGyroFsHz)
            MotionMath.remapToScreenInto(compGx, compGy, compGz, cachedRotation, remapBuf)
            val gxH = hampelGyroX.filter(remapBuf[0])
            val gyH = hampelGyroY.filter(remapBuf[1])
            var gzH = hampelGyroZ.filter(remapBuf[2])
            if (activeTiltNotchEnabled) {
                gzH = notchGyroZ.filter(gzH, emaGyroFsHz)
            }
            MotionMath.remapToScreenInto(axMs2, ayMs2, azMs2, cachedRotation, remapBuf)
            val sax = remapBuf[0]
            val say = remapBuf[1]
            val saz = remapBuf[2]

            vqf.update(gxH, gyH, gzH, sax, say, saz, dt)
            gravX = -vqf.gravDownX
            gravY = -vqf.gravDownY
            gravZ = -vqf.gravDownZ
            hasGravity = true

            val omegaXDps = vqf.corrWx * MotionMath.RAD_TO_DEG
            val omegaSteerDps = -vqf.corrWz * MotionMath.RAD_TO_DEG
            val omegaMagDps = sqrt(
                vqf.corrWx * vqf.corrWx + vqf.corrWy * vqf.corrWy + vqf.corrWz * vqf.corrWz
            ) * MotionMath.RAD_TO_DEG

            // Manual 1-tap recenter (`!hasRefQuat && !neutralCapturePending`) snaps immediately;
            // initial start (`neutralCapturePending == true`) uses 300 ms stillness-gated capture.
            if (!hasRefQuat && !neutralCapturePending) {
                System.arraycopy(vqf.qSE, 0, qRef, 0, 4)
                gravZeroAngleRad = if (hypot(vqf.gravDownX, vqf.gravDownY) > 0.25f) {
                    kotlin.math.atan2(vqf.gravDownX.toDouble(), (-vqf.gravDownY).toDouble()).toFloat()
                } else {
                    0f
                }
                hasRefQuat = true
                hasGravZero = true
                hybridSteerDeg = 0f
                lastUnwrappedSteerDeg = 0f
                hasUnwrappedSteer = true
                lastSteerFilterTsNs = event.timestamp
                gyroOneEuroSteer.reset(0f)
                accelaSteer.reset(0f)
                emitSteeringThrottledLocked(0f, event.timestamp, 0f)
            } else if (neutralCapturePending) {
                if (neutralCaptureStartNs == 0L) neutralCaptureStartNs = event.timestamp
                val elapsedNs = event.timestamp - neutralCaptureStartNs
                if (omegaMagDps < NEUTRAL_CALM_DPS) {
                    neutralSumGx += vqf.gravDownX; neutralSumGy += vqf.gravDownY; neutralSumGz += vqf.gravDownZ
                    // Align quaternion hemisphere before summing to prevent q / -q cancellation.
                    val dot = neutralSumQw * vqf.qSE[0] + neutralSumQx * vqf.qSE[1] +
                        neutralSumQy * vqf.qSE[2] + neutralSumQz * vqf.qSE[3]
                    val qSign = if (neutralSampleCount > 0 && dot < 0.0) -1.0 else 1.0
                    neutralSumQw += qSign * vqf.qSE[0]
                    neutralSumQx += qSign * vqf.qSE[1]
                    neutralSumQy += qSign * vqf.qSE[2]
                    neutralSumQz += qSign * vqf.qSE[3]
                    neutralSampleCount++
                }
                val doneCalm = neutralSampleCount >= NEUTRAL_CALM_SAMPLES
                val timedOut = elapsedNs >= NEUTRAL_CAPTURE_TIMEOUT_NS
                if (doneCalm || timedOut) {
                    val gdx: Float; val gdy: Float
                    if (neutralSampleCount > 0) {
                        val inv = 1.0 / neutralSampleCount
                        gdx = (neutralSumGx * inv).toFloat()
                        gdy = (neutralSumGy * inv).toFloat()
                        val qn = sqrt(
                            neutralSumQw * neutralSumQw + neutralSumQx * neutralSumQx +
                                neutralSumQy * neutralSumQy + neutralSumQz * neutralSumQz
                        ).coerceAtLeast(1e-9)
                        qRef[0] = (neutralSumQw / qn).toFloat()
                        qRef[1] = (neutralSumQx / qn).toFloat()
                        qRef[2] = (neutralSumQy / qn).toFloat()
                        qRef[3] = (neutralSumQz / qn).toFloat()
                    } else {
                        gdx = vqf.gravDownX; gdy = vqf.gravDownY
                        System.arraycopy(vqf.qSE, 0, qRef, 0, 4)
                    }
                    gravZeroAngleRad = if (hypot(gdx, gdy) > 0.25f) {
                        kotlin.math.atan2(gdx.toDouble(), (-gdy).toDouble()).toFloat()
                    } else {
                        0f
                    }
                    hasRefQuat = true
                    hasGravZero = true
                    neutralCapturePending = false
                    hybridSteerDeg = 0f
                    lastUnwrappedSteerDeg = 0f
                    hasUnwrappedSteer = true
                    lastSteerFilterTsNs = event.timestamp
                    gyroOneEuroSteer.reset(0f)
                    accelaSteer.reset(0f)
                    emitSteeringThrottledLocked(0f, event.timestamp, 0f)
                }
            } else {
                val rawSteerDeg = when (activeTiltSteeringPlane) {
                    SteeringPlaneMode.GRAVITY_HYBRID -> {
                        hybridSteerDeg = MotionMath.hybridAnchorStepDeg(
                            prevAngleDeg = hybridSteerDeg,
                            omegaSteerDps = omegaSteerDps,
                            omegaXDps = omegaXDps,
                            gxDown = vqf.gravDownX,
                            gyDown = vqf.gravDownY,
                            zeroAngleRad = gravZeroAngleRad,
                            dtSec = dt,
                            anchorTauGSec = activeTiltAnchorTauGSec,
                        )
                        hybridSteerDeg
                    }
                    SteeringPlaneMode.GRAVITY_WHEEL -> {
                        val wFlat = MotionMath.gravityFlatnessWeight(vqf.gravDownX, vqf.gravDownY)
                        val gDeg = MotionMath.gravityDownSteerAngleDeg(vqf.gravDownX, vqf.gravDownY, gravZeroAngleRad)
                        val tDeg = -MotionMath.extractRelativeZTwistRad(qRef, vqf.qSE) * MotionMath.RAD_TO_DEG
                        val diffDeg = MotionMath.wrapAngleRad((gDeg - tDeg) * MotionMath.DEG_TO_RAD) *
                            MotionMath.RAD_TO_DEG
                        val blended = tDeg + wFlat * diffDeg
                        lastUnwrappedSteerDeg = if (!hasUnwrappedSteer) {
                            hasUnwrappedSteer = true; blended
                        } else {
                            MotionMath.unwrapAngleDegDelta(lastUnwrappedSteerDeg, blended)
                        }
                        lastUnwrappedSteerDeg
                    }
                    SteeringPlaneMode.FREE_AXIS_3D -> {
                        val wrapped = -MotionMath.extractRelativeZTwistRad(qRef, vqf.qSE) * MotionMath.RAD_TO_DEG
                        lastUnwrappedSteerDeg = if (!hasUnwrappedSteer) {
                            hasUnwrappedSteer = true; wrapped
                        } else {
                            MotionMath.unwrapAngleDegDelta(lastUnwrappedSteerDeg, wrapped)
                        }
                        lastUnwrappedSteerDeg
                    }
                }
                filterAndEmitSteeringV2Locked(rawSteerDeg, omegaSteerDps, dt, event.timestamp)
            }
        }

        // Skip heavy aim-gyro pipeline (SHOE, isoAimFilter, clickStabilizer) when air-mouse is inactive!
        if (!activeAirMouse) return null

        // Continuous Skog (2010) SHOE GLRT runtime ZARU bias tracking
        shoeDetector.addSample(calGx, calGy, calGz, axMs2, ayMs2, azMs2, event.timestamp)
        if (shoeDetector.isBiasUpdateReady && (event.timestamp - lastZaruUpdateNs) >= ZARU_UPDATE_INTERVAL_NS) {
            lastZaruUpdateNs = event.timestamp
            gyroBiasDev[0] = (gyroBiasDev[0] + ZARU_EMA_ALPHA * shoeDetector.meanGx)
                .coerceIn(-MAX_BIAS_RAD_S, MAX_BIAS_RAD_S)
            gyroBiasDev[1] = (gyroBiasDev[1] + ZARU_EMA_ALPHA * shoeDetector.meanGy)
                .coerceIn(-MAX_BIAS_RAD_S, MAX_BIAS_RAD_S)
            gyroBiasDev[2] = (gyroBiasDev[2] + ZARU_EMA_ALPHA * shoeDetector.meanGz)
                .coerceIn(-MAX_BIAS_RAD_S, MAX_BIAS_RAD_S)
        }

        MotionMath.remapToScreenInto(calGx, calGy, calGz, cachedRotation, remapBuf)
        val sx = remapBuf[0]
        val sy = remapBuf[1]
        val sz = remapBuf[2]

        processAimGyroLocked(sx, sy, sz, dt, event.timestamp)
        return null
    }

    private fun processAimGyroLocked(sx: Float, sy: Float, sz: Float, dt: Float, timestampNs: Long) {
        val rawYawDps: Float
        val rawPitchDps: Float
        when (activeGyroSpace) {
            GyroSpace.PLAYER -> {
                rawYawDps = MotionMath.playerSpaceYawRate(
                    sy = sy,
                    sz = sz,
                    gravY = gravY,
                    gravZ = gravZ,
                    hasGravity = hasGravity,
                ) * MotionMath.RAD_TO_DEG
                rawPitchDps = -sx * MotionMath.RAD_TO_DEG
            }
            GyroSpace.LOCAL -> {
                rawYawDps = -sy * MotionMath.RAD_TO_DEG
                rawPitchDps = -sx * MotionMath.RAD_TO_DEG
            }
            GyroSpace.WORLD -> {
                if (hasGravity) {
                    MotionMath.worldSpaceGyro(sx, sy, sz, gravX, gravY, gravZ, outYawPitch = worldYawPitch)
                    rawYawDps = worldYawPitch[0] * MotionMath.RAD_TO_DEG
                    rawPitchDps = worldYawPitch[1] * MotionMath.RAD_TO_DEG
                } else {
                    rawYawDps = -sy * MotionMath.RAD_TO_DEG
                    rawPitchDps = -sx * MotionMath.RAD_TO_DEG
                }
            }
        }

        // Filter angular velocity in deg/s (zero heap alloc)
        val smoothYaw: Float
        val smoothPitch: Float
        when (activeGyroFilterMode) {
            GyroFilterMode.ISOTROPIC_ADAPTIVE -> {
                isoAimFilter.filter(rawYawDps, rawPitchDps, timestampNs)
                smoothYaw = isoAimFilter.outX
                smoothPitch = isoAimFilter.outY
            }
            GyroFilterMode.ONE_EURO -> {
                smoothYaw = aimFilterX.filter(rawYawDps, timestampNs)
                smoothPitch = aimFilterY.filter(rawPitchDps, timestampNs)
            }
            GyroFilterMode.TIERED_JSM -> {
                tieredAimFilter.filter(rawYawDps, rawPitchDps, timestampNs)
                smoothYaw = tieredAimFilter.outX
                smoothPitch = tieredAimFilter.outY
            }
            GyroFilterMode.RAW -> {
                smoothYaw = rawYawDps
                smoothPitch = rawPitchDps
            }
        }

        // Zero-alloc JSM tightening threshold directly in deg/s
        val dz = activeDeadzoneDegPerSec
        val smoothMag = hypot(smoothYaw, smoothPitch)
        val tightScale = if (dz > 1e-5f && smoothMag > 1e-6f && smoothMag < dz) {
            smoothMag / dz
        } else if (smoothMag <= 1e-6f) {
            0f
        } else {
            1f
        }
        val ty = smoothYaw * tightScale
        val tp = smoothPitch * tightScale

        // Smooth C∞ sigmoid acceleration (zero slope kinks; 1:1 when activeGyroAccel == 1.0f)
        val accelScale = MotionMath.applySigmoidGyroAccelerationScale(
            speedDegPerSec = hypot(ty, tp),
            minGain = 1.0f,
            maxGain = activeGyroAccel,
        )
        var ay = ty * accelScale
        var ap = tp * accelScale

        // Trigger-pull Heisenberg dampening while L2/R2/fire is held
        if (triggerHeld && activeTriggerDampening > 0f) {
            val dampScale = 1f - activeTriggerDampening
            ay *= dampScale
            ap *= dampScale
        }

        // Per-axis 16:9 vertical scale + invert flags
        ap *= activeVerticalScale
        val outYaw = if (filter.config.invertX) -ay else ay
        val outPitch = if (filter.config.invertY) -ap else ap

        // Unclamped angular displacement in degrees + optional zero-drift lead prediction
        val rawDegX = outYaw * dt
        val rawDegY = outPitch * dt
        leadPredictor.apply(rawDegX, rawDegY, outYaw, outPitch, dt)
        val predDegX = leadPredictor.outDeltaX
        val predDegY = leadPredictor.outDeltaY

        // Optional flat-on-desk auto-sleep with angle + motion hysteresis
        if (activeAutoSleepFlat && hasGravity) {
            val outSpeed = hypot(outYaw, outPitch)
            val flatEnter = abs(gravZ) > AUTO_SLEEP_FLAT_Z_ENTER
            val flatExit = abs(gravZ) < AUTO_SLEEP_FLAT_Z_EXIT
            if (!autoSleeping) {
                if (flatEnter && (shoeDetector.isSteady || outSpeed < AUTO_SLEEP_STILL_DPS)) {
                    autoSleeping = true
                }
            } else if (flatExit || outSpeed > AUTO_SLEEP_WAKE_DPS) {
                autoSleeping = false
            }
            if (autoSleeping) return
        } else if (autoSleeping) {
            autoSleeping = false
        }

        // Heisenberg click-freeze + pre-tap rollback buffer
        val finalDegX: Float
        val finalDegY: Float
        if (activeClickFreezeEnabled) {
            val speedDps = hypot(rawYawDps, rawPitchDps)
            if (!clickStabilizer.filterAndRecord(timestampNs, predDegX, predDegY, speedDps)) {
                return
            }
            finalDegX = clickStabilizer.outX
            finalDegY = clickStabilizer.outY
        } else {
            finalDegX = predDegX
            finalDegY = predDegY
        }

        if (abs(finalDegX) > 1e-4f || abs(finalDegY) > 1e-4f) {
            pendingDeltaX = finalDegX
            pendingDeltaY = finalDegY
        }
    }

    private fun handleGameRotationVectorLocked(event: SensorEvent) {
        if (event.values.size < 3) return
        if (!event.values[0].isFinite() || !event.values[1].isFinite() || !event.values[2].isFinite()) return
        if (event.values.size >= 4 && !event.values[3].isFinite()) return

        val prevTs = lastRotTsNs
        if (prevTs != 0L && event.timestamp <= prevTs) return
        lastRotTsNs = event.timestamp

        if (attitudeUnreliable) return

        SensorManager.getQuaternionFromVector(qCurr, event.values)
        val rawQw = qCurr[0]; val rawQx = qCurr[1]; val rawQy = qCurr[2]; val rawQz = qCurr[3]
        if (!rawQw.isFinite() || !rawQx.isFinite() || !rawQy.isFinite() || !rawQz.isFinite()) return
        val qNorm = sqrt(rawQw * rawQw + rawQx * rawQx + rawQy * rawQy + rawQz * rawQz)
        if (!qNorm.isFinite() || qNorm < 1e-6f) return
        val invQ = 1f / qNorm
        val qw = rawQw * invQ
        val qx = rawQx * invQ
        val qy = rawQy * invQ
        val qz = rawQz * invQ
        qCurr[0] = qw; qCurr[1] = qx; qCurr[2] = qy; qCurr[3] = qz

        val rot = cachedRotation

        // Extract gravity vector in device coords from unit quaternion [w, x, y, z]
        val devGx = 2f * (qx * qz - qw * qy)
        val devGy = 2f * (qy * qz + qw * qx)
        val devGz = qw * qw - qx * qx - qy * qy + qz * qz
        val devNorm = sqrt(devGx * devGx + devGy * devGy + devGz * devGz).coerceAtLeast(1e-4f)
        devGravX = devGx / devNorm
        devGravY = devGy / devNorm
        devGravZ = devGz / devNorm

        MotionMath.remapToScreenInto(devGravX, devGravY, devGravZ, rot, remapBuf)
        gravX = remapBuf[0]
        gravY = remapBuf[1]
        gravZ = remapBuf[2]
        hasGravity = true

        // Instant 1-tap reference quaternion capture
        if (!hasRefQuat) {
            System.arraycopy(qCurr, 0, qRef, 0, 4)
            hasRefQuat = true
            System.arraycopy(qCurr, 0, qPrev, 0, 4)
            hasPrevQuat = true
            lastUnwrappedSteerDeg = 0f
            hasUnwrappedSteer = true
            gyroOneEuroSteer.reset(0f)
            accelaSteer.reset(0f)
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

            val rx = deltaRotVec[0] / dt
            val ry = deltaRotVec[1] / dt
            val rz = deltaRotVec[2] / dt
            MotionMath.remapToScreenInto(rx, ry, rz, rot, remapBuf)
            val sx = remapBuf[0]
            val sy = remapBuf[1]
            val sz = remapBuf[2]

            if (motionSampleListener != null) {
                val axMs2 = if (hasLiveAccelSample) lastDevAxMs2 else devGravX * ShoeGlrtDetector.STANDARD_GRAVITY
                val ayMs2 = if (hasLiveAccelSample) lastDevAyMs2 else devGravY * ShoeGlrtDetector.STANDARD_GRAVITY
                val azMs2 = if (hasLiveAccelSample) lastDevAzMs2 else devGravZ * ShoeGlrtDetector.STANDARD_GRAVITY
                val invG = 1f / ShoeGlrtDetector.STANDARD_GRAVITY
                MotionMath.remapToScreenInto(axMs2 * invG, ayMs2 * invG, azMs2 * invG, rot, remapBuf)
                pendingSampleTsUs = event.timestamp / 1000L
                pendingSampleAxG = remapBuf[0]
                pendingSampleAyG = remapBuf[1]
                pendingSampleAzG = remapBuf[2]
                pendingSampleGxDps = sx * MotionMath.RAD_TO_DEG
                pendingSampleGyDps = sy * MotionMath.RAD_TO_DEG
                pendingSampleGzDps = sz * MotionMath.RAD_TO_DEG
                hasPendingSample = true
            }

            processAimGyroLocked(sx, sy, sz, dt, event.timestamp)
        }
    }

    private fun handleGravityVectorLocked(event: SensorEvent, isRawAccel: Boolean) {
        if (event.values.size < 3) return
        val vx = event.values[0]
        val vy = event.values[1]
        val vz = event.values[2]
        if (!vx.isFinite() || !vy.isFinite() || !vz.isFinite()) return

        val prevTs = if (isRawAccel) lastAccelTsNs else lastGravTsNs
        if (prevTs != 0L && event.timestamp <= prevTs) return
        if (isRawAccel) {
            lastAccelTsNs = event.timestamp
            lastDevAxMs2 = vx
            lastDevAyMs2 = vy
            lastDevAzMs2 = vz
            hasLiveAccelSample = true
        } else {
            lastGravTsNs = event.timestamp
            if (!hasLiveAccelSample) {
                lastDevAxMs2 = vx
                lastDevAyMs2 = vy
                lastDevAzMs2 = vz
            }
        }

        if (attitudeUnreliable) return
        // When VQF 6D owns tilt steering, gyro loop consumes lastDevAx/y/z directly.
        if (activeVqfTilt) return

        val gx: Float
        val gy: Float
        val gz: Float
        if (isRawAccel) {
            val dt = if (prevTs == 0L) 0.01f else ((event.timestamp - prevTs) * 1e-9f).coerceIn(0.001f, 0.2f)
            val invG = 1f / ShoeGlrtDetector.STANDARD_GRAVITY
            gravityTracker.update(vx * invG, vy * invG, vz * invG, dt, dRotAccX, dRotAccY, dRotAccZ)
            dRotAccX = 0f; dRotAccY = 0f; dRotAccZ = 0f
            gx = gravityTracker.gravX
            gy = gravityTracker.gravY
            gz = gravityTracker.gravZ
        } else {
            val norm = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-4f)
            gx = vx / norm
            gy = vy / norm
            gz = vz / norm
        }

        // If TYPE_GAME_ROTATION_VECTOR is actively registered, let it own gravity/steering; accel still feeds SHOE/DSU
        if (gameRotRegistered) return

        devGravX = gx
        devGravY = gy
        devGravZ = gz
        MotionMath.remapToScreenInto(gx, gy, gz, cachedRotation, remapBuf)
        val sgx = remapBuf[0]
        val sgy = remapBuf[1]
        val sgz = remapBuf[2]
        gravX = sgx
        gravY = sgy
        gravZ = sgz
        hasGravity = true

        if (!activeTiltSteering) return

        // Flat-on-table singularity guard (unit vector threshold matching 1.5 m/s^2 / 9.81 ≈ 0.153)
        if (hypot(sgx, sgy) < 0.153f) return

        val rawAngleRad = kotlin.math.atan2(sgx.toDouble(), sgy.toDouble()).toFloat()
        if (!hasGravZero) {
            gravZeroAngleRad = rawAngleRad
            hasGravZero = true
            lastUnwrappedSteerDeg = 0f
            hasUnwrappedSteer = true
            gyroOneEuroSteer.reset(0f)
            accelaSteer.reset(0f)
            emitSteeringThrottledLocked(0f, event.timestamp)
            return
        }

        // Negated angle so CW/right turn maps to +lx (matching quaternion -twistRad!)
        val relRad = MotionMath.gravitySteerAngleRad(sgx, sgy, gravZeroAngleRad)
        filterAndEmitSteeringLocked(relRad * MotionMath.RAD_TO_DEG, event.timestamp)
    }

    private fun filterAndEmitSteeringLocked(wrappedRawDeg: Float, timestampNs: Long) {
        val unwrappedDeg = if (!hasUnwrappedSteer) {
            hasUnwrappedSteer = true
            wrappedRawDeg
        } else {
            MotionMath.unwrapAngleDegDelta(lastUnwrappedSteerDeg, wrappedRawDeg)
        }
        lastUnwrappedSteerDeg = unwrappedDeg
        val dt = if (lastSteerFilterTsNs > 0L && timestampNs > lastSteerFilterTsNs) {
            ((timestampNs - lastSteerFilterTsNs) * 1e-9f).coerceIn(0.0005f, 0.2f)
        } else {
            0.01f
        }
        lastSteerFilterTsNs = timestampNs
        filterAndEmitSteeringV2Locked(unwrappedDeg, Float.NaN, dt, timestampNs)
    }

    private fun filterAndEmitSteeringV2Locked(
        unwrappedDeg: Float,
        omegaSteerDps: Float,
        dtSec: Float,
        timestampNs: Long,
    ) {
        val filteredUnwrapped = when (activeTiltFilterMode) {
            TiltFilterMode.GYRO_ONE_EURO -> gyroOneEuroSteer.filter(unwrappedDeg, omegaSteerDps, dtSec)
            TiltFilterMode.ACCELA -> accelaSteer.filter(unwrappedDeg, dtSec)
            TiltFilterMode.RAW -> unwrappedDeg
        }

        // Optional bounded velocity lead compensation (LaViola DES-style, faded below 10 deg/s)
        var shapedDeg = filteredUnwrapped
        if (activeTiltLeadCompMs > 0.1f && omegaSteerDps.isFinite()) {
            val leadFade = MotionMath.smoothstep(8f, 20f, abs(omegaSteerDps))
            val leadOffset = (activeTiltLeadCompMs * 0.001f * omegaSteerDps * leadFade).coerceIn(-2.0f, 2.0f)
            shapedDeg += leadOffset
        }

        val displayDeg = if (abs(activeTiltMaxAngleDeg) >= 85f) {
            shapedDeg.coerceIn(-180f, 180f)
        } else {
            MotionMath.wrapAngleRad(shapedDeg * MotionMath.DEG_TO_RAD) * MotionMath.RAD_TO_DEG
        }
        val steer = MotionMath.applySteeringCurve(
            angleDeg = displayDeg,
            maxAngleDeg = activeTiltMaxAngleDeg,
            deadzoneDeg = activeTiltDeadzoneDeg,
            exponent = activeTiltExponent,
            antiDeadzone = activeTiltAntiDeadzone,
            blendWidth = DEFAULT_TILT_BLEND_WIDTH,
            invert = activeTiltInvertSteer,
            curveType = activeTiltCurveType,
            sCurveMix = activeTiltSCurveMix,
        )
        emitSteeringThrottledLocked(steer, timestampNs, displayDeg)
    }

    private fun emitSteeringThrottledLocked(steer: Float, timestampNs: Long, rawDeg: Float = 0f) {
        val clamped = steer.coerceIn(-1f, 1f)
        val isZeroSnap = clamped == 0f && lastEmittedSteer != 0f
        val elapsedNs = timestampNs - lastSteerEmitNs
        // 250Hz (4ms) direct-path steering emission bypassing Compose VSync
        if (isZeroSnap || (elapsedNs >= 4_000_000L && abs(clamped - lastEmittedSteer) >= 0.003f)) {
            val cleanDeg = if (clamped == 0f && abs(rawDeg) <= activeTiltDeadzoneDeg) 0f else rawDeg
            lastSteerEmitNs = timestampNs
            lastEmittedSteer = clamped
            currentSteeringValue = clamped
            currentSteeringDegValue = cleanDeg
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

        const val DEFAULT_VERTICAL_SCALE = 0.89f
        const val DEFAULT_SMOOTH_THRESHOLD_DPS = 4.0f
        const val DEFAULT_TILT_ANTI_DEADZONE = 0.0f
        const val DEFAULT_TILT_BLEND_WIDTH = 0.12f
        const val ZARU_EMA_ALPHA = 0.025f
        const val ZARU_MIN_STILL_NS = 500_000_000L
        const val ZARU_UPDATE_INTERVAL_NS = 100_000_000L
        private const val NEUTRAL_CALM_DPS = 15.0f
        private const val NEUTRAL_CALM_SAMPLES = 5
        private const val NEUTRAL_CAPTURE_TIMEOUT_NS = 300_000_000L
        private const val MAX_BIAS_DEG_S = 15f
        private const val MAX_BIAS_RAD_S = MAX_BIAS_DEG_S * MotionMath.DEG_TO_RAD
        private const val AUTO_SLEEP_FLAT_Z_ENTER = 0.94f
        private const val AUTO_SLEEP_FLAT_Z_EXIT = 0.90f
        private const val AUTO_SLEEP_STILL_DPS = 2.0f
        private const val AUTO_SLEEP_WAKE_DPS = 8.0f

        fun unpackRollbackX(packed: Long): Float = ClickStabilizer.unpackX(packed)
        fun unpackRollbackY(packed: Long): Float = ClickStabilizer.unpackY(packed)

        private fun sanitizeBiasDegPerSec(value: Float): Float =
            value.takeIf { it.isFinite() }?.coerceIn(-MAX_BIAS_DEG_S, MAX_BIAS_DEG_S) ?: 0f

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
            val nameVendor = "$name $vendor".lowercase(Locale.ROOT)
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
