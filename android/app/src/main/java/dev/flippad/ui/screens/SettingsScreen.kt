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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.BuildConfig
import dev.flippad.audio.SwitchSoundProfile
import dev.flippad.data.FlipPadSettings
import dev.flippad.data.GamepadGyroMode
import dev.flippad.data.GyroActivationMode
import dev.flippad.data.RacingGyroPreset
import dev.flippad.data.UpdateMode
import dev.flippad.data.applyRacingGyroPreset
import dev.flippad.domain.TargetOs
import dev.flippad.sensors.GyroFilterMode
import dev.flippad.sensors.GyroSpace
import dev.flippad.sensors.MotionEngine
import dev.flippad.sensors.SteeringCurveType
import dev.flippad.sensors.SteeringPlaneMode
import dev.flippad.sensors.TiltFilterMode
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.CeramicRotaryDial
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.OledBracketBox
import dev.flippad.ui.components.OledCavity
import dev.flippad.ui.components.OledDotProgressBar
import dev.flippad.ui.components.SegmentedHardwareTabs
import dev.flippad.ui.components.SilkscreenRule
import dev.flippad.ui.components.SteelFootswitch
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.RedHatMonoFamily
import dev.flippad.updater.ReleaseAssets
import dev.flippad.updater.UpdateState
import dev.flippad.updater.isSafeReleaseUrl
import java.util.Locale

