package dev.flippad.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WakeOnLanTest {

    @Test
    fun buildMagicPacketEncodesHeaderAnd16MacRepetitions() {
        val packet = WakeOnLan.buildMagicPacket("AA:BB:CC:11:22:33")
        assertNotNull(packet)
        requireNotNull(packet)
        assertEquals(102, packet.size)
        for (i in 0 until 6) {
            assertEquals(0xFF.toByte(), packet[i])
        }
        val expectedMac = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x11, 0x22, 0x33)
        for (rep in 0 until 16) {
            for (b in 0 until 6) {
                assertEquals(expectedMac[b], packet[6 + rep * 6 + b])
            }
        }
    }

    @Test
    fun parseMacAcceptsHyphensAndRejectsMalformedStrings() {
        assertNotNull(WakeOnLan.parseMacBytes("00-11-22-33-44-55"))
        assertNull(WakeOnLan.parseMacBytes("not-a-mac"))
        assertNull(WakeOnLan.parseMacBytes("AA:BB:CC"))
        assertNull(WakeOnLan.parseMacBytes("GG:HH:II:JJ:KK:LL"))
    }
}
