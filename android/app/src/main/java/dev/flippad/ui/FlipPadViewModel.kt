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
import dev.flippad.data.GamepadLayoutConfig
import dev.flippad.data.GamepadLayoutPreset
import dev.flippad.data.GamepadLayoutPresets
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
import dev.flippad.domain.LinkState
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

    @Volatile
    private var mouseButtons: Int = 0

    @Volatile
    private var latestGamepadState: GamepadState = GamepadState.NEUTRAL

    @Volatile
    private var faceButtonsMask: Int = 0

    @Volatile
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

    init {
        keySound.profile = prefs.currentSettings().soundProfile
        bluetooth.setLogCallback { msg -> hub.appendLog("BT", msg.removePrefix("[BT] ")) }
        bluetooth.setDescriptorProfile(prefs.currentSettings().descriptorProfile)
        applyMotionConfig(prefs.currentSettings())

        // Zero-boxing primitive callback invoked directly on FlipPad-Sensors off the Main thread.
        motionEngine.setMotionDeltaListener { degX, degY ->
            if (!_airMouseActive.value ||
                !appInForeground ||
                status.value.state != LinkState.CONNECTED ||
                settings.value.oledDimMode
            ) {
                return@setMotionDeltaListener
            }
            val tab = _selectedTab.value
            val isPadAirMouse = tab == FlipPadTab.PAD
            val isGameGyroAim = tab == FlipPadTab.GAME &&
                !_gamepadEditMode.value &&
                settings.value.gamepadLayoutPreset != GamepadLayoutPreset.RACING
            if (isPadAirMouse || isGameGyroAim) {
                // 1.0 sensitivity ≈ 16 px per degree of physical turn (smooth tracking + fast flicks)
                val scale = prefs.currentSettings().gyroSensitivity * 16f
                val dx: Int
                val dy: Int
                synchronized(accLock) {
                    dx = gyroXAcc.apply(degX, scale)
                    dy = gyroYAcc.apply(degY, scale)
                }
                if (dx != 0 || dy != 0) {
                    sendMouseDelta(dx, dy, 0, 0, null)
                }
            }
        }

        // Zero-latency direct tilt-steering callback on FlipPad-Sensors (bypasses Main UI thread & Compose VSync!)
        motionEngine.setSteeringListener { steer, _ ->
            if (!_tiltSteeringActive.value ||
                !appInForeground ||
                status.value.state != LinkState.CONNECTED ||
                settings.value.oledDimMode ||
                _gamepadEditMode.value ||
                _selectedTab.value != FlipPadTab.GAME ||
                settings.value.gamepadLayoutPreset != GamepadLayoutPreset.RACING
            ) {
                return@setSteeringListener
            }
            val next = latestGamepadState.copy(
                lx = steer.coerceIn(-1f, 1f),
                buttons = faceButtonsMask or paddleButtonsMask,
            )
            latestGamepadState = next
            hub.sendGamepad(next)
        }

        motionEngine.setCalibrationListener { event ->
            when (event) {
                MotionEngine.CalibrationEvent.DONE -> showMessage("Gyro calibrated")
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
            gyroAccel = cur.gyroAccel,
        )
    }

    private fun resetGyroAccumulators() {
        synchronized(accLock) {
            gyroXAcc.reset()
            gyroYAcc.reset()
        }
    }

    fun builtInMacrosForCurrentOs(): List<MacroPreset> = BuiltInMacros.forOs(settings.value.targetOs)

    fun activeGamepadLayout(preset: GamepadLayoutPreset, isLandscape: Boolean): GamepadLayoutConfig =
        prefs.getActiveLayout(preset, isLandscape)

    fun selectTab(tab: FlipPadTab) {
        val prevTab = _selectedTab.value
        _selectedTab.value = tab
        if (prevTab != tab) {
            // Keep air-mouse and tilt-steering roles strictly separate across tab switches
            if (prevTab == FlipPadTab.PAD && tab != FlipPadTab.PAD) {
                _airMouseActive.value = false
                resetGyroAccumulators()
            }
            if (prevTab == FlipPadTab.GAME && tab != FlipPadTab.GAME) {
                _airMouseActive.value = false
                _tiltSteeringActive.value = false
                resetGyroAccumulators()
            }
        }
        if (prevTab == FlipPadTab.GAME && tab != FlipPadTab.GAME) {
            releaseAllRemapKeys()
            synchronized(controlBtnLock) { heldControlButtons.clear() }
            if (faceButtonsMask != 0 || paddleButtonsMask != 0 || latestGamepadState != GamepadState.NEUTRAL) {
                faceButtonsMask = 0
                paddleButtonsMask = 0
                latestGamepadState = GamepadState.NEUTRAL
                hub.sendGamepad(GamepadState.NEUTRAL)
            }
        }
        if ((prevTab == FlipPadTab.PAD || prevTab == FlipPadTab.GAME) && prevTab != tab && mouseButtons != 0) {
            mouseButtons = 0
            hub.sendMouse(MouseState())
        }
        if (tab != FlipPadTab.GAME) {
            if (_landscapeLocked.value) _landscapeLocked.value = false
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
        if (prev.oledDimMode != cur.oledDimMode || prev.gamepadLayoutPreset != cur.gamepadLayoutPreset) {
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
            // Release any held remap keys safely when entering layout editor.
            releaseAllRemapKeys()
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
        val isRacingTiltMode = _selectedTab.value == FlipPadTab.GAME &&
            settings.value.gamepadLayoutPreset == GamepadLayoutPreset.RACING
        if (isRacingTiltMode) {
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
                val cleared = latestGamepadState.copy(
                    lx = 0f,
                    buttons = faceButtonsMask or paddleButtonsMask,
                )
                latestGamepadState = cleared
                hub.sendGamepad(cleared)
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
        resetGyroAccumulators()
        if (next) {
            val started = syncMotionEngineState()
            if (status.value.state != LinkState.CONNECTED) {
                showMessage("Gyro armed — connect PC to start")
            } else if (started) {
                if (motionEngine.sensorKind == MotionEngine.SensorKind.GYROSCOPE) {
                    motionEngine.calibrateGyroBias()
                    showMessage("Calibrating — hold still…")
                } else {
                    showMessage("Air-mouse active (${motionEngine.sensorKind.label})")
                }
            }
        } else {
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

    fun onAppForegroundChanged(inForeground: Boolean) {
        val wasBackground = !appInForeground
        appInForeground = inForeground
        if (!inForeground) {
            releaseAllRemapKeys()
            if (mouseButtons != 0) {
                mouseButtons = 0
                hub.sendMouse(MouseState())
            }
            synchronized(controlBtnLock) { heldControlButtons.clear() }
            if (faceButtonsMask != 0 || paddleButtonsMask != 0 || latestGamepadState != GamepadState.NEUTRAL) {
                faceButtonsMask = 0
                paddleButtonsMask = 0
                latestGamepadState = GamepadState.NEUTRAL
                hub.sendGamepad(GamepadState.NEUTRAL)
            }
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
        val activeAllowed = appInForeground &&
            status.value.state == LinkState.CONNECTED &&
            !_gamepadEditMode.value &&
            !settings.value.oledDimMode
        val tab = _selectedTab.value
        val preset = settings.value.gamepadLayoutPreset
        val needAirMouse = activeAllowed && _airMouseActive.value && motionEngine.airMouseAvailable &&
            (tab == FlipPadTab.PAD || (tab == FlipPadTab.GAME && preset != GamepadLayoutPreset.RACING))
        val needTilt = activeAllowed && _tiltSteeringActive.value && motionEngine.tiltSteeringAvailable &&
            tab == FlipPadTab.GAME && preset == GamepadLayoutPreset.RACING
        if (!needAirMouse && !needTilt) {
            motionEngine.stop()
            return false
        }
        val ok = motionEngine.start(
            includeAirMouse = needAirMouse,
            includeTiltSteering = needTilt,
        )
        if (!ok) {
            if (needAirMouse) _airMouseActive.value = false
            if (needTilt) _tiltSteeringActive.value = false
            showMessage("Failed to start motion sensor")
        }
        return ok
    }

    fun sendMouseDelta(dx: Int, dy: Int, wheel: Int, pan: Int, buttonsOverride: Int?) {
        val mask = buttonsOverride ?: mouseButtons
        val dxList = PointerMath.chunks(dx)
        val dyList = PointerMath.chunks(dy)
        val wList = PointerMath.scrollChunks(wheel)
        val pList = PointerMath.panChunks(pan)
        val steps = maxOf(dxList.size, dyList.size, wList.size, pList.size)
        if (steps == 0) {
            hub.sendMouse(MouseState(buttons = mask))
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
        mouseButtons = if (pressed) mouseButtons or mask else mouseButtons and mask.inv()
        hub.sendMouse(MouseState(buttons = mouseButtons))
    }

    fun quickClick(mask: Int) {
        viewModelScope.launch {
            try {
                hub.sendMouse(MouseState(buttons = mouseButtons or mask))
                delay(28L)
            } finally {
                hub.sendMouse(MouseState(buttons = mouseButtons))
            }
        }
    }

    fun zoomWheel(wheelDelta: Int) {
        viewModelScope.launch {
            try {
                hub.sendKeyboard(KeyEventPayload(KeyModifiers.LCTRL, emptyList()))
                delay(8L)
                hub.sendMouse(MouseState(wheel = wheelDelta, buttons = mouseButtons))
                delay(12L)
            } finally {
                hub.sendKeyboard(KeyEventPayload.EMPTY)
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
            faceButtonsMask = 0
            paddleButtonsMask = 0
            latestGamepadState = GamepadState.NEUTRAL
            hub.sendGamepad(GamepadState.NEUTRAL)
            return
        }
        faceButtonsMask = state.buttons
        val merged = state.copy(buttons = faceButtonsMask or paddleButtonsMask)
        latestGamepadState = merged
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
        paddleButtonsMask = nextMask
        val merged = latestGamepadState.copy(buttons = faceButtonsMask or paddleButtonsMask)
        latestGamepadState = merged
        hub.sendGamepad(merged)
    }

    /**
     * Executes press/release for customizable gamepad buttons & rear grip paddles (L4/L5/R4/R5),
     * supporting native gamepad buttons, held keyboard combos, and mouse clicks.
     */
    fun handleControlPress(cfg: GamepadControlConfig, pressed: Boolean) {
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
                val wrapped = if (raw.startsWith("{") && raw.endsWith("}")) raw else "{$raw}"
                val steps = ActionSequenceParser.parse(wrapped, settings.value.targetOs)
                val firstCombo = steps.firstOrNull() as? MacroStep.KeyCombo
                if (firstCombo != null && steps.size == 1) {
                    // Hold-safe keyboard state merging so multiple paddles work together!
                    val payload = synchronized(remapKeyLock) {
                        if (pressed) {
                            heldRemapKeys[cfg.id] = firstCombo.modifiers to firstCombo.usages
                        } else {
                            heldRemapKeys.remove(cfg.id)
                        }
                        var mod = 0
                        val keys = LinkedHashSet<Int>()
                        for ((m, uList) in heldRemapKeys.values) {
                            mod = mod or m
                            keys.addAll(uList)
                        }
                        KeyEventPayload(mod, keys.take(6))
                    }
                    hub.sendKeyboard(payload)
                } else if (pressed && steps.isNotEmpty()) {
                    viewModelScope.launch {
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
        val prevPreset = settings.value.gamepadLayoutPreset
        if (prevPreset != preset) {
            if (preset == GamepadLayoutPreset.RACING) {
                _airMouseActive.value = false
                resetGyroAccumulators()
            } else if (prevPreset == GamepadLayoutPreset.RACING) {
                _tiltSteeringActive.value = false
                val cleared = latestGamepadState.copy(
                    lx = 0f,
                    buttons = faceButtonsMask or paddleButtonsMask,
                )
                latestGamepadState = cleared
                hub.sendGamepad(cleared)
            }
        }
        updateSettings { it.copy(gamepadLayoutPreset = preset) }
    }

    fun tapKey(modifiers: Int, usageId: Int) {
        keySound.playKeyPress()
        viewModelScope.launch {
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
        if (text.isEmpty()) return
        keySound.playKeyPress()
        viewModelScope.launch {
            hub.sendText(text)
        }
    }

    fun sendQuickChip(token: String) {
        keySound.playKeyPress()
        val wrapped = if (token.startsWith("{") && token.endsWith("}")) token else "{$token}"
        val steps = ActionSequenceParser.parse(wrapped, settings.value.targetOs)
        if (steps.isNotEmpty()) {
            viewModelScope.launch {
                hub.sendMacro(steps, prefs.currentSettings().chordIntervalMs)
            }
        }
    }

    fun sendSystemCommand(cmd: String) {
        keySound.playKeyPress()
        hub.sendSystemCommand(cmd)
        showMessage("CMD: ${cmd.uppercase()}")
    }

    fun runMacro(preset: MacroPreset) {
        keySound.playKeyPress()
        val steps = ActionSequenceParser.parse(preset.sequence, settings.value.targetOs)
        if (steps.isEmpty()) {
            showMessage("Macro '${preset.name}' has no executable steps")
            return
        }
        viewModelScope.launch {
            hub.sendMacro(steps, prefs.currentSettings().chordIntervalMs)
            showMessage("Ran ${preset.name}")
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

    fun importAllJson(raw: String): Boolean = prefs.importAllJson(raw).isSuccess

    fun switchMode(mode: TransportMode) {
        hub.switchMode(mode)
        if (mode == TransportMode.BLUETOOTH_HID) refreshBluetoothState()
    }

    fun connect(target: String?) {
        hub.connect(target)
    }

    fun disconnect() {
        hub.disconnect()
    }

    fun registerBt() {
        val shouldRefresh = bluetooth.isRegistered.value &&
            bluetooth.status.value.state != dev.flippad.domain.LinkState.CONNECTED
        bluetooth.registerApp(forceReregister = shouldRefresh)
    }

    fun sendBtTestWiggle() {
        if (bluetooth.sendTestWiggle()) {
            showMessage("Sent cursor test pulse (+18px / -18px)")
        } else {
            showMessage("Connect Bluetooth HID host first")
        }
    }

    fun typeClipboardText(text: String) {
        val trimmed = text.take(2_000)
        if (trimmed.isEmpty()) {
            showMessage("Clipboard is empty")
            return
        }
        keySound.playKeyPress()
        viewModelScope.launch {
            hub.sendText(trimmed)
            showMessage("Typed ${trimmed.length} chars from clipboard")
        }
    }

    fun sendWakeOnLan(rawMac: String) {
        val mac = rawMac.trim()
        if (mac.isEmpty()) {
            showMessage("Enter PC MAC address (AA:BB:CC:DD:EE:FF)")
            return
        }
        updateSettings { it.copy(savedWolMac = mac) }
        viewModelScope.launch {
            val result = WakeOnLan.sendMagicPacket(mac)
            result.onSuccess { count ->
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

    fun requestQrConnect(parsed: ParsedConnectUri) {
        _pendingQrConnect.value = parsed
    }

    fun dismissQrConnect() {
        _pendingQrConnect.value = null
    }

    fun confirmQrConnect() {
        val parsed = _pendingQrConnect.value ?: return
        _pendingQrConnect.value = null
        connectFromQrUri(parsed, allowFingerprintOverride = true)
    }

    fun connectFromQrUri(parsed: ParsedConnectUri, allowFingerprintOverride: Boolean = false) {
        updateSettings {
            it.copy(
                savedWifiHost = parsed.lanIp.ifBlank { it.savedWifiHost },
                savedTailscaleIp = parsed.tailscaleIp.ifBlank { it.savedTailscaleIp },
                wifiPort = parsed.port,
                savedPin = parsed.pin.ifBlank { it.savedPin },
            )
        }
        val target = parsed.lanIp.ifBlank { parsed.tailscaleIp }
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
        _toastMessage.value = message
        viewModelScope.launch {
            delay(2200L)
            if (_toastMessage.value == message) {
                _toastMessage.value = null
            }
        }
    }

    override fun onCleared() {
        releaseAllRemapKeys()
        if (mouseButtons != 0) {
            mouseButtons = 0
            hub.sendMouse(MouseState())
        }
        updaterCollectJob?.cancel()
        updaterCollectJob = null
        updaterCancelCollectJob?.cancel()
        updaterCancelCollectJob = null
        updateManager?.release()
        updateManager = null
        motionEngine.setMotionDeltaListener(null)
        motionEngine.setCalibrationListener(null)
        motionEngine.stop()
        super.onCleared()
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
            return FlipPadViewModel(hub, bluetooth, prefs, motionEngine, keySound) as T
        }
    }
}
