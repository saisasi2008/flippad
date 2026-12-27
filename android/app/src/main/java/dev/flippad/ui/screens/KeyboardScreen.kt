package dev.flippad.ui.screens

import android.content.res.Configuration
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.ScreenLockRotation
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import dev.flippad.domain.HidCharMap
import dev.flippad.domain.KeyModifiers
import dev.flippad.domain.MouseButtons
import dev.flippad.sensors.MotionEngine
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.OledBracketBox
import dev.flippad.ui.components.OledCavity
import dev.flippad.ui.components.SegmentedHardwareTabs
import dev.flippad.ui.components.SilkscreenRule
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.components.flippadTick
import androidx.compose.ui.platform.LocalView
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.RedHatMonoFamily

private data class KeyCap(
    val base: String,
    val shifted: String = base,
    val usageId: Int,
    val weight: Float = 1f,
    val darkCap: Boolean = false,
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

// Full physical 65% mechanical board rows for edge-to-edge landscape fullscreen typing
private val landscapeRow1 = listOf(
    KeyCap("`", "~", HidCharMap.KEY_GRAVE, 0.92f),
    KeyCap("1", "!", 0x1E), KeyCap("2", "@", 0x1F), KeyCap("3", "#", 0x20),
    KeyCap("4", "$", 0x21), KeyCap("5", "%", 0x22), KeyCap("6", "^", 0x23),
    KeyCap("7", "&", 0x24), KeyCap("8", "*", 0x25), KeyCap("9", "(", 0x26),
    KeyCap("0", ")", 0x27),
    KeyCap("-", "_", HidCharMap.KEY_MINUS),
    KeyCap("=", "+", HidCharMap.KEY_EQUAL),
    KeyCap("BKSP", "BKSP", HidCharMap.KEY_BACKSPACE, weight = 1.68f, darkCap = true),
)

private val landscapeRow2 = listOf(
    KeyCap("TAB", "TAB", HidCharMap.KEY_TAB, weight = 1.38f, darkCap = true),
    KeyCap("q", "Q", 0x14), KeyCap("w", "W", 0x1A), KeyCap("e", "E", 0x08),
    KeyCap("r", "R", 0x15), KeyCap("t", "T", 0x17), KeyCap("y", "Y", 0x1C),
    KeyCap("u", "U", 0x18), KeyCap("i", "I", 0x0C), KeyCap("o", "O", 0x12),
    KeyCap("p", "P", 0x13),
    KeyCap("[", "{", HidCharMap.KEY_LEFT_BRACE),
    KeyCap("]", "}", HidCharMap.KEY_RIGHT_BRACE),
    KeyCap("\\", "|", HidCharMap.KEY_BACKSLASH, weight = 1.22f),
)

private val landscapeRow3 = listOf(
    KeyCap("CAPS", "CAPS", HidCharMap.KEY_CAPS_LOCK, weight = 1.56f, darkCap = true),
    KeyCap("a", "A", 0x04), KeyCap("s", "S", 0x16), KeyCap("d", "D", 0x07),
    KeyCap("f", "F", 0x09), KeyCap("g", "G", 0x0A), KeyCap("h", "H", 0x0B),
    KeyCap("j", "J", 0x0D), KeyCap("k", "K", 0x0E), KeyCap("l", "L", 0x0F),
    KeyCap(";", ":", HidCharMap.KEY_SEMICOLON),
    KeyCap("'", "\"", HidCharMap.KEY_APOSTROPHE),
)

private val landscapeRow4 = listOf(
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
    onImeReplace: (backspaceCount: Int, insertText: String) -> Unit = { bs, ins ->
        if (bs > 0) onQuickChip((1..bs).joinToString("") { "{Backspace}" })
        if (ins.isNotEmpty()) onSendText(ins)
    },
    onUpdateImeQuickBar: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    landscapeLocked: Boolean = false,
    onToggleLandscapeLock: () -> Unit = {},
    pointerSensitivity: Float = 1.5f,
    scrollSensitivity: Float = 1.2f,
    gyroActive: Boolean = false,
    gyroAvailable: Boolean = false,
    tiltSteeringAvailable: Boolean = false,
    sensorHealth: MotionEngine.SensorHealth = MotionEngine.SensorHealth.OK,
    sensorKind: MotionEngine.SensorKind = MotionEngine.SensorKind.GYROSCOPE,
    onToggleGyro: () -> Unit = {},
    onMouseDelta: (dx: Int, dy: Int, wheel: Int, pan: Int, buttonsOverride: Int?) -> Unit = { _, _, _, _, _ -> },
    onMouseButtonChange: (buttonMask: Int, pressed: Boolean) -> Unit = { _, _ -> },
    onMouseQuickClick: (buttonMask: Int) -> Unit = {},
    onMouseZoomStep: (wheelDelta: Int) -> Unit = {},
    onThreeFingerGesture: (direction: String) -> Unit = {},
) {
    var modeIndex by rememberSaveable { mutableIntStateOf(0) }
    var stickyMods by rememberSaveable { mutableIntStateOf(0) }
    var lastSentText by rememberSaveable { mutableStateOf("") }
    var showFRow by rememberSaveable { mutableStateOf(false) }
    var showPunctRow by rememberSaveable { mutableStateOf(false) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // In landscape, collapse chrome into a sleek single utility strip directly above the full-bleed board
    if (isLandscape) {
        Column(
            modifier = modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LandscapeKeyboardTopBar(
                modeIndex = modeIndex,
                onSelectMode = { modeIndex = it },
                stickyMods = stickyMods,
                showFRow = showFRow,
                onToggleFRow = { showFRow = !showFRow },
                showPunctRow = showPunctRow,
                onTogglePunctRow = { showPunctRow = !showPunctRow },
                landscapeLocked = landscapeLocked,
                onToggleLandscapeLock = onToggleLandscapeLock,
                onEsc = {
                    onKeyTap(stickyMods, HidCharMap.KEY_ESC)
                    stickyMods = 0
                },
                hapticsEnabled = hapticsEnabled,
            )

            when (modeIndex) {
                0 -> Landscape65Keyboard(
                    stickyMods = stickyMods,
                    onStickyModsChange = { stickyMods = it },
                    showFRow = showFRow,
                    showExtraRow = showPunctRow,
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
                    onImeReplace = onImeReplace,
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
        return
    }

    var heldMouseButtons by remember { mutableIntStateOf(0) }
    val view = LocalView.current

    // Portrait layout: reuses the exact same TouchpadSurface (with Gyro ON/OFF + T-line L/R clicks),
    // exact mode strip + rotate button, and compact bottom-anchored 65% keyboard at thumb height.
    Column(modifier = modifier.fillMaxSize()) {
        // Upper live OLED Touchpad (exact shared TouchpadSurface from PAD — zero duplicate code!)
        TouchpadSurface(
            pointerSensitivity = pointerSensitivity,
            scrollSensitivity = scrollSensitivity,
            gyroActive = gyroActive,
            gyroAvailable = gyroAvailable,
            hapticsEnabled = hapticsEnabled,
            onMouseDelta = onMouseDelta,
            onButtonChange = onMouseButtonChange,
            onQuickClick = onMouseQuickClick,
            onZoomStep = onMouseZoomStep,
            onThreeFingerGesture = onThreeFingerGesture,
            tiltSteeringAvailable = tiltSteeringAvailable,
            sensorHealth = sensorHealth,
            sensorKind = sensorKind,
            heldButtons = heldMouseButtons,
            onHeldButtonsChange = { heldMouseButtons = it },
            showBottomHint = false,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 128.dp)
                .weight(if (modeIndex == 0) 0.78f else 1f),
            topRightOverlay = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                    }
                    Row(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(
                                if (gyroActive) FlipPadColors.LedAmberCore.copy(alpha = 0.16f)
                                else Color.White.copy(alpha = 0.08f),
                            )
                            .border(
                                1.dp,
                                if (gyroActive) FlipPadColors.OledAmber.copy(alpha = 0.85f)
                                else FlipPadColors.OledStroke.copy(alpha = 0.55f),
                                RoundedCornerShape(5.dp),
                            )
                            .semantics {
                                role = Role.Switch
                                contentDescription = if (gyroActive) "Turn gyro air mouse off" else "Turn gyro air mouse on"
                                selected = gyroActive
                            }
                            .clickable(enabled = gyroAvailable) {
                                view.flippadTick(hapticsEnabled)
                                onToggleGyro()
                            }
                            .padding(horizontal = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (gyroActive) FlipPadColors.LedAmberCore else FlipPadColors.LedOff.copy(alpha = 0.65f),
                                ),
                        )
                        Text(
                            text = if (gyroActive) "GYRO ON" else "GYRO OFF",
                            color = if (gyroActive) FlipPadColors.OledAmber else FlipPadColors.OledInkSecondary,
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                        )
                    }
                }
            },
            bottomBarContent = {
                // T-line split mouse clicks directly along bottom of touchpad
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .background(Color.Black.copy(alpha = 0.25f))
                        .border(0.dp, Color.Transparent),
                ) {
                    PadSplitClickButton(
                        short = "L",
                        label = "LEFT",
                        buttonMask = MouseButtons.LEFT,
                        heldMask = heldMouseButtons,
                        hapticsEnabled = hapticsEnabled,
                        onButtonChange = { mask, down ->
                            heldMouseButtons = if (down) heldMouseButtons or mask else heldMouseButtons and mask.inv()
                            onMouseButtonChange(mask, down)
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(FlipPadColors.OledInk.copy(alpha = 0.22f)),
                    )
                    PadSplitClickButton(
                        short = "R",
                        label = "RIGHT",
                        buttonMask = MouseButtons.RIGHT,
                        heldMask = heldMouseButtons,
                        hapticsEnabled = hapticsEnabled,
                        onButtonChange = { mask, down ->
                            heldMouseButtons = if (down) heldMouseButtons or mask else heldMouseButtons and mask.inv()
                            onMouseButtonChange(mask, down)
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            },
        )

        ChannelSpacer(5.dp)

        // Exact Image 2 strip: [ 65% | IME | NUM ]  [↻]
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CeramicPanel(
                modifier = Modifier.weight(1f),
                cornerRadius = 10.dp,
                contentPadding = PaddingValues(4.dp),
            ) {
                SegmentedHardwareTabs(
                    items = listOf("65%", "IME", "NUM"),
                    selectedIndex = modeIndex,
                    onSelect = { modeIndex = it },
                    hapticsEnabled = hapticsEnabled,
                    height = 38.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(FlipPadColors.CeramicHi)
                    .border(1.dp, FlipPadColors.ChassisChannel.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                    .semantics {
                        role = Role.Button
                        contentDescription = if (landscapeLocked) "Exit fullscreen landscape keyboard" else "Rotate to fullscreen landscape keyboard"
                        selected = landscapeLocked
                    }
                    .clickable(role = Role.Button, onClick = onToggleLandscapeLock),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (landscapeLocked) Icons.Rounded.ScreenLockRotation else Icons.Rounded.ScreenRotation,
                    contentDescription = if (landscapeLocked) "Exit fullscreen keyboard" else "Rotate keyboard fullscreen",
                    tint = FlipPadColors.InkPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        ChannelSpacer(5.dp)

        // Bottom-anchored compact square-ish keyboard right at thumb height (exact Image 1 proportions!)
        when (modeIndex) {
            0 -> Compact65Keyboard(
                stickyMods = stickyMods,
                onStickyModsChange = { stickyMods = it },
                showFRow = showFRow,
                onToggleFRow = { showFRow = !showFRow },
                showPunctRow = showPunctRow,
                onTogglePunctRow = { showPunctRow = !showPunctRow },
                hapticsEnabled = hapticsEnabled,
                onKeyTap = onKeyTap,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1.22f, fill = false)
                    .verticalScroll(rememberScrollState()),
            )
            1 -> ImeStreamKeyboard(
                quickKeys = imeQuickBarKeys,
                hapticsEnabled = hapticsEnabled,
                onSendText = { txt ->
                    lastSentText = txt
                    onSendText(txt)
                },
                onQuickChip = onQuickChip,
                onImeReplace = onImeReplace,
                onUpdateQuickKeys = onUpdateImeQuickBar,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
            2 -> HardwareNumpad(
                hapticsEnabled = hapticsEnabled,
                onKeyTap = onKeyTap,
                modifier = Modifier.fillMaxWidth().height(265.dp),
            )
        }
    }
}

@Composable
private fun PadSplitClickButton(
    short: String,
    label: String,
    buttonMask: Int,
    heldMask: Int,
    hapticsEnabled: Boolean,
    onButtonChange: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var downLocal by remember { mutableStateOf(false) }
    val active = downLocal || (heldMask and buttonMask) != 0
    Box(
        modifier = modifier
            .background(
                if (active) FlipPadColors.LedAmberCore.copy(alpha = 0.22f)
                else Color.Transparent,
            )
            .border(
                width = 0.dp,
                color = Color.Transparent,
            )
            .semantics {
                role = Role.Button
                contentDescription = "$label mouse button"
            }
            .pointerInput(buttonMask) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    down.consume()
                    downLocal = true
                    view.flippadTick(hapticsEnabled)
                    onButtonChange(buttonMask, true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pid } ?: break
                            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                        }
                    } finally {
                        downLocal = false
                        onButtonChange(buttonMask, false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Hairline top border matching user's drawn horizontal line
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(1.dp)
                .background(FlipPadColors.OledInk.copy(alpha = 0.22f)),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = short,
                color = if (active) FlipPadColors.OledAmber else FlipPadColors.OledInk,
                fontFamily = RedHatMonoFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.5.sp,
            )
            Text(
                text = label,
                color = if (active) FlipPadColors.OledAmber.copy(alpha = 0.85f) else FlipPadColors.OledMicro,
                fontFamily = RedHatMonoFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 10.5.sp,
            )
        }
    }
}

@Composable
private fun RotateOledButton(
    landscapeLocked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (landscapeLocked) FlipPadColors.LedAmberCore.copy(alpha = 0.22f) else Color.Transparent)
            .border(
                1.dp,
                if (landscapeLocked) FlipPadColors.OledAmber else FlipPadColors.OledStroke.copy(alpha = 0.55f),
                RoundedCornerShape(6.dp),
            )
            .semantics {
                role = Role.Button
                contentDescription = if (landscapeLocked) "Exit fullscreen landscape keyboard" else "Rotate to fullscreen landscape keyboard"
                selected = landscapeLocked
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (landscapeLocked) Icons.Rounded.ScreenLockRotation else Icons.Rounded.ScreenRotation,
            contentDescription = if (landscapeLocked) "Exit fullscreen keyboard" else "Rotate keyboard fullscreen",
            tint = if (landscapeLocked) FlipPadColors.OledAmber else FlipPadColors.OledInk,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun LandscapeKeyboardTopBar(
    modeIndex: Int,
    onSelectMode: (Int) -> Unit,
    stickyMods: Int,
    showFRow: Boolean,
    onToggleFRow: () -> Unit,
    showPunctRow: Boolean,
    onTogglePunctRow: () -> Unit,
    landscapeLocked: Boolean,
    onToggleLandscapeLock: () -> Unit,
    onEsc: () -> Unit,
    hapticsEnabled: Boolean,
) {
    OledCavity(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp),
        cornerRadius = 8.dp,
        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            TactileButton(
                label = "ESC",
                enamelFill = true,
                onClick = onEsc,
                hapticsEnabled = hapticsEnabled,
                fontSize = 11.sp,
                horizontalPadding = 8.dp,
                useExplicitHeight = false,
                modifier = Modifier.width(54.dp).fillMaxHeight(),
            )

            // Compact inline mode pills (`65% | IME | NUM`)
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(1.dp, FlipPadColors.OledStroke.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf("65%", "IME", "NUM").forEachIndexed { idx, label ->
                    val sel = idx == modeIndex
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (sel) FlipPadColors.OledInk else Color.Transparent)
                            .clickable(role = Role.Tab) { onSelectMode(idx) }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (sel) FlipPadColors.OledBg else FlipPadColors.OledInkSecondary,
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (modeIndex == 0) {
                TactileButton(
                    label = "F1–12",
                    active = showFRow,
                    darkCap = !showFRow,
                    ledColor = if (showFRow) FlipPadColors.LedAmberCore else null,
                    onClick = onToggleFRow,
                    hapticsEnabled = hapticsEnabled,
                    fontSize = 10.5.sp,
                    horizontalPadding = 8.dp,
                    useExplicitHeight = false,
                    modifier = Modifier.fillMaxHeight(),
                )
                TactileButton(
                    label = "NAV",
                    active = showPunctRow,
                    darkCap = !showPunctRow,
                    ledColor = if (showPunctRow) FlipPadColors.LedAmberCore else null,
                    onClick = onTogglePunctRow,
                    hapticsEnabled = hapticsEnabled,
                    fontSize = 10.5.sp,
                    horizontalPadding = 8.dp,
                    useExplicitHeight = false,
                    modifier = Modifier.fillMaxHeight(),
                )
            }

            Spacer(Modifier.weight(1f))

            if (stickyMods != 0 && modeIndex == 0) {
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
                Text(
                    text = "65% mechanical",
                    color = FlipPadColors.OledMicro,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.Light,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }

            RotateOledButton(
                landscapeLocked = landscapeLocked,
                onClick = onToggleLandscapeLock,
                modifier = Modifier.size(34.dp),
            )
        }
    }
}

/**
 * Full-bleed physical 65% mechanical keyboard layout for landscape mode.
 * Fills 100% width x 100% height cleanly with zero scrolling and exact hardware stagger.
 */
@Composable
private fun Landscape65Keyboard(
    stickyMods: Int,
    onStickyModsChange: (Int) -> Unit,
    showFRow: Boolean,
    showExtraRow: Boolean,
    hapticsEnabled: Boolean,
    onKeyTap: (modifiers: Int, usageId: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shiftOn = (stickyMods and KeyModifiers.LSHIFT) != 0

    fun toggleMod(mask: Int) = onStickyModsChange(stickyMods xor mask)
    fun tapKey(usageId: Int) {
        onKeyTap(stickyMods, usageId)
        onStickyModsChange(0)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(10.dp))
            .background(FlipPadColors.ChassisChannel)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (showFRow) {
            Row(
                modifier = Modifier.fillMaxWidth().weight(0.8f),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                fRow.forEach { key ->
                    TactileButton(
                        label = key.base,
                        onClick = { tapKey(key.usageId) },
                        darkCap = true,
                        hapticsEnabled = hapticsEnabled,
                        fontSize = 11.sp,
                        horizontalPadding = 2.dp,
                        useExplicitHeight = false,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }

        if (showExtraRow) {
            Row(
                modifier = Modifier.fillMaxWidth().weight(0.75f),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                TactileButton("INS", { tapKey(HidCharMap.KEY_INSERT) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, fontSize = 10.5.sp, horizontalPadding = 2.dp, useExplicitHeight = false)
                TactileButton("PSC", { tapKey(HidCharMap.KEY_PRINT_SCREEN) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, fontSize = 10.5.sp, horizontalPadding = 2.dp, useExplicitHeight = false)
                TactileButton("HOME", { tapKey(HidCharMap.KEY_HOME) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, fontSize = 10.5.sp, horizontalPadding = 2.dp, useExplicitHeight = false)
                TactileButton("END", { tapKey(HidCharMap.KEY_END) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, fontSize = 10.5.sp, horizontalPadding = 2.dp, useExplicitHeight = false)
                TactileButton("PGUP", { tapKey(HidCharMap.KEY_PAGE_UP) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, fontSize = 10.5.sp, horizontalPadding = 2.dp, useExplicitHeight = false)
                TactileButton("PGDN", { tapKey(HidCharMap.KEY_PAGE_DOWN) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, fontSize = 10.5.sp, horizontalPadding = 2.dp, useExplicitHeight = false)
                TactileButton("DEL", { tapKey(HidCharMap.KEY_DELETE) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, fontSize = 10.5.sp, horizontalPadding = 2.dp, useExplicitHeight = false)
            }
        }

        // Row 1: ` 1 2 3 4 5 6 7 8 9 0 - = BKSP
        LandscapeKeyRow(landscapeRow1, shiftOn, hapticsEnabled, ::tapKey, Modifier.weight(1f))

        // Row 2: TAB Q W E R T Y U I O P [ ] \
        LandscapeKeyRow(landscapeRow2, shiftOn, hapticsEnabled, ::tapKey, Modifier.weight(1f))

        // Row 3: CAPS A S D F G H J K L ; ' RET
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            landscapeRow3.forEach { key ->
                TactileButton(
                    label = if (key.darkCap) key.base else if (shiftOn) key.shifted else key.base,
                    darkCap = key.darkCap,
                    onClick = { tapKey(key.usageId) },
                    hapticsEnabled = hapticsEnabled,
                    fontSize = if (key.darkCap) 10.5.sp else 14.sp,
                    horizontalPadding = 2.dp,
                    useExplicitHeight = false,
                    modifier = Modifier.weight(key.weight).fillMaxHeight(),
                )
            }
            TactileButton(
                label = "RET",
                enamelFill = true,
                onClick = { tapKey(HidCharMap.KEY_ENTER) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 11.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(1.86f).fillMaxHeight(),
            )
        }

        // Row 4: SHF Z X C V B N M , . / DEL ▲ PGUP
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TactileButton(
                label = "SHF",
                active = shiftOn,
                darkCap = !shiftOn,
                ledColor = if (shiftOn) FlipPadColors.LedAmberCore else FlipPadColors.LedOff.copy(alpha = 0.45f),
                onClick = { toggleMod(KeyModifiers.LSHIFT) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(1.9f).fillMaxHeight(),
            )
            landscapeRow4.forEach { key ->
                TactileButton(
                    label = if (shiftOn) key.shifted else key.base,
                    onClick = { tapKey(key.usageId) },
                    hapticsEnabled = hapticsEnabled,
                    fontSize = 14.sp,
                    horizontalPadding = 2.dp,
                    useExplicitHeight = false,
                    modifier = Modifier.weight(key.weight).fillMaxHeight(),
                )
            }
            TactileButton(
                label = "DEL",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_DELETE) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(1.1f).fillMaxHeight(),
            )
            TactileButton(
                label = "",
                icon = Icons.Rounded.KeyboardArrowUp,
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_UP) },
                hapticsEnabled = hapticsEnabled,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                contentDescriptionOverride = "Arrow up",
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            TactileButton(
                label = "PGDN",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_PAGE_DOWN) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }

        // Row 5: CTL WIN ALT SPACE RALT HOME END ◄ ▼ ►
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            listOf(
                Triple("CTL", KeyModifiers.LCTRL, 1.15f),
                Triple("WIN", KeyModifiers.LGUI, 1.05f),
                Triple("ALT", KeyModifiers.LALT, 1.05f),
            ).forEach { (lbl, mask, wt) ->
                val isOn = (stickyMods and mask) != 0
                TactileButton(
                    label = lbl,
                    active = isOn,
                    darkCap = !isOn,
                    ledColor = if (isOn) FlipPadColors.LedAmberCore else FlipPadColors.LedOff.copy(alpha = 0.45f),
                    onClick = { toggleMod(mask) },
                    hapticsEnabled = hapticsEnabled,
                    fontSize = 10.5.sp,
                    horizontalPadding = 2.dp,
                    useExplicitHeight = false,
                    modifier = Modifier.weight(wt).fillMaxHeight(),
                )
            }
            TactileButton(
                label = "SPACE",
                onClick = { tapKey(HidCharMap.KEY_SPACE) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 11.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(4.75f).fillMaxHeight(),
            )
            val rAltOn = (stickyMods and KeyModifiers.RALT) != 0
            TactileButton(
                label = "RALT",
                active = rAltOn,
                darkCap = !rAltOn,
                ledColor = if (rAltOn) FlipPadColors.LedAmberCore else FlipPadColors.LedOff.copy(alpha = 0.45f),
                onClick = { toggleMod(KeyModifiers.RALT) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(1.05f).fillMaxHeight(),
            )
            TactileButton(
                label = "HOME",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_HOME) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            TactileButton(
                label = "END",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_END) },
                hapticsEnabled = hapticsEnabled,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(0.95f).fillMaxHeight(),
            )
            TactileButton(
                label = "",
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_LEFT) },
                hapticsEnabled = hapticsEnabled,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                contentDescriptionOverride = "Arrow left",
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            TactileButton(
                label = "",
                icon = Icons.Rounded.KeyboardArrowDown,
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_DOWN) },
                hapticsEnabled = hapticsEnabled,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                contentDescriptionOverride = "Arrow down",
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            TactileButton(
                label = "",
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_RIGHT) },
                hapticsEnabled = hapticsEnabled,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                contentDescriptionOverride = "Arrow right",
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun LandscapeKeyRow(
    keys: List<KeyCap>,
    shiftOn: Boolean,
    hapticsEnabled: Boolean,
    onTap: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        keys.forEach { key ->
            val primary = if (key.darkCap) key.base else if (shiftOn) key.shifted else key.base
            TactileButton(
                label = primary,
                darkCap = key.darkCap,
                onClick = { onTap(key.usageId) },
                hapticsEnabled = hapticsEnabled,
                fontSize = if (key.darkCap) 10.5.sp else 14.sp,
                horizontalPadding = 2.dp,
                useExplicitHeight = false,
                modifier = Modifier.weight(key.weight).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun Compact65Keyboard(
    stickyMods: Int,
    onStickyModsChange: (Int) -> Unit,
    showFRow: Boolean,
    onToggleFRow: () -> Unit,
    showPunctRow: Boolean,
    onTogglePunctRow: () -> Unit,
    hapticsEnabled: Boolean,
    onKeyTap: (modifiers: Int, usageId: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shiftOn = (stickyMods and KeyModifiers.LSHIFT) != 0

    fun toggleMod(mask: Int) {
        onStickyModsChange(stickyMods xor mask)
    }

    fun tapKey(usageId: Int) {
        onKeyTap(stickyMods, usageId)
        onStickyModsChange(0)
    }

    // Compact square-ish keycaps anchored right above bottom nav (exact Image 1 proportions!)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FlipPadColors.ChassisChannel)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(3.5.dp),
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
                height = 38.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(1f),
            )
            TactileButton(
                label = "TAB",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_TAB) },
                hapticsEnabled = hapticsEnabled,
                height = 38.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(1f),
            )
            TactileButton(
                label = "DEL",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_DELETE) },
                hapticsEnabled = hapticsEnabled,
                height = 38.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(1f),
            )
            TactileButton(
                label = "F1–12",
                active = showFRow,
                darkCap = !showFRow,
                ledColor = if (showFRow) FlipPadColors.LedAmberCore else null,
                onClick = onToggleFRow,
                hapticsEnabled = hapticsEnabled,
                height = 38.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(1.1f),
            )
            TactileButton(
                label = "SYM",
                active = showPunctRow,
                darkCap = !showPunctRow,
                ledColor = if (showPunctRow) FlipPadColors.LedAmberCore else null,
                onClick = onTogglePunctRow,
                hapticsEnabled = hapticsEnabled,
                height = 38.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(0.95f),
            )
        }

        AnimatedVisibility(visible = showFRow) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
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
                        horizontalPadding = 2.dp,
                        modifier = Modifier.width(48.dp),
                    )
                }
            }
        }

        AnimatedVisibility(visible = showPunctRow) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                punctRow.forEach { key ->
                    TactileButton(
                        label = if (shiftOn) key.shifted else key.base,
                        onClick = { tapKey(key.usageId) },
                        hapticsEnabled = hapticsEnabled,
                        height = 40.dp,
                        fontSize = if (key.base.length > 1) 10.5.sp else 12.sp,
                        horizontalPadding = 2.dp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Number + Alpha rows (compact square-ish milled PBT ceramic caps)
        KeyRow(numberRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 42)
        KeyRow(qwertyRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 43)
        KeyRow(homeRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 43)
        KeyRow(bottomRow, shiftOn, hapticsEnabled, ::tapKey, keyHeight = 43)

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
                height = 42.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(1.25f),
            )
            TactileButton(
                label = "SPACE",
                onClick = { tapKey(HidCharMap.KEY_SPACE) },
                hapticsEnabled = hapticsEnabled,
                height = 42.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(2.65f),
            )
            TactileButton(
                label = "BKSP",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_BACKSPACE) },
                hapticsEnabled = hapticsEnabled,
                height = 42.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(1.25f),
            )
            TactileButton(
                label = "RET",
                enamelFill = true,
                onClick = { tapKey(HidCharMap.KEY_ENTER) },
                hapticsEnabled = hapticsEnabled,
                height = 42.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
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
                    height = 40.dp,
                    fontSize = 10.5.sp,
                    horizontalPadding = 2.dp,
                    modifier = Modifier.weight(1f),
                )
            }
            TactileButton(
                label = "CAPS",
                darkCap = true,
                onClick = { tapKey(HidCharMap.KEY_CAPS_LOCK) },
                hapticsEnabled = hapticsEnabled,
                height = 40.dp,
                fontSize = 10.5.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier.weight(1f),
            )
        }

        // Navigation row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TactileButton("HOME", { tapKey(HidCharMap.KEY_HOME) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp, horizontalPadding = 2.dp)
            TactileButton("END", { tapKey(HidCharMap.KEY_END) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp, horizontalPadding = 2.dp)
            TactileButton("PGUP", { tapKey(HidCharMap.KEY_PAGE_UP) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp, horizontalPadding = 2.dp)
            TactileButton("PGDN", { tapKey(HidCharMap.KEY_PAGE_DOWN) }, Modifier.weight(1f), hapticsEnabled = hapticsEnabled, height = 40.dp, fontSize = 10.5.sp, horizontalPadding = 2.dp)
        }

        // Vector arrow cluster (zero Unicode arrow glyphs!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TactileButton("", { tapKey(HidCharMap.KEY_LEFT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft, hapticsEnabled = hapticsEnabled, height = 42.dp, horizontalPadding = 2.dp, contentDescriptionOverride = "Arrow left")
            TactileButton("", { tapKey(HidCharMap.KEY_DOWN) }, Modifier.weight(1f), icon = Icons.Rounded.KeyboardArrowDown, hapticsEnabled = hapticsEnabled, height = 42.dp, horizontalPadding = 2.dp, contentDescriptionOverride = "Arrow down")
            TactileButton("", { tapKey(HidCharMap.KEY_UP) }, Modifier.weight(1f), icon = Icons.Rounded.KeyboardArrowUp, hapticsEnabled = hapticsEnabled, height = 42.dp, horizontalPadding = 2.dp, contentDescriptionOverride = "Arrow up")
            TactileButton("", { tapKey(HidCharMap.KEY_RIGHT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight, hapticsEnabled = hapticsEnabled, height = 42.dp, horizontalPadding = 2.dp, contentDescriptionOverride = "Arrow right")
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
                fontSize = 13.5.sp,
                horizontalPadding = 2.dp,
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
    onImeReplace: (backspaceCount: Int, insertText: String) -> Unit,
    onUpdateQuickKeys: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var liveStream by rememberSaveable { mutableStateOf(true) }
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
                        if (backspaces > 0 || insert.isNotEmpty()) {
                            onImeReplace(backspaces, insert)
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
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(FlipPadColors.ChassisChannel)
            .padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TactileButton("NUM", { onKeyTap(0, HidCharMap.KEY_NUM_LOCK) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 12.sp)
            TactileButton("/", { onKeyTap(0, HidCharMap.KEY_KP_DIVIDE) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 18.sp)
            TactileButton("*", { onKeyTap(0, HidCharMap.KEY_KP_MULTIPLY) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 18.sp)
            TactileButton("-", { onKeyTap(0, HidCharMap.KEY_KP_MINUS) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TactileButton("7", { onKeyTap(0, HidCharMap.KEY_KP_7) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("8", { onKeyTap(0, HidCharMap.KEY_KP_8) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("9", { onKeyTap(0, HidCharMap.KEY_KP_9) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("+", { onKeyTap(0, HidCharMap.KEY_KP_PLUS) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TactileButton("4", { onKeyTap(0, HidCharMap.KEY_KP_4) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("5", { onKeyTap(0, HidCharMap.KEY_KP_5) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("6", { onKeyTap(0, HidCharMap.KEY_KP_6) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("BKSP", { onKeyTap(0, HidCharMap.KEY_BACKSPACE) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 11.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TactileButton("1", { onKeyTap(0, HidCharMap.KEY_KP_1) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("2", { onKeyTap(0, HidCharMap.KEY_KP_2) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("3", { onKeyTap(0, HidCharMap.KEY_KP_3) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton("=", { onKeyTap(0, HidCharMap.KEY_EQUAL) }, Modifier.weight(1f).fillMaxHeight(), darkCap = true, hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
        }
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TactileButton("0", { onKeyTap(0, HidCharMap.KEY_KP_0) }, Modifier.weight(2f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton(".", { onKeyTap(0, HidCharMap.KEY_KP_DOT) }, Modifier.weight(1f).fillMaxHeight(), hapticsEnabled = hapticsEnabled, useExplicitHeight = false, fontSize = 20.sp)
            TactileButton(
                "ENT",
                { onKeyTap(0, HidCharMap.KEY_KP_ENTER) },
                Modifier.weight(1f).fillMaxHeight(),
                enamelFill = true,
                hapticsEnabled = hapticsEnabled,
                useExplicitHeight = false,
                fontSize = 13.sp,
            )
        }
    }
}
