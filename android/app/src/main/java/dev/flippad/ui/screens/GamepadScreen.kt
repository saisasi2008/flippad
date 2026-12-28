package dev.flippad.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.ScreenLockRotation
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.flippad.data.ControlRemap
import dev.flippad.data.ControlRemapKind
import dev.flippad.data.GamepadControlConfig
import dev.flippad.data.GamepadControlId
import dev.flippad.data.GamepadGlyphStyle
import dev.flippad.data.GamepadGyroMode
import dev.flippad.data.GamepadLayoutConfig
import dev.flippad.data.GamepadLayoutPreset
import dev.flippad.data.GamepadLayoutPresets
import dev.flippad.data.GyroActivationMode
import dev.flippad.data.TrackpadMode
import dev.flippad.domain.ActionSequenceParser
import dev.flippad.domain.GamepadButtons
import dev.flippad.domain.GamepadState
import dev.flippad.domain.MacroStep
import dev.flippad.sensors.MotionEngine
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import dev.flippad.ui.components.AnalogStickPad
import dev.flippad.ui.components.AnalogTriggerPad
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.DPadControl
import dev.flippad.ui.components.DotMatrixVuColumn
import dev.flippad.ui.components.FaceGlyphKind
import dev.flippad.ui.components.GripPaddleButton
import dev.flippad.ui.components.HoldTouchButton
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.OledBracketBox
import dev.flippad.ui.components.OledCavity
import dev.flippad.ui.components.QuickMenuButton
import dev.flippad.ui.components.SteamEmblemButton
import dev.flippad.ui.components.SteamTrackpad
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.components.flippadTick
import dev.flippad.ui.components.rememberAnodizedGrainBrush
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.RedHatMonoFamily
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private data class FaceButtonSpec(
    val mask: Int,
    val label: String,
    val glyph: FaceGlyphKind,
    val accent: Color,
)

private fun faceSpecs(style: GamepadGlyphStyle, switchSwapLogical: Boolean = false): List<FaceButtonSpec> = when (style) {
    GamepadGlyphStyle.XBOX -> listOf(
        FaceButtonSpec(GamepadButtons.Y, "Y", FaceGlyphKind.TEXT, FlipPadColors.GameXboxY),
        FaceButtonSpec(GamepadButtons.X, "X", FaceGlyphKind.TEXT, FlipPadColors.GameXboxX),
        FaceButtonSpec(GamepadButtons.B, "B", FaceGlyphKind.TEXT, FlipPadColors.GameXboxB),
        FaceButtonSpec(GamepadButtons.A, "A", FaceGlyphKind.TEXT, FlipPadColors.GameXboxA),
    )
    GamepadGlyphStyle.PLAYSTATION -> listOf(
        FaceButtonSpec(GamepadButtons.Y, "△", FaceGlyphKind.PS_TRIANGLE, FlipPadColors.GameXboxA),
        FaceButtonSpec(GamepadButtons.X, "□", FaceGlyphKind.PS_SQUARE, FlipPadColors.GamePsPink),
        FaceButtonSpec(GamepadButtons.B, "○", FaceGlyphKind.PS_CIRCLE, FlipPadColors.GameXboxB),
        FaceButtonSpec(GamepadButtons.A, "×", FaceGlyphKind.PS_CROSS, FlipPadColors.GameXboxX),
    )
    GamepadGlyphStyle.SWITCH -> if (switchSwapLogical) {
        listOf(
            FaceButtonSpec(GamepadButtons.X, "X", FaceGlyphKind.TEXT, FlipPadColors.StatusWarnCeramic),
            FaceButtonSpec(GamepadButtons.Y, "Y", FaceGlyphKind.TEXT, FlipPadColors.StatusWarnCeramic),
            FaceButtonSpec(GamepadButtons.A, "A", FaceGlyphKind.TEXT, FlipPadColors.AmberInkCeramic),
            FaceButtonSpec(GamepadButtons.B, "B", FaceGlyphKind.TEXT, FlipPadColors.AmberInkCeramic),
        )
    } else {
        listOf(
            FaceButtonSpec(GamepadButtons.Y, "X", FaceGlyphKind.TEXT, FlipPadColors.StatusWarnCeramic),
            FaceButtonSpec(GamepadButtons.X, "Y", FaceGlyphKind.TEXT, FlipPadColors.StatusWarnCeramic),
            FaceButtonSpec(GamepadButtons.B, "A", FaceGlyphKind.TEXT, FlipPadColors.AmberInkCeramic),
            FaceButtonSpec(GamepadButtons.A, "B", FaceGlyphKind.TEXT, FlipPadColors.AmberInkCeramic),
        )
    }
}

private data class GlyphLabels(
    val l1: String,
    val r1: String,
    val l2: String,
    val r2: String,
    val back: String,
    val start: String,
    val ls: String,
    val rs: String,
    val home: String,
)

private fun glyphLabelsFor(style: GamepadGlyphStyle): GlyphLabels = when (style) {
    GamepadGlyphStyle.XBOX -> GlyphLabels("LB", "RB", "LT", "RT", "VIEW", "MENU", "LS", "RS", "XBOX")
    GamepadGlyphStyle.PLAYSTATION -> GlyphLabels("L1", "R1", "L2", "R2", "CREATE", "OPTS", "L3", "R3", "PS")
    GamepadGlyphStyle.SWITCH -> GlyphLabels("L", "R", "ZL", "ZR", "−", "+", "L3", "R3", "HOME")
}

private fun presetShortLabel(preset: GamepadLayoutPreset, isLandscape: Boolean): String = when (preset) {
    GamepadLayoutPreset.STEAM -> "STEAM"
    GamepadLayoutPreset.STANDARD -> if (isLandscape) "STANDARD" else "STD"
    GamepadLayoutPreset.RACING -> if (isLandscape) "RACING" else "RACE"
    GamepadLayoutPreset.FPS -> "FPS"
    GamepadLayoutPreset.MINIMAL -> if (isLandscape) "MINIMAL" else "MIN"
    GamepadLayoutPreset.CUSTOM -> if (isLandscape) "CUSTOM" else "CUST"
}

private fun controlDisplayName(id: GamepadControlId): String = when (id) {
    GamepadControlId.DPAD -> "D-PAD"
    GamepadControlId.LEFT_STICK -> "L-STICK"
    GamepadControlId.RIGHT_STICK -> "R-STICK"
    GamepadControlId.LEFT_TRACKPAD -> "L-PAD"
    GamepadControlId.RIGHT_TRACKPAD -> "R-PAD"
    GamepadControlId.ABXY -> "ABXY"
    GamepadControlId.L1 -> "L1"
    GamepadControlId.L2 -> "L2"
    GamepadControlId.R1 -> "R1"
    GamepadControlId.R2 -> "R2"
    GamepadControlId.L4 -> "L4"
    GamepadControlId.L5 -> "L5"
    GamepadControlId.R4 -> "R4"
    GamepadControlId.R5 -> "R5"
    GamepadControlId.BACK -> "VIEW"
    GamepadControlId.HOME -> "STEAM"
    GamepadControlId.START -> "MENU"
    GamepadControlId.QUICK_MENU -> "QUICK •••"
}

private fun baseSizeDp(id: GamepadControlId, isLandscape: Boolean): Pair<Dp, Dp> {
    val (w, h) = GamepadLayoutPresets.nominalSizeDp(id, isLandscape)
    return w.dp to h.dp
}

private fun remapBadgeText(remap: ControlRemap): String? = when (remap.kind) {
    ControlRemapKind.DEFAULT -> null
    ControlRemapKind.GAMEPAD_BTN -> remap.value.take(4).uppercase(Locale.US)
    ControlRemapKind.KEY_COMBO -> remap.value
        .replace("{", "")
        .replace("}", "")
        .replace("SPACE", "SPC", ignoreCase = true)
        .replace("SHIFT", "SHF", ignoreCase = true)
        .replace("CTRL", "CTL", ignoreCase = true)
        .take(4)
        .uppercase(Locale.US)
    ControlRemapKind.MOUSE_BTN -> remap.value.take(4).uppercase(Locale.US)
}

private fun isValidCustomRemap(raw: String): Boolean {
    val v = raw.trim()
    if (v.isEmpty()) return true
    val wrapped = if (v.startsWith("{") && v.endsWith("}")) v else "{$v}"
    val steps = ActionSequenceParser.parse(wrapped)
    if (steps.isEmpty()) return false
    return steps.all { step ->
        step is MacroStep.KeyCombo || step is MacroStep.Consumer || step is MacroStep.MouseClick
    }
}

