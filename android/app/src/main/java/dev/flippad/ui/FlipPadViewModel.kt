package dev.flippad.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.flippad.audio.KeySoundSynth
import dev.flippad.audio.SwitchSoundProfile
import dev.flippad.bluetooth.BluetoothHidManager
import dev.flippad.bluetooth.HidDiagnostics
import dev.flippad.data.ControlRemapKind
import dev.flippad.data.FlipPadPrefs
import dev.flippad.data.FlipPadSettings
import dev.flippad.data.GamepadControlConfig
import dev.flippad.data.GamepadControlId
import dev.flippad.data.GamepadGlyphStyle
import dev.flippad.data.GamepadGyroMode
import dev.flippad.data.GamepadLayoutConfig
import dev.flippad.data.GamepadLayoutPreset
import dev.flippad.data.GamepadLayoutPresets
import dev.flippad.data.GyroActivationMode
import dev.flippad.data.HostProfile
import dev.flippad.data.UpdateMode
import dev.flippad.updater.UpdateManager
import dev.flippad.updater.UpdateState
import dev.flippad.domain.ActionSequenceParser
import dev.flippad.domain.AppMacroProfile
import dev.flippad.domain.BondedHost
import dev.flippad.domain.BuiltInMacros
import dev.flippad.domain.ChordScheduler
import dev.flippad.domain.GamepadButtons
import dev.flippad.domain.GamepadState
import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.KeyEventPayload
import dev.flippad.domain.KeyModifiers
import dev.flippad.domain.MacroPreset
import dev.flippad.domain.MacroStep
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.MouseState
import dev.flippad.domain.PointerMath
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus
import dev.flippad.sensors.MotionEngine
import dev.flippad.sensors.MotionMath
import dev.flippad.domain.LinkState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import dev.flippad.transport.ConnectionHub
import dev.flippad.transport.DiscoveredHost
import dev.flippad.transport.ParsedConnectUri
import dev.flippad.transport.PendingPairApproval
import dev.flippad.transport.WakeOnLan
import dev.flippad.ui.components.FlipPadTab
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

internal fun shouldBlockInputForOledDim(oledDimMode: Boolean): Boolean = oledDimMode

internal suspend fun executeImeReplaceSteps(
    backspaceCount: Int,
    insertText: String,
    sendBackspaces: suspend (Int) -> Unit,
    sendInsert: suspend (String) -> Unit,
) {
    if (backspaceCount > 0) sendBackspaces(backspaceCount)
    if (insertText.isNotEmpty()) sendInsert(insertText)
}

