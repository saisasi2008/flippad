package dev.flippad.transport

import android.content.Context
import android.hardware.usb.UsbAccessory
import dev.flippad.bluetooth.BluetoothHidManager
import dev.flippad.bluetooth.BluetoothHidService
import dev.flippad.data.FlipPadPrefs
import dev.flippad.data.HostProfile
import dev.flippad.domain.AppMacroProfile
import dev.flippad.domain.ChordScheduler
import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.FlipPadTransport
import dev.flippad.domain.GamepadState
import dev.flippad.domain.KeyEventPayload
import dev.flippad.domain.LinkState
import dev.flippad.domain.MacroStep
import dev.flippad.domain.MouseState
import dev.flippad.domain.PerAppMacroProfiles
import dev.flippad.domain.TargetOs
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus
import dev.flippad.sensors.BatteryMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Sub-mode under USB Cable transport: Direct AOA (no USB debugging) or legacy ADB TCP tunnel. */
enum class UsbSubMode(val label: String) {
    AOA("AOA (NO ADB)"),
    ADB("ADB TUNNEL"),
}

/**
 * Single orchestrating hub uniting Bluetooth HID, Wi-Fi/Tailscale UDP, and USB (AOA / ADB).
 * Forwards live link status, maintains a bounded 200-line diagnostics ring buffer, monitors
 * battery level, persists HostProfiles (TOFU fingerprints + authTokens), merges passive LAN
 * beacons, tracks foreground PC app telemetry for PerAppMacroProfiles, and guarantees Deck
 * system commands work across all three transports.
 */
