package dev.flippad.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.domain.HidCharMap
import dev.flippad.domain.KeyModifiers
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.OledBracketBox
import dev.flippad.ui.components.OledCavity
import dev.flippad.ui.components.SegmentedHardwareTabs
import dev.flippad.ui.components.SilkscreenRule
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.RedHatMonoFamily

private data class KeyCap(
    val base: String,
    val shifted: String = base,
    val usageId: Int,
    val weight: Float = 1f,
)

private val numberRow = listOf(
    KeyCap("1", "!", 0x1E), KeyCap("2", "@", 0x1F), KeyCap("3", "#", 0x20),
    KeyCap("4", "$", 0x21), KeyCap("5", "%", 0x22), KeyCap("6", "^", 0x23),
    KeyCap("7", "&", 0x24), KeyCap("8", "*", 0x25), KeyCap("9", "(", 0x26),
    KeyCap("0", ")", 0x27),
)

private val qwertyRow = listOf(
    KeyCap("q", "Q", 0x14), KeyCap("w", "W", 0x1A), KeyCap("e", "E", 0x08),
    KeyCap("r", "R", 0x15), KeyCap("t", "T", 0x17), KeyCap("y", "Y", 0x1C),
    KeyCap("u", "U", 0x18), KeyCap("i", "I", 0x0C), KeyCap("o", "O", 0x12),
    KeyCap("p", "P", 0x13),
)

private val homeRow = listOf(
    KeyCap("a", "A", 0x04), KeyCap("s", "S", 0x16), KeyCap("d", "D", 0x07),
    KeyCap("f", "F", 0x09), KeyCap("g", "G", 0x0A), KeyCap("h", "H", 0x0B),
    KeyCap("j", "J", 0x0D), KeyCap("k", "K", 0x0E), KeyCap("l", "L", 0x0F),
    KeyCap(";", ":", HidCharMap.KEY_SEMICOLON),
)

private val bottomRow = listOf(
    KeyCap("z", "Z", 0x1D), KeyCap("x", "X", 0x1B), KeyCap("c", "C", 0x06),
    KeyCap("v", "V", 0x19), KeyCap("b", "B", 0x05), KeyCap("n", "N", 0x11),
    KeyCap("m", "M", 0x10), KeyCap(",", "<", HidCharMap.KEY_COMMA), KeyCap(".", ">", HidCharMap.KEY_DOT),
    KeyCap("/", "?", HidCharMap.KEY_SLASH),
)

private val punctRow = listOf(
    KeyCap("`", "~", HidCharMap.KEY_GRAVE),
    KeyCap("-", "_", HidCharMap.KEY_MINUS),
    KeyCap("=", "+", HidCharMap.KEY_EQUAL),
    KeyCap("[", "{", HidCharMap.KEY_LEFT_BRACE),
    KeyCap("]", "}", HidCharMap.KEY_RIGHT_BRACE),
    KeyCap("\\", "|", HidCharMap.KEY_BACKSLASH),
    KeyCap("'", "\"", HidCharMap.KEY_APOSTROPHE),
    KeyCap("INS", "INS", HidCharMap.KEY_INSERT),
    KeyCap("PSC", "PSC", HidCharMap.KEY_PRINT_SCREEN),
)

private val fRow = listOf(
    KeyCap("F1", "F1", HidCharMap.KEY_F1), KeyCap("F2", "F2", HidCharMap.KEY_F2),
    KeyCap("F3", "F3", HidCharMap.KEY_F3), KeyCap("F4", "F4", HidCharMap.KEY_F4),
    KeyCap("F5", "F5", HidCharMap.KEY_F5), KeyCap("F6", "F6", HidCharMap.KEY_F6),
    KeyCap("F7", "F7", HidCharMap.KEY_F7), KeyCap("F8", "F8", HidCharMap.KEY_F8),
    KeyCap("F9", "F9", HidCharMap.KEY_F9), KeyCap("F10", "F10", HidCharMap.KEY_F10),
    KeyCap("F11", "F11", HidCharMap.KEY_F11), KeyCap("F12", "F12", HidCharMap.KEY_F12),
)

