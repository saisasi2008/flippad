package dev.flippad.transport

import dev.flippad.domain.ChordScheduler
import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.FlipPadTransport
import dev.flippad.domain.GamepadState
import dev.flippad.domain.KeyEventPayload
import dev.flippad.domain.MacroStep
import dev.flippad.domain.MouseState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun MouseState.toWireMessage(): WireMessage.Mouse = WireMessage.Mouse(
    dx = dx,
    dy = dy,
    wheel = wheel,
    pan = pan,
    btn = btnMaskOrRaw(buttons),
)

internal fun KeyEventPayload.toWireMessage(): WireMessage.Key = WireMessage.Key(
    mod = modifiers and 0xFF,
    keys = usages.take(6),
)

internal fun ConsumerControl?.toWireMessage(): WireMessage.Consumer =
    WireMessage.Consumer(id = this?.usageId ?: 0)

internal fun GamepadState.toWireMessage(): WireMessage.Gamepad = WireMessage.Gamepad(
    lx = lx.coerceIn(-1f, 1f),
    ly = ly.coerceIn(-1f, 1f),
    rx = rx.coerceIn(-1f, 1f),
    ry = ry.coerceIn(-1f, 1f),
    lt = lt.coerceIn(0f, 1f),
    rt = rt.coerceIn(0f, 1f),
    dx = dpadX.coerceIn(-1, 1),
    dy = dpadY.coerceIn(-1, 1),
    btn = buttons,
)

private fun btnMaskOrRaw(buttons: Int): Int = buttons and 0x1F

internal suspend fun executeMacroSteps(
    transport: FlipPadTransport,
    steps: List<MacroStep>,
    chordIntervalMs: Long,
) {
    val interval = ChordScheduler.clampInterval(chordIntervalMs)
    for (step in steps) {
        when (step) {
            is MacroStep.TypeText -> {
                if (step.text.isNotEmpty()) transport.sendText(step.text)
            }
            is MacroStep.KeyCombo -> {
                ChordScheduler.sendChord(step.modifiers, step.usages, interval) { mod, keys ->
                    transport.sendKeyboard(KeyEventPayload(mod, keys))
                }
            }
            is MacroStep.Consumer -> {
                try {
                    transport.sendConsumer(step.control)
                    delay(interval.coerceAtLeast(18L))
                } finally {
                    withContext(NonCancellable) {
                        transport.sendConsumer(null)
                    }
                }
            }
            is MacroStep.DelayMs -> {
                if (step.millis > 0L) delay(step.millis)
            }
            is MacroStep.MouseClick -> {
                try {
                    transport.sendMouse(MouseState(buttons = step.buttonMask))
                    delay(interval.coerceAtLeast(18L))
                } finally {
                    withContext(NonCancellable) {
                        transport.sendMouse(MouseState.IDLE)
                    }
                }
            }
        }
    }
}
