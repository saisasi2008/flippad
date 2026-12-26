package dev.flippad.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.domain.ActionSequenceParser
import dev.flippad.domain.AppMacroProfile
import dev.flippad.domain.MacroPreset
import dev.flippad.domain.MacroStep
import dev.flippad.domain.PerAppMacroProfiles
import dev.flippad.domain.TargetOs
import dev.flippad.ui.components.HardwareCard
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.theme.FlipPadColors
import java.util.UUID

private data class DeckAction(
    val label: String,
    val cmd: String,
    val icon: ImageVector,
    val accent: Color = FlipPadColors.FlipperOrange,
)

private val deckActions = listOf(
    DeckAction("VOL-", "vol_down", Icons.AutoMirrored.Rounded.VolumeDown),
    DeckAction("VOL+", "vol_up", Icons.AutoMirrored.Rounded.VolumeUp),
    DeckAction("MUTE", "mute", Icons.AutoMirrored.Rounded.VolumeOff, FlipPadColors.FlipperAmber),
    DeckAction("PREV", "prev", Icons.Rounded.FastRewind),
    DeckAction("PLAY", "play_pause", Icons.Rounded.PlayArrow, FlipPadColors.StatusGreen),
    DeckAction("NEXT", "next", Icons.Rounded.FastForward),
    DeckAction("BRI-", "bright_down", Icons.Rounded.BrightnessLow),
    DeckAction("BRI+", "bright_up", Icons.Rounded.BrightnessHigh),
    DeckAction("LOCK", "lock", Icons.Rounded.Lock, FlipPadColors.StatusRed),
    DeckAction("DESK", "desktop", Icons.Rounded.DesktopWindows),
    DeckAction("TASK", "taskmgr", Icons.Rounded.Memory),
    DeckAction("ALT+TB", "alttab", Icons.Rounded.SwapHoriz),
    DeckAction("SHOT", "screenshot", Icons.Rounded.Screenshot, FlipPadColors.StatusCyan),
    DeckAction("CLOSE", "close_tab", Icons.Rounded.Close, FlipPadColors.FlipperAmber),
    DeckAction("NEWTAB", "new_tab", Icons.Rounded.Tab),
    DeckAction("SLEEP", "sleep", Icons.Rounded.NightsStay, FlipPadColors.StatusRed),
)

