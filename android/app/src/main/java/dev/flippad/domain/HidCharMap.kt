package dev.flippad.domain

import java.util.Locale

data class HidKeyStroke(
    val modifiers: Int,
    val usageId: Int,
)

/**
 * Complete US-ANSI USB HID Keyboard/Keypad (Usage Page 0x07) mapping.
 */
object HidCharMap {
    const val KEY_ENTER: Int = 0x28
    const val KEY_ESC: Int = 0x29
    const val KEY_BACKSPACE: Int = 0x2A
    const val KEY_TAB: Int = 0x2B
    const val KEY_SPACE: Int = 0x2C
    const val KEY_MINUS: Int = 0x2D
    const val KEY_EQUAL: Int = 0x2E
    const val KEY_LEFT_BRACE: Int = 0x2F
    const val KEY_RIGHT_BRACE: Int = 0x30
    const val KEY_BACKSLASH: Int = 0x31
    const val KEY_SEMICOLON: Int = 0x33
    const val KEY_APOSTROPHE: Int = 0x34
    const val KEY_GRAVE: Int = 0x35
    const val KEY_COMMA: Int = 0x36
    const val KEY_DOT: Int = 0x37
    const val KEY_SLASH: Int = 0x38
    const val KEY_CAPS_LOCK: Int = 0x39

    const val KEY_F1: Int = 0x3A
    const val KEY_F2: Int = 0x3B
    const val KEY_F3: Int = 0x3C
    const val KEY_F4: Int = 0x3D
    const val KEY_F5: Int = 0x3E
    const val KEY_F6: Int = 0x3F
    const val KEY_F7: Int = 0x40
    const val KEY_F8: Int = 0x41
    const val KEY_F9: Int = 0x42
    const val KEY_F10: Int = 0x43
    const val KEY_F11: Int = 0x44
    const val KEY_F12: Int = 0x45

    const val KEY_PRINT_SCREEN: Int = 0x46
    const val KEY_SCROLL_LOCK: Int = 0x47
    const val KEY_PAUSE: Int = 0x48
    const val KEY_INSERT: Int = 0x49
    const val KEY_HOME: Int = 0x4A
    const val KEY_PAGE_UP: Int = 0x4B
    const val KEY_DELETE: Int = 0x4C
    const val KEY_END: Int = 0x4D
    const val KEY_PAGE_DOWN: Int = 0x4E
    const val KEY_RIGHT: Int = 0x4F
    const val KEY_LEFT: Int = 0x50
    const val KEY_DOWN: Int = 0x51
    const val KEY_UP: Int = 0x52

    const val KEY_NUM_LOCK: Int = 0x53
    const val KEY_KP_DIVIDE: Int = 0x54
    const val KEY_KP_MULTIPLY: Int = 0x55
    const val KEY_KP_MINUS: Int = 0x56
    const val KEY_KP_PLUS: Int = 0x57
    const val KEY_KP_ENTER: Int = 0x58
    const val KEY_KP_1: Int = 0x59
    const val KEY_KP_2: Int = 0x5A
    const val KEY_KP_3: Int = 0x5B
    const val KEY_KP_4: Int = 0x5C
    const val KEY_KP_5: Int = 0x5D
    const val KEY_KP_6: Int = 0x5E
    const val KEY_KP_7: Int = 0x5F
    const val KEY_KP_8: Int = 0x60
    const val KEY_KP_9: Int = 0x61
    const val KEY_KP_0: Int = 0x62
    const val KEY_KP_DOT: Int = 0x63
    const val KEY_MENU: Int = 0x65

