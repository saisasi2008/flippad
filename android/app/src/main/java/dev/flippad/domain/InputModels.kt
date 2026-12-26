package dev.flippad.domain

object MouseButtons {
    const val LEFT: Int = 1 shl 0
    const val RIGHT: Int = 1 shl 1
    const val MIDDLE: Int = 1 shl 2
    const val BACK: Int = 1 shl 3
    const val FORWARD: Int = 1 shl 4
    const val ALL_MASK: Int = LEFT or RIGHT or MIDDLE or BACK or FORWARD
}

data class MouseState(
    val dx: Int = 0,
    val dy: Int = 0,
    val wheel: Int = 0,
    val pan: Int = 0,
    val buttons: Int = 0,
) {
    companion object {
        val IDLE = MouseState()
    }
}

object KeyModifiers {
    const val NONE: Int = 0
    const val LCTRL: Int = 1 shl 0
    const val LSHIFT: Int = 1 shl 1
    const val LALT: Int = 1 shl 2
    const val LGUI: Int = 1 shl 3
    const val RCTRL: Int = 1 shl 4
    const val RSHIFT: Int = 1 shl 5
    const val RALT: Int = 1 shl 6
    const val RGUI: Int = 1 shl 7
    const val ALL_MASK: Int = 0xFF
}

data class KeyEventPayload(
    val modifiers: Int = 0,
    val usages: List<Int> = emptyList(),
) {
    companion object {
        val EMPTY = KeyEventPayload()
    }
}

object GamepadButtons {
    const val A: Int = 1
    const val B: Int = 2
    const val X: Int = 4
    const val Y: Int = 8
    const val LB: Int = 16
    const val RB: Int = 32
    const val LT_BTN: Int = 64
    const val RT_BTN: Int = 128
    const val BACK: Int = 256
    const val START: Int = 512
    const val LS: Int = 1024
    const val RS: Int = 2048
    const val HOME: Int = 4096
}

/**
 * Normalized gamepad snapshot shared across transports.
 * Sticks [lx], [ly], [rx], [ry] use -1f..1f (negative Y = up, positive Y = down).
 * Triggers [lt], [rt] use 0f..1f.
 * D-pad [dpadX], [dpadY] use -1, 0, or 1 (-1 Y = up, +1 Y = down).
 * [buttons] is a bitmask from [GamepadButtons].
 */
data class GamepadState(
    val lx: Float = 0f,
    val ly: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f,
    val lt: Float = 0f,
    val rt: Float = 0f,
    val dpadX: Int = 0,
    val dpadY: Int = 0,
    val buttons: Int = 0,
) {
    companion object {
        val NEUTRAL = GamepadState()
    }
}