private val dslChips = listOf(
    "{Win+D}", "{Ctrl+Shift+Esc}", "{Alt+Tab}", "{Win+L}",
    "{mod+C}", "{mod+V}", "{mod+Z}", "{mod+W}", "{mod+T}",
    "{Tab}", "{Enter}", "{Esc}", "{500ms}", "{250ms}",
    "{VOL_UP}", "{VOL_DOWN}", "{MUTE}", "{PLAY_PAUSE}",
    "{CLICK_LEFT}", "{CLICK_RIGHT}",
)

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
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var editingMacro by remember { mutableStateOf<MacroPreset?>(null) }
    var showMacroModal by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var exportText by remember { mutableStateOf("") }
    var importText by remember { mutableStateOf("") }
    var presenterExpanded by remember { mutableStateOf(false) }
    var manualProfileId by remember { mutableStateOf<String?>(null) }
    var timerSeconds by remember { mutableIntStateOf(0) }
    var timerRunning by remember { mutableStateOf(false) }
    val shownAppProfile = remember(activeAppProfile, manualProfileId) {
        if (manualProfileId != null) {
            PerAppMacroProfiles.profiles.firstOrNull { it.id == manualProfileId }
        } else {
            activeAppProfile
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(FlipPadColors.BgObsidian)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HardwareCard(
            title = "Laptop Deck",
            trailing = { MicroBadge(text = targetOs.name, textColor = FlipPadColors.FlipperAmber) },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                deckActions.chunked(4).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        row.forEach { action ->
                            DeckTile(
                                action = action,
                                hapticsEnabled = hapticsEnabled,
                                onClick = { onSystemCommand(action.cmd) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // Clipboard Bridge + Presenter Mode
        HardwareCard(
            title = "Clipboard & Presenter",
            trailing = {
                val timerLabel = if (timerSeconds > 0) {
                    "%02d:%02d".format(timerSeconds / 60, timerSeconds % 60)
                } else {
                    if (presenterExpanded) "SLIDES ON" else "PRO TOOLS"
                }
                MicroBadge(
                    text = timerLabel,
                    textColor = if (timerRunning) FlipPadColors.StatusGreen else FlipPadColors.StatusCyan,
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TactileButton(
                    label = "TYPE CLIPBOARD",
                    active = true,
                    accent = FlipPadColors.FlipperOrange,
                    onClick = {
                        val text = clipboard.getText()?.text.orEmpty()
                        onTypeClipboard(text)
                    },
                    hapticsEnabled = hapticsEnabled,
                    height = 36.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(1.2f),
                )
                TactileButton(
                    label = if (presenterExpanded) "HIDE SLIDES" else "PRESENTER",
                    active = presenterExpanded,
                    accent = FlipPadColors.StatusCyan,
                    onClick = { presenterExpanded = !presenterExpanded },
                    hapticsEnabled = hapticsEnabled,
                    height = 36.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            if (presenterExpanded) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TactileButton(
                        label = "◀ PREV SLIDE",
                        onClick = { onQuickChip("{Left}") },
                        hapticsEnabled = hapticsEnabled,
                        height = 48.dp,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TactileButton(
                        label = "NEXT SLIDE ▶",
                        active = true,
                        accent = FlipPadColors.StatusGreen,
                        onClick = { onQuickChip("{Right}") },
                        hapticsEnabled = hapticsEnabled,
                        height = 48.dp,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1.2f),
                    )
                }
                Spacer(Modifier.height(5.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TactileButton(label = "F5 START", onClick = { onQuickChip("{F5}") }, hapticsEnabled = hapticsEnabled, height = 32.dp, fontSize = 9.sp, modifier = Modifier.weight(1f))
                    TactileButton(label = "B BLANK", onClick = { onQuickChip("{B}") }, hapticsEnabled = hapticsEnabled, height = 32.dp, fontSize = 9.sp, modifier = Modifier.weight(1f))
                    TactileButton(label = "ESC END", onClick = { onQuickChip("{Esc}") }, hapticsEnabled = hapticsEnabled, height = 32.dp, fontSize = 9.sp, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(5.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TactileButton(label = "5M", onClick = { timerSeconds = 300; timerRunning = true }, hapticsEnabled = hapticsEnabled, height = 28.dp, fontSize = 9.sp, modifier = Modifier.weight(1f))
                    TactileButton(label = "10M", onClick = { timerSeconds = 600; timerRunning = true }, hapticsEnabled = hapticsEnabled, height = 28.dp, fontSize = 9.sp, modifier = Modifier.weight(1f))
                    TactileButton(label = "15M", onClick = { timerSeconds = 900; timerRunning = true }, hapticsEnabled = hapticsEnabled, height = 28.dp, fontSize = 9.sp, modifier = Modifier.weight(1f))
                    TactileButton(
                        label = if (timerRunning) "PAUSE" else "RESET",
                        accent = FlipPadColors.FlipperAmber,
                        onClick = {
                            if (timerRunning) timerRunning = false else timerSeconds = 0
                        },
                        hapticsEnabled = hapticsEnabled,
                        height = 28.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1.1f),
                    )
                }
            }
        }

        // Context-Aware Per-App Macro Profiles (auto-switches from PC foreground telemetry)
        HardwareCard(
            title = "App Macro Profiles",
            trailing = {
                val badge = when {
                    manualProfileId != null -> shownAppProfile?.label ?: "MANUAL"
                    activeAppProfile != null -> "AUTO • ${activeAppProfile.label}"
                    !foregroundAppName.isNullOrBlank() -> foregroundAppName.uppercase().take(12)
                    else -> "AUTO"
                }
                MicroBadge(
                    text = badge,
                    textColor = if (shownAppProfile != null) FlipPadColors.StatusGreen else FlipPadColors.TextMuted,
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
                    accent = FlipPadColors.StatusCyan,
                    onClick = { manualProfileId = null },
                    hapticsEnabled = hapticsEnabled,
                    height = 28.dp,
                    fontSize = 8.sp,
                    modifier = Modifier.weight(1f),
                )
                PerAppMacroProfiles.profiles.forEach { profile ->
                    TactileButton(
                        label = profile.label,
                        active = manualProfileId == profile.id || (manualProfileId == null && activeAppProfile?.id == profile.id),
                        accent = FlipPadColors.FlipperOrange,
                        onClick = { manualProfileId = profile.id },
                        hapticsEnabled = hapticsEnabled,
                        height = 28.dp,
                        fontSize = 8.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (shownAppProfile != null) {
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    shownAppProfile.macros.chunked(2).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            row.forEach { macro ->
                                TactileButton(
                                    label = macro.name.uppercase(),
                                    active = false,
                                    accent = FlipPadColors.StatusGreen,
                                    onClick = { onRunMacro(macro) },
                                    hapticsEnabled = hapticsEnabled,
                                    height = 34.dp,
                                    fontSize = 9.sp,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Connect via Wi-Fi to auto-detect VS Code, Chrome, PowerPoint, or VLC — or tap a profile above.",
                    color = FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
            }
        }

        HardwareCard(
            title = "Macro Studio",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmallHeaderAction("EXPORT", Icons.Rounded.Upload) {
                        exportText = onExportJson()
                        showExportDialog = true
                    }
                    SmallHeaderAction("IMPORT", Icons.Rounded.Download) {
                        importText = clipboard.getText()?.text.orEmpty()
                        showImportDialog = true
                    }
                    SmallHeaderAction("NEW", Icons.Rounded.Add) {
                        editingMacro = null
                        showMacroModal = true
                    }
                }
            },
        ) {
            if (customMacros.isNotEmpty()) {
                Text(
                    text = "CUSTOM (${customMacros.size})",
                    color = FlipPadColors.FlipperAmber,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                )
                Spacer(Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    customMacros.forEach { macro ->
                        MacroRow(
                            macro = macro,
                            isCustom = true,
                            hapticsEnabled = hapticsEnabled,
                            onRun = { onRunMacro(macro) },
                            onEdit = {
                                editingMacro = macro
                                showMacroModal = true
                            },
                            onDelete = { onDeleteCustomMacro(macro.id) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            Text(
                text = "BUILT-IN PRESETS",
                color = FlipPadColors.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
            )
            Spacer(Modifier.height(4.dp))
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                builtInMacros.forEach { macro ->
                    MacroRow(
                        macro = macro,
                        isCustom = false,
                        hapticsEnabled = hapticsEnabled,
                        onRun = { onRunMacro(macro) },
                        onEdit = {
                            // Clone built-in into editable custom macro
                            editingMacro = macro.copy(id = "", isBuiltIn = false, name = "${macro.name} (Copy)")
                            showMacroModal = true
                        },
                        onDelete = {},
                    )
                }
            }
        }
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
            containerColor = FlipPadColors.SurfaceCharcoal,
            title = {
                Text("Export JSON", fontFamily = FontFamily.Monospace, color = FlipPadColors.FlipperOrange, fontSize = 14.sp)
            },
            text = {
                OutlinedTextField(
                    value = exportText,
                    onValueChange = {},
                    readOnly = true,
                    maxLines = 10,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = FlipPadColors.TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.FlipperOrange,
                        unfocusedBorderColor = FlipPadColors.BorderStrong,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(exportText))
                        onShowMessage("Copied JSON backup")
                        showExportDialog = false
                    },
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, tint = FlipPadColors.FlipperOrange, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("COPY", color = FlipPadColors.FlipperOrange, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text("CLOSE", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace)
                }
            },
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = FlipPadColors.SurfaceCharcoal,
            title = {
                Text("Import JSON", fontFamily = FontFamily.Monospace, color = FlipPadColors.FlipperOrange, fontSize = 14.sp)
            },
            text = {
                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    placeholder = { Text("Paste FlipPad JSON export...", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                    maxLines = 10,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = FlipPadColors.TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.FlipperOrange,
                        unfocusedBorderColor = FlipPadColors.BorderStrong,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val ok = onImportJson(importText)
                        onShowMessage(if (ok) "Imported settings & macros" else "Invalid JSON format")
                        if (ok) showImportDialog = false
                    },
                ) {
                    Text("IMPORT", color = FlipPadColors.FlipperOrange, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("CANCEL", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace)
                }
            },
        )
    }
}

@Composable
private fun DeckTile(
    action: DeckAction,
    hapticsEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TactileButton(
        label = action.label,
        icon = action.icon,
        iconTint = action.accent,
        onClick = onClick,
        hapticsEnabled = hapticsEnabled,
        height = 50.dp,
        fontSize = 9.sp,
        modifier = modifier,
    )
}

@Composable
private fun SmallHeaderAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(FlipPadColors.KeycapElevated)
            .border(1.dp, FlipPadColors.BorderStrong, RoundedCornerShape(3.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = label, tint = FlipPadColors.FlipperOrange, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(3.dp))
        Text(
            text = label,
            color = FlipPadColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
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
            .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
            .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = macro.name,
                    color = FlipPadColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MicroBadge(
                    text = macro.category.uppercase().take(6),
                    textColor = if (isCustom) FlipPadColors.FlipperOrange else FlipPadColors.TextMuted,
                )
            }
            Text(
                text = macro.sequence,
                color = FlipPadColors.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Rounded.Edit,
            contentDescription = "Edit macro",
            tint = FlipPadColors.TextMuted,
            modifier = Modifier
                .size(20.dp)
                .clickable(onClick = onEdit),
        )
        if (isCustom) {
            Icon(
                imageVector = Icons.Rounded.Delete,
                contentDescription = "Delete macro",
                tint = FlipPadColors.StatusRed.copy(alpha = 0.8f),
                modifier = Modifier
                    .size(20.dp)
                    .clickable(onClick = onDelete),
            )
        }
        TactileButton(
            label = "RUN",
            active = true,
            onClick = onRun,
            hapticsEnabled = hapticsEnabled,
            height = 30.dp,
            fontSize = 9.sp,
            modifier = Modifier.width(46.dp),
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
    var sequence by remember { mutableStateOf(initial?.sequence ?: "{Win+D}") }
    val parsedSteps = remember(sequence, targetOs) { ActionSequenceParser.parse(sequence, targetOs) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FlipPadColors.SurfaceCharcoal,
        title = {
            Text(
                text = if (initial?.id.isNullOrEmpty()) "NEW MACRO" else "EDIT MACRO",
                color = FlipPadColors.FlipperOrange,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = FlipPadColors.TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.FlipperOrange,
                        unfocusedBorderColor = FlipPadColors.BorderStrong,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text("Category", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = FlipPadColors.TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.FlipperOrange,
                        unfocusedBorderColor = FlipPadColors.BorderStrong,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = sequence,
                    onValueChange = { sequence = it },
                    label = { Text("Bracket DSL Sequence", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = FlipPadColors.FlipperAmber),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FlipPadColors.FlipperOrange,
                        unfocusedBorderColor = FlipPadColors.BorderStrong,
                    ),
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = "QUICK INSERT",
                    color = FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    dslChips.forEach { chip ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .background(FlipPadColors.KeycapElevated)
                                .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                                .clickable { sequence += chip }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Text(chip, color = FlipPadColors.TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        }
                    }
                }

                // Live step preview
                Text(
                    text = "PREVIEW (${parsedSteps.size} steps)",
                    color = FlipPadColors.StatusGreen,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    parsedSteps.forEach { step ->
                        val (tag, col) = when (step) {
                            is MacroStep.KeyCombo -> "KEY(${step.usages.size})" to FlipPadColors.FlipperOrange
                            is MacroStep.TypeText -> "TXT\"${step.text.take(8)}\"" to FlipPadColors.TextPrimary
                            is MacroStep.DelayMs -> "WAIT ${step.millis}ms" to FlipPadColors.FlipperAmber
                            is MacroStep.Consumer -> "MEDIA ${step.control.label}" to FlipPadColors.StatusCyan
                            is MacroStep.MouseClick -> "CLICK" to FlipPadColors.StatusGreen
                        }
                        MicroBadge(text = tag, textColor = col)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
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
                Text("SAVE", color = FlipPadColors.FlipperOrange, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace)
            }
        },
    )
}