@Composable
fun KeyboardScreen(
    imeQuickBarKeys: List<String>,
    hapticsEnabled: Boolean,
    onKeyTap: (modifiers: Int, usageId: Int) -> Unit,
    onSendText: (String) -> Unit,
    onQuickChip: (token: String) -> Unit,
    onUpdateImeQuickBar: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var modeIndex by remember { mutableIntStateOf(0) }
    var stickyMods by remember { mutableIntStateOf(0) }
    var lastSentText by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        // Recessed OLED readout strip showing mode, armed modifier LEDs, and last sent status
        OledCavity(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 10.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = when (modeIndex) {
                            0 -> "65% board"
                            1 -> "ime stream"
                            else -> "numpad"
                        },
                        color = FlipPadColors.OledInk,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Light,
                        fontSize = 18.sp,
                        letterSpacing = (-0.2).sp,
                    )
                    if (lastSentText.isNotEmpty() && modeIndex == 1) {
                        Text(
                            text = "last: ${lastSentText.take(28)}",
                            color = FlipPadColors.OledMicro,
                            fontFamily = RedHatMonoFamily,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (modeIndex == 0 && stickyMods != 0) {
                        listOf(
                            "CTL" to KeyModifiers.LCTRL,
                            "SHF" to KeyModifiers.LSHIFT,
                            "ALT" to KeyModifiers.LALT,
                            "WIN" to KeyModifiers.LGUI,
                        ).forEach { (tag, mask) ->
                            if ((stickyMods and mask) != 0) {
                                OledBracketBox(
                                    text = tag,
                                    textColor = FlipPadColors.OledAmber,
                                    strokeColor = FlipPadColors.OledAmber,
                                )
                            }
                        }
                    } else {
                        OledBracketBox(
                            text = when (modeIndex) {
                                0 -> "65%"
                                1 -> "IME"
                                else -> "NUM"
                            },
                        )
                    }
                }
            }
        }

        ChannelSpacer(5.dp)

        CeramicPanel(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 10.dp,
            contentPadding = PaddingValues(6.dp),
        ) {
            SegmentedHardwareTabs(
                items = listOf("65%", "IME", "NUM"),
                selectedIndex = modeIndex,
                onSelect = { modeIndex = it },
                hapticsEnabled = hapticsEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ChannelSpacer(5.dp)

        when (modeIndex) {
            0 -> Compact65Keyboard(
                stickyMods = stickyMods,
                onStickyModsChange = { stickyMods = it },
                hapticsEnabled = hapticsEnabled,
                onKeyTap = onKeyTap,
                modifier = Modifier.weight(1f),
            )
            1 -> ImeStreamKeyboard(
                quickKeys = imeQuickBarKeys,
                hapticsEnabled = hapticsEnabled,
                onSendText = { txt ->
                    lastSentText = txt
                    onSendText(txt)
                },
                onQuickChip = onQuickChip,
                onUpdateQuickKeys = onUpdateImeQuickBar,
                modifier = Modifier.weight(1f),
            )
            2 -> HardwareNumpad(
                hapticsEnabled = hapticsEnabled,
                onKeyTap = onKeyTap,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun Compact65Keyboard(
    stickyMods: Int,
    onStickyModsChange: (Int) -> Unit,
    hapticsEnabled: Boolean,
    onKeyTap: (modifiers: Int, usageId: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showFRow by remember { mutableStateOf(false) }
    var showPunctRow by remember { mutableStateOf(false) }
    val shiftOn = (stickyMods and KeyModifiers.LSHIFT) != 0

    fun toggleMod(mask: Int) {
        onStickyModsChange(stickyMods xor mask)
    }

    fun tapKey(usageId: Int) {
        onKeyTap(stickyMods, usageId)
        onStickyModsChange(0)
    }

    // Recessed matte-black switch plate channel so every key reads as a milled PBT ceramic cap
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FlipPadColors.ChassisChannel)
            .padding(4.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Function utility row (`ESC` matte enamel accent)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TactileButton(
                label = "ESC",
                enamelFill = true,
                onClick = { tapKey(HidCharMap.KEY_ESC) },
                hapticsEnabled = hapticsEnabled,
                height = 40.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f),
            )
            TactileButton(
                label = "TAB",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_TAB) },
                hapticsEnabled = hapticsEnabled,
                height = 40.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f),
            )
            TactileButton(
                label = "DEL",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_DELETE) },
                hapticsEnabled = hapticsEnabled,
                height = 40.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f),
            )
            TactileButton(
                label = "F1–12",
                active = showFRow,
                darkCap = !showFRow,
                ledColor = if (showFRow) FlipPadColors.LedAmberCore else null,
                onClick = { showFRow = !showFRow },
                hapticsEnabled = hapticsEnabled,
                height = 40.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1.1f),
            )
            TactileButton(
                label = "SYM",
                active = showPunctRow,
                darkCap = !showPunctRow,
                ledColor = if (showPunctRow) FlipPadColors.LedAmberCore else null,
                onClick = { showPunctRow = !showPunctRow },
                hapticsEnabled = hapticsEnabled,
                height = 40.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(0.95f),
            )
        }

        AnimatedVisibility(visible = showFRow) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                fRow.forEach { key ->
                    TactileButton(
                        label = key.base,
                        onClick = { tapKey(key.usageId) },
                        hapticsEnabled = hapticsEnabled,
                        height = 40.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.width(48.dp),
                    )
                }
            }
        }

        AnimatedVisibility(visible = showPunctRow) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                punctRow.forEach { key ->
                    TactileButton(
                        label = if (shiftOn) key.shifted else key.base,
                        onClick = { tapKey(key.usageId) },
                        hapticsEnabled = hapticsEnabled,
                        height = 42.dp,
                        fontSize = if (key.base.length > 1) 10.5.sp else 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Number + Alpha rows (milled PBT ceramic caps)
        KeyRow(numberRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 44)
        KeyRow(qwertyRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 46)
        KeyRow(homeRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 46)
        KeyRow(bottomRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 46)

        // Modifier + Space + Backspace + Enamel Return row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TactileButton(
                label = "SHF",
                active = shiftOn,
                darkCap = !shiftOn,
                ledColor = if (shiftOn) FlipPadColors.LedAmberCore else FlipPadColors.LedOff.copy(alpha = 0.5f),
                onClick = { toggleMod(KeyModifiers.LSHIFT) },
                hapticsEnabled = hapticsEnabled,
                height = 46.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1.25f),
            )
            TactileButton(
                label = "SPACE",
                onClick = { tapKey(HidCharMap.KEY_SPACE) },
                hapticsEnabled = hapticsEnabled,
                height = 46.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(2.65f),
            )
            TactileButton(
                label = "BKSP",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_BACKSPACE) },
                hapticsEnabled = hapticsEnabled,
                height = 46.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1.25f),
            )
            TactileButton(
                label = "RET",
                enamelFill = true,
                onClick = { tapKey(HidCharMap.KEY_ENTER) },
                hapticsEnabled = hapticsEnabled,
                height = 46.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1.25f),
            )
        }

        // Sticky Modifiers row with domed amber LED jewels
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            val mods = listOf(
                "CTL" to KeyModifiers.LCTRL,
                "ALT" to KeyModifiers.LALT,
                "WIN" to KeyModifiers.LGUI,
                "RALT" to KeyModifiers.RALT,
            )
            mods.forEach { (label, mask) ->
                val isOn = (stickyMods and mask) != 0
                TactileButton(
                    label = label,
                    active = isOn,
                    darkCap = !isOn,
                    ledColor = if (isOn) FlipPadColors.LedAmberCore else FlipPadColors.LedOff.copy(alpha = 0.45f),
                    onClick = { toggleMod(mask) },
                    hapticsEnabled = hapticsEnabled,
                    height = 42.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            TactileButton(
                label = "CAPS",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_CAPS_LOCK) },
                hapticsEnabled = hapticsEnabled,
                height = 42.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f),
            )
        }

        // Navigation row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TactileButton("HOME", { tapKey(HidCharMap.KEY_HOME) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 42.dp, fontSize = 10.5.sp)
            TactileButton("END", { tapKey(HidCharMap.KEY_END) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 42.dp, fontSize = 10.5.sp)
            TactileButton("PGUP", { tapKey(HidCharMap.KEY_PAGE_UP) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 42.dp, fontSize = 10.5.sp)
            TactileButton("PGDN", { tapKey(HidCharMap.KEY_PAGE_DOWN) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 42.dp, fontSize = 10.5.sp)
        }

        // Vector arrow cluster (zero Unicode arrow glyphs!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TactileButton("", { tapKey(HidCharMap.KEY_LEFT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft, hapticsEnabled = hapticsEnabled, height = 44.dp, contentDescriptionOverride = "Arrow left")
            TactileButton("", { tapKey(HidCharMap.KEY_DOWN) }, Modifier.weight(1f), icon = Icons.Rounded.KeyboardArrowDown, hapticsEnabled = hapticsEnabled, height = 44.dp, contentDescriptionOverride = "Arrow down")
            TactileButton("", { tapKey(HidCharMap.KEY_UP) }, Modifier.weight(1f), icon = Icons.Rounded.KeyboardArrowUp, hapticsEnabled = hapticsEnabled, height = 44.dp, contentDescriptionOverride = "Arrow up")
            TactileButton("", { tapKey(HidCharMap.KEY_RIGHT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight, hapticsEnabled = hapticsEnabled, height = 44.dp, contentDescriptionOverride = "Arrow right")
        }
    }
}

@Composable
private fun KeyRow(
    keys: List<KeyCap>,
    shiftOn: Boolean,
    hapticsEnabled: Boolean,
    onTap: (Int) -> Unit,
    keyHeight: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        keys.forEach { key ->
            val primary = if (shiftOn) key.shifted else key.base
            TactileButton(
                label = primary,
                onClick = { onTap(key.usageId) },
                hapticsEnabled = hapticsEnabled,
                height = keyHeight.dp,
                fontSize = 13.sp,
                modifier = Modifier.weight(key.weight),
            )
        }
    }
}