private val quickRemapOptions: List<Pair<String, ControlRemap>> = listOf(
    "DEF" to ControlRemap(ControlRemapKind.DEFAULT, ""),
    "SPC" to ControlRemap(ControlRemapKind.KEY_COMBO, "Space"),
    "SHF" to ControlRemap(ControlRemapKind.KEY_COMBO, "Shift"),
    "CTRL" to ControlRemap(ControlRemapKind.KEY_COMBO, "Ctrl"),
    "E" to ControlRemap(ControlRemapKind.KEY_COMBO, "E"),
    "R" to ControlRemap(ControlRemapKind.KEY_COMBO, "R"),
    "Q" to ControlRemap(ControlRemapKind.KEY_COMBO, "Q"),
    "F" to ControlRemap(ControlRemapKind.KEY_COMBO, "F"),
    "TAB" to ControlRemap(ControlRemapKind.KEY_COMBO, "Tab"),
    "ESC" to ControlRemap(ControlRemapKind.KEY_COMBO, "Esc"),
    "F5" to ControlRemap(ControlRemapKind.KEY_COMBO, "F5"),
    "LMB" to ControlRemap(ControlRemapKind.MOUSE_BTN, "LMB"),
    "RMB" to ControlRemap(ControlRemapKind.MOUSE_BTN, "RMB"),
    "MMB" to ControlRemap(ControlRemapKind.MOUSE_BTN, "MMB"),
    "BTN A" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "A"),
    "BTN B" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "B"),
    "BTN X" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "X"),
    "BTN Y" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "Y"),
    "LB/L1" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "LB"),
    "RB/R1" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "RB"),
    "LT/L2" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "LT"),
    "RT/R2" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "RT"),
    "LS/L3" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "LS"),
    "RS/R3" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "RS"),
    "VIEW" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "BACK"),
    "MENU" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "START"),
    "HOME" to ControlRemap(ControlRemapKind.GAMEPAD_BTN, "HOME"),
)

