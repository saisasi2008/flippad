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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.data.ControlRemap
import dev.flippad.data.ControlRemapKind
import dev.flippad.data.GamepadControlConfig
import dev.flippad.data.GamepadControlId
import dev.flippad.data.GamepadGlyphStyle
import dev.flippad.data.GamepadLayoutConfig
import dev.flippad.data.GamepadLayoutPreset
import dev.flippad.data.GamepadLayoutPresets
import dev.flippad.data.TrackpadMode
import dev.flippad.domain.GamepadButtons
import dev.flippad.domain.GamepadState
import dev.flippad.sensors.MotionEngine
import dev.flippad.sensors.MotionMath
import dev.flippad.ui.components.AnalogStickPad
import dev.flippad.ui.components.AnalogTriggerPad
import dev.flippad.ui.components.DPadControl
import dev.flippad.ui.components.FaceGlyphKind
import dev.flippad.ui.components.GripPaddleButton
import dev.flippad.ui.components.HoldTouchButton
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.QuickMenuButton
import dev.flippad.ui.components.SteamEmblemButton
import dev.flippad.ui.components.SteamTrackpad
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.theme.FlipPadColors
import kotlin.math.abs
import kotlin.math.roundToInt

private data class FaceButtonSpec(
    val mask: Int,
    val label: String,
    val glyph: FaceGlyphKind,
    val accent: Color,
)

