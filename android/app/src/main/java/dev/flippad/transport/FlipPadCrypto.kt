package dev.flippad.transport

import android.net.Uri
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Zero-dependency Android API 28–35 ECDH (secp256r1 / P-256) + HKDF-SHA256 + AES-256-GCM
 * session crypto matching `windows-companion-rs/src/crypto.rs` byte-for-byte.
 */
class FlipPadCryptoSession {
    private val keyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private val random = SecureRandom()
    private val txSeq = AtomicInteger(0)
    private val rxWindowLock = Any()
    // 128-bit sliding anti-replay window matching windows-companion-rs/src/crypto.rs (u128)
    private var rxHighWater = 0L
    private var rxWindowLo = 0L
    private var rxWindowHi = 0L

    @Volatile
    private var sessionKeySpec: SecretKeySpec? = null
    @Volatile
    private var established = false

    private val txCipherLock = Any()
    private val rxCipherLock = Any()
    private val establishLock = Any()
    private var txCipher: Cipher? = null
    private var rxCipher: Cipher? = null

    val publicKeySpkiB64: String
        get() = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    val fingerprint: String
        get() = formatFingerprint(keyPair.public.encoded)

    fun isEstablished(): Boolean = established

    fun clearSession() {
        synchronized(establishLock) {
            if (!established) return
            established = false
            sessionKeySpec = null
            synchronized(rxWindowLock) {
                rxHighWater = 0L
                rxWindowLo = 0L
                rxWindowHi = 0L
            }
        }
    }

