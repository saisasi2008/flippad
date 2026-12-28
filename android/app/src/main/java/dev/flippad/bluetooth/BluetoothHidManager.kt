package dev.flippad.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import dev.flippad.domain.BondedHost
import dev.flippad.domain.ChordScheduler
import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.FlipPadTransport
import dev.flippad.domain.GamepadState
import dev.flippad.domain.HidCharMap
import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.KeyEventPayload
import dev.flippad.domain.MacroStep
import dev.flippad.domain.MouseState
import dev.flippad.domain.PointerMath
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class HidDiagnostics(
    val descriptorBytes: Int = 0,
    val protocolMode: Int = BluetoothHidDevice.PROTOCOL_REPORT_MODE.toInt(),
    val reportsSent: Long = 0L,
    val reportsFailed: Long = 0L,
    val lastSendError: String? = null,
) {
    val protocolLabel: String
        get() = if (protocolMode == BluetoothHidDevice.PROTOCOL_BOOT_MODE.toInt()) "BOOT" else "REPORT"
}

/**
 * Bluetooth HID Device transport implementing [FlipPadTransport].
 *
 * Key properties:
 * - API 28–35 safe permission checks (handles Android 11 API 30 vs Android 12+ without SecurityException).
 * - Dedicated worker thread with latest-state coalescing for mouse deltas and gamepad frames.
 * - Chunked [PointerMath] sends so fast trackpad sweeps never overflow signed 8-bit HID axes.
 * - Automatic retry and `COMBO_ALL -> MOUSE_KB_MEDIA` descriptor fallback via [HidRetryPolicy].
 */
