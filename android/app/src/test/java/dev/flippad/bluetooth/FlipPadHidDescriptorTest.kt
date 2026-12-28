package dev.flippad.bluetooth

import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.GamepadButtons
import dev.flippad.domain.GamepadState
import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.KeyModifiers
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.MouseState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlipPadHidDescriptorTest {

    private data class ParsedDescriptor(
        val collectionDepth: Int,
        val topLevelCollections: Int,
        val reportIds: Set<Int>,
        val inputBitsByReportId: Map<Int, Int>,
        val outputBitsByReportId: Map<Int, Int>,
    )

    private fun parseDescriptor(bytes: ByteArray): ParsedDescriptor {
        var idx = 0
        var depth = 0
        var topLevel = 0
        var reportId = 0
        var reportSize = 0
        var reportCount = 0
        val ids = linkedSetOf<Int>()
        val inputBits = mutableMapOf<Int, Int>()
        val outputBits = mutableMapOf<Int, Int>()

        while (idx < bytes.size) {
            val prefix = bytes[idx].toInt() and 0xFF
            idx += 1
            if (prefix == 0xFE) {
                assertTrue("Long item header truncated at byte $idx", idx + 1 < bytes.size)
                val dataLen = bytes[idx].toInt() and 0xFF
                assertTrue("Long item payload truncated at byte $idx", idx + 2 + dataLen <= bytes.size)
                idx += 2 + dataLen
                continue
            }
            val sizeCode = prefix and 0x03
            val dataLen = if (sizeCode == 3) 4 else sizeCode
            val type = (prefix ushr 2) and 0x03
            val tag = (prefix ushr 4) and 0x0F

            var value = 0
            for (b in 0 until dataLen) {
                assertTrue("Descriptor truncated at byte $idx", idx + b < bytes.size)
                value = value or ((bytes[idx + b].toInt() and 0xFF) shl (8 * b))
            }
            idx += dataLen

            when (type) {
                0 -> when (tag) { // Main
                    0xA -> { // Collection
                        if (depth == 0) topLevel += 1
                        depth += 1
                    }
                    0xC -> { // End Collection
                        depth -= 1
                        assertTrue("Unbalanced End Collection (0xC0)", depth >= 0)
                    }
                    0x8 -> { // Input
                        inputBits[reportId] = (inputBits[reportId] ?: 0) + (reportSize * reportCount)
                    }
                    0x9 -> { // Output
                        outputBits[reportId] = (outputBits[reportId] ?: 0) + (reportSize * reportCount)
                    }
                }
                1 -> when (tag) { // Global
                    0x7 -> reportSize = value
                    0x8 -> {
                        reportId = value
                        ids.add(value)
                    }
                    0x9 -> reportCount = value
                }
            }
        }
        return ParsedDescriptor(depth, topLevel, ids, inputBits, outputBits)
    }

    @Test
    fun comboAllDescriptorHasBalancedCollectionsAndExactReportBitLengths() {
        val descriptor = FlipPadHidDescriptor.descriptorFor(HidDescriptorProfile.COMBO_ALL)
        val parsed = parseDescriptor(descriptor)

        assertTrue("COMBO_ALL (${descriptor.size} B) must stay <= 240 B for Android 11 / MediaTek SDP", descriptor.size <= 240)
        assertEquals(0, parsed.collectionDepth)
        assertEquals(4, parsed.topLevelCollections)
        assertEquals(setOf(1, 2, 3, 4), parsed.reportIds)
        assertEquals(setOf(1, 2, 3, 4), FlipPadHidDescriptor.reportIdsFor(HidDescriptorProfile.COMBO_ALL))

        assertEquals(FlipPadHidDescriptor.KEYBOARD_REPORT_BYTES * 8, parsed.inputBitsByReportId[1])
        assertEquals(8, parsed.outputBitsByReportId[1]) // 5 LED + 3 pad
        assertEquals(FlipPadHidDescriptor.MOUSE_REPORT_BYTES * 8, parsed.inputBitsByReportId[2])
        assertEquals(FlipPadHidDescriptor.CONSUMER_REPORT_BYTES * 8, parsed.inputBitsByReportId[3])
        assertEquals(FlipPadHidDescriptor.GAMEPAD_REPORT_BYTES * 8, parsed.inputBitsByReportId[4])
        assertFalse(FlipPadHidDescriptor.supportsReportId(HidDescriptorProfile.COMBO_ALL, 5))
    }

    @Test
    fun mouseKbMediaDescriptorExcludesGamepadOnly() {
        val descriptor = FlipPadHidDescriptor.descriptorFor(HidDescriptorProfile.MOUSE_KB_MEDIA)
        val parsed = parseDescriptor(descriptor)

        assertEquals(0, parsed.collectionDepth)
        assertEquals(4, parsed.topLevelCollections)
        assertEquals(setOf(1, 2, 3, 5), parsed.reportIds)
        assertTrue(FlipPadHidDescriptor.supportsReportId(HidDescriptorProfile.MOUSE_KB_MEDIA, 1))
        assertTrue(FlipPadHidDescriptor.supportsReportId(HidDescriptorProfile.MOUSE_KB_MEDIA, 2))
        assertTrue(FlipPadHidDescriptor.supportsReportId(HidDescriptorProfile.MOUSE_KB_MEDIA, 3))
        assertFalse(FlipPadHidDescriptor.supportsReportId(HidDescriptorProfile.MOUSE_KB_MEDIA, 4))
        assertTrue(FlipPadHidDescriptor.supportsReportId(HidDescriptorProfile.MOUSE_KB_MEDIA, 5))

        assertEquals(8 * 8, parsed.inputBitsByReportId[1])
        assertEquals(5 * 8, parsed.inputBitsByReportId[2])
        assertEquals(2 * 8, parsed.inputBitsByReportId[3])
        assertEquals(1 * 8, parsed.inputBitsByReportId[5])
    }

    @Test
    fun buildKeyboardMouseConsumerBatteryReportsExactBytes() {
        val kb = FlipPadHidDescriptor.buildKeyboardReport(
            modifiers = KeyModifiers.LCTRL or KeyModifiers.LSHIFT,
            usages = listOf(0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x04, 0),
        )
        assertEquals(8, kb.size)
        assertArrayEquals(
            byteArrayOf(3, 0, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09),
            kb,
        )

        val mouse = FlipPadHidDescriptor.buildMouseReport(
            MouseState(dx = 200, dy = -200, wheel = 150, pan = -150, buttons = MouseButtons.LEFT or MouseButtons.FORWARD or 0xE0)
        )
        assertEquals(5, mouse.size)
        assertArrayEquals(
            byteArrayOf((MouseButtons.LEFT or MouseButtons.FORWARD).toByte(), 127, -127, 127, -127),
            mouse,
        )

        val consumer = FlipPadHidDescriptor.buildConsumerReport(ConsumerControl.BROWSER_HOME)
        assertEquals(2, consumer.size)
        assertArrayEquals(byteArrayOf(0x23, 0x02), consumer)
        assertArrayEquals(byteArrayOf(0, 0), FlipPadHidDescriptor.buildConsumerReport(null))

        assertArrayEquals(byteArrayOf(0), FlipPadHidDescriptor.buildBatteryReport(-10))
        assertArrayEquals(byteArrayOf(73), FlipPadHidDescriptor.buildBatteryReport(73))
        assertArrayEquals(byteArrayOf(100), FlipPadHidDescriptor.buildBatteryReport(150))

        val bootMouse = FlipPadHidDescriptor.buildBootMouseReport(
            MouseState(dx = 150, dy = -150, buttons = MouseButtons.LEFT or MouseButtons.RIGHT or MouseButtons.BACK)
        )
        assertEquals(3, bootMouse.size)
        assertArrayEquals(byteArrayOf(0x03, 127, -127), bootMouse)
    }

    @Test
    fun buildGamepadReportClampsAxesAndEncodesHatAndButtons() {
        val gp = FlipPadHidDescriptor.buildGamepadReport(
            GamepadState(
                lx = 1.8f,
                ly = -1.5f,
                rx = Float.NaN,
                ry = 0.5f,
                lt = -0.3f,
                rt = 1.2f,
                dpadX = 1,
                dpadY = -1,
                buttons = GamepadButtons.A or GamepadButtons.HOME,
            )
        )
        assertEquals(9, gp.size)
        assertEquals(127.toByte(), gp[0])
        assertEquals((-127).toByte(), gp[1])
        assertEquals(0.toByte(), gp[2])
        assertEquals(64.toByte(), gp[3])
        assertEquals(0.toByte(), gp[4])
        assertEquals(255.toByte(), gp[5])
        assertEquals(2.toByte(), gp[6]) // NE
        val decodedButtons = (gp[7].toInt() and 0xFF) or ((gp[8].toInt() and 0xFF) shl 8)
        assertEquals(GamepadButtons.A or GamepadButtons.HOME, decodedButtons)
    }

    @Test
    fun hatValueMatchesAllEightDirectionsAndNeutral() {
        assertEquals(0, FlipPadHidDescriptor.hatValue(0, 0))
        assertEquals(1, FlipPadHidDescriptor.hatValue(0, -1))
        assertEquals(2, FlipPadHidDescriptor.hatValue(1, -1))
        assertEquals(3, FlipPadHidDescriptor.hatValue(1, 0))
        assertEquals(4, FlipPadHidDescriptor.hatValue(1, 1))
        assertEquals(5, FlipPadHidDescriptor.hatValue(0, 1))
        assertEquals(6, FlipPadHidDescriptor.hatValue(-1, 1))
        assertEquals(7, FlipPadHidDescriptor.hatValue(-1, 0))
        assertEquals(8, FlipPadHidDescriptor.hatValue(-1, -1))
    }

    @Test
    fun descriptorForReturnsDefensiveCopy() {
        val first = FlipPadHidDescriptor.descriptorFor(HidDescriptorProfile.COMBO_ALL)
        val original = first[0]
        first[0] = (original.toInt() xor 0xFF).toByte()
        val second = FlipPadHidDescriptor.descriptorFor(HidDescriptorProfile.COMBO_ALL)
        assertEquals(original, second[0])
    }
}