    fun establishFromPeerSpkiB64(peerSpkiB64: String) {
        synchronized(establishLock) {
            // Reject re-establishment on the same session instance so txSeq and replay window can never reset under the same key.
            if (established) {
                throw IllegalStateException("FlipPadCryptoSession already established; create a new session to rekey")
            }
            val peerDer = Base64.getDecoder().decode(peerSpkiB64.trim())
            val peerPub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerDer))
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(keyPair.private)
            ka.doPhase(peerPub, true)
            val sharedSecret = ka.generateSecret()
            val derivedKey = try {
                hkdfSha256(sharedSecret, HKDF_SALT, HKDF_INFO, 32)
            } finally {
                sharedSecret.fill(0)
            }
            synchronized(rxWindowLock) {
                rxHighWater = 0L
                rxWindowLo = 0L
                rxWindowHi = 0L
            }
            synchronized(txCipherLock) {
                txSeq.set(0)
                sessionKeySpec = try {
                    SecretKeySpec(derivedKey, "AES")
                } finally {
                    derivedKey.fill(0)
                }
                established = true
            }
        }
    }

    fun encryptJson(payload: JSONObject): JSONObject {
        val iv = ByteArray(IV_LENGTH).also { random.nextBytes(it) }
        val seq: Int
        val out = synchronized(txCipherLock) {
            val keySpec = sessionKeySpec ?: error("FlipPadCryptoSession not established")
            seq = txSeq.incrementAndGet()
            require(seq > 0) { "TX sequence space exhausted; rekey required" }
            val aad = ByteBuffer.allocate(4).putInt(seq).array()
            val cipher = txCipher ?: Cipher.getInstance("AES/GCM/NoPadding").also { txCipher = it }
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
        }
        val ctLen = out.size - TAG_BYTES
        val ct = out.copyOfRange(0, ctLen)
        val tag = out.copyOfRange(ctLen, out.size)

        return JSONObject().apply {
            put("t", "enc")
            put("seq", seq)
            put("iv", Base64.getEncoder().encodeToString(iv))
            put("ct", Base64.getEncoder().encodeToString(ct))
            put("tag", Base64.getEncoder().encodeToString(tag))
        }
    }

    fun decryptEnvelope(env: JSONObject): JSONObject {
        val keySpec = sessionKeySpec ?: error("FlipPadCryptoSession not established")
        require(env.optString("t") == "enc") { "Not an encrypted envelope" }
        val seq = parseStrictUint32Seq(env)
        synchronized(rxWindowLock) {
            if (seq <= rxHighWater) {
                val delta = (rxHighWater - seq).toInt()
                require(delta in 0..127 && !isWindowBitSet(delta)) {
                    "Replay or too-old seq=$seq (high=$rxHighWater)"
                }
            }
        }

        val iv = Base64.getDecoder().decode(env.getString("iv").trim())
        val ct = Base64.getDecoder().decode(env.getString("ct").trim())
        val tag = Base64.getDecoder().decode(env.getString("tag").trim())
        require(iv.size == IV_LENGTH && tag.size == TAG_BYTES) { "Malformed IV/tag" }

        val combined = ByteArray(ct.size + tag.size)
        ct.copyInto(combined, 0)
        tag.copyInto(combined, ct.size)

        val aad = ByteBuffer.allocate(4).putInt(seq.toInt()).array()
        val plain = synchronized(rxCipherLock) {
            val cipher = rxCipher ?: Cipher.getInstance("AES/GCM/NoPadding").also { rxCipher = it }
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(combined)
        }
        synchronized(rxWindowLock) {
            if (seq > rxHighWater) {
                val shift = seq - rxHighWater
                shiftWindowLeft(shift)
                rxHighWater = seq
            } else {
                val delta = (rxHighWater - seq).toInt()
                require(delta in 0..127 && !isWindowBitSet(delta)) {
                    "Concurrent replay rejected seq=$seq (high=$rxHighWater)"
                }
                setWindowBit(delta)
            }
        }
        return JSONObject(String(plain, Charsets.UTF_8))
    }

    private fun isWindowBitSet(delta: Int): Boolean =
        if (delta < 64) {
            (rxWindowLo and (1L shl delta)) != 0L
        } else {
            (rxWindowHi and (1L shl (delta - 64))) != 0L
        }

    private fun setWindowBit(delta: Int) {
        if (delta < 64) {
            rxWindowLo = rxWindowLo or (1L shl delta)
        } else {
            rxWindowHi = rxWindowHi or (1L shl (delta - 64))
        }
    }

    private fun shiftWindowLeft(shift: Long) {
        when {
            shift <= 0L -> Unit
            shift >= 128L -> {
                rxWindowLo = 1L
                rxWindowHi = 0L
            }
            shift >= 64L -> {
                val s = (shift - 64L).toInt()
                rxWindowHi = rxWindowLo shl s
                rxWindowLo = 1L
            }
            else -> {
                val s = shift.toInt()
                rxWindowHi = (rxWindowHi shl s) or (rxWindowLo ushr (64 - s))
                rxWindowLo = (rxWindowLo shl s) or 1L
            }
        }
    }

    private fun parseStrictUint32Seq(env: JSONObject): Long {
        val raw = env.opt("seq")
        val seq = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            is Short -> raw.toLong()
            is Byte -> raw.toLong()
            else -> throw IllegalArgumentException("Invalid non-integer seq")
        }
        require(seq in 1L..0xFFFF_FFFFL) { "Invalid seq=$seq" }
        return seq
    }

    companion object {
        private val HKDF_SALT = "flippad-v2-salt".toByteArray(Charsets.UTF_8)
        private val HKDF_INFO = "flippad-v2-aes256gcm".toByteArray(Charsets.UTF_8)
        private const val IV_LENGTH = 12
        private const val TAG_BYTES = 16
        private const val TAG_BITS = 128

        fun formatFingerprint(spkiDer: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(spkiDer)
            return digest.take(8).joinToString(":") { "%02X".format(it) }
        }

        fun computeVerifyCode(hostFp: String, peerFp: String): String {
            val parts = listOf(hostFp.trim(), peerFp.trim()).sorted()
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(parts.joinToString("|").toByteArray(Charsets.UTF_8))
            val hex = digest.take(4).joinToString("") { "%02X".format(it) }
            return "${hex.substring(0, 4)}-${hex.substring(4, 8)}"
        }

        fun verifyEcdhTranscript(
            identityPubKeySpkiB64: String,
            expectedFingerprint: String,
            hostId: String,
            clientPubKey: String,
            serverPubKey: String,
            sigB64: String,
        ): Boolean {
            if (identityPubKeySpkiB64.isBlank() || expectedFingerprint.isBlank() ||
                clientPubKey.isBlank() || serverPubKey.isBlank() || sigB64.isBlank()
            ) {
                return false
            }
            return runCatching {
                val idPubDer = Base64.getDecoder().decode(identityPubKeySpkiB64.trim())
                val derivedFp = formatFingerprint(idPubDer)
                if (!derivedFp.equals(expectedFingerprint.trim(), ignoreCase = true)) {
                    return false
                }
                val idPubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(idPubDer))
                val transcript = "flippad-ecdh-v1|$hostId|${derivedFp.uppercase()}|${clientPubKey.trim()}|${serverPubKey.trim()}"
                val sig = Signature.getInstance("SHA256withECDSA")
                sig.initVerify(idPubKey)
                sig.update(transcript.toByteArray(Charsets.UTF_8))
                sig.verify(Base64.getDecoder().decode(sigB64.trim()))
            }.getOrDefault(false)
        }

        private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, outLen: Int): ByteArray {
            val prk = hmacSha256(salt, ikm)
            val okm = ByteArray(outLen)
            var t = ByteArray(0)
            try {
                var offset = 0
                var counter: Byte = 1
                while (offset < outLen) {
                    val input = ByteArray(t.size + info.size + 1)
                    t.copyInto(input, 0)
                    info.copyInto(input, t.size)
                    input[input.lastIndex] = counter
                    val prev = t
                    t = hmacSha256(prk, input)
                    prev.fill(0)
                    input.fill(0)
                    val copyLen = minOf(t.size, outLen - offset)
                    t.copyInto(okm, offset, 0, copyLen)
                    offset += copyLen
                    counter++
                }
                return okm
            } finally {
                prk.fill(0)
                t.fill(0)
            }
        }

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }
    }
}

