package dev.flippad.transport

import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Strongly-typed representation of every FlipPad wire protocol message.
 * Matches `protocol/schema.md` and `windows-companion-rs/src/protocol.rs`.
 */
sealed interface WireMessage {
    val type: String

    data class Hello(
        val name: String,
        val proto: Int = PROTOCOL_VERSION,
        val pin: String? = null,
        val deviceId: String? = null,
        val authToken: String? = null,
        val pubKey: String? = null,
        val fp: String? = null,
        val rotateToken: Boolean = false,
    ) : WireMessage {
        override val type: String = TYPE_HELLO
    }

    data class Welcome(
        val hostName: String,
        val os: String = "windows",
        val version: String = "1.0.0",
        val tailscaleIp: String? = null,
        val vigem: Boolean = false,
        val pinOk: Boolean = false,
        val hostId: String? = null,
        val fp: String? = null,
        val pubKey: String? = null,
        val authToken: String? = null,
        val idPubKey: String? = null,
        val ecdhSig: String? = null,
    ) : WireMessage {
        override val type: String = TYPE_WELCOME
    }

    data object Discover : WireMessage {
        override val type: String = TYPE_DISCOVER
    }

    data class Announce(
        val hostName: String,
        val ip: String,
        val port: Int = DiscoveredHost.DEFAULT_WIRE_PORT,
        val os: String = "windows",
        val tailscaleIp: String? = null,
        val pinRequired: Boolean = false,
        val hostId: String? = null,
        val webPort: Int? = null,
        val fp: String? = null,
        val encSupported: Boolean = false,
    ) : WireMessage {
        override val type: String = TYPE_ANNOUNCE
    }

    data class Ping(val ts: Long) : WireMessage {
        override val type: String = TYPE_PING
    }

    data class Pong(val ts: Long) : WireMessage {
        override val type: String = TYPE_PONG
    }

    data class Mouse(
        val dx: Int = 0,
        val dy: Int = 0,
        val wheel: Int = 0,
        val pan: Int = 0,
        val btn: Int = 0,
    ) : WireMessage {
        override val type: String = TYPE_MOUSE
    }

    data class Key(
        val mod: Int = 0,
        val keys: List<Int> = emptyList(),
    ) : WireMessage {
        override val type: String = TYPE_KEY
    }

    data class Text(val s: String) : WireMessage {
        override val type: String = TYPE_TEXT
    }

    data class Consumer(val id: Int) : WireMessage {
        override val type: String = TYPE_CONSUMER
    }

    data class Gamepad(
        val lx: Float = 0f,
        val ly: Float = 0f,
        val rx: Float = 0f,
        val ry: Float = 0f,
        val lt: Float = 0f,
        val rt: Float = 0f,
        val dx: Int = 0,
        val dy: Int = 0,
        val btn: Int = 0,
        val seq: Long = 0L,
    ) : WireMessage {
        override val type: String = TYPE_GAMEPAD
    }

    data class Battery(val lvl: Int) : WireMessage {
        override val type: String = TYPE_BATTERY
    }

    data class SystemCmd(val cmd: String) : WireMessage {
        override val type: String = TYPE_SYSTEM
    }

    data class Telemetry(
        val app: String? = null,
        val title: String? = null,
        val cpu: Int? = null,
        val ram: Int? = null,
        val admin: Boolean = false,
        val bat: Int? = null,
        val ac: Boolean? = null,
    ) : WireMessage {
        override val type: String = TYPE_TELEMETRY
    }

    data object ClipGet : WireMessage {
        override val type: String = TYPE_CLIP_GET
    }

    data class ClipSet(val text: String) : WireMessage {
        override val type: String = TYPE_CLIP_SET
    }

    data class Clipboard(val text: String) : WireMessage {
        override val type: String = TYPE_CLIPBOARD
    }

    data class ClipAck(val ok: Boolean) : WireMessage {
        override val type: String = TYPE_CLIP_ACK
    }

    data class Error(val code: String, val msg: String = "") : WireMessage {
        override val type: String = TYPE_ERROR
    }

    data class PairPending(
        val hostId: String? = null,
        val hostName: String = "PC",
        val fp: String? = null,
        val verifyCode: String = "",
        val timeoutSec: Int = 30,
    ) : WireMessage {
        override val type: String = TYPE_PAIR_PENDING
    }