/**
 * Dedicated `meris lvx` instrument Settings screen reachable from the top bar on every page.
 * Holds ALL preferences: Gyro & Racing Wheel tuning, Pointer/Input, Sound & Display, and App Updates.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: FlipPadSettings,
    sensorKind: MotionEngine.SensorKind,
    sensorHealth: MotionEngine.SensorHealth,
    airMouseAvailable: Boolean,
    tiltSteeringAvailable: Boolean,
    updateState: UpdateState,
    onBack: () -> Unit,
    onUpdateSettings: ((FlipPadSettings) -> FlipPadSettings) -> Unit,
    onCalibrateGyro: () -> Unit,
    onResetGyroBias: () -> Unit,
    onChangeGamepadGyroMode: (GamepadGyroMode) -> Unit,
    onPreviewSound: (SwitchSoundProfile) -> Unit,
    onTriggerOledDim: () -> Unit,
    onSetUpdateMode: (UpdateMode) -> Unit,
    onCheckForUpdates: () -> Unit,
    onDownloadAndInstallUpdate: () -> Unit,
    onCancelUpdate: () -> Unit,
    onInstallReadyUpdate: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    var categoryIndex by remember { mutableIntStateOf(0) }
    var advancedGyroExpanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        // Header + category tab rail
        CeramicPanel(
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TactileButton(
                        label = "BACK",
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        onClick = onBack,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 40.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.width(84.dp),
                    )
                    Text(
                        text = "settings",
                        color = FlipPadColors.InkPrimary,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Light,
                        fontSize = 24.sp,
                        letterSpacing = (-0.4).sp,
                    )
                }
                MicroBadge(
                    text = "v${BuildConfig.VERSION_NAME}",
                    textColor = FlipPadColors.InkSecondary,
                )
            }
            Spacer(Modifier.height(8.dp))
            SegmentedHardwareTabs(
                items = listOf("GYRO", "INPUT", "AUDIO", "UPDATE"),
                selectedIndex = categoryIndex,
                onSelect = { categoryIndex = it },
                hapticsEnabled = settings.hapticsEnabled,
                height = 42.dp,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ChannelSpacer(5.dp)

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            when (categoryIndex) {
                0 -> GyroSettingsSection(
                    settings = settings,
                    sensorKind = sensorKind,
                    sensorHealth = sensorHealth,
                    airMouseAvailable = airMouseAvailable,
                    tiltSteeringAvailable = tiltSteeringAvailable,
                    advancedExpanded = advancedGyroExpanded,
                    onToggleAdvanced = { advancedGyroExpanded = !advancedGyroExpanded },
                    onUpdateSettings = onUpdateSettings,
                    onCalibrateGyro = onCalibrateGyro,
                    onResetGyroBias = onResetGyroBias,
                    onChangeGamepadGyroMode = onChangeGamepadGyroMode,
                )

                1 -> InputSettingsSection(
                    settings = settings,
                    onUpdateSettings = onUpdateSettings,
                )

                2 -> AudioDisplaySettingsSection(
                    settings = settings,
                    onUpdateSettings = onUpdateSettings,
                    onPreviewSound = onPreviewSound,
                    onTriggerOledDim = onTriggerOledDim,
                )

                3 -> AppUpdatesCard(
                    settings = settings,
                    updateState = updateState,
                    onSetUpdateMode = onSetUpdateMode,
                    onCheckForUpdates = onCheckForUpdates,
                    onDownloadAndInstallUpdate = onDownloadAndInstallUpdate,
                    onCancelUpdate = onCancelUpdate,
                    onInstallReadyUpdate = onInstallReadyUpdate,
                    onOpenInstallPermission = onOpenInstallPermission,
                    onOpenReleaseUrl = { url ->
                        if (isSafeReleaseUrl(url)) {
                            runCatching { uriHandler.openUri(url) }
                                .onFailure { onShowMessage("Could not open browser") }
                        } else {
                            onShowMessage("Blocked untrusted release URL")
                        }
                    },
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GyroSettingsSection(
    settings: FlipPadSettings,
    sensorKind: MotionEngine.SensorKind,
    sensorHealth: MotionEngine.SensorHealth,
    airMouseAvailable: Boolean,
    tiltSteeringAvailable: Boolean,
    advancedExpanded: Boolean,
    onToggleAdvanced: () -> Unit,
    onUpdateSettings: ((FlipPadSettings) -> FlipPadSettings) -> Unit,
    onCalibrateGyro: () -> Unit,
    onResetGyroBias: () -> Unit,
    onChangeGamepadGyroMode: (GamepadGyroMode) -> Unit,
) {
    // Recessed OLED sensor telemetry header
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
            Column {
                Text(
                    text = "motion engine",
                    color = FlipPadColors.OledInk,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.Light,
                    fontSize = 18.sp,
                )
                Text(
                    text = "double-tap any dial to reset default",
                    color = FlipPadColors.OledMicro,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                OledBracketBox(
                    text = sensorKind.label,
                    textColor = if (sensorKind == MotionEngine.SensorKind.NONE) FlipPadColors.StatusErrOled else FlipPadColors.StatusCyanOled,
                )
                OledBracketBox(
                    text = sensorHealth.label,
                    textColor = when (sensorHealth) {
                        MotionEngine.SensorHealth.OK -> FlipPadColors.StatusOkOled
                        MotionEngine.SensorHealth.CALIBRATING,
                        MotionEngine.SensorHealth.UNRELIABLE,
                        -> FlipPadColors.StatusWarnOled
                        MotionEngine.SensorHealth.NO_SENSOR,
                        MotionEngine.SensorHealth.REGISTER_FAILED,
                        MotionEngine.SensorHealth.NO_DATA,
                        -> FlipPadColors.StatusErrOled
                    },
                )
            }
        }
    }

    if (!airMouseAvailable && !tiltSteeringAvailable) {
        CeramicPanel(title = "motion sensor") {
            Text(
                text = "No motion sensor detected on this device — use the touchpad and virtual thumbsticks.",
                color = FlipPadColors.InkSecondary,
                fontFamily = HankenGroteskFamily,
                fontSize = 13.sp,
            )
        }
        return
    }

    if (airMouseAvailable) {
        CeramicPanel(title = "air mouse gyro") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CeramicRotaryDial(
                    label = "gyro sens",
                    value = settings.gyroSensitivity,
                    valueRange = 0.2f..5.0f,
                    defaultValue = 1.2f,
                    valueText = "${String.format(Locale.US, "%.1f", settings.gyroSensitivity)}×",
                    onValueChange = { v -> onUpdateSettings { it.copy(gyroSensitivity = v) } },
                    hapticsEnabled = settings.hapticsEnabled,
                )
                CeramicRotaryDial(
                    label = "deadzone",
                    value = settings.gyroDeadzone,
                    valueRange = 0.0f..10.0f,
                    defaultValue = 1.5f,
                    valueText = "${String.format(Locale.US, "%.1f", settings.gyroDeadzone)}°/s",
                    onValueChange = { v -> onUpdateSettings { it.copy(gyroDeadzone = v) } },
                    hapticsEnabled = settings.hapticsEnabled,
                )
                CeramicRotaryDial(
                    label = "accel",
                    value = settings.gyroAccel,
                    valueRange = 1.0f..3.0f,
                    defaultValue = 1.0f,
                    valueText = if (settings.gyroAccel <= 1.05f) "OFF" else "${String.format(Locale.US, "%.2f", settings.gyroAccel)}×",
                    onValueChange = { v -> onUpdateSettings { it.copy(gyroAccel = v) } },
                    hapticsEnabled = settings.hapticsEnabled,
                )
            }
            Spacer(Modifier.height(8.dp))
            SettingSwitchRow(
                label = "Invert Gyro X",
                checked = settings.gyroInvertX,
                onCheckedChange = { c -> onUpdateSettings { it.copy(gyroInvertX = c) } },
            )
            SettingSwitchRow(
                label = "Invert Gyro Y",
                checked = settings.gyroInvertY,
                onCheckedChange = { c -> onUpdateSettings { it.copy(gyroInvertY = c) } },
            )
            Spacer(Modifier.height(8.dp))
            SilkscreenRule(label = if (sensorKind == MotionEngine.SensorKind.GYROSCOPE) "calibrate (hold still)" else "recenter")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                SteelFootswitch(
                    label = if (sensorKind == MotionEngine.SensorKind.GYROSCOPE) "calibrate" else "recenter",
                    onClick = onCalibrateGyro,
                    hapticsEnabled = settings.hapticsEnabled,
                    switchSize = 52.dp,
                )
            }
        }
    } else {
        CeramicPanel(title = "air mouse gyro") {
            Text(
                text = "Tilt-only sensor detected — Air-Mouse is unavailable. Use Touchpad for cursor movement.",
                color = FlipPadColors.StatusWarnCeramic,
                fontFamily = HankenGroteskFamily,
                fontSize = 12.5.sp,
            )
        }
    }

    if (tiltSteeringAvailable) {
        CeramicPanel(
            title = "racing wheel & tilt",
            trailing = {
                MicroBadge(
                    text = settings.racingGyroPreset.label.uppercase(),
                    textColor = FlipPadColors.AmberInkCeramic,
                )
            },
        ) {
            SilkscreenRule(label = "racing presets")
            Spacer(Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                listOf(
                    RacingGyroPreset.SIM,
                    RacingGyroPreset.GT_FORZA,
                    RacingGyroPreset.F1,
                    RacingGyroPreset.ARCADE_KART,
                    RacingGyroPreset.DRIFT,
                    RacingGyroPreset.TRUCK,
                    RacingGyroPreset.BED_FLAT,
                ).forEach { preset ->
                    val selected = settings.racingGyroPreset == preset
                    Box(
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) FlipPadColors.InkPrimary else FlipPadColors.CeramicHi)
                            .border(
                                1.dp,
                                if (selected) FlipPadColors.InkPrimary else FlipPadColors.HairlineRule,
                                RoundedCornerShape(6.dp),
                            )
                            .clickable { onUpdateSettings { applyRacingGyroPreset(it, preset) } }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = preset.label.uppercase(),
                            color = if (selected) FlipPadColors.OledInk else FlipPadColors.InkPrimary,
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            SettingSwitchRow(
                label = "Invert Steering",
                checked = settings.tiltInvertSteer,
                onCheckedChange = { c -> onUpdateSettings { it.copy(tiltInvertSteer = c) } },
            )

            Spacer(Modifier.height(6.dp))
            SilkscreenRule(label = "steering plane")
            Spacer(Modifier.height(6.dp))
            SegmentedHardwareTabs(
                items = SteeringPlaneMode.entries.map { it.label },
                selectedIndex = settings.tiltSteeringPlane.ordinal,
                onSelect = { idx ->
                    onUpdateSettings {
                        it.copy(
                            tiltSteeringPlane = SteeringPlaneMode.entries[idx],
                            racingGyroPreset = RacingGyroPreset.CUSTOM,
                        )
                    }
                },
                hapticsEnabled = settings.hapticsEnabled,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(8.dp))
            SilkscreenRule(label = "tilt filter")
            Spacer(Modifier.height(6.dp))
            SegmentedHardwareTabs(
                items = TiltFilterMode.entries.map { it.label },
                selectedIndex = settings.tiltFilterMode.ordinal,
                onSelect = { idx ->
                    onUpdateSettings {
                        it.copy(
                            tiltFilterMode = TiltFilterMode.entries[idx],
                            racingGyroPreset = RacingGyroPreset.CUSTOM,
                        )
                    }
                },
                hapticsEnabled = settings.hapticsEnabled,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(8.dp))
            SilkscreenRule(label = "curve type")
            Spacer(Modifier.height(6.dp))
            SegmentedHardwareTabs(
                items = SteeringCurveType.entries.map { it.label },
                selectedIndex = settings.tiltCurveType.ordinal,
                onSelect = { idx ->
                    onUpdateSettings {
                        it.copy(
                            tiltCurveType = SteeringCurveType.entries[idx],
                            racingGyroPreset = RacingGyroPreset.CUSTOM,
                        )
                    }
                },
                hapticsEnabled = settings.hapticsEnabled,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(12.dp))
            SilkscreenRule(label = "tuning dials")
            Spacer(Modifier.height(10.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CeramicRotaryDial(
                    label = "max angle",
                    value = settings.tiltMaxAngleDeg,
                    valueRange = 15f..90f,
                    defaultValue = 42f,
                    valueText = "${settings.tiltMaxAngleDeg.toInt()}°",
                    onValueChange = { v ->
                        onUpdateSettings { it.copy(tiltMaxAngleDeg = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                )
                CeramicRotaryDial(
                    label = "deadzone",
                    value = settings.tiltDeadzoneDeg,
                    valueRange = 0f..15f,
                    defaultValue = 0.6f,
                    valueText = "${String.format(Locale.US, "%.1f", settings.tiltDeadzoneDeg)}°",
                    onValueChange = { v ->
                        onUpdateSettings { it.copy(tiltDeadzoneDeg = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                )
                if (settings.tiltCurveType != SteeringCurveType.LINEAR) {
                    CeramicRotaryDial(
                        label = "curve exp",
                        value = settings.tiltExponent,
                        valueRange = 0.5f..3.0f,
                        defaultValue = 1.25f,
                        valueText = String.format(Locale.US, "%.2f", settings.tiltExponent),
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltExponent = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                }
                if (settings.tiltFilterMode == TiltFilterMode.GYRO_ONE_EURO) {
                    CeramicRotaryDial(
                        label = "1€ beta",
                        value = settings.tiltBeta,
                        valueRange = 0.0f..0.40f,
                        defaultValue = 0.12f,
                        valueText = String.format(Locale.US, "%.2f", settings.tiltBeta),
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltBeta = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                    CeramicRotaryDial(
                        label = "1€ cutoff",
                        value = settings.tiltMinCutoffHz,
                        valueRange = 0.5f..8.0f,
                        defaultValue = 1.8f,
                        valueText = "${String.format(Locale.US, "%.1f", settings.tiltMinCutoffHz)} Hz",
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltMinCutoffHz = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                }
                if (settings.tiltFilterMode != TiltFilterMode.RAW) {
                    CeramicRotaryDial(
                        label = "rtc boost",
                        value = settings.tiltRtcBoost,
                        valueRange = 1.0f..3.0f,
                        defaultValue = 1.8f,
                        valueText = "${String.format(Locale.US, "%.1f", settings.tiltRtcBoost)}×",
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltRtcBoost = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                }
                if (settings.tiltSteeringPlane == SteeringPlaneMode.GRAVITY_HYBRID) {
                    CeramicRotaryDial(
                        label = "grav τ",
                        value = settings.tiltAnchorTauGSec,
                        valueRange = 0.4f..3.0f,
                        defaultValue = 1.2f,
                        valueText = "${String.format(Locale.US, "%.1f", settings.tiltAnchorTauGSec)} s",
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltAnchorTauGSec = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                }
                if (settings.tiltNotchEnabled) {
                    CeramicRotaryDial(
                        label = "notch freq",
                        value = settings.tiltNotchFreqHz,
                        valueRange = 15f..40f,
                        defaultValue = 25f,
                        valueText = "${settings.tiltNotchFreqHz.toInt()} Hz",
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltNotchFreqHz = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                }
                CeramicRotaryDial(
                    label = "anti-dz",
                    value = settings.tiltAntiDeadzone,
                    valueRange = 0f..0.45f,
                    defaultValue = 0f,
                    valueText = "${(settings.tiltAntiDeadzone * 100).toInt()}%",
                    peakDotAmber = true,
                    onValueChange = { v ->
                        onUpdateSettings { it.copy(tiltAntiDeadzone = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                )
            }

            Spacer(Modifier.height(6.dp))
            SettingSwitchRow(
                label = "Vibration / Tap Notch Filter",
                checked = settings.tiltNotchEnabled,
                onCheckedChange = { c ->
                    onUpdateSettings { it.copy(tiltNotchEnabled = c, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Keep Anti-DZ at 0% for BT HID, ViGEm/XInput & DSU analog steering. Only raise (5–22%) for legacy games or keyboard A/D fallback.",
                color = FlipPadColors.InkSecondary,
                fontFamily = HankenGroteskFamily,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
            )
        }
    }

    // Collapsible Advanced Gyro & DSU Module
    CeramicPanel(
        title = "advanced gyro & dsu",
        trailing = {
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .semantics {
                        role = Role.Button
                        stateDescription = if (advancedExpanded) "Expanded" else "Collapsed"
                    }
                    .clickable(role = Role.Button, onClick = onToggleAdvanced)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = if (advancedExpanded) "hide" else "expand",
                    color = FlipPadColors.AmberInkCeramic,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.5.sp,
                )
                Icon(
                    imageVector = if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = FlipPadColors.AmberInkCeramic,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
    ) {
        if (!advancedExpanded) {
            Text(
                text = "${settings.gamepadGyroMode.label} • ${settings.gyroSpace.name} • ${settings.gyroFilterMode.name} • DSU ${if (settings.dsuStreamEnabled) "ON" else "OFF"}",
                color = FlipPadColors.InkSecondary,
                fontFamily = RedHatMonoFamily,
                fontSize = 10.5.sp,
            )
        }
        AnimatedVisibility(visible = advancedExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SilkscreenRule(label = "gamepad gyro mode")
                SegmentedHardwareTabs(
                    items = listOf("OFF", "MOUSE", "R-STK", "TILT"),
                    selectedIndex = settings.gamepadGyroMode.ordinal,
                    onSelect = { idx -> onChangeGamepadGyroMode(GamepadGyroMode.entries[idx]) },
                    hapticsEnabled = settings.hapticsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )

                SilkscreenRule(label = "activation gate")
                SegmentedHardwareTabs(
                    items = listOf("TOGGLE", "L2", "R2", "L2/R2"),
                    selectedIndex = settings.gyroActivationMode.ordinal,
                    onSelect = { idx ->
                        onUpdateSettings { it.copy(gyroActivationMode = GyroActivationMode.entries[idx]) }
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )

                SilkscreenRule(label = "gyro space")
                SegmentedHardwareTabs(
                    items = listOf("PLAYER", "LOCAL", "WORLD"),
                    selectedIndex = settings.gyroSpace.ordinal,
                    onSelect = { idx ->
                        onUpdateSettings { it.copy(gyroSpace = GyroSpace.entries[idx]) }
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )

                SilkscreenRule(label = "filter mode")
                SegmentedHardwareTabs(
                    items = listOf("ISO", "1€", "TIERED", "RAW"),
                    selectedIndex = settings.gyroFilterMode.ordinal,
                    onSelect = { idx ->
                        onUpdateSettings { it.copy(gyroFilterMode = GyroFilterMode.entries[idx]) }
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(4.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CeramicRotaryDial(
                        label = "v-scale",
                        value = settings.gyroVerticalScale,
                        valueRange = 0.4f..1.6f,
                        defaultValue = 0.89f,
                        valueText = "${String.format(Locale.US, "%.2f", settings.gyroVerticalScale)}×",
                        onValueChange = { v -> onUpdateSettings { it.copy(gyroVerticalScale = v) } },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                    if (settings.gyroFilterMode == GyroFilterMode.TIERED_JSM) {
                        CeramicRotaryDial(
                            label = "smooth",
                            value = settings.gyroSmoothThresholdDps,
                            valueRange = 0f..40f,
                            defaultValue = 4.0f,
                            valueText = "${String.format(Locale.US, "%.1f", settings.gyroSmoothThresholdDps)}°/s",
                            onValueChange = { v -> onUpdateSettings { it.copy(gyroSmoothThresholdDps = v) } },
                            hapticsEnabled = settings.hapticsEnabled,
                        )
                    }
                    CeramicRotaryDial(
                        label = "lead comp",
                        value = settings.gyroLeadCompMs,
                        valueRange = 0f..20f,
                        defaultValue = 0f,
                        valueText = if (settings.gyroLeadCompMs < 0.5f) "OFF" else "${settings.gyroLeadCompMs.toInt()} ms",
                        onValueChange = { v -> onUpdateSettings { it.copy(gyroLeadCompMs = v) } },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                    CeramicRotaryDial(
                        label = "trig damp",
                        value = settings.gyroTriggerDampening,
                        valueRange = 0f..0.9f,
                        defaultValue = 0.35f,
                        valueText = if (settings.gyroTriggerDampening < 0.01f) "OFF" else "${(settings.gyroTriggerDampening * 100).toInt()}%",
                        onValueChange = { v -> onUpdateSettings { it.copy(gyroTriggerDampening = v) } },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                }

                SettingSwitchRow(
                    label = "Click-Freeze Anti-Shake",
                    checked = settings.gyroClickFreeze,
                    onCheckedChange = { c -> onUpdateSettings { it.copy(gyroClickFreeze = c) } },
                )
                SettingSwitchRow(
                    label = "Auto-Sleep When Flat",
                    checked = settings.gyroAutoSleepFlat,
                    onCheckedChange = { c -> onUpdateSettings { it.copy(gyroAutoSleepFlat = c) } },
                )

                // Recessed OLED saved bias readout + reset button
                OledCavity(
                    cornerRadius = 8.dp,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "SAVED BIAS (°/s)",
                                color = FlipPadColors.OledMicro,
                                fontFamily = RedHatMonoFamily,
                                fontSize = 10.5.sp,
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "X %.2f  Y %.2f  Z %.2f",
                                    settings.gyroBiasX,
                                    settings.gyroBiasY,
                                    settings.gyroBiasZ,
                                ),
                                color = FlipPadColors.StatusCyanOled,
                                fontFamily = RedHatMonoFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 11.sp,
                            )
                        }
                        TactileButton(
                            label = "RESET",
                            onClick = onResetGyroBias,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 38.dp,
                            fontSize = 10.5.sp,
                            modifier = Modifier.width(74.dp),
                        )
                    }
                }

                SettingSwitchRow(
                    label = "DSU Motion Stream (:26760)",
                    checked = settings.dsuStreamEnabled,
                    onCheckedChange = { c -> onUpdateSettings { it.copy(dsuStreamEnabled = c) } },
                )
                Text(
                    text = "Streams raw gyro/accel over Wi-Fi or USB to PC companion (:26760) for Cemu, Dolphin, Ryujinx & RPCS3.",
                    color = FlipPadColors.InkSecondary,
                    fontFamily = HankenGroteskFamily,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InputSettingsSection(
    settings: FlipPadSettings,
    onUpdateSettings: ((FlipPadSettings) -> FlipPadSettings) -> Unit,
) {
    CeramicPanel(title = "target os & mappings") {
        SegmentedHardwareTabs(
            items = listOf("WIN", "LINUX", "MAC"),
            selectedIndex = settings.targetOs.ordinal,
            onSelect = { idx -> onUpdateSettings { it.copy(targetOs = TargetOs.entries[idx]) } },
            hapticsEnabled = settings.hapticsEnabled,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        SettingSwitchRow(
            label = "Switch Swap A↔B / X↔Y",
            checked = settings.switchSwapFaceButtons,
            onCheckedChange = { c -> onUpdateSettings { it.copy(switchSwapFaceButtons = c) } },
        )
    }

    CeramicPanel(title = "pointer & timing dials") {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CeramicRotaryDial(
                label = "pointer sens",
                value = settings.pointerSensitivity,
                valueRange = 0.4f..4.0f,
                defaultValue = 1.4f,
                valueText = "${String.format(Locale.US, "%.1f", settings.pointerSensitivity)}×",
                onValueChange = { v -> onUpdateSettings { it.copy(pointerSensitivity = v) } },
                hapticsEnabled = settings.hapticsEnabled,
            )
            CeramicRotaryDial(
                label = "scroll sens",
                value = settings.scrollSensitivity,
                valueRange = 0.4f..3.5f,
                defaultValue = 1.0f,
                valueText = "${String.format(Locale.US, "%.1f", settings.scrollSensitivity)}×",
                onValueChange = { v -> onUpdateSettings { it.copy(scrollSensitivity = v) } },
                hapticsEnabled = settings.hapticsEnabled,
            )
            CeramicRotaryDial(
                label = "chord window",
                value = settings.chordIntervalMs.toFloat(),
                valueRange = 0f..100f,
                defaultValue = 12f,
                valueText = "${settings.chordIntervalMs} ms",
                onValueChange = { v -> onUpdateSettings { it.copy(chordIntervalMs = v.toLong()) } },
                hapticsEnabled = settings.hapticsEnabled,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioDisplaySettingsSection(
    settings: FlipPadSettings,
    onUpdateSettings: ((FlipPadSettings) -> FlipPadSettings) -> Unit,
    onPreviewSound: (SwitchSoundProfile) -> Unit,
    onTriggerOledDim: () -> Unit,
) {
    CeramicPanel(title = "mechanical sound profile") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SwitchSoundProfile.entries.forEach { profile ->
                val selected = settings.soundProfile == profile
                Box(
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) FlipPadColors.InkPrimary else FlipPadColors.CeramicHi)
                        .border(
                            1.dp,
                            if (selected) FlipPadColors.InkPrimary else FlipPadColors.HairlineRule,
                            RoundedCornerShape(6.dp),
                        )
                        .clickable {
                            onUpdateSettings { it.copy(soundProfile = profile) }
                            onPreviewSound(profile)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = profile.label.uppercase(),
                        color = if (selected) FlipPadColors.OledInk else FlipPadColors.InkPrimary,
                        fontFamily = RedHatMonoFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 10.5.sp,
                    )
                }
            }
        }
    }

    CeramicPanel(title = "feedback & display") {
        SettingSwitchRow(
            label = "Haptic Feedback",
            checked = settings.hapticsEnabled,
            onCheckedChange = { c -> onUpdateSettings { it.copy(hapticsEnabled = c) } },
        )
        SettingSwitchRow(
            label = "Keep Screen On",
            checked = settings.keepScreenOn,
            onCheckedChange = { c -> onUpdateSettings { it.copy(keepScreenOn = c) } },
        )
        Spacer(Modifier.height(10.dp))
        SilkscreenRule(label = "night mode")
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            SteelFootswitch(
                label = "oled dim",
                onClick = onTriggerOledDim,
                hapticsEnabled = settings.hapticsEnabled,
                switchSize = 52.dp,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Dims screen for dark-room play. Double-tap anywhere to wake.",
            color = FlipPadColors.InkSecondary,
            fontFamily = HankenGroteskFamily,
            fontSize = 11.5.sp,
        )
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = FlipPadColors.InkPrimary,
            fontFamily = HankenGroteskFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = FlipPadColors.AmberFillCeramic,
                uncheckedThumbColor = FlipPadColors.InkMuted,
                uncheckedTrackColor = FlipPadColors.CeramicWell,
                uncheckedBorderColor = FlipPadColors.HairlineRule,
            ),
        )
    }
}

@Composable
private fun AppUpdatesCard(
    settings: FlipPadSettings,
    updateState: UpdateState,
    onSetUpdateMode: (UpdateMode) -> Unit,
    onCheckForUpdates: () -> Unit,
    onDownloadAndInstallUpdate: () -> Unit,
    onCancelUpdate: () -> Unit,
    onInstallReadyUpdate: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
) {
    val badgeText: String
    val badgeColor: Color
    when (updateState) {
        UpdateState.Idle -> {
            badgeText = "v${BuildConfig.VERSION_NAME}"
            badgeColor = FlipPadColors.InkMuted
        }
        UpdateState.Checking -> {
            badgeText = "CHECKING"
            badgeColor = FlipPadColors.StatusWarnCeramic
        }
        is UpdateState.UpToDate -> {
            badgeText = "UP TO DATE"
            badgeColor = FlipPadColors.StatusOkCeramic
        }
        is UpdateState.Available -> {
            badgeText = "v${updateState.release.version}"
            badgeColor = FlipPadColors.AmberInkCeramic
        }
        is UpdateState.Downloading -> {
            val pct = updateState.progress?.let { (it * 100f).toInt().coerceIn(0, 100) }
            badgeText = if (pct != null) "DL $pct%" else "DL..."
            badgeColor = FlipPadColors.StatusCyanCeramic
        }
        is UpdateState.Verifying -> {
            badgeText = "VERIFYING"
            badgeColor = FlipPadColors.StatusCyanCeramic
        }
        is UpdateState.Countdown -> {
            badgeText = "${updateState.secondsRemaining}s"
            badgeColor = FlipPadColors.StatusOkCeramic
        }
        is UpdateState.Ready -> {
            badgeText = "READY"
            badgeColor = FlipPadColors.StatusOkCeramic
        }
        is UpdateState.NeedsPermission -> {
            badgeText = "ALLOW"
            badgeColor = FlipPadColors.StatusWarnCeramic
        }
        is UpdateState.Error -> {
            badgeText = "ERROR"
            badgeColor = FlipPadColors.StatusErrCeramic
        }
    }

    val modeDescription = when (settings.updateMode) {
        UpdateMode.AUTO_INSTALL ->
            "On app open, downloads & opens the update prompt automatically with a Cancel button."
        UpdateMode.NOTIFY_ONLY ->
            "Checks up to once every 24h on app open and notifies when a newer release exists."
        UpdateMode.MANUAL ->
            "No automatic network checks. Only checks when you tap Check for Updates."
    }

    val isBusy = updateState is UpdateState.Checking ||
        updateState is UpdateState.Downloading ||
        updateState is UpdateState.Verifying ||
        updateState is UpdateState.Countdown

    val activeRelease: ReleaseAssets? = when (updateState) {
        is UpdateState.Available -> updateState.release
        is UpdateState.Downloading -> updateState.release
        is UpdateState.Verifying -> updateState.release
        is UpdateState.Countdown -> updateState.release
        is UpdateState.Ready -> updateState.release
        is UpdateState.NeedsPermission -> updateState.release
        is UpdateState.Error -> updateState.release
        UpdateState.Idle, UpdateState.Checking, is UpdateState.UpToDate -> null
    }

    CeramicPanel(
        title = "app updates",
        trailing = { MicroBadge(text = badgeText, textColor = badgeColor) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Current: v${BuildConfig.VERSION_NAME}",
                color = FlipPadColors.InkPrimary,
                fontFamily = RedHatMonoFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.5.sp,
            )
            if (settings.lastUpdateCheckMs > 0L) {
                Text(
                    text = formatLastCheckedSettings(settings.lastUpdateCheckMs),
                    color = FlipPadColors.InkMuted,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        SilkscreenRule(label = "update mode")
        Spacer(Modifier.height(6.dp))
        SegmentedHardwareTabs(
            items = listOf("AUTO", "NOTIFY", "MANUAL"),
            selectedIndex = settings.updateMode.ordinal,
            onSelect = { idx -> onSetUpdateMode(UpdateMode.entries[idx]) },
            hapticsEnabled = settings.hapticsEnabled,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = modeDescription,
            color = FlipPadColors.InkSecondary,
            fontFamily = HankenGroteskFamily,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )

        if (updateState is UpdateState.Downloading) {
            Spacer(Modifier.height(10.dp))
            OledDotProgressBar(
                progress = updateState.progress,
                fillColor = FlipPadColors.StatusCyanOled,
            )
            Spacer(Modifier.height(4.dp))
            val dlText = if (updateState.totalBytes > 0L) {
                "Downloading v${updateState.release.version}: ${formatMbSettings(updateState.bytesDownloaded)} / ${formatMbSettings(updateState.totalBytes)}"
            } else {
                "Downloading v${updateState.release.version}: ${formatMbSettings(updateState.bytesDownloaded)}"
            }
            Text(
                text = dlText,
                color = FlipPadColors.StatusCyanCeramic,
                fontFamily = RedHatMonoFamily,
                fontSize = 10.5.sp,
            )
        }

        if (updateState is UpdateState.Verifying) {
            Spacer(Modifier.height(10.dp))
            OledDotProgressBar(
                progress = null,
                fillColor = FlipPadColors.OledAmber,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Verifying SHA-256 checksum & APK package info…",
                color = FlipPadColors.StatusWarnCeramic,
                fontFamily = RedHatMonoFamily,
                fontSize = 10.5.sp,
            )
        }

        if (updateState is UpdateState.Countdown) {
            Spacer(Modifier.height(10.dp))
            OledDotProgressBar(
                progress = 1f,
                fillColor = FlipPadColors.StatusOkOled,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Opening installer for v${updateState.release.version} in ${updateState.secondsRemaining}s…",
                color = FlipPadColors.StatusOkCeramic,
                fontFamily = RedHatMonoFamily,
                fontSize = 10.5.sp,
            )
        }

        if (updateState is UpdateState.NeedsPermission) {
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FlipPadColors.AmberWashCeramic, RoundedCornerShape(6.dp))
                    .border(1.dp, FlipPadColors.AmberInkCeramic.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                    .padding(10.dp),
            ) {
                Text(
                    text = "Allow \"Install unknown apps\" for FlipPad once to install v${updateState.release.version}. Return here afterwards to continue.",
                    color = FlipPadColors.AmberInkCeramic,
                    fontFamily = HankenGroteskFamily,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }

        if (updateState is UpdateState.Error) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FlipPadColors.StatusErrWashCeramic, RoundedCornerShape(6.dp))
                    .border(1.dp, FlipPadColors.StatusErrCeramic.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = "Update error",
                    tint = FlipPadColors.StatusErrCeramic,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = updateState.message,
                    color = FlipPadColors.StatusErrCeramic,
                    fontFamily = HankenGroteskFamily,
                    fontSize = 12.sp,
                )
            }
        }

        if (activeRelease != null && (updateState is UpdateState.Available || updateState is UpdateState.Ready || updateState is UpdateState.NeedsPermission)) {
            Spacer(Modifier.height(10.dp))
            OledCavity(
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "RELEASE v${activeRelease.version}",
                            color = FlipPadColors.OledAmber,
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.sp,
                        )
                        if (activeRelease.apkSize > 0L) {
                            Text(
                                text = formatMbSettings(activeRelease.apkSize),
                                color = FlipPadColors.OledMicro,
                                fontFamily = RedHatMonoFamily,
                                fontSize = 10.5.sp,
                            )
                        }
                    }
                    if (activeRelease.releaseNotes.isNotBlank()) {
                        Text(
                            text = activeRelease.releaseNotes,
                            color = FlipPadColors.OledInkSecondary,
                            fontFamily = RedHatMonoFamily,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (isSafeReleaseUrl(activeRelease.releaseUrl)) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { role = Role.Button }
                                .clickable(role = Role.Button) { onOpenReleaseUrl(activeRelease.releaseUrl) }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = FlipPadColors.StatusCyanOled,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "View release on GitHub",
                                color = FlipPadColors.StatusCyanOled,
                                fontFamily = RedHatMonoFamily,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TactileButton(
                label = if (updateState is UpdateState.Checking) "CHECKING…" else "CHECK",
                icon = Icons.Rounded.Refresh,
                onClick = onCheckForUpdates,
                enabled = !isBusy,
                hapticsEnabled = settings.hapticsEnabled,
                height = 44.dp,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f),
            )
            when (updateState) {
                is UpdateState.Available -> {
                    TactileButton(
                        label = "UPDATE",
                        icon = Icons.Rounded.SystemUpdate,
                        enamelFill = true,
                        onClick = onDownloadAndInstallUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 44.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                is UpdateState.Error -> if (updateState.release != null) {
                    TactileButton(
                        label = "RETRY",
                        icon = Icons.Rounded.SystemUpdate,
                        enamelFill = true,
                        onClick = onDownloadAndInstallUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 44.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                is UpdateState.Ready -> {
                    TactileButton(
                        label = "INSTALL",
                        icon = Icons.Rounded.SystemUpdate,
                        enamelFill = true,
                        onClick = onInstallReadyUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 44.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                is UpdateState.Downloading,
                is UpdateState.Verifying,
                is UpdateState.Countdown,
                -> {
                    TactileButton(
                        label = "CANCEL",
                        active = true,
                        onClick = onCancelUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 44.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                is UpdateState.NeedsPermission -> {
                    TactileButton(
                        label = "CANCEL",
                        onClick = onCancelUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 44.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(0.75f),
                    )
                    TactileButton(
                        label = "ALLOW",
                        enamelFill = true,
                        onClick = onOpenInstallPermission,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 44.dp,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1.1f),
                    )
                }
                else -> Unit
            }
        }
        if (updateState is UpdateState.Available || updateState is UpdateState.Ready) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "SHA-256 verified before install. Android shows a 1-tap system Update prompt.",
                color = FlipPadColors.InkSecondary,
                fontFamily = HankenGroteskFamily,
                fontSize = 11.sp,
            )
        }
    }
}

private fun formatMbSettings(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

private fun formatLastCheckedSettings(lastMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - lastMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "Checked just now"
        diffSec < 3600L -> "Checked ${diffSec / 60L}m ago"
        diffSec < 86_400L -> "Checked ${diffSec / 3600L}h ago"
        else -> "Checked ${diffSec / 86_400L}d ago"
    }
}
