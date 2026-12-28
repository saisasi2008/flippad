package dev.flippad.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

class WireCodecTest {

    @Test
    fun roundTripsEveryMessageType() {
        val messages: List<WireMessage> = listOf(
            WireMessage.Hello(name = "Test Phone", proto = 1, pin = "4829"),
            WireMessage.Hello(name = "Test Phone", proto = 1, pin = null),
            WireMessage.Welcome(
                hostName = "PC-MAIN",
                os = "windows",
                version = "1.0.0",
                tailscaleIp = "100.64.10.22",
                vigem = true,
                pinOk = true,
            ),
            WireMessage.Welcome(hostName = "PC-NO-TS", tailscaleIp = null, vigem = false, pinOk = false),
            WireMessage.Discover,
            WireMessage.Announce(
                hostName = "PC-MAIN",
                ip = "192.168.1.42",
                port = 37284,
                os = "windows",
                tailscaleIp = "100.88.1.2",
                pinRequired = true,
            ),
            WireMessage.Ping(ts = 1_700_000_001_234L),
            WireMessage.Pong(ts = 1_700_000_001_234L),
            WireMessage.Mouse(dx = -12, dy = 34, wheel = -2, pan = 1, btn = 5),
            WireMessage.Key(mod = 3, keys = listOf(0x04, 0x06, 0x28)),
            WireMessage.Text(s = "Hello FlipPad! \u2605"),
            WireMessage.Consumer(id = 0x00CD),
            WireMessage.Gamepad(
                lx = -0.5f,
                ly = 0.75f,
                rx = 0.25f,
                ry = -1.0f,
                lt = 0.4f,
                rt = 0.9f,
                dx = -1,
                dy = 1,
                btn = 0x105,
            ),
            WireMessage.Battery(lvl = 87),
            WireMessage.SystemCmd(cmd = "lock"),
        )

        for (original in messages) {
            val encoded = WireCodec.encode(original)
            val decoded = WireCodec.decode(encoded)
            assertEquals("Failed round-trip for ${original.type}: $encoded", original, decoded)
        }
    }

    @Test
    fun rejectsMalformedOrUnknownJson() {
        assertNull(WireCodec.decode("{not json"))
        assertNull(WireCodec.decode("{}"))
        assertNull(WireCodec.decode("""{"t":"mystery"}"""))
        assertNull(WireCodec.decodeBytes(ByteArray(0)))
    }

    @Test
    fun sanitizesOutOfRangeGamepadAndBatteryValues() {
        val gp = WireCodec.encode(
            WireMessage.Gamepad(lx = Float.NaN, ly = 5f, rx = -9f, lt = -1f, rt = 3f, dx = 7, dy = -4)
        )
        val decodedGp = WireCodec.decode(gp) as WireMessage.Gamepad
        assertEquals(0f, decodedGp.lx, 1e-6f)
        assertEquals(1f, decodedGp.ly, 1e-6f)
        assertEquals(-1f, decodedGp.rx, 1e-6f)
        assertEquals(0f, decodedGp.lt, 1e-6f)
        assertEquals(1f, decodedGp.rt, 1e-6f)
        assertEquals(1, decodedGp.dx)
        assertEquals(-1, decodedGp.dy)

        val bat = WireCodec.decode(WireCodec.encode(WireMessage.Battery(lvl = 140))) as WireMessage.Battery
        assertEquals(100, bat.lvl)
    }

    @Test
    fun frameHeaderIsFourByteBigEndian() {
        val frame = WireCodec.encodeFrame(WireMessage.Discover)
        val payloadLen = frame.size - 4
        val decodedLen = ((frame[0].toInt() and 0xFF) shl 24) or
            ((frame[1].toInt() and 0xFF) shl 16) or
            ((frame[2].toInt() and 0xFF) shl 8) or
            (frame[3].toInt() and 0xFF)
        assertEquals(payloadLen, decodedLen)
        val body = String(frame, 4, payloadLen, StandardCharsets.UTF_8)
        assertEquals(WireMessage.Discover, WireCodec.decode(body))
    }

    @Test
    fun streamReadHandlesSingleByteFragmentationAndMultipleFrames() {
        val msg1 = WireMessage.Hello("Test Phone", 1, "1234")
        val msg2 = WireMessage.Ping(999L)
        val msg3 = WireMessage.Text("chunked-transfer")

        val out = ByteArrayOutputStream()
        WireCodec.writeFrame(out, msg1)
        WireCodec.writeFrame(out, msg2)
        WireCodec.writeFrame(out, msg3)
        val raw = out.toByteArray()

        val trickle = object : InputStream() {
            var idx = 0
            override fun read(): Int = if (idx < raw.size) raw[idx++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (idx >= raw.size) return -1
                b[off] = raw[idx++]
                return 1
            }
        }

        assertEquals(msg1, WireCodec.readMessage(trickle))
        assertEquals(msg2, WireCodec.readMessage(trickle))
        assertEquals(msg3, WireCodec.readMessage(trickle))
        assertNull(WireCodec.readMessage(trickle))
    }