    data class PairRejected(val reason: String = "denied") : WireMessage {
        override val type: String = TYPE_PAIR_REJECTED
    }

    data class Motion(
        val ts: Long,
        val ax: Float,
        val ay: Float,
        val az: Float,
        val gx: Float,
        val gy: Float,
        val gz: Float,
    ) : WireMessage {
        override val type: String = TYPE_MOTION
    }

    companion object {
        const val PROTOCOL_VERSION = 1

        const val TYPE_HELLO = "hello"
        const val TYPE_WELCOME = "welcome"
        const val TYPE_DISCOVER = "discover"
        const val TYPE_ANNOUNCE = "announce"
        const val TYPE_PING = "ping"
        const val TYPE_PONG = "pong"
        const val TYPE_MOUSE = "mouse"
        const val TYPE_KEY = "key"
        const val TYPE_TEXT = "text"
        const val TYPE_CONSUMER = "consumer"
        const val TYPE_GAMEPAD = "gamepad"
        const val TYPE_BATTERY = "battery"
        const val TYPE_SYSTEM = "system"
        const val TYPE_TELEMETRY = "telemetry"
        const val TYPE_CLIP_GET = "clip_get"
        const val TYPE_CLIP_SET = "clip_set"
        const val TYPE_CLIPBOARD = "clipboard"
        const val TYPE_CLIP_ACK = "clip_ack"
        const val TYPE_ERROR = "error"
        const val TYPE_PAIR_PENDING = "pair_pending"
        const val TYPE_PAIR_REJECTED = "pair_rejected"
        const val TYPE_MOTION = "motion"
        const val TYPE_ENC = "enc"
    }
}

/**
 * Pure Kotlin JSON wire codec + 4-byte big-endian TCP framing helpers.
 * Safe for JVM unit testing via `org.json:json`.
 */
object WireCodec {
    /** Hard cap per TCP frame to guard against corrupted length headers or OOM (64 KiB). */
    const val MAX_FRAME_BYTES: Int = 65_536

    const val HEADER_BYTES: Int = 4