data class ParsedConnectUri(
    val hostName: String,
    val lanIp: String,
    val tailscaleIp: String,
    val port: Int,
    val webPort: Int,
    val pin: String,
    val fingerprint: String,
)

/**
 * Parses `flippad://connect?lan=...&ts=...&port=37284&web=37285&pin=...&fp=...&host=...`
 * scanned from the Windows Companion QR code for 1-tap zero-IP pairing.
 */
object ConnectUriParser {
    fun parse(raw: String): ParsedConnectUri? {
        val trimmed = raw.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("flippad", ignoreCase = true) ||
            !uri.host.equals("connect", ignoreCase = true)
        ) {
            return null
        }
        val lan = uri.getQueryParameter("lan").orEmpty().trim()
        val ts = uri.getQueryParameter("ts").orEmpty().trim()
        if (lan.isEmpty() && ts.isEmpty()) return null
        if (lan.isNotEmpty() && !isValidIpLiteral(lan)) return null
        if (ts.isNotEmpty() && !isValidIpLiteral(ts)) return null
        val fp = uri.getQueryParameter("fp").orEmpty().trim().uppercase()
        if (!FP_REGEX.matches(fp)) return null
        val rawPort = uri.getQueryParameter("port")?.toIntOrNull()
        val rawWeb = uri.getQueryParameter("web")?.toIntOrNull()
        if (rawPort != null && rawPort !in 1..65535) return null
        if (rawWeb != null && rawWeb !in 1..65535) return null
        val hostName = uri.getQueryParameter("host").orEmpty()
            .filter { it >= ' ' && it != '\u007F' }
            .trim()
            .take(64)
            .ifBlank { "FlipPad PC" }
        val pin = uri.getQueryParameter("pin").orEmpty().trim().take(16)
        return ParsedConnectUri(
            hostName = hostName,
            lanIp = lan,
            tailscaleIp = ts,
            port = rawPort ?: 37284,
            webPort = rawWeb ?: 37285,
            pin = pin,
            fingerprint = fp,
        )
    }

    private val FP_REGEX = Regex("^([0-9A-F]{2}:){7}[0-9A-F]{2}$")
    private val IPV4_REGEX = Regex("^((25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])$")

    private fun isValidIpLiteral(raw: String): Boolean {
        if (IPV4_REGEX.matches(raw)) return true
        // Basic IPv6 literal validation (hex digits + colons, optional zone omitted)
        return raw.contains(':') && raw.length in 2..45 && raw.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
    }
}
