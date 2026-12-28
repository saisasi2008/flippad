package dev.flippad.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.domain.ActionSequenceParser
import dev.flippad.domain.AppMacroProfile
import dev.flippad.domain.MacroPreset
import dev.flippad.domain.MacroStep
import dev.flippad.domain.PerAppMacroProfiles
import dev.flippad.domain.TargetOs
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.DotMatrixVuColumn
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.OledBracketBox
import dev.flippad.ui.components.OledCavity
import dev.flippad.ui.components.SilkscreenRule
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.RedHatMonoFamily
import kotlinx.coroutines.delay
import java.util.UUID

private data class DeckAction(
    val label: String,
    val cmd: String,
    val icon: ImageVector,
    val accent: Color = FlipPadColors.InkPrimary,
    val contentDescription: String = label,
)

private val deckActions = listOf(
    DeckAction("VOL-", "vol_down", Icons.AutoMirrored.Rounded.VolumeDown, contentDescription = "Volume down"),
    DeckAction("VOL+", "vol_up", Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = "Volume up"),
    DeckAction("MUTE", "mute", Icons.AutoMirrored.Rounded.VolumeOff, FlipPadColors.AmberInkCeramic, contentDescription = "Toggle mute"),
    DeckAction("PREV", "prev", Icons.Rounded.FastRewind, contentDescription = "Previous track"),
    DeckAction("PLAY", "play_pause", Icons.Rounded.PlayArrow, FlipPadColors.StatusOkCeramic, contentDescription = "Play or pause media"),
    DeckAction("NEXT", "next", Icons.Rounded.FastForward, contentDescription = "Next track"),
    DeckAction("BRI-", "bright_down", Icons.Rounded.BrightnessLow, contentDescription = "Brightness down"),
    DeckAction("BRI+", "bright_up", Icons.Rounded.BrightnessHigh, contentDescription = "Brightness up"),
    DeckAction("LOCK", "lock", Icons.Rounded.Lock, FlipPadColors.StatusErrCeramic, contentDescription = "Lock PC"),
    DeckAction("DESK", "desktop", Icons.Rounded.DesktopWindows, contentDescription = "Show desktop"),
    DeckAction("TASK", "taskmgr", Icons.Rounded.Memory, contentDescription = "Task manager"),
    DeckAction("ALT+TB", "alttab", Icons.Rounded.SwapHoriz, contentDescription = "Switch window"),
    DeckAction("SHOT", "screenshot", Icons.Rounded.Screenshot, FlipPadColors.StatusCyanCeramic, contentDescription = "Screenshot"),
    DeckAction("CLOSE", "close_tab", Icons.Rounded.Close, FlipPadColors.AmberInkCeramic, contentDescription = "Close tab"),
    DeckAction("NEWTAB", "new_tab", Icons.Rounded.Tab, contentDescription = "New tab"),
    DeckAction("SLEEP", "sleep", Icons.Rounded.NightsStay, FlipPadColors.StatusErrCeramic, contentDescription = "Sleep PC"),
)

private const val MAX_CLIPBOARD_TYPE_CHARS = 2_000
private const val MAX_IMPORT_JSON_CHARS = 256 * 1024
private const val MAX_MACRO_NAME_CHARS = 48
private const val MAX_MACRO_CATEGORY_CHARS = 24
private const val MAX_MACRO_SEQUENCE_CHARS = 2_000

private val dslTokenRegex = Regex("""\{([^{}]+)\}""")