class FlipPadViewModel(
    val hub: ConnectionHub,
    val bluetooth: BluetoothHidManager,
    val prefs: FlipPadPrefs,
    val motionEngine: MotionEngine,
    val keySound: KeySoundSynth,
) : ViewModel() {

    val settings: StateFlow<FlipPadSettings> = prefs.settings
    val customMacros: StateFlow<List<MacroPreset>> = prefs.macros
    val customLayouts: StateFlow<List<GamepadLayoutConfig>> = prefs.customLayouts
    val activeLayouts: StateFlow<Map<String, GamepadLayoutConfig>> = prefs.activeLayouts
    val hostProfiles: StateFlow<List<HostProfile>> = prefs.hostProfiles
    val activeMode: StateFlow<TransportMode> = hub.activeMode
    val status: StateFlow<TransportStatus> = hub.status
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = hub.discoveredHosts
    val pendingApproval: StateFlow<PendingPairApproval?> = hub.pendingApproval
    val isScanning: StateFlow<Boolean> = hub.isScanning
    val activeAppProfile: StateFlow<AppMacroProfile?> = hub.activeAppProfile
    val foregroundAppName: StateFlow<String?> = hub.foregroundAppName
    val diagnosticsLog: StateFlow<List<String>> = hub.diagnosticsLog
    val batteryLevel: StateFlow<Int> = hub.batteryLevel
    val pcClipboardText: StateFlow<String?> = hub.pcClipboardText
    val bondedHosts: StateFlow<List<BondedHost>> = bluetooth.bondedHosts
    val btRegistered: StateFlow<Boolean> = bluetooth.isRegistered
    val btDiagnostics: StateFlow<HidDiagnostics> = bluetooth.diagnostics
    val steeringAngle: StateFlow<Float> = motionEngine.steeringAngle
    val steeringAngleDeg: StateFlow<Float> = motionEngine.steeringAngleDeg
    val sensorHealth: StateFlow<MotionEngine.SensorHealth> = motionEngine.sensorHealth

    private val _selectedTab = MutableStateFlow(FlipPadTab.PAD)
    val selectedTab: StateFlow<FlipPadTab> = _selectedTab.asStateFlow()

    private val _airMouseActive = MutableStateFlow(false)
    val airMouseActive: StateFlow<Boolean> = _airMouseActive.asStateFlow()

    private val _tiltSteeringActive = MutableStateFlow(false)
    val tiltSteeringActive: StateFlow<Boolean> = _tiltSteeringActive.asStateFlow()

    private val _clutchActive = MutableStateFlow(false)
    val clutchActive: StateFlow<Boolean> = _clutchActive.asStateFlow()

    private val _landscapeLocked = MutableStateFlow(false)
    val landscapeLocked: StateFlow<Boolean> = _landscapeLocked.asStateFlow()

    private val _gamepadEditMode = MutableStateFlow(false)
    val gamepadEditMode: StateFlow<Boolean> = _gamepadEditMode.asStateFlow()

    private val _selectedControlId = MutableStateFlow<GamepadControlId?>(null)
    val selectedControlId: StateFlow<GamepadControlId?> = _selectedControlId.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _pendingQrConnect = MutableStateFlow<ParsedConnectUri?>(null)
    val pendingQrConnect: StateFlow<ParsedConnectUri?> = _pendingQrConnect.asStateFlow()

    private val _pendingSharedText = MutableStateFlow<String?>(null)
    val pendingSharedText: StateFlow<String?> = _pendingSharedText.asStateFlow()

    private val _btHasPermission = MutableStateFlow(bluetooth.hasRequiredPermissions())
    val btHasPermission: StateFlow<Boolean> = _btHasPermission.asStateFlow()

    private val _btEnabled = MutableStateFlow(bluetooth.isBluetoothEnabled())
    val btEnabled: StateFlow<Boolean> = _btEnabled.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private val _updateBannerDismissedVersion = MutableStateFlow<String?>(null)
    val updateBannerDismissedVersion: StateFlow<String?> = _updateBannerDismissedVersion.asStateFlow()

    private val _updatePopupDismissedVersion = MutableStateFlow<String?>(null)
    val updatePopupDismissedVersion: StateFlow<String?> = _updatePopupDismissedVersion.asStateFlow()

    private val _updateCancelledForSession = MutableStateFlow(false)
    val updateCancelledForSession: StateFlow<Boolean> = _updateCancelledForSession.asStateFlow()

    private val updaterLock = Any()

    @Volatile
    private var updateManager: UpdateManager? = null
    private var updaterCollectJob: Job? = null
    private var updaterCancelCollectJob: Job? = null

    private val mouseButtons = AtomicInteger(0)

    private val gamepadStateLock = Any()
    private var latestGamepadState: GamepadState = GamepadState.NEUTRAL
    private var faceButtonsMask: Int = 0
    private var paddleButtonsMask: Int = 0

    private val heldControlButtons = LinkedHashMap<GamepadControlId, Int>()
    private val controlBtnLock = Any()

    @Volatile
    private var appInForeground: Boolean = true

    private val heldRemapKeys = LinkedHashMap<GamepadControlId, Pair<Int, List<Int>>>()
    private val remapKeyLock = Any()

    private val accLock = Any()
    private val gyroXAcc = PointerMath.FractionalAccumulator()
    private val gyroYAcc = PointerMath.FractionalAccumulator()
    private val lastRightStickNs = AtomicLong(0L)
    private val rightStickActive = AtomicBoolean(false)
    private val rightStickResetJob = AtomicReference<Job?>(null)
    private val inputEpoch = AtomicLong(0L)
    private val inputJobsLock = Any()
    private val activeInputJobs = ArrayList<Job>()
    private val activeZoomTokens = HashSet<Long>()
    private val nextZoomToken = AtomicLong(1L)
    private var imeQueueJob: Job? = null
    private val imePendingQueue = ArrayDeque<Pair<Int, String>>()
    private val imeQueueLock = Any()
    private var toastJob: Job? = null

    @Volatile
    private var l2HeldForGyro: Boolean = false

    @Volatile
    private var r2HeldForGyro: Boolean = false

    @Volatile
    private var dsuListenerAttached: Boolean = false

    private val motionSampleListener = MotionEngine.MotionSampleListener { tsUs, axG, ayG, azG, gxDps, gyDps, gzDps ->
        val cur = prefs.currentSettings()
        if (!cur.dsuStreamEnabled ||
            !appInForeground ||
            status.value.state != LinkState.CONNECTED ||
            cur.oledDimMode
        ) {
            return@MotionSampleListener
        }
        hub.sendMotion(tsUs, axG, ayG, azG, gxDps, gyDps, gzDps)
    }

    init {
        val initialSettings = prefs.currentSettings()
        keySound.profile = initialSettings.soundProfile
        bluetooth.setLogCallback { msg -> hub.appendLog("BT", msg.removePrefix("[BT] ")) }
        bluetooth.setDescriptorProfile(initialSettings.descriptorProfile)
        if (initialSettings.gyroBiasX != 0f || initialSettings.gyroBiasY != 0f || initialSettings.gyroBiasZ != 0f) {
            motionEngine.setInitialGyroBias(
                initialSettings.gyroBiasX,
                initialSettings.gyroBiasY,
                initialSettings.gyroBiasZ,
            )
        }
        applyMotionConfig(initialSettings)

        // Zero-boxing primitive callback invoked directly on FlipPad-Sensors off the Main thread.
        motionEngine.setMotionDeltaListener { degX, degY ->
            val cur = prefs.currentSettings()
            if (!_airMouseActive.value ||
                _clutchActive.value ||
                !appInForeground ||
                status.value.state != LinkState.CONNECTED ||
                cur.oledDimMode
            ) {
                return@setMotionDeltaListener
            }
            val nowNs = System.nanoTime()
            val dtSec = motionEngine.lastGyroDtSec().coerceIn(0.002f, 0.05f)

            val tab = _selectedTab.value
            val isPadAirMouse = tab == FlipPadTab.PAD || tab == FlipPadTab.KEY
            val isGameActive = tab == FlipPadTab.GAME && !_gamepadEditMode.value
            val gameMode = cur.gamepadGyroMode
            if (isGameActive && !isGamepadGyroGateOpen(cur.gyroActivationMode)) {
                zeroRightStickIfActive()
                return@setMotionDeltaListener
            }

            if (isPadAirMouse || (isGameActive && gameMode == GamepadGyroMode.AIR_MOUSE)) {
                // 1.0 sensitivity ≈ 16 px per degree of physical turn (smooth tracking + fast flicks)
                val scale = cur.gyroSensitivity * 16f
                val dx: Int
                val dy: Int
                synchronized(accLock) {
                    dx = gyroXAcc.apply(degX, scale)
                    dy = gyroYAcc.apply(degY, scale)
                }
                if (dx != 0 || dy != 0) {
                    sendMouseDelta(dx, dy, 0, 0, null)
                }
            } else if (isGameActive && gameMode == GamepadGyroMode.RIGHT_STICK) {
                val yawDps = (degX / dtSec) * cur.gyroSensitivity
                val pitchDps = (degY / dtSec) * cur.gyroSensitivity
                // Note: MotionEngine tightening v*(|v|/T) < T iff |v| < T, so deadzoneDegPerSec = cur.gyroDeadzone
                // turns the soft taper below T into a crisp zero floor without double-deadzoning above T.
                val (rx, ry) = MotionMath.gyroRateToRightStick(
                    yawDegPerSec = yawDps,
                    pitchDegPerSec = pitchDps,
                    maxTurnRateDegPerSec = 90f,
                    antiDeadzone = 0.0f,
                    curveGamma = 1.0f,
                    maxOutput = 0.98f,
                    deadzoneDegPerSec = cur.gyroDeadzone,
                )
                val epoch = inputEpoch.get()
                val toSend: GamepadState? = synchronized(gamepadStateLock) {
                    if (inputEpoch.get() != epoch || !_airMouseActive.value || prefs.currentSettings().oledDimMode) {
                        null
                    } else {
                        val next = latestGamepadState.copy(
                            rx = rx.coerceIn(-1f, 1f),
                            ry = ry.coerceIn(-1f, 1f),
                            buttons = faceButtonsMask or paddleButtonsMask,
                        )
                        latestGamepadState = next
                        next
                    }
                }
                if (toSend != null) {
                    hub.sendGamepad(toSend)
                }
                if (rx != 0f || ry != 0f) {
                    lastRightStickNs.set(nowNs)
                    rightStickActive.set(true)
                    ensureRightStickResetWatcher()
                } else {
                    rightStickActive.set(false)
                }
            }
        }

        // Zero-latency direct tilt-steering callback on FlipPad-Sensors (bypasses Main UI thread & Compose VSync!)
        motionEngine.setSteeringListener { steer, _ ->
            val cur = prefs.currentSettings()
            if (!_tiltSteeringActive.value ||
                !appInForeground ||
                status.value.state != LinkState.CONNECTED ||
                cur.oledDimMode ||
                _gamepadEditMode.value ||
                _selectedTab.value != FlipPadTab.GAME ||
                cur.gamepadGyroMode != GamepadGyroMode.TILT_STEER
            ) {
                return@setSteeringListener
            }
            if (!isGamepadGyroGateOpen(cur.gyroActivationMode)) {
                return@setSteeringListener
            }
            val epoch = inputEpoch.get()
            val toSend: GamepadState? = synchronized(gamepadStateLock) {
                if (inputEpoch.get() != epoch || !_tiltSteeringActive.value || prefs.currentSettings().oledDimMode) {
                    null
                } else {
                    val next = latestGamepadState.copy(
                        lx = steer.coerceIn(-1f, 1f),
                        buttons = faceButtonsMask or paddleButtonsMask,
                    )
                    latestGamepadState = next
                    next
                }
            }
            if (toSend != null) {
                hub.sendGamepad(toSend)
            }
        }

        motionEngine.setCalibrationListener { event ->
            when (event) {
                MotionEngine.CalibrationEvent.DONE -> {
                    persistGyroBiasIfChanged(force = true)
                    showMessage("Gyro calibrated")
                }
                MotionEngine.CalibrationEvent.MOVED_ABORTED -> showMessage("Hold still to calibrate gyro")
                MotionEngine.CalibrationEvent.RECENTERED -> Unit
            }
        }

        // Auto-navigate to Touchpad (PAD) when user connects from the LINK screen and gate sensors on link state.
        viewModelScope.launch {
            var prevState: LinkState = hub.status.value.state
            hub.status.collect { next ->
                if (prevState == LinkState.CONNECTING && next.state == LinkState.CONNECTED) {
                    if (_selectedTab.value == FlipPadTab.LINK) {
                        _selectedTab.value = FlipPadTab.PAD
                    }
                    showMessage("Connected to ${next.label}")
                }
                val linkChanged = (prevState == LinkState.CONNECTED) != (next.state == LinkState.CONNECTED)
                prevState = next.state
                if (linkChanged) {
                    syncMotionEngineState()
                }
            }
        }
    }

    private fun applyMotionConfig(cur: FlipPadSettings) {
        motionEngine.updateConfig(
            sensitivity = cur.gyroSensitivity,
            deadzoneDegPerSec = cur.gyroDeadzone,
            invertX = cur.gyroInvertX,
            invertY = cur.gyroInvertY,
            tiltMaxAngleDeg = cur.tiltMaxAngleDeg,
            tiltDeadzoneDeg = cur.tiltDeadzoneDeg,
            antiDeadzone = cur.tiltAntiDeadzone,
            exponent = cur.tiltExponent,
            tiltCurveType = cur.tiltCurveType,
            tiltSCurveMix = cur.tiltSCurveMix,
            tiltInvertSteer = cur.tiltInvertSteer,
            tiltSteeringPlane = cur.tiltSteeringPlane,
            tiltFilterMode = cur.tiltFilterMode,
            tiltMinCutoffHz = cur.tiltMinCutoffHz,
            tiltBeta = cur.tiltBeta,
            tiltMaxCutoffHz = cur.tiltMaxCutoffHz,
            tiltTremorGateDps = cur.tiltTremorGateDps,
            tiltRtcBoost = cur.tiltRtcBoost,
            tiltAnchorTauGSec = cur.tiltAnchorTauGSec,
            tiltVqfTauAccSec = cur.tiltVqfTauAccSec,
            tiltNotchEnabled = cur.tiltNotchEnabled,
            tiltNotchFreqHz = cur.tiltNotchFreqHz,
            tiltNotchQ = cur.tiltNotchQ,
            tiltLeadCompMs = cur.tiltLeadCompMs,
            gyroAccel = cur.gyroAccel,
            gyroSpace = cur.gyroSpace,
            gyroFilterMode = cur.gyroFilterMode,
            verticalScale = cur.gyroVerticalScale,
            smoothThresholdDegPerSec = cur.gyroSmoothThresholdDps,
            leadCompMs = cur.gyroLeadCompMs,
            triggerDampening = cur.gyroTriggerDampening,
            clickFreezeEnabled = cur.gyroClickFreeze,
            autoSleepFlat = cur.gyroAutoSleepFlat,
        )
    }

    private fun isGamepadGyroGateOpen(activation: GyroActivationMode): Boolean = when (activation) {
        GyroActivationMode.TOGGLE -> true
        GyroActivationMode.HOLD_L2 -> l2HeldForGyro
        GyroActivationMode.HOLD_R2 -> r2HeldForGyro
        GyroActivationMode.HOLD_L2_OR_R2 -> l2HeldForGyro || r2HeldForGyro
    }

    private fun updateTriggerGyroFlags(state: GamepadState) {
        val l2 = state.lt > 0.20f || (state.buttons and GamepadButtons.LT_BTN) != 0
        val r2 = state.rt > 0.20f || (state.buttons and GamepadButtons.RT_BTN) != 0
        l2HeldForGyro = l2
        r2HeldForGyro = r2
        val cur = prefs.currentSettings()
        val act = cur.gyroActivationMode
        val isTilt = cur.gamepadGyroMode == GamepadGyroMode.TILT_STEER
        // Never apply FPS ADS trigger dampening during racing gas/brake (TILT_STEER)!
        val dampenHeld = if (isTilt) {
            false
        } else {
            when (act) {
                GyroActivationMode.HOLD_L2 -> r2
                else -> l2 || r2
            }
        }
        motionEngine.setTriggerHeld(dampenHeld)
        if (!isGamepadGyroGateOpen(act)) {
            if (isTilt) {
                val toSend = synchronized(gamepadStateLock) {
                    if (latestGamepadState.lx != 0f) {
                        val cleared = latestGamepadState.copy(
                            lx = 0f,
                            buttons = faceButtonsMask or paddleButtonsMask,
                        )
                        latestGamepadState = cleared
                        cleared
                    } else {
                        null
                    }
                }
                if (toSend != null) hub.sendGamepad(toSend)
            } else {
                zeroRightStickIfActive()
            }
        }
    }

    private fun zeroRightStickIfActive() {
        if (!rightStickActive.getAndSet(false)) return
        val toSend = synchronized(gamepadStateLock) {
            if (latestGamepadState.rx != 0f || latestGamepadState.ry != 0f) {
                val cleared = latestGamepadState.copy(
                    rx = 0f,
                    ry = 0f,
                    buttons = faceButtonsMask or paddleButtonsMask,
                )
                latestGamepadState = cleared
                cleared
            } else {
                null
            }
        }
        if (toSend != null) hub.sendGamepad(toSend)
    }

    private fun ensureRightStickResetWatcher() {
        val current = rightStickResetJob.get()
        if (current?.isActive == true) return
        val launched = viewModelScope.launch {
            try {
                while (rightStickActive.get()) {
                    delay(20L)
                    if (System.nanoTime() - lastRightStickNs.get() >= 28_000_000L) {
                        zeroRightStickIfActive()
                        break
                    }
                }
            } finally {
                rightStickResetJob.compareAndSet(coroutineContext[Job], null)
            }
        }
        if (!rightStickResetJob.compareAndSet(current, launched)) {
            launched.cancel()
        }
    }

    private fun persistGyroBiasIfChanged(force: Boolean = false) {
        val b = motionEngine.getGyroBiasDegPerSec()
        if (b.size < 3 || !b[0].isFinite() || !b[1].isFinite() || !b[2].isFinite()) return
        val cur = prefs.currentSettings()
        val delta = maxOf(
            abs(b[0] - cur.gyroBiasX),
            abs(b[1] - cur.gyroBiasY),
            abs(b[2] - cur.gyroBiasZ),
        )
        if (force || delta > 0.02f) {
            prefs.updateSettings {
                it.copy(gyroBiasX = b[0], gyroBiasY = b[1], gyroBiasZ = b[2])
            }
        }
    }

    private fun emitClickStartRollback() {
        val cur = prefs.currentSettings()
        if (!cur.gyroClickFreeze || !_airMouseActive.value || _clutchActive.value) return
        val tab = _selectedTab.value
        val isAim = tab == FlipPadTab.PAD || tab == FlipPadTab.KEY ||
            (tab == FlipPadTab.GAME && !_gamepadEditMode.value && cur.gamepadGyroMode == GamepadGyroMode.AIR_MOUSE)
        if (!isAim || status.value.state != LinkState.CONNECTED || cur.oledDimMode) return
        val packed = motionEngine.onClickStart()
        val rx = MotionEngine.unpackRollbackX(packed)
        val ry = MotionEngine.unpackRollbackY(packed)
        if (rx == 0f && ry == 0f) return
        val scale = cur.gyroSensitivity * 16f
        val dx: Int
        val dy: Int
        synchronized(accLock) {
            dx = gyroXAcc.apply(rx, scale)
            dy = gyroYAcc.apply(ry, scale)
        }
        if (dx != 0 || dy != 0) {
            sendMouseDelta(dx, dy, 0, 0, null)
        }
    }

    fun currentSteering(): Float = motionEngine.currentSteering()

    fun setClutchActive(active: Boolean) {
        if (_clutchActive.value == active) return
        _clutchActive.value = active
        if (active) {
            resetGyroAccumulators()
        }
    }

    fun resetGyroBias() {
        motionEngine.clearGyroBias()
        prefs.updateSettings { it.copy(gyroBiasX = 0f, gyroBiasY = 0f, gyroBiasZ = 0f) }
        showMessage("Saved gyro bias cleared")
    }

    fun changeGamepadGyroMode(mode: GamepadGyroMode) {
        val prev = prefs.currentSettings().gamepadGyroMode
        if (prev != mode) {
            _clutchActive.value = false
            resetGyroAccumulators()
            zeroRightStickIfActive()
            if (prev == GamepadGyroMode.TILT_STEER) {
                _tiltSteeringActive.value = false
                val cleared = synchronized(gamepadStateLock) {
                    val c = latestGamepadState.copy(
                        lx = 0f,
                        buttons = faceButtonsMask or paddleButtonsMask,
                    )
                    latestGamepadState = c
                    c
                }
                hub.sendGamepad(cleared)
            }
            if (mode == GamepadGyroMode.OFF || mode == GamepadGyroMode.TILT_STEER) {
                _airMouseActive.value = false
            }
        }
        updateSettings { it.copy(gamepadGyroMode = mode) }
    }

    fun cycleGamepadGyroMode() {
        val entries = GamepadGyroMode.entries
        val cur = prefs.currentSettings().gamepadGyroMode
        val next = entries[(cur.ordinal + 1) % entries.size]
        changeGamepadGyroMode(next)
        showMessage("Gamepad gyro: ${next.label}")
    }

    private fun resetGyroAccumulators() {
        synchronized(accLock) {
            gyroXAcc.reset()
            gyroYAcc.reset()
        }
    }

    private fun releaseAllActiveInputs(cancelJobs: Boolean = true, sendNeutrals: Boolean = true) {
        inputEpoch.incrementAndGet()
        _clutchActive.value = false
        l2HeldForGyro = false
        r2HeldForGyro = false
        motionEngine.setTriggerHeld(false)
        rightStickActive.set(false)
        resetGyroAccumulators()

        val hadKeyboard = synchronized(remapKeyLock) {
            val nonEmpty = heldRemapKeys.isNotEmpty() || activeZoomTokens.isNotEmpty()
            heldRemapKeys.clear()
            activeZoomTokens.clear()
            nonEmpty
        }
        val prevMouse = mouseButtons.getAndSet(0)
        synchronized(controlBtnLock) { heldControlButtons.clear() }
        val hadGamepad = synchronized(gamepadStateLock) {
            val nonNeutral = faceButtonsMask != 0 || paddleButtonsMask != 0 || latestGamepadState != GamepadState.NEUTRAL
            faceButtonsMask = 0
            paddleButtonsMask = 0
            latestGamepadState = GamepadState.NEUTRAL
            nonNeutral
        }
        if (cancelJobs) {
            cancelActiveInputJobs()
        }
        if (sendNeutrals) {
            if (hadKeyboard) hub.sendKeyboard(KeyEventPayload.EMPTY)
            if (prevMouse != 0) hub.sendMouse(MouseState())
            if (hadGamepad) hub.sendGamepad(GamepadState.NEUTRAL)
        }
    }

    fun builtInMacrosForCurrentOs(): List<MacroPreset> = BuiltInMacros.forOs(settings.value.targetOs)

    fun activeGamepadLayout(preset: GamepadLayoutPreset, isLandscape: Boolean): GamepadLayoutConfig =
        prefs.getActiveLayout(preset, isLandscape)

    fun selectTab(tab: FlipPadTab) {
        val prevTab = _selectedTab.value
        _selectedTab.value = tab
        if (prevTab != tab) {
            _clutchActive.value = false
            zeroRightStickIfActive()
            // Keep air-mouse and tilt-steering roles strictly separate across tab switches
            // Keep air-mouse active across PAD <-> KEY while isolating GAME tilt steering
            if ((prevTab == FlipPadTab.PAD || prevTab == FlipPadTab.KEY) &&
                tab != FlipPadTab.PAD && tab != FlipPadTab.KEY
            ) {
                _airMouseActive.value = false
                resetGyroAccumulators()
            }
            if (prevTab == FlipPadTab.GAME && tab != FlipPadTab.GAME) {
                _airMouseActive.value = false
                _tiltSteeringActive.value = false
                l2HeldForGyro = false
                r2HeldForGyro = false
                motionEngine.setTriggerHeld(false)
                resetGyroAccumulators()
            }
        }
        if (prevTab == FlipPadTab.GAME && tab != FlipPadTab.GAME) {
            releaseAllActiveInputs(cancelJobs = true, sendNeutrals = true)
        } else if (prevTab != tab &&
            (prevTab == FlipPadTab.PAD || prevTab == FlipPadTab.KEY) &&
            tab != FlipPadTab.PAD && tab != FlipPadTab.GAME && tab != FlipPadTab.KEY
        ) {
            cancelActiveInputJobs()
            releaseAllRemapKeys()
            if (mouseButtons.getAndSet(0) != 0) {
                hub.sendMouse(MouseState())
            }
        }
        if (tab != FlipPadTab.GAME && tab != FlipPadTab.KEY) {
            if (_landscapeLocked.value) _landscapeLocked.value = false
        }
        if (tab != FlipPadTab.GAME) {
            if (_gamepadEditMode.value) {
                _gamepadEditMode.value = false
                _selectedControlId.value = null
            }
        }
        syncMotionEngineState()
    }

    fun refreshBluetoothState() {
        _btHasPermission.value = bluetooth.hasRequiredPermissions()
        _btEnabled.value = bluetooth.isBluetoothEnabled()
        if (_btHasPermission.value) {
            bluetooth.refreshBondedHosts()
            if (_btEnabled.value && !bluetooth.isRegistered.value) {
                bluetooth.registerApp(forceReregister = false)
            }
        }
    }

    fun updateSettings(transform: (FlipPadSettings) -> FlipPadSettings) {
        val prev = prefs.currentSettings()
        prefs.updateSettings(transform)
        val cur = prefs.currentSettings()
        keySound.profile = cur.soundProfile
        applyMotionConfig(cur)
        if (bluetooth.descriptorProfile.value != cur.descriptorProfile) {
            bluetooth.setDescriptorProfile(cur.descriptorProfile)
        }
        if (prev.oledDimMode != cur.oledDimMode) {
            if (cur.oledDimMode) {
                releaseAllActiveInputs(cancelJobs = true, sendNeutrals = true)
            }
            syncMotionEngineState()
        } else if (prev.gamepadLayoutPreset != cur.gamepadLayoutPreset ||
            prev.gamepadGyroMode != cur.gamepadGyroMode ||
            prev.gyroActivationMode != cur.gyroActivationMode ||
            prev.dsuStreamEnabled != cur.dsuStreamEnabled
        ) {
            syncMotionEngineState()
        }
    }

    fun toggleOledDim() {
        updateSettings { it.copy(oledDimMode = !it.oledDimMode) }
    }

    fun setOledDim(dim: Boolean) {
        updateSettings { it.copy(oledDimMode = dim) }
    }

    fun toggleLandscapeLock() {
        _landscapeLocked.value = !_landscapeLocked.value
    }

    fun toggleGamepadEditMode() {
        val next = !_gamepadEditMode.value
        _gamepadEditMode.value = next
        if (!next) {
            _selectedControlId.value = null
        } else {
            // Release all held keys, mouse buttons, triggers, and gamepad state when entering layout editor.
            releaseAllActiveInputs(cancelJobs = true, sendNeutrals = true)
            showMessage("Edit Mode: drag or tap controls")
        }
        syncMotionEngineState()
    }

    fun selectGamepadControl(id: GamepadControlId?) {
        _selectedControlId.value = id
    }

    fun updateGamepadControl(isLandscape: Boolean, updated: GamepadControlConfig) {
        val preset = settings.value.gamepadLayoutPreset
        val current = prefs.getActiveLayout(preset, isLandscape)
        val nextControls = current.controls.map { if (it.id == updated.id) updated else it }
        prefs.saveActiveLayout(preset, current.copy(controls = nextControls))
    }

    fun toggleGamepadSnapToGrid(isLandscape: Boolean) {
        val preset = settings.value.gamepadLayoutPreset
        val current = prefs.getActiveLayout(preset, isLandscape)
        prefs.saveActiveLayout(preset, current.copy(snapToGrid = !current.snapToGrid))
    }

    fun mirrorGamepadLayout(isLandscape: Boolean) {
        val preset = settings.value.gamepadLayoutPreset
        val current = prefs.getActiveLayout(preset, isLandscape)
        prefs.saveActiveLayout(preset, GamepadLayoutPresets.mirrorHorizontal(current))
        showMessage("Mirrored L↔R")
    }

    fun saveCustomGamepadLayout(name: String, isLandscape: Boolean) {
        val preset = settings.value.gamepadLayoutPreset
        val current = prefs.getActiveLayout(preset, isLandscape)
        val custom = current.copy(
            id = "layout_${UUID.randomUUID().toString().take(8)}",
            name = name,
            isLandscape = isLandscape,
        )
        prefs.saveCustomLayout(custom)
        prefs.saveActiveLayout(GamepadLayoutPreset.CUSTOM, custom)
        updateSettings { it.copy(gamepadLayoutPreset = GamepadLayoutPreset.CUSTOM) }
        showMessage("Saved '$name'")
    }

    fun loadCustomGamepadLayout(config: GamepadLayoutConfig) {
        prefs.saveActiveLayout(GamepadLayoutPreset.CUSTOM, config)
        updateSettings { it.copy(gamepadLayoutPreset = GamepadLayoutPreset.CUSTOM) }
        showMessage("Loaded '${config.name}'")
    }

    fun deleteCustomGamepadLayout(id: String) {
        prefs.deleteCustomLayout(id)
        showMessage("Deleted custom layout")
    }

    fun resetGamepadLayout(isLandscape: Boolean) {
        val preset = settings.value.gamepadLayoutPreset
        prefs.resetLayout(preset, isLandscape)
        _selectedControlId.value = null
        showMessage("Reset ${preset.label} layout")
    }

    fun toggleGyro() {
        val cur = prefs.currentSettings()
        val isGameTab = _selectedTab.value == FlipPadTab.GAME
        if (isGameTab && cur.gamepadGyroMode == GamepadGyroMode.OFF) {
            showMessage("Set Gamepad Gyro mode (Mouse / R-Stick / Tilt)")
            return
        }
        val isTiltMode = isGameTab && cur.gamepadGyroMode == GamepadGyroMode.TILT_STEER
        if (isTiltMode) {
            if (!motionEngine.tiltSteeringAvailable) {
                showMessage("No tilt/motion sensor detected")
                return
            }
            val next = !_tiltSteeringActive.value
            _tiltSteeringActive.value = next
            if (next) {
                val started = syncMotionEngineState()
                if (status.value.state != LinkState.CONNECTED) {
                    showMessage("Tilt armed — connect PC to start")
                } else if (started) {
                    showMessage("Tilt steering active (${motionEngine.sensorKind.label})")
                }
            } else {
                // Zero only steering axis lx; preserve held gas/brake/face/paddle buttons!
                synchronized(gamepadStateLock) {
                    val cleared = latestGamepadState.copy(
                        lx = 0f,
                        buttons = faceButtonsMask or paddleButtonsMask,
                    )
                    latestGamepadState = cleared
                    hub.sendGamepad(cleared)
                }
                syncMotionEngineState()
                showMessage("Tilt steering off")
            }
            return
        }

        if (!motionEngine.airMouseAvailable) {
            val msg = if (motionEngine.tiltSteeringAvailable) {
                "Tilt-only sensor (use Touchpad for cursor)"
            } else {
                "No gyro sensor (use Touchpad)"
            }
            showMessage(msg)
            return
        }
        val next = !_airMouseActive.value
        _airMouseActive.value = next
        _clutchActive.value = false
        resetGyroAccumulators()
        if (!next) {
            zeroRightStickIfActive()
        }
        if (next) {
            val started = syncMotionEngineState()
            if (status.value.state != LinkState.CONNECTED) {
                showMessage("Gyro armed — connect PC to start")
            } else if (started) {
                val modeLabel = if (isGameTab) cur.gamepadGyroMode.label else "Air-mouse"
                if (motionEngine.sensorKind == MotionEngine.SensorKind.GYROSCOPE) {
                    motionEngine.calibrateGyroBias()
                    showMessage("Calibrating — hold still…")
                } else {
                    showMessage("$modeLabel active (${motionEngine.sensorKind.label})")
                }
            }
        } else {
            persistGyroBiasIfChanged()
            syncMotionEngineState()
            showMessage("Gyro off")
        }
    }

    /** Instant 1-tap tilt steering recenter (works while moving; never stalls gyro). */
    fun recenterTilt() {
        motionEngine.recenterOrientation()
        showMessage("Steering recentered")
    }

    /** Stillness-gated 3-axis raw gyro bias calibration (or instant recenter when non-gyro). */
    fun calibrateGyro() {
        resetGyroAccumulators()
        if (motionEngine.sensorKind == MotionEngine.SensorKind.GYROSCOPE && _airMouseActive.value) {
            motionEngine.calibrateGyroBias()
            showMessage("Calibrating — hold still…")
        } else {
            motionEngine.recenterOrientation()
            showMessage("Orientation recentered")
        }
    }

    private fun trackInputJob(block: suspend () -> Unit): Job {
        val job = viewModelScope.launch {
            block()
        }
        synchronized(inputJobsLock) {
            activeInputJobs.removeAll { !it.isActive }
            activeInputJobs.add(job)
        }
        return job
    }

    private fun cancelActiveInputJobs() {
        val toCancel = synchronized(inputJobsLock) {
            val copy = activeInputJobs.toList()
            activeInputJobs.clear()
            copy
        }
        toCancel.forEach { it.cancel() }
        synchronized(imeQueueLock) {
            imePendingQueue.clear()
            imeQueueJob?.cancel()
            imeQueueJob = null
        }
        synchronized(remapKeyLock) {
            activeZoomTokens.clear()
        }
    }

    private fun snapshotKeyboardPayloadLocked(): KeyEventPayload {
        var mod = if (activeZoomTokens.isNotEmpty()) KeyModifiers.LCTRL else 0
        val keys = LinkedHashSet<Int>()
        for ((m, uList) in heldRemapKeys.values) {
            mod = mod or m
            keys.addAll(uList)
        }
        return KeyEventPayload(mod, keys.take(6))
    }

    private fun isOledDimBlocked(): Boolean = shouldBlockInputForOledDim(prefs.currentSettings().oledDimMode)

    fun onAppForegroundChanged(inForeground: Boolean) {
        val wasBackground = !appInForeground
        appInForeground = inForeground
        if (!inForeground) {
            releaseAllActiveInputs(cancelJobs = true, sendNeutrals = true)
        }
        val started = syncMotionEngineState()
        if (wasBackground && inForeground && started && _tiltSteeringActive.value) {
            showMessage("Tilt re-zeroed to current pose")
        }
        updateManager?.onAppForeground(inForeground)
    }

    fun attachUpdater(context: Context) {
        val appCtx = context.applicationContext
        val mgr = synchronized(updaterLock) {
            updateManager?.let { return }
            UpdateManager(
                context = appCtx,
                prefs = prefs,
                isForeground = { appInForeground },
                isActivelyConnected = { status.value.state == LinkState.CONNECTED },
                onNotify = { msg -> showMessage(msg) },
                onLog = { msg -> hub.appendLog("UPD", msg) },
            ).also { created ->
                updateManager = created
                updaterCollectJob = viewModelScope.launch {
                    created.state.collect { next ->
                        _updateState.value = next
                    }
                }
                updaterCancelCollectJob = viewModelScope.launch {
                    created.cancelledForSessionFlow.collect { cancelled ->
                        _updateCancelledForSession.value = cancelled
                    }
                }
            }
        }
        if (appInForeground) {
            mgr.onAppForeground(true)
        }
    }

    fun setUpdateMode(mode: UpdateMode) {
        updateSettings { it.copy(updateMode = mode) }
    }

    fun checkForUpdates() {
        _updatePopupDismissedVersion.value = null
        updateManager?.checkForUpdates(manual = true)
    }

    fun downloadAndInstallUpdate() {
        _updateBannerDismissedVersion.value = null
        _updatePopupDismissedVersion.value = null
        updateManager?.downloadAndInstall()
    }

    fun cancelUpdate() {
        val currentVersion = when (val s = _updateState.value) {
            is UpdateState.Available -> s.release.version
            is UpdateState.Downloading -> s.release.version
            is UpdateState.Verifying -> s.release.version
            is UpdateState.Countdown -> s.release.version
            is UpdateState.Ready -> s.release.version
            is UpdateState.NeedsPermission -> s.release.version
            is UpdateState.Error -> s.release?.version
            UpdateState.Idle, UpdateState.Checking, is UpdateState.UpToDate -> null
        }
        if (currentVersion != null) {
            _updatePopupDismissedVersion.value = currentVersion
        }
        updateManager?.cancelUpdate()
    }

    fun installReadyUpdate() {
        updateManager?.installReadyOrRequestPermission()
    }

    fun openInstallPermissionSettings() {
        updateManager?.openUnknownSourcesSettings()
    }

    fun dismissUpdateBanner(version: String) {
        _updateBannerDismissedVersion.value = version
    }

    fun dismissUpdatePopup(version: String) {
        _updatePopupDismissedVersion.value = version
    }

    private fun syncMotionEngineState(): Boolean {
        val cur = prefs.currentSettings()
        val connected = status.value.state == LinkState.CONNECTED
        val activeAllowed = appInForeground &&
            connected &&
            !_gamepadEditMode.value &&
            !cur.oledDimMode
        val tab = _selectedTab.value
        val gameMode = cur.gamepadGyroMode
        val wantDsu = appInForeground &&
            connected &&
            !cur.oledDimMode &&
            cur.dsuStreamEnabled &&
            activeMode.value != TransportMode.BLUETOOTH_HID &&
            (motionEngine.airMouseAvailable || motionEngine.tiltSteeringAvailable)

        if (wantDsu && !dsuListenerAttached) {
            motionEngine.setMotionSampleListener(motionSampleListener)
            dsuListenerAttached = true
        } else if (!wantDsu && dsuListenerAttached) {
            motionEngine.setMotionSampleListener(null)
            dsuListenerAttached = false
        }

        val needAirMouse = activeAllowed && _airMouseActive.value && motionEngine.airMouseAvailable &&
            (tab == FlipPadTab.PAD || tab == FlipPadTab.KEY || (tab == FlipPadTab.GAME && (gameMode == GamepadGyroMode.AIR_MOUSE || gameMode == GamepadGyroMode.RIGHT_STICK)))
        val needTilt = activeAllowed && _tiltSteeringActive.value && motionEngine.tiltSteeringAvailable &&
            tab == FlipPadTab.GAME && gameMode == GamepadGyroMode.TILT_STEER
        // Avoid waking full aim-gyro pipeline when DSU is enabled solely alongside TILT_STEER.
        val startAir = needAirMouse || (wantDsu && !needTilt && motionEngine.airMouseAvailable)
        val startTilt = needTilt || (wantDsu && motionEngine.tiltSteeringAvailable && !startAir)
        if (!startAir && !startTilt) {
            persistGyroBiasIfChanged()
            motionEngine.stop()
            return false
        }
        val periodUs = if (needTilt) MotionEngine.MIN_SAMPLING_PERIOD_US else 10_000
        val ok = motionEngine.start(
            includeAirMouse = startAir,
            includeTiltSteering = startTilt,
            samplingPeriodUs = periodUs,
        )
        if (!ok) {
            if (needAirMouse) _airMouseActive.value = false
            if (needTilt) _tiltSteeringActive.value = false
            showMessage("Failed to start motion sensor")
        }
        return ok
    }

    fun sendMouseDelta(dx: Int, dy: Int, wheel: Int, pan: Int, buttonsOverride: Int?) {
        if (isOledDimBlocked()) return
        val mask = buttonsOverride ?: mouseButtons.get()
        val cDx = dx.coerceIn(-10_000, 10_000)
        val cDy = dy.coerceIn(-10_000, 10_000)
        val cWheel = wheel.coerceIn(-200, 200)
        val cPan = pan.coerceIn(-200, 200)
        val isBt = activeMode.value == TransportMode.BLUETOOTH_HID
        val moveLimit = if (isBt) PointerMath.MAX_AXIS_DELTA else MAX_NET_MOUSE_DELTA
        val scrollLimit = if (isBt) PointerMath.MAX_AXIS_DELTA else MAX_NET_SCROLL_DELTA
        if (cDx == 0 && cDy == 0 && cWheel == 0 && cPan == 0 && buttonsOverride == null) return
        if (!isBt && cDx in -moveLimit..moveLimit && cDy in -moveLimit..moveLimit &&
            cWheel in -scrollLimit..scrollLimit && cPan in -scrollLimit..scrollLimit
        ) {
            hub.sendMouse(MouseState(dx = cDx, dy = cDy, wheel = cWheel, pan = cPan, buttons = mask))
            return
        }
        val dxList = PointerMath.chunks(cDx, moveLimit)
        val dyList = PointerMath.chunks(cDy, moveLimit)
        val wList = PointerMath.scrollChunks(cWheel, scrollLimit)
        val pList = PointerMath.panChunks(cPan, scrollLimit)
        val steps = maxOf(dxList.size, dyList.size, wList.size, pList.size)
        if (steps == 0) {
            if (buttonsOverride != null) hub.sendMouse(MouseState(buttons = mask))
            return
        }
        for (i in 0 until steps) {
            hub.sendMouse(
                MouseState(
                    dx = dxList.getOrElse(i) { 0 },
                    dy = dyList.getOrElse(i) { 0 },
                    wheel = wList.getOrElse(i) { 0 },
                    pan = pList.getOrElse(i) { 0 },
                    buttons = mask,
                ),
            )
        }
    }

    fun setMouseButton(mask: Int, pressed: Boolean) {
        if (pressed && isOledDimBlocked()) return
        val wasDown = (mouseButtons.get() and mask) != 0
        if (pressed && !wasDown) {
            emitClickStartRollback()
        }
        val next = mouseButtons.updateAndGet { cur ->
            if (pressed) cur or mask else cur and mask.inv()
        }
        hub.sendMouse(MouseState(buttons = next))
    }

    fun quickClick(mask: Int) {
        if (isOledDimBlocked()) return
        emitClickStartRollback()
        val epoch = inputEpoch.get()
        trackInputJob {
            try {
                hub.sendMouse(MouseState(buttons = mouseButtons.get() or mask))
                delay(28L)
            } finally {
                if (inputEpoch.get() == epoch) {
                    hub.sendMouse(MouseState(buttons = mouseButtons.get()))
                }
            }
        }
    }

    fun zoomWheel(wheelDelta: Int) {
        if (isOledDimBlocked()) return
        val token = nextZoomToken.getAndIncrement()
        trackInputJob {
            val pressPayload = synchronized(remapKeyLock) {
                activeZoomTokens.add(token)
                snapshotKeyboardPayloadLocked()
            }
            hub.sendKeyboard(pressPayload)
            try {
                delay(8L)
                hub.sendMouse(MouseState(wheel = wheelDelta.coerceIn(-200, 200), buttons = mouseButtons.get()))
                delay(12L)
            } finally {
                val releasePayload = synchronized(remapKeyLock) {
                    if (activeZoomTokens.remove(token)) snapshotKeyboardPayloadLocked() else null
                }
                if (releasePayload != null) {
                    hub.sendKeyboard(releasePayload)
                }
            }
        }
    }

    fun handleThreeFingerGesture(direction: String) {
        val token = when (direction) {
            "up" -> "{Win+Tab}"
            "down" -> "{Win+D}"
            "left" -> "{Ctrl+Win+Right}"
            "right" -> "{Ctrl+Win+Left}"
            else -> return
        }
        sendQuickChip(token)
    }

    fun sendGamepad(state: GamepadState) {
        if (state == GamepadState.NEUTRAL) {
            synchronized(controlBtnLock) { heldControlButtons.clear() }
            synchronized(gamepadStateLock) {
                faceButtonsMask = 0
                paddleButtonsMask = 0
                latestGamepadState = GamepadState.NEUTRAL
            }
            updateTriggerGyroFlags(GamepadState.NEUTRAL)
            hub.sendGamepad(GamepadState.NEUTRAL)
            return
        }
        if (isOledDimBlocked()) {
            // Allow strict release transitions (fewer buttons/zeroed triggers) even while dimmed.
            val prev = synchronized(gamepadStateLock) { latestGamepadState }
            val onlyReleasing = (state.buttons and prev.buttons.inv()) == 0 &&
                state.lt <= prev.lt && state.rt <= prev.rt &&
                abs(state.lx) <= abs(prev.lx) && abs(state.ly) <= abs(prev.ly) &&
                abs(state.rx) <= abs(prev.rx) && abs(state.ry) <= abs(prev.ry)
            if (!onlyReleasing) return
        }
        val merged = synchronized(gamepadStateLock) {
            faceButtonsMask = state.buttons
            val cur = prefs.currentSettings()
            val mergedRaw = state.copy(buttons = faceButtonsMask or paddleButtonsMask)
            val l2 = mergedRaw.lt > 0.20f || (mergedRaw.buttons and GamepadButtons.LT_BTN) != 0
            val r2 = mergedRaw.rt > 0.20f || (mergedRaw.buttons and GamepadButtons.RT_BTN) != 0
            val gateOpen = when (cur.gyroActivationMode) {
                GyroActivationMode.TOGGLE -> true
                GyroActivationMode.HOLD_L2 -> l2
                GyroActivationMode.HOLD_R2 -> r2
                GyroActivationMode.HOLD_L2_OR_R2 -> l2 || r2
            }
            val next = if (cur.gamepadGyroMode == GamepadGyroMode.TILT_STEER && !gateOpen) {
                mergedRaw.copy(lx = 0f)
            } else {
                mergedRaw
            }
            latestGamepadState = next
            next
        }
        updateTriggerGyroFlags(merged)
        hub.sendGamepad(merged)
    }

    private fun updateHeldControlButton(id: GamepadControlId, mask: Int, pressed: Boolean) {
        val nextMask = synchronized(controlBtnLock) {
            if (pressed) {
                heldControlButtons[id] = mask
            } else {
                heldControlButtons.remove(id)
            }
            var combined = 0
            for (m in heldControlButtons.values) combined = combined or m
            combined
        }
        val merged = synchronized(gamepadStateLock) {
            paddleButtonsMask = nextMask
            val next = latestGamepadState.copy(buttons = faceButtonsMask or paddleButtonsMask)
            latestGamepadState = next
            next
        }
        updateTriggerGyroFlags(merged)
        hub.sendGamepad(merged)
    }

    /**
     * Executes press/release for customizable gamepad buttons & rear grip paddles (L4/L5/R4/R5),
     * supporting native gamepad buttons, held keyboard combos, and mouse clicks.
     */
    fun handleControlPress(cfg: GamepadControlConfig, pressed: Boolean) {
        if (pressed && isOledDimBlocked()) return
        val remap = cfg.remap
        when (remap.kind) {
            ControlRemapKind.DEFAULT -> {
                val mask = defaultButtonMask(cfg.id) ?: return
                updateHeldControlButton(cfg.id, mask, pressed)
            }
            ControlRemapKind.GAMEPAD_BTN -> {
                val mask = parseGamepadButtonName(remap.value) ?: return
                updateHeldControlButton(cfg.id, mask, pressed)
            }
            ControlRemapKind.MOUSE_BTN -> {
                val mask = when (remap.value.trim().uppercase()) {
                    "LMB", "LEFT" -> MouseButtons.LEFT
                    "RMB", "RIGHT" -> MouseButtons.RIGHT
                    "MMB", "MIDDLE" -> MouseButtons.MIDDLE
                    "BACK" -> MouseButtons.BACK
                    "FWD", "FORWARD" -> MouseButtons.FORWARD
                    else -> return
                }
                setMouseButton(mask, pressed)
            }
            ControlRemapKind.KEY_COMBO -> {
                val raw = remap.value.trim()
                if (raw.isEmpty()) return
                val wrapped = if (!raw.contains("{") && !raw.contains("}")) "{$raw}" else raw
                val steps = ActionSequenceParser.parse(wrapped, settings.value.targetOs)
                val firstCombo = steps.firstOrNull() as? MacroStep.KeyCombo
                if (firstCombo != null && steps.size == 1) {
                    // Hold-safe keyboard state merging so multiple paddles & zoom work together!
                    val payload = synchronized(remapKeyLock) {
                        if (pressed) {
                            heldRemapKeys[cfg.id] = firstCombo.modifiers to firstCombo.usages
                        } else {
                            heldRemapKeys.remove(cfg.id)
                        }
                        snapshotKeyboardPayloadLocked()
                    }
                    hub.sendKeyboard(payload)
                } else if (pressed && steps.isNotEmpty()) {
                    trackInputJob {
                        hub.sendMacro(steps, prefs.currentSettings().chordIntervalMs)
                    }
                }
            }
        }
    }

    private fun releaseAllRemapKeys() {
        val hadAny = synchronized(remapKeyLock) {
            val nonEmpty = heldRemapKeys.isNotEmpty()
            heldRemapKeys.clear()
            nonEmpty
        }
        if (hadAny) hub.sendKeyboard(KeyEventPayload.EMPTY)
    }

    private fun defaultButtonMask(id: GamepadControlId): Int? = when (id) {
        GamepadControlId.L1 -> GamepadButtons.LB
        GamepadControlId.R1 -> GamepadButtons.RB
        GamepadControlId.L2 -> GamepadButtons.LT_BTN
        GamepadControlId.R2 -> GamepadButtons.RT_BTN
        GamepadControlId.BACK -> GamepadButtons.BACK
        GamepadControlId.START -> GamepadButtons.START
        GamepadControlId.HOME -> GamepadButtons.HOME
        GamepadControlId.L4 -> GamepadButtons.LS
        GamepadControlId.L5 -> GamepadButtons.RS
        GamepadControlId.R4 -> GamepadButtons.LB
        GamepadControlId.R5 -> GamepadButtons.RB
        else -> null
    }

    private fun parseGamepadButtonName(name: String): Int? = when (name.trim().uppercase()) {
        "A", "CROSS", "×" -> GamepadButtons.A
        "B", "CIRCLE", "○" -> GamepadButtons.B
        "X", "SQUARE", "□" -> GamepadButtons.X
        "Y", "TRIANGLE", "△" -> GamepadButtons.Y
        "LB", "L1", "L" -> GamepadButtons.LB
        "RB", "R1", "R" -> GamepadButtons.RB
        "LT", "L2", "ZL" -> GamepadButtons.LT_BTN
        "RT", "R2", "ZR" -> GamepadButtons.RT_BTN
        "BACK", "VIEW", "CREATE", "SHARE", "SELECT", "-", "MINUS" -> GamepadButtons.BACK
        "START", "MENU", "OPTIONS", "+", "PLUS" -> GamepadButtons.START
        "LS", "L3" -> GamepadButtons.LS
        "RS", "R3" -> GamepadButtons.RS
        "HOME", "STEAM", "XBOX", "PS", "GUIDE" -> GamepadButtons.HOME
        else -> null
    }

    fun changeGlyphStyle(style: GamepadGlyphStyle) {
        updateSettings { it.copy(gamepadGlyphStyle = style) }
    }

    fun changeLayoutPreset(preset: GamepadLayoutPreset) {
        val cur = settings.value
        val prevPreset = cur.gamepadLayoutPreset
        val prevGyroMode = cur.gamepadGyroMode
        var nextGyroMode = prevGyroMode
        var nextPriorMode = cur.priorNonRacingGyroMode
        if (prevPreset != preset) {
            if (preset == GamepadLayoutPreset.RACING) {
                _airMouseActive.value = false
                zeroRightStickIfActive()
                resetGyroAccumulators()
                if (prevGyroMode != GamepadGyroMode.TILT_STEER) {
                    nextPriorMode = prevGyroMode
                }
                nextGyroMode = GamepadGyroMode.TILT_STEER
            } else if (prevPreset == GamepadLayoutPreset.RACING) {
                _tiltSteeringActive.value = false
                l2HeldForGyro = false
                r2HeldForGyro = false
                motionEngine.setTriggerHeld(false)
                val cleared = synchronized(gamepadStateLock) {
                    val c = latestGamepadState.copy(
                        lx = 0f,
                        buttons = faceButtonsMask or paddleButtonsMask,
                    )
                    latestGamepadState = c
                    c
                }
                hub.sendGamepad(cleared)
                if (prevGyroMode == GamepadGyroMode.TILT_STEER) {
                    nextGyroMode = nextPriorMode
                }
            }
        }
        updateSettings {
            it.copy(
                gamepadLayoutPreset = preset,
                gamepadGyroMode = nextGyroMode,
                priorNonRacingGyroMode = nextPriorMode,
            )
        }
    }

    fun tapKey(modifiers: Int, usageId: Int) {
        if (isOledDimBlocked()) return
        keySound.playKeyPress()
        trackInputJob {
            ChordScheduler.sendChord(
                modifiers = modifiers,
                usages = listOf(usageId),
                intervalMs = prefs.currentSettings().chordIntervalMs,
            ) { mod, keys ->
                hub.sendKeyboard(KeyEventPayload(mod, keys))
            }
        }
    }

    fun sendText(text: String) {
        if (text.isEmpty() || isOledDimBlocked()) return
        keySound.playKeyPress()
        trackInputJob {
            hub.sendText(text)
        }
    }

    /**
     * Serializes IME autocorrect/replace operations (`backspaceCount` followed by `insertText`)
     * on a single coroutine queue so replacements never interleave out of order.
     */
    fun replaceImeText(backspaceCount: Int, insertText: String) {
        val clampedBs = backspaceCount.coerceIn(0, MAX_IME_BACKSPACES)
        if (isOledDimBlocked() || (clampedBs <= 0 && insertText.isEmpty())) return
        keySound.playKeyPress()
        synchronized(imeQueueLock) {
            if (imePendingQueue.size >= MAX_IME_QUEUE_SIZE) {
                // Coalesce with the latest item instead of silently dropping mid-word edits
                val prev = imePendingQueue.removeLast()
                imePendingQueue.addLast(
                    (prev.first + clampedBs).coerceAtMost(MAX_IME_BACKSPACES) to (prev.second + insertText).take(512),
                )
            } else {
                imePendingQueue.addLast(clampedBs to insertText.take(512))
            }
            if (imeQueueJob?.isActive == true) return
            imeQueueJob = viewModelScope.launch {
                try {
                    while (true) {
                        val next = synchronized(imeQueueLock) {
                            if (imePendingQueue.isEmpty()) {
                                imeQueueJob = null
                                null
                            } else {
                                imePendingQueue.removeFirst()
                            }
                        } ?: break
                        val (bs, insert) = next
                        try {
                            executeImeReplaceSteps(
                                backspaceCount = bs,
                                insertText = insert,
                                sendBackspaces = { count ->
                                    val bsSteps = List(count) {
                                        MacroStep.KeyCombo(modifiers = 0, usages = listOf(HID_USAGE_BACKSPACE))
                                    }
                                    if (bsSteps.isNotEmpty()) {
                                        hub.sendMacro(bsSteps, prefs.currentSettings().chordIntervalMs)
                                    }
                                },
                                sendInsert = { text -> hub.sendText(text) },
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            hub.appendLog("IME", "Replace failed: ${t.message ?: t.javaClass.simpleName}")
                        }
                    }
                } finally {
                    synchronized(imeQueueLock) {
                        imeQueueJob = null
                    }
                }
            }
        }
    }

    fun sendQuickChip(token: String) {
        if (isOledDimBlocked()) return
        keySound.playKeyPress()
        val wrapped = if (!token.contains("{") && !token.contains("}")) "{$token}" else token
        val steps = ActionSequenceParser.parse(wrapped, settings.value.targetOs)
        if (steps.isNotEmpty()) {
            trackInputJob {
                hub.sendMacro(steps, prefs.currentSettings().chordIntervalMs)
            }
        }
    }

    fun sendSystemCommand(cmd: String) {
        if (isOledDimBlocked()) return
        keySound.playKeyPress()
        if (status.value.state != LinkState.CONNECTED) {
            showMessage("Not connected")
            return
        }
        hub.sendSystemCommand(cmd)
        showMessage("CMD: ${cmd.uppercase()}")
    }

    fun runMacro(preset: MacroPreset) {
        if (isOledDimBlocked()) return
        keySound.playKeyPress()
        if (status.value.state != LinkState.CONNECTED) {
            showMessage("Not connected")
            return
        }
        val steps = ActionSequenceParser.parse(preset.sequence, settings.value.targetOs)
        if (steps.isEmpty()) {
            showMessage("Macro '${preset.name}' has no executable steps")
            return
        }
        trackInputJob {
            try {
                hub.sendMacro(steps, prefs.currentSettings().chordIntervalMs)
                showMessage("Ran ${preset.name}")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showMessage("Macro failed: ${t.message ?: "error"}")
            }
        }
    }

    fun saveCustomMacro(preset: MacroPreset) {
        prefs.upsertMacro(preset)
        showMessage("Saved ${preset.name}")
    }

    fun deleteCustomMacro(id: String) {
        prefs.deleteMacro(id)
        showMessage("Deleted macro")
    }

    fun exportAllJson(): String = prefs.exportAllJson()

    fun importAllJson(raw: String): Boolean {
        val result = prefs.importAllJson(raw)
        result.onFailure { err ->
            showMessage("Import failed: ${err.message ?: "invalid JSON"}")
        }
        return result.isSuccess
    }

    val usbSubMode: StateFlow<dev.flippad.transport.UsbSubMode> = hub.usbSubMode

    fun setUsbSubMode(subMode: dev.flippad.transport.UsbSubMode) {
        hub.setUsbSubMode(subMode)
    }

    fun handleUsbAccessoryAttached(accessory: android.hardware.usb.UsbAccessory?) {
        hub.onUsbAccessoryAttached(accessory)
        syncMotionEngineState()
        if (accessory != null) {
            showMessage("USB Direct (AOA) attached")
        }
    }

    fun switchMode(mode: TransportMode) {
        releaseAllActiveInputs(cancelJobs = true, sendNeutrals = true)
        hub.switchMode(mode)
        if (mode == TransportMode.BLUETOOTH_HID) refreshBluetoothState()
        syncMotionEngineState()
    }

    fun connect(target: String?) {
        hub.connect(target)
    }

    fun disconnect() {
        releaseAllActiveInputs(cancelJobs = true, sendNeutrals = true)
        hub.disconnect()
        syncMotionEngineState()
    }

    fun requestPcClipboard() {
        if (activeMode.value == TransportMode.BLUETOOTH_HID) {
            showMessage("Clipboard sync requires Wi-Fi or USB")
            return
        }
        if (status.value.state != LinkState.CONNECTED) {
            showMessage("Connect PC to pull clipboard")
            return
        }
        hub.requestPcClipboard()
        showMessage("Requested PC clipboard")
    }

    fun pushPcClipboard(text: String) {
        if (isOledDimBlocked()) return
        if (text.isEmpty()) {
            showMessage("Clipboard is empty")
            return
        }
        if (activeMode.value == TransportMode.BLUETOOTH_HID) {
            showMessage("Clipboard sync requires Wi-Fi or USB")
            return
        }
        if (status.value.state != LinkState.CONNECTED) {
            showMessage("Connect PC to push clipboard")
            return
        }
        hub.pushPcClipboard(text.take(MAX_CLIPBOARD_CHARS))
        showMessage("Pushed ${text.length.coerceAtMost(MAX_CLIPBOARD_CHARS)} chars to PC clipboard")
    }

    fun clearPcClipboard() {
        hub.clearPcClipboard()
    }

    fun registerBt() {
        val shouldRefresh = bluetooth.isRegistered.value &&
            bluetooth.status.value.state != dev.flippad.domain.LinkState.CONNECTED
        bluetooth.registerApp(forceReregister = shouldRefresh)
    }

    fun sendBtTestWiggle() {
        if (isOledDimBlocked()) return
        if (bluetooth.sendTestWiggle()) {
            showMessage("Sent cursor test pulse (+18px / -18px)")
        } else {
            showMessage("Connect Bluetooth HID host first")
        }
    }

    fun typeClipboardText(text: String) {
        if (isOledDimBlocked()) return
        val trimmed = text.take(MAX_CLIPBOARD_CHARS)
        if (trimmed.isEmpty()) {
            showMessage("Clipboard is empty")
            return
        }
        val wasTruncated = text.length > MAX_CLIPBOARD_CHARS
        keySound.playKeyPress()
        trackInputJob {
            hub.sendText(trimmed)
            showMessage(
                if (wasTruncated) {
                    "Typed first ${trimmed.length} of ${text.length} chars"
                } else {
                    "Typed ${trimmed.length} chars from clipboard"
                },
            )
        }
    }

    fun sendWakeOnLan(rawMac: String) {
        val mac = rawMac.trim()
        if (mac.isEmpty()) {
            showMessage("Enter PC MAC address (AA:BB:CC:DD:EE:FF)")
            return
        }
        if (WakeOnLan.buildMagicPacket(mac) == null) {
            showMessage("Invalid MAC address (use AA:BB:CC:DD:EE:FF)")
            return
        }
        viewModelScope.launch {
            val result = WakeOnLan.sendMagicPacket(mac)
            result.onSuccess { count ->
                updateSettings { it.copy(savedWolMac = mac) }
                hub.appendLog("WOL", "Sent Magic Packet to $mac ($count broadcast targets)")
                showMessage("WoL Magic Packet sent ($count nets)")
            }.onFailure { err ->
                hub.appendLog("WOL", "Failed: ${err.message}")
                showMessage(err.message ?: "Invalid MAC address")
            }
        }
    }

    fun switchDescriptor(profile: HidDescriptorProfile) {
        updateSettings { it.copy(descriptorProfile = profile) }
    }

    fun scanLan() {
        hub.scanLan()
    }

    fun connectDiscovered(host: DiscoveredHost) {
        hub.connectHost(host)
    }

    fun connectHostProfile(profile: HostProfile) {
        hub.connectProfile(profile)
        showMessage("Connecting ${profile.name}")
    }

    fun deleteHostProfile(id: String) {
        prefs.deleteHostProfile(id)
        showMessage("Removed saved PC profile")
    }

    fun requestSharedText(text: String) {
        val trimmed = text.take(2_000).trim()
        if (trimmed.isNotEmpty()) {
            _pendingSharedText.value = trimmed
        }
    }

    fun dismissSharedText() {
        _pendingSharedText.value = null
    }

    fun confirmSharedText() {
        val text = _pendingSharedText.value ?: return
        _pendingSharedText.value = null
        typeClipboardText(text)
    }

    fun requestQrConnect(parsed: ParsedConnectUri) {
        _pendingQrConnect.value = parsed
    }

    fun dismissQrConnect() {
        _pendingQrConnect.value = null
    }

    fun confirmQrConnect(allowFingerprintOverride: Boolean = false) {
        val parsed = _pendingQrConnect.value ?: return
        _pendingQrConnect.value = null
        connectFromQrUri(parsed, allowFingerprintOverride = allowFingerprintOverride)
    }

    private fun connectFromQrUri(parsed: ParsedConnectUri, allowFingerprintOverride: Boolean = false) {
        val target = parsed.lanIp.ifBlank { parsed.tailscaleIp }.trim()
        if (target.isEmpty() || parsed.port !in 1..65535) {
            showMessage("Invalid QR host address or port")
            return
        }
        updateSettings {
            it.copy(
                savedWifiHost = parsed.lanIp.ifBlank { it.savedWifiHost },
                savedTailscaleIp = parsed.tailscaleIp.ifBlank { it.savedTailscaleIp },
                wifiPort = parsed.port,
                savedPin = parsed.pin.ifBlank { it.savedPin },
            )
        }
        val profileId = parsed.fingerprint.replace(":", "").lowercase().ifBlank { target }
        prefs.upsertHostProfile(
            profile = HostProfile(
                id = profileId,
                name = parsed.hostName,
                lanIp = parsed.lanIp,
                tailscaleIp = parsed.tailscaleIp,
                port = parsed.port,
                tofuFingerprint = parsed.fingerprint,
            ),
            allowFingerprintOverride = allowFingerprintOverride,
        )
        switchMode(TransportMode.WIFI_UDP)
        hub.wifi.connect("$target:${parsed.port}", expectedHostId = profileId)
        showMessage("QR pairing -> ${parsed.hostName}")
    }

    fun previewSound(profile: SwitchSoundProfile) {
        keySound.playKeyPress(profile)
    }

    fun clearLog() {
        hub.clearDiagnostics()
    }

    fun showMessage(message: String) {
        toastJob?.cancel()
        _toastMessage.value = message
        toastJob = viewModelScope.launch {
            delay(2200L)
            if (_toastMessage.value == message) {
                _toastMessage.value = null
            }
        }
    }

    override fun onCleared() {
        toastJob?.cancel()
        toastJob = null
        releaseAllActiveInputs(cancelJobs = true, sendNeutrals = true)
        rightStickResetJob.getAndSet(null)?.cancel()
        persistGyroBiasIfChanged()
        updaterCollectJob?.cancel()
        updaterCollectJob = null
        updaterCancelCollectJob?.cancel()
        updaterCancelCollectJob = null
        updateManager?.release()
        updateManager = null
        motionEngine.setMotionDeltaListener(null)
        motionEngine.setSteeringListener(null)
        motionEngine.setMotionSampleListener(null)
        dsuListenerAttached = false
        motionEngine.setCalibrationListener(null)
        motionEngine.stop()
        super.onCleared()
    }

    companion object {
        private const val MAX_NET_MOUSE_DELTA = 2_000
        private const val MAX_NET_SCROLL_DELTA = 24
        private const val MAX_CLIPBOARD_CHARS = 2_000
        private const val MAX_IME_BACKSPACES = 256
        private const val MAX_IME_QUEUE_SIZE = 64
        private const val HID_USAGE_BACKSPACE = 0x2A
    }

    class Factory(
        private val hub: ConnectionHub,
        private val bluetooth: BluetoothHidManager,
        private val prefs: FlipPadPrefs,
        private val motionEngine: MotionEngine,
        private val keySound: KeySoundSynth,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(FlipPadViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return FlipPadViewModel(hub, bluetooth, prefs, motionEngine, keySound) as T
        }
    }
}
