package dev.flippad.transport

import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.HidCharMap
import dev.flippad.domain.KeyModifiers
import dev.flippad.domain.MacroStep
import dev.flippad.domain.TargetOs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckCommandFallbackTest {

    @Test
    fun consumerMediaAndPowerCommandsMapDirectly() {
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.VOLUME_UP),
            DeckCommandFallback.resolve("vol_up"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.VOLUME_DOWN),
            DeckCommandFallback.resolve("VOL_DOWN"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.MUTE),
            DeckCommandFallback.resolve("mute"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.PLAY_PAUSE),
            DeckCommandFallback.resolve("play-pause"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.PREV_TRACK),
            DeckCommandFallback.resolve("prev_track"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.NEXT_TRACK),
            DeckCommandFallback.resolve("next_track"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.BRIGHTNESS_UP),
            DeckCommandFallback.resolve("bright_up"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.BRIGHTNESS_DOWN),
            DeckCommandFallback.resolve("bright_down"),
        )
        assertEquals(
            DeckCommandFallback.Action.Consumer(ConsumerControl.SLEEP),
            DeckCommandFallback.resolve("sleep"),
        )
    }

    @Test
    fun osAwareSystemShortcutsMatchTargetOs() {
        val winLock = DeckCommandFallback.resolve("lock", TargetOs.WINDOWS) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.LGUI, winLock.modifiers)
        assertEquals(listOf(HidCharMap.forChar('l')!!.usageId), winLock.usages)

        val macLock = DeckCommandFallback.resolve("lock", TargetOs.MACOS) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.LCTRL or KeyModifiers.LGUI, macLock.modifiers)
        assertEquals(listOf(HidCharMap.forChar('q')!!.usageId), macLock.usages)

        val winTask = DeckCommandFallback.resolve("taskmgr", TargetOs.WINDOWS) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.LCTRL or KeyModifiers.LSHIFT, winTask.modifiers)
        assertEquals(listOf(HidCharMap.KEY_ESC), winTask.usages)

        val macTab = DeckCommandFallback.resolve("alttab", TargetOs.MACOS) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.LGUI, macTab.modifiers)
        assertEquals(listOf(HidCharMap.KEY_TAB), macTab.usages)

        val linuxShot = DeckCommandFallback.resolve("screenshot", TargetOs.LINUX) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.NONE, linuxShot.modifiers)
        assertEquals(listOf(HidCharMap.KEY_PRINT_SCREEN), linuxShot.usages)
    }

    @Test
    fun editAndBrowserCommandsFollowOsModifier() {
        val winCopy = DeckCommandFallback.resolve("copy", TargetOs.WINDOWS) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.LCTRL, winCopy.modifiers)
        assertEquals(listOf(HidCharMap.forChar('c')!!.usageId), winCopy.usages)

        val macCloseTab = DeckCommandFallback.resolve("close_tab", TargetOs.MACOS) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.LGUI, macCloseTab.modifiers)
        assertEquals(listOf(HidCharMap.forChar('w')!!.usageId), macCloseTab.usages)
    }

    @Test
    fun terminalCommandProducesStepsOrChord() {
        val winTerm = DeckCommandFallback.resolve("terminal", TargetOs.WINDOWS) as DeckCommandFallback.Action.Steps
        assertTrue(winTerm.steps.any { it is MacroStep.KeyCombo })
        assertTrue(winTerm.steps.any { it is MacroStep.TypeText && it.text.contains("powershell") })

        val linuxTerm = DeckCommandFallback.resolve("terminal", TargetOs.LINUX) as DeckCommandFallback.Action.Chord
        assertEquals(KeyModifiers.LCTRL or KeyModifiers.LALT, linuxTerm.modifiers)
    }

    @Test
    fun nativeSystemCommandSetMatchesCompanionSchemaAndNonNativeFallback() {
        val expectedNative = setOf(
            "lock", "desktop", "taskmgr", "alttab", "screenshot",
            "sleep", "vol_up", "vol_down", "mute", "bright_up", "bright_down",
        )
        assertEquals(expectedNative, DeckCommandFallback.NATIVE_SYSTEM_COMMANDS)
        for (cmd in expectedNative) {
            assertTrue("Expected native: $cmd", DeckCommandFallback.isNativeSystemCommand(cmd))
        }
        assertTrue(DeckCommandFallback.isNativeSystemCommand("  VOL-UP "))

        // DeckScreen buttons NOT in companion's 11 native system commands must fall back cleanly
        val nonNativeDeckCmds = listOf("prev", "play_pause", "next", "close_tab", "new_tab")
        for (cmd in nonNativeDeckCmds) {
            assertTrue("Expected non-native: $cmd", !DeckCommandFallback.isNativeSystemCommand(cmd))
            val action = DeckCommandFallback.resolve(cmd, TargetOs.WINDOWS)
            assertTrue("Expected fallback action for $cmd", action != null)
        }
    }

    @Test
    fun unknownCommandReturnsNull() {
        assertNull(DeckCommandFallback.resolve("nonexistent_cmd"))
    }
}
