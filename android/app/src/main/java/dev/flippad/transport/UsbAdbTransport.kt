package dev.flippad.transport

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
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Wired USB transport over `adb reverse tcp:37284 tcp:37284`.
 * Uses TCP loopback (`127.0.0.1:port`) with 4-byte big-endian length-prefixed JSON frames,
 * 2-step ECDH-first AES-256-GCM authenticated handshake (Contract #2/#3), and a 2-second
 * RTT `ping`/`pong` heartbeat.
 */
class UsbAdbTransport(
    private val portProvider: () -> Int = { DiscoveredHost.DEFAULT_WIRE_PORT },
    private val pinProvider: () -> String = { "" },
    private val deviceIdProvider: () -> String = { "flippad-android" },
    private val authTokenProvider: (hostId: String?, ip: String) -> String? = { _, _ -> null },
    private val expectedFingerprintProvider: (hostId: String?, ip: String) -> String? = { _, _ -> null },
    private val onHostAuthenticated: (AuthenticatedHostInfo) -> Unit = {},
    private val onAuthTokenInvalidated: (hostId: String?, ip: String) -> Unit = { _, _ -> },
    private val onTelemetryReceived: (WireMessage.Telemetry) -> Unit = {},
    private val onClipboardReceived: (String) -> Unit = {},
    private val log: (String) -> Unit = {},
) : FlipPadTransport {

    constructor(
        port: Int,
        log: (String) -> Unit = {},
    ) : this(portProvider = { port }, log = log)

    override val mode: TransportMode = TransportMode.USB_ADB

    private val _status = MutableStateFlow(
        TransportStatus(
            mode = TransportMode.USB_ADB,
            state = LinkState.IDLE,
            label = "USB idle",
            detail = "Run: adb reverse tcp:37284 tcp:37284",
        )
    )
    override val status: StateFlow<TransportStatus> = _status.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()
    private val sendExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "FlipPad-UsbTx").apply { isDaemon = true }
    }

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    @Volatile
    private var wantConnected: Boolean = false

    @Volatile
    private var connectedHostName: String? = null

    @Volatile
    private var cryptoSession: FlipPadCryptoSession? = null

    @Volatile
    private var targetHostId: String? = null

    @Volatile
    private var lastSentAuthToken: Boolean = false

    @Volatile
    private var lastSentPin: Boolean = false

    private val lastRxMs = AtomicLong(0L)
    private val latestGamepadState = AtomicReference(GamepadState.NEUTRAL)
    private val gamepadDirty = AtomicBoolean(false)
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
    private var sessionJob: Job? = null
    private var heartbeatJob: Job? = null
    private var gamepadPumpJob: Job? = null

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    override fun connect(target: String?) {
        val port = parsePortTarget(target, portProvider())
        wantConnected = true
        stopSessionOnly()

        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.CONNECTING,
            label = "Connecting USB :$port",
            detail = "127.0.0.1:$port",
        )
        log("USB ADB connecting to 127.0.0.1:$port")

        sessionJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive && wantConnected) {
                var sock: Socket? = null
                try {
                    sock = Socket().apply {
                        tcpNoDelay = true
                        // Blocking read prevents mid-frame SocketTimeoutException TCP stream desync;
                        // heartbeat timeout & stopSessionOnly() close the socket to unblock cleanly.
                        soTimeout = 0
                        connect(InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS)
                    }
                    socket = sock
                    output = sock.getOutputStream()
                    val input = sock.getInputStream()
                    lastRxMs.set(nowMs())
                    backoffMs = 1_000L
                    lastSentAuthToken = false
                    lastSentPin = false
                    val session = FlipPadCryptoSession()
                    cryptoSession = session

                    val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "FlipPad-Android"
                    // Phase 1 (plaintext): send ONLY proto, name, and ephemeral pubKey.
                    writeMessageLocked(
                        WireMessage.Hello(
                            name = deviceName,
                            proto = WireMessage.PROTOCOL_VERSION,
                            pubKey = session.publicKeySpkiB64,
                        )
                    )
                    startHeartbeat(sock)
                    startGamepadPump(sock)
                    readLoop(sock, input)
                } catch (t: Throwable) {
                    if (!wantConnected) break
                    val msg = t.message ?: t.javaClass.simpleName
                    log("USB ADB error: $msg")
                    _status.value = TransportStatus(
                        mode = mode,
                        state = LinkState.ERROR,
                        label = "USB disconnected",
                        detail = "Run: adb reverse tcp:$port tcp:$port ($msg)",
                    )
                } finally {
                    if (socket === sock) {
                        stopHeartbeat()
                        stopGamepadPump()
                        synchronized(writeLock) {
                            output = null
                        }
                        socket = null
                    }
                    try {
                        sock?.close()
                    } catch (_: Throwable) {
                    }
                }
                if (!wantConnected) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(4_000L)
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.CONNECTING,
                    label = "Retrying USB :$port",
                    detail = "127.0.0.1:$port",
                )
            }
        }
    }

    override fun disconnect() {
        // Best-effort release-all flush asynchronously without blocking Main thread!
        val sock = socket
        val out = output
        val needsRelease = _status.value.state == LinkState.CONNECTED && sock != null && out != null
        wantConnected = false
        connectedHostName = null
        if (needsRelease && !sendExecutor.isShutdown) {
            stopHeartbeat()
            stopGamepadPump()
            clearMouseQueue()
            sessionJob?.cancel()
            sessionJob = null
            val releaseSession = cryptoSession
            socket = null
            output = null
            cryptoSession = null
            val submitted = runCatching {
                sendExecutor.execute {
                    try {
                        if (releaseSession != null && releaseSession.isEstablished()) {
                            synchronized(writeLock) {
                                runCatching { writeEncodedFrameLocked(out, WireMessage.Mouse(), releaseSession) }
                                runCatching { writeEncodedFrameLocked(out, WireMessage.Key(), releaseSession) }
                                runCatching { writeEncodedFrameLocked(out, WireMessage.Gamepad(seq = gamepadSeq.incrementAndGet()), releaseSession) }
                            }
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
            stopSessionOnly()
        }
        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.IDLE,
            label = "USB idle",
            detail = "Run: adb reverse tcp:${portProvider()} tcp:${portProvider()}",
        )
        log("USB ADB disconnected")
    }

    fun sendSystemCommand(cmd: String) {
        sendMessageAsync(WireMessage.SystemCmd(cmd))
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
        if (output == null || sendExecutor.isShutdown) return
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
            runCatching { sendExecutor.execute { flushMouseQueue() } }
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
        latestGamepadState.set(state)
        gamepadDirty.set(true)
        gamepadWake.trySend(Unit)
    }

    override fun sendBattery(percent: Int) {
        sendMessageAsync(WireMessage.Battery(percent.coerceIn(0, 100)))
    }

    override suspend fun sendText(text: String) {
        if (text.isEmpty()) return
        sendMessageAsync(WireMessage.Text(text))
    }

    override suspend fun sendMacro(steps: List<MacroStep>, chordIntervalMs: Long) {
        executeMacroSteps(this, steps, chordIntervalMs)
    }

    fun release() {
        disconnect()
        sendExecutor.shutdown()
        runCatching { sendExecutor.awaitTermination(200, TimeUnit.MILLISECONDS) }
        sendExecutor.shutdownNow()
        scope.cancel()
    }

    private fun readLoop(sock: Socket, input: InputStream) {
        while (wantConnected && socket === sock && !sock.isClosed) {
            val rawFrame = WireCodec.readFrame(input)
            if (rawFrame == null) {
                log("USB ADB host closed connection")
                break
            }
            val msg = decodeIncomingFrame(rawFrame) ?: continue
            lastRxMs.set(nowMs())
            handleIncoming(msg)
        }
    }

    private fun decodeIncomingFrame(body: ByteArray): WireMessage? {
        if (body.isEmpty()) return null
        val rawObj = try {
            JSONObject(String(body, StandardCharsets.UTF_8))
        } catch (_: Throwable) {
            return null
        }
        val msgType = rawObj.optString("t")
        val session = cryptoSession
        if (msgType == WireMessage.TYPE_ENC) {
            if (session == null || !session.isEstablished()) {
                log("USB ADB ignored encrypted frame before session ready")
                return null
            }
            return try {
                WireCodec.decodeJson(session.decryptEnvelope(rawObj))
            } catch (t: Throwable) {
                log("USB ADB decrypt rejected: ${t.message ?: t.javaClass.simpleName}")
                null
            }
        }
        if (session != null && session.isEstablished()) {
            log("USB ADB dropped plaintext '$msgType' frame on established encrypted session")
            return null
        }
        val allowedPre = msgType == WireMessage.TYPE_ECDH_READY ||
            msgType == WireMessage.TYPE_ERROR ||
            msgType == WireMessage.TYPE_PAIR_REJECTED
        if (!allowedPre) {
            log("USB ADB dropped unexpected plaintext '$msgType' frame before ECDH completion")
            return null
        }
        return WireCodec.decodeJson(rawObj)
    }

    private fun startHeartbeat(sock: Socket) {
        stopHeartbeat()
        heartbeatJob = scope.launch {
            var tick = 0
            while (isActive && wantConnected && socket === sock && !sock.isClosed) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (!wantConnected || socket !== sock || sock.isClosed) break
                val sinceRx = nowMs() - lastRxMs.get()
                if (sinceRx > STALE_TIMEOUT_MS) {
                    log("USB ADB heartbeat timeout (${sinceRx}ms) — resetting socket")
                    try {
                        sock.close()
                    } catch (_: Throwable) {
                    }
                    break
                }
                writeMessageAsyncOrClose(WireMessage.Ping(nowMs()))
                if (_status.value.state == LinkState.CONNECTED && ++tick % 2 == 0) {
                    writeMessageAsyncOrClose(WireMessage.Telemetry())
                }
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun startGamepadPump(sock: Socket) {
        stopGamepadPump()
        gamepadPumpJob = scope.launch {
            while (isActive && wantConnected && socket === sock && !sock.isClosed) {
                val cur = latestGamepadState.get()
                val isActiveState = cur != GamepadState.NEUTRAL
                if (!gamepadDirty.get() && !isActiveState) {
                    gamepadWake.receive()
                } else if (!gamepadDirty.get()) {
                    // 60Hz active keepalive so Windows 350ms dead-man watchdog never drops held USB inputs
                    withTimeoutOrNull(16L) { gamepadWake.receive() }
                }
                if (!isActive || !wantConnected || socket !== sock || sock.isClosed) break

                val dirty = gamepadDirty.getAndSet(false)
                val stateToSend = latestGamepadState.get()
                if (dirty || stateToSend != GamepadState.NEUTRAL) {
                    sendMessageAsync(stateToSend.toWireMessage().copy(seq = gamepadSeq.incrementAndGet()))
                }
            }
        }
    }

    private fun stopGamepadPump() {
        gamepadPumpJob?.cancel()
        gamepadPumpJob = null
        latestGamepadState.set(GamepadState.NEUTRAL)
        gamepadDirty.set(false)
    }

    internal fun handleIncomingForTest(msg: WireMessage) = handleIncoming(msg)

    private fun handleIncoming(msg: WireMessage) {
        when (msg) {
            is WireMessage.EcdhReady -> {
                val session = cryptoSession
                if (session == null || session.isEstablished()) {
                    return
                }
                val serverPub = msg.pubKey?.trim().orEmpty()
                val serverFp = msg.fp?.trim().orEmpty()
                val idPub = msg.idPubKey?.trim().orEmpty()
                val ecdhSig = msg.ecdhSig?.trim().orEmpty()
                if (serverPub.isEmpty() || serverFp.isEmpty() || idPub.isEmpty() || ecdhSig.isEmpty()) {
                    failClosed("Encryption failed", "Host omitted ECDH key/signature over USB")
                    return
                }
                val expectedFp = expectedFingerprintProvider(targetHostId, "127.0.0.1")?.trim().orEmpty()
                if (expectedFp.isNotEmpty() && !expectedFp.equals(serverFp, ignoreCase = true)) {
                    failClosed("Fingerprint mismatch", "USB host fingerprint changed — re-pair required")
                    return
                }
                val fpToCheck = expectedFp.ifEmpty { serverFp }
                if (!FlipPadCryptoSession.verifyEcdhTranscript(idPub, fpToCheck, msg.hostId.orEmpty(), session.publicKeySpkiB64, serverPub, ecdhSig)) {
                    failClosed("Signature invalid", "USB host ECDH signature failed verification")
                    return
                }
                val ok = runCatching {
                    session.establishFromPeerSpkiB64(serverPub)
                    session.isEstablished()
                }.getOrDefault(false)
                if (!ok) {
                    failClosed("Encryption failed", "Could not derive USB P-256 session key")
                    return
                }
                // Phase 2 (strictly encrypted): send credentials inside {t:"enc"}.
                val pin = pinProvider().trim().ifEmpty { null }
                val savedToken = authTokenProvider(targetHostId, "127.0.0.1")?.takeIf { it.isNotBlank() }
                lastSentAuthToken = savedToken != null
                lastSentPin = pin != null
                val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "FlipPad-Android"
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
            is WireMessage.PairRejected -> {
                val established = cryptoSession?.isEstablished() == true
                if ((msg.reason.equals("blocked", true) || msg.reason.equals("revoked", true)) && lastSentAuthToken && established) {
                    onAuthTokenInvalidated(targetHostId, "127.0.0.1")
                }
                lastSentAuthToken = false
                lastSentPin = false
                failClosed("Rejected on PC", "USB pairing rejected: ${msg.reason}")
            }
            is WireMessage.Welcome -> {
                val session = cryptoSession
                if (session == null || !session.isEstablished()) {
                    failClosed("Encryption required", "USB host skipped ECDH key exchange")
                    return
                }
                if (!msg.pinOk) {
                    if (lastSentAuthToken && !lastSentPin) {
                        onAuthTokenInvalidated(targetHostId, "127.0.0.1")
                    }
                    lastSentAuthToken = false
                    lastSentPin = false
                    failClosed(msg.hostName, "PIN/token rejected by PC companion")
                    log("USB ADB PIN rejected by ${msg.hostName}")
                    return
                }
                val expectedFp = expectedFingerprintProvider(targetHostId, "127.0.0.1")?.trim().orEmpty()
                val serverFp = msg.fp?.trim().orEmpty()
                if (expectedFp.isNotEmpty() && (serverFp.isEmpty() || !expectedFp.equals(serverFp, ignoreCase = true))) {
                    failClosed("Fingerprint mismatch", "USB host fingerprint changed")
                    return
                }
                lastSentAuthToken = false
                lastSentPin = false
                connectedHostName = msg.hostName
                val detail = buildString {
                    append("USB • E2E • ").append(msg.os.uppercase())
                    if (!msg.vigem) append(" • KB-gamepad")
                }
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.CONNECTED,
                    label = msg.hostName,
                    rttMs = _status.value.rttMs,
                    detail = detail,
                )
                val hostId = msg.hostId?.takeIf { it.isNotBlank() }
                    ?: serverFp.replace(":", "").lowercase().ifBlank { "127.0.0.1" }
                targetHostId = hostId
                onHostAuthenticated(
                    AuthenticatedHostInfo(
                        hostId = hostId,
                        hostName = msg.hostName,
                        ip = "127.0.0.1",
                        port = portProvider(),
                        tailscaleIp = msg.tailscaleIp,
                        fingerprint = serverFp.ifBlank { null },
                        authToken = msg.authToken,
                        encrypted = true,
                    )
                )
                log("USB ADB connected to ${msg.hostName} ($detail)")
                sendMessageAsync(WireMessage.Telemetry())
            }
            is WireMessage.Pong -> {
                val rtt = (nowMs() - msg.ts).coerceIn(0L, 9_999L).toInt()
                val cur = _status.value
                // Never promote CONNECTING -> CONNECTED before Welcome authenticates the session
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
                log("USB ADB host error [${msg.code}]: ${msg.msg}")
                if (msg.code == "AUTH_REQUIRED" || msg.code == "PAIR_LOCKED") {
                    failClosed(msg.code, msg.msg.ifBlank { msg.code })
                }
            }
            else -> Unit
        }
    }

    private fun failClosed(label: String, detail: String) {
        wantConnected = false
        cryptoSession = null
        stopSessionOnly()
        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.ERROR,
            label = label,
            detail = detail,
        )
    }

    private fun writeMessageAsyncOrClose(msg: WireMessage) {
        sendMessageAsync(msg)
    }

    private fun sendMessageAsync(msg: WireMessage) {
        if (output == null || sendExecutor.isShutdown) return
        try {
            sendExecutor.execute {
                writeMessageLocked(msg)
            }
        } catch (_: RejectedExecutionException) {
            // Executor shut down concurrently during release().
        }
    }

    private fun writeEncodedFrameLocked(out: OutputStream, msg: WireMessage, session: FlipPadCryptoSession?) {
        val isPhase1Hello = msg is WireMessage.Hello &&
            msg.pin == null && msg.authToken == null && msg.deviceId == null && !msg.rotateToken && !msg.pubKey.isNullOrBlank()
        val bytes = if (!isPhase1Hello) {
            if (session == null || !session.isEstablished()) return
            val encBytes = session.encryptJson(WireCodec.encodeJson(msg)).toString().toByteArray(StandardCharsets.UTF_8)
            WireCodec.encodeFrame(encBytes)
        } else {
            WireCodec.encodeFrame(msg)
        }
        out.write(bytes)
        out.flush()
    }

    private fun writeMessageLocked(msg: WireMessage) {
        synchronized(writeLock) {
            val out = output ?: return
            try {
                writeEncodedFrameLocked(out, msg, cryptoSession)
            } catch (t: Throwable) {
                if (wantConnected) {
                    log("USB ADB send error (${msg.type}): ${t.message ?: t.javaClass.simpleName}")
                }
                try {
                    socket?.close()
                } catch (_: Throwable) {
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

    private fun flushMouseQueue() {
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
            writeMessageLocked(next)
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

    private fun stopSessionOnly() {
        stopHeartbeat()
        stopGamepadPump()
        clearMouseQueue()
        sessionJob?.cancel()
        sessionJob = null
        // Close socket FIRST to unblock any stalled writeFrame() without deadlocking on writeLock
        val old = socket
        socket = null
        output = null
        if (old != null) {
            scope.launch {
                try {
                    old.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 2_500
        private const val HEARTBEAT_INTERVAL_MS = 2_000L
        private const val STALE_TIMEOUT_MS = 8_000L
        private const val MOTION_MIN_INTERVAL_US = 9_500L
        private const val MAX_WIRE_MOUSE_DELTA = 2_000
        private const val MAX_WIRE_SCROLL_DELTA = 24

        internal fun parsePortTarget(target: String?, fallbackPort: Int): Int {
            val safeFallback = fallbackPort.coerceIn(1, 65535)
            val trimmed = target?.trim()?.takeIf { it.isNotEmpty() } ?: return safeFallback
            trimmed.toIntOrNull()?.takeIf { it in 1..65535 }?.let { return it }
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx in 0 until trimmed.lastIndex) {
                trimmed.substring(colonIdx + 1).toIntOrNull()?.takeIf { it in 1..65535 }?.let { return it }
            }
            return safeFallback
        }
    }
}
