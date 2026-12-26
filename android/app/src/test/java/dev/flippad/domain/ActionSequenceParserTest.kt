package dev.flippad.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionSequenceParserTest {

    @Test
    fun parsesShortcutsAndSpecialTokens() {
        val steps = ActionSequenceParser.parse("{Win+D}{Ctrl+Shift+Esc}{Alt+Tab}{500ms}{Enter}{Tab}")
        assertEquals(
            listOf(
                MacroStep.KeyCombo(KeyModifiers.LGUI, listOf(0x07)), // D
                MacroStep.KeyCombo(KeyModifiers.LCTRL or KeyModifiers.LSHIFT, listOf(HidCharMap.KEY_ESC)),
                MacroStep.KeyCombo(KeyModifiers.LALT, listOf(HidCharMap.KEY_TAB)),
                MacroStep.DelayMs(500L),
                MacroStep.KeyCombo(0, listOf(HidCharMap.KEY_ENTER)),
                MacroStep.KeyCombo(0, listOf(HidCharMap.KEY_TAB)),
            ),
            steps,
        )
    }

    @Test
    fun parsesConsumerAndMouseClickTokens() {
        val steps = ActionSequenceParser.parse(
            "{VOL_UP}{VOL_DOWN}{MUTE}{PLAY_PAUSE}{PREV_TRACK}{NEXT_TRACK}{SLEEP}{CLICK_LEFT}{CLICK_RIGHT}{CLICK_MIDDLE}"
        )
        assertEquals(
            listOf(
                MacroStep.Consumer(ConsumerControl.VOLUME_UP),
                MacroStep.Consumer(ConsumerControl.VOLUME_DOWN),
                MacroStep.Consumer(ConsumerControl.MUTE),
                MacroStep.Consumer(ConsumerControl.PLAY_PAUSE),
                MacroStep.Consumer(ConsumerControl.PREV_TRACK),
                MacroStep.Consumer(ConsumerControl.NEXT_TRACK),
                MacroStep.Consumer(ConsumerControl.SLEEP),
                MacroStep.MouseClick(MouseButtons.LEFT),
                MacroStep.MouseClick(MouseButtons.RIGHT),
                MacroStep.MouseClick(MouseButtons.MIDDLE),
            ),
            steps,
        )
    }

    @Test
    fun resolvesOsAwareModTokenAndTreatsUppercaseKeycapsAsUnshifted() {
        val win = ActionSequenceParser.parse("{mod+C}", TargetOs.WINDOWS)
        val linux = ActionSequenceParser.parse("{mod+C}", TargetOs.LINUX)
        val mac = ActionSequenceParser.parse("{mod+C}", TargetOs.MACOS)

        assertEquals(listOf(MacroStep.KeyCombo(KeyModifiers.LCTRL, listOf(0x06))), win)
        assertEquals(win, linux)
        assertEquals(listOf(MacroStep.KeyCombo(KeyModifiers.LGUI, listOf(0x06))), mac)

        val explicitShift = ActionSequenceParser.parse("{mod+Shift+C}", TargetOs.WINDOWS)
        assertEquals(listOf(MacroStep.KeyCombo(KeyModifiers.LCTRL or KeyModifiers.LSHIFT, listOf(0x06))), explicitShift)

        val winLock = ActionSequenceParser.parse("{Win+L}", TargetOs.WINDOWS)
        assertEquals(listOf(MacroStep.KeyCombo(KeyModifiers.LGUI, listOf(0x0F))), winLock)

        val screenshot = ActionSequenceParser.parse("{Win+Shift+S}", TargetOs.WINDOWS)
        assertEquals(listOf(MacroStep.KeyCombo(KeyModifiers.LGUI or KeyModifiers.LSHIFT, listOf(0x16))), screenshot)
    }

    @Test
    fun handlesEscapedBracesLiteralTextAndEdgeCases() {
        assertEquals(emptyList<MacroStep>(), ActionSequenceParser.parse(""))
        assertEquals(emptyList<MacroStep>(), ActionSequenceParser.parse("{}"))

        val escaped = ActionSequenceParser.parse("Hello {{world}}!{Enter}")
        assertEquals(
            listOf(
                MacroStep.TypeText("Hello {world}!"),
                MacroStep.KeyCombo(0, listOf(HidCharMap.KEY_ENTER)),
            ),
            escaped,
        )

        val unclosed = ActionSequenceParser.parse("abc{Win+D")
        assertEquals(listOf(MacroStep.TypeText("abc{Win+D")), unclosed)

        val unknown = ActionSequenceParser.parse("pre {NOT_A_KEY} post")
        assertEquals(listOf(MacroStep.TypeText("pre {NOT_A_KEY} post")), unknown)

        val secondsDelay = ActionSequenceParser.parse("{2s}{delay:150ms}{999s}")
        assertEquals(
            listOf(
                MacroStep.DelayMs(2000L),
                MacroStep.DelayMs(150L),
                MacroStep.DelayMs(60_000L),
            ),
            secondsDelay,
        )

        val literalPlus = ActionSequenceParser.parse("{Ctrl++}")
        assertEquals(
            listOf(MacroStep.KeyCombo(KeyModifiers.LCTRL or KeyModifiers.LSHIFT, listOf(HidCharMap.KEY_EQUAL))),
            literalPlus,
        )

        // Pure numeric braces without qualifier remain literal text
        assertEquals(listOf(MacroStep.TypeText("{42}")), ActionSequenceParser.parse("{42}"))
    }

    @Test
    fun builtInPresetsAllParseNonEmptyAndExactModifiers() {
        assertEquals(12, DefaultMacroPresets.size)
        for (os in TargetOs.entries) {
            for (preset in BuiltInMacros.forOs(os)) {
                val parsed = ActionSequenceParser.parse(preset.sequence, os)
                assertTrue("Preset ${preset.id} failed to parse for $os", parsed.isNotEmpty())
            }
        }
        val copy = DefaultMacroPresets.first { it.id == "copy" }
        assertEquals(
            listOf(MacroStep.KeyCombo(KeyModifiers.LCTRL, listOf(0x06))),
            ActionSequenceParser.parse(copy.sequence, TargetOs.WINDOWS),
        )
        assertEquals(
            listOf(MacroStep.KeyCombo(KeyModifiers.LGUI, listOf(0x06))),
            ActionSequenceParser.parse(copy.sequence, TargetOs.MACOS),
        )
        val desktop = DefaultMacroPresets.first { it.id == "show_desktop" }
        assertEquals(
            listOf(MacroStep.KeyCombo(KeyModifiers.LGUI, listOf(0x07))),
            ActionSequenceParser.parse(desktop.sequence, TargetOs.WINDOWS),
        )
    }
}