    fun encodeJson(msg: WireMessage): JSONObject {
        val obj = JSONObject()
        obj.put("t", msg.type)
        when (msg) {
            is WireMessage.Hello -> {
                obj.put("name", msg.name)
                obj.put("proto", msg.proto)
                if (!msg.pin.isNullOrEmpty()) obj.put("pin", msg.pin)
                if (!msg.deviceId.isNullOrEmpty()) obj.put("deviceId", msg.deviceId)
                if (!msg.authToken.isNullOrEmpty()) obj.put("authToken", msg.authToken)
                if (!msg.pubKey.isNullOrEmpty()) obj.put("pubKey", msg.pubKey)
                if (!msg.fp.isNullOrEmpty()) obj.put("fp", msg.fp)
                if (msg.rotateToken) obj.put("rotateToken", true)
            }
            is WireMessage.Welcome -> {
                obj.put("hostName", msg.hostName)
                obj.put("os", msg.os)
                obj.put("version", msg.version)
                if (!msg.tailscaleIp.isNullOrEmpty()) {
                    obj.put("tailscaleIp", msg.tailscaleIp)
                } else {
                    obj.put("tailscaleIp", JSONObject.NULL)
                }
                obj.put("vigem", msg.vigem)
                obj.put("pinOk", msg.pinOk)
                if (!msg.hostId.isNullOrEmpty()) obj.put("hostId", msg.hostId)
                if (!msg.fp.isNullOrEmpty()) obj.put("fp", msg.fp)
                if (!msg.pubKey.isNullOrEmpty()) obj.put("pubKey", msg.pubKey)
                if (!msg.authToken.isNullOrEmpty()) obj.put("authToken", msg.authToken)
                if (!msg.idPubKey.isNullOrEmpty()) obj.put("idPubKey", msg.idPubKey)
                if (!msg.ecdhSig.isNullOrEmpty()) obj.put("ecdhSig", msg.ecdhSig)
            }
            is WireMessage.Discover -> {
                obj.put("proto", WireMessage.PROTOCOL_VERSION)
            }
            is WireMessage.Announce -> {
                obj.put("hostName", msg.hostName)
                obj.put("ip", msg.ip)
                obj.put("port", msg.port)
                obj.put("os", msg.os)
                if (!msg.tailscaleIp.isNullOrEmpty()) {
                    obj.put("tailscaleIp", msg.tailscaleIp)
                } else {
                    obj.put("tailscaleIp", JSONObject.NULL)
                }
                obj.put("pinRequired", msg.pinRequired)
                if (!msg.hostId.isNullOrEmpty()) obj.put("hostId", msg.hostId)
                if (msg.webPort != null) obj.put("webPort", msg.webPort)
                if (!msg.fp.isNullOrEmpty()) obj.put("fp", msg.fp)
                if (msg.encSupported) obj.put("encSupported", true)
            }
            is WireMessage.Ping -> obj.put("ts", msg.ts)
            is WireMessage.Pong -> obj.put("ts", msg.ts)
            is WireMessage.Mouse -> {
                obj.put("dx", msg.dx)
                obj.put("dy", msg.dy)
                obj.put("wheel", msg.wheel)
                obj.put("pan", msg.pan)
                obj.put("btn", msg.btn)
            }
            is WireMessage.Key -> {
                obj.put("mod", msg.mod)
                val arr = JSONArray()
                for (k in msg.keys) arr.put(k)
                obj.put("keys", arr)
            }
            is WireMessage.Text -> obj.put("s", msg.s)
            is WireMessage.Consumer -> obj.put("id", msg.id)
            is WireMessage.Gamepad -> {
                obj.put("lx", sanitizeFloat(msg.lx).toDouble())
                obj.put("ly", sanitizeFloat(msg.ly).toDouble())
                obj.put("rx", sanitizeFloat(msg.rx).toDouble())
                obj.put("ry", sanitizeFloat(msg.ry).toDouble())
                obj.put("lt", sanitizeFloat(msg.lt, 0f, 1f).toDouble())
                obj.put("rt", sanitizeFloat(msg.rt, 0f, 1f).toDouble())
                obj.put("dx", msg.dx.coerceIn(-1, 1))
                obj.put("dy", msg.dy.coerceIn(-1, 1))
                obj.put("btn", msg.btn)
                if (msg.seq > 0L) obj.put("seq", msg.seq)
            }
            is WireMessage.Battery -> obj.put("lvl", msg.lvl.coerceIn(0, 100))
            is WireMessage.SystemCmd -> obj.put("cmd", msg.cmd)
            is WireMessage.Telemetry -> {
                if (!msg.app.isNullOrEmpty()) obj.put("app", msg.app)
                if (!msg.title.isNullOrEmpty()) obj.put("title", msg.title)
                if (msg.cpu != null) obj.put("cpu", msg.cpu)
                if (msg.ram != null) obj.put("ram", msg.ram)
                if (msg.admin) obj.put("admin", true)
                if (msg.bat != null) obj.put("bat", msg.bat)
                if (msg.ac != null) obj.put("ac", msg.ac)
            }
            is WireMessage.ClipGet -> Unit
            is WireMessage.ClipSet -> obj.put("text", msg.text)
            is WireMessage.Clipboard -> obj.put("text", msg.text)
            is WireMessage.ClipAck -> obj.put("ok", msg.ok)
            is WireMessage.Error -> {
                obj.put("code", msg.code)
                if (msg.msg.isNotEmpty()) obj.put("msg", msg.msg)
            }
            is WireMessage.PairPending -> {
                if (!msg.hostId.isNullOrEmpty()) obj.put("hostId", msg.hostId)
                obj.put("hostName", msg.hostName)
                if (!msg.fp.isNullOrEmpty()) obj.put("fp", msg.fp)
                obj.put("verifyCode", msg.verifyCode)
                obj.put("timeoutSec", msg.timeoutSec)
            }
            is WireMessage.PairRejected -> {
                obj.put("reason", msg.reason)
            }
            is WireMessage.Motion -> {
                obj.put("ts", msg.ts.coerceAtLeast(0L))
                obj.put("ax", round3(sanitizeFloat(msg.ax, -32f, 32f)))
                obj.put("ay", round3(sanitizeFloat(msg.ay, -32f, 32f)))
                obj.put("az", round3(sanitizeFloat(msg.az, -32f, 32f)))
                obj.put("gx", round3(sanitizeFloat(msg.gx, -4000f, 4000f)))
                obj.put("gy", round3(sanitizeFloat(msg.gy, -4000f, 4000f)))
                obj.put("gz", round3(sanitizeFloat(msg.gz, -4000f, 4000f)))
            }
        }
        return obj
    }