    @Test
    fun incrementalDecoderHandlesPartialAndCombinedChunks() {
        val f1 = WireCodec.encodeFrame(WireMessage.Mouse(dx = 5, dy = -3))
        val f2 = WireCodec.encodeFrame(WireMessage.Consumer(0x00E9))
        val combined = f1 + f2

        val decoder = WireCodec.FrameDecoder()
        assertTrue(decoder.feed(combined, 0, 2).isEmpty()) // partial header
        assertTrue(decoder.feed(combined, 2, 5).isEmpty()) // partial body
        val got = decoder.feed(combined, 7, combined.size - 7)
        assertEquals(2, got.size)
        assertEquals(WireMessage.Mouse(dx = 5, dy = -3), WireCodec.decodeBytes(got[0]))
        assertEquals(WireMessage.Consumer(0x00E9), WireCodec.decodeBytes(got[1]))
    }

    @Test
    fun oversizeAndZeroLengthFramesAreRejected() {
        val tooBig = ByteArray(WireCodec.MAX_FRAME_BYTES + 1) { 'x'.code.toByte() }
        try {
            WireCodec.encodeFrame(tooBig)
            fail("Expected IllegalArgumentException for oversize payload")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        val zeroHeader = byteArrayOf(0, 0, 0, 0)
        try {
            WireCodec.readFrame(ByteArrayInputStream(zeroHeader))
            fail("Expected IOException for zero-length frame")
        } catch (_: IOException) {
            // expected
        }

        val hugeHeader = byteArrayOf(0x01, 0x00, 0x00, 0x00) // 16 MiB
        try {
            WireCodec.readFrame(ByteArrayInputStream(hugeHeader))
            fail("Expected IOException for oversize frame header")
        } catch (_: IOException) {
            // expected
        }

        val decoder = WireCodec.FrameDecoder()
        try {
            decoder.feed(hugeHeader)
            fail("Expected IOException in FrameDecoder for oversize header")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun truncatedFrameThrowsEof() {
        val f = WireCodec.encodeFrame(WireMessage.Text("hello world"))
        val truncated = f.copyOf(f.size - 3)
        try {
            WireCodec.readFrame(ByteArrayInputStream(truncated))
            fail("Expected EOFException for truncated body")
        } catch (_: EOFException) {
            // expected
        }
        val truncatedHeader = byteArrayOf(0, 0, 1)
        try {
            WireCodec.readFrame(ByteArrayInputStream(truncatedHeader))
            fail("Expected EOFException for truncated header")
        } catch (_: EOFException) {
            // expected
        }
        assertNotNull(WireCodec.decode(WireCodec.encode(WireMessage.Discover)))
    }

    @Test
    fun motionClampsAccelTo32GAndTelemetryPrefersElevated() {
        val encoded = WireCodec.encode(
            WireMessage.Motion(ax = 99.5f, ay = -99.5f, az = Float.NaN, gx = 10f, gy = -20f, gz = 30f, ts = 123456L)
        )
        val decoded = WireCodec.decode(encoded) as WireMessage.Motion
        assertEquals(32f, decoded.ax, 1e-4f)
        assertEquals(-32f, decoded.ay, 1e-4f)
        assertEquals(0f, decoded.az, 1e-4f)

        val elevated = WireCodec.decode("""{"t":"telemetry","app":"x","elevated":true,"admin":false}""") as WireMessage.Telemetry
        assertTrue(elevated.admin)
        val legacy = WireCodec.decode("""{"t":"telemetry","app":"x","admin":true}""") as WireMessage.Telemetry
        assertTrue(legacy.admin)
    }

    @Test
    fun ecdhReadyRotateTokenAndTimeoutSecClampRoundTrip() {
        val hello = WireMessage.Hello(name = "Phone", proto = 1, rotateToken = true)
        val decodedHello = WireCodec.decode(WireCodec.encode(hello)) as WireMessage.Hello
        assertTrue(decodedHello.rotateToken)

        val ready = WireMessage.EcdhReady(
            hostId = "abc123",
            hostName = "PC",
            version = "1.0.13",
            fp = "AA:BB:CC:DD:EE:FF:00:11",
            pubKey = "SERVER_PUB",
            idPubKey = "ID_PUB",
            ecdhSig = "SIG",
            pinRequired = true,
            pairMode = "approval",
            encRequired = true,
        )
        assertEquals(ready, WireCodec.decode(WireCodec.encode(ready)))

        val pendingLow = WireCodec.decode("""{"t":"pair_pending","verifyCode":"A1B2-C3D4","timeoutSec":0}""") as WireMessage.PairPending
        assertEquals(5, pendingLow.timeoutSec)
        val pendingHigh = WireCodec.decode("""{"t":"pair_pending","verifyCode":"A1B2-C3D4","timeoutSec":9999}""") as WireMessage.PairPending
        assertEquals(300, pendingHigh.timeoutSec)
    }

    @Test
    fun frameDecoderRejectsZeroLengthAndRecoversOnReset() {
        val decoder = WireCodec.FrameDecoder()
        try {
            decoder.feed(byteArrayOf(0, 0, 0, 0))
            fail("Expected IOException for zero-length frame")
        } catch (_: IOException) {
            // expected
        }
        val good = WireCodec.encodeFrame(WireMessage.Ping(42L))
        val out = decoder.feed(good)
        assertEquals(1, out.size)
        assertEquals(WireMessage.Ping(42L), WireCodec.decodeBytes(out[0]))
    }
}