private fun dslChipsForOs(targetOs: TargetOs): List<String> = when (targetOs) {
    TargetOs.MACOS -> listOf(
        "{F11}", "{Alt+Cmd+Esc}", "{Cmd+Tab}", "{Ctrl+Cmd+Q}",
        "{mod+C}", "{mod+V}", "{mod+Z}", "{mod+W}", "{mod+T}",
        "{Tab}", "{Enter}", "{Esc}", "{500ms}", "{250ms}",
        "{VOL_UP}", "{VOL_DOWN}", "{MUTE}", "{PLAY_PAUSE}",
        "{CLICK_LEFT}", "{CLICK_RIGHT}",
    )
    TargetOs.LINUX -> listOf(
        "{Win+D}", "{Ctrl+Alt+T}", "{Alt+Tab}", "{Win+L}",
        "{mod+C}", "{mod+V}", "{mod+Z}", "{mod+W}", "{mod+T}",
        "{Tab}", "{Enter}", "{Esc}", "{500ms}", "{250ms}",
        "{VOL_UP}", "{VOL_DOWN}", "{MUTE}", "{PLAY_PAUSE}",
        "{CLICK_LEFT}", "{CLICK_RIGHT}",
    )
    TargetOs.WINDOWS -> listOf(
        "{Win+D}", "{Ctrl+Shift+Esc}", "{Alt+Tab}", "{Win+L}",
        "{mod+C}", "{mod+V}", "{mod+Z}", "{mod+W}", "{mod+T}",
        "{Tab}", "{Enter}", "{Esc}", "{500ms}", "{250ms}",
        "{VOL_UP}", "{VOL_DOWN}", "{MUTE}", "{PLAY_PAUSE}",
        "{CLICK_LEFT}", "{CLICK_RIGHT}",
    )
}

private fun findUnknownDslTokens(raw: String, os: TargetOs): List<String> {
    if (raw.isBlank()) return emptyList()
    val unknown = mutableListOf<String>()
    val scrubbed = raw.replace("{{", "").replace("}}", "")
    for (match in dslTokenRegex.findAll(scrubbed)) {
        val token = match.groupValues[1].trim()
        if (token.isEmpty()) continue
        val parsed = ActionSequenceParser.parse("{$token}", os)
        if (parsed.size == 1 && parsed[0] is MacroStep.TypeText && (parsed[0] as MacroStep.TypeText).text == "{$token}") {
            unknown.add("{$token}")
        }
    }
    return unknown.distinct()
}

private fun isValidFlipPadBackupJson(raw: String): Boolean {
    if (raw.isBlank() || raw.length > MAX_IMPORT_JSON_CHARS) return false
    return runCatching {
        val obj = org.json.JSONObject(raw)
        val knownKeys = listOf("settings", "macros", "activeLayouts", "customLayouts", "hostProfiles")
        knownKeys.any { obj.has(it) && !obj.isNull(it) }
    }.getOrDefault(false)
}

private fun stripSecurityFieldsFromBackup(raw: String): String = runCatching {
    val root = org.json.JSONObject(raw)
    root.remove("hostProfiles")
    root.optJSONObject("settings")?.remove("savedPin")
    root.toString()
}.getOrDefault(raw)