class BluetoothHidManager(
    private val context: Context,
) : FlipPadTransport {

    override val mode: TransportMode = TransportMode.BLUETOOTH_HID

    private val appContext: Context = context.applicationContext
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val senderThread = HandlerThread("FlipPad-BT-HID").apply { start() }
    private val senderHandler = Handler(senderThread.looper)
    private val callbackExecutor = Executor { runnable -> senderHandler.post(runnable) }

    private val _descriptorProfile = MutableStateFlow(HidDescriptorProfile.COMBO_ALL)
    val descriptorProfile: StateFlow<HidDescriptorProfile> = _descriptorProfile.asStateFlow()

    private val _lifecycleState = MutableStateFlow<HidLifecycleState>(HidLifecycleState.Idle)
    val lifecycleState: StateFlow<HidLifecycleState> = _lifecycleState.asStateFlow()

    private val _status = MutableStateFlow(
        HidRetryPolicy.toTransportStatus(HidLifecycleState.Idle, _descriptorProfile.value)
    )
    override val status: StateFlow<TransportStatus> = _status.asStateFlow()

    private val _bondedHosts = MutableStateFlow<List<BondedHost>>(emptyList())
    val bondedHosts: StateFlow<List<BondedHost>> = _bondedHosts.asStateFlow()

    private val _isRegistered = MutableStateFlow(false)
    val isRegistered: StateFlow<Boolean> = _isRegistered.asStateFlow()

    private val _diagnostics = MutableStateFlow(
        HidDiagnostics(
            descriptorBytes = FlipPadHidDescriptor.descriptorFor(HidDescriptorProfile.COMBO_ALL).size,
        )
    )
    val diagnostics: StateFlow<HidDiagnostics> = _diagnostics.asStateFlow()

    private val activeProtocol = AtomicInteger(BluetoothHidDevice.PROTOCOL_REPORT_MODE.toInt())
    private val txSentCount = AtomicLong(0L)
    private val txFailCount = AtomicLong(0L)
    private val lastFailLogAtMs = AtomicLong(0L)
    private val lastDiagPublishMs = AtomicLong(0L)

    @Volatile
    private var logCallback: ((String) -> Unit)? = null

    @Volatile
    private var hidDevice: BluetoothHidDevice? = null

    @Volatile
    private var connectedDevice: BluetoothDevice? = null

    @Volatile
    private var targetHostAddress: String? = null

    @Volatile
    private var lastConnectedAddress: String? = null

    @Volatile
    private var userInitiatedDisconnect: Boolean = false

    @Volatile
    private var pendingAutoConnect: Boolean = false

    @Volatile
    private var registrationStartedAtMs: Long = 0L

    @Volatile
    private var registerRetryAttempt: Int = 0

    @Volatile
    private var connectRetryAttempt: Int = 0

    @Volatile
    private var pendingReregister: Boolean = false

    @Volatile
    private var registeredProfile: HidDescriptorProfile? = null

    @Volatile
    private var registeringProfile: HidDescriptorProfile? = null

    private var retryJob: Job? = null
    private var unregisterFallbackJob: Job? = null
    private var isShutDown = AtomicBoolean(false)

    // Coalescing state for high-frequency mouse and gamepad updates
    private val mouseLock = Any()
    private var pendingDx = 0
    private var pendingDy = 0
    private var pendingWheel = 0
    private var pendingPan = 0
    private var pendingButtons = 0
    private var hasPendingMouse = false
    private val mouseFlushScheduled = AtomicBoolean(false)

    private val pendingGamepad = AtomicReference<GamepadState?>(null)
    private val gamepadFlushScheduled = AtomicBoolean(false)
    private val lastGamepadSendNs = AtomicLong(0L)

    @Volatile
    private var lastBatteryPercent: Int = 100

    init {
        refreshBondedHosts()
    }

    fun setLogCallback(callback: ((String) -> Unit)?) {
        logCallback = callback
    }

    fun isBluetoothSupported(): Boolean = bluetoothAdapter != null

    fun isBluetoothEnabled(): Boolean = try {
        bluetoothAdapter?.isEnabled == true
    } catch (_: SecurityException) {
        false
    }

    fun hasRequiredPermissions(): Boolean = BluetoothPermissions.hasConnectPermission(appContext)

    fun hasAdvertisePermission(): Boolean = BluetoothPermissions.hasAdvertisePermission(appContext)

    fun requiredRuntimePermissions(): Array<String> = BluetoothPermissions.requiredRuntimePermissions()

    fun getLastConnectedAddress(): String? = lastConnectedAddress

    fun buildDiscoverableIntent(durationSeconds: Int = 120): Intent =
        Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, durationSeconds.coerceIn(30, 300))
        }

    /**
     * Sends a small safe cursor nudge (+18px then -18px) to immediately verify that
     * Windows hidbth.sys is receiving and applying HID mouse reports.
     */
    fun sendTestWiggle(): Boolean {
        if (connectedDevice == null || hidDevice == null) {
            log("Test wiggle skipped: no Bluetooth HID host connected")
            return false
        }
        scope.launch {
            sendMouse(MouseState(dx = 18, dy = 0))
            delay(75L)
            sendMouse(MouseState(dx = -18, dy = 0))
        }
        log("Sent test cursor wiggle (+18px / -18px, proto=${_diagnostics.value.protocolLabel})")
        return true
    }

    private fun publishDiagnostics(lastError: String? = _diagnostics.value.lastSendError) {
        _diagnostics.value = HidDiagnostics(
            descriptorBytes = FlipPadHidDescriptor.descriptorFor(_descriptorProfile.value).size,
            protocolMode = activeProtocol.get(),
            reportsSent = txSentCount.get(),
            reportsFailed = txFailCount.get(),
            lastSendError = lastError,
        )
    }

    @SuppressLint("MissingPermission")
    fun refreshBondedHosts(): List<BondedHost> {
        val adapter = bluetoothAdapter
        if (adapter == null || !hasRequiredPermissions()) {
            _bondedHosts.value = emptyList()
            return emptyList()
        }
        return try {
            val hosts = adapter.bondedDevices
                .orEmpty()
                .map { device ->
                    BondedHost(
                        name = safeDeviceName(device),
                        address = device.address,
                    )
                }
                .sortedBy { it.name.lowercase() }
            _bondedHosts.value = hosts
            hosts
        } catch (se: SecurityException) {
            log("BT bonded device query blocked: ${se.message}")
            _bondedHosts.value = emptyList()
            emptyList()
        }
    }

    fun setDescriptorProfile(profile: HidDescriptorProfile) {
        if (_descriptorProfile.value == profile) return
        _descriptorProfile.value = profile
        log("HID descriptor profile set to $profile")
        updateLifecycle(_lifecycleState.value)

        if (hidDevice != null && _isRegistered.value) {
            pendingReregister = true
            unregisterAppInternal(scheduleFallback = true)
        } else if (_lifecycleState.value is HidLifecycleState.Registering) {
            pendingReregister = true
        }
    }

    fun registerApp(forceReregister: Boolean = false) {
        if (isShutDown.get()) return
        cancelRetry()
        if (!checkPreconditions()) return
        val proxy = hidDevice
        val action = HidRetryPolicy.decideRegisterAction(
            hasProxy = proxy != null,
            isRegistered = _isRegistered.value,
            registeredProfile = registeredProfile,
            desiredProfile = _descriptorProfile.value,
            isRegistering = _lifecycleState.value is HidLifecycleState.Registering,
            isConnected = connectedDevice != null,
            forceReregister = forceReregister,
        )
        when (action) {
            RegisterAction.BIND_PROXY -> bindProxy()
            RegisterAction.REGISTER_NEW -> proxy?.let { registerSdpApp(it) }
            RegisterAction.UNREGISTER_AND_REREGISTER -> {
                log("Refreshing active HID SDP registration (${_descriptorProfile.value})...")
                pendingReregister = true
                unregisterAppInternal(scheduleFallback = true)
            }
            RegisterAction.WAIT_IN_FLIGHT -> {
                log("HID SDP registration already in progress...")
            }
            RegisterAction.ALREADY_READY -> {
                log("HID SDP already active (${registeredProfile ?: _descriptorProfile.value})")
                if (connectedDevice == null && _lifecycleState.value is HidLifecycleState.Error) {
                    updateLifecycle(HidLifecycleState.Registered)
                }
            }
        }
    }

    fun unregisterApp() {
        cancelRetry()
        unregisterFallbackJob?.cancel()
        unregisterFallbackJob = null
        pendingAutoConnect = false
        pendingReregister = false
        unregisterAppInternal(scheduleFallback = false)
    }

    override fun connect(target: String?) {
        if (isShutDown.get()) return
        cancelRetry()
        userInitiatedDisconnect = false
        connectRetryAttempt = 0
        if (target != null) {
            targetHostAddress = target
        } else if (targetHostAddress == null) {
            targetHostAddress = lastConnectedAddress ?: refreshBondedHosts().firstOrNull()?.address
        }
        if (!checkPreconditions()) return

        pendingAutoConnect = true
        val proxy = hidDevice
        val action = HidRetryPolicy.decideRegisterAction(
            hasProxy = proxy != null,
            isRegistered = _isRegistered.value,
            registeredProfile = registeredProfile,
            desiredProfile = _descriptorProfile.value,
            isRegistering = _lifecycleState.value is HidLifecycleState.Registering,
            isConnected = connectedDevice != null,
            forceReregister = false,
        )
        when (action) {
            RegisterAction.BIND_PROXY -> bindProxy()
            RegisterAction.REGISTER_NEW -> proxy?.let { registerSdpApp(it) }
            RegisterAction.UNREGISTER_AND_REREGISTER -> {
                log("Switching active HID profile to ${_descriptorProfile.value} before connecting...")
                pendingReregister = true
                unregisterAppInternal(scheduleFallback = true)
            }
            RegisterAction.WAIT_IN_FLIGHT -> {
                log("Waiting for HID SDP registration to finish before connecting...")
            }
            RegisterAction.ALREADY_READY -> {
                pendingAutoConnect = false
                proxy?.let { connectToSelectedHost(it) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun disconnect() {
        cancelRetry()
        userInitiatedDisconnect = true
        pendingAutoConnect = false
        unregisterFallbackJob?.cancel()
        unregisterFallbackJob = null
        clearPendingQueues()
        val device = connectedDevice
        val proxy = hidDevice
        if (device != null && proxy != null && hasRequiredPermissions()) {
            releaseAllInputs(device)
            senderHandler.post {
                try {
                    proxy.disconnect(device)
                    log("BT disconnect requested for ${safeDeviceName(device)}")
                } catch (se: SecurityException) {
                    log("BT disconnect SecurityException: ${se.message}")
                }
            }
        } else {
            releaseAllInputs()
        }
        connectedDevice = null
        if (_isRegistered.value) {
            updateLifecycle(HidLifecycleState.Registered)
        } else {
            updateLifecycle(HidLifecycleState.Idle)
        }
        BluetoothHidService.stop(appContext)
    }

    override fun sendMouse(state: MouseState) {
        if (connectedDevice == null) return
        val buttonEdge = synchronized(mouseLock) {
            val edge = hasPendingMouse && state.buttons != pendingButtons
            if (edge) {
                val prev = MouseState(
                    dx = pendingDx,
                    dy = pendingDy,
                    wheel = pendingWheel,
                    pan = pendingPan,
                    buttons = pendingButtons,
                )
        senderHandler.post {
            val isBoot = activeProtocol.get() == BluetoothHidDevice.PROTOCOL_BOOT_MODE.toInt()
            val prevChunks = PointerMath.chunkMouseState(prev)
            for (c in prevChunks) {
                val rpt = if (isBoot) FlipPadHidDescriptor.buildBootMouseReport(c) else FlipPadHidDescriptor.buildMouseReport(c)
                sendReportDirect(FlipPadHidDescriptor.REPORT_ID_MOUSE, rpt)
            }
        }
                pendingDx = state.dx
                pendingDy = state.dy
                pendingWheel = state.wheel
                pendingPan = state.pan
                pendingButtons = state.buttons
            } else {
                pendingDx += state.dx
                pendingDy += state.dy
                pendingWheel += state.wheel
                pendingPan += state.pan
                pendingButtons = state.buttons
            }
            hasPendingMouse = true
            edge
        }
        if (buttonEdge) {
            senderHandler.removeCallbacks(mouseFlushRunnable)
            mouseFlushScheduled.set(true)
            senderHandler.post(mouseFlushRunnable)
        } else if (mouseFlushScheduled.compareAndSet(false, true)) {
            senderHandler.post(mouseFlushRunnable)
        }
    }

    override fun sendKeyboard(payload: KeyEventPayload) {
        if (connectedDevice == null) return
        val report = FlipPadHidDescriptor.buildKeyboardReport(payload.modifiers, payload.usages)
        val retries = if (payload.modifiers == 0 && payload.usages.isEmpty()) RELEASE_RETRY_COUNT else 0
        postImmediateReport(FlipPadHidDescriptor.REPORT_ID_KEYBOARD, report, remainingRetries = retries)
    }

    override fun sendConsumer(control: ConsumerControl?) {
        if (connectedDevice == null) return
        val report = FlipPadHidDescriptor.buildConsumerReport(control)
        val retries = if (control == null) RELEASE_RETRY_COUNT else 0
        postImmediateReport(FlipPadHidDescriptor.REPORT_ID_CONSUMER, report, remainingRetries = retries)
    }

    override fun sendGamepad(state: GamepadState) {
        if (connectedDevice == null) return
        if (!FlipPadHidDescriptor.supportsReportId(_descriptorProfile.value, FlipPadHidDescriptor.REPORT_ID_GAMEPAD)) {
            return
        }
        pendingGamepad.set(state)
        if (state == GamepadState.NEUTRAL) {
            // Never delay neutral zero-snap release behind the 125 Hz pacing timer.
            senderHandler.removeCallbacks(gamepadFlushRunnable)
            gamepadFlushScheduled.set(true)
            senderHandler.post(gamepadFlushRunnable)
            return
        }
        if (gamepadFlushScheduled.compareAndSet(false, true)) {
            val elapsedMs = (System.nanoTime() - lastGamepadSendNs.get()) / 1_000_000L
            val waitMs = (GAMEPAD_FLUSH_PACE_MS - elapsedMs).coerceIn(0L, GAMEPAD_FLUSH_PACE_MS)
            if (waitMs > 0L && lastGamepadSendNs.get() != 0L) {
                senderHandler.postDelayed(gamepadFlushRunnable, waitMs)
            } else {
                senderHandler.post(gamepadFlushRunnable)
            }
        }
    }

    override fun sendBattery(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        lastBatteryPercent = clamped
        if (connectedDevice == null) return
        if (!FlipPadHidDescriptor.supportsReportId(_descriptorProfile.value, FlipPadHidDescriptor.REPORT_ID_BATTERY)) {
            return
        }
        val report = FlipPadHidDescriptor.buildBatteryReport(clamped)
        postImmediateReport(FlipPadHidDescriptor.REPORT_ID_BATTERY, report)
    }

    override suspend fun sendText(text: String) {
        if (text.isEmpty() || connectedDevice == null) return
        for (ch in text) {
            val stroke = HidCharMap.forChar(ch) ?: continue
            ChordScheduler.sendChord(
                modifiers = stroke.modifiers,
                usages = listOf(stroke.usageId),
                intervalMs = 6L,
            ) { mod, usages ->
                sendKeyboard(KeyEventPayload(mod, usages))
            }
        }
    }

    override suspend fun sendMacro(steps: List<MacroStep>, chordIntervalMs: Long) {
        if (steps.isEmpty()) return
        for (step in steps) {
            when (step) {
                is MacroStep.TypeText -> sendText(step.text)
                is MacroStep.KeyCombo -> ChordScheduler.sendChord(
                    modifiers = step.modifiers,
                    usages = step.usages,
                    intervalMs = chordIntervalMs,
                ) { mod, usages ->
                    sendKeyboard(KeyEventPayload(mod, usages))
                }
                is MacroStep.Consumer -> {
                    try {
                        sendConsumer(step.control)
                        delay(40L)
                    } finally {
                        sendConsumer(null)
                    }
                }
                is MacroStep.DelayMs -> delay(step.millis.coerceAtLeast(0L))
                is MacroStep.MouseClick -> {
                    try {
                        sendMouse(MouseState(buttons = step.buttonMask))
                        delay(35L)
                    } finally {
                        sendMouse(MouseState(buttons = 0))
                    }
                }
            }
        }
    }

    private fun clearPendingQueues() {
        senderHandler.removeCallbacks(mouseFlushRunnable)
        mouseFlushScheduled.set(false)
        senderHandler.removeCallbacks(gamepadFlushRunnable)
        gamepadFlushScheduled.set(false)
        synchronized(mouseLock) {
            pendingDx = 0
            pendingDy = 0
            pendingWheel = 0
            pendingPan = 0
            pendingButtons = 0
            hasPendingMouse = false
        }
        pendingGamepad.set(null)
    }

    fun releaseAllInputs(targetDevice: BluetoothDevice? = connectedDevice) {
        clearPendingQueues()
        val device = targetDevice ?: return
        postImmediateReport(
            FlipPadHidDescriptor.REPORT_ID_KEYBOARD,
            FlipPadHidDescriptor.buildKeyboardReport(0, emptyList()),
            device,
            remainingRetries = RELEASE_RETRY_COUNT,
        )
        postImmediateReport(
            FlipPadHidDescriptor.REPORT_ID_MOUSE,
            FlipPadHidDescriptor.buildMouseReport(MouseState.IDLE),
            device,
            remainingRetries = RELEASE_RETRY_COUNT,
        )
        postImmediateReport(
            FlipPadHidDescriptor.REPORT_ID_CONSUMER,
            FlipPadHidDescriptor.buildConsumerReport(null),
            device,
            remainingRetries = RELEASE_RETRY_COUNT,
        )
        if (FlipPadHidDescriptor.supportsReportId(_descriptorProfile.value, FlipPadHidDescriptor.REPORT_ID_GAMEPAD)) {
            postImmediateReport(
                FlipPadHidDescriptor.REPORT_ID_GAMEPAD,
                FlipPadHidDescriptor.buildGamepadReport(GamepadState.NEUTRAL),
                device,
                remainingRetries = RELEASE_RETRY_COUNT,
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun shutdown() {
        if (!isShutDown.compareAndSet(false, true)) return
        cancelRetry()
        unregisterFallbackJob?.cancel()
        unregisterFallbackJob = null
        clearPendingQueues()
        val device = connectedDevice
        val adapter = bluetoothAdapter
        val proxy = hidDevice
        if (device != null && proxy != null && hasRequiredPermissions()) {
            sendReportDirect(
                FlipPadHidDescriptor.REPORT_ID_KEYBOARD,
                FlipPadHidDescriptor.buildKeyboardReport(0, emptyList()),
                device,
            )
            sendReportDirect(
                FlipPadHidDescriptor.REPORT_ID_MOUSE,
                FlipPadHidDescriptor.buildMouseReport(MouseState.IDLE),
                device,
            )
            sendReportDirect(
                FlipPadHidDescriptor.REPORT_ID_CONSUMER,
                FlipPadHidDescriptor.buildConsumerReport(null),
                device,
            )
            if (FlipPadHidDescriptor.supportsReportId(_descriptorProfile.value, FlipPadHidDescriptor.REPORT_ID_GAMEPAD)) {
                sendReportDirect(
                    FlipPadHidDescriptor.REPORT_ID_GAMEPAD,
                    FlipPadHidDescriptor.buildGamepadReport(GamepadState.NEUTRAL),
                    device,
                )
            }
        }
        if (proxy != null) {
            try {
                if (hasRequiredPermissions()) {
                    proxy.unregisterApp()
                }
            } catch (_: SecurityException) {
                // Ignore during teardown.
            }
            try {
                adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
            } catch (_: Exception) {
                // Ignore during teardown.
            }
        }
        hidDevice = null
        connectedDevice = null
        _isRegistered.value = false
        BluetoothHidService.stop(appContext)
        scope.cancel()
        senderThread.quitSafely()
    }

    private val mouseFlushRunnable: Runnable = object : Runnable {
        override fun run() {
            val chunk: MouseState
            val hasMore: Boolean
            synchronized(mouseLock) {
                if (!hasPendingMouse) {
                    mouseFlushScheduled.set(false)
                    return
                }
                val dx = pendingDx.coerceIn(PointerMath.MIN_AXIS_DELTA, PointerMath.MAX_AXIS_DELTA)
                val dy = pendingDy.coerceIn(PointerMath.MIN_AXIS_DELTA, PointerMath.MAX_AXIS_DELTA)
                val wheel = pendingWheel.coerceIn(PointerMath.MIN_AXIS_DELTA, PointerMath.MAX_AXIS_DELTA)
                val pan = pendingPan.coerceIn(PointerMath.MIN_AXIS_DELTA, PointerMath.MAX_AXIS_DELTA)
                pendingDx -= dx
                pendingDy -= dy
                pendingWheel -= wheel
                pendingPan -= pan
                hasMore = pendingDx != 0 || pendingDy != 0 || pendingWheel != 0 || pendingPan != 0
                hasPendingMouse = hasMore
                chunk = MouseState(
                    dx = dx,
                    dy = dy,
                    wheel = wheel,
                    pan = pan,
                    buttons = pendingButtons,
                )
                if (!hasMore) {
                    mouseFlushScheduled.set(false)
                }
            }
            val isBootMode = activeProtocol.get() == BluetoothHidDevice.PROTOCOL_BOOT_MODE.toInt()
            val report = if (isBootMode) {
                FlipPadHidDescriptor.buildBootMouseReport(chunk)
            } else {
                FlipPadHidDescriptor.buildMouseReport(chunk)
            }
            val isNeutralRelease = chunk.dx == 0 && chunk.dy == 0 &&
                chunk.wheel == 0 && chunk.pan == 0 && chunk.buttons == 0
            sendReportDirect(
                FlipPadHidDescriptor.REPORT_ID_MOUSE,
                report,
                remainingRetries = if (isNeutralRelease) RELEASE_RETRY_COUNT else 0,
            )
            // Pace any >127 flick remainder cleanly into the next BT Classic poll interval (~8ms)
            // instead of bursting synchronously and dropping tail chunks.
            if (hasMore && connectedDevice != null) {
                mouseFlushScheduled.set(true)
                senderHandler.postDelayed(this, MOUSE_CHUNK_PACE_MS)
            } else if (hasMore) {
                clearPendingQueues()
            }
        }
    }

    private val gamepadFlushRunnable = Runnable {
        gamepadFlushScheduled.set(false)
        val state = pendingGamepad.getAndSet(null) ?: return@Runnable
        lastGamepadSendNs.set(System.nanoTime())
        val retries = if (state == GamepadState.NEUTRAL) RELEASE_RETRY_COUNT else 0
        sendReportDirect(
            FlipPadHidDescriptor.REPORT_ID_GAMEPAD,
            FlipPadHidDescriptor.buildGamepadReport(state),
            remainingRetries = retries,
        )
    }

    private fun postImmediateReport(
        reportId: Int,
        data: ByteArray,
        targetDevice: BluetoothDevice? = null,
        remainingRetries: Int = 0,
    ) {
        senderHandler.post {
            sendReportDirect(reportId, data, targetDevice ?: connectedDevice, remainingRetries)
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendReportDirect(
        reportId: Int,
        data: ByteArray,
        targetDevice: BluetoothDevice? = connectedDevice,
        remainingRetries: Int = 0,
    ) {
        val device = targetDevice ?: return
        val proxy = hidDevice ?: return
        if (!hasRequiredPermissions()) return
        try {
            val accepted = proxy.sendReport(device, reportId, data)
            if (accepted) {
                txSentCount.incrementAndGet()
                val now = System.currentTimeMillis()
                val hadError = _diagnostics.value.lastSendError != null
                val prev = lastDiagPublishMs.get()
                if (hadError || (now - prev) >= 500L) {
                    lastDiagPublishMs.set(now)
                    publishDiagnostics(lastError = null)
                }
            } else {
                val fails = txFailCount.incrementAndGet()
                val now = System.currentTimeMillis()
                val hint = "Host rejected HID report #$reportId. Unpair on PC & phone, tap REGISTER + DISCOVERABLE, then re-pair from Windows."
                if (fails == 1L || now - lastFailLogAtMs.get() >= 3_000L) {
                    lastFailLogAtMs.set(now)
                    log("sendReport returned FALSE (id=$reportId, fails=$fails) — $hint")
                }
                publishDiagnostics(lastError = hint)
                if (remainingRetries > 0 && connectedDevice === device && !isShutDown.get()) {
                    senderHandler.postDelayed({
                        sendReportDirect(reportId, data, device, remainingRetries - 1)
                    }, RELEASE_RETRY_DELAY_MS)
                }
            }
        } catch (se: SecurityException) {
            txFailCount.incrementAndGet()
            log("sendReport SecurityException (id=$reportId): ${se.message}")
            publishDiagnostics(lastError = se.message ?: "Permission denied")
            handleFailure(HidFailure.SECURITY_EXCEPTION, se.message ?: "Permission denied")
        } catch (e: Exception) {
            txFailCount.incrementAndGet()
            log("sendReport failed (id=$reportId): ${e.message}")
            publishDiagnostics(lastError = e.message ?: "sendReport failed")
        }
    }

    private fun checkPreconditions(): Boolean {
        if (!isBluetoothSupported()) {
            handleFailure(HidFailure.BLUETOOTH_UNSUPPORTED, "No Bluetooth adapter")
            return false
        }
        if (!hasRequiredPermissions()) {
            handleFailure(HidFailure.PERMISSION_DENIED, "Bluetooth permission required")
            return false
        }
        if (!isBluetoothEnabled()) {
            handleFailure(HidFailure.BLUETOOTH_DISABLED, "Bluetooth is turned off")
            return false
        }
        return true
    }

    private fun bindProxy() {
        val adapter = bluetoothAdapter ?: run {
            handleFailure(HidFailure.BLUETOOTH_UNSUPPORTED, "No Bluetooth adapter")
            return
        }
        updateLifecycle(HidLifecycleState.BindingProxy)
        log("Binding BluetoothHidDevice profile proxy...")
        val accepted = try {
            adapter.getProfileProxy(appContext, serviceListener, BluetoothProfile.HID_DEVICE)
        } catch (se: SecurityException) {
            handleFailure(HidFailure.SECURITY_EXCEPTION, se.message ?: "Permission denied")
            return
        }
        if (!accepted) {
            handleFailure(HidFailure.HID_PROFILE_UNAVAILABLE, "HID Device profile unavailable")
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerSdpApp(proxy: BluetoothHidDevice) {
        if (!hasRequiredPermissions()) {
            handleFailure(HidFailure.PERMISSION_DENIED, "Bluetooth permission required")
            return
        }
        val profile = _descriptorProfile.value
        if (_isRegistered.value || registeredProfile != null) {
            if (registeredProfile == profile && !pendingReregister) {
                log("HID SDP already registered ($profile); skipping duplicate registerApp()")
                if (connectedDevice == null) {
                    updateLifecycle(HidLifecycleState.Registered)
                }
                if (pendingAutoConnect) {
                    pendingAutoConnect = false
                    connectToSelectedHost(proxy)
                }
                return
            }
            log("Unregistering existing HID SDP ($registeredProfile) before registering $profile...")
            pendingReregister = true
            unregisterAppInternal(scheduleFallback = true)
            return
        }
        val descriptor = FlipPadHidDescriptor.descriptorFor(profile)
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "FlipPad Controller",
            "Wireless HID Pad, Keyboard & Gamepad",
            "FlipPad",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            descriptor,
        )
        registeringProfile = profile
        registrationStartedAtMs = System.currentTimeMillis()
        updateLifecycle(HidLifecycleState.Registering)
        log("Registering HID SDP app ($profile, ${descriptor.size} bytes)...")
        try {
            val ok = proxy.registerApp(sdp, null, null, callbackExecutor, hidCallback)
            if (!ok) {
                registeringProfile = null
                val elapsed = (System.currentTimeMillis() - registrationStartedAtMs).coerceAtLeast(0L)
                // Android 11 AOSP HidDeviceService keeps mUserUid set on failed native
                // registration — try clearing it with unregisterApp() before retrying.
                try {
                    proxy.unregisterApp()
                } catch (_: SecurityException) {
                    // Ignore.
                }
                handleFailure(
                    HidFailure.APP_REGISTRATION_FAILED,
                    "registerApp() returned false",
                    elapsedMs = elapsed,
                )
            }
        } catch (se: SecurityException) {
            registeringProfile = null
            handleFailure(HidFailure.SECURITY_EXCEPTION, se.message ?: "Permission denied")
        } catch (e: IllegalArgumentException) {
            registeringProfile = null
            handleFailure(HidFailure.DESCRIPTOR_REJECTED, e.message ?: "Descriptor rejected")
        }
    }

    @SuppressLint("MissingPermission")
    private fun unregisterAppInternal(scheduleFallback: Boolean = false) {
        val proxy = hidDevice ?: return
        if (!hasRequiredPermissions()) return
        unregisterFallbackJob?.cancel()
        unregisterFallbackJob = null
        try {
            val dispatched = proxy.unregisterApp()
            log("Unregistering HID SDP app (dispatched=$dispatched)...")
            if (scheduleFallback && pendingReregister) {
                if (!dispatched) {
                    pendingReregister = false
                    _isRegistered.value = false
                    registeredProfile = null
                    registerSdpApp(proxy)
                } else {
                    unregisterFallbackJob = scope.launch {
                        delay(1_200L)
                        if (isShutDown.get() || !pendingReregister) return@launch
                        log("HID unregister callback timed out; retrying SDP registration")
                        pendingReregister = false
                        _isRegistered.value = false
                        registeredProfile = null
                        hidDevice?.let { registerSdpApp(it) }
                    }
                }
            }
        } catch (se: SecurityException) {
            log("unregisterApp SecurityException: ${se.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToSelectedHost(proxy: BluetoothHidDevice) {
        if (!hasRequiredPermissions()) {
            handleFailure(HidFailure.PERMISSION_DENIED, "Bluetooth permission required")
            return
        }
        val hosts = refreshBondedHosts()
        val address = targetHostAddress ?: lastConnectedAddress ?: hosts.firstOrNull()?.address
        if (address.isNullOrBlank()) {
            updateLifecycle(HidLifecycleState.Registered)
            log("No bonded host selected. Pair your PC in Android Bluetooth settings first.")
            return
        }
        val device = try {
            bluetoothAdapter?.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            log("Invalid Bluetooth address: $address")
            null
        } ?: return

        val name = safeDeviceName(device)
        updateLifecycle(HidLifecycleState.Connecting(address, name))
        BluetoothHidService.start(appContext, "Connecting to $name")
        log("Connecting HID to $name ($address)...")
        try {
            val started = proxy.connect(device)
            if (!started) {
                handleFailure(HidFailure.CONNECT_TIMEOUT, "connect() returned false for $name")
            }
        } catch (se: SecurityException) {
            handleFailure(HidFailure.SECURITY_EXCEPTION, se.message ?: "Permission denied")
        }
    }

    private fun handleFailure(
        failure: HidFailure,
        message: String,
        elapsedMs: Long = 0L,
    ) {
        val currentProfile = _descriptorProfile.value
        val attempt = when (failure) {
            HidFailure.CONNECT_TIMEOUT,
            HidFailure.HOST_DISCONNECTED,
            -> connectRetryAttempt
            else -> registerRetryAttempt
        }
        val decision = HidRetryPolicy.decide(failure, attempt, currentProfile, elapsedMs)
        log("HID failure [$failure]: $message${decision.userHint?.let { " | $it" }.orEmpty()}")
        updateLifecycle(HidLifecycleState.Error(failure, message, decision.userHint))

        if (!decision.shouldRetry || isShutDown.get()) {
            return
        }
        if (failure == HidFailure.CONNECT_TIMEOUT || failure == HidFailure.HOST_DISCONNECTED) {
            connectRetryAttempt += 1
        } else {
            registerRetryAttempt += 1
        }
        decision.nextProfile?.let { fallback ->
            _descriptorProfile.value = fallback
            log("Switching HID profile to $fallback for retry")
        }

        cancelRetry()
        retryJob = scope.launch {
            delay(decision.delayMs)
            if (isShutDown.get()) return@launch
            when (failure) {
                HidFailure.CONNECT_TIMEOUT,
                HidFailure.HOST_DISCONNECTED,
                -> {
                    if (!userInitiatedDisconnect && isBluetoothEnabled()) {
                        hidDevice?.let { connectToSelectedHost(it) } ?: registerApp()
                    }
                }
                else -> registerApp()
            }
        }
    }

    private fun cancelRetry() {
        retryJob?.cancel()
        retryJob = null
    }

    private fun updateLifecycle(state: HidLifecycleState) {
        _lifecycleState.value = state
        _status.value = HidRetryPolicy.toTransportStatus(state, _descriptorProfile.value)
    }

    private fun log(message: String) {
        logCallback?.invoke("[BT] $message")
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String = try {
        device.name?.takeIf { it.isNotBlank() } ?: device.address
    } catch (_: SecurityException) {
        device.address
    }

    private val serviceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE || isShutDown.get()) return
            val hid = proxy as BluetoothHidDevice
            hidDevice = hid
            log("BluetoothHidDevice proxy connected")
            registerSdpApp(hid)
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            log("BluetoothHidDevice proxy disconnected")
            unregisterFallbackJob?.cancel()
            unregisterFallbackJob = null
            hidDevice = null
            connectedDevice = null
            _isRegistered.value = false
            registeredProfile = null
            registeringProfile = null
            pendingReregister = false
            updateLifecycle(HidLifecycleState.Idle)
            BluetoothHidService.stop(appContext)
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            unregisterFallbackJob?.cancel()
            unregisterFallbackJob = null
            _isRegistered.value = registered
            if (registered) {
                val activeProfile = registeringProfile ?: _descriptorProfile.value
                registeredProfile = activeProfile
                registeringProfile = null
                registerRetryAttempt = 0
                if (pendingReregister || activeProfile != _descriptorProfile.value) {
                    log("Registered stale HID profile $activeProfile; switching to ${_descriptorProfile.value}")
                    pendingReregister = true
                    unregisterAppInternal(scheduleFallback = true)
                    return
                }
                log("HID SDP registered ($activeProfile)")
                updateLifecycle(HidLifecycleState.Registered)
                BluetoothHidService.start(appContext, "Bluetooth HID ready")
                if (pendingAutoConnect) {
                    pendingAutoConnect = false
                    hidDevice?.let { proxy ->
                        if (pluggedDevice != null && targetHostAddress == null) {
                            targetHostAddress = pluggedDevice.address
                        }
                        connectToSelectedHost(proxy)
                    }
                }
            } else {
                registeredProfile = null
                registeringProfile = null
                log("HID SDP unregistered")
                connectedDevice = null
                if (pendingReregister) {
                    pendingReregister = false
                    hidDevice?.let { registerSdpApp(it) }
                } else {
                    val elapsed = (System.currentTimeMillis() - registrationStartedAtMs).coerceAtLeast(0L)
                    if (_lifecycleState.value is HidLifecycleState.Registering) {
                        handleFailure(
                            HidFailure.APP_REGISTRATION_FAILED,
                            "Host/stack rejected HID SDP registration",
                            elapsedMs = elapsed,
                        )
                    } else {
                        updateLifecycle(HidLifecycleState.Idle)
                        BluetoothHidService.stop(appContext)
                    }
                }
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            val name = safeDeviceName(device)
            val address = device.address
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    clearPendingQueues()
                    connectedDevice = device
                    lastConnectedAddress = address
                    targetHostAddress = address
                    connectRetryAttempt = 0
                    userInitiatedDisconnect = false
                    activeProtocol.set(BluetoothHidDevice.PROTOCOL_REPORT_MODE.toInt())
                    txSentCount.set(0L)
                    txFailCount.set(0L)
                    cancelRetry()
                    publishDiagnostics(lastError = null)
                    updateLifecycle(HidLifecycleState.Connected(address, name))
                    BluetoothHidService.start(appContext, "Connected to $name")
                    log("Connected to $name ($address) [profile=${_descriptorProfile.value}, ${FlipPadHidDescriptor.descriptorFor(_descriptorProfile.value).size}B]")
                    sendBattery(lastBatteryPercent)
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    updateLifecycle(HidLifecycleState.Connecting(address, name))
                    log("Connecting to $name...")
                }
                BluetoothProfile.STATE_DISCONNECTING -> {
                    log("Disconnecting from $name...")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    clearPendingQueues()
                    val wasConnected = connectedDevice?.address == address
                    if (wasConnected) {
                        connectedDevice = null
                    }
                    log("Disconnected from $name")
                    if (userInitiatedDisconnect) {
                        updateLifecycle(if (_isRegistered.value) HidLifecycleState.Registered else HidLifecycleState.Idle)
                        BluetoothHidService.updateStatus(appContext, "Bluetooth HID ready")
                    } else if (wasConnected) {
                        handleFailure(HidFailure.HOST_DISCONNECTED, "$name disconnected")
                    } else {
                        updateLifecycle(if (_isRegistered.value) HidLifecycleState.Registered else HidLifecycleState.Idle)
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val reportId = id.toInt() and 0xFF
            val proxy = hidDevice ?: return
            val payload = if (type == BluetoothHidDevice.REPORT_TYPE_INPUT) {
                if (reportId == FlipPadHidDescriptor.REPORT_ID_MOUSE &&
                    activeProtocol.get() == BluetoothHidDevice.PROTOCOL_BOOT_MODE.toInt()
                ) {
                    FlipPadHidDescriptor.buildBootMouseReport(MouseState.IDLE)
                } else {
                    FlipPadHidDescriptor.zeroReportFor(reportId)
                }
            } else {
                null
            }
            val safePayload = if (payload != null && bufferSize > 0 && payload.size > bufferSize) {
                payload.copyOf(bufferSize)
            } else {
                payload
            }
            if (!hasRequiredPermissions()) return
            try {
                if (safePayload != null && FlipPadHidDescriptor.supportsReportId(_descriptorProfile.value, reportId)) {
                    proxy.replyReport(device, type, id, safePayload)
                } else {
                    proxy.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
                }
            } catch (_: SecurityException) {
                // Ignore during teardown/permission revocation.
            }
        }

        @SuppressLint("MissingPermission")
        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray?) {
            val proxy = hidDevice ?: return
            if (!hasRequiredPermissions()) return
            try {
                // Accept keyboard LED output reports cleanly; reject unknown sets.
                if (type == BluetoothHidDevice.REPORT_TYPE_OUTPUT &&
                    (id.toInt() and 0xFF) == FlipPadHidDescriptor.REPORT_ID_KEYBOARD
                ) {
                    proxy.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
                } else {
                    proxy.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
                }
            } catch (_: SecurityException) {
                // Ignore.
            }
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            activeProtocol.set(protocol.toInt())
            val label = if (protocol == BluetoothHidDevice.PROTOCOL_BOOT_MODE) "BOOT (0)" else "REPORT (1)"
            log("Host set HID protocol -> $label")
            publishDiagnostics()
        }

        override fun onInterruptData(device: BluetoothDevice, reportId: Byte, data: ByteArray?) {
            // Keyboard LED state arrives here on some stacks; no action required.
        }
    }

    companion object {
        private const val MOUSE_CHUNK_PACE_MS = 8L
        private const val GAMEPAD_FLUSH_PACE_MS = 8L // ~125 Hz cap so 200 Hz tilt doesn't flood BT HID
        private const val RELEASE_RETRY_COUNT = 2
        private const val RELEASE_RETRY_DELAY_MS = 18L
    }
}
