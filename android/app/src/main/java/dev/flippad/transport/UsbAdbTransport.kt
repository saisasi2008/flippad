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
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Wired USB transport over `adb reverse tcp:37284 tcp:37284`.
 * Uses TCP loopback (`127.0.0.1:port`) with 4-byte big-endian length-prefixed JSON frames,
 * `hello`/`welcome` handshake, and a 2-second RTT `ping`/`pong` heartbeat.
 */
class UsbAdbTransport(
    private val portProvider: () -> Int = { DiscoveredHost.DEFAULT_WIRE_PORT },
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

                    val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "FlipPad-Android"
                    writeMessageLocked(WireMessage.Hello(name = deviceName, proto = WireMessage.PROTOCOL_VERSION))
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
            socket = null
            output = null
            val submitted = runCatching {
                sendExecutor.execute {
                    try {
                        synchronized(writeLock) {
                            runCatching { WireCodec.writeFrame(out!!, WireMessage.Mouse()) }
                            runCatching { WireCodec.writeFrame(out!!, WireMessage.Key()) }
                            runCatching { WireCodec.writeFrame(out!!, WireMessage.Gamepad(seq = gamepadSeq.incrementAndGet())) }
                        }
                    } finally {
                        runCatching { sock?.close() }
                    }
                }
            }.isSuccess
            if (!submitted) {
                runCatching { sock?.close() }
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
        withContext(Dispatchers.IO) {
            writeMessageLocked(WireMessage.Text(text))
        }
    }

    override suspend fun sendMacro(steps: List<MacroStep>, chordIntervalMs: Long) {
        executeMacroSteps(this, steps, chordIntervalMs)
    }

    fun release() {
        disconnect()
        sendExecutor.shutdownNow()
        scope.cancel()
    }

    private fun readLoop(sock: Socket, input: InputStream) {
        while (wantConnected && socket === sock && !sock.isClosed) {
            val msg = WireCodec.readMessage(input)
            if (msg == null) {
                log("USB ADB host closed connection")
                break
            }
            lastRxMs.set(nowMs())
            handleIncoming(msg)
        }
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
                writeMessageLocked(WireMessage.Ping(nowMs()))
                if (_status.value.state == LinkState.CONNECTED && ++tick % 2 == 0) {
                    writeMessageLocked(WireMessage.Telemetry())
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
                    writeMessageLocked(stateToSend.toWireMessage().copy(seq = gamepadSeq.incrementAndGet()))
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
            is WireMessage.Welcome -> {
                if (!msg.pinOk) {
                    wantConnected = false
                    stopSessionOnly()
                    _status.value = TransportStatus(
                        mode = mode,
                        state = LinkState.ERROR,
                        label = msg.hostName,
                        detail = "PIN rejected by PC companion",
                    )
                    log("USB ADB PIN rejected by ${msg.hostName}")
                    return
                }
                connectedHostName = msg.hostName
                val detail = buildString {
                    append("USB • ").append(msg.os.uppercase())
                    if (!msg.vigem) append(" • KB-gamepad")
                }
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.CONNECTED,
                    label = msg.hostName,
                    rttMs = _status.value.rttMs,
                    detail = detail,
                )
                log("USB ADB connected to ${msg.hostName} ($detail)")
                sendMessageAsync(WireMessage.Telemetry())
            }
            is WireMessage.Pong -> {
                val rtt = (nowMs() - msg.ts).coerceIn(0L, 9_999L).toInt()
                val cur = _status.value
                // Never promote CONNECTING -> CONNECTED before Welcome authenticates the session
                _status.value = cur.copy(
                    rttMs = rtt,
                )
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
                    _status.value = _status.value.copy(
                        state = LinkState.ERROR,
                        detail = msg.msg.ifBlank { msg.code },
                    )
                }
            }
            else -> Unit
        }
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

    private fun writeMessageLocked(msg: WireMessage) {
        synchronized(writeLock) {
            val out = output ?: return
            try {
                WireCodec.writeFrame(out, msg)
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
        private const val SOCKET_TIMEOUT_MS = 500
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