@Composable
fun DeckScreen(
    targetOs: TargetOs,
    builtInMacros: List<MacroPreset>,
    customMacros: List<MacroPreset>,
    activeAppProfile: AppMacroProfile? = null,
    foregroundAppName: String? = null,
    hapticsEnabled: Boolean,
    onSystemCommand: (String) -> Unit,
    onQuickChip: (String) -> Unit = {},
    onTypeClipboard: (String) -> Unit = {},
    onRunMacro: (MacroPreset) -> Unit,
    onSaveCustomMacro: (MacroPreset) -> Unit,
    onDeleteCustomMacro: (String) -> Unit,
    onExportJson: () -> String,
    onImportJson: (String) -> Boolean,
    onShowMessage: (String) -> Unit,
    pcClipboardText: String? = null,
    onRequestPcClipboard: () -> Unit = {},
    onPushPcClipboard: (String) -> Unit = {},
    onClearPcClipboard: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var editingMacro by remember { mutableStateOf<MacroPreset?>(null) }
    var showMacroModal by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showImportConfirm by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var exportText by remember { mutableStateOf("") }
    var importText by remember { mutableStateOf("") }
    var allowSecurityOverwrite by remember { mutableStateOf(false) }
    var pendingSystemCmd by remember { mutableStateOf<String?>(null) }
    var pendingDeleteMacro by remember { mutableStateOf<MacroPreset?>(null) }
    var pendingTypeClipboard by remember { mutableStateOf<String?>(null) }
    var revealPcClipboard by remember { mutableStateOf(false) }
    var presenterExpanded by remember { mutableStateOf(false) }
    var manualProfileId by remember { mutableStateOf<String?>(null) }
    var timerSeconds by remember { mutableIntStateOf(0) }
    var timerRunning by remember { mutableStateOf(false) }
    var pulseLevel by remember { mutableFloatStateOf(0f) }

    val shownAppProfile = remember(activeAppProfile, manualProfileId) {
        if (manualProfileId != null) {
            PerAppMacroProfiles.profiles.firstOrNull { it.id == manualProfileId }
        } else {
            activeAppProfile
        }
    }

    LaunchedEffect(pulseLevel) {
        if (pulseLevel > 0f) {
            delay(90L)
            pulseLevel = 0f
        }
    }

    LaunchedEffect(timerRunning, timerSeconds) {
        if (timerRunning && timerSeconds > 0) {
            delay(1_000L)
            timerSeconds -= 1
            if (timerSeconds == 0) {
                timerRunning = false
                onShowMessage("Presenter timer finished!")
            }
        }
    }

    fun triggerPulse() {
        pulseLevel = 0.92f
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // Recessed OLED Deck Status Strip
        OledCavity(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 10.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DotMatrixVuColumn(
                        level = pulseLevel,
                        columns = 2,
                        rows = 8,
                        dotSize = 2.5.dp,
                        dotGap = 1.5.dp,
                    )
                    Column {
                        Text(
                            text = "macro deck",
                            color = FlipPadColors.OledInk,
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.Light,
                            fontSize = 20.sp,
                            letterSpacing = (-0.25).sp,
                        )
                        Text(
                            text = "${targetOs.name.lowercase()}  •  ${customMacros.size} custom",
                            color = FlipPadColors.OledMicro,
                            fontFamily = RedHatMonoFamily,
                            fontSize = 10.5.sp,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (timerSeconds > 0) {
                        OledBracketBox(
                            text = "%02d:%02d".format(timerSeconds / 60, timerSeconds % 60),
                            textColor = if (timerRunning) FlipPadColors.StatusOkOled else FlipPadColors.OledAmber,
                            strokeColor = if (timerRunning) FlipPadColors.StatusOkOled else FlipPadColors.OledAmber,
                        )
                    }
                    OledBracketBox(
                        text = shownAppProfile?.label ?: "AUTO",
                        textColor = if (shownAppProfile != null) FlipPadColors.OledInk else FlipPadColors.OledInkSecondary,
                    )
                }
            }
        }

        // 16-Action Laptop Deck Ceramic Module
        CeramicPanel(
            title = "laptop deck",
            trailing = { MicroBadge(text = targetOs.name, textColor = FlipPadColors.AmberInkCeramic) },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                deckActions.chunked(4).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        row.forEach { action ->
                            TactileButton(
                                label = action.label,
                                icon = action.icon,
                                iconTint = action.accent,
                                onClick = {
                                    if (action.cmd == "lock" || action.cmd == "sleep") {
                                        pendingSystemCmd = action.cmd
                                    } else {
                                        triggerPulse()
                                        onSystemCommand(action.cmd)
                                    }
                                },
                                hapticsEnabled = hapticsEnabled,
                                height = 50.dp,
                                fontSize = 10.5.sp,
                                contentDescriptionOverride = action.contentDescription,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // Clipboard Bridge & Presenter Module
        CeramicPanel(
            title = "clipboard & presenter",
            trailing = {
                val badge = if (timerSeconds > 0) {
                    "%02d:%02d".format(timerSeconds / 60, timerSeconds % 60)
                } else if (presenterExpanded) {
                    "SLIDES ON"
                } else {
                    "READY"
                }
                MicroBadge(
                    text = badge,
                    textColor = if (timerRunning) FlipPadColors.StatusOkCeramic else FlipPadColors.InkSecondary,
                )
            },
        ) {
            SilkscreenRule(label = "clipboard")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TactileButton(
                    label = "TYPE CLIPBOARD",
                    enamelFill = true,
                    onClick = {
                        val text = clipboard.getText()?.text.orEmpty()
                        if (text.isEmpty()) {
                            onShowMessage("Clipboard is empty")
                        } else {
                            pendingTypeClipboard = text
                        }
                    },
                    hapticsEnabled = hapticsEnabled,
                    height = 48.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1.2f),
                )
                TactileButton(
                    label = if (presenterExpanded) "HIDE SLIDES" else "PRESENTER",
                    active = presenterExpanded,
                    ledColor = if (presenterExpanded) FlipPadColors.LedAmberCore else FlipPadColors.LedOff,
                    onClick = { presenterExpanded = !presenterExpanded },
                    hapticsEnabled = hapticsEnabled,
                    height = 48.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TactileButton(
                    label = "PULL PC CLIP",
                    onClick = {
                        triggerPulse()
                        onRequestPcClipboard()
                    },
                    hapticsEnabled = hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "PUSH TO PC",
                    onClick = {
                        val text = clipboard.getText()?.text.orEmpty()
                        if (text.isEmpty()) {
                            onShowMessage("Phone clipboard is empty")
                        } else {
                            triggerPulse()
                            onPushPcClipboard(text)
                            onShowMessage("Sent ${text.length} chars to PC clipboard")
                        }
                    },
                    hapticsEnabled = hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!pcClipboardText.isNullOrEmpty()) {
                Spacer(Modifier.height(6.dp))
                OledCavity(
                    cornerRadius = 8.dp,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { revealPcClipboard = !revealPcClipboard },
                        ) {
                            Text(
                                text = "PC CLIPBOARD (${pcClipboardText.length} chars) • ${if (revealPcClipboard) "tap to hide" else "tap to reveal"}",
                                color = FlipPadColors.OledMicro,
                                fontFamily = RedHatMonoFamily,
                                fontSize = 10.5.sp,
                            )
                            Text(
                                text = if (revealPcClipboard) pcClipboardText.take(180) else "••••••••••••",
                                color = FlipPadColors.OledInkSecondary,
                                fontFamily = RedHatMonoFamily,
                                fontSize = 10.5.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(pcClipboardText))
                                onShowMessage("Copied PC clipboard to phone")
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy PC clipboard to phone",
                                tint = FlipPadColors.OledAmber,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                revealPcClipboard = false
                                onClearPcClipboard()
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear PC clipboard preview",
                                tint = FlipPadColors.OledInkSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
            AnimatedVisibility(visible = presenterExpanded) {
                Column(modifier = Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SilkscreenRule(label = "slides")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TactileButton(
                            label = "PREV SLIDE",
                            icon = Icons.Rounded.FastRewind,
                            onClick = { triggerPulse(); onQuickChip("{Left}") },
                            hapticsEnabled = hapticsEnabled,
                            height = 48.dp,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TactileButton(
                            label = "NEXT SLIDE",
                            icon = Icons.Rounded.FastForward,
                            enamelFill = true,
                            onClick = { triggerPulse(); onQuickChip("{Right}") },
                            hapticsEnabled = hapticsEnabled,
                            height = 48.dp,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1.2f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        TactileButton("F5 START", { triggerPulse(); onQuickChip("{F5}") }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp)
                        TactileButton("B BLANK", { triggerPulse(); onQuickChip("{B}") }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp)
                        TactileButton("ESC END", { triggerPulse(); onQuickChip("{Esc}") }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        TactileButton("5M", { timerSeconds = 300; timerRunning = true }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp)
                        TactileButton("10M", { timerSeconds = 600; timerRunning = true }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp)
                        TactileButton("15M", { timerSeconds = 900; timerRunning = true }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp)
                        TactileButton(
                            label = if (timerRunning) "PAUSE" else "RESET",
                            active = timerRunning,
                            onClick = { if (timerRunning) timerRunning = false else timerSeconds = 0 },
                            hapticsEnabled = hapticsEnabled,
                            height = 40.dp,
                            fontSize = 10.5.sp,
                            modifier = Modifier.weight(1.1f),
                        )
                    }
                }
            }
        }

        // Per-App Macro Profiles
        CeramicPanel(
            title = "app macro profiles",
            trailing = {
                val badge = when {
                    manualProfileId != null -> shownAppProfile?.label ?: "MANUAL"
                    activeAppProfile != null -> "AUTO • ${activeAppProfile.label}"
                    !foregroundAppName.isNullOrBlank() -> foregroundAppName.uppercase().take(12)
                    else -> "AUTO"
                }
                MicroBadge(
                    text = badge,
                    textColor = if (shownAppProfile != null) FlipPadColors.StatusOkCeramic else FlipPadColors.InkMuted,
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TactileButton(
                    label = "AUTO",
                    active = manualProfileId == null,
                    onClick = { manualProfileId = null },
                    hapticsEnabled = hapticsEnabled,
                    height = 40.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f),
                )
                PerAppMacroProfiles.profiles.forEach { profile ->
                    TactileButton(
                        label = profile.label,
                        active = manualProfileId == profile.id || (manualProfileId == null && activeAppProfile?.id == profile.id),
                        onClick = { manualProfileId = profile.id },
                        hapticsEnabled = hapticsEnabled,
                        height = 40.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (shownAppProfile != null) {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    shownAppProfile.macros.chunked(2).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            row.forEach { macro ->
                                TactileButton(
                                    label = macro.name.uppercase(),
                                    onClick = { triggerPulse(); onRunMacro(macro) },
                                    hapticsEnabled = hapticsEnabled,
                                    height = 42.dp,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Connect via Wi-Fi to auto-detect VS Code, Chrome, PowerPoint, or VLC — or pick a profile above.",
                    color = FlipPadColors.InkSecondary,
                    fontFamily = HankenGroteskFamily,
                    fontSize = 12.sp,
                )
            }
        }

        // Macro Studio
        CeramicPanel(
            title = "macro studio",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    HeaderChip("EXP", Icons.Rounded.Upload) {
                        exportText = onExportJson()
                        showExportDialog = true
                    }
                    HeaderChip("IMP", Icons.Rounded.Download) {
                        importText = ""
                        allowSecurityOverwrite = false
                        showImportDialog = true
                    }
                    HeaderChip("NEW", Icons.Rounded.Add) {
                        editingMacro = null
                        showMacroModal = true
                    }
                }
            },
        ) {
            if (customMacros.isNotEmpty()) {
                SilkscreenRule(label = "custom (${customMacros.size})")
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    customMacros.forEach { macro ->
                        MacroRow(
                            macro = macro,
                            isCustom = true,
                            hapticsEnabled = hapticsEnabled,
                            onRun = { triggerPulse(); onRunMacro(macro) },
                            onEdit = {
                                editingMacro = macro
                                showMacroModal = true
                            },
                            onDelete = { pendingDeleteMacro = macro },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            SilkscreenRule(label = "built-in presets")
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                builtInMacros.forEach { macro ->
                    MacroRow(
                        macro = macro,
                        isCustom = false,
                        hapticsEnabled = hapticsEnabled,
                        onRun = { triggerPulse(); onRunMacro(macro) },
                        onEdit = {
                            editingMacro = macro.copy(id = "", isBuiltIn = false, name = "${macro.name} (Copy)")
                            showMacroModal = true
                        },
                        onDelete = {},
                    )
                }
            }
        }
    }

    pendingSystemCmd?.let { cmd ->
        val actionName = if (cmd == "sleep") "Sleep PC" else "Lock PC"
        val warning = if (cmd == "sleep") {
            "This will suspend your PC immediately and disconnect active Wi-Fi/USB control."
        } else {
            "This will lock your PC session immediately."
        }
        AlertDialog(
            onDismissRequest = { pendingSystemCmd = null },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("$actionName?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Text(warning, fontFamily = HankenGroteskFamily, fontSize = 13.sp, color = FlipPadColors.InkSecondary)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingSystemCmd = null
                        triggerPulse()
                        onSystemCommand(cmd)
                    },
                ) {
                    Text(actionName.uppercase(), color = FlipPadColors.StatusErrCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSystemCmd = null }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    pendingDeleteMacro?.let { macro ->
        AlertDialog(
            onDismissRequest = { pendingDeleteMacro = null },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Delete \"${macro.name}\"?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Text("This custom macro will be permanently removed.", fontFamily = HankenGroteskFamily, fontSize = 13.sp)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteMacro = null
                        onDeleteCustomMacro(macro.id)
                    },
                ) {
                    Text("DELETE", color = FlipPadColors.StatusErrCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteMacro = null }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    pendingTypeClipboard?.let { text ->
        val isTruncated = text.length > MAX_CLIPBOARD_TYPE_CHARS
        val nonAsciiCount = text.count { it.code > 127 }
        val preview = text.take(240)
        AlertDialog(
            onDismissRequest = { pendingTypeClipboard = null },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Type clipboard to PC?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = preview + if (text.length > 240) "…" else "",
                        fontFamily = RedHatMonoFamily,
                        fontSize = 11.sp,
                        color = FlipPadColors.InkPrimary,
                    )
                    Text(
                        text = "${text.length} chars — only confirm if you intend to type this into the focused PC window (check for passwords/OTPs).",
                        fontFamily = HankenGroteskFamily,
                        fontSize = 12.sp,
                        color = FlipPadColors.InkSecondary,
                    )
                    if (isTruncated) {
                        Text(
                            text = "Warning: text exceeds $MAX_CLIPBOARD_TYPE_CHARS chars and will be truncated.",
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.sp,
                            color = FlipPadColors.StatusWarnCeramic,
                        )
                    }
                    if (nonAsciiCount > 0) {
                        Text(
                            text = "Note: $nonAsciiCount non-ASCII character(s) may be skipped on Bluetooth HID.",
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.sp,
                            color = FlipPadColors.StatusWarnCeramic,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingTypeClipboard = null
                        triggerPulse()
                        onTypeClipboard(text)
                    },
                ) {
                    Text("TYPE", color = FlipPadColors.AmberInkCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingTypeClipboard = null }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    if (showMacroModal) {
        MacroEditorDialog(
            initial = editingMacro,
            targetOs = targetOs,
            onDismiss = { showMacroModal = false },
            onSave = { saved ->
                onSaveCustomMacro(saved)
                showMacroModal = false
            },
        )
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            title = {
                Text("Export JSON", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = exportText,
                        onValueChange = {},
                        readOnly = true,
                        maxLines = 10,
                        textStyle = TextStyle(fontFamily = RedHatMonoFamily, fontSize = 11.sp, color = FlipPadColors.InkPrimary),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = FlipPadColors.InkPrimary,
                            unfocusedBorderColor = FlipPadColors.HairlineRule,
                            focusedContainerColor = FlipPadColors.CeramicLo,
                            unfocusedContainerColor = FlipPadColors.CeramicLo,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "PIN and auth tokens are redacted. Saved IPs, MAC addresses, and fingerprints are included.",
                        color = FlipPadColors.InkSecondary,
                        fontFamily = HankenGroteskFamily,
                        fontSize = 11.5.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(exportText))
                        onShowMessage("Copied JSON backup")
                        showExportDialog = false
                    },
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = FlipPadColors.AmberInkCeramic, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("COPY", color = FlipPadColors.AmberInkCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text("CLOSE", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    if (showImportDialog) {
        val tooLarge = importText.length > MAX_IMPORT_JSON_CHARS
        val validJson = !tooLarge && isValidFlipPadBackupJson(importText)
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            title = {
                Text("Import JSON", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it.take(MAX_IMPORT_JSON_CHARS + 1) },
                        placeholder = { Text("Paste FlipPad JSON export...", fontFamily = RedHatMonoFamily, fontSize = 11.sp) },
                        maxLines = 10,
                        isError = importText.isNotBlank() && !validJson,
                        textStyle = TextStyle(fontFamily = RedHatMonoFamily, fontSize = 11.sp, color = FlipPadColors.InkPrimary),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = FlipPadColors.InkPrimary,
                            unfocusedBorderColor = FlipPadColors.HairlineRule,
                            focusedContainerColor = FlipPadColors.CeramicLo,
                            unfocusedContainerColor = FlipPadColors.CeramicLo,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { importText = clipboard.getText()?.text.orEmpty().take(MAX_IMPORT_JSON_CHARS + 1) },
                        ) {
                            Text("PASTE CLIPBOARD", color = FlipPadColors.AmberInkCeramic, fontFamily = HankenGroteskFamily, fontSize = 11.5.sp)
                        }
                        if (tooLarge) {
                            Text("Max 256 KB", color = FlipPadColors.StatusErrCeramic, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                        } else if (importText.isNotBlank() && !validJson) {
                            Text("Invalid backup JSON", color = FlipPadColors.StatusErrCeramic, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = validJson,
                    onClick = { showImportConfirm = true },
                ) {
                    Text(
                        "REVIEW",
                        color = if (validJson) FlipPadColors.AmberInkCeramic else FlipPadColors.InkMuted,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    if (showImportConfirm) {
        AlertDialog(
            onDismissRequest = { showImportConfirm = false },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Replace settings & macros?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Importing a backup overwrites matching settings, custom macros, and layouts. Existing pinned fingerprints and saved PIN are kept unless opted in below.",
                        fontFamily = HankenGroteskFamily,
                        fontSize = 12.5.sp,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { allowSecurityOverwrite = !allowSecurityOverwrite },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = allowSecurityOverwrite,
                            onCheckedChange = null,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Allow replacing pinned PC fingerprints & saved PIN",
                            color = FlipPadColors.InkPrimary,
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showImportConfirm = false
                        val payload = if (allowSecurityOverwrite) {
                            importText
                        } else {
                            stripSecurityFieldsFromBackup(importText)
                        }
                        val ok = onImportJson(payload)
                        onShowMessage(if (ok) "Imported settings & macros" else "Invalid JSON format")
                        if (ok) {
                            importText = ""
                            allowSecurityOverwrite = false
                            showImportDialog = false
                        }
                    },
                ) {
                    Text("IMPORT", color = FlipPadColors.StatusErrCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportConfirm = false }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }
}

@Composable
private fun HeaderChip(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(FlipPadColors.CeramicHi)
            .border(1.dp, FlipPadColors.HairlineRule, RoundedCornerShape(6.dp))
            .semantics { role = Role.Button }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = FlipPadColors.AmberInkCeramic, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(3.dp))
        Text(
            text = label,
            color = FlipPadColors.InkPrimary,
            fontFamily = HankenGroteskFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.5.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun MacroRow(
    macro: MacroPreset,
    isCustom: Boolean,
    hapticsEnabled: Boolean,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = macro.name,
                    color = FlipPadColors.InkPrimary,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MicroBadge(
                    text = macro.category.uppercase().take(6),
                    textColor = if (isCustom) FlipPadColors.AmberInkCeramic else FlipPadColors.InkMuted,
                )
            }
            Text(
                text = macro.sequence,
                color = FlipPadColors.InkSecondary,
                fontFamily = RedHatMonoFamily,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onEdit,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = if (isCustom) "Edit macro ${macro.name}" else "Duplicate macro ${macro.name}",
                tint = FlipPadColors.InkSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        if (isCustom) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "Delete macro ${macro.name}",
                    tint = FlipPadColors.StatusErrCeramic,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        TactileButton(
            label = "RUN",
            active = true,
            onClick = onRun,
            hapticsEnabled = hapticsEnabled,
            height = 44.dp,
            fontSize = 10.5.sp,
            modifier = Modifier.width(54.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MacroEditorDialog(
    initial: MacroPreset?,
    targetOs: TargetOs,
    onDismiss: () -> Unit,
    onSave: (MacroPreset) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var category by remember { mutableStateOf(initial?.category ?: "Custom") }
    var sequenceField by remember {
        val initSeq = initial?.sequence ?: "{Win+D}"
        mutableStateOf(TextFieldValue(initSeq, selection = TextRange(initSeq.length)))
    }
    val sequence = sequenceField.text
    val parsedSteps = remember(sequence, targetOs) { ActionSequenceParser.parse(sequence, targetOs) }
    val unknownTokens = remember(sequence, targetOs) { findUnknownDslTokens(sequence, targetOs) }
    val canSave = sequence.trim().isNotEmpty()
    val chips = remember(targetOs) { dslChipsForOs(targetOs) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FlipPadColors.Ceramic,
        titleContentColor = FlipPadColors.InkPrimary,
        title = {
            Text(
                text = if (initial?.id.isNullOrEmpty()) "New Macro" else "Edit Macro",
                color = FlipPadColors.InkPrimary,
                fontFamily = HankenGroteskFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_MACRO_NAME_CHARS) },
                    label = { Text("Name", fontFamily = HankenGroteskFamily, fontSize = 11.5.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = HankenGroteskFamily, fontSize = 13.sp, color = FlipPadColors.InkPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.InkPrimary,
                        unfocusedBorderColor = FlipPadColors.HairlineRule,
                        focusedContainerColor = FlipPadColors.CeramicLo,
                        unfocusedContainerColor = FlipPadColors.CeramicLo,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it.take(MAX_MACRO_CATEGORY_CHARS) },
                    label = { Text("Category", fontFamily = HankenGroteskFamily, fontSize = 11.5.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = HankenGroteskFamily, fontSize = 13.sp, color = FlipPadColors.InkPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.InkPrimary,
                        unfocusedBorderColor = FlipPadColors.HairlineRule,
                        focusedContainerColor = FlipPadColors.CeramicLo,
                        unfocusedContainerColor = FlipPadColors.CeramicLo,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = sequenceField,
                    onValueChange = { next ->
                        if (next.text.length <= MAX_MACRO_SEQUENCE_CHARS) {
                            sequenceField = next
                        }
                    },
                    label = { Text("Bracket DSL Sequence", fontFamily = HankenGroteskFamily, fontSize = 11.5.sp) },
                    isError = !canSave,
                    textStyle = TextStyle(fontFamily = RedHatMonoFamily, fontSize = 11.5.sp, color = FlipPadColors.AmberInkCeramic),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.InkPrimary,
                        unfocusedBorderColor = FlipPadColors.HairlineRule,
                        focusedContainerColor = FlipPadColors.CeramicLo,
                        unfocusedContainerColor = FlipPadColors.CeramicLo,
                    ),
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (unknownTokens.isNotEmpty()) {
                    Text(
                        text = "Unrecognized tokens (typed literally): ${unknownTokens.joinToString(", ")}",
                        color = FlipPadColors.StatusWarnCeramic,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                SilkscreenRule(label = "quick insert")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    chips.forEach { chip ->
                        Box(
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(FlipPadColors.CeramicHi)
                                .border(1.dp, FlipPadColors.HairlineRule, RoundedCornerShape(5.dp))
                                .semantics { role = Role.Button }
                                .clickable(role = Role.Button) {
                                    val cur = sequenceField
                                    val start = cur.selection.min.coerceIn(0, cur.text.length)
                                    val end = cur.selection.max.coerceIn(start, cur.text.length)
                                    val updated = (cur.text.substring(0, start) + chip + cur.text.substring(end))
                                        .take(MAX_MACRO_SEQUENCE_CHARS)
                                    val newCursor = (start + chip.length).coerceAtMost(updated.length)
                                    sequenceField = TextFieldValue(updated, TextRange(newCursor))
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(chip, color = FlipPadColors.InkPrimary, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                        }
                    }
                }

                SilkscreenRule(label = "preview (${parsedSteps.size})")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    parsedSteps.forEach { step ->
                        val (tag, col) = when (step) {
                            is MacroStep.KeyCombo -> "KEY(${step.usages.size})" to FlipPadColors.AmberInkCeramic
                            is MacroStep.TypeText -> "TXT\"${step.text.take(8)}\"" to FlipPadColors.InkPrimary
                            is MacroStep.DelayMs -> "WAIT ${step.millis}ms" to FlipPadColors.StatusWarnCeramic
                            is MacroStep.Consumer -> "MEDIA ${step.control.label}" to FlipPadColors.StatusCyanCeramic
                            is MacroStep.MouseClick -> "CLICK" to FlipPadColors.StatusOkCeramic
                        }
                        MicroBadge(text = tag, textColor = col)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    val trimmedName = name.trim().ifEmpty { "Macro" }
                    val id = initial?.id?.takeIf { it.isNotEmpty() } ?: "custom_${UUID.randomUUID().toString().take(8)}"
                    onSave(
                        MacroPreset(
                            id = id,
                            name = trimmedName,
                            sequence = sequence,
                            category = category.trim().ifEmpty { "Custom" },
                            isBuiltIn = false,
                        ),
                    )
                },
            ) {
                Text(
                    "SAVE",
                    color = if (canSave) FlipPadColors.AmberInkCeramic else FlipPadColors.InkMuted,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
            }
        },
    )
}