    private val charTable: Map<Char, HidKeyStroke> = buildMap {
        // Lowercase and uppercase letters: 'a'..'z' -> 0x04..0x1D
        for (i in 0 until 26) {
            val usage = 0x04 + i
            put(('a' + i), HidKeyStroke(KeyModifiers.NONE, usage))
            put(('A' + i), HidKeyStroke(KeyModifiers.LSHIFT, usage))
        }

        // Digits: '1'..'9' -> 0x1E..0x26, '0' -> 0x27
        for (i in 1..9) {
            put(('0' + i), HidKeyStroke(KeyModifiers.NONE, 0x1E + (i - 1)))
        }
        put('0', HidKeyStroke(KeyModifiers.NONE, 0x27))

        // Shifted digits
        put('!', HidKeyStroke(KeyModifiers.LSHIFT, 0x1E))
        put('@', HidKeyStroke(KeyModifiers.LSHIFT, 0x1F))
        put('#', HidKeyStroke(KeyModifiers.LSHIFT, 0x20))
        put('$', HidKeyStroke(KeyModifiers.LSHIFT, 0x21))
        put('%', HidKeyStroke(KeyModifiers.LSHIFT, 0x22))
        put('^', HidKeyStroke(KeyModifiers.LSHIFT, 0x23))
        put('&', HidKeyStroke(KeyModifiers.LSHIFT, 0x24))
        put('*', HidKeyStroke(KeyModifiers.LSHIFT, 0x25))
        put('(', HidKeyStroke(KeyModifiers.LSHIFT, 0x26))
        put(')', HidKeyStroke(KeyModifiers.LSHIFT, 0x27))

        // Whitespace and control characters
        put('\n', HidKeyStroke(KeyModifiers.NONE, KEY_ENTER))
        put('\r', HidKeyStroke(KeyModifiers.NONE, KEY_ENTER))
        put('\b', HidKeyStroke(KeyModifiers.NONE, KEY_BACKSPACE))
        put('\t', HidKeyStroke(KeyModifiers.NONE, KEY_TAB))
        put(' ', HidKeyStroke(KeyModifiers.NONE, KEY_SPACE))

        // Punctuation and shifted pairs
        put('-', HidKeyStroke(KeyModifiers.NONE, KEY_MINUS))
        put('_', HidKeyStroke(KeyModifiers.LSHIFT, KEY_MINUS))
        put('=', HidKeyStroke(KeyModifiers.NONE, KEY_EQUAL))
        put('+', HidKeyStroke(KeyModifiers.LSHIFT, KEY_EQUAL))
        put('[', HidKeyStroke(KeyModifiers.NONE, KEY_LEFT_BRACE))
        put('{', HidKeyStroke(KeyModifiers.LSHIFT, KEY_LEFT_BRACE))
        put(']', HidKeyStroke(KeyModifiers.NONE, KEY_RIGHT_BRACE))
        put('}', HidKeyStroke(KeyModifiers.LSHIFT, KEY_RIGHT_BRACE))
        put('\\', HidKeyStroke(KeyModifiers.NONE, KEY_BACKSLASH))
        put('|', HidKeyStroke(KeyModifiers.LSHIFT, KEY_BACKSLASH))
        put(';', HidKeyStroke(KeyModifiers.NONE, KEY_SEMICOLON))
        put(':', HidKeyStroke(KeyModifiers.LSHIFT, KEY_SEMICOLON))
        put('\'', HidKeyStroke(KeyModifiers.NONE, KEY_APOSTROPHE))
        put('"', HidKeyStroke(KeyModifiers.LSHIFT, KEY_APOSTROPHE))
        put('`', HidKeyStroke(KeyModifiers.NONE, KEY_GRAVE))
        put('~', HidKeyStroke(KeyModifiers.LSHIFT, KEY_GRAVE))
        put(',', HidKeyStroke(KeyModifiers.NONE, KEY_COMMA))
        put('<', HidKeyStroke(KeyModifiers.LSHIFT, KEY_COMMA))
        put('.', HidKeyStroke(KeyModifiers.NONE, KEY_DOT))
        put('>', HidKeyStroke(KeyModifiers.LSHIFT, KEY_DOT))
        put('/', HidKeyStroke(KeyModifiers.NONE, KEY_SLASH))
        put('?', HidKeyStroke(KeyModifiers.LSHIFT, KEY_SLASH))
    }