private fun faceSpecs(style: GamepadGlyphStyle): List<FaceButtonSpec> = when (style) {
    GamepadGlyphStyle.XBOX -> listOf(
        FaceButtonSpec(GamepadButtons.Y, "Y", FaceGlyphKind.TEXT, FlipPadColors.StatusYellow),
        FaceButtonSpec(GamepadButtons.X, "X", FaceGlyphKind.TEXT, FlipPadColors.StatusCyan),
        FaceButtonSpec(GamepadButtons.B, "B", FaceGlyphKind.TEXT, FlipPadColors.StatusRed),
        FaceButtonSpec(GamepadButtons.A, "A", FaceGlyphKind.TEXT, FlipPadColors.StatusGreen),
    )
    GamepadGlyphStyle.PLAYSTATION -> listOf(
        FaceButtonSpec(GamepadButtons.Y, "△", FaceGlyphKind.PS_TRIANGLE, FlipPadColors.StatusGreen),
        FaceButtonSpec(GamepadButtons.X, "□", FaceGlyphKind.PS_SQUARE, FlipPadColors.StatusPink),
        FaceButtonSpec(GamepadButtons.B, "○", FaceGlyphKind.PS_CIRCLE, FlipPadColors.StatusRed),
        FaceButtonSpec(GamepadButtons.A, "×", FaceGlyphKind.PS_CROSS, FlipPadColors.StatusCyan),
    )
    GamepadGlyphStyle.SWITCH -> listOf(
        FaceButtonSpec(GamepadButtons.Y, "X", FaceGlyphKind.TEXT, FlipPadColors.FlipperAmber),
        FaceButtonSpec(GamepadButtons.X, "Y", FaceGlyphKind.TEXT, FlipPadColors.FlipperAmber),
        FaceButtonSpec(GamepadButtons.B, "A", FaceGlyphKind.TEXT, FlipPadColors.FlipperOrange),
        FaceButtonSpec(GamepadButtons.A, "B", FaceGlyphKind.TEXT, FlipPadColors.FlipperOrange),
    )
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
    ControlRemapKind.GAMEPAD_BTN -> remap.value.take(5)
    ControlRemapKind.KEY_COMBO -> remap.value
        .replace("{", "")
        .replace("}", "")
        .replace("SPACE", "SPC", ignoreCase = true)
        .replace("SHIFT", "SHF", ignoreCase = true)
        .take(5)
    ControlRemapKind.MOUSE_BTN -> remap.value.take(5)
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
    steeringAngle: Float,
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
    sensorHealth: MotionEngine.SensorHealth = MotionEngine.SensorHealth.OK,
    sensorKind: MotionEngine.SensorKind = MotionEngine.SensorKind.GYROSCOPE,
    btGamepadUnsupported: Boolean = false,
) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current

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
            fun reset() {
                lx = 0f; ly = 0f; rx = 0f; ry = 0f; lt = 0f; rt = 0f; dpadX = 0; dpadY = 0; buttons = 0
            }
        }
    }

    var showPresetMenu by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var saveName by remember { mutableStateOf("") }
    var showCustomRemapDialog by remember { mutableStateOf(false) }
    var customRemapText by remember { mutableStateOf("") }

    val latestSteering by rememberUpdatedState(steeringAngle)
    val latestOnGamepadState by rememberUpdatedState(onGamepadState)
    val latestGyroEnabled by rememberUpdatedState(gyroEnabled)
    val latestLayoutPreset by rememberUpdatedState(layoutPreset)

    fun push() {
        val effectiveLx = if (latestGyroEnabled && latestLayoutPreset == GamepadLayoutPreset.RACING) {
            latestSteering.coerceIn(-1f, 1f)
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
        live.buttons = if (down) live.buttons or mask else live.buttons and mask.inv()
        push()
    }

    // Stream live tilt-steering updates in RACING mode (gated on !editMode, always passing 0f!).
    LaunchedEffect(gyroEnabled, layoutPreset, editMode) {
        if (editMode) return@LaunchedEffect
        if (!gyroEnabled || layoutPreset != GamepadLayoutPreset.RACING) {
            push()
            return@LaunchedEffect
        }
        snapshotFlow { latestSteering.coerceIn(-1f, 1f) }
            .distinctUntilChanged { a, b -> MotionMath.isSteeringEquivalent(a, b, 0.008f) }
            .collect { push() }
    }

    // Release all sticks/triggers/buttons when entering Edit Mode, pausing app, or leaving GAME tab.
    LaunchedEffect(editMode) {
        if (editMode) {
            live.reset()
            latestOnGamepadState(GamepadState.NEUTRAL)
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

    val faces = remember(glyphStyle) { faceSpecs(glyphStyle) }
    val selectedCfg = activeLayout.controls.firstOrNull { it.id == selectedControlId }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(FlipPadColors.BgObsidian)
            .padding(horizontal = 6.dp, vertical = if (isLandscape) 3.dp else 4.dp),
        verticalArrangement = Arrangement.spacedBy(if (isLandscape) 3.dp else 4.dp),
    ) {
        // Top Bar: swaps seamlessly between Play Controls and Edit Toolbar
        if (editMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TactileButton(
                    label = "GRID",
                    icon = Icons.Rounded.GridOn,
                    active = activeLayout.snapToGrid,
                    ledColor = if (activeLayout.snapToGrid) FlipPadColors.StatusGreen else null,
                    onClick = onToggleSnapToGrid,
                    hapticsEnabled = hapticsEnabled,
                    height = 34.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "L↔R",
                    icon = Icons.Rounded.Flip,
                    onClick = onMirrorLayout,
                    hapticsEnabled = hapticsEnabled,
                    height = 34.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.9f),
                )
                TactileButton(
                    label = "SAVE",
                    icon = Icons.Rounded.BookmarkAdd,
                    onClick = {
                        saveName = if (layoutPreset == GamepadLayoutPreset.CUSTOM) activeLayout.name else "My Steam Pad"
                        showSaveDialog = true
                    },
                    hapticsEnabled = hapticsEnabled,
                    height = 34.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.95f),
                )
                TactileButton(
                    label = "RST",
                    icon = Icons.Rounded.RestartAlt,
                    accent = FlipPadColors.StatusRed,
                    onClick = onResetLayout,
                    hapticsEnabled = hapticsEnabled,
                    height = 34.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.85f),
                )
                TactileButton(
                    label = "DONE",
                    icon = Icons.Rounded.Check,
                    active = true,
                    accent = FlipPadColors.StatusGreen,
                    onClick = onToggleEditMode,
                    hapticsEnabled = hapticsEnabled,
                    height = 34.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.95f),
                )
            }
        } else {
            val ctrlHeight = if (isLandscape) 30.dp else 40.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1.1f)) {
                    TactileButton(
                        label = if (layoutPreset == GamepadLayoutPreset.CUSTOM) {
                            activeLayout.name.take(7).uppercase()
                        } else {
                            presetShortLabel(layoutPreset, isLandscape)
                        },
                        subLabel = if (isLandscape) null else "LAYOUT",
                        active = layoutPreset == GamepadLayoutPreset.STEAM,
                        onClick = { showPresetMenu = true },
                        hapticsEnabled = hapticsEnabled,
                        height = ctrlHeight,
                        fontSize = 9.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DropdownMenu(
                        expanded = showPresetMenu,
                        onDismissRequest = { showPresetMenu = false },
                        containerColor = FlipPadColors.SurfaceCharcoal,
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
                                        text = if (preset == GamepadLayoutPreset.STEAM) "STEAM PAD (DECK)" else preset.label.uppercase(),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (preset == layoutPreset) FontWeight.Black else FontWeight.Medium,
                                        color = if (preset == layoutPreset) FlipPadColors.FlipperOrange else FlipPadColors.TextPrimary,
                                        fontSize = 11.sp,
                                    )
                                },
                                onClick = {
                                    showPresetMenu = false
                                    onChangePreset(preset)
                                },
                            )
                        }
                        if (customLayouts.isNotEmpty()) {
                            customLayouts.forEach { custom ->
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = "★ ${custom.name}",
                                                fontFamily = FontFamily.Monospace,
                                                color = FlipPadColors.FlipperAmber,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Icon(
                                                imageVector = Icons.Rounded.Delete,
                                                contentDescription = "Delete layout",
                                                tint = FlipPadColors.StatusRed.copy(alpha = 0.8f),
                                                modifier = Modifier
                                                    .size(16.dp)
                                                    .clickable { onDeleteCustomLayout(custom.id) },
                                            )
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
                        GamepadGlyphStyle.PLAYSTATION -> "PS"
                        GamepadGlyphStyle.SWITCH -> "NSW"
                    },
                    subLabel = if (isLandscape) null else "GLYPH",
                    onClick = {
                        val entries = GamepadGlyphStyle.entries
                        onChangeGlyph(entries[(glyphStyle.ordinal + 1) % entries.size])
                    },
                    hapticsEnabled = hapticsEnabled,
                    height = ctrlHeight,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.8f),
                )
                val isRacingPreset = layoutPreset == GamepadLayoutPreset.RACING
                val motionAccent = when {
                    gyroEnabled && (
                        sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                            sensorHealth == MotionEngine.SensorHealth.NO_DATA
                        ) -> FlipPadColors.StatusRed
                    gyroEnabled && (
                        sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                            sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                        ) -> FlipPadColors.FlipperAmber
                    else -> FlipPadColors.StatusCyan
                }
                TactileButton(
                    label = when {
                        !gyroAvailable && isRacingPreset -> "NO TILT"
                        !gyroAvailable -> "NO GYRO"
                        gyroEnabled && sensorHealth == MotionEngine.SensorHealth.CALIBRATING -> "CAL…"
                        gyroEnabled && sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED -> "ERR"
                        gyroEnabled && sensorHealth == MotionEngine.SensorHealth.NO_DATA -> "STALLED"
                        gyroEnabled && sensorHealth == MotionEngine.SensorHealth.UNRELIABLE -> "UNREL."
                        gyroEnabled && isRacingPreset -> "TILT ON"
                        gyroEnabled -> "GYRO"
                        isRacingPreset -> "TILT"
                        else -> "GYRO"
                    },
                    active = gyroEnabled,
                    accent = motionAccent,
                    enabled = gyroAvailable,
                    ledColor = when {
                        !gyroAvailable -> FlipPadColors.StatusRed.copy(alpha = 0.6f)
                        gyroEnabled -> motionAccent
                        else -> null
                    },
                    onClick = onToggleGyro,
                    hapticsEnabled = hapticsEnabled,
                    height = ctrlHeight,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.75f),
                )
                if (gyroEnabled) {
                    TactileButton(
                        label = "",
                        icon = Icons.Rounded.MyLocation,
                        iconTint = FlipPadColors.FlipperAmber,
                        onClick = onRecenterGyro,
                        hapticsEnabled = hapticsEnabled,
                        height = ctrlHeight,
                        modifier = Modifier.width(34.dp),
                    )
                }
                TactileButton(
                    label = "EDIT",
                    icon = Icons.Rounded.Tune,
                    active = false,
                    onClick = onToggleEditMode,
                    hapticsEnabled = hapticsEnabled,
                    height = ctrlHeight,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.85f),
                )
                TactileButton(
                    label = "",
                    icon = if (landscapeLocked) Icons.Rounded.ScreenLockRotation else Icons.Rounded.ScreenRotation,
                    active = landscapeLocked,
                    onClick = onToggleLandscapeLock,
                    hapticsEnabled = hapticsEnabled,
                    height = ctrlHeight,
                    modifier = Modifier.width(34.dp),
                )
            }
        }

        if (!editMode) {
            val motionHint: Pair<String, Color>? = when {
                !gyroAvailable && layoutPreset == GamepadLayoutPreset.RACING ->
                    "TILT UNAVAILABLE — NO MOTION SENSOR" to FlipPadColors.StatusRed
                !gyroAvailable && sensorKind == MotionEngine.SensorKind.ACCELEROMETER ->
                    "GYRO UNAVAILABLE — TILT-ONLY SENSOR (USE TOUCHPAD)" to FlipPadColors.FlipperAmber
                !gyroAvailable ->
                    "GYRO UNAVAILABLE — NO GYRO SENSOR" to FlipPadColors.StatusRed
                gyroEnabled && layoutPreset == GamepadLayoutPreset.RACING && btGamepadUnsupported ->
                    "BT KB+MOUSE PROFILE: SWITCH TO COMBO ALL FOR TILT STEERING" to FlipPadColors.FlipperAmber
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.CALIBRATING ->
                    "CALIBRATING — HOLD STILL…" to FlipPadColors.FlipperAmber
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.NO_DATA ->
                    "SENSOR STALLED — NO DATA" to FlipPadColors.StatusRed
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ->
                    "SENSOR REGISTRATION FAILED" to FlipPadColors.StatusRed
                gyroEnabled && sensorHealth == MotionEngine.SensorHealth.UNRELIABLE ->
                    "SENSOR UNRELIABLE — MOVE IN FIGURE-8" to FlipPadColors.FlipperAmber
                else -> null
            }
            if (motionHint != null) {
                Text(
                    text = motionHint.first,
                    color = motionHint.second,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(FlipPadColors.SurfaceCharcoal, RoundedCornerShape(3.dp))
                        .border(1.dp, motionHint.second.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        if (layoutPreset == GamepadLayoutPreset.RACING && gyroEnabled && !editMode) {
            SteeringGaugeBar(angle = steeringAngle, modifier = Modifier.fillMaxWidth())
        }

        // Freeform Normalized Canvas (supports Portrait & Landscape independently!)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(if (editMode) FlipPadColors.SurfaceCharcoal else FlipPadColors.BgObsidian)
                .border(
                    width = 1.dp,
                    color = if (editMode) FlipPadColors.FlipperDim else FlipPadColors.BorderHairline.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(4.dp),
                )
                .pointerInput(editMode) {
                    if (editMode) {
                        detectTapGestures { onSelectControl(null) }
                    }
                },
        ) {
            val canvasW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val canvasH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

            // Subtle technical dot grid in Edit Mode
            if (editMode) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = activeLayout.gridSize.coerceIn(0.025f, 0.2f)
                    val dotColor = if (activeLayout.snapToGrid) {
                        FlipPadColors.EditGridDot
                    } else {
                        FlipPadColors.BorderHairline.copy(alpha = 0.45f)
                    }
                    var gx = step
                    while (gx < 1f) {
                        var gy = step
                        while (gy < 1f) {
                            drawCircle(dotColor, radius = 1.6.dp.toPx(), center = Offset(gx * size.width, gy * size.height))
                            gy += step
                        }
                        gx += step
                    }
                    // Center axes guides
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    drawLine(
                        FlipPadColors.FlipperDim.copy(alpha = 0.35f),
                        Offset(size.width / 2f, 0f),
                        Offset(size.width / 2f, size.height),
                        1.dp.toPx(),
                        pathEffect = dash,
                    )
                    drawLine(
                        FlipPadColors.FlipperDim.copy(alpha = 0.35f),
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
                val scaledW = baseW * cfg.scale
                val scaledH = baseH * cfg.scale
                val wPx = with(density) { scaledW.toPx() }
                val hPx = with(density) { scaledH.toPx() }
                val offsetX = (cfg.x * canvasW - wPx / 2f).roundToInt()
                val offsetY = (cfg.y * canvasH - hPx / 2f).roundToInt()
                val effectiveAlpha = if (editMode && !cfg.visible) {
                    0.26f
                } else {
                    (cfg.opacity * activeLayout.globalOpacity).coerceIn(0.2f, 1f)
                }
                val isSelected = editMode && cfg.id == selectedControlId

                val latestCfg by rememberUpdatedState(cfg)
                val latestCanvasW by rememberUpdatedState(canvasW)
                val latestCanvasH by rememberUpdatedState(canvasH)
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
                    // Render the actual hardware control widget
                    RenderGamepadControl(
                        cfg = cfg,
                        faces = faces,
                        isLandscape = isLandscape,
                        layoutPreset = layoutPreset,
                        gyroEnabled = gyroEnabled,
                        steeringAngle = steeringAngle,
                        pointerSensitivity = pointerSensitivity,
                        scrollSensitivity = scrollSensitivity,
                        hapticsEnabled = hapticsEnabled,
                        onStickLeft = { x, y -> live.lx = x; live.ly = y; push() },
                        onStickRight = { x, y -> live.rx = x; live.ry = y; push() },
                        onDpad = { dx, dy -> live.dpadX = dx; live.dpadY = dy; push() },
                        onButton = ::setBtn,
                        onControlPress = onControlPress,
                        onTriggerLeft = {
                            live.lt = it
                            live.buttons = if (it > 0.5f) live.buttons or GamepadButtons.LT_BTN else live.buttons and GamepadButtons.LT_BTN.inv()
                            push()
                        },
                        onTriggerRight = {
                            live.rt = it
                            live.buttons = if (it > 0.5f) live.buttons or GamepadButtons.RT_BTN else live.buttons and GamepadButtons.RT_BTN.inv()
                            push()
                        },
                        onTrackpadMouseDelta = onTrackpadMouseDelta,
                        onTrackpadTapClick = onTrackpadTapClick,
                        onQuickMenu = onToggleEditMode,
                    )

                    // Edit-Mode interception overlay (blocks live game input, handles select + drag!)
                    if (editMode) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(cfg.id) {
                                    detectTapGestures { onSelectControl(latestCfg.id) }
                                }
                                .pointerInput(cfg.id) {
                                    detectDragGestures(
                                        onDragStart = {
                                            dragX = latestCfg.x
                                            dragY = latestCfg.y
                                            onSelectControl(latestCfg.id)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragX = (dragX + dragAmount.x / latestCanvasW).coerceIn(0.06f, 0.94f)
                                            dragY = (dragY + dragAmount.y / latestCanvasH).coerceIn(0.05f, 0.95f)
                                            val snappedX = if (latestSnap) snap(dragX, latestGrid) else dragX
                                            val snappedY = if (latestSnap) snap(dragY, latestGrid) else dragY
                                            onUpdateControl(
                                                latestCfg.copy(
                                                    x = snappedX.coerceIn(0.06f, 0.94f),
                                                    y = snappedY.coerceIn(0.05f, 0.95f),
                                                ),
                                            )
                                        },
                                    )
                                },
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val strokeColor = if (isSelected) FlipPadColors.FlipperOrange else FlipPadColors.TextMuted.copy(alpha = 0.55f)
                                val dash = if (isSelected) null else PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
                                drawRect(
                                    color = strokeColor,
                                    style = Stroke(width = if (isSelected) 2.dp.toPx() else 1.dp.toPx(), pathEffect = dash),
                                )
                                if (isSelected) {
                                    val c = 5.dp.toPx()
                                    drawRect(FlipPadColors.FlipperOrange, Offset(0f, 0f), Size(c, c))
                                    drawRect(FlipPadColors.FlipperOrange, Offset(size.width - c, 0f), Size(c, c))
                                    drawRect(FlipPadColors.FlipperOrange, Offset(0f, size.height - c), Size(c, c))
                                    drawRect(FlipPadColors.FlipperOrange, Offset(size.width - c, size.height - c), Size(c, c))
                                }
                            }
                        }
                    }
                }
            }

            if (editMode && selectedCfg == null) {
                MicroBadge(
                    text = "TAP OR DRAG ANY CONTROL TO CUSTOMIZE",
                    textColor = FlipPadColors.FlipperAmber,
                    borderColor = FlipPadColors.FlipperOrange.copy(alpha = 0.5f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp),
                )
            }
        }

        // Compact Inspector Bar for the selected control in Edit Mode
        if (editMode && selectedCfg != null) {
            ControlInspectorBar(
                cfg = selectedCfg,
                onUpdate = onUpdateControl,
                onOpenCustomRemap = {
                    customRemapText = selectedCfg.remap.value
                    showCustomRemapDialog = true
                },
                hapticsEnabled = hapticsEnabled,
            )
        }
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = FlipPadColors.SurfaceCharcoal,
            title = {
                Text("SAVE CUSTOM LAYOUT", fontFamily = FontFamily.Monospace, color = FlipPadColors.FlipperOrange, fontSize = 13.sp)
            },
            text = {
                OutlinedTextField(
                    value = saveName,
                    onValueChange = { saveName = it },
                    label = { Text("Layout Name", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = FlipPadColors.TextPrimary),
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
                        val trimmed = saveName.trim().ifEmpty { "Custom Layout" }
                        onSaveCustomLayout(trimmed)
                        showSaveDialog = false
                    },
                ) {
                    Text("SAVE", color = FlipPadColors.FlipperOrange, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("CANCEL", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace)
                }
            },
        )
    }

    if (showCustomRemapDialog && selectedCfg != null) {
        AlertDialog(
            onDismissRequest = { showCustomRemapDialog = false },
            containerColor = FlipPadColors.SurfaceCharcoal,
            title = {
                Text(
                    text = "CUSTOM KEY COMBO • ${controlDisplayName(selectedCfg.id)}",
                    fontFamily = FontFamily.Monospace,
                    color = FlipPadColors.FlipperOrange,
                    fontSize = 12.sp,
                )
            },
            text = {
                OutlinedTextField(
                    value = customRemapText,
                    onValueChange = { customRemapText = it },
                    placeholder = { Text("e.g. Ctrl+C, Space, F5, Shift+Tab", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = FlipPadColors.TextPrimary),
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
                        val v = customRemapText.trim()
                        val remap = if (v.isEmpty()) {
                            ControlRemap(ControlRemapKind.DEFAULT, "")
                        } else {
                            ControlRemap(ControlRemapKind.KEY_COMBO, v)
                        }
                        onUpdateControl(selectedCfg.copy(remap = remap))
                        showCustomRemapDialog = false
                    },
                ) {
                    Text("APPLY", color = FlipPadColors.FlipperOrange, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomRemapDialog = false }) {
                    Text("CANCEL", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace)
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
    faces: List<FaceButtonSpec>,
    isLandscape: Boolean,
    layoutPreset: GamepadLayoutPreset,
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
) {
    val (baseW, baseH) = baseSizeDp(cfg.id, isLandscape)
    val scaledW = baseW * cfg.scale
    val scaledH = baseH * cfg.scale
    val badge = remapBadgeText(cfg.remap)

    when (cfg.id) {
        GamepadControlId.LEFT_STICK -> {
            val tiltOwnsLeftStick = gyroEnabled && layoutPreset == GamepadLayoutPreset.RACING
            Box(modifier = Modifier.size(scaledW, scaledH)) {
                AnalogStickPad(
                    label = if (tiltOwnsLeftStick) "TILT" else "LS",
                    externalX = if (tiltOwnsLeftStick) steeringAngle else 0f,
                    size = scaledW,
                    accent = if (tiltOwnsLeftStick) FlipPadColors.StatusCyan else FlipPadColors.FlipperOrange,
                    hapticsEnabled = hapticsEnabled && !tiltOwnsLeftStick,
                    responseExponent = 1.0f,
                    innerDeadzone = 0.08f,
                    onMove = { x, y -> if (!tiltOwnsLeftStick) onStickLeft(x, y) },
                )
                if (tiltOwnsLeftStick) {
                    // Block manual dragging while tilt steering owns lx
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
            label = "RS",
            size = scaledW,
            accent = FlipPadColors.StatusCyan,
            hapticsEnabled = hapticsEnabled,
            responseExponent = 1.65f,
            innerDeadzone = 0.08f,
            onMove = onStickRight,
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
            accent = FlipPadColors.FlipperAmber,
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
            accent = FlipPadColors.FlipperOrange,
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
            label = if (layoutPreset == GamepadLayoutPreset.RACING) "BRK L2" else if (layoutPreset == GamepadLayoutPreset.FPS) "ADS L2" else badge ?: "L2",
            accent = FlipPadColors.FlipperAmber,
            hapticsEnabled = hapticsEnabled,
            onValueChange = onTriggerLeft,
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.R2 -> AnalogTriggerPad(
            label = if (layoutPreset == GamepadLayoutPreset.RACING) "GAS R2" else if (layoutPreset == GamepadLayoutPreset.FPS) "FIRE R2" else badge ?: "R2",
            accent = FlipPadColors.FlipperOrange,
            hapticsEnabled = hapticsEnabled,
            onValueChange = onTriggerRight,
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.L1 -> HoldTouchButton(
            label = badge ?: "L1",
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.R1 -> HoldTouchButton(
            label = badge ?: "R1",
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
            label = badge ?: "VIEW",
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.START -> HoldTouchButton(
            label = badge ?: "MENU",
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
        GamepadControlId.HOME -> SteamEmblemButton(
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onControlPress(cfg, it) },
            modifier = Modifier.size(scaledW, scaledH),
        )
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
    onUpdate: (GamepadControlConfig) -> Unit,
    onOpenCustomRemap: () -> Unit,
    hapticsEnabled: Boolean,
) {
    val isTrackpad = cfg.id == GamepadControlId.LEFT_TRACKPAD || cfg.id == GamepadControlId.RIGHT_TRACKPAD
    val isRemappable = cfg.id in setOf(
        GamepadControlId.L4, GamepadControlId.L5, GamepadControlId.R4, GamepadControlId.R5,
        GamepadControlId.L1, GamepadControlId.R1, GamepadControlId.BACK, GamepadControlId.START,
        GamepadControlId.HOME,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(FlipPadColors.SurfaceCharcoal, RoundedCornerShape(4.dp))
            .border(1.dp, FlipPadColors.FlipperOrange.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MicroBadge(
                    text = controlDisplayName(cfg.id),
                    textColor = FlipPadColors.TextDark,
                    backgroundColor = FlipPadColors.FlipperOrange,
                    borderColor = FlipPadColors.FlipperOrange,
                )
                Text(
                    text = String.format("%.2f, %.2f", cfg.x, cfg.y),
                    color = FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
            }
            TactileButton(
                label = if (cfg.visible) "VISIBLE" else "HIDDEN",
                icon = if (cfg.visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                active = cfg.visible,
                onClick = { onUpdate(cfg.copy(visible = !cfg.visible)) },
                hapticsEnabled = hapticsEnabled,
                height = 26.dp,
                fontSize = 8.sp,
                modifier = Modifier.width(82.dp),
            )
        }

        // Scale + Opacity side-by-side compact sliders
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "SCALE ${String.format("%.2f", cfg.scale)}×",
                    color = FlipPadColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp,
                )
                Slider(
                    value = cfg.scale.coerceIn(0.5f, 2.0f),
                    onValueChange = { onUpdate(cfg.copy(scale = it)) },
                    valueRange = 0.5f..2.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = FlipPadColors.FlipperOrange,
                        activeTrackColor = FlipPadColors.FlipperOrange,
                        inactiveTrackColor = FlipPadColors.BorderStrong,
                    ),
                    modifier = Modifier.height(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ALPHA ${(cfg.opacity * 100).toInt()}%",
                    color = FlipPadColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp,
                )
                Slider(
                    value = cfg.opacity.coerceIn(0.2f, 1.0f),
                    onValueChange = { onUpdate(cfg.copy(opacity = it)) },
                    valueRange = 0.2f..1.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = FlipPadColors.FlipperAmber,
                        activeTrackColor = FlipPadColors.FlipperAmber,
                        inactiveTrackColor = FlipPadColors.BorderStrong,
                    ),
                    modifier = Modifier.height(22.dp),
                )
            }
        }

        if (isTrackpad) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TrackpadMode.entries.forEach { mode ->
                    val label = when (mode) {
                        TrackpadMode.MOUSE_LOOK -> "MOUSE"
                        TrackpadMode.SCROLL -> "SCROLL"
                        TrackpadMode.RIGHT_STICK -> "RS"
                        TrackpadMode.DPAD -> "DPAD"
                    }
                    TactileButton(
                        label = label,
                        active = cfg.trackpadMode == mode,
                        onClick = { onUpdate(cfg.copy(trackpadMode = mode)) },
                        hapticsEnabled = hapticsEnabled,
                        height = 26.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else if (isRemappable) {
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
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (selected) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated)
                            .border(1.dp, if (selected) FlipPadColors.FlipperOrange else FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                            .clickable { onUpdate(cfg.copy(remap = remap)) }
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = chipLabel,
                            color = if (selected) FlipPadColors.FlipperOrange else FlipPadColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 8.sp,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(FlipPadColors.KeycapElevated)
                        .border(1.dp, FlipPadColors.FlipperAmber, RoundedCornerShape(3.dp))
                        .clickable(onClick = onOpenCustomRemap)
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "CUSTOM...",
                        color = FlipPadColors.FlipperAmber,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 8.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun AbxyDiamond(
    specs: List<FaceButtonSpec>,
    buttonSize: Dp,
    hapticsEnabled: Boolean,
    onBtn: (Int, Boolean) -> Unit,
) {
    val top = specs[0]
    val left = specs[1]
    val right = specs[2]
    val bottom = specs[3]
    val gap = buttonSize * 0.05f
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        HoldTouchButton(
            label = top.label,
            glyphKind = top.glyph,
            accent = top.accent,
            circular = true,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onBtn(top.mask, it) },
            modifier = Modifier.size(buttonSize),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(buttonSize * 0.72f)) {
            HoldTouchButton(
                label = left.label,
                glyphKind = left.glyph,
                accent = left.accent,
                circular = true,
                hapticsEnabled = hapticsEnabled,
                onPressChange = { onBtn(left.mask, it) },
                modifier = Modifier.size(buttonSize),
            )
            HoldTouchButton(
                label = right.label,
                glyphKind = right.glyph,
                accent = right.accent,
                circular = true,
                hapticsEnabled = hapticsEnabled,
                onPressChange = { onBtn(right.mask, it) },
                modifier = Modifier.size(buttonSize),
            )
        }
        HoldTouchButton(
            label = bottom.label,
            glyphKind = bottom.glyph,
            accent = bottom.accent,
            circular = true,
            hapticsEnabled = hapticsEnabled,
            onPressChange = { onBtn(bottom.mask, it) },
            modifier = Modifier.size(buttonSize),
        )
    }
}

@Composable
private fun SteeringGaugeBar(
    angle: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(20.dp)
            .background(FlipPadColors.SurfaceCharcoal, RoundedCornerShape(3.dp))
            .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val mid = size.width / 2f
            val clamped = angle.coerceIn(-1f, 1f)
            drawLine(FlipPadColors.BorderStrong, Offset(mid, 2f), Offset(mid, size.height - 2f), 2f)
            val barW = abs(clamped) * mid
            val left = if (clamped >= 0f) mid else mid - barW
            drawRect(
                color = FlipPadColors.StatusCyan.copy(alpha = 0.65f),
                topLeft = Offset(left, 4f),
                size = Size(barW, size.height - 8f),
            )
        }
        Text(
            text = "STEER ${String.format("%+d%%", (angle.coerceIn(-1f, 1f) * 100).roundToInt())}",
            color = FlipPadColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 8.sp,
        )
    }
}
