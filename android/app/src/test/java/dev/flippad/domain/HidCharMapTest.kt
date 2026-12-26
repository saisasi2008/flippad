package dev.flippad.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HidCharMapTest {

    @Test
    fun coversAllPrintableAsciiCharacters() {
        for (code in 0x20..0x7E) {
            val ch = code.toChar()
            val stroke = HidCharMap.forChar(ch)
            assertNotNull("Missing mapping for ASCII 0x${code.toString(16)} ('$ch')", stroke)
            assertEquals(true, stroke!!.usageId in 0x04..0x65)
        }
    }

    @Test
    fun mapsLettersDigitsShiftedSymbolsAndWhitespace() {
        assertEquals(HidKeyStroke(0, 0x04), HidCharMap.forChar('a'))
        assertEquals(HidKeyStroke(KeyModifiers.LSHIFT, 0x04), HidCharMap.forChar('A'))
        assertEquals(HidKeyStroke(0, 0x1D), HidCharMap.forChar('z'))
        assertEquals(HidKeyStroke(KeyModifiers.LSHIFT, 0x1D), HidCharMap.forChar('Z'))

        assertEquals(HidKeyStroke(0, 0x1E), HidCharMap.forChar('1'))
        assertEquals(HidKeyStroke(0, 0x27), HidCharMap.forChar('0'))
        assertEquals(HidKeyStroke(KeyModifiers.LSHIFT, 0x1E), HidCharMap.forChar('!'))
        assertEquals(HidKeyStroke(KeyModifiers.LSHIFT, 0x1F), HidCharMap.forChar('@'))
        assertEquals(HidKeyStroke(KeyModifiers.LSHIFT, 0x2F), HidCharMap.forChar('{'))
        assertEquals(HidKeyStroke(KeyModifiers.LSHIFT, 0x30), HidCharMap.forChar('}'))
        assertEquals(HidKeyStroke(KeyModifiers.LSHIFT, 0x38), HidCharMap.forChar('?'))

        assertEquals(HidKeyStroke(0, HidCharMap.KEY_ENTER), HidCharMap.forChar('\n'))
        assertEquals(HidKeyStroke(0, HidCharMap.KEY_TAB), HidCharMap.forChar('\t'))
        assertEquals(HidKeyStroke(0, HidCharMap.KEY_BACKSPACE), HidCharMap.forChar('\b'))
        assertEquals(HidKeyStroke(0, HidCharMap.KEY_SPACE), HidCharMap.forChar(' '))
    }

    @Test
    fun mapsSpecialNavigationFunctionAndNumpadKeys() {
        assertEquals(0x28, HidCharMap.forNamedKey("Enter"))
        assertEquals(0x29, HidCharMap.forNamedKey("ESC"))
        assertEquals(0x2A, HidCharMap.forNamedKey("Backspace"))
        assertEquals(0x2B, HidCharMap.forNamedKey("tab"))
        assertEquals(0x2C, HidCharMap.forNamedKey("Space"))
        assertEquals(0x39, HidCharMap.forNamedKey("CapsLock"))
        assertEquals(0x46, HidCharMap.forNamedKey("PrtScr"))
        assertEquals(0x49, HidCharMap.forNamedKey("Insert"))
        assertEquals(0x4A, HidCharMap.forNamedKey("Home"))
        assertEquals(0x4B, HidCharMap.forNamedKey("PgUp"))
        assertEquals(0x4C, HidCharMap.forNamedKey("Delete"))
        assertEquals(0x4D, HidCharMap.forNamedKey("End"))
        assertEquals(0x4E, HidCharMap.forNamedKey("PgDn"))
        assertEquals(0x4F, HidCharMap.forNamedKey("Right"))
        assertEquals(0x50, HidCharMap.forNamedKey("Left"))
        assertEquals(0x51, HidCharMap.forNamedKey("Down"))
        assertEquals(0x52, HidCharMap.forNamedKey("Up"))

        // F1..F12
        for (n in 1..12) {
            assertEquals(0x39 + n, HidCharMap.forNamedKey("F$n"))
        }

        // Numpad
        assertEquals(HidCharMap.KEY_KP_0, HidCharMap.forNamedKey("Num0"))
        assertEquals(HidCharMap.KEY_KP_1, HidCharMap.forNamedKey("Numpad1"))
        assertEquals(HidCharMap.KEY_KP_9, HidCharMap.forNamedKey("KP9"))
        assertEquals(HidCharMap.KEY_KP_PLUS, HidCharMap.forNamedKey("NumPlus"))
        assertEquals(HidCharMap.KEY_KP_MINUS, HidCharMap.forNamedKey("NumMinus"))
        assertEquals(HidCharMap.KEY_KP_MULTIPLY, HidCharMap.forNamedKey("NumMul"))
        assertEquals(HidCharMap.KEY_KP_DIVIDE, HidCharMap.forNamedKey("NumDiv"))
        assertEquals(HidCharMap.KEY_KP_ENTER, HidCharMap.forNamedKey("NumEnter"))
        assertEquals(HidCharMap.KEY_KP_DOT, HidCharMap.forNamedKey("NumDot"))

        assertNull(HidCharMap.forNamedKey("UnknownKeyXyz"))
        assertNull(HidCharMap.forChar('é'))
    }

    @Test
    fun resolvesModifiersWithOsAwareModToken() {
        assertEquals(KeyModifiers.LCTRL, HidCharMap.modifierForName("mod", TargetOs.WINDOWS))
        assertEquals(KeyModifiers.LCTRL, HidCharMap.modifierForName("mod", TargetOs.LINUX))
        assertEquals(KeyModifiers.LGUI, HidCharMap.modifierForName("mod", TargetOs.MACOS))

        assertEquals(KeyModifiers.LGUI, HidCharMap.modifierForName("Win"))
        assertEquals(KeyModifiers.LGUI, HidCharMap.modifierForName("Cmd"))
        assertEquals(KeyModifiers.RCTRL, HidCharMap.modifierForName("rctrl"))
        assertEquals(KeyModifiers.RSHIFT, HidCharMap.modifierForName("rshift"))
        assertEquals(KeyModifiers.RALT, HidCharMap.modifierForName("AltGr"))
        assertEquals(KeyModifiers.RGUI, HidCharMap.modifierForName("rgui"))
        assertNull(HidCharMap.modifierForName("notamod"))
    }
}