    private val namedKeys: Map<String, Int> = mapOf(
        "enter" to KEY_ENTER,
        "return" to KEY_ENTER,
        "ret" to KEY_ENTER,
        "esc" to KEY_ESC,
        "escape" to KEY_ESC,
        "backspace" to KEY_BACKSPACE,
        "bksp" to KEY_BACKSPACE,
        "bs" to KEY_BACKSPACE,
        "tab" to KEY_TAB,
        "space" to KEY_SPACE,
        "spc" to KEY_SPACE,
        "capslock" to KEY_CAPS_LOCK,
        "caps" to KEY_CAPS_LOCK,
        "f1" to KEY_F1,
        "f2" to KEY_F2,
        "f3" to KEY_F3,
        "f4" to KEY_F4,
        "f5" to KEY_F5,
        "f6" to KEY_F6,
        "f7" to KEY_F7,
        "f8" to KEY_F8,
        "f9" to KEY_F9,
        "f10" to KEY_F10,
        "f11" to KEY_F11,
        "f12" to KEY_F12,
        "prtscr" to KEY_PRINT_SCREEN,
        "prtsc" to KEY_PRINT_SCREEN,
        "printscreen" to KEY_PRINT_SCREEN,
        "print" to KEY_PRINT_SCREEN,
        "scrolllock" to KEY_SCROLL_LOCK,
        "scrlk" to KEY_SCROLL_LOCK,
        "pause" to KEY_PAUSE,
        "insert" to KEY_INSERT,
        "ins" to KEY_INSERT,
        "home" to KEY_HOME,
        "pgup" to KEY_PAGE_UP,
        "pageup" to KEY_PAGE_UP,
        "delete" to KEY_DELETE,
        "del" to KEY_DELETE,
        "end" to KEY_END,
        "pgdn" to KEY_PAGE_DOWN,
        "pagedown" to KEY_PAGE_DOWN,
        "right" to KEY_RIGHT,
        "arrowright" to KEY_RIGHT,
        "left" to KEY_LEFT,
        "arrowleft" to KEY_LEFT,
        "down" to KEY_DOWN,
        "arrowdown" to KEY_DOWN,
        "up" to KEY_UP,
        "arrowup" to KEY_UP,
        "numlock" to KEY_NUM_LOCK,
        "menu" to KEY_MENU,
        "apps" to KEY_MENU,
        // Numpad aliases
        "kp0" to KEY_KP_0, "num0" to KEY_KP_0, "numpad0" to KEY_KP_0,
        "kp1" to KEY_KP_1, "num1" to KEY_KP_1, "numpad1" to KEY_KP_1,
        "kp2" to KEY_KP_2, "num2" to KEY_KP_2, "numpad2" to KEY_KP_2,
        "kp3" to KEY_KP_3, "num3" to KEY_KP_3, "numpad3" to KEY_KP_3,
        "kp4" to KEY_KP_4, "num4" to KEY_KP_4, "numpad4" to KEY_KP_4,
        "kp5" to KEY_KP_5, "num5" to KEY_KP_5, "numpad5" to KEY_KP_5,
        "kp6" to KEY_KP_6, "num6" to KEY_KP_6, "numpad6" to KEY_KP_6,
        "kp7" to KEY_KP_7, "num7" to KEY_KP_7, "numpad7" to KEY_KP_7,
        "kp8" to KEY_KP_8, "num8" to KEY_KP_8, "numpad8" to KEY_KP_8,
        "kp9" to KEY_KP_9, "num9" to KEY_KP_9, "numpad9" to KEY_KP_9,
        "kpplus" to KEY_KP_PLUS, "numplus" to KEY_KP_PLUS, "numpadplus" to KEY_KP_PLUS,
        "kpminus" to KEY_KP_MINUS, "numminus" to KEY_KP_MINUS, "numpadminus" to KEY_KP_MINUS,
        "kpmul" to KEY_KP_MULTIPLY, "kpasterisk" to KEY_KP_MULTIPLY, "nummul" to KEY_KP_MULTIPLY, "numpadmul" to KEY_KP_MULTIPLY,
        "kpdiv" to KEY_KP_DIVIDE, "kpslash" to KEY_KP_DIVIDE, "numdiv" to KEY_KP_DIVIDE, "numpaddiv" to KEY_KP_DIVIDE,
        "kpenter" to KEY_KP_ENTER, "numenter" to KEY_KP_ENTER, "numpadenter" to KEY_KP_ENTER,
        "kpdot" to KEY_KP_DOT, "numdot" to KEY_KP_DOT, "numpaddot" to KEY_KP_DOT,
    )

    fun forChar(ch: Char): HidKeyStroke? = charTable[ch]

    fun forNamedKey(name: String): Int? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val normalized = trimmed.lowercase(Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "")
        namedKeys[normalized]?.let { return it }
        if (trimmed.length == 1) {
            return charTable[trimmed[0]]?.usageId
        }
        return null
    }

    /**
     * Resolves a modifier name into a [KeyModifiers] bitmask.
     * The `mod` token adapts to [os]: Left GUI (Command) on macOS, Left Ctrl on Windows/Linux.
     */
    fun modifierForName(name: String, os: TargetOs = TargetOs.WINDOWS): Int? {
        val normalized = name.trim().lowercase(Locale.ROOT).replace("_", "").replace(" ", "")
        return when (normalized) {
            "mod" -> if (os == TargetOs.MACOS) KeyModifiers.LGUI else KeyModifiers.LCTRL
            "ctrl", "control", "lctrl", "leftctrl" -> KeyModifiers.LCTRL
            "rctrl", "rightctrl" -> KeyModifiers.RCTRL
            "shift", "lshift", "leftshift" -> KeyModifiers.LSHIFT
            "rshift", "rightshift" -> KeyModifiers.RSHIFT
            "alt", "opt", "option", "lalt", "leftalt" -> KeyModifiers.LALT
            "ralt", "rightalt", "altgr" -> KeyModifiers.RALT
            "win", "windows", "gui", "cmd", "command", "meta", "super", "lgui", "lwin", "lcmd" -> KeyModifiers.LGUI
            "rgui", "rwin", "rcmd", "rightgui", "rightwin", "rightcmd" -> KeyModifiers.RGUI
            else -> null
        }
    }

    fun strokeForNamedOrChar(name: String): HidKeyStroke? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val normalized = trimmed.lowercase(Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "")
        namedKeys[normalized]?.let { return HidKeyStroke(KeyModifiers.NONE, it) }
        if (trimmed.length == 1) {
            return charTable[trimmed[0]]
        }
        return null
    }

    fun mappedChars(): Set<Char> = charTable.keys
}