class ConnectionHub(
    context: Context,
    val bluetooth: BluetoothHidManager,
    private val prefs: FlipPadPrefs,
) : FlipPadTransport {

    private val modeLock = Any()
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _diagnosticsLog = MutableStateFlow<List<String>>(emptyList())
    val diagnosticsLog: StateFlow<List<String>> = _diagnosticsLog.asStateFlow()

    private val _discoveredHosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = _discoveredHosts.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _foregroundAppName = MutableStateFlow<String?>(null)
    val foregroundAppName: StateFlow<String?> = _foregroundAppName.asStateFlow()

    private val _activeAppProfile = MutableStateFlow<AppMacroProfile?>(null)
    val activeAppProfile: StateFlow<AppMacroProfile?> = _activeAppProfile.asStateFlow()

    private val _pcClipboardText = MutableStateFlow<String?>(null)
    val pcClipboardText: StateFlow<String?> = _pcClipboardText.asStateFlow()

    val wifi: WifiUdpTransport = WifiUdpTransport(
        hostProvider = {
            val s = prefs.currentSettings()
            s.savedWifiHost.ifBlank { s.savedTailscaleIp }
        },
        pinProvider = { prefs.currentSettings().savedPin },
        portProvider = { prefs.currentSettings().wifiPort },
        context = appContext,
        deviceIdProvider = { prefs.deviceId },
        authTokenProvider = { hostId, ip ->
            prefs.findHostProfile(hostId = hostId, ip = ip)?.authToken
        },
        expectedFingerprintProvider = { hostId, ip ->
            // Do not allow an attacker-supplied hostId referencing an unpinned profile to bypass an IP pin.
            val byHost = if (!hostId.isNullOrBlank()) prefs.findHostProfile(hostId = hostId, ip = null)?.tofuFingerprint?.trim().orEmpty() else ""
            val byIp = if (ip.isNotBlank()) prefs.findHostProfile(hostId = null, ip = ip)?.tofuFingerprint?.trim().orEmpty() else ""
            byHost.ifBlank { byIp }
        },
        onHostAuthenticated = { info ->
            val existing = prefs.findHostProfile(hostId = info.hostId, ip = info.ip)
            val isTailscalePeer = !info.tailscaleIp.isNullOrBlank() && info.ip == info.tailscaleIp
            prefs.upsertHostProfile(
                HostProfile(
                    id = info.hostId,
                    name = info.hostName,
                    targetOs = existing?.targetOs ?: TargetOs.WINDOWS,
                    btAddress = existing?.btAddress.orEmpty(),
                    btDescriptorProfile = existing?.btDescriptorProfile ?: prefs.currentSettings().descriptorProfile,
                    lanIp = if (isTailscalePeer) existing?.lanIp.orEmpty() else info.ip,
                    tailscaleIp = info.tailscaleIp ?: existing?.tailscaleIp.orEmpty(),
                    port = info.port,
                    wolMac = existing?.wolMac.orEmpty(),
                    tofuFingerprint = info.fingerprint ?: existing?.tofuFingerprint.orEmpty(),
                    authToken = info.authToken ?: existing?.authToken.orEmpty(),
                )
            )
            appendLog(
                "HOST",
                "Saved profile '${info.hostName}' (${if (info.encrypted) "E2E" else "plain"}${if (!info.authToken.isNullOrBlank()) ", token saved" else ""})",
            )
        },
        onAuthTokenInvalidated = { hostId, ip ->
            prefs.clearHostAuthToken(hostId = hostId, ip = ip)
            appendLog("HOST", "Cleared stale auth token")
        },
        onPassiveHostDiscovered = { host ->
            mergeDiscoveredHost(host)
        },
        onTelemetryReceived = ::handleTelemetry,
        onClipboardReceived = { text ->
            _pcClipboardText.value = text
        },
        log = { appendLog("WIFI", it) },
    )

    val usb: UsbAdbTransport = UsbAdbTransport(
        portProvider = { prefs.currentSettings().usbPort },
        pinProvider = { prefs.currentSettings().savedPin },
        deviceIdProvider = { prefs.deviceId },
        authTokenProvider = { hostId, ip ->
            prefs.findHostProfile(hostId = hostId, ip = ip)?.authToken
        },
        expectedFingerprintProvider = { hostId, ip ->
            val byHost = if (!hostId.isNullOrBlank()) prefs.findHostProfile(hostId = hostId, ip = null)?.tofuFingerprint?.trim().orEmpty() else ""
            val byIp = if (ip.isNotBlank()) prefs.findHostProfile(hostId = null, ip = ip)?.tofuFingerprint?.trim().orEmpty() else ""
            byHost.ifBlank { byIp }
        },
        onHostAuthenticated = { info ->
            val existing = prefs.findHostProfile(hostId = info.hostId, ip = info.ip)
            prefs.upsertHostProfile(
                HostProfile(
                    id = info.hostId,
                    name = info.hostName,
                    targetOs = existing?.targetOs ?: TargetOs.WINDOWS,
                    btAddress = existing?.btAddress.orEmpty(),
                    btDescriptorProfile = existing?.btDescriptorProfile ?: prefs.currentSettings().descriptorProfile,
                    lanIp = existing?.lanIp.orEmpty(),
                    tailscaleIp = info.tailscaleIp ?: existing?.tailscaleIp.orEmpty(),
                    port = existing?.port ?: prefs.currentSettings().wifiPort,
                    wolMac = existing?.wolMac.orEmpty(),
                    tofuFingerprint = info.fingerprint ?: existing?.tofuFingerprint.orEmpty(),
                    authToken = info.authToken ?: existing?.authToken.orEmpty(),
                )
            )
            appendLog("HOST", "Saved USB host '${info.hostName}' (E2E)")
        },
        onAuthTokenInvalidated = { hostId, ip ->
            prefs.clearHostAuthToken(hostId = hostId, ip = ip)
            appendLog("HOST", "Cleared stale USB auth token")
        },
        onTelemetryReceived = ::handleTelemetry,
        onClipboardReceived = { text ->
            _pcClipboardText.value = text
        },
        log = { appendLog("USB", it) },
    )

    val usbAoa: UsbAoaTransport = UsbAoaTransport(
        context = appContext,
        onTelemetryReceived = ::handleTelemetry,
        onClipboardReceived = { text ->
            _pcClipboardText.value = text
        },
        log = { appendLog("USB-AOA", it) },
    )

    private val _usbSubMode = MutableStateFlow(UsbSubMode.AOA)
    val usbSubMode: StateFlow<UsbSubMode> = _usbSubMode.asStateFlow()

    val pendingApproval: StateFlow<PendingPairApproval?> = wifi.pendingApproval

    val batteryMonitor: BatteryMonitor = BatteryMonitor(appContext)
    val batteryLevel: StateFlow<Int> = batteryMonitor.level

    private val _activeMode = MutableStateFlow(TransportMode.BLUETOOTH_HID)
    val activeMode: StateFlow<TransportMode> = _activeMode.asStateFlow()

    override val mode: TransportMode
        get() = _activeMode.value

    private val _status = MutableStateFlow(bluetooth.status.value)
    override val status: StateFlow<TransportStatus> = _status.asStateFlow()

    init {
        batteryMonitor.start()
        bluetooth.setLogCallback { appendLog("BT", it) }
        // passive LAN beacons will start lazily when switching to WIFI_UDP.
        appendLog("HUB", "ConnectionHub initialized (BT HID default)")

        // Forward status updates from whichever transport is currently active.
        scope.launch { bluetooth.status.collect { if (_activeMode.value == TransportMode.BLUETOOTH_HID) onStatusUpdate(it) } }
        scope.launch { wifi.status.collect { if (_activeMode.value == TransportMode.WIFI_UDP) onStatusUpdate(it) } }
        scope.launch { usb.status.collect { if (_activeMode.value == TransportMode.USB_ADB && _usbSubMode.value == UsbSubMode.ADB) onStatusUpdate(it) } }
        scope.launch { usbAoa.status.collect { if (_activeMode.value == TransportMode.USB_ADB && _usbSubMode.value == UsbSubMode.AOA) onStatusUpdate(it) } }

        // Forward battery updates to the active transport whenever the level changes.
        scope.launch {
            batteryMonitor.level.collect { lvl ->
                if (_status.value.state == LinkState.CONNECTED) {
                    activeTransport().sendBattery(lvl)
                }
            }
        }
    }

    private fun handleTelemetry(telemetry: WireMessage.Telemetry) {
        val app = telemetry.app?.trim().orEmpty()
        if (app.isNotEmpty()) {
            _foregroundAppName.value = app
            val matched = PerAppMacroProfiles.matchForProcess(app)
            if (_activeAppProfile.value?.id != matched?.id) {
                _activeAppProfile.value = matched
                if (matched != null) {
                    appendLog("DECK", "Auto-switched macro profile -> ${matched.label} ($app)")
                }
            }
        }
    }

    private fun mergeDiscoveredHost(host: DiscoveredHost) {
        var isNew = false
        _discoveredHosts.update { existing ->
            val current = existing.toMutableList()
            // Key by (ip, port) so a spoofed announce carrying another PC's hostId cannot evict it.
            val idx = current.indexOfFirst { it.ip == host.ip && it.port == host.port }
            if (idx >= 0) {
                current[idx] = host
            } else {
                current.add(0, host)
                if (current.size > MAX_DISCOVERED_HOSTS) {
                    current.removeAt(current.lastIndex)
                }
                isNew = true
            }
            current
        }
        if (isNew) {
            appendLog("WIFI", "Discovered nearby PC: ${host.name}")
        }
    }

    private fun onStatusUpdate(next: TransportStatus) {
        val wasConnected = _status.value.state == LinkState.CONNECTED
        _status.value = next
        if (!wasConnected && next.state == LinkState.CONNECTED) {
            activeTransport().sendBattery(batteryMonitor.level.value)
        }
        if (_activeMode.value == TransportMode.WIFI_UDP) {
            if (next.state == LinkState.CONNECTED) {
                // Pause passive LAN beacon/mDNS/MulticastLock while actively connected to reduce Wi-Fi contention.
                wifi.stopPassiveDiscovery()
            } else if (wasConnected && next.state != LinkState.CONNECTING) {
                wifi.startPassiveDiscovery(prefs.currentSettings().wifiPort)
            }
        }
    }

    private fun activeUsbTransport(): FlipPadTransport = when (_usbSubMode.value) {
        UsbSubMode.AOA -> usbAoa
        UsbSubMode.ADB -> usb
    }

    private fun activeTransport(): FlipPadTransport = when (_activeMode.value) {
        TransportMode.BLUETOOTH_HID -> bluetooth
        TransportMode.WIFI_UDP -> wifi
        TransportMode.USB_ADB -> activeUsbTransport()
    }

    fun setUsbSubMode(subMode: UsbSubMode) {
        val prev = _usbSubMode.value
        if (prev == subMode) return
        when (prev) {
            UsbSubMode.AOA -> usbAoa.disconnect()
            UsbSubMode.ADB -> usb.disconnect()
        }
        _usbSubMode.value = subMode
        if (_activeMode.value == TransportMode.USB_ADB) {
            _status.value = activeUsbTransport().status.value
        }
        appendLog("HUB", "Switched USB sub-mode -> ${subMode.label}")
    }

    fun onUsbAccessoryAttached(accessory: UsbAccessory?) {
        setUsbSubMode(UsbSubMode.AOA)
        switchMode(TransportMode.USB_ADB)
        if (accessory != null) {
            usbAoa.onAccessoryAttached(accessory)
        } else {
            usbAoa.connect(null)
        }
    }

    fun sendMotion(tsUs: Long, axG: Float, ayG: Float, azG: Float, gxDps: Float, gyDps: Float, gzDps: Float) {
        when (_activeMode.value) {
            TransportMode.WIFI_UDP -> wifi.sendMotion(tsUs, axG, ayG, azG, gxDps, gyDps, gzDps)
            TransportMode.USB_ADB -> when (_usbSubMode.value) {
                UsbSubMode.AOA -> usbAoa.sendMotion(tsUs, axG, ayG, azG, gxDps, gyDps, gzDps)
                UsbSubMode.ADB -> usb.sendMotion(tsUs, axG, ayG, azG, gxDps, gyDps, gzDps)
            }
            TransportMode.BLUETOOTH_HID -> Unit
        }
    }

    fun switchMode(newMode: TransportMode) {
        synchronized(modeLock) {
            val prevMode = _activeMode.value
            if (prevMode == newMode) return
            // Cleanly release/disconnect outgoing transport so no held keys or stale sessions linger
            when (prevMode) {
                TransportMode.WIFI_UDP -> {
                    wifi.disconnect()
                    if (!bluetooth.isRegistered.value) {
                        BluetoothHidService.stop(appContext)
                    }
                }
                TransportMode.USB_ADB -> {
                    usb.disconnect()
                    usbAoa.disconnect()
                }
                TransportMode.BLUETOOTH_HID -> {
                    bluetooth.releaseAllInputs()
                }
            }
            _activeMode.value = newMode
            _status.value = when (newMode) {
                TransportMode.BLUETOOTH_HID -> bluetooth.status.value
                TransportMode.WIFI_UDP -> wifi.status.value
                TransportMode.USB_ADB -> activeUsbTransport().status.value
            }
            if (newMode == TransportMode.WIFI_UDP) {
                wifi.startPassiveDiscovery(prefs.currentSettings().wifiPort)
            } else {
                wifi.stopPassiveDiscovery()
            }
            appendLog("HUB", "Switched transport -> $newMode")
        }
    }

    fun scanLan() {
        if (!_isScanning.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                val hosts = wifi.scanLan(port = prefs.currentSettings().wifiPort)
                for (h in hosts) mergeDiscoveredHost(h)
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun connectHost(host: DiscoveredHost) {
        prefs.updateSettings { cur ->
            cur.copy(
                savedWifiHost = host.ip,
                savedTailscaleIp = host.tailscaleIp ?: cur.savedTailscaleIp,
                wifiPort = host.port,
            )
        }
        // Do NOT persist/pre-pin unauthenticated LAN announce fingerprints here!
        // Trust is established and persisted only in onHostAuthenticated after ECDSA verification.
        val existing = prefs.findHostProfile(hostId = host.hostId, ip = host.ip)
        switchMode(TransportMode.WIFI_UDP)
        wifi.connect("${host.ip}:${host.port}", expectedHostId = existing?.id)
    }

    fun connectProfile(profile: HostProfile) {
        val targetIp = profile.lanIp.ifBlank { profile.tailscaleIp }
        if (targetIp.isBlank()) return
        prefs.updateSettings { cur ->
            cur.copy(
                savedWifiHost = profile.lanIp.ifBlank { cur.savedWifiHost },
                savedTailscaleIp = profile.tailscaleIp.ifBlank { cur.savedTailscaleIp },
                wifiPort = profile.port,
                savedWolMac = profile.wolMac.ifBlank { cur.savedWolMac },
                targetOs = profile.targetOs,
            )
        }
        switchMode(TransportMode.WIFI_UDP)
        wifi.connect("$targetIp:${profile.port}", expectedHostId = profile.id)
    }

    override fun connect(target: String?) {
        activeTransport().connect(target)
    }

    override fun disconnect() {
        activeTransport().disconnect()
    }

    override fun sendMouse(state: MouseState) {
        activeTransport().sendMouse(state)
    }

    override fun sendKeyboard(payload: KeyEventPayload) {
        activeTransport().sendKeyboard(payload)
    }

    override fun sendConsumer(control: ConsumerControl?) {
        activeTransport().sendConsumer(control)
    }

    override fun sendGamepad(state: GamepadState) {
        activeTransport().sendGamepad(state)
    }

    override fun sendBattery(percent: Int) {
        activeTransport().sendBattery(percent)
    }

    fun clearPcClipboard() {
        _pcClipboardText.value = null
    }

    fun requestPcClipboard() {
        when (_activeMode.value) {
            TransportMode.WIFI_UDP -> wifi.requestPcClipboard()
            TransportMode.USB_ADB -> when (_usbSubMode.value) {
                UsbSubMode.AOA -> usbAoa.requestPcClipboard()
                UsbSubMode.ADB -> usb.requestPcClipboard()
            }
            TransportMode.BLUETOOTH_HID -> Unit
        }
    }

    fun pushPcClipboard(text: String) {
        if (text.isEmpty()) return
        when (_activeMode.value) {
            TransportMode.WIFI_UDP -> wifi.pushPcClipboard(text)
            TransportMode.USB_ADB -> when (_usbSubMode.value) {
                UsbSubMode.AOA -> usbAoa.pushPcClipboard(text)
                UsbSubMode.ADB -> usb.pushPcClipboard(text)
            }
            TransportMode.BLUETOOTH_HID -> Unit
        }
    }

    override suspend fun sendText(text: String) {
        activeTransport().sendText(text)
    }

    override suspend fun sendMacro(steps: List<MacroStep>, chordIntervalMs: Long) {
        val interval = if (chordIntervalMs == ChordScheduler.DEFAULT_INTERVAL_MS) {
            prefs.currentSettings().chordIntervalMs
        } else {
            chordIntervalMs
        }
        executeMacroSteps(activeTransport(), steps, interval)
    }

    /**
     * Sends a Deck system command across whichever transport is active.
     * On Wi-Fi/USB, the 11 commands in [DeckCommandFallback.NATIVE_SYSTEM_COMMANDS] are sent
     * as native `{"t":"system","cmd":"..."}` frames; all other commands (such as `prev`,
     * `play_pause`, `next`, `close_tab`, `new_tab`) route through [DeckCommandFallback.resolve]
     * as ConsumerControl or OS-aware keyboard chords/macros. On Bluetooth HID, every command
     * routes through [DeckCommandFallback.resolve].
     */
    fun sendSystemCommand(cmd: String) {
        val normalized = DeckCommandFallback.normalize(cmd)
        val mode = _activeMode.value
        if (mode != TransportMode.BLUETOOTH_HID && DeckCommandFallback.isNativeSystemCommand(normalized)) {
            when (mode) {
                TransportMode.WIFI_UDP -> wifi.sendSystemCommand(normalized)
                TransportMode.USB_ADB -> when (_usbSubMode.value) {
                    UsbSubMode.AOA -> usbAoa.sendSystemCommand(normalized)
                    UsbSubMode.ADB -> usb.sendSystemCommand(normalized)
                }
                TransportMode.BLUETOOTH_HID -> Unit
            }
            return
        }

        val transport = activeTransport()
        val settings = prefs.currentSettings()
        val fallback = DeckCommandFallback.resolve(normalized, settings.targetOs)
        if (fallback == null) {
            appendLog("DECK", "No fallback mapping for command: $cmd")
            return
        }
        scope.launch {
            val interval = ChordScheduler.clampInterval(settings.chordIntervalMs)
            when (fallback) {
                is DeckCommandFallback.Action.Consumer -> {
                    transport.sendConsumer(fallback.control)
                    try {
                        delay(interval.coerceAtLeast(18L))
                    } finally {
                        transport.sendConsumer(null)
                    }
                }
                is DeckCommandFallback.Action.Chord -> {
                    ChordScheduler.sendChord(
                        fallback.modifiers,
                        fallback.usages,
                        interval,
                    ) { mod, keys ->
                        transport.sendKeyboard(KeyEventPayload(mod, keys))
                    }
                }
                is DeckCommandFallback.Action.Steps -> {
                    executeMacroSteps(transport, fallback.steps, interval)
                }
            }
        }
    }

    fun appendLog(tag: String, message: String) {
        synchronized(logLock) {
            val stamp = timeFormat.format(Date())
            val entry = "$stamp [$tag] $message"
            if (logBuffer.size >= MAX_LOG_LINES) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(entry)
            _diagnosticsLog.value = logBuffer.toList()
        }
    }

    fun clearDiagnostics() {
        synchronized(logLock) {
            logBuffer.clear()
            _diagnosticsLog.value = emptyList()
        }
    }

    fun release() {
        batteryMonitor.stop()
        wifi.release()
        usb.release()
        usbAoa.release()
        scope.cancel()
    }

    companion object {
        const val MAX_LOG_LINES: Int = 200
        private const val MAX_DISCOVERED_HOSTS: Int = 64
    }
}