private fun commonPrefixLengthSafe(a: String, b: String): Int {
    val minLen = minOf(a.length, b.length)
    var i = 0
    while (i < minLen) {
        val cpA = a.codePointAt(i)
        val cpB = b.codePointAt(i)
        if (cpA != cpB) break
        i += Character.charCount(cpA)
    }
    return i
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImeStreamKeyboard(
    quickKeys: List<String>,
    hapticsEnabled: Boolean,
    onSendText: (String) -> Unit,
    onQuickChip: (String) -> Unit,
    onUpdateQuickKeys: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by remember { mutableStateOf("") }
    var liveStream by remember { mutableStateOf(true) }
    var showAddDialog by remember { mutableStateOf(false) }
    var newChip by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        CeramicPanel(title = "live ime stream") {
            OutlinedTextField(
                value = draft,
                onValueChange = { next ->
                    if (liveStream && next != draft) {
                        val lcp = commonPrefixLengthSafe(draft, next)
                        val backspaces = draft.codePointCount(lcp, draft.length)
                        val insert = next.substring(lcp)
                        if (backspaces > 0) {
                            val bsSeq = (1..backspaces).joinToString("") { "{Backspace}" }
                            onQuickChip(bsSeq)
                        }
                        if (insert.isNotEmpty()) {
                            onSendText(insert)
                        }
                    }
                    draft = next
                },
                placeholder = {
                    Text(
                        text = if (liveStream) "Type here to stream live to PC..." else "Compose text, then press SEND",
                        fontFamily = RedHatMonoFamily,
                        fontSize = 12.sp,
                        color = FlipPadColors.InkMuted,
                    )
                },
                textStyle = TextStyle(
                    fontFamily = RedHatMonoFamily,
                    fontSize = 13.sp,
                    color = FlipPadColors.InkPrimary,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = FlipPadColors.InkPrimary,
                    unfocusedBorderColor = FlipPadColors.HairlineRule,
                    focusedContainerColor = FlipPadColors.CeramicLo,
                    unfocusedContainerColor = FlipPadColors.CeramicLo,
                    cursorColor = FlipPadColors.AmberInkCeramic,
                ),
                shape = RoundedCornerShape(8.dp),
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            SilkscreenRule(label = "stream")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TactileButton(
                    label = if (liveStream) "LIVE" else "BATCH",
                    active = liveStream,
                    ledColor = if (liveStream) FlipPadColors.LedAmberCore else FlipPadColors.LedOff,
                    onClick = { liveStream = !liveStream },
                    hapticsEnabled = hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "SEND",
                    enamelFill = !liveStream && draft.isNotEmpty(),
                    onClick = {
                        if (draft.isNotEmpty()) {
                            onSendText(draft)
                            draft = ""
                        }
                    },
                    hapticsEnabled = hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "ENTER",
                    onClick = { onQuickChip("Enter") },
                    hapticsEnabled = hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "CLEAR",
                    onClick = { draft = "" },
                    hapticsEnabled = hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(0.9f),
                )
            }
        }

        CeramicPanel(
            title = "quick shortcuts",
            trailing = {
                Text(
                    text = "+ add",
                    color = FlipPadColors.AmberInkCeramic,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showAddDialog = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            },
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                quickKeys.forEach { chip ->
                    Box(
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(FlipPadColors.CeramicHi)
                            .border(1.dp, FlipPadColors.HairlineRule, RoundedCornerShape(6.dp))
                            .clickable { onQuickChip(chip) }
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = chip,
                            color = FlipPadColors.InkPrimary,
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            SilkscreenRule(label = "function keys")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                (1..12).forEach { n ->
                    TactileButton(
                        label = "F$n",
                        onClick = { onQuickChip("F$n") },
                        hapticsEnabled = hapticsEnabled,
                        height = 40.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.width(46.dp),
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Add Shortcut Chip", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                OutlinedTextField(
                    value = newChip,
                    onValueChange = { newChip = it },
                    placeholder = { Text("e.g. Ctrl+Shift+T or Win+E", fontFamily = RedHatMonoFamily, fontSize = 11.5.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = RedHatMonoFamily, fontSize = 12.5.sp, color = FlipPadColors.InkPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.InkPrimary,
                        unfocusedBorderColor = FlipPadColors.HairlineRule,
                        focusedContainerColor = FlipPadColors.CeramicLo,
                        unfocusedContainerColor = FlipPadColors.CeramicLo,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = newChip.trim()
                        if (trimmed.isNotEmpty() && trimmed !in quickKeys) {
                            onUpdateQuickKeys(quickKeys + trimmed)
                        }
                        newChip = ""
                        showAddDialog = false
                    },
                ) {
                    Text("ADD", color = FlipPadColors.AmberInkCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }
}

@Composable
private fun HardwareNumpad(
    hapticsEnabled: Boolean,
    onKeyTap: (modifiers: Int, usageId: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FlipPadColors.ChassisChannel)
            .padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TactileButton("NUM", { onKeyTap(0, HidCharMap.KEY_NUM_LOCK) }, Modifier.weight(1f).heightIn(min = 52.dp), darkCap = true, hapticsEnabled = hapticsEnabled, height = 58.dp, fontSize = 12.sp)
            TactileButton("/", { onKeyTap(0, HidCharMap.KEY_KP_DIVIDE) }, Modifier.weight(1f), darkCap = true, hapticsEnabled = hapticsEnabled, height = 58.dp, fontSize = 18.sp)
            TactileButton("*", { onKeyTap(0, HidCharMap.KEY_KP_MULTIPLY) }, Modifier.weight(1f), darkCap = true, hapticsEnabled = hapticsEnabled, height = 58.dp, fontSize = 18.sp)
            TactileButton("-", { onKeyTap(0, HidCharMap.KEY_KP_MINUS) }, Modifier.weight(1f), darkCap = true, hapticsEnabled = hapticsEnabled, height = 58.dp, fontSize = 20.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TactileButton("7", { onKeyTap(0, HidCharMap.KEY_KP_7) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("8", { onKeyTap(0, HidCharMap.KEY_KP_8) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("9", { onKeyTap(0, HidCharMap.KEY_KP_9) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("+", { onKeyTap(0, HidCharMap.KEY_KP_PLUS) }, Modifier.weight(1f), darkCap = true, hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TactileButton("4", { onKeyTap(0, HidCharMap.KEY_KP_4) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("5", { onKeyTap(0, HidCharMap.KEY_KP_5) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("6", { onKeyTap(0, HidCharMap.KEY_KP_6) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("BKSP", { onKeyTap(0, HidCharMap.KEY_BACKSPACE) }, Modifier.weight(1f), darkCap = true, hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 11.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TactileButton("1", { onKeyTap(0, HidCharMap.KEY_KP_1) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("2", { onKeyTap(0, HidCharMap.KEY_KP_2) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("3", { onKeyTap(0, HidCharMap.KEY_KP_3) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton("=", { onKeyTap(0, HidCharMap.KEY_EQUAL) }, Modifier.weight(1f), darkCap = true, hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TactileButton("0", { onKeyTap(0, HidCharMap.KEY_KP_0) }, Modifier.weight(2f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton(".", { onKeyTap(0, HidCharMap.KEY_KP_DOT) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 62.dp, fontSize = 20.sp)
            TactileButton(
                "ENT",
                { onKeyTap(0, HidCharMap.KEY_KP_ENTER) },
                Modifier.weight(1f),
                enamelFill = true,
                hapticsEnabled = hapticsEnabled,
                height = 62.dp,
                fontSize = 13.sp,
            )
        }
    }
}
