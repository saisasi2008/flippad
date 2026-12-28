package dev.flippad.domain

import java.util.Locale

sealed interface MacroStep {
    data class TypeText(val text: String) : MacroStep
    data class KeyCombo(val modifiers: Int, val usages: List<Int>) : MacroStep
    data class Consumer(val control: ConsumerControl) : MacroStep
    data class DelayMs(val millis: Long) : MacroStep
    data class MouseClick(val buttonMask: Int) : MacroStep
}

data class MacroPreset(
    val id: String,
    val name: String,
    val sequence: String,
    val category: String = "System",
    val isBuiltIn: Boolean = false,
    val icon: String = "bolt",
)

/**
 * Parses FlipPad bracket DSL sequences into typed [MacroStep] instructions.
 *
 * Examples:
 * - `{Win+D}` -> KeyCombo(LGUI, [D])
 * - `{Ctrl+Shift+Esc}` -> KeyCombo(LCTRL|LSHIFT, [Esc])
 * - `{mod+C}` -> Ctrl+C on Windows/Linux, Cmd+C on macOS
 * - `{500ms}` / `{2s}` -> DelayMs
 * - `{VOL_UP}` / `{PLAY_PAUSE}` / `{MUTE}` -> Consumer
 * - `{CLICK_LEFT}` / `{CLICK_RIGHT}` -> MouseClick
 * - `{{literal}}` -> TypeText("{literal}")
 */
object ActionSequenceParser {
    private const val MAX_DELAY_MS = 60_000L
    private const val MAX_TOTAL_DELAY_MS = 120_000L
    private const val MAX_STEPS = 256

    private val consumerAliases: Map<String, ConsumerControl> = mapOf(
        "MUTE" to ConsumerControl.MUTE,
        "VOL_MUTE" to ConsumerControl.MUTE,
        "VOL_DOWN" to ConsumerControl.VOLUME_DOWN,
        "VOLUME_DOWN" to ConsumerControl.VOLUME_DOWN,
        "VOLDN" to ConsumerControl.VOLUME_DOWN,
        "VOL_UP" to ConsumerControl.VOLUME_UP,
        "VOLUME_UP" to ConsumerControl.VOLUME_UP,
        "VOLUP" to ConsumerControl.VOLUME_UP,
        "PREV" to ConsumerControl.PREV_TRACK,
        "PREV_TRACK" to ConsumerControl.PREV_TRACK,
        "PREVIOUS" to ConsumerControl.PREV_TRACK,
        "PLAY_PAUSE" to ConsumerControl.PLAY_PAUSE,
        "PLAYPAUSE" to ConsumerControl.PLAY_PAUSE,
        "PLAY" to ConsumerControl.PLAY_PAUSE,
        "PAUSE" to ConsumerControl.PLAY_PAUSE,
        "NEXT" to ConsumerControl.NEXT_TRACK,
        "NEXT_TRACK" to ConsumerControl.NEXT_TRACK,
        "BRIGHT_DOWN" to ConsumerControl.BRIGHTNESS_DOWN,
        "BRIGHTNESS_DOWN" to ConsumerControl.BRIGHTNESS_DOWN,
        "BRIGHTDN" to ConsumerControl.BRIGHTNESS_DOWN,
        "BRIGHT_UP" to ConsumerControl.BRIGHTNESS_UP,
        "BRIGHTNESS_UP" to ConsumerControl.BRIGHTNESS_UP,
        "BRIGHTUP" to ConsumerControl.BRIGHTNESS_UP,
        "SLEEP" to ConsumerControl.SLEEP,
        "CALC" to ConsumerControl.CALC,
        "CALCULATOR" to ConsumerControl.CALC,
        "BROWSER_HOME" to ConsumerControl.BROWSER_HOME,
        "SEARCH" to ConsumerControl.SEARCH,
    )

    private val mouseClickAliases: Map<String, Int> = mapOf(
        "CLICK_LEFT" to MouseButtons.LEFT,
        "LEFT_CLICK" to MouseButtons.LEFT,
        "LCLICK" to MouseButtons.LEFT,
        "CLICK_RIGHT" to MouseButtons.RIGHT,
        "RIGHT_CLICK" to MouseButtons.RIGHT,
        "RCLICK" to MouseButtons.RIGHT,
        "CLICK_MIDDLE" to MouseButtons.MIDDLE,
        "MIDDLE_CLICK" to MouseButtons.MIDDLE,
        "MCLICK" to MouseButtons.MIDDLE,
        "CLICK_BACK" to MouseButtons.BACK,
        "MOUSE_BACK" to MouseButtons.BACK,
        "CLICK_FWD" to MouseButtons.FORWARD,
        "CLICK_FORWARD" to MouseButtons.FORWARD,
        "MOUSE_FWD" to MouseButtons.FORWARD,
    )