@Composable
fun GamepadScreen(
    activeLayout: GamepadLayoutConfig,
    customLayouts: List<GamepadLayoutConfig>,
    glyphStyle: GamepadGlyphStyle,
    layoutPreset: GamepadLayoutPreset,
    editMode: Boolean,
    selectedControlId: GamepadControlId?,
    landscapeLocked: Boolean,
    gyroEnabled: Boolean,
    gyroAvailable: Boolean,
    steeringAngle: Float = 0f,
    steeringAngleFlow: StateFlow<Float>? = null,
    steeringAngleDegFlow: StateFlow<Float>? = null,
    pointerSensitivity: Float,
    scrollSensitivity: Float,
    hapticsEnabled: Boolean,
    onGamepadState: (GamepadState) -> Unit,
    onControlPress: (GamepadControlConfig, Boolean) -> Unit,
    onTrackpadMouseDelta: (dx: Int, dy: Int, wheel: Int, pan: Int) -> Unit,
    onTrackpadTapClick: (buttonMask: Int) -> Unit,
    onChangeGlyph: (GamepadGlyphStyle) -> Unit,
    onChangePreset: (GamepadLayoutPreset) -> Unit,
    onLoadCustomLayout: (GamepadLayoutConfig) -> Unit,
    onDeleteCustomLayout: (String) -> Unit,
    onToggleLandscapeLock: () -> Unit,
    onToggleGyro: () -> Unit,
    onRecenterGyro: () -> Unit,
    onToggleEditMode: () -> Unit,
    onSelectControl: (GamepadControlId?) -> Unit,
    onUpdateControl: (GamepadControlConfig) -> Unit,
    onToggleSnapToGrid: () -> Unit,
    onMirrorLayout: () -> Unit,
    onSaveCustomLayout: (String) -> Unit,
    onResetLayout: () -> Unit,
    modifier: Modifier = Modifier,
    gamepadGyroMode: GamepadGyroMode = GamepadGyroMode.AIR_MOUSE,
    gyroActivationMode: GyroActivationMode = GyroActivationMode.TOGGLE,
    currentSteeringProvider: () -> Float = { steeringAngle },
    onCycleGyroMode: () -> Unit = {},
    steeringAngleDeg: Float = 0f,
    switchSwapFaceButtons: Boolean = false,
    sensorHealth: MotionEngine.SensorHealth = MotionEngine.SensorHealth.OK,
    sensorKind: MotionEngine.SensorKind = MotionEngine.SensorKind.GYROSCOPE,
    btGamepadUnsupported: Boolean = false,
    racingPresetLabel: String = "gt racing",
    tiltMaxAngleDeg: Float = 42f,
) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val grainBrush = rememberAnodizedGrainBrush()

    // Plain mutable holder (non-Compose state) so 60Hz stick updates cause ZERO recompositions
    val live = remember {
        object {
            var lx: Float = 0f
            var ly: Float = 0f
            var rx: Float = 0f
            var ry: Float = 0f
            var lt: Float = 0f
            var rt: Float = 0f
            var dpadX: Int = 0
            var dpadY: Int = 0
            var buttons: Int = 0
            val dpadSources = HashMap<GamepadControlId, Pair<Int, Int>>(4)
            val leftStickSources = HashMap<GamepadControlId, Pair<Float, Float>>(4)
            val rightStickSources = HashMap<GamepadControlId, Pair<Float, Float>>(4)
            fun recomputeDpad() {
                var sx = 0
                var sy = 0
                for ((dx, dy) in dpadSources.values) {
                    if (dx != 0) sx = dx
                    if (dy != 0) sy = dy
                }
                dpadX = sx
                dpadY = sy
            }
            fun recomputeLeftStick() {
                var bestX = 0f
                var bestY = 0f
                var bestMag = 0f
                for ((x, y) in leftStickSources.values) {
                    val m = hypot(x, y)
                    if (m >= bestMag) {
                        bestMag = m
                        bestX = x
                        bestY = y
                    }
                }
                lx = bestX
                ly = bestY
            }
            fun recomputeRightStick() {
                var bestX = 0f
                var bestY = 0f
                var bestMag = 0f
                for ((x, y) in rightStickSources.values) {
                    val m = hypot(x, y)
                    if (m >= bestMag) {
                        bestMag = m
                        bestX = x
                        bestY = y
                    }
                }
                rx = bestX
                ry = bestY
            }
            fun reset() {
                lx = 0f; ly = 0f; rx = 0f; ry = 0f; lt = 0f; rt = 0f; dpadX = 0; dpadY = 0; buttons = 0
                dpadSources.clear()
                leftStickSources.clear()
                rightStickSources.clear()
            }
        }
    }

    var showPresetMenu by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var pendingDeleteLayout by remember { mutableStateOf<GamepadLayoutConfig?>(null) }
    var saveName by remember { mutableStateOf("") }
    var showCustomRemapDialog by remember { mutableStateOf(false) }
    var customRemapText by remember { mutableStateOf("") }
    val editUndoStack = remember { mutableStateListOf<GamepadLayoutConfig>() }
    var editEntrySnapshot by remember { mutableStateOf<GamepadLayoutConfig?>(null) }
    var inspectorCollapsed by remember { mutableStateOf(false) }

    val latestSteeringProvider by rememberUpdatedState(currentSteeringProvider)
    val latestOnGamepadState by rememberUpdatedState(onGamepadState)
    val latestOnControlPress by rememberUpdatedState(onControlPress)
    val latestOnTrackpadDelta by rememberUpdatedState(onTrackpadMouseDelta)
    val latestOnTrackpadClick by rememberUpdatedState(onTrackpadTapClick)
    val latestEditMode by rememberUpdatedState(editMode)
    val latestActiveLayout by rememberUpdatedState(activeLayout)
    val latestGyroEnabled by rememberUpdatedState(gyroEnabled)
    val latestGamepadGyroMode by rememberUpdatedState(gamepadGyroMode)
    val latestGyroActivationMode by rememberUpdatedState(gyroActivationMode)

    fun pushEditUndo() {
        val snapCfg = latestActiveLayout
        if (editUndoStack.size >= 25) editUndoStack.removeAt(0)
        editUndoStack.add(snapCfg)
    }

    fun applyLayoutSnapshot(snapshot: GamepadLayoutConfig) {
        snapshot.controls.forEach { onUpdateControl(it) }
        if (snapshot.snapToGrid != latestActiveLayout.snapToGrid) {
            onToggleSnapToGrid()
        }
    }

    fun isTiltGateOpen(): Boolean = when (latestGyroActivationMode) {
        GyroActivationMode.TOGGLE -> true
        GyroActivationMode.HOLD_L2 -> live.lt > 0.20f || (live.buttons and GamepadButtons.LT_BTN) != 0
        GyroActivationMode.HOLD_R2 -> live.rt > 0.20f || (live.buttons and GamepadButtons.RT_BTN) != 0
        GyroActivationMode.HOLD_L2_OR_R2 ->
            live.lt > 0.20f || (live.buttons and GamepadButtons.LT_BTN) != 0 ||
                live.rt > 0.20f || (live.buttons and GamepadButtons.RT_BTN) != 0
    }

    fun push() {
        if (latestEditMode) return
        val effectiveLx = if (latestGyroEnabled && latestGamepadGyroMode == GamepadGyroMode.TILT_STEER) {
            if (isTiltGateOpen()) latestSteeringProvider().coerceIn(-1f, 1f) else 0f
        } else {
            live.lx
        }
        latestOnGamepadState(
            GamepadState(
                lx = effectiveLx,
                ly = live.ly,
                rx = live.rx,
                ry = live.ry,
                lt = live.lt,
                rt = live.rt,
                dpadX = live.dpadX,
                dpadY = live.dpadY,
                buttons = live.buttons,
            ),
        )
    }

    fun setBtn(mask: Int, down: Boolean) {
        if (latestEditMode) return
        live.buttons = if (down) live.buttons or mask else live.buttons and mask.inv()
        push()
    }

    // Sync gamepad state when leaving tilt-steering mode; live 250Hz steering streams directly from
    // MotionEngine.setSteeringListener off the Main UI thread (bypassing Compose VSync!).
    LaunchedEffect(gyroEnabled, gamepadGyroMode, editMode) {
        if (editMode) return@LaunchedEffect
        if (!gyroEnabled || gamepadGyroMode != GamepadGyroMode.TILT_STEER) {
            push()
        }
    }

    LaunchedEffect(editMode) {
        if (editMode) {
            editEntrySnapshot = latestActiveLayout
            editUndoStack.clear()
            inspectorCollapsed = false
            live.reset()
            latestOnGamepadState(GamepadState.NEUTRAL)
        } else {
            editEntrySnapshot = null
            editUndoStack.clear()
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                live.reset()
                latestOnGamepadState(GamepadState.NEUTRAL)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            live.reset()
            latestOnGamepadState(GamepadState.NEUTRAL)
        }
    }

    val faces = remember(glyphStyle, switchSwapFaceButtons) { faceSpecs(glyphStyle, switchSwapFaceButtons) }
    val glyphLabels = remember(glyphStyle) { glyphLabelsFor(glyphStyle) }
    val selectedCfg = activeLayout.controls.firstOrNull { it.id == selectedControlId }
    val orientationCustomLayouts = remember(customLayouts, isLandscape) {
        customLayouts.filter { it.isLandscape == isLandscape }
    }
    val refW = if (isLandscape) GamepadLayoutPresets.LANDSCAPE_REF_WIDTH_DP else GamepadLayoutPresets.PORTRAIT_REF_WIDTH_DP
    val refH = if (isLandscape) GamepadLayoutPresets.LANDSCAPE_REF_HEIGHT_DP else GamepadLayoutPresets.PORTRAIT_REF_HEIGHT_DP

    Column(modifier = modifier.fillMaxSize()) {
        // Top Ceramic Toolbar Module
        CeramicPanel(
            cornerRadius = 10.dp,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = if (isLandscape) 4.dp else 6.dp),
        ) {
            if (editMode) {
                val editH = if (isLandscape) 36.dp else 44.dp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TactileButton(
                        label = "GRID",
                        icon = Icons.Rounded.GridOn,
                        active = activeLayout.snapToGrid,
                        ledColor = if (activeLayout.snapToGrid) FlipPadColors.LedAmberCore else null,
                        onClick = {
                            pushEditUndo()
                            onToggleSnapToGrid()
                        },
                        hapticsEnabled = hapticsEnabled,
                        height = editH,
                        fontSize = 10.5.sp,
                    )
                    TactileButton(
                        label = "L↔R",
                        icon = Icons.Rounded.Flip,
                        onClick = {
                            pushEditUndo()
                            onMirrorLayout()
                        },
                        hapticsEnabled = hapticsEnabled,
                        height = editH,
                        fontSize = 10.5.sp,
                    )
                    TactileButton(
                        label = "UNDO",
                        enabled = editUndoStack.isNotEmpty(),
                        onClick = {
                            val prev = editUndoStack.removeLastOrNull() ?: return@TactileButton
                            applyLayoutSnapshot(prev)
                        },
                        hapticsEnabled = hapticsEnabled,
                        height = editH,
                        fontSize = 10.5.sp,
                    )
                    TactileButton(
                        label = "SAVE",
                        icon = Icons.Rounded.BookmarkAdd,
                        onClick = {
                            saveName = if (layoutPreset == GamepadLayoutPreset.CUSTOM) activeLayout.name else "My Steam Pad"
                            showSaveDialog = true
                        },
                        hapticsEnabled = hapticsEnabled,
                        height = editH,
                        fontSize = 10.5.sp,
                    )
                    TactileButton(
                        label = "RST",
                        icon = Icons.Rounded.RestartAlt,
                        iconTint = FlipPadColors.StatusErrCeramic,
                        onClick = { showResetConfirm = true },
                        hapticsEnabled = hapticsEnabled,
                        height = editH,
                        fontSize = 10.5.sp,
                    )
                    TactileButton(
                        label = "CANCEL",
                        onClick = {
                            editEntrySnapshot?.let { applyLayoutSnapshot(it) }
                            onToggleEditMode()
                        },
                        hapticsEnabled = hapticsEnabled,
                        height = editH,
                        fontSize = 10.5.sp,
                    )
                    TactileButton(
                        label = "DONE",
                        icon = Icons.Rounded.Check,
                        enamelFill = true,
                        onClick = onToggleEditMode,
                        hapticsEnabled = hapticsEnabled,
                        height = editH,
                        fontSize = 10.5.sp,
                    )
                }
            } else {
                val ctrlHeight = if (isLandscape) 36.dp else 44.dp
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1.1f)) {
                        TactileButton(
                            label = if (layoutPreset == GamepadLayoutPreset.CUSTOM) {
                                activeLayout.name.take(7).uppercase(Locale.US)
                            } else {
                                presetShortLabel(layoutPreset, isLandscape)
                            },
                            active = layoutPreset == GamepadLayoutPreset.RACING,
                            onClick = { showPresetMenu = true },
                            hapticsEnabled = hapticsEnabled,
                            height = ctrlHeight,
                            fontSize = 10.5.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DropdownMenu(
                            expanded = showPresetMenu,
                            onDismissRequest = { showPresetMenu = false },
                            containerColor = FlipPadColors.Ceramic,
                        ) {
                            listOf(
                                GamepadLayoutPreset.STEAM,
                                GamepadLayoutPreset.STANDARD,
                                GamepadLayoutPreset.RACING,
                                GamepadLayoutPreset.FPS,
                                GamepadLayoutPreset.MINIMAL,
                            ).forEach { preset ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (preset == GamepadLayoutPreset.STEAM) "STEAM PAD (DECK)" else preset.label.uppercase(Locale.US),
                                            fontFamily = HankenGroteskFamily,
                                            fontWeight = if (preset == layoutPreset) FontWeight.Bold else FontWeight.Medium,
                                            color = if (preset == layoutPreset) FlipPadColors.AmberInkCeramic else FlipPadColors.InkPrimary,
                                            fontSize = 12.sp,
                                        )
                                    },
                                    onClick = {
                                        showPresetMenu = false
                                        onChangePreset(preset)
                                    },
                                )
                            }
                            if (orientationCustomLayouts.isNotEmpty()) {
                                orientationCustomLayouts.forEach { custom ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    text = custom.name,
                                                    fontFamily = HankenGroteskFamily,
                                                    color = FlipPadColors.InkPrimary,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                IconButton(
                                                    onClick = {
                                                        showPresetMenu = false
                                                        pendingDeleteLayout = custom
                                                    },
                                                    modifier = Modifier.size(48.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Delete,
                                                        contentDescription = "Delete layout ${custom.name}",
                                                        tint = FlipPadColors.StatusErrCeramic,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            }
                                        },
                                        onClick = {
                                            showPresetMenu = false
                                            onLoadCustomLayout(custom)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    TactileButton(
                        label = when (glyphStyle) {
                            GamepadGlyphStyle.XBOX -> "XBOX"
                            GamepadGlyphStyle.PLAYSTATION -> "PS5"
                            GamepadGlyphStyle.SWITCH -> "NSW"
                        },
                        onClick = {
                            val entries = GamepadGlyphStyle.entries
                            onChangeGlyph(entries[(glyphStyle.ordinal + 1) % entries.size])
                        },
                        hapticsEnabled = hapticsEnabled,
                        height = ctrlHeight,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(0.78f),
                    )
                    val isTiltMode = gamepadGyroMode == GamepadGyroMode.TILT_STEER
                    val isRightStickMode = gamepadGyroMode == GamepadGyroMode.RIGHT_STICK
                    val isGyroOff = gamepadGyroMode == GamepadGyroMode.OFF
                    TactileButton(
                        label = when {
                            isGyroOff -> "G:OFF"
                            !gyroAvailable && isTiltMode -> "NO TLT"
                            !gyroAvailable -> "NO GYR"
                            gyroEnabled && sensorHealth == MotionEngine.SensorHealth.CALIBRATING -> "CAL…"
                            gyroEnabled && sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED -> "ERR"
                            gyroEnabled && sensorHealth == MotionEngine.SensorHealth.NO_DATA -> "STALL"
                            gyroEnabled && sensorHealth == MotionEngine.SensorHealth.UNRELIABLE -> "UNREL"
                            gyroEnabled && isTiltMode -> "TILT"
                            gyroEnabled && isRightStickMode -> "RS"
                            gyroEnabled -> "GYRO"
                            isTiltMode -> "TILT"
                            isRightStickMode -> "RS"
                            else -> "GYRO"
                        },
                        active = gyroEnabled,
                        enabled = isGyroOff || gyroAvailable,
                        ledColor = when {
                            isGyroOff -> null
                            !gyroAvailable -> FlipPadColors.StatusErrCeramic
                            gyroEnabled && (
                                sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                                    sensorHealth == MotionEngine.SensorHealth.NO_DATA
                                ) -> FlipPadColors.StatusErrOled
                            gyroEnabled && (
                                sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                                    sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                                ) -> FlipPadColors.StatusWarnOled
                            gyroEnabled -> FlipPadColors.LedAmberCore
                            else -> FlipPadColors.LedOff
                        },
                        onClick = if (isGyroOff) onCycleGyroMode else onToggleGyro,
                        hapticsEnabled = hapticsEnabled,
                        height = ctrlHeight,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(0.85f),
                    )
                    if (gyroEnabled) {
                        TactileButton(
                            label = "",
                            icon = Icons.Rounded.MyLocation,
                            iconTint = FlipPadColors.AmberInkCeramic,
                            onClick = onRecenterGyro,
                            hapticsEnabled = hapticsEnabled,
                            height = ctrlHeight,
                            contentDescriptionOverride = "Recenter steering or gyro",
                            modifier = Modifier.width(42.dp),
                        )
                    }
                    TactileButton(
                        label = "EDIT",
                        icon = if (isLandscape || gyroEnabled) null else Icons.Rounded.Tune,
                        onClick = onToggleEditMode,
                        hapticsEnabled = hapticsEnabled,
                        height = ctrlHeight,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(0.82f),
                    )
                    TactileButton(
                        label = "",
                        icon = if (landscapeLocked) Icons.Rounded.ScreenLockRotation else Icons.Rounded.ScreenRotation,
                        active = landscapeLocked,
                        onClick = onToggleLandscapeLock,
                        hapticsEnabled = hapticsEnabled,
                        height = ctrlHeight,
                        contentDescriptionOverride = if (landscapeLocked) "Unlock orientation" else "Lock landscape orientation",
                        modifier = Modifier.width(42.dp),
                    )
                }
            }
        }

        if (!editMode) {
            val isTiltMode = gamepadGyroMode == GamepadGyroMode.TILT_STEER
            val motionHint: Pair<String, Color>? = when {
                btGamepadUnsupported ->
                    "BT KB+MOUSE profile: switch to COMBO ALL in Link for gamepad" to FlipPadColors.StatusWarnCeramic
                gamepadGyroMode == GamepadGyroMode.OFF -> null
                !gyroAvailable && isTiltMode ->
                    "Tilt unavailable — no motion sensor detected" to FlipPadColors.StatusErrCeramic
                !gyroAvailable && sensorKind == MotionEngine.SensorKind.ACCELEROMETER ->
                    "Gyro unavailable — tilt-only sensor (use touchpad)" to FlipPadColors.StatusWarnCeramic
                !gyroAvailable ->
                    "Gyro unavailable — no gyro sensor" to FlipPadColors.StatusErrCeramic
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.CALIBRATING ->
                    "Calibrating — hold still…" to FlipPadColors.StatusWarnCeramic
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.NO_DATA ->
                    "Sensor stalled — no data received" to FlipPadColors.StatusErrCeramic
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ->
                    "Sensor registration failed" to FlipPadColors.StatusErrCeramic
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.UNRELIABLE ->
                    "Sensor unreliable — move phone in figure-8" to FlipPadColors.StatusWarnCeramic
                gyroEnabled && gyroActivationMode != GyroActivationMode.TOGGLE ->
                    "${gamepadGyroMode.label}  •  ${gyroActivationMode.label}" to FlipPadColors.StatusCyanCeramic
                else -> null
            }
            if (motionHint != null) {
                ChannelSpacer(4.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(FlipPadColors.Ceramic)
                        .border(1.dp, motionHint.second.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = motionHint.first,
                        color = motionHint.second,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Flagship meris lvx Recessed OLED Racing Wheel Instrument Cluster (portrait docked; landscape overlaid in canvas HUD!)
        if (!isLandscape && gamepadGyroMode == GamepadGyroMode.TILT_STEER && gyroEnabled && !editMode) {
            ChannelSpacer(5.dp)
            SteeringGaugeBar(
                angle = steeringAngle,
                angleDeg = steeringAngleDeg,
                angleFlow = steeringAngleFlow,
                angleDegFlow = steeringAngleDegFlow,
                presetTitle = racingPresetLabel,
                maxAngleDeg = tiltMaxAngleDeg,
                isCompact = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ChannelSpacer(5.dp)

        // Anodized Aluminum / Matte Ceramic Freeform Controller Canvas
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (editMode) FlipPadColors.CeramicLo else FlipPadColors.ChassisMid)
                .drawBehind {
                    if (!editMode) drawRect(brush = grainBrush)
                }
                .border(
                    width = 1.dp,
                    color = if (editMode) FlipPadColors.AmberInkCeramic else FlipPadColors.ChassisChannel.copy(alpha = 0.25f),
                    shape = RoundedCornerShape(12.dp),
                )
                .pointerInput(editMode) {
                    if (editMode) {
                        detectTapGestures { onSelectControl(null) }
                    }
                },
        ) {
            val canvasW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val canvasH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val canvasWDp = with(density) { canvasW.toDp().value }
            val canvasHDp = with(density) { canvasH.toDp().value }
            val autoFitScale = minOf(canvasWDp / refW, canvasHDp / refH, 1f).coerceIn(0.45f, 1f)

            if (editMode) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = activeLayout.gridSize.coerceIn(0.025f, 0.2f)
                    val dotColor = if (activeLayout.snapToGrid) {
                        FlipPadColors.InkMuted.copy(alpha = 0.45f)
                    } else {
                        FlipPadColors.HairlineRule
                    }
                    var gx = step
                    while (gx < 1f) {
                        var gy = step
                        while (gy < 1f) {
                            drawCircle(dotColor, radius = 1.5.dp.toPx(), center = Offset(gx * size.width, gy * size.height))
                            gy += step
                        }
                        gx += step
                    }
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    drawLine(
                        FlipPadColors.AmberInkCeramic.copy(alpha = 0.35f),
                        Offset(size.width / 2f, 0f),
                        Offset(size.width / 2f, size.height),
                        1.dp.toPx(),
                        pathEffect = dash,
                    )
                    drawLine(
                        FlipPadColors.AmberInkCeramic.copy(alpha = 0.35f),
                        Offset(0f, size.height / 2f),
                        Offset(size.width, size.height / 2f),
                        1.dp.toPx(),
                        pathEffect = dash,
                    )
                }
            }

            activeLayout.controls.forEach { cfg ->
                if (!editMode && !cfg.visible) return@forEach

                val (baseW, baseH) = baseSizeDp(cfg.id, isLandscape)
                val renderScale = cfg.scale * autoFitScale
                val scaledW = baseW * renderScale
                val scaledH = baseH * renderScale
                val wPx = with(density) { scaledW.toPx() }
                val hPx = with(density) { scaledH.toPx() }
                val minCx = (wPx / 2f / canvasW).coerceAtMost(0.5f)
                val maxCx = (1f - minCx).coerceAtLeast(0.5f)
                val minCy = (hPx / 2f / canvasH).coerceAtMost(0.5f)
                val maxCy = (1f - minCy).coerceAtLeast(0.5f)
                val offsetX = (cfg.x.coerceIn(minCx, maxCx) * canvasW - wPx / 2f).roundToInt()
                val offsetY = (cfg.y.coerceIn(minCy, maxCy) * canvasH - hPx / 2f).roundToInt()
                val effectiveAlpha = if (editMode && !cfg.visible) {
                    0.28f
                } else {
                    (cfg.opacity * activeLayout.globalOpacity).coerceIn(0.2f, 1f)
                }
                val isSelected = editMode && cfg.id == selectedControlId

                val latestCfg by rememberUpdatedState(cfg)
                val latestCanvasW by rememberUpdatedState(canvasW)
                val latestCanvasH by rememberUpdatedState(canvasH)
                val latestWPx by rememberUpdatedState(wPx)
                val latestHPx by rememberUpdatedState(hPx)
                val latestSnap by rememberUpdatedState(activeLayout.snapToGrid)
                val latestGrid by rememberUpdatedState(activeLayout.gridSize)

                var dragX by remember(cfg.id) { mutableFloatStateOf(cfg.x) }
                var dragY by remember(cfg.id) { mutableFloatStateOf(cfg.y) }

                Box(
                    modifier = Modifier
                        .offset { IntOffset(offsetX, offsetY) }
                        .size(scaledW, scaledH)
                        .alpha(effectiveAlpha),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = if (editMode) {
                            Modifier.fillMaxSize().clearAndSetSemantics {}
                        } else {
                            Modifier.fillMaxSize()
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        RenderGamepadControl(
                            cfg = cfg,
                            renderScale = renderScale,
                            faces = faces,
                            glyphLabels = glyphLabels,
                            isLandscape = isLandscape,
                            layoutPreset = layoutPreset,
                            gamepadGyroMode = gamepadGyroMode,
                            gyroEnabled = gyroEnabled,
                            steeringAngle = steeringAngle,
                            steeringAngleFlow = steeringAngleFlow,
                            pointerSensitivity = pointerSensitivity,
                            scrollSensitivity = scrollSensitivity,
                            hapticsEnabled = hapticsEnabled,
                            onStickLeft = { x, y ->
                                if (!latestEditMode) {
                                    live.leftStickSources[cfg.id] = x to y
                                    live.recomputeLeftStick()
                                    push()
                                }
                            },
                            onStickRight = { x, y ->
                                if (!latestEditMode) {
                                    live.rightStickSources[cfg.id] = x to y
                                    live.recomputeRightStick()
                                    push()
                                }
                            },
                            onDpad = { dx, dy ->
                                if (!latestEditMode) {
                                    if (dx == 0 && dy == 0) {
                                        live.dpadSources.remove(cfg.id)
                                    } else {
                                        live.dpadSources[cfg.id] = dx to dy
                                    }
                                    live.recomputeDpad()
                                    push()
                                }
                            },
                            onButton = ::setBtn,
                            onControlPress = { c, down ->
                                if (!latestEditMode) latestOnControlPress(c, down)
                            },
                            onTriggerLeft = {
                                if (!latestEditMode) {
                                    live.lt = it
                                    live.buttons = if (it > 0.20f) live.buttons or GamepadButtons.LT_BTN else live.buttons and GamepadButtons.LT_BTN.inv()
                                    push()
                                }
                            },
                            onTriggerRight = {
                                if (!latestEditMode) {
                                    live.rt = it
                                    live.buttons = if (it > 0.20f) live.buttons or GamepadButtons.RT_BTN else live.buttons and GamepadButtons.RT_BTN.inv()
                                    push()
                                }
                            },
                            onTrackpadMouseDelta = { dx, dy, w, p ->
                                if (!latestEditMode) latestOnTrackpadDelta(dx, dy, w, p)
                            },
                            onTrackpadTapClick = { mask ->
                                if (!latestEditMode) latestOnTrackpadClick(mask)
                            },
                            onQuickMenu = {
                                if (!latestEditMode) onToggleEditMode()
                            },
                        )
                    }

                    if (editMode) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "Edit ${controlDisplayName(cfg.id)}"
                                    onClick(label = "Select ${controlDisplayName(cfg.id)}") {
                                        onSelectControl(latestCfg.id)
                                        true
                                    }
                                }
                                .pointerInput(cfg.id) {
                                    detectTapGestures { onSelectControl(latestCfg.id) }
                                }
                                .pointerInput(cfg.id) {
                                    detectDragGestures(
                                        onDragStart = {
                                            pushEditUndo()
                                            dragX = latestCfg.x
                                            dragY = latestCfg.y
                                            onSelectControl(latestCfg.id)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            val hW = (latestWPx / 2f / latestCanvasW).coerceAtMost(0.5f)
                                            val hH = (latestHPx / 2f / latestCanvasH).coerceAtMost(0.5f)
                                            dragX = (dragX + dragAmount.x / latestCanvasW).coerceIn(hW, (1f - hW).coerceAtLeast(0.5f))
                                            dragY = (dragY + dragAmount.y / latestCanvasH).coerceIn(hH, (1f - hH).coerceAtLeast(0.5f))
                                            val snappedX = if (latestSnap) snap(dragX, latestGrid) else dragX
                                            val snappedY = if (latestSnap) snap(dragY, latestGrid) else dragY
                                            onUpdateControl(
                                                latestCfg.copy(
                                                    x = snappedX.coerceIn(hW, (1f - hW).coerceAtLeast(0.5f)),
                                                    y = snappedY.coerceIn(hH, (1f - hH).coerceAtLeast(0.5f)),
                                                ),
                                            )
                                        },
                                    )
                                },
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val strokeColor = if (isSelected) FlipPadColors.AmberInkCeramic else FlipPadColors.InkMuted.copy(alpha = 0.55f)
                                val dash = if (isSelected) null else PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
                                drawRect(
                                    color = strokeColor,
                                    style = Stroke(width = if (isSelected) 2.dp.toPx() else 1.dp.toPx(), pathEffect = dash),
                                )
                                if (isSelected) {
                                    val c = 5.dp.toPx()
                                    drawRect(FlipPadColors.AmberInkCeramic, Offset(0f, 0f), Size(c, c))
                                    drawRect(FlipPadColors.AmberInkCeramic, Offset(size.width - c, 0f), Size(c, c))
                                    drawRect(FlipPadColors.AmberInkCeramic, Offset(0f, size.height - c), Size(c, c))
                                    drawRect(FlipPadColors.AmberInkCeramic, Offset(size.width - c, size.height - c), Size(c, c))
                                }
                            }
                        }
                    }
                }
            }

            if (isLandscape && gamepadGyroMode == GamepadGyroMode.TILT_STEER && gyroEnabled && !editMode) {
                SteeringGaugeBar(
                    angle = steeringAngle,
                    angleDeg = steeringAngleDeg,
                    angleFlow = steeringAngleFlow,
                    angleDegFlow = steeringAngleDegFlow,
                    presetTitle = racingPresetLabel,
                    maxAngleDeg = tiltMaxAngleDeg,
                    isCompact = true,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .width(240.dp)
                        .alpha(0.92f),
                )
            }

            if (editMode && selectedCfg == null) {
                MicroBadge(
                    text = "TAP OR DRAG ANY CONTROL",
                    textColor = FlipPadColors.InkPrimary,
                    backgroundColor = FlipPadColors.Ceramic,
                    borderColor = FlipPadColors.AmberInkCeramic,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp),
                )
            }

            if (isLandscape && editMode && selectedCfg != null) {
                ControlInspectorBar(
                    cfg = selectedCfg,
                    canvasW = canvasW,
                    canvasH = canvasH,
                    isLandscape = true,
                    collapsed = inspectorCollapsed,
                    onToggleCollapsed = { inspectorCollapsed = !inspectorCollapsed },
                    onBeforeEdit = ::pushEditUndo,
                    onUpdate = onUpdateControl,
                    onOpenCustomRemap = {
                        customRemapText = selectedCfg.remap.value
                        showCustomRemapDialog = true
                    },
                    hapticsEnabled = hapticsEnabled,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(6.dp),
                )
            }
        }

        if (!isLandscape && editMode && selectedCfg != null) {
            ChannelSpacer(5.dp)
            ControlInspectorBar(
                cfg = selectedCfg,
                canvasW = with(density) { 360.dp.toPx() },
                canvasH = with(density) { 520.dp.toPx() },
                isLandscape = false,
                collapsed = inspectorCollapsed,
                onToggleCollapsed = { inspectorCollapsed = !inspectorCollapsed },
                onBeforeEdit = ::pushEditUndo,
                onUpdate = onUpdateControl,
                onOpenCustomRemap = {
                    customRemapText = selectedCfg.remap.value
                    showCustomRemapDialog = true
                },
                hapticsEnabled = hapticsEnabled,
            )
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Reset ${layoutPreset.label} Layout?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Text(
                    "All custom positions, scales, visibility, and remaps for this layout will be restored to defaults.",
                    fontFamily = HankenGroteskFamily,
                    fontSize = 12.5.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pushEditUndo()
                        onResetLayout()
                        showResetConfirm = false
                    },
                ) {
                    Text("RESET", color = FlipPadColors.StatusErrCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    pendingDeleteLayout?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteLayout = null },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Delete '${target.name}'?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Text("This permanently removes the saved custom layout.", fontFamily = HankenGroteskFamily, fontSize = 12.5.sp)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteCustomLayout(target.id)
                        if (layoutPreset == GamepadLayoutPreset.CUSTOM && activeLayout.id == target.id) {
                            onChangePreset(GamepadLayoutPreset.STEAM)
                        }
                        pendingDeleteLayout = null
                    },
                ) {
                    Text("DELETE", color = FlipPadColors.StatusErrCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteLayout = null }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            title = {
                Text("Save Custom Layout", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                OutlinedTextField(
                    value = saveName,
                    onValueChange = { saveName = it },
                    label = { Text("Layout Name", fontFamily = HankenGroteskFamily, fontSize = 11.5.sp) },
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
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = saveName.trim().ifEmpty { "Custom Layout" }
                        onSaveCustomLayout(trimmed)
                        showSaveDialog = false
                    },
                ) {
                    Text("SAVE", color = FlipPadColors.AmberInkCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    if (showCustomRemapDialog && selectedCfg != null) {
        val isRemapValid = isValidCustomRemap(customRemapText)
        AlertDialog(
            onDismissRequest = { showCustomRemapDialog = false },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            title = {
                Text(
                    text = "Custom Remap • ${controlDisplayName(selectedCfg.id)}",
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = customRemapText,
                        onValueChange = { customRemapText = it },
                        placeholder = { Text("e.g. Ctrl+C, Space, F5, Shift+Tab", fontFamily = RedHatMonoFamily, fontSize = 11.sp) },
                        singleLine = true,
                        isError = !isRemapValid,
                        textStyle = TextStyle(fontFamily = RedHatMonoFamily, fontSize = 12.5.sp, color = FlipPadColors.InkPrimary),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = FlipPadColors.InkPrimary,
                            unfocusedBorderColor = FlipPadColors.HairlineRule,
                            focusedContainerColor = FlipPadColors.CeramicLo,
                            unfocusedContainerColor = FlipPadColors.CeramicLo,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!isRemapValid) {
                        Text(
                            text = "Invalid key/combo syntax — use names like Space, Ctrl+C, F5, LMB",
                            color = FlipPadColors.StatusErrCeramic,
                            fontFamily = HankenGroteskFamily,
                            fontSize = 11.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = isRemapValid,
                    onClick = {
                        val v = customRemapText.trim()
                        val remap = if (v.isEmpty()) {
                            ControlRemap(ControlRemapKind.DEFAULT, "")
                        } else {
                            ControlRemap(ControlRemapKind.KEY_COMBO, v)
                        }
                        pushEditUndo()
                        onUpdateControl(selectedCfg.copy(remap = remap))
                        showCustomRemapDialog = false
                    },
                ) {
                    Text(
                        "APPLY",
                        color = if (isRemapValid) FlipPadColors.AmberInkCeramic else FlipPadColors.InkMuted,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomRemapDialog = false }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }
}

private fun snap(value: Float, grid: Float): Float {
    val g = grid.coerceIn(0.025f, 0.2f)
    return (value / g).roundToInt() * g
}

@Composable
private fun RenderGamepadControl(
    cfg: GamepadControlConfig,
    renderScale: Float,
    faces: List<FaceButtonSpec>,
    glyphLabels: GlyphLabels,
    isLandscape: Boolean,
    layoutPreset: GamepadLayoutPreset,
    gamepadGyroMode: GamepadGyroMode,
    gyroEnabled: Boolean,
    steeringAngle: Float,
    pointerSensitivity: Float,
    scrollSensitivity: Float,
    hapticsEnabled: Boolean,
    onStickLeft: (Float, Float) -> Unit,
    onStickRight: (Float, Float) -> Unit,
    onDpad: (Int, Int) -> Unit,
    onButton: (Int, Boolean) -> Unit,
    onControlPress: (GamepadControlConfig, Boolean) -> Unit,
    onTriggerLeft: (Float) -> Unit,
    onTriggerRight: (Float) -> Unit,
    onTrackpadMouseDelta: (Int, Int, Int, Int) -> Unit,
    onTrackpadTapClick: (Int) -> Unit,
    onQuickMenu: () -> Unit,
    steeringAngleFlow: StateFlow<Float>? = null,
) {
    val (baseW, baseH) = baseSizeDp(cfg.id, isLandscape)
    val scaledW = baseW * renderScale
    val scaledH = baseH * renderScale
    val badge = remapBadgeText(cfg.remap)

    when (cfg.id) {
        GamepadControlId.LEFT_STICK -> {
            val tiltOwnsLeftStick = gyroEnabled && gamepadGyroMode == GamepadGyroMode.TILT_STEER
            Box(modifier = Modifier.size(scaledW, scaledH)) {
                AnalogStickPad(
                    label = if (tiltOwnsLeftStick) "TILT" else glyphLabels.ls,
                    externalX = if (tiltOwnsLeftStick) steeringAngle else 0f,
                    externalXFlow = if (tiltOwnsLeftStick) steeringAngleFlow else null,
                    size = scaledW,
                    accent = if (tiltOwnsLeftStick) FlipPadColors.StatusCyanOled else FlipPadColors.LedAmberCore,
                    hapticsEnabled = hapticsEnabled && !tiltOwnsLeftStick,
                    responseExponent = 1.0f,
                    innerDeadzone = 0.08f,
                    onMove = { x, y -> if (!tiltOwnsLeftStick) onStickLeft(x, y) },
                    stickClickLabel = if (tiltOwnsLeftStick) null else glyphLabels.ls,
                    onStickClick = if (tiltOwnsLeftStick) null else { down -> onButton(GamepadButtons.LS, down) },
                )
                if (tiltOwnsLeftStick) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent().changes.forEach { it.consume() }
                                    }
                                }
                            },
                    )
                }
            }
        }
        GamepadControlId.RIGHT_STICK -> AnalogStickPad(
            label = glyphLabels.rs,
            size = scaledW,
            accent = FlipPadColors.StatusCyanOled,
            hapticsEnabled = hapticsEnabled,
            responseExponent = 1.65f,
            innerDeadzone = 0.08f,
            onMove = onStickRight,
            stickClickLabel = glyphLabels.rs,
            onStickClick = { down -> onButton(GamepadButtons.RS, down) },
        )
        GamepadControlId.DPAD -> DPadControl(
            size = scaledW,
            hapticsEnabled = hapticsEnabled,
            onDirection = onDpad,
        )
        GamepadControlId.LEFT_TRACKPAD -> SteamTrackpad(
            label = "L-PAD",
            mode = cfg.trackpadMode,
            sensitivity = pointerSensitivity,
            scrollSensitivity = scrollSensitivity,
            accent = FlipPadColors.OledAmber,
            size = scaledW,
            hapticsEnabled = hapticsEnabled,
            onMouseDelta = onTrackpadMouseDelta,
            onTapClick = onTrackpadTapClick,
            onStickMove = onStickLeft,
            onDpad = onDpad,
        )
        GamepadControlId.RIGHT_TRACKPAD -> SteamTrackpad(
            label = "R-PAD",
            mode = cfg.trackpadMode,
            sensitivity = pointerSensitivity,
            scrollSensitivity = scrollSensitivity,
            accent = FlipPadColors.LedAmberCore,
            size = scaledW,
            hapticsEnabled = hapticsEnabled,
            onMouseDelta = onTrackpadMouseDelta,
            onTapClick = onTrackpadTapClick,
            onStickMove = onStickRight,
            onDpad = onDpad,
        )
        GamepadControlId.ABXY -> AbxyDiamond(
            specs = faces,
            buttonSize = scaledW * 0.31f,
            hapticsEnabled = hapticsEnabled,
            onBtn = onButton,
        )
        GamepadControlId.L2 -> AnalogTriggerPad(
            label = if (layoutPreset == GamepadLayoutPreset.RACING) "BRK ${glyphLabels.l2}" else if (layoutPreset == GamepadLayoutPreset.FPS) "ADS ${glyphLabels.l2}" else glyphLabels.l2,
            accent = FlipPadColors.OledAmber,
            hapticsEnabled = hapticsEnabled,
            onValueChange = onTriggerLeft,
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.R2 -> AnalogTriggerPad(
            label = if (layoutPreset == GamepadLayoutPreset.RACING) "GAS ${glyphLabels.r2}" else if (layoutPreset == GamepadLayoutPreset.FPS) "FIRE ${glyphLabels.r2}" else glyphLabels.r2,
            accent = FlipPadColors.LedAmberCore,
            hapticsEnabled = hapticsEnabled,
            onValueChange = onTriggerRight,
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.L1 -> HoldTouchButton(
            label = badge ?: glyphLabels.l1,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.R1 -> HoldTouchButton(
            label = badge ?: glyphLabels.r1,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.L4,
        GamepadControlId.L5,
        -> GripPaddleButton(
            label = cfg.id.name,
            remapBadge = badge,
            isRightSide = false,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.R4,
        GamepadControlId.R5,
        -> GripPaddleButton(
            label = cfg.id.name,
            remapBadge = badge,
            isRightSide = true,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.BACK -> HoldTouchButton(
            label = badge ?: glyphLabels.back,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.START -> HoldTouchButton(
            label = badge ?: glyphLabels.start,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.HOME -> Box(modifier = Modifier.size(scaledW, scaledH), contentAlignment = Alignment.Center) {
            SteamEmblemButton(
                hapticsEnabled = hapticsEnabled,
                onPressChange = { onControlPress(cfg, it) },
                modifier = Modifier.size(scaledW, scaledH),
            )
            if (badge != null) {
                Text(
                    text = badge,
                    color = FlipPadColors.OledAmber,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 8.sp,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .background(FlipPadColors.OledBg.copy(alpha = 0.85f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 3.dp),
                )
            }
        }
        GamepadControlId.QUICK_MENU -> QuickMenuButton(
            hapticsEnabled = hapticsEnabled,
            onClick = onQuickMenu,
            modifier = Modifier.size(scaledW, scaledH),
        )
    }
}

@Composable
private fun ControlInspectorBar(
    cfg: GamepadControlConfig,
    canvasW: Float,
    canvasH: Float,
    isLandscape: Boolean,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onBeforeEdit: () -> Unit,
    onUpdate: (GamepadControlConfig) -> Unit,
    onOpenCustomRemap: () -> Unit,
    hapticsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val isTrackpad = cfg.id == GamepadControlId.LEFT_TRACKPAD || cfg.id == GamepadControlId.RIGHT_TRACKPAD
    val isRemappable = cfg.id in setOf(
        GamepadControlId.L4, GamepadControlId.L5, GamepadControlId.R4, GamepadControlId.R5,
        GamepadControlId.L1, GamepadControlId.R1, GamepadControlId.BACK, GamepadControlId.START,
        GamepadControlId.HOME,
    )
    val (baseW, baseH) = baseSizeDp(cfg.id, isLandscape)

    CeramicPanel(
        modifier = modifier,
        cornerRadius = 10.dp,
        borderColor = FlipPadColors.AmberInkCeramic.copy(alpha = 0.7f),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button, onClick = onToggleCollapsed)
                    .padding(vertical = 4.dp),
            ) {
                MicroBadge(
                    text = controlDisplayName(cfg.id),
                    textColor = FlipPadColors.OnAmberFill,
                    backgroundColor = FlipPadColors.AmberFillCeramic,
                    borderColor = FlipPadColors.AmberFillCeramic,
                )
                Text(
                    text = String.format(Locale.US, "%.2f, %.2f", cfg.x, cfg.y),
                    color = FlipPadColors.InkSecondary,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                )
                Text(
                    text = if (collapsed) "EXPAND" else "HIDE",
                    color = FlipPadColors.AmberInkCeramic,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.sp,
                )
            }
            TactileButton(
                label = if (cfg.visible) "VISIBLE" else "HIDDEN",
                icon = if (cfg.visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                active = cfg.visible,
                onClick = {
                    onBeforeEdit()
                    onUpdate(cfg.copy(visible = !cfg.visible))
                },
                hapticsEnabled = hapticsEnabled,
                height = 38.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.width(102.dp),
            )
        }

        if (!collapsed) {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SCALE ${String.format(Locale.US, "%.2f", cfg.scale)}×",
                        color = FlipPadColors.InkLabel,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                    )
                    Slider(
                        value = cfg.scale.coerceIn(0.5f, 2.0f),
                        onValueChange = { nextScale ->
                            val wPx = with(density) { (baseW * nextScale).toPx() }
                            val hPx = with(density) { (baseH * nextScale).toPx() }
                            val hW = (wPx / 2f / canvasW.coerceAtLeast(1f)).coerceAtMost(0.5f)
                            val hH = (hPx / 2f / canvasH.coerceAtLeast(1f)).coerceAtMost(0.5f)
                            onUpdate(
                                cfg.copy(
                                    scale = nextScale,
                                    x = cfg.x.coerceIn(hW, (1f - hW).coerceAtLeast(0.5f)),
                                    y = cfg.y.coerceIn(hH, (1f - hH).coerceAtLeast(0.5f)),
                                ),
                            )
                        },
                        valueRange = 0.5f..2.0f,
                        colors = SliderDefaults.colors(
                            thumbColor = FlipPadColors.InkPrimary,
                            activeTrackColor = FlipPadColors.AmberFillCeramic,
                            inactiveTrackColor = FlipPadColors.HairlineRule,
                        ),
                        modifier = Modifier.height(40.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ALPHA ${(cfg.opacity * 100).toInt()}%",
                        color = FlipPadColors.InkLabel,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                    )
                    Slider(
                        value = cfg.opacity.coerceIn(0.2f, 1.0f),
                        onValueChange = { onUpdate(cfg.copy(opacity = it)) },
                        valueRange = 0.2f..1.0f,
                        colors = SliderDefaults.colors(
                            thumbColor = FlipPadColors.InkPrimary,
                            activeTrackColor = FlipPadColors.AmberFillCeramic,
                            inactiveTrackColor = FlipPadColors.HairlineRule,
                        ),
                        modifier = Modifier.height(40.dp),
                    )
                }
            }

            if (isTrackpad) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TrackpadMode.entries.forEach { mode ->
                        val label = when (mode) {
                            TrackpadMode.MOUSE_LOOK -> "MOUSE"
                            TrackpadMode.SCROLL -> "SCROLL"
                            TrackpadMode.RIGHT_STICK -> if (cfg.id == GamepadControlId.LEFT_TRACKPAD) "LS" else "RS"
                            TrackpadMode.DPAD -> "DPAD"
                        }
                        TactileButton(
                            label = label,
                            active = cfg.trackpadMode == mode,
                            onClick = {
                                onBeforeEdit()
                                onUpdate(cfg.copy(trackpadMode = mode))
                            },
                            hapticsEnabled = hapticsEnabled,
                            height = 38.dp,
                            fontSize = 10.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else if (isRemappable) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    quickRemapOptions.forEach { (chipLabel, remap) ->
                        val selected = cfg.remap == remap
                        Box(
                            modifier = Modifier
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(if (selected) FlipPadColors.InkPrimary else FlipPadColors.CeramicHi)
                                .border(1.dp, if (selected) FlipPadColors.InkPrimary else FlipPadColors.HairlineRule, RoundedCornerShape(5.dp))
                                .semantics { role = Role.Button }
                                .clickable {
                                    onBeforeEdit()
                                    onUpdate(cfg.copy(remap = remap))
                                }
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = chipLabel,
                                color = if (selected) FlipPadColors.OledInk else FlipPadColors.InkPrimary,
                                fontFamily = RedHatMonoFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 10.5.sp,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(FlipPadColors.AmberWashCeramic)
                            .border(1.dp, FlipPadColors.AmberInkCeramic, RoundedCornerShape(5.dp))
                            .semantics { role = Role.Button }
                            .clickable(onClick = onOpenCustomRemap)
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "CUSTOM...",
                            color = FlipPadColors.AmberInkCeramic,
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 10.5.sp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compound multi-touch ABXY / PlayStation / Switch diamond cluster.
 * Single pointer surface with Schmitt-trigger hysteresis (`1.15r` / `1.38r`) + adjacent chord zones (`0.50r` / `0.65r`).
 */
@Composable
private fun AbxyDiamond(
    specs: List<FaceButtonSpec>,
    buttonSize: Dp,
    hapticsEnabled: Boolean,
    onBtn: (Int, Boolean) -> Unit,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val latestSpecs by rememberUpdatedState(specs)
    val latestOnBtn by rememberUpdatedState(onBtn)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    var activeMask by remember { mutableIntStateOf(0) }
    val clusterSize = buttonSize * 3.05f

    Box(
        modifier = Modifier
            .size(clusterSize)
            .semantics { contentDescription = "Face buttons cluster" }
            .pointerInput(specs) {
                val pointerMasks = LinkedHashMap<Long, Int>()
                fun emitUnion() {
                    var next = 0
                    for (m in pointerMasks.values) next = next or m
                    val prev = activeMask
                    if (next != prev) {
                        val newlyPressed = next and prev.inv()
                        if (newlyPressed != 0 && latestHaptics) {
                            view.flippadTick(true)
                        }
                        activeMask = next
                        for (spec in latestSpecs) {
                            val wasDown = (prev and spec.mask) != 0
                            val isDown = (next and spec.mask) != 0
                            if (wasDown != isDown) latestOnBtn(spec.mask, isDown)
                        }
                    }
                }
                fun hitTest(pos: Offset, prevMask: Int): Int {
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val cx = w * 0.5f
                    val cy = h * 0.5f
                    val rBtn = (minOf(w, h) / 3.05f) * 0.5f
                    val spread = rBtn * 1.92f
                    val centers = arrayOf(
                        Offset(cx, cy - spread),
                        Offset(cx - spread, cy),
                        Offset(cx + spread, cy),
                        Offset(cx, cy + spread),
                    )
                    val rEnter = rBtn * 1.15f
                    val rExit = rBtn * 1.38f
                    var mask = 0
                    for (i in 0 until 4) {
                        val spec = latestSpecs[i]
                        val wasDown = (prevMask and spec.mask) != 0
                        val d = hypot(pos.x - centers[i].x, pos.y - centers[i].y)
                        if (d <= (if (wasDown) rExit else rEnter)) mask = mask or spec.mask
                    }
                    val pairs = arrayOf(0 to 1, 0 to 2, 3 to 1, 3 to 2)
                    val rChordEnter = rBtn * 0.50f
                    val rChordExit = rBtn * 0.65f
                    for ((i, j) in pairs) {
                        val mPair = latestSpecs[i].mask or latestSpecs[j].mask
                        val wasChord = (prevMask and mPair) == mPair
                        val mx = (centers[i].x + centers[j].x) * 0.5f
                        val my = (centers[i].y + centers[j].y) * 0.5f
                        val d = hypot(pos.x - mx, pos.y - my)
                        if (d <= (if (wasChord) rChordExit else rChordEnter)) mask = mask or mPair
                    }
                    return mask
                }
                awaitPointerEventScope {
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            var changed = false
                            for (change in event.changes) {
                                val pid = change.id.value
                                if (change.pressed) {
                                    val prev = pointerMasks[pid] ?: 0
                                    val next = hitTest(change.position, prev)
                                    if (next != 0 || prev != 0) {
                                        pointerMasks[pid] = next
                                        change.consume()
                                        changed = true
                                    }
                                } else if (pointerMasks.remove(pid) != null) {
                                    change.consume()
                                    changed = true
                                }
                            }
                            if (changed) emitUnion()
                        }
                    } finally {
                        pointerMasks.clear()
                        emitUnion()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val positions = listOf(
            Alignment.TopCenter to specs[0],
            Alignment.CenterStart to specs[1],
            Alignment.CenterEnd to specs[2],
            Alignment.BottomCenter to specs[3],
        )
        positions.forEach { (align, spec) ->
            val pressed = (activeMask and spec.mask) != 0
            val fg = if (pressed) Color.White else spec.accent
            Box(
                modifier = Modifier
                    .align(align)
                    .size(buttonSize)
                    .semantics {
                        role = Role.Button
                        contentDescription = spec.label
                        onClick(label = "Press ${spec.label}") {
                            scope.launch {
                                latestOnBtn(spec.mask, true)
                                delay(40L)
                                latestOnBtn(spec.mask, false)
                            }
                            true
                        }
                    }
                    .clip(RoundedCornerShape(50))
                    .background(if (pressed) spec.accent else FlipPadColors.CeramicHi)
                    .border(
                        if (pressed) 2.dp else 1.25.dp,
                        if (pressed) FlipPadColors.ChassisChannel else FlipPadColors.HairlineRule,
                        RoundedCornerShape(50),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                when (spec.glyph) {
                    FaceGlyphKind.TEXT -> Text(
                        text = spec.label,
                        color = fg,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                    FaceGlyphKind.PS_CROSS -> Canvas(Modifier.size(16.dp)) {
                        val sw = 2.4.dp.toPx()
                        drawLine(fg, Offset(2f, 2f), Offset(size.width - 2f, size.height - 2f), sw, StrokeCap.Round)
                        drawLine(fg, Offset(size.width - 2f, 2f), Offset(2f, size.height - 2f), sw, StrokeCap.Round)
                    }
                    FaceGlyphKind.PS_CIRCLE -> Canvas(Modifier.size(16.dp)) {
                        drawCircle(fg, size.minDimension * 0.42f, style = Stroke(2.4.dp.toPx()))
                    }
                    FaceGlyphKind.PS_SQUARE -> Canvas(Modifier.size(15.dp)) {
                        drawRect(fg, Offset(2f, 2f), Size(size.width - 4f, size.height - 4f), style = Stroke(2.4.dp.toPx()))
                    }
                    FaceGlyphKind.PS_TRIANGLE -> Canvas(Modifier.size(16.dp)) {
                        val p = Path().apply {
                            moveTo(size.width / 2f, 1.5f)
                            lineTo(size.width - 1.5f, size.height - 2f)
                            lineTo(1.5f, size.height - 2f)
                            close()
                        }
                        drawPath(p, fg, style = Stroke(2.2.dp.toPx()))
                    }
                }
            }
        }
    }
}

/**
 * Flagship `meris lvx` Recessed OLED Racing Instrument Cluster.
 * Left/right vertical dot-matrix VU columns + steering angle arc + live degree/percentage brackets.
 */
@Composable
private fun SteeringGaugeBar(
    angle: Float,
    angleDeg: Float = 0f,
    angleFlow: StateFlow<Float>? = null,
    angleDegFlow: StateFlow<Float>? = null,
    presetTitle: String = "gt racing",
    maxAngleDeg: Float = 42f,
    isCompact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val liveAngleState = remember { mutableFloatStateOf(angle) }
    val liveAngleDegState = remember { mutableFloatStateOf(angleDeg) }
    LaunchedEffect(angleFlow) {
        if (angleFlow != null) {
            angleFlow.collect { v -> liveAngleState.floatValue = v }
        }
    }
    LaunchedEffect(angleDegFlow) {
        if (angleDegFlow != null) {
            angleDegFlow.collect { v -> liveAngleDegState.floatValue = v }
        }
    }
    LaunchedEffect(angle, angleFlow) {
        if (angleFlow == null) liveAngleState.floatValue = angle
    }
    LaunchedEffect(angleDeg, angleDegFlow) {
        if (angleDegFlow == null) liveAngleDegState.floatValue = angleDeg
    }

    val clamped = liveAngleState.floatValue.coerceIn(-1f, 1f)
    val displayDeg = liveAngleDegState.floatValue
    val leftVu = if (clamped < 0f) abs(clamped) else 0f
    val rightVu = if (clamped > 0f) clamped else 0f
    val needleColor = if (abs(clamped) >= 0.92f) FlipPadColors.LedAmberCore else FlipPadColors.OledInk
    val rows = if (isCompact) 7 else 10

    OledCavity(
        modifier = modifier,
        cornerRadius = 10.dp,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = if (isCompact) 5.dp else 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            DotMatrixVuColumn(
                level = leftVu,
                columns = 3,
                rows = rows,
                dotSize = 3.dp,
                dotGap = 2.dp,
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (isCompact) 2.dp else 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = presetTitle.lowercase(),
                        color = FlipPadColors.OledInk,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Light,
                        fontSize = if (isCompact) 15.sp else 20.sp,
                        letterSpacing = (-0.3).sp,
                        maxLines = 1,
                    )
                    OledBracketBox(
                        text = "±${maxAngleDeg.roundToInt()}°",
                        textColor = FlipPadColors.OledInkSecondary,
                    )
                }

                // Vector steering arc inside OLED glass
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isCompact) 18.dp else 26.dp),
                ) {
                    val arcW = minOf(size.width * 0.78f, 180.dp.toPx())
                    val left = (size.width - arcW) / 2f
                    val arcH = size.height * 1.45f
                    val top = 2.dp.toPx()
                    val strokeBg = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(
                        color = FlipPadColors.OledDotOff,
                        startAngle = 200f,
                        sweepAngle = 140f,
                        useCenter = false,
                        topLeft = Offset(left, top),
                        size = Size(arcW, arcH),
                        style = strokeBg,
                    )
                    // Center tick
                    val cx = size.width / 2f
                    drawLine(
                        color = FlipPadColors.OledStroke,
                        start = Offset(cx, 0f),
                        end = Offset(cx, 6.dp.toPx()),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                    // Active deflection sweep
                    val sweep = clamped * 70f
                    if (abs(sweep) > 0.5f) {
                        drawArc(
                            color = needleColor,
                            startAngle = 270f,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(left, top),
                            size = Size(arcW, arcH),
                            style = Stroke(3.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    // Needle dot on arc
                    val needleRad = ((270f + sweep) * (PI / 180.0))
                    val rx = arcW / 2f
                    val ry = arcH / 2f
                    val nx = cx + (cos(needleRad) * rx).toFloat()
                    val ny = (top + ry) + (sin(needleRad) * ry).toFloat()
                    drawCircle(
                        color = if (abs(clamped) >= 0.92f) FlipPadColors.LedAmberCore else FlipPadColors.OledInk,
                        radius = 3.6.dp.toPx(),
                        center = Offset(nx, ny),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = String.format(Locale.US, "%+.1f° steer", displayDeg),
                        color = if (abs(clamped) >= 0.92f) FlipPadColors.OledAmber else FlipPadColors.OledInkSecondary,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        text = String.format(Locale.US, "%+d%% lock", (clamped * 100f).roundToInt()),
                        color = FlipPadColors.OledMicro,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }

            DotMatrixVuColumn(
                level = rightVu,
                columns = 3,
                rows = rows,
                dotSize = 3.dp,
                dotGap = 2.dp,
            )
        }
    }
}
