package dev.flippad.transport

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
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
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure-Kotlin 4-byte big-endian length-prefixed frame reassembler for Android Open Accessory
 * (AOA) 16 KiB bulk USB transfers. Handles both coalesced multi-frame USB packets and frames
 * split across multiple transfers without dropping unread bytes from Android's `f_accessory` driver.
 */
class AoaFrameAccumulator(
    private val maxFrameBytes: Int = WireCodec.MAX_FRAME_BYTES,
) {
    private var buf = ByteArray(16_384)
    private var len = 0

    fun push(chunk: ByteArray, offset: Int = 0, count: Int = chunk.size - offset): List<WireMessage> {
        require(offset in 0..chunk.size && count in 0..(chunk.size - offset)) {
            "Invalid AOA chunk bounds: offset=$offset count=$count size=${chunk.size}"
        }
        if (count == 0) return emptyList()
        ensureCapacity(count)
        System.arraycopy(chunk, offset, buf, len, count)
        len += count

        val out = ArrayList<WireMessage>(2)
        var pos = 0
        while (len - pos >= WireCodec.HEADER_BYTES) {
            val frameLen = ByteBuffer.wrap(buf, pos, WireCodec.HEADER_BYTES)
                .order(ByteOrder.BIG_ENDIAN)
                .int
            if (frameLen <= 0 || frameLen > maxFrameBytes) {
                reset()
                throw IllegalArgumentException("Invalid AOA frame length: $frameLen")
            }
            val total = WireCodec.HEADER_BYTES + frameLen
            if (len - pos < total) break
            val msg = WireCodec.decodeBytes(buf, pos + WireCodec.HEADER_BYTES, frameLen)
            if (msg != null) {
                out.add(msg)
            }
            pos += total
        }

        if (pos > 0) {
            val remaining = len - pos
            if (remaining > 0) {
                System.arraycopy(buf, pos, buf, 0, remaining)
            }
            len = remaining
        }
        return out
    }

    fun reset() {
        len = 0
    }

    private fun ensureCapacity(additional: Int) {
        val maxBuf = maxFrameBytes + WireCodec.HEADER_BYTES + 16_384
        if (additional > maxBuf - len) {
            reset()
            throw IllegalArgumentException("AOA frame buffer overflow: $len + $additional > $maxBuf")
        }
        val required = len + additional
        if (required <= buf.size) return
        var nextCap = buf.size
        while (nextCap < required) {
            nextCap = minOf(nextCap * 2, maxBuf)
        }
        buf = buf.copyOf(nextCap)
    }
}

/**
 * Direct USB transport via Android Open Accessory (AOA 1.0/2.0) bulk endpoints.
 *
 * Requires ZERO USB Debugging (no ADB), ZERO USB Tethering, and ZERO root:
 * FlipPad Companion switches the phone into AOA mode over USB, Android grants
 * accessory permission in 1 tap, and both sides stream FlipPad's 4-byte length-prefixed
 * JSON frames directly over USB bulk IN/OUT endpoints (~0.5–1 ms latency).
 */