    private val delayRegex = Regex("""^(?:(?:delay|wait):)?(\d+)(ms|s)?$""", RegexOption.IGNORE_CASE)

    fun parse(raw: String, os: TargetOs = TargetOs.WINDOWS): List<MacroStep> {
        if (raw.isEmpty()) return emptyList()

        val steps = mutableListOf<MacroStep>()
        val textBuffer = StringBuilder()

        fun flushText() {
            if (textBuffer.isNotEmpty()) {
                val text = textBuffer.toString()
                textBuffer.setLength(0)
                val last = steps.lastOrNull()
                if (last is MacroStep.TypeText) {
                    steps[steps.lastIndex] = MacroStep.TypeText(last.text + text)
                } else {
                    steps.add(MacroStep.TypeText(text))
                }
            }
        }

        var i = 0
        var totalDelayMs = 0L
        while (i < raw.length && steps.size < MAX_STEPS) {
            val ch = raw[i]
            when (ch) {
                '{' -> {
                    if (i + 1 < raw.length && raw[i + 1] == '{') {
                        textBuffer.append('{')
                        i += 2
                        continue
                    }
                    val closeIndex = raw.indexOf('}', startIndex = i + 1)
                    if (closeIndex == -1) {
                        textBuffer.append(raw.substring(i))
                        break
                    }
                    val token = raw.substring(i + 1, closeIndex)
                    val parsed = parseToken(token, os)
                    if (parsed != null) {
                        flushText()
                        if (steps.size >= MAX_STEPS) break
                        if (parsed is MacroStep.DelayMs) {
                            val remaining = (MAX_TOTAL_DELAY_MS - totalDelayMs).coerceAtLeast(0L)
                            val capped = parsed.millis.coerceAtMost(remaining)
                            if (capped > 0L) {
                                totalDelayMs += capped
                                steps.add(MacroStep.DelayMs(capped))
                            }
                        } else {
                            steps.add(parsed)
                        }
                    } else if (token.isNotEmpty()) {
                        textBuffer.append('{').append(token).append('}')
                    }
                    i = closeIndex + 1
                }
                '}' -> {
                    if (i + 1 < raw.length && raw[i + 1] == '}') {
                        textBuffer.append('}')
                        i += 2
                    } else {
                        textBuffer.append('}')
                        i += 1
                    }
                }
                else -> {
                    textBuffer.append(ch)
                    i += 1
                }
            }
        }

        flushText()
        return steps
    }

    private fun parseToken(token: String, os: TargetOs): MacroStep? {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return null

        // 1. Delay token: {500ms}, {2s}, {delay:250}
        delayRegex.matchEntire(trimmed)?.let { match ->
            val hasExplicitQualifier = trimmed.contains(':') || match.groupValues[2].isNotEmpty()
            if (hasExplicitQualifier) {
                val amount = match.groupValues[1].toLongOrNull() ?: return null
                val unit = match.groupValues[2].lowercase(Locale.ROOT)
                val millis = if (unit == "s") {
                    amount.coerceAtMost(MAX_DELAY_MS / 1000L) * 1000L
                } else {
                    amount.coerceAtMost(MAX_DELAY_MS)
                }
                return MacroStep.DelayMs(millis.coerceIn(0L, MAX_DELAY_MS))
            }
        }

        val upper = trimmed.uppercase(Locale.ROOT).replace('-', '_').replace(' ', '_')

        // 2. Consumer media/power controls
        consumerAliases[upper]?.let { return MacroStep.Consumer(it) }

        // 3. Mouse click actions
        mouseClickAliases[upper]?.let { return MacroStep.MouseClick(it) }

        // 4. Key or modifier chord (e.g. Win+D, Ctrl+Shift+Esc, mod+C, Ctrl++)
        val parts = splitChordParts(trimmed)
        if (parts.isEmpty()) return null

        var modifiers = KeyModifiers.NONE
        val usages = mutableListOf<Int>()

        for (part in parts) {
            val mod = HidCharMap.modifierForName(part, os)
            if (mod != null) {
                modifiers = modifiers or mod
                continue
            }
            val normalizedPart = if (part.length == 1 && part[0] in 'A'..'Z') {
                part.lowercase(Locale.ROOT)
            } else {
                part
            }
            val stroke = HidCharMap.strokeForNamedOrChar(normalizedPart)
            if (stroke != null) {
                modifiers = modifiers or stroke.modifiers
                if (stroke.usageId !in usages) {
                    usages.add(stroke.usageId)
                }
            } else {
                // Unknown segment: keep as literal text so typos remain transparent
                return null
            }
        }

        if (modifiers == KeyModifiers.NONE && usages.isEmpty()) return null
        return MacroStep.KeyCombo(modifiers = modifiers, usages = usages.take(6))
    }

