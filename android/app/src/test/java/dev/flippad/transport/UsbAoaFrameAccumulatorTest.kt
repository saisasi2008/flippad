package dev.flippad.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UsbAoaFrameAccumulatorTest {

    private fun frameOf(msg: WireMessage): ByteArray = WireCodec.encodeFrame(msg)

    @Test
    fun singleFrameDecodesCleanly() {
        val acc = AoaFrameAccumulator()
        val encoded = frameOf(WireMessage.Pong(ts = 123456L))
        val out = acc.push(encoded)
        assertEquals(1, out.size)
        val pong = out[0] as WireMessage.Pong
        assertEquals(123456L, pong.ts)
    }

    @Test
    fun coalescedMultiFrameBulkPacketDecodesAllMessages() {
        val acc = AoaFrameAccumulator()
        val f1 = frameOf(WireMessage.Pong(ts = 100L))
        val f2 = frameOf(WireMessage.Pong(ts = 200L))
        val f3 = frameOf(WireMessage.Clipboard(text = "hello aoa"))
        val combined = ByteArray(f1.size + f2.size + f3.size)
        System.arraycopy(f1, 0, combined, 0, f1.size)
        System.arraycopy(f2, 0, combined, f1.size, f2.size)
        System.arraycopy(f3, 0, combined, f1.size + f2.size, f3.size)

        val out = acc.push(combined)
        assertEquals(3, out.size)
        assertEquals(100L, (out[0] as WireMessage.Pong).ts)
        assertEquals(200L, (out[1] as WireMessage.Pong).ts)
        assertEquals("hello aoa", (out[2] as WireMessage.Clipboard).text)
    }

    @Test
    fun frameSplitAcrossMultipleChunksReassemblesProperly() {
        val acc = AoaFrameAccumulator()
        val encoded = frameOf(WireMessage.Clipboard(text = "split-across-usb-transfers"))
        // Split right inside the 4-byte header, then mid-payload, then tail
        assertTrue(acc.push(encoded, 0, 2).isEmpty())
        assertTrue(acc.push(encoded, 2, 7).isEmpty())
        val out = acc.push(encoded, 9, encoded.size - 9)
        assertEquals(1, out.size)
        assertEquals("split-across-usb-transfers", (out[0] as WireMessage.Clipboard).text)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroLengthHeaderThrowsAndResets() {
        val acc = AoaFrameAccumulator()
        val badHeader = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(0).array()
        acc.push(badHeader)
    }

    @Test(expected = IllegalArgumentException::class)
    fun oversizedFrameHeaderThrowsAndResets() {
        val acc = AoaFrameAccumulator(maxFrameBytes = 1024)
        val badHeader = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(4096).array()
        acc.push(badHeader)
    }

    @Test
    fun signedIntHighBitOverflowThrowsAndResetsForNextFrame() {
        val acc = AoaFrameAccumulator()
        val overflowHeader = byteArrayOf(0x80.toByte(), 0, 0, 1)
        var threw = false
        try {
            acc.push(overflowHeader)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        val valid = acc.push(frameOf(WireMessage.Pong(ts = 777L)))
        assertEquals(1, valid.size)
        assertEquals(777L, (valid[0] as WireMessage.Pong).ts)
    }
}