class UsbAoaTransport(
    context: Context,
    private val onTelemetryReceived: (WireMessage.Telemetry) -> Unit = {},
    private val onClipboardReceived: (String) -> Unit = {},
    private val log: (String) -> Unit = {},
) : FlipPadTransport {

    override val mode: TransportMode = TransportMode.USB_ADB

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val _status = MutableStateFlow(
        TransportStatus(
            mode = TransportMode.USB_ADB,
            state = LinkState.IDLE,
            label = "USB AOA idle",
            detail = "Plug in USB cable — no USB Debugging needed",
        )
    )
    override val status: StateFlow<TransportStatus> = _status.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()
    private val sendExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "FlipPad-UsbAoaTx").apply { isDaemon = true }
    }

    @Volatile
    private var activePfd: ParcelFileDescriptor? = null

    @Volatile
    private var output: FileOutputStream? = null

    @Volatile
    private var activeAccessory: UsbAccessory? = null

    @Volatile
    private var wantConnected: Boolean = false

    @Volatile
    private var connectedHostName: String? = null

    private val sessionGen = AtomicLong(0L)
    private val lastRxMs = AtomicLong(0L)
    private val latestGamepadState = AtomicReference(GamepadState.NEUTRAL)
    private val gamepadDirty = AtomicBoolean(false)
    private val gamepadSeq = AtomicLong(0L)
    private val gamepadWake = Channel<Unit>(Channel.CONFLATED)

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

    private var waitJob: Job? = null
    private var handshakeTimeoutJob: Job? = null
    private var heartbeatJob: Job? = null
    private var gamepadPumpJob: Job? = null
    private var permReceiverRegistered = false
    private var detachReceiverRegistered = false

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_PERMISSION) return
            val accessory = extractAccessory(intent)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted && accessory != null && isFlipPadAccessory(accessory)) {
                if (!wantConnected) {
                    log("USB AOA permission granted after disconnect — ignoring stale grant")
                    return
                }
                log("USB AOA permission granted")
                openAndRun(accessory)
            } else {
                log("USB AOA permission denied")
                wantConnected = false
                stopWaitLoop()
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.ERROR,
                    label = "USB permission denied",
                    detail = "Tap Allow on the Android USB accessory prompt",
                )
            }
        }
    }

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != UsbManager.ACTION_USB_ACCESSORY_DETACHED) return
            val detached = extractAccessory(intent)
            if (detached == null || activeAccessory == null || detached == activeAccessory) {
                log("USB AOA cable detached")
                stopWaitLoop()
                stopSessionOnly()
                wantConnected = false
                connectedHostName = null
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.IDLE,
                    label = "USB AOA idle",
                    detail = "USB cable unplugged",
                )
            }
        }
    }

    init {
        registerReceiverSafe()
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    fun findFlipPadAccessory(): UsbAccessory? {
        val list = runCatching { usbManager?.accessoryList }.getOrNull() ?: return null
        return list.firstOrNull { isFlipPadAccessory(it) }
    }

    fun hasAttachedAccessory(): Boolean = findFlipPadAccessory() != null

    fun onAccessoryAttached(accessory: UsbAccessory) {
        if (!isFlipPadAccessory(accessory)) return
        stopWaitLoop()
        wantConnected = true
        if (activeAccessory == accessory && _status.value.state == LinkState.CONNECTED) {
            return
        }
        val mgr = usbManager ?: return
        if (mgr.hasPermission(accessory)) {
            openAndRun(accessory)
        } else {
            requestAccessoryPermission(mgr, accessory)
        }
    }

    override fun connect(target: String?) {
        val mgr = usbManager
        if (mgr == null) {
            _status.value = TransportStatus(
                mode = mode,
                state = LinkState.ERROR,
                label = "USB unavailable",
                detail = "This device does not support Android USB Accessory",
            )
            return
        }
        wantConnected = true
        val accessory = findFlipPadAccessory()
        if (accessory == null) {
            val otherCount = runCatching { mgr.accessoryList?.size ?: 0 }.getOrDefault(0)
            _status.value = TransportStatus(
                mode = mode,
                state = LinkState.CONNECTING,
                label = "Waiting for PC USB",
                detail = if (otherCount > 0) {
                    "Non-FlipPad USB accessory detected; waiting for FlipPad Companion"
                } else {
                    "Plug USB cable into PC running FlipPad Companion (no USB Debugging needed)"
                },
            )
            log("USB AOA waiting for PC to switch device into accessory mode")
            startAccessoryWaitLoop(mgr)
            return
        }
        stopWaitLoop()
        if (mgr.hasPermission(accessory)) {
            openAndRun(accessory)
        } else {
            requestAccessoryPermission(mgr, accessory)
        }
    }

    override fun disconnect() {
        val pfd = activePfd
        val out = output
        val needsRelease = _status.value.state == LinkState.CONNECTED && pfd != null && out != null
        sessionGen.incrementAndGet()
        stopWaitLoop()
        wantConnected = false
        connectedHostName = null
        if (needsRelease && !sendExecutor.isShutdown) {
            stopHandshakeTimeout()
            stopHeartbeat()
            stopGamepadPump()
            clearMouseQueue()
            activePfd = null
            synchronized(writeLock) {
                output = null
            }
            activeAccessory = null
            val submitted = runCatching {
                sendExecutor.execute {
                    try {
                        synchronized(writeLock) {
                            runCatching { writeFrameDirect(out, WireMessage.Mouse()) }
                            runCatching { writeFrameDirect(out, WireMessage.Key()) }
                            runCatching { writeFrameDirect(out, WireMessage.Gamepad(seq = gamepadSeq.incrementAndGet())) }
                        }
                    } finally {
                        runCatching { pfd.close() }
                    }
                }
            }.isSuccess
            if (!submitted) {
                runCatching { pfd.close() }
            }
        } else {
            stopSessionOnly()
        }
        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.IDLE,
            label = "USB AOA idle",
            detail = "Plug in USB cable — no USB Debugging needed",
        )
        log("USB AOA disconnected")
    }

    fun sendSystemCommand(cmd: String) = sendMessageAsync(WireMessage.SystemCmd(cmd))

    fun requestPcClipboard() = sendMessageAsync(WireMessage.ClipGet)

    fun pushPcClipboard(text: String) {
        if (text.isNotEmpty()) sendMessageAsync(WireMessage.ClipSet(text))
    }

    override fun sendMouse(state: MouseState) {
        if (output == null || sendExecutor.isShutdown) return
        val shouldSchedule = synchronized(mouseLock) {
            if (hasPendingMouse && state.buttons != pendingMouseButtons) {
                while (hasPendingMouse) {
                    if (mouseEdgeQueue.size >= MAX_MOUSE_EDGE_QUEUE) {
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
                .onFailure { synchronized(mouseLock) { mouseFlushQueued = false } }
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

    override fun sendKeyboard(payload: KeyEventPayload) = sendMessageAsync(payload.toWireMessage())

    override fun sendConsumer(control: ConsumerControl?) = sendMessageAsync(control.toWireMessage())

    override fun sendGamepad(state: GamepadState) {
        latestGamepadState.set(state)
        gamepadDirty.set(true)
        gamepadWake.trySend(Unit)
    }

    override fun sendBattery(percent: Int) = sendMessageAsync(WireMessage.Battery(percent.coerceIn(0, 100)))

    override suspend fun sendText(text: String) {
        if (text.isEmpty()) return
        sendMessageAsync(WireMessage.Text(text))
    }

    override suspend fun sendMacro(steps: List<MacroStep>, chordIntervalMs: Long) {
        executeMacroSteps(this, steps, chordIntervalMs)
    }

    fun release() {
        disconnect()
        unregisterReceiverSafe()
        sendExecutor.shutdown()
        runCatching { sendExecutor.awaitTermination(200, TimeUnit.MILLISECONDS) }
        sendExecutor.shutdownNow()
        scope.cancel()
    }

    private fun requestAccessoryPermission(mgr: UsbManager, accessory: UsbAccessory) {
        _status.value = TransportStatus(
            mode = mode,
            state = LinkState.CONNECTING,
            label = "Approve USB prompt",
            detail = "Tap OK on Android's USB accessory dialog",
        )
        val permIntent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(appContext.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(appContext, 4301, permIntent, flags)
        runCatching { mgr.requestPermission(accessory, pi) }
            .onFailure { t ->
                log("USB AOA requestPermission failed: ${t.message}")
            }
    }

    private fun startAccessoryWaitLoop(mgr: UsbManager) {
        stopWaitLoop()
        waitJob = scope.launch {
            while (isActive && wantConnected && _status.value.state == LinkState.CONNECTING) {
                delay(WAIT_POLL_INTERVAL_MS)
                if (!wantConnected || activePfd != null) return@launch
                val acc = findFlipPadAccessory()
                if (acc != null) {
                    if (mgr.hasPermission(acc)) {
                        openAndRun(acc)
                    } else {
                        requestAccessoryPermission(mgr, acc)
                    }
                    return@launch
                }
            }
        }
    }

    private fun stopWaitLoop() {
        waitJob?.cancel()
        waitJob = null
    }

    private val openLock = Any()

    private fun openAndRun(accessory: UsbAccessory) {
        synchronized(openLock) {
            stopWaitLoop()
            stopSessionOnly()
            val mgr = usbManager ?: return
            val pfd = runCatching { mgr.openAccessory(accessory) }.getOrNull()
            if (pfd == null) {
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.ERROR,
                    label = "USB open failed",
                    detail = "Unplug and replug the USB cable, then tap Connect",
                )
                log("USB AOA openAccessory() returned null")
                return
            }

            val myGen = sessionGen.incrementAndGet()
            val fd = pfd.fileDescriptor
            val input = FileInputStream(fd)
            val out = FileOutputStream(fd)

            activePfd = pfd
            activeAccessory = accessory
            output = out
            lastRxMs.set(nowMs())

            _status.value = TransportStatus(
                mode = mode,
                state = LinkState.CONNECTING,
                label = "Handshaking USB AOA",
                detail = "${accessory.manufacturer ?: "FlipPad"} ${accessory.model ?: "USB"}",
            )
            log("USB AOA opened (${accessory.manufacturer}/${accessory.model} v${accessory.version})")

            val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "FlipPad-Android"
            sendMessageAsync(WireMessage.Hello(name = deviceName, proto = WireMessage.PROTOCOL_VERSION))
            startHandshakeTimeout(pfd, myGen)

            // Dedicated daemon thread: AOSP f_accessory acc_read() can stay blocked past pfd.close() until unplug.
            Thread({
                val acc = AoaFrameAccumulator()
                val buf = ByteArray(AOA_BUFFER_BYTES)
                try {
                    while (wantConnected && sessionGen.get() == myGen && activePfd === pfd) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        if (sessionGen.get() != myGen) break
                        lastRxMs.set(nowMs())
                        val frames = acc.push(buf, 0, n)
                        for (msg in frames) {
                            if (sessionGen.get() == myGen) {
                                handleIncoming(msg, pfd, myGen)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    if (wantConnected && sessionGen.get() == myGen && activePfd === pfd) {
                        log("USB AOA read ended: ${t.message ?: t.javaClass.simpleName}")
                        _status.value = TransportStatus(
                            mode = mode,
                            state = LinkState.ERROR,
                            label = "USB AOA disconnected",
                            detail = t.message ?: "USB link closed",
                        )
                    }
                } finally {
                    if (sessionGen.get() == myGen && activePfd === pfd) {
                        stopHeartbeat()
                        stopGamepadPump()
                        synchronized(writeLock) {
                            output = null
                        }
                        activePfd = null
                        activeAccessory = null
                    }
                    runCatching { pfd.close() }
                }
            }, "FlipPad-UsbAoaRx-$myGen").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun startHandshakeTimeout(pfd: ParcelFileDescriptor, myGen: Long) {
        stopHandshakeTimeout()
        handshakeTimeoutJob = scope.launch {
            delay(HANDSHAKE_TIMEOUT_MS)
            if (wantConnected && sessionGen.get() == myGen && activePfd === pfd && _status.value.state == LinkState.CONNECTING) {
                log("USB AOA handshake timeout (${HANDSHAKE_TIMEOUT_MS}ms) — no Welcome from PC")
                wantConnected = false
                stopSessionOnly()
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.ERROR,
                    label = "USB AOA timeout",
                    detail = "PC did not respond — ensure FlipPad Companion is running",
                )
            }
        }
    }

    private fun stopHandshakeTimeout() {
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = null
    }

    private fun startHeartbeat(pfd: ParcelFileDescriptor, myGen: Long) {
        stopHeartbeat()
        heartbeatJob = scope.launch {
            var tick = 0
            while (isActive && wantConnected && sessionGen.get() == myGen && activePfd === pfd) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (!wantConnected || sessionGen.get() != myGen || activePfd !== pfd) break
                val sinceRx = nowMs() - lastRxMs.get()
                if (sinceRx > STALE_TIMEOUT_MS) {
                    log("USB AOA heartbeat timeout (${sinceRx}ms) — closing link")
                    wantConnected = false
                    stopSessionOnly()
                    _status.value = TransportStatus(
                        mode = mode,
                        state = LinkState.ERROR,
                        label = "USB AOA timeout",
                        detail = "PC companion stopped responding over USB",
                    )
                    break
                }
                sendMessageAsync(WireMessage.Ping(nowMs()))
                if (_status.value.state == LinkState.CONNECTED && ++tick % 2 == 0) {
                    sendMessageAsync(WireMessage.Telemetry())
                }
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun startGamepadPump(pfd: ParcelFileDescriptor, myGen: Long) {
        stopGamepadPump()
        gamepadPumpJob = scope.launch {
            while (isActive && wantConnected && sessionGen.get() == myGen && activePfd === pfd) {
                val cur = latestGamepadState.get()
                val isActiveState = cur != GamepadState.NEUTRAL
                if (!gamepadDirty.get() && !isActiveState) {
                    gamepadWake.receive()
                } else if (!gamepadDirty.get()) {
                    withTimeoutOrNull(16L) { gamepadWake.receive() }
                }
                if (!isActive || !wantConnected || sessionGen.get() != myGen || activePfd !== pfd) break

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

    private fun handleIncoming(msg: WireMessage, pfd: ParcelFileDescriptor, myGen: Long) {
        when (msg) {
            is WireMessage.Welcome -> {
                stopHandshakeTimeout()
                if (!msg.pinOk) {
                    wantConnected = false
                    stopSessionOnly()
                    _status.value = TransportStatus(
                        mode = mode,
                        state = LinkState.ERROR,
                        label = msg.hostName,
                        detail = "Connection rejected by PC companion",
                    )
                    return
                }
                connectedHostName = msg.hostName
                val detail = buildString {
                    append("USB AOA • ").append(msg.os.uppercase())
                    if (!msg.vigem) append(" • KB-gamepad")
                }
                _status.value = TransportStatus(
                    mode = mode,
                    state = LinkState.CONNECTED,
                    label = msg.hostName,
                    rttMs = _status.value.rttMs,
                    detail = detail,
                )
                log("USB AOA connected to ${msg.hostName} ($detail)")
                startHeartbeat(pfd, myGen)
                startGamepadPump(pfd, myGen)
                sendMessageAsync(WireMessage.Telemetry())
            }
            is WireMessage.Pong -> {
                val rtt = (nowMs() - msg.ts).coerceIn(0L, 9_999L).toInt()
                _status.value = _status.value.copy(rttMs = rtt)
            }
            is WireMessage.Ping -> sendMessageAsync(WireMessage.Pong(msg.ts))
            is WireMessage.Telemetry -> onTelemetryReceived(msg)
            is WireMessage.Clipboard -> onClipboardReceived(msg.text)
            is WireMessage.Error -> log("USB AOA host error [${msg.code}]: ${msg.msg}")
            else -> Unit
        }
    }

    private fun sendMessageAsync(msg: WireMessage) {
        if (output == null || sendExecutor.isShutdown) return
        runCatching {
            sendExecutor.execute { writeMessageLocked(msg) }
        }
    }

    private fun writeMessageLocked(msg: WireMessage) {
        var failedError: String? = null
        synchronized(writeLock) {
            val out = output ?: return
            try {
                writeFrameDirect(out, msg)
            } catch (t: Throwable) {
                failedError = t.message ?: t.javaClass.simpleName
                if (wantConnected) {
                    log("USB AOA send error (${msg.type}): $failedError")
                }
            }
        }
        if (failedError != null && wantConnected) {
            wantConnected = false
            stopSessionOnly()
            _status.value = TransportStatus(
                mode = mode,
                state = LinkState.ERROR,
                label = "USB AOA disconnected",
                detail = failedError ?: "USB write failed",
            )
        }
    }

    private fun writeFrameDirect(out: FileOutputStream, msg: WireMessage) {
        val payload = WireCodec.encodeJson(msg).toString().toByteArray(StandardCharsets.UTF_8)
        if (payload.isEmpty() || payload.size > WireCodec.MAX_FRAME_BYTES) {
            log("USB AOA dropped oversized/empty frame (${msg.type}, ${payload.size}B)")
            return
        }
        val packet = ByteArray(WireCodec.HEADER_BYTES + payload.size)
        ByteBuffer.wrap(packet, 0, WireCodec.HEADER_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(payload.size)
        System.arraycopy(payload, 0, packet, WireCodec.HEADER_BYTES, payload.size)
        // Single atomic write() call per frame so USB bulk OUT sends a clean contiguous transfer.
        out.write(packet)
    }

    private fun drainPendingMouseLocked(): WireMessage.Mouse {
        val dx = pendingMouseDx.coerceIn(-2000, 2000)
        val dy = pendingMouseDy.coerceIn(-2000, 2000)
        val wheel = pendingMouseWheel.coerceIn(-24, 24)
        val pan = pendingMousePan.coerceIn(-24, 24)
        val btn = pendingMouseButtons
        pendingMouseDx -= dx
        pendingMouseDy -= dy
        pendingMouseWheel -= wheel
        pendingMousePan -= pan
        if (pendingMouseDx == 0 && pendingMouseDy == 0 && pendingMouseWheel == 0 && pendingMousePan == 0) {
            hasPendingMouse = false
        }
        return WireMessage.Mouse(dx = dx, dy = dy, wheel = wheel, pan = pan, btn = btn)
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
            } ?: return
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
    }

    private fun stopSessionOnly() {
        sessionGen.incrementAndGet()
        stopHandshakeTimeout()
        stopHeartbeat()
        stopGamepadPump()
        clearMouseQueue()
        val old = activePfd
        activePfd = null
        activeAccessory = null
        synchronized(writeLock) {
            output = null
        }
        if (old != null) {
            scope.launch { runCatching { old.close() } }
        }
    }

    @Suppress("UnspecifiedRegisterReceiverFlag")
    private fun registerReceiverSafe() {
        if (!permReceiverRegistered) {
            val permFilter = IntentFilter(ACTION_USB_PERMISSION)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(permissionReceiver, permFilter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    appContext.registerReceiver(permissionReceiver, permFilter)
                }
                permReceiverRegistered = true
            }.onFailure { log("USB AOA perm receiver registration failed: ${it.message}") }
        }
        if (!detachReceiverRegistered) {
            val detachFilter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(detachReceiver, detachFilter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    appContext.registerReceiver(detachReceiver, detachFilter)
                }
                detachReceiverRegistered = true
            }.onFailure { log("USB AOA detach receiver registration failed: ${it.message}") }
        }
    }

    private fun unregisterReceiverSafe() {
        if (permReceiverRegistered) {
            permReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(permissionReceiver) }
        }
        if (detachReceiverRegistered) {
            detachReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(detachReceiver) }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractAccessory(intent: Intent): UsbAccessory? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }

    companion object {
        const val ACTION_USB_PERMISSION = "dev.flippad.USB_AOA_PERMISSION"
        const val AOA_MANUFACTURER = "FlipPad"
        const val AOA_MODEL = "FlipPad Companion"
        private const val AOA_BUFFER_BYTES = 16_384
        private const val MAX_MOUSE_EDGE_QUEUE = 64
        private const val WAIT_POLL_INTERVAL_MS = 800L
        private const val HANDSHAKE_TIMEOUT_MS = 6_000L
        private const val HEARTBEAT_INTERVAL_MS = 2_000L
        private const val STALE_TIMEOUT_MS = 8_000L
        private const val MOTION_MIN_INTERVAL_US = 5_000L

        fun isFlipPadAccessory(accessory: UsbAccessory): Boolean {
            val mfr = accessory.manufacturer?.trim().orEmpty()
            val model = accessory.model?.trim().orEmpty()
            return mfr.equals(AOA_MANUFACTURER, ignoreCase = true) &&
                model.equals(AOA_MODEL, ignoreCase = true)
        }
    }
}