    fun encode(msg: WireMessage): String = encodeJson(msg).toString()

    fun encodeBytes(msg: WireMessage): ByteArray =
        encode(msg).toByteArray(StandardCharsets.UTF_8)

    fun decode(json: String): WireMessage? {
        val obj = try {
            JSONObject(json)
        } catch (_: Throwable) {
            return null
        }
        return decodeJson(obj)
    }

    fun decodeJson(obj: JSONObject): WireMessage? {
        val type = obj.optString("t", "")
        return when (type) {
            WireMessage.TYPE_HELLO -> WireMessage.Hello(
                name = obj.optString("name", "Android"),
                proto = obj.optInt("proto", WireMessage.PROTOCOL_VERSION),
                pin = obj.optNullableString("pin"),
                deviceId = obj.optNullableString("deviceId"),
                authToken = obj.optNullableString("authToken"),
                pubKey = obj.optNullableString("pubKey"),
                fp = obj.optNullableString("fp"),
            )
            WireMessage.TYPE_WELCOME -> WireMessage.Welcome(
                hostName = obj.optString("hostName", "Host"),
                os = obj.optString("os", "windows"),
                version = obj.optString("version", "1.0.0"),
                tailscaleIp = obj.optNullableString("tailscaleIp"),
                vigem = obj.optBoolean("vigem", false),
                pinOk = obj.optBoolean("pinOk", false),
                hostId = obj.optNullableString("hostId"),
                fp = obj.optNullableString("fp"),
                pubKey = obj.optNullableString("pubKey"),
                authToken = obj.optNullableString("authToken"),
                idPubKey = obj.optNullableString("idPubKey"),
                ecdhSig = obj.optNullableString("ecdhSig"),
            )
            WireMessage.TYPE_DISCOVER -> WireMessage.Discover
            WireMessage.TYPE_ANNOUNCE -> WireMessage.Announce(
                hostName = obj.optString("hostName", "Host"),
                ip = obj.optString("ip", ""),
                port = obj.optInt("port", DiscoveredHost.DEFAULT_WIRE_PORT),
                os = obj.optString("os", "windows"),
                tailscaleIp = obj.optNullableString("tailscaleIp"),
                pinRequired = obj.optBoolean("pinRequired", false),
                hostId = obj.optNullableString("hostId"),
                webPort = if (obj.has("webPort") && !obj.isNull("webPort")) obj.optInt("webPort") else null,
                fp = obj.optNullableString("fp"),
                encSupported = obj.optBoolean("encSupported", false),
            )
            WireMessage.TYPE_PING -> WireMessage.Ping(
                ts = obj.optLong("ts", 0L),
            )
            WireMessage.TYPE_PONG -> WireMessage.Pong(
                ts = obj.optLong("ts", 0L),
            )
            WireMessage.TYPE_MOUSE -> WireMessage.Mouse(
                dx = obj.optInt("dx", 0).coerceIn(-2000, 2000),
                dy = obj.optInt("dy", 0).coerceIn(-2000, 2000),
                wheel = obj.optInt("wheel", 0).coerceIn(-24, 24),
                pan = obj.optInt("pan", 0).coerceIn(-24, 24),
                btn = obj.optInt("btn", 0) and 0x1F,
            )
            WireMessage.TYPE_KEY -> {
                val arr = obj.optJSONArray("keys")
                val keys = ArrayList<Int>(minOf(arr?.length() ?: 0, 6))
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val k = arr.optInt(i, 0)
                        if (k in 1..0xE7 && keys.size < 6) keys.add(k)
                    }
                }
                WireMessage.Key(
                    mod = obj.optInt("mod", 0) and 0xFF,
                    keys = keys,
                )
            }
            WireMessage.TYPE_TEXT -> WireMessage.Text(
                s = obj.optString("s", ""),
            )
            WireMessage.TYPE_CONSUMER -> WireMessage.Consumer(
                id = obj.optInt("id", 0),
            )
            WireMessage.TYPE_GAMEPAD -> WireMessage.Gamepad(
                lx = sanitizeFloat(obj.optDouble("lx", 0.0).toFloat()),
                ly = sanitizeFloat(obj.optDouble("ly", 0.0).toFloat()),
                rx = sanitizeFloat(obj.optDouble("rx", 0.0).toFloat()),
                ry = sanitizeFloat(obj.optDouble("ry", 0.0).toFloat()),
                lt = sanitizeFloat(obj.optDouble("lt", 0.0).toFloat(), 0f, 1f),
                rt = sanitizeFloat(obj.optDouble("rt", 0.0).toFloat(), 0f, 1f),
                dx = obj.optInt("dx", 0).coerceIn(-1, 1),
                dy = obj.optInt("dy", 0).coerceIn(-1, 1),
                btn = obj.optInt("btn", 0),
                seq = obj.optLong("seq", 0L),
            )
            WireMessage.TYPE_BATTERY -> WireMessage.Battery(
                lvl = obj.optInt("lvl", 0).coerceIn(0, 100),
            )
            WireMessage.TYPE_SYSTEM -> WireMessage.SystemCmd(
                cmd = obj.optString("cmd", ""),
            )
            WireMessage.TYPE_TELEMETRY -> WireMessage.Telemetry(
                app = obj.optNullableString("app"),
                title = obj.optNullableString("title"),
                cpu = if (obj.has("cpu") && !obj.isNull("cpu")) obj.optInt("cpu") else null,
                ram = if (obj.has("ram") && !obj.isNull("ram")) obj.optInt("ram") else null,
                admin = obj.optBoolean("admin", obj.optBoolean("elevated", false)),
                bat = if (obj.has("bat") && !obj.isNull("bat")) obj.optInt("bat") else null,
                ac = if (obj.has("ac") && !obj.isNull("ac")) obj.optBoolean("ac") else null,
            )
            WireMessage.TYPE_CLIP_GET -> WireMessage.ClipGet
            WireMessage.TYPE_CLIP_SET -> WireMessage.ClipSet(
                text = obj.optString("text", ""),
            )
            WireMessage.TYPE_CLIPBOARD -> WireMessage.Clipboard(
                text = obj.optString("text", ""),
            )
            WireMessage.TYPE_CLIP_ACK -> WireMessage.ClipAck(
                ok = obj.optBoolean("ok", false),
            )
            WireMessage.TYPE_ERROR -> WireMessage.Error(
                code = obj.optString("code", "ERROR"),
                msg = obj.optString("msg", ""),
            )
            WireMessage.TYPE_PAIR_PENDING -> WireMessage.PairPending(
                hostId = obj.optNullableString("hostId"),
                hostName = obj.optString("hostName", "PC"),
                fp = obj.optNullableString("fp"),
                verifyCode = obj.optString("verifyCode", ""),
                timeoutSec = obj.optInt("timeoutSec", 30),
            )
            WireMessage.TYPE_PAIR_REJECTED -> WireMessage.PairRejected(
                reason = obj.optString("reason", "denied"),
            )
            WireMessage.TYPE_MOTION -> WireMessage.Motion(
                ts = obj.optLong("ts", 0L).coerceAtLeast(0L),
                ax = sanitizeFloat(obj.optDouble("ax", 0.0).toFloat(), -32f, 32f),
                ay = sanitizeFloat(obj.optDouble("ay", 0.0).toFloat(), -32f, 32f),
                az = sanitizeFloat(obj.optDouble("az", 0.0).toFloat(), -32f, 32f),
                gx = sanitizeFloat(obj.optDouble("gx", 0.0).toFloat(), -4000f, 4000f),
                gy = sanitizeFloat(obj.optDouble("gy", 0.0).toFloat(), -4000f, 4000f),
                gz = sanitizeFloat(obj.optDouble("gz", 0.0).toFloat(), -4000f, 4000f),
            )
            else -> null
        }
    }

    fun decodeBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): WireMessage? {
        if (length <= 0 || offset < 0 || offset + length > bytes.size) return null
        return decode(String(bytes, offset, length, StandardCharsets.UTF_8))
    }

    /**
     * Wraps a UTF-8 JSON payload in a 4-byte big-endian unsigned length prefix.
     * Throws [IllegalArgumentException] if the payload exceeds [MAX_FRAME_BYTES].
     */
    fun encodeFrame(payload: ByteArray): ByteArray {
        require(payload.size in 1..MAX_FRAME_BYTES) {
            "Frame payload size ${payload.size} out of bounds (1..$MAX_FRAME_BYTES)"
        }
        val frame = ByteArray(HEADER_BYTES + payload.size)
        val len = payload.size
        frame[0] = ((len ushr 24) and 0xFF).toByte()
        frame[1] = ((len ushr 16) and 0xFF).toByte()
        frame[2] = ((len ushr 8) and 0xFF).toByte()
        frame[3] = (len and 0xFF).toByte()
        System.arraycopy(payload, 0, frame, HEADER_BYTES, len)
        return frame
    }

    fun encodeFrame(msg: WireMessage): ByteArray = encodeFrame(encodeBytes(msg))

    fun writeFrame(output: OutputStream, msg: WireMessage) {
        output.write(encodeFrame(msg))
        output.flush()
    }

    /**
     * Reads one complete length-prefixed frame from [input], handling arbitrarily fragmented reads.
     * Returns `null` on clean EOF before the header begins; throws [EOFException] if truncated
     * mid-frame and [IOException] if the declared length is 0 or exceeds [MAX_FRAME_BYTES].
     */
    fun readFrame(input: InputStream, maxBytes: Int = MAX_FRAME_BYTES): ByteArray? {
        val header = ByteArray(HEADER_BYTES)
        val firstRead = readFullyOrEof(input, header)
        if (!firstRead) return null

        val len = ((header[0].toInt() and 0xFF) shl 24) or
            ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)

        if (len <= 0 || len > maxBytes) {
            throw IOException("Invalid frame length: $len (max $maxBytes)")
        }

        val body = ByteArray(len)
        readFully(input, body)
        return body
    }

    fun readMessage(input: InputStream, maxBytes: Int = MAX_FRAME_BYTES): WireMessage? {
        val body = readFrame(input, maxBytes) ?: return null
        return decodeBytes(body)
    }

    /**
     * Incremental frame decoder for chunked TCP buffers where partial or concatenated frames arrive.
     */
    class FrameDecoder(private val maxBytes: Int = MAX_FRAME_BYTES) {
        private var buffer = ByteArray(0)

        fun feed(chunk: ByteArray, offset: Int = 0, length: Int = chunk.size): List<ByteArray> {
            if (length <= 0) return emptyList()
            val merged = ByteArray(buffer.size + length)
            System.arraycopy(buffer, 0, merged, 0, buffer.size)
            System.arraycopy(chunk, offset, merged, buffer.size, length)
            buffer = merged

            val frames = ArrayList<ByteArray>()
            var pos = 0
            while (buffer.size - pos >= HEADER_BYTES) {
                val len = ((buffer[pos].toInt() and 0xFF) shl 24) or
                    ((buffer[pos + 1].toInt() and 0xFF) shl 16) or
                    ((buffer[pos + 2].toInt() and 0xFF) shl 8) or
                    (buffer[pos + 3].toInt() and 0xFF)

                if (len <= 0 || len > maxBytes) {
                    buffer = ByteArray(0)
                    throw IOException("Invalid frame length: $len (max $maxBytes)")
                }
                if (buffer.size - pos - HEADER_BYTES < len) {
                    break
                }
                val body = buffer.copyOfRange(pos + HEADER_BYTES, pos + HEADER_BYTES + len)
                frames.add(body)
                pos += HEADER_BYTES + len
            }
            if (pos > 0) {
                buffer = buffer.copyOfRange(pos, buffer.size)
            }
            return frames
        }

        fun reset() {
            buffer = ByteArray(0)
        }
    }

    private fun readFullyOrEof(input: InputStream, dest: ByteArray): Boolean {
        var offset = 0
        while (offset < dest.size) {
            val read = input.read(dest, offset, dest.size - offset)
            if (read < 0) {
                if (offset == 0) return false
                throw EOFException("Truncated frame header after $offset bytes")
            }
            offset += read
        }
        return true
    }

    private fun readFully(input: InputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val read = input.read(dest, offset, dest.size - offset)
            if (read < 0) {
                throw EOFException("Truncated frame body at $offset/${dest.size} bytes")
            }
            offset += read
        }
    }

    private fun sanitizeFloat(v: Float, min: Float = -1f, max: Float = 1f): Float =
        if (v.isFinite()) v.coerceIn(min, max) else 0f

    private fun round3(v: Float): Double = kotlin.math.round(v.toDouble() * 1000.0) / 1000.0

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key, "")
        return value.takeIf { it.isNotEmpty() }
    }
}
