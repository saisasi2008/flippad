package dev.flippad.transport

import dev.flippad.domain.ActionSequenceParser
import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.HidCharMap
import dev.flippad.domain.KeyModifiers
import dev.flippad.domain.MacroStep
import dev.flippad.domain.TargetOs
import java.util.Locale

/**
 * Maps Deck system commands (sent natively over Wi-Fi/USB as `{"t":"system","cmd":"..."}`)
 * into Bluetooth HID ConsumerControl or OS-aware keyboard shortcuts/macros so every Deck
 * button works identically across all three transports.
 */
object DeckCommandFallback {

    /**
     * Exact set of `system` commands natively implemented by `protocol/schema.md` and
     * `windows-companion-rs/src/input.rs`. All other Deck commands (e.g. `prev`, `play_pause`,
     * `next`, `close_tab`, `new_tab`) must route via [resolve] over HID/Consumer/Key events
     * on Wi-Fi and USB-ADB as well as Bluetooth HID.
     */
    val NATIVE_SYSTEM_COMMANDS: Set<String> = setOf(
        "lock",
        "desktop",
        "taskmgr",
        "alttab",
        "screenshot",
        "sleep",
        "vol_up",
        "vol_down",
        "mute",
        "bright_up",
        "bright_down",
    )

    fun normalize(cmd: String): String =
        cmd.trim().lowercase(Locale.ROOT).replace('-', '_')

    fun isNativeSystemCommand(cmd: String): Boolean =
        normalize(cmd) in NATIVE_SYSTEM_COMMANDS

    sealed interface Action {
        data class Consumer(val control: ConsumerControl) : Action
        data class Chord(val modifiers: Int, val usages: List<Int>) : Action
        data class Steps(val steps: List<MacroStep>) : Action
    }

    fun resolve(cmd: String, os: TargetOs = TargetOs.WINDOWS): Action? {
        val normalized = normalize(cmd)
        val mod = if (os == TargetOs.MACOS) KeyModifiers.LGUI else KeyModifiers.LCTRL
        return when (normalized) {
            "vol_up", "volume_up" -> Action.Consumer(ConsumerControl.VOLUME_UP)
            "vol_down", "volume_down" -> Action.Consumer(ConsumerControl.VOLUME_DOWN)
            "mute", "vol_mute" -> Action.Consumer(ConsumerControl.MUTE)
            "prev", "prev_track", "previous" -> Action.Consumer(ConsumerControl.PREV_TRACK)
            "play", "pause", "play_pause" -> Action.Consumer(ConsumerControl.PLAY_PAUSE)
            "next", "next_track" -> Action.Consumer(ConsumerControl.NEXT_TRACK)
            "bright_up", "brightness_up" -> Action.Consumer(ConsumerControl.BRIGHTNESS_UP)
            "bright_down", "brightness_down" -> Action.Consumer(ConsumerControl.BRIGHTNESS_DOWN)
            "sleep" -> Action.Consumer(ConsumerControl.SLEEP)
            "calc", "calculator" -> Action.Consumer(ConsumerControl.CALC)
            "browser_home" -> Action.Consumer(ConsumerControl.BROWSER_HOME)
            "search" -> Action.Consumer(ConsumerControl.SEARCH)

            "lock" -> when (os) {
                TargetOs.MACOS -> Action.Chord(
                    KeyModifiers.LCTRL or KeyModifiers.LGUI,
                    listOf(usage('q')),
                )
                TargetOs.WINDOWS, TargetOs.LINUX -> Action.Chord(
                    KeyModifiers.LGUI,
                    listOf(usage('l')),
                )
            }

            "desktop", "show_desktop" -> when (os) {
                TargetOs.MACOS -> Action.Chord(KeyModifiers.NONE, listOf(HidCharMap.KEY_F11))
                TargetOs.WINDOWS, TargetOs.LINUX -> Action.Chord(KeyModifiers.LGUI, listOf(usage('d')))
            }

            "taskmgr", "task_mgr", "task_manager" -> when (os) {
                TargetOs.WINDOWS -> Action.Chord(
                    KeyModifiers.LCTRL or KeyModifiers.LSHIFT,
                    listOf(HidCharMap.KEY_ESC),
                )
                TargetOs.LINUX -> Action.Chord(
                    KeyModifiers.LCTRL or KeyModifiers.LSHIFT,
                    listOf(HidCharMap.KEY_ESC),
                )
                TargetOs.MACOS -> Action.Chord(
                    KeyModifiers.LALT or KeyModifiers.LGUI,
                    listOf(HidCharMap.KEY_ESC),
                )
            }

            "alttab", "alt_tab" -> when (os) {
                TargetOs.MACOS -> Action.Chord(KeyModifiers.LGUI, listOf(HidCharMap.KEY_TAB))
                TargetOs.WINDOWS, TargetOs.LINUX -> Action.Chord(KeyModifiers.LALT, listOf(HidCharMap.KEY_TAB))
            }

            "screenshot" -> when (os) {
                TargetOs.WINDOWS -> Action.Chord(
                    KeyModifiers.LGUI or KeyModifiers.LSHIFT,
                    listOf(usage('s')),
                )
                TargetOs.LINUX -> Action.Chord(KeyModifiers.NONE, listOf(HidCharMap.KEY_PRINT_SCREEN))
                TargetOs.MACOS -> Action.Chord(
                    KeyModifiers.LGUI or KeyModifiers.LSHIFT,
                    listOf(usage('4')),
                )
            }

            "close_tab" -> Action.Chord(mod, listOf(usage('w')))
            "new_tab" -> Action.Chord(mod, listOf(usage('t')))
            "undo" -> Action.Chord(mod, listOf(usage('z')))
            "copy" -> Action.Chord(mod, listOf(usage('c')))
            "paste" -> Action.Chord(mod, listOf(usage('v')))

            "terminal" -> when (os) {
                TargetOs.WINDOWS -> Action.Steps(
                    ActionSequenceParser.parse("{Win+R}{250ms}powershell{Enter}", os)
                )
                TargetOs.LINUX -> Action.Chord(
                    KeyModifiers.LCTRL or KeyModifiers.LALT,
                    listOf(usage('t')),
                )
                TargetOs.MACOS -> Action.Steps(
                    ActionSequenceParser.parse("{Cmd+Space}{250ms}Terminal{Enter}", os)
                )
            }

            else -> null
        }
    }

    private fun usage(ch: Char): Int = HidCharMap.forChar(ch)?.usageId ?: 0
}
