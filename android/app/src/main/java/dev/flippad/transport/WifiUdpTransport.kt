package dev.flippad.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.FlipPadTransport
import dev.flippad.domain.GamepadState
import dev.flippad.domain.KeyEventPayload
import dev.flippad.domain.LinkState
import dev.flippad.domain.MacroStep
import dev.flippad.domain.MouseState
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class AuthenticatedHostInfo(
    val hostId: String,
    val hostName: String,
    val ip: String,
    val port: Int,
    val tailscaleIp: String?,
    val fingerprint: String?,
    val authToken: String?,
    val encrypted: Boolean,
)

data class PendingPairApproval(
    val hostName: String,
    val verifyCode: String,
    val timeoutSec: Int = 30,
)

/**
 * Low-latency UDP transport for zero-Tailscale Wi-Fi LAN and direct Tailscale (`100.x.y.z`) peers.
 * Performs P-256 ECDH + AES-256-GCM authenticated handshake with TOFU/QR fingerprint pinning and
 * persistent authToken support, 2-second RTT heartbeat, passive UDP beacon + NsdManager mDNS
 * discovery under WifiManager.MulticastLock, and ConnectivityManager.NetworkCallback auto-reconnect.
 */
class WifiUdpTransport(
    private val hostProvider: () -> String,
    private val pinProvider: () -> String,
    private val portProvider: () -> Int = { DiscoveredHost.DEFAULT_WIRE_PORT },
    private val context: Context? = null,
    private val deviceIdProvider: () -> String = { "flippad-android" },
    private val authTokenProvider: (hostId: String?, ip: String) -> String? = { _, _ -> null },
    private val expectedFingerprintProvider: (hostId: String?, ip: String) -> String? = { _, _ -> null },
    private val onHostAuthenticated: (AuthenticatedHostInfo) -> Unit = {},
    private val onAuthTokenInvalidated: (hostId: String?, ip: String) -> Unit = { _, _ -> },
    private val onPassiveHostDiscovered: (DiscoveredHost) -> Unit = {},
    private val onTelemetryReceived: (WireMessage.Telemetry) -> Unit = {},
    private val onClipboardReceived: (String) -> Unit = {},
    private val log: (String) -> Unit = {},
) : FlipPadTransport {

    constructor(
        hostProvider: () -> String,
        pinProvider: () -> String,
        port: Int,
        log: (String) -> Unit = {},
    ) : this(hostProvider = hostProvider, pinProvider = pinProvider, portProvider = { port }, log = log)

    override val mode: TransportMode = TransportMode.WIFI_UDP

    private val _status = MutableStateFlow(
        TransportStatus(
            mode = TransportMode.WIFI_UDP,
            state = LinkState.IDLE,
            label = "Wi-Fi idle",
        )
    )
    override val status: StateFlow<TransportStatus> = _status.asStateFlow()

    private val _pendingApproval = MutableStateFlow<PendingPairApproval?>(null)
    val pendingApproval: StateFlow<PendingPairApproval?> = _pendingApproval.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "FlipPad-WifiTx").apply { isDaemon = true }
    }

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var targetAddress: InetAddress? = null

    @Volatile
    private var targetHostRaw: String = ""

    @Volatile
    private var targetHostId: String? = null

    @Volatile
    private var lastSentAuthToken: Boolean = false

    @Volatile
    private var lastSentPin: Boolean = false

    @Volatile
    private var lastRequestedTarget: String? = null

    @Volatile
    private var targetPort: Int = DiscoveredHost.DEFAULT_WIRE_PORT

    @Volatile
    private var connectedHostName: String? = null

    @Volatile
    private var wantConnected: Boolean = false

    @Volatile
    private var cryptoSession: FlipPadCryptoSession? = null
    @Volatile
    private var pendingPhase2Auth: Boolean = false
    private val lastRekeyMs = AtomicLong(0L)
    private val lastHelloSentMs = AtomicLong(0L)
    private val rateLimitedUntilMs = AtomicLong(0L)

    private val txLock = Any()
    private val lastRxMs = AtomicLong(0L)
    private val pendingPingTs = AtomicLong(0L)
    private val heartbeatTick = AtomicInteger(0)

    // Lock-free latest-state gamepad conflation + 25Hz steady hold keepalive + 3x release burst
    private val latestGamepadState = AtomicReference(GamepadState.NEUTRAL)
    private val gamepadDirty = AtomicBoolean(false)
    private val gamepadReleaseBurst = AtomicInteger(0)
    private val gamepadSeq = AtomicLong(0L)
    private val gamepadWake = Channel<Unit>(Channel.CONFLATED)

    // Coalescing mouse queue (merges rapid deltas while preserving exact button transitions)
    private val mouseLock = Any()
    private val mouseEdgeQueue = ArrayDeque<WireMessage.Mouse>()
    private var pendingMouseDx = 0
    private var pendingMouseDy = 0
    private var pendingMouseWheel = 0
    private var pendingMousePan = 0
    private var pendingMouseButtons = 0
    private var hasPendingMouse = false
    private var mouseFlushQueued = false
    private val lastMotionTxUs = AtomicLong(0L)

    private var rxJob: Job? = null
    private var heartbeatJob: Job? = null
    private var connectJob: Job? = null
    private var gamepadPumpJob: Job? = null
    private var lowLatencyWifiLock: WifiManager.WifiLock? = null

    // Passive zero-Tailscale LAN discovery state (UDP beacon listener + NsdManager + MulticastLock)
    private var passiveBeaconJob: Job? = null

    @Volatile
    private var passiveBeaconSocket: DatagramSocket? = null
    private var passiveMulticastLock: WifiManager.MulticastLock? = null
    private var nsdManager: NsdManager? = null
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null

    // Wi-Fi network change auto-reconnect callback
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        registerNetworkCallback()
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    override fun connect(target: String?) {
        connect(target = target, expectedHostId = null)
    }

    fun connect(target: String?, expectedHostId: String?) {
        lastRequestedTarget = target
        targetHostId = expectedHostId?.trim()?.takeIf { it.isNotEmpty() }
        lastSentAuthToken = false
        lastSentPin = false
        val rawHost = (target?.takeIf { it.isNotBlank() } ?: hostProvider()).trim()
        if (rawHost.isEmpty()) {
            _status.value = TransportStatus(
                mode = mode,
                state = LinkState.ERROR,
                label = "No host IP",
                detail = "Enter a PC LAN or Tailscale IP, or scan LAN.",
            )
            return
        }

        val (host, parsedPort) = parseHostPort(rawHost, portProvider())
        wantConnected = true
        stopLoopsOnly()

        cryptoSession = runCatching { FlipPadCryptoSession() }.getOrElse { err ->
            log("Wi-Fi crypto init failed: ${err.message ?: err.javaClass.simpleName}")
            _status.value = TransportStatus(
                mode = mode,
                state = LinkState.ERROR,
                label = "Crypto error",
                detail = "Could not initialize P-256 session key",
            )
            return
        }
        pendingPhase2Auth = false
        targetHostRaw = host

        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.CONNECTING,
            label = "Connecting $host",
            detail = "UDP port $parsedPort",
        )
        log("Wi-Fi UDP connecting to $host:$parsedPort")

        connectJob = scope.launch {
            try {
                val resolved = InetAddress.getByName(host)
                if (resolved.isMulticastAddress || resolved.isAnyLocalAddress || resolved.hostAddress == "255.255.255.255") {
                    throw IllegalArgumentException("Broadcast or multicast IP is not allowed")
                }
                val sock = DatagramSocket().apply {
                    soTimeout = SOCKET_TIMEOUT_MS
                    runCatching { sendBufferSize = 16384 }
                }
                socket = sock
                targetAddress = resolved
                targetPort = parsedPort
                lastRxMs.set(nowMs())
                lastHelloSentMs.set(0L)
                rateLimitedUntilMs.set(0L)
                pendingPingTs.set(0L)
                heartbeatTick.set(0)
                lowLatencyWifiLock = acquireLowLatencyWifiLock()

                startRxLoop(sock)
                startHeartbeatLoop(host, parsedPort)
                startGamepadPump(sock, resolved, parsedPort)
                sendHello()
            } catch (t: Throwable) {
                if (!wantConnected) return@launch
                val msg = t.message ?: t.javaClass.simpleName
                log("Wi-Fi connect error: $msg")
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.ERROR,
                    label = "Wi-Fi error",
                    detail = msg,
                )
            }
        }
    }

    override fun disconnect() {
        // Best-effort release-all flush asynchronously without blocking Main thread!
        val sock = socket
        val addr = targetAddress
        val port = targetPort
        val needsRelease = _status.value.state == LinkState.CONNECTED && sock != null && addr != null
        wantConnected = false
        _pendingApproval.value = null
        targetHostId = null
        lastSentAuthToken = false
        lastSentPin = false
        pendingPhase2Auth = false
        if (needsRelease && !sendExecutor.isShutdown) {
            // Detach loops first while closing socket after release flush completes on executor
            connectJob?.cancel()
            rxJob?.cancel()
            heartbeatJob?.cancel()
            gamepadPumpJob?.cancel()
            connectJob = null
            rxJob = null
            heartbeatJob = null
            gamepadPumpJob = null
            latestGamepadState.set(GamepadState.NEUTRAL)
            gamepadDirty.set(false)
            gamepadReleaseBurst.set(0)
            clearMouseQueue()
            releaseWifiLock(lowLatencyWifiLock)
            lowLatencyWifiLock = null
            val releaseSession = cryptoSession
            socket = null
            cryptoSession = null
            connectedHostName = null
            val submitted = runCatching {
                sendExecutor.execute {
                    try {
                        if (releaseSession != null && releaseSession.isEstablished()) {
                            sendPacketWithSession(sock, addr, port, WireMessage.Mouse(), releaseSession)
                            sendPacketWithSession(sock, addr, port, WireMessage.Key(), releaseSession)
                            sendPacketWithSession(sock, addr, port, WireMessage.Gamepad(seq = gamepadSeq.incrementAndGet()), releaseSession)
                        }
                    } finally {
                        runCatching { sock.close() }
                    }
                }
            }.isSuccess
            if (!submitted) {
                runCatching { sock.close() }
            }
        } else {
            stopLoopsOnly()
            cryptoSession = null
            connectedHostName = null
        }
        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.IDLE,
            label = "Wi-Fi idle",
        )
        log("Wi-Fi UDP disconnected")
    }

    fun sendSystemCommand(cmd: String) {
        sendMessageAsync(WireMessage.SystemCmd(cmd))
    }

    fun requestTelemetry() {
        sendMessageAsync(WireMessage.Telemetry())
    }

    fun requestPcClipboard() {
        sendMessageAsync(WireMessage.ClipGet)
    }

    fun pushPcClipboard(text: String) {
        if (text.isNotEmpty()) {
            sendMessageAsync(WireMessage.ClipSet(text))
        }
    }

    override fun sendMouse(state: MouseState) {
        val sock = socket ?: return
        val addr = targetAddress ?: return
        val port = targetPort
        if (sendExecutor.isShutdown) return
        val shouldSchedule = synchronized(mouseLock) {
            if (hasPendingMouse && state.buttons != pendingMouseButtons) {
                while (hasPendingMouse) {
                    if (mouseEdgeQueue.size >= 64) {
                        mouseEdgeQueue.removeFirst()
                    }
                    mouseEdgeQueue.addLast(drainPendingMouseLocked())
                }
            }
            if (!hasPendingMouse) {
                pendingMouseDx = state.dx
                pendingMouseDy = state.dy
                pendingMouseWheel = state.wheel
                pendingMousePan = state.pan
                pendingMouseButtons = state.buttons
                hasPendingMouse = true
            } else {
                pendingMouseDx += state.dx
                pendingMouseDy += state.dy
                pendingMouseWheel += state.wheel
                pendingMousePan += state.pan
                pendingMouseButtons = state.buttons
            }
            if (!mouseFlushQueued) {
                mouseFlushQueued = true
                true
            } else {
                false
            }
        }
        if (shouldSchedule) {
            runCatching { sendExecutor.execute { flushMouseQueue(sock, addr, port) } }
                .onFailure {
                    synchronized(mouseLock) { mouseFlushQueued = false }
                }
        }
    }

    fun sendMotion(
        tsUs: Long,
        axG: Float,
        ayG: Float,
        azG: Float,
        gxDps: Float,
        gyDps: Float,
        gzDps: Float,
    ) {
        if (_status.value.state != LinkState.CONNECTED) return
        val effectiveTs = if (tsUs > 0L) tsUs else System.nanoTime() / 1_000L
        val prev = lastMotionTxUs.get()
        if (prev > 0L && effectiveTs >= prev && (effectiveTs - prev) < MOTION_MIN_INTERVAL_US) {
            return
        }
        if (!lastMotionTxUs.compareAndSet(prev, effectiveTs)) return
        sendMessageAsync(WireMessage.Motion(effectiveTs, axG, ayG, azG, gxDps, gyDps, gzDps))
    }

    override fun sendKeyboard(payload: KeyEventPayload) {
        sendMessageAsync(payload.toWireMessage())
    }

    override fun sendConsumer(control: ConsumerControl?) {
        sendMessageAsync(control.toWireMessage())
    }

    override fun sendGamepad(state: GamepadState) {
        val prev = latestGamepadState.getAndSet(state)
        val buttonReleased = (prev.buttons and state.buttons.inv()) != 0
        val dpadReleased = (prev.dpadX != 0 && state.dpadX == 0) || (prev.dpadY != 0 && state.dpadY == 0)
        if (state == GamepadState.NEUTRAL || buttonReleased || dpadReleased) {
            // Send 3 redundant snapshots (0ms, 16ms, 32ms) so a dropped UDP packet never leaves a key stuck
            gamepadReleaseBurst.set(3)
        }
        gamepadDirty.set(true)
        gamepadWake.trySend(Unit)
    }

    override fun sendBattery(percent: Int) {
        sendMessageAsync(WireMessage.Battery(percent.coerceIn(0, 100)))
    }

    override suspend fun sendText(text: String) {
        if (text.isEmpty()) return
        withContext(Dispatchers.IO) {
            sendMessageBlocking(WireMessage.Text(text))
        }
    }

    override suspend fun sendMacro(steps: List<MacroStep>, chordIntervalMs: Long) {
        executeMacroSteps(this, steps, chordIntervalMs)
    }

    /**
     * Starts passive zero-Tailscale nearby discovery:
     * 1. Acquires a WifiManager.MulticastLock so Android delivers UDP broadcast/multicast packets.
     * 2. Listens for the Windows companion's 2.5s `announce` UDP beacons on [port].
     * 3. Registers an NsdManager mDNS listener for `_flippad._udp.` services.
     */
    fun startPassiveDiscovery(port: Int = portProvider()) {
        if (passiveBeaconJob?.isActive == true) return
        passiveMulticastLock = acquireMulticastLock("FlipPad-PassiveBeacon")
        startNsdDiscovery()

        passiveBeaconJob = scope.launch {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = SOCKET_TIMEOUT_MS
                    bind(InetSocketAddress(port))
                }
                passiveBeaconSocket = sock
                log("Passive LAN beacon listener active on UDP:$port")
                val buf = ByteArray(4096)
                while (isActive && !sock.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                        val msg = WireCodec.decodeBytes(pkt.data, pkt.offset, pkt.length)
                        if (msg is WireMessage.Announce) {
                            announceToHost(msg, pkt.address.hostAddress)?.let { host ->
                                onPassiveHostDiscovered(host)
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        // Loop cleanly to honor coroutine cancellation.
                    }
                }
            } catch (t: Throwable) {
                if (isActive) {
                    log("Passive beacon listener note: ${t.message ?: t.javaClass.simpleName}")
                }
            } finally {
                try {
                    sock?.close()
                } catch (_: Throwable) {
                }
                if (passiveBeaconSocket === sock) passiveBeaconSocket = null
            }
        }
    }

    fun stopPassiveDiscovery() {
        passiveBeaconJob?.cancel()
        passiveBeaconJob = null
        try {
            passiveBeaconSocket?.close()
        } catch (_: Throwable) {
        }
        passiveBeaconSocket = null
        stopNsdDiscovery()
        releaseMulticastLock(passiveMulticastLock)
        passiveMulticastLock = null
    }

    /**
     * Broadcasts a `discover` datagram on 255.255.255.255 and every active IPv4 subnet broadcast
     * address under a temporary WifiManager.MulticastLock, collecting `announce` replies for [timeoutMs].
     */
    suspend fun scanLan(
        timeoutMs: Long = 1_500L,
        port: Int = portProvider(),
    ): List<DiscoveredHost> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, DiscoveredHost>()
        var scanSocket: DatagramSocket? = null
        val scanLock = acquireMulticastLock("FlipPad-LanScan")
        try {
            scanSocket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 250
            }
            val payload = WireCodec.encodeBytes(WireMessage.Discover)
            val targets = collectBroadcastAddresses()
            for (addr in targets) {
                try {
                    scanSocket.send(DatagramPacket(payload, payload.size, addr, port))
                } catch (_: Throwable) {
                    // Skip unreachable interface broadcasts.
                }
            }
            log("LAN scan sent to ${targets.joinToString { it.hostAddress ?: "?" }}:$port")

            val buf = ByteArray(4096)
            val deadline = nowMs() + timeoutMs
            while (nowMs() < deadline) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    scanSocket.receive(pkt)
                    val msg = WireCodec.decodeBytes(pkt.data, pkt.offset, pkt.length)
                    if (msg is WireMessage.Announce) {
                        announceToHost(msg, pkt.address.hostAddress)?.let { host ->
                            found["${host.ip}:${host.port}"] = host
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline.
                }
            }
        } catch (t: Throwable) {
            log("LAN scan error: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            try {
                scanSocket?.close()
            } catch (_: Throwable) {
            }
            releaseMulticastLock(scanLock)
        }
        val list = found.values.toList()
        log("LAN scan found ${list.size} host(s)")
        list
    }

    fun release() {
        disconnect()
        stopPassiveDiscovery()
        unregisterNetworkCallback()
        sendExecutor.shutdown()
        runCatching { sendExecutor.awaitTermination(200, TimeUnit.MILLISECONDS) }
        sendExecutor.shutdownNow()
        scope.cancel()
    }

    private fun announceToHost(msg: WireMessage.Announce, senderIp: String?): DiscoveredHost? {
        // Prefer real UDP packet source IP over self-reported payload IP to prevent spoofed redirection
        val ip = senderIp?.takeIf { it.isNotBlank() } ?: msg.ip
        if (ip.isEmpty()) return null
        return DiscoveredHost(
            name = msg.hostName,
            ip = ip,
            port = msg.port.coerceIn(1, 65535),
            os = msg.os,
            tailscaleIp = msg.tailscaleIp,
            pinRequired = msg.pinRequired,
            hostId = msg.hostId,
            fingerprint = msg.fp,
            encSupported = msg.encSupported,
            webPort = msg.webPort,
        )
    }

    private fun startRxLoop(sock: DatagramSocket) {
        rxJob = scope.launch {
            val buf = ByteArray(65_507)
            while (isActive && wantConnected && socket === sock && !sock.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(pkt)
                    val expectedAddr = targetAddress
                    if (expectedAddr != null && (pkt.address != expectedAddr || pkt.port != targetPort)) {
                        continue
                    }
                    val msg = decodeIncomingDatagram(pkt.data, pkt.offset, pkt.length) ?: continue
                    lastRxMs.set(nowMs())
                    handleIncoming(msg)
                } catch (_: SocketTimeoutException) {
                    // Expected for prompt cancellation.
                } catch (t: Throwable) {
                    if (wantConnected && socket === sock && !sock.isClosed) {
                        log("Wi-Fi rx error: ${t.message ?: t.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private fun decodeIncomingDatagram(data: ByteArray, offset: Int, length: Int): WireMessage? {
        if (length <= 0) return null
        val rawStr = String(data, offset, length, StandardCharsets.UTF_8)
        val rawObj = try {
            JSONObject(rawStr)
        } catch (_: Throwable) {
            return null
        }
        val msgType = rawObj.optString("t")
        val session = cryptoSession
        if (msgType == WireMessage.TYPE_ENC) {
            if (session == null || !session.isEstablished()) {
                log("Wi-Fi ignored encrypted frame before session ready")
                return null
            }
            return try {
                val decrypted = session.decryptEnvelope(rawObj)
                WireCodec.decodeJson(decrypted)
            } catch (t: Throwable) {
                log("Wi-Fi decrypt rejected: ${t.message ?: t.javaClass.simpleName}")
                null
            }
        }
        // Reject ALL plaintext frames once an encrypted session is established!
        if (session != null && session.isEstablished()) {
            log("Wi-Fi dropped plaintext '$msgType' frame on established encrypted session")
            return null
        }
        val allowedPreSession = msgType == WireMessage.TYPE_ECDH_READY ||
            msgType == WireMessage.TYPE_ERROR ||
            msgType == WireMessage.TYPE_PAIR_REJECTED
        if (!allowedPreSession) {
            log("Wi-Fi dropped unexpected plaintext '$msgType' frame before ECDH completion")
            return null
        }
        return WireCodec.decodeJson(rawObj)
    }

    private fun startHeartbeatLoop(host: String, port: Int) {
        heartbeatJob = scope.launch {
            var retryDelayMs = 1_000L
            while (isActive && wantConnected) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (!wantConnected) break

                val now = nowMs()
                val rateUntil = rateLimitedUntilMs.get()
                if (rateUntil > now) {
                    continue
                }

                val activeApproval = _pendingApproval.value
                val timeoutLimit = if (activeApproval != null) activeApproval.timeoutSec.coerceIn(5, 300) * 1_000L else STALE_TIMEOUT_MS
                val sinceRx = now - lastRxMs.get()
                if (sinceRx > timeoutLimit) {
                    if (activeApproval != null) _pendingApproval.value = null
                    if (_status.value.state != LinkState.CONNECTING) {
                        log("Wi-Fi heartbeat timeout (${sinceRx}ms) — reconnecting $host:$port")
                    }
                    _status.value = TransportStatus(
                        mode = mode,
                        state = LinkState.CONNECTING,
                        label = "Reconnecting $host",
                        detail = "No reply for ${sinceRx / 1000}s",
                    )
                    val currentSession = cryptoSession
                    if (currentSession == null || currentSession.isEstablished()) {
                        cryptoSession = runCatching { FlipPadCryptoSession() }.getOrNull()
                    }
                    pendingPhase2Auth = false
                    sendHello()
                    delay(retryDelayMs)
                    retryDelayMs = (retryDelayMs * 2L).coerceAtMost(4_000L)
                    continue
                }
                if (activeApproval != null) continue
                retryDelayMs = 1_000L
                val ts = nowMs()
                pendingPingTs.set(ts)
                sendMessageBlocking(WireMessage.Ping(ts))

                // Poll active foreground app telemetry every ~4s while connected for PerAppMacroProfiles.
                if (_status.value.state == LinkState.CONNECTED && heartbeatTick.incrementAndGet() % 2 == 0) {
                    sendMessageBlocking(WireMessage.Telemetry())
                }
            }
        }
    }

    internal fun handleIncomingForTest(msg: WireMessage) = handleIncoming(msg)

    internal fun setCryptoSessionForTest(session: FlipPadCryptoSession?) {
        cryptoSession = session
    }

    private fun handleIncoming(msg: WireMessage) {
        when (msg) {
            is WireMessage.EcdhReady -> {
                val session = cryptoSession
                if (session == null || session.isEstablished()) {
                    log("Wi-Fi ignored unexpected ecdh_ready")
                    return
                }
                val serverPub = msg.pubKey?.trim().orEmpty()
                val serverFp = msg.fp?.trim().orEmpty()
                val idPub = msg.idPubKey?.trim().orEmpty()
                val ecdhSig = msg.ecdhSig?.trim().orEmpty()
                if (serverPub.isEmpty() || serverFp.isEmpty() || idPub.isEmpty() || ecdhSig.isEmpty()) {
                    failClosed("Encryption failed", "Host omitted ECDH key/signature")
                    return
                }
                // Never trust attacker-supplied msg.hostId for TOFU lookup!
                val expectedFp = expectedFingerprintProvider(targetHostId, targetHostRaw)?.trim().orEmpty()
                if (expectedFp.isNotEmpty() && !expectedFp.equals(serverFp, ignoreCase = true)) {
                    log("Wi-Fi TOFU fingerprint mismatch during ECDH setup")
                    failClosed("Fingerprint mismatch", "Host identity key changed — re-pair required")
                    return
                }
                val fpToCheck = expectedFp.ifEmpty { serverFp }
                val sigValid = FlipPadCryptoSession.verifyEcdhTranscript(
                    identityPubKeySpkiB64 = idPub,
                    expectedFingerprint = fpToCheck,
                    hostId = msg.hostId.orEmpty(),
                    clientPubKey = session.publicKeySpkiB64,
                    serverPubKey = serverPub,
                    sigB64 = ecdhSig,
                )
                if (!sigValid) {
                    log("Wi-Fi ECDH transcript signature invalid")
                    failClosed("Signature invalid", "Host ECDH key signature could not be verified")
                    return
                }
                val ecdhOk = runCatching {
                    session.establishFromPeerSpkiB64(serverPub)
                    session.isEstablished()
                }.getOrDefault(false)
                if (!ecdhOk) {
                    failClosed("Encryption failed", "Could not establish P-256 session key")
                    return
                }
                pendingPhase2Auth = true
                sendPhase2Auth(session)
            }
            is WireMessage.PairPending -> {
                // Compute verification code locally; NEVER trust server verifyCode fallback.
                val localFp = cryptoSession?.fingerprint.orEmpty()
                val hostFp = msg.fp?.trim().orEmpty()
                if (hostFp.isEmpty() || localFp.isEmpty()) {
                    log("Wi-Fi rejected pair_pending missing fingerprint")
                    failClosed("Verification failed", "Host omitted fingerprint during pairing")
                    return
                }
                val localCode = FlipPadCryptoSession.computeVerifyCode(hostFp, localFp)
                val safeTimeout = msg.timeoutSec.coerceIn(5, 300)
                _pendingApproval.value = PendingPairApproval(
                    hostName = msg.hostName,
                    verifyCode = localCode,
                    timeoutSec = safeTimeout,
                )
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.CONNECTING,
                    label = "Approve on ${msg.hostName}",
                    detail = "Code $localCode • Click Allow on PC",
                )
                log("Wi-Fi awaiting PC approval on ${msg.hostName}")
            }
            is WireMessage.PairRejected -> {
                val sessionEstablished = cryptoSession?.isEstablished() == true
                _pendingApproval.value = null
                wantConnected = false
                val blocked = msg.reason.equals("blocked", ignoreCase = true)
                val revoked = msg.reason.equals("revoked", ignoreCase = true)
                if ((blocked || revoked) && lastSentAuthToken && sessionEstablished) {
                    onAuthTokenInvalidated(targetHostId, targetHostRaw)
                }
                lastSentAuthToken = false
                lastSentPin = false
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.ERROR,
                    label = when {
                        blocked -> "Blocked on PC"
                        revoked -> "Revoked on PC"
                        else -> "Declined on PC"
                    },
                    detail = when {
                        blocked -> "Unblock this phone in FlipPad PC settings."
                        revoked -> "Re-pair this phone in FlipPad PC settings."
                        else -> "Tap Connect to try again."
                    },
                )
                log("Wi-Fi pairing rejected: ${msg.reason}")
                stopLoopsOnly()
            }
            is WireMessage.Welcome -> {
                _pendingApproval.value = null
                val session = cryptoSession
                if (session == null || !session.isEstablished()) {
                    log("Wi-Fi rejected Welcome before ECDH session established")
                    failClosed("Encryption required", "${msg.hostName} skipped ECDH key exchange")
                    return
                }
                if (!msg.pinOk) {
                    if (lastSentAuthToken && !lastSentPin) {
                        onAuthTokenInvalidated(targetHostId, targetHostRaw)
                    }
                    lastSentAuthToken = false
                    lastSentPin = false
                    log("Wi-Fi welcome rejected: invalid PIN/token")
                    failClosed("Wrong PIN", "${msg.hostName} rejected the pairing PIN.")
                    return
                }

                // TOFU check using ONLY caller-expected hostId or target IP (never attacker msg.hostId!).
                val expectedFp = expectedFingerprintProvider(targetHostId, targetHostRaw)?.trim().orEmpty()
                val serverFp = msg.fp?.trim().orEmpty()
                if (expectedFp.isNotEmpty() && (serverFp.isEmpty() || !expectedFp.equals(serverFp, ignoreCase = true))) {
                    log("Wi-Fi TOFU fingerprint mismatch in Welcome")
                    failClosed("Fingerprint mismatch", "Host fingerprint changed — re-pair required")
                    return
                }
                lastSentAuthToken = false
                lastSentPin = false
                pendingPhase2Auth = false
                val encrypted = true

                connectedHostName = msg.hostName
                val detail = buildString {
                    append(msg.os.uppercase())
                    append(" • E2E")
                    if (!msg.vigem) append(" • KB-gamepad")
                    if (!msg.tailscaleIp.isNullOrBlank()) append(" • TS ${msg.tailscaleIp}")
                }
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.CONNECTED,
                    label = msg.hostName,
                    rttMs = _status.value.rttMs,
                    detail = detail,
                )
                log("Wi-Fi connected to ${msg.hostName} ($detail)")

                val resolvedIp = targetAddress?.hostAddress ?: targetHostRaw
                val hostId = msg.hostId?.takeIf { it.isNotBlank() }
                    ?: serverFp.replace(":", "").lowercase().ifBlank { resolvedIp }
                targetHostId = hostId
                onHostAuthenticated(
                    AuthenticatedHostInfo(
                        hostId = hostId,
                        hostName = msg.hostName,
                        ip = resolvedIp,
                        port = targetPort,
                        tailscaleIp = msg.tailscaleIp,
                        fingerprint = serverFp.ifBlank { null },
                        authToken = msg.authToken,
                        encrypted = encrypted,
                    )
                )

                // Immediately fetch foreground app telemetry so PerAppMacroProfiles activates fast.
                sendMessageAsync(WireMessage.Telemetry())
            }
            is WireMessage.Pong -> {
                val rtt = (nowMs() - msg.ts).coerceIn(0L, 9_999L).toInt()
                val cur = _status.value
                // Only update RTT when already authenticated (never promote CONNECTING -> CONNECTED on Pong)
                if (cur.state == LinkState.CONNECTED) {
                    _status.value = cur.copy(rttMs = rtt)
                }
            }
            is WireMessage.Ping -> {
                sendMessageAsync(WireMessage.Pong(msg.ts))
            }
            is WireMessage.Telemetry -> {
                onTelemetryReceived(msg)
            }
            is WireMessage.Clipboard -> {
                onClipboardReceived(msg.text)
            }
            is WireMessage.Error -> {
                log("Wi-Fi server error [${msg.code}]: ${msg.msg}")
                if (msg.code == "RATE_LIMITED") {
                    rateLimitedUntilMs.set(nowMs() + RATE_LIMIT_BACKOFF_MS)
                    _status.value = TransportStatus(
                        mode = mode,
                        state = LinkState.CONNECTING,
                        label = "Rate limited",
                        detail = "Waiting 30s before retrying $targetHostRaw",
                    )
                } else if (msg.code == "ENC_NOT_READY" || msg.code == "ENC_INVALID" || msg.code == "ENC_REQUIRED" || msg.code == "AUTH_REQUIRED") {
                    val now = nowMs()
                    val prev = lastRekeyMs.get()
                    if (now - prev >= 1_500L && lastRekeyMs.compareAndSet(prev, now)) {
                        val currentSession = cryptoSession
                        if (currentSession == null || currentSession.isEstablished()) {
                            cryptoSession = runCatching { FlipPadCryptoSession() }.getOrNull()
                        }
                        sendHello()
                    }
                }
            }
            else -> Unit
        }
    }

    private fun failClosed(label: String, detail: String) {
        wantConnected = false
        pendingPhase2Auth = false
        cryptoSession = null
        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.ERROR,
            label = label,
            detail = detail,
        )
        stopLoopsOnly()
    }

    private fun sendHello() {
        // Phase 1 (plaintext): send ONLY proto, name, and ephemeral pubKey — NO pin, authToken, deviceId, or rotateToken!
        lastHelloSentMs.set(nowMs())
        val session = cryptoSession ?: run {
            failClosed("Crypto error", "Cannot send handshake without session key")
            return
        }
        lastSentAuthToken = false
        lastSentPin = false
        val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "FlipPad-Android"
        sendMessageAsync(
            WireMessage.Hello(
                name = deviceName,
                proto = WireMessage.PROTOCOL_VERSION,
                pubKey = session.publicKeySpkiB64,
            )
        )
    }

    private fun sendPhase2Auth(session: FlipPadCryptoSession) {
        // Phase 2 (strictly encrypted inside {t:"enc"}): send deviceId, pin, authToken, rotateToken.
        val pin = pinProvider().trim().ifEmpty { null }
        val savedToken = authTokenProvider(targetHostId, targetHostRaw)?.takeIf { it.isNotBlank() }
        val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "FlipPad-Android"
        lastSentAuthToken = savedToken != null
        lastSentPin = pin != null
        sendMessageAsync(
            WireMessage.Hello(
                name = deviceName,
                proto = WireMessage.PROTOCOL_VERSION,
                pin = pin,
                deviceId = deviceIdProvider().takeIf { it.isNotBlank() },
                authToken = savedToken,
                fp = session.fingerprint,
                rotateToken = savedToken != null,
            )
        )
    }

    private fun sendMessageAsync(msg: WireMessage) {
        val sock = socket ?: return
        val addr = targetAddress ?: return
        val port = targetPort
        if (sendExecutor.isShutdown) return
        try {
            sendExecutor.execute {
                sendPacket(sock, addr, port, msg)
            }
        } catch (_: RejectedExecutionException) {
            // Executor shut down concurrently during release().
        }
    }

    private fun sendMessageBlocking(msg: WireMessage) {
        val sock = socket ?: return
        val addr = targetAddress ?: return
        sendPacket(sock, addr, targetPort, msg)
    }

    private fun sendPacket(sock: DatagramSocket, addr: InetAddress, port: Int, msg: WireMessage) {
        sendPacketWithSession(sock, addr, port, msg, cryptoSession)
    }

    private fun sendPacketWithSession(
        sock: DatagramSocket,
        addr: InetAddress,
        port: Int,
        msg: WireMessage,
        session: FlipPadCryptoSession?,
    ) {
        if (sock.isClosed) return
        synchronized(txLock) {
            try {
                val isPhase1Hello = msg is WireMessage.Hello &&
                    msg.pin == null && msg.authToken == null && msg.deviceId == null && !msg.rotateToken && !msg.pubKey.isNullOrBlank()
                val isDiscover = msg is WireMessage.Discover
                val bytes = if (!isPhase1Hello && !isDiscover) {
                    // Fail CLOSED: never emit plaintext outside Phase-1 hello/discover!
                    if (session == null || !session.isEstablished()) {
                        return
                    }
                    val encEnvelope = session.encryptJson(WireCodec.encodeJson(msg))
                    encEnvelope.toString().toByteArray(StandardCharsets.UTF_8)
                } else {
                    WireCodec.encodeBytes(msg)
                }
                sock.send(DatagramPacket(bytes, bytes.size, addr, port))
            } catch (t: Throwable) {
                if (wantConnected && socket === sock && !sock.isClosed) {
                    log("Wi-Fi send error (${msg.type}): ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    private fun drainPendingMouseLocked(): WireMessage.Mouse {
        val dx = pendingMouseDx.coerceIn(-MAX_WIRE_MOUSE_DELTA, MAX_WIRE_MOUSE_DELTA)
        val dy = pendingMouseDy.coerceIn(-MAX_WIRE_MOUSE_DELTA, MAX_WIRE_MOUSE_DELTA)
        val wheel = pendingMouseWheel.coerceIn(-MAX_WIRE_SCROLL_DELTA, MAX_WIRE_SCROLL_DELTA)
        val pan = pendingMousePan.coerceIn(-MAX_WIRE_SCROLL_DELTA, MAX_WIRE_SCROLL_DELTA)
        pendingMouseDx -= dx
        pendingMouseDy -= dy
        pendingMouseWheel -= wheel
        pendingMousePan -= pan
        hasPendingMouse = pendingMouseDx != 0 || pendingMouseDy != 0 || pendingMouseWheel != 0 || pendingMousePan != 0
        return WireMessage.Mouse(dx = dx, dy = dy, wheel = wheel, pan = pan, btn = pendingMouseButtons)
    }

    private fun flushMouseQueue(sock: DatagramSocket, addr: InetAddress, port: Int) {
        while (true) {
            val next = synchronized(mouseLock) {
                when {
                    mouseEdgeQueue.isNotEmpty() -> mouseEdgeQueue.removeFirst()
                    hasPendingMouse -> drainPendingMouseLocked()
                    else -> {
                        mouseFlushQueued = false
                        null
                    }
                }
            } ?: break
            sendPacket(sock, addr, port, next)
        }
    }

    private fun clearMouseQueue() {
        synchronized(mouseLock) {
            mouseEdgeQueue.clear()
            pendingMouseDx = 0
            pendingMouseDy = 0
            pendingMouseWheel = 0
            pendingMousePan = 0
            pendingMouseButtons = 0
            hasPendingMouse = false
            mouseFlushQueued = false
        }
        lastMotionTxUs.set(0L)
    }

    private fun startGamepadPump(sock: DatagramSocket, addr: InetAddress, port: Int) {
        gamepadPumpJob?.cancel()
        gamepadPumpJob = scope.launch {
            while (isActive && wantConnected && socket === sock && !sock.isClosed) {
                val cur = latestGamepadState.get()
                val isActiveState = cur != GamepadState.NEUTRAL
                val burst = gamepadReleaseBurst.get()
                if (!gamepadDirty.get() && !isActiveState && burst <= 0) {
                    // Completely idle: suspend with 0 CPU & 0 idle Wi-Fi packets until next touch
                    gamepadWake.receive()
                } else if (!gamepadDirty.get()) {
                    // 25 Hz (40 ms) steady hold keepalive (companion watchdog is 350 ms) or 16 ms release burst;
                    // wakes instantaneously on ANY stick/button/trigger change!
                    val waitMs = if (!isActiveState && burst > 0) 16L else GAMEPAD_KEEPALIVE_MS
                    withTimeoutOrNull(waitMs) { gamepadWake.receive() }
                }
                if (!isActive || !wantConnected || socket !== sock || sock.isClosed) break

                val dirty = gamepadDirty.getAndSet(false)
                val stateToSend = latestGamepadState.get()
                val stillActive = stateToSend != GamepadState.NEUTRAL
                val remBurst = gamepadReleaseBurst.get()
                if (dirty || stillActive || remBurst > 0) {
                    if (!stillActive && remBurst > 0) {
                        gamepadReleaseBurst.decrementAndGet()
                    }
                    val seq = gamepadSeq.incrementAndGet()
                    sendPacket(sock, addr, port, stateToSend.toWireMessage().copy(seq = seq))
                }
            }
        }
    }

    private fun stopLoopsOnly() {
        connectJob?.cancel()
        rxJob?.cancel()
        heartbeatJob?.cancel()
        gamepadPumpJob?.cancel()
        connectJob = null
        rxJob = null
        heartbeatJob = null
        gamepadPumpJob = null
        latestGamepadState.set(GamepadState.NEUTRAL)
        gamepadDirty.set(false)
        gamepadReleaseBurst.set(0)
        clearMouseQueue()
        releaseWifiLock(lowLatencyWifiLock)
        lowLatencyWifiLock = null
        val old = socket
        socket = null
        if (old != null) {
            try {
                old.close()
            } catch (_: Throwable) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireLowLatencyWifiLock(): WifiManager.WifiLock? {
        val ctx = context?.applicationContext ?: return null
        return runCatching {
            val wm = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wm.createWifiLock(lockMode, "FlipPad-LowLatency").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    private fun releaseWifiLock(lock: WifiManager.WifiLock?) {
        if (lock == null) return
        runCatching {
            if (lock.isHeld) lock.release()
        }
    }

    private fun acquireMulticastLock(tag: String): WifiManager.MulticastLock? {
        val ctx = context?.applicationContext ?: return null
        return runCatching {
            val wm = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            wm.createMulticastLock(tag).apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    private fun releaseMulticastLock(lock: WifiManager.MulticastLock?) {
        if (lock == null) return
        runCatching {
            if (lock.isHeld) lock.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun startNsdDiscovery() {
        val ctx = context?.applicationContext ?: return
        if (nsdDiscoveryListener != null) return
        runCatching {
            val mgr = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    log("mDNS discovery started ($regType)")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!serviceInfo.serviceType.contains("flippad", ignoreCase = true)) return
                    runCatching {
                        mgr.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) = Unit
                                override fun onServiceResolved(si: NsdServiceInfo) {
                                    val ip = si.host?.hostAddress ?: return
                                    val port = si.port.takeIf { it in 1..65535 } ?: DiscoveredHost.DEFAULT_WIRE_PORT
                                    onPassiveHostDiscovered(
                                        DiscoveredHost(
                                            name = si.serviceName.ifBlank { "FlipPad PC" },
                                            ip = ip,
                                            port = port,
                                            os = "windows",
                                            encSupported = true,
                                        )
                                    )
                                }
                            }
                        )
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    stopNsdDiscovery()
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            nsdManager = mgr
            nsdDiscoveryListener = listener
            mgr.discoverServices(MDNS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun stopNsdDiscovery() {
        val mgr = nsdManager
        val listener = nsdDiscoveryListener
        nsdDiscoveryListener = null
        if (mgr != null && listener != null) {
            runCatching { mgr.stopServiceDiscovery(listener) }
        }
    }

    private fun registerNetworkCallback() {
        val ctx = context?.applicationContext ?: return
        runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!wantConnected) return
                    val now = nowMs()
                    if (rateLimitedUntilMs.get() > now) return
                    val curState = _status.value.state
                    val isStale = now - lastRxMs.get() > STALE_TIMEOUT_MS
                    val handshakeInFlight = curState == LinkState.CONNECTING &&
                        (now - lastHelloSentMs.get()) < STALE_TIMEOUT_MS
                    if ((curState != LinkState.CONNECTED || isStale) && !handshakeInFlight) {
                        log("Wi-Fi network available — auto-reconnecting")
                        val savedTarget = lastRequestedTarget
                        val savedHostId = targetHostId
                        scope.launch {
                            delay(500L)
                            if (wantConnected && lastRequestedTarget == savedTarget && targetHostId == savedHostId && rateLimitedUntilMs.get() <= nowMs()) {
                                connect(savedTarget, expectedHostId = savedHostId)
                            }
                        }
                    }
                }

                override fun onLost(network: Network) {
                    if (wantConnected) {
                        log("Wi-Fi network lost — waiting for reconnect")
                    }
                }
            }
            connectivityManager = cm
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        }
    }

    private fun unregisterNetworkCallback() {
        val cm = connectivityManager
        val cb = networkCallback
        networkCallback = null
        if (cm != null && cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val addrs = LinkedHashSet<InetAddress>()
        try {
            addrs.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Throwable) {
        }
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return addrs.toList()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val ip = ia.address
                    val bcast = ia.broadcast
                    if (ip is Inet4Address && bcast != null) {
                        addrs.add(bcast)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return addrs.toList()
    }

    private fun parseHostPort(raw: String, defaultPort: Int): Pair<String, Int> {
        val trimmed = raw.trim()
        val safeDefault = defaultPort.coerceIn(1, 65535)
        // Bracketed IPv6 literal: [::1]:37284 or [fe80::1]
        if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx > 1) {
                val hostPart = trimmed.substring(1, closeIdx)
                val rest = trimmed.substring(closeIdx + 1)
                if (rest.startsWith(":")) {
                    val maybePort = rest.substring(1).toIntOrNull()
                    if (maybePort != null && maybePort in 1..65535) {
                        return hostPart to maybePort
                    }
                }
                return hostPart to safeDefault
            }
        }
        val idx = trimmed.lastIndexOf(':')
        if (idx > 0 && idx < trimmed.lastIndex && trimmed.indexOf(':') == idx) {
            val maybePort = trimmed.substring(idx + 1).toIntOrNull()
            if (maybePort != null && maybePort in 1..65535) {
                return trimmed.substring(0, idx) to maybePort
            }
        }
        return trimmed to safeDefault
    }

    companion object {
        private const val SOCKET_TIMEOUT_MS = 500
        private const val HEARTBEAT_INTERVAL_MS = 2_000L
        private const val STALE_TIMEOUT_MS = 8_000L
        private const val RATE_LIMIT_BACKOFF_MS = 30_000L
        private const val GAMEPAD_KEEPALIVE_MS = 40L
        private const val MOTION_MIN_INTERVAL_US = 9_500L
        private const val MAX_WIRE_MOUSE_DELTA = 2_000
        private const val MAX_WIRE_SCROLL_DELTA = 24
        private const val MDNS_SERVICE_TYPE = "_flippad._udp."
    }
}