    private fun splitChordParts(token: String): List<String> {
        if (token == "+") return listOf("+")
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < token.length) {
            val ch = token[i]
            if (ch == '+') {
                if (current.isEmpty()) {
                    // Leading or repeated '+' means the literal plus key (e.g. Ctrl++)
                    parts.add("+")
                } else {
                    parts.add(current.toString().trim())
                    current.setLength(0)
                    if (i == token.length - 1) {
                        parts.add("+")
                    }
                }
            } else {
                current.append(ch)
            }
            i += 1
        }
        if (current.isNotEmpty()) {
            val tail = current.toString().trim()
            if (tail.isNotEmpty()) parts.add(tail)
        }
        return parts.filter { it.isNotEmpty() }
    }
}

val DefaultMacroPresets: List<MacroPreset> = listOf(
    MacroPreset(id = "lock_pc", name = "Lock PC", sequence = "{Win+L}", category = "System", isBuiltIn = true, icon = "lock"),
    MacroPreset(id = "show_desktop", name = "Show Desktop", sequence = "{Win+D}", category = "Window", isBuiltIn = true, icon = "desktop"),
    MacroPreset(id = "task_mgr", name = "Task Manager", sequence = "{Ctrl+Shift+Esc}", category = "System", isBuiltIn = true, icon = "cpu"),
    MacroPreset(id = "alt_tab", name = "Alt+Tab", sequence = "{Alt+Tab}", category = "Window", isBuiltIn = true, icon = "swap"),
    MacroPreset(id = "screenshot", name = "Screenshot", sequence = "{Win+Shift+S}", category = "System", isBuiltIn = true, icon = "camera"),
    MacroPreset(id = "close_tab", name = "Close Tab", sequence = "{mod+W}", category = "Browser", isBuiltIn = true, icon = "close"),
    MacroPreset(id = "new_tab", name = "New Tab", sequence = "{mod+T}", category = "Browser", isBuiltIn = true, icon = "plus"),
    MacroPreset(id = "undo", name = "Undo", sequence = "{mod+Z}", category = "Edit", isBuiltIn = true, icon = "undo"),
    MacroPreset(id = "copy", name = "Copy", sequence = "{mod+C}", category = "Edit", isBuiltIn = true, icon = "copy"),
    MacroPreset(id = "paste", name = "Paste", sequence = "{mod+V}", category = "Edit", isBuiltIn = true, icon = "paste"),
    MacroPreset(id = "terminal", name = "Terminal", sequence = "{Win+R}{250ms}powershell{Enter}", category = "System", isBuiltIn = true, icon = "terminal"),
    MacroPreset(id = "sleep", name = "Sleep", sequence = "{SLEEP}", category = "Power", isBuiltIn = true, icon = "moon"),
)

object BuiltInMacros {
    val presets: List<MacroPreset> = DefaultMacroPresets

    fun forOs(os: TargetOs): List<MacroPreset> = when (os) {
        TargetOs.WINDOWS -> DefaultMacroPresets
        TargetOs.LINUX -> DefaultMacroPresets.map { preset ->
            when (preset.id) {
                "lock_pc" -> preset.copy(sequence = "{Win+L}")
                "task_mgr" -> preset.copy(sequence = "{Ctrl+Alt+T}{300ms}top{Enter}")
                "screenshot" -> preset.copy(sequence = "{PrtScr}")
                "terminal" -> preset.copy(sequence = "{Ctrl+Alt+T}")
                else -> preset
            }
        }
        TargetOs.MACOS -> DefaultMacroPresets.map { preset ->
            when (preset.id) {
                "lock_pc" -> preset.copy(sequence = "{Ctrl+Cmd+Q}")
                "show_desktop" -> preset.copy(sequence = "{F11}")
                "task_mgr" -> preset.copy(sequence = "{Alt+Cmd+Esc}")
                "alt_tab" -> preset.copy(sequence = "{Cmd+Tab}")
                "screenshot" -> preset.copy(sequence = "{Cmd+Shift+4}")
                "terminal" -> preset.copy(sequence = "{Cmd+Space}{250ms}Terminal{Enter}")
                else -> preset
            }
        }
    }
}
