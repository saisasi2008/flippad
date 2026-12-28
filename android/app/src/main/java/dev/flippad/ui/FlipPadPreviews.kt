package dev.flippad.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import dev.flippad.bluetooth.HidDiagnostics
import dev.flippad.data.FlipPadSettings
import dev.flippad.data.GamepadControlId
import dev.flippad.data.GamepadGlyphStyle
import dev.flippad.data.GamepadGyroMode
import dev.flippad.data.GamepadLayoutPreset
import dev.flippad.data.GamepadLayoutPresets
import dev.flippad.domain.BondedHost
import dev.flippad.domain.BuiltInMacros
import dev.flippad.domain.LinkState
import dev.flippad.domain.MacroPreset
import dev.flippad.domain.TargetOs
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus
import dev.flippad.sensors.MotionEngine
import dev.flippad.transport.DiscoveredHost
import dev.flippad.ui.components.AnodizedChassisFrame
import dev.flippad.ui.components.BottomHardwareNav
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.FlipPadTab
import dev.flippad.ui.components.TopHardwareBar
import dev.flippad.ui.screens.DeckScreen
import dev.flippad.ui.screens.GamepadScreen
import dev.flippad.ui.screens.KeyboardScreen
import dev.flippad.ui.screens.LinkScreen
import dev.flippad.ui.screens.SettingsScreen
import dev.flippad.ui.screens.TouchpadScreen
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.FlipPadTheme
import dev.flippad.updater.UpdateState

@Composable
private fun PreviewChrome(
    selectedTab: FlipPadTab,
    transportShort: String = "USB",
    rttMs: Int? = 3,
    oledTitle: String = selectedTab.oledTitle,
    settingsOpen: Boolean = false,
    content: @Composable () -> Unit,
) {
    FlipPadTheme {
        AnodizedChassisFrame {
            Column(modifier = Modifier.fillMaxSize()) {
                TopHardwareBar(
                    transportShort = transportShort,
                    statusColor = FlipPadColors.StatusOkCeramic,
                    rttMs = rttMs,
                    batteryPercent = 84,
                    oledDimActive = false,
                    oledTitle = oledTitle,
                    settingsOpen = settingsOpen,
                    onTransportClick = {},
                    onSettingsClick = {},
                    onOledToggle = {},
                )
                ChannelSpacer()
                Box(modifier = Modifier.weight(1f)) { content() }
                ChannelSpacer()
                BottomHardwareNav(
                    selectedTab = selectedTab,
                    settingsOpen = settingsOpen,
                    onSelect = {},
                )
            }
        }
    }
}

@Preview(name = "PAD - meris lvx 360dp", widthDp = 360, heightDp = 772, showBackground = true)
@Composable
fun TouchpadScreenPreview() {
    PreviewChrome(selectedTab = FlipPadTab.PAD, transportShort = "BT", rttMs = null) {
        TouchpadScreen(
            pointerSensitivity = 1.4f,
            scrollSensitivity = 1.0f,
            gyroActive = false,
            gyroAvailable = true,
            hapticsEnabled = true,
            onMouseDelta = { _, _, _, _, _ -> },
            onButtonChange = { _, _ -> },
            onQuickClick = {},
            onZoomStep = {},
            onThreeFingerGesture = {},
            onToggleGyro = {},
            onCalibrateGyro = {},
            clutchActive = false,
            onClutchChange = {},
            tiltSteeringAvailable = true,
            sensorHealth = MotionEngine.SensorHealth.OK,
            sensorKind = MotionEngine.SensorKind.GYROSCOPE,
        )
    }
}

@Preview(name = "GAME RACING - meris lvx OLED", widthDp = 360, heightDp = 772, showBackground = true)
@Composable
fun GameRacingPreview() {
    PreviewChrome(selectedTab = FlipPadTab.GAME, transportShort = "USB", rttMs = 2, oledTitle = "gt / forza") {
        GamepadScreen(
            activeLayout = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.RACING, landscape = false),
            customLayouts = emptyList(),
            glyphStyle = GamepadGlyphStyle.XBOX,
            layoutPreset = GamepadLayoutPreset.RACING,
            editMode = false,
            selectedControlId = null,
            landscapeLocked = false,
            gyroEnabled = true,
            gyroAvailable = true,
            gamepadGyroMode = GamepadGyroMode.TILT_STEER,
            steeringAngle = 0.48f,
            steeringAngleDeg = 20.1f,
            racingPresetLabel = "gt / forza",
            tiltMaxAngleDeg = 42f,
            pointerSensitivity = 1.4f,
            scrollSensitivity = 1.0f,
            hapticsEnabled = true,
            onGamepadState = {},
            onControlPress = { _, _ -> },
            onTrackpadMouseDelta = { _, _, _, _ -> },
            onTrackpadTapClick = {},
            onChangeGlyph = {},
            onChangePreset = {},
            onLoadCustomLayout = {},
            onDeleteCustomLayout = {},
            onToggleLandscapeLock = {},
            onToggleGyro = {},
            onRecenterGyro = {},
            onToggleEditMode = {},
            onSelectControl = {},
            onUpdateControl = {},
            onToggleSnapToGrid = {},
            onMirrorLayout = {},
            onSaveCustomLayout = {},
            onResetLayout = {},
        )
    }
}

@Preview(name = "GAME STEAM - Landscape", widthDp = 772, heightDp = 360, showBackground = true)
@Composable
fun GameSteamLandscapePreview() {
    FlipPadTheme {
        AnodizedChassisFrame(showEngravedBadge = false) {
            GamepadScreen(
                activeLayout = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = true),
                customLayouts = emptyList(),
                glyphStyle = GamepadGlyphStyle.PLAYSTATION,
                layoutPreset = GamepadLayoutPreset.STEAM,
                editMode = false,
                selectedControlId = null,
                landscapeLocked = true,
                gyroEnabled = false,
                gyroAvailable = true,
                steeringAngle = 0f,
                pointerSensitivity = 1.4f,
                scrollSensitivity = 1.0f,
                hapticsEnabled = true,
                onGamepadState = {},
                onControlPress = { _, _ -> },
                onTrackpadMouseDelta = { _, _, _, _ -> },
                onTrackpadTapClick = {},
                onChangeGlyph = {},
                onChangePreset = {},
                onLoadCustomLayout = {},
                onDeleteCustomLayout = {},
                onToggleLandscapeLock = {},
                onToggleGyro = {},
                onRecenterGyro = {},
                onToggleEditMode = {},
                onSelectControl = {},
                onUpdateControl = {},
                onToggleSnapToGrid = {},
                onMirrorLayout = {},
                onSaveCustomLayout = {},
                onResetLayout = {},
            )
        }
    }
}

@Preview(name = "GAME EDIT MODE - 360dp", widthDp = 360, heightDp = 772, showBackground = true)
@Composable
fun GameEditModePreview() {
    PreviewChrome(selectedTab = FlipPadTab.GAME, transportShort = "USB", rttMs = 3) {
        GamepadScreen(
            activeLayout = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = false),
            customLayouts = emptyList(),
            glyphStyle = GamepadGlyphStyle.XBOX,
            layoutPreset = GamepadLayoutPreset.STEAM,
            editMode = true,
            selectedControlId = GamepadControlId.RIGHT_TRACKPAD,
            landscapeLocked = false,
            gyroEnabled = false,
            gyroAvailable = true,
            steeringAngle = 0f,
            pointerSensitivity = 1.4f,
            scrollSensitivity = 1.0f,
            hapticsEnabled = true,
            onGamepadState = {},
            onControlPress = { _, _ -> },
            onTrackpadMouseDelta = { _, _, _, _ -> },
            onTrackpadTapClick = {},
            onChangeGlyph = {},
            onChangePreset = {},
            onLoadCustomLayout = {},
            onDeleteCustomLayout = {},
            onToggleLandscapeLock = {},
            onToggleGyro = {},
            onRecenterGyro = {},
            onToggleEditMode = {},
            onSelectControl = {},
            onUpdateControl = {},
            onToggleSnapToGrid = {},
            onMirrorLayout = {},
            onSaveCustomLayout = {},
            onResetLayout = {},
        )
    }
}

@Preview(name = "KEY - meris lvx 360dp", widthDp = 360, heightDp = 772, showBackground = true)
@Composable
fun KeyboardScreenPreview() {
    PreviewChrome(selectedTab = FlipPadTab.KEY, transportShort = "WIFI", rttMs = 9) {
        KeyboardScreen(
            imeQuickBarKeys = FlipPadSettings.DEFAULT_IME_QUICK_BAR_KEYS,
            hapticsEnabled = true,
            onKeyTap = { _, _ -> },
            onSendText = {},
            onQuickChip = {},
            onImeReplace = { _, _ -> },
            onUpdateImeQuickBar = {},
        )
    }
}

@Preview(name = "DECK - meris lvx 360dp", widthDp = 360, heightDp = 772, showBackground = true)
@Composable
fun DeckScreenPreview() {
    PreviewChrome(selectedTab = FlipPadTab.DECK, transportShort = "BT", rttMs = null) {
        DeckScreen(
            targetOs = TargetOs.WINDOWS,
            builtInMacros = BuiltInMacros.forOs(TargetOs.WINDOWS),
            customMacros = listOf(
                MacroPreset(
                    id = "c1",
                    name = "Dev Term",
                    sequence = "{Win+R}{250ms}wt{Enter}",
                    category = "Work",
                ),
            ),
            activeAppProfile = null,
            foregroundAppName = "Code.exe",
            pcClipboardText = null,
            hapticsEnabled = true,
            onSystemCommand = {},
            onQuickChip = {},
            onTypeClipboard = {},
            onRequestPcClipboard = {},
            onPushPcClipboard = {},
            onClearPcClipboard = {},
            onRunMacro = {},
            onSaveCustomMacro = {},
            onDeleteCustomMacro = {},
            onExportJson = { "{}" },
            onImportJson = { true },
            onShowMessage = {},
        )
    }
}

@Preview(name = "LINK - meris lvx 360dp", widthDp = 360, heightDp = 772, showBackground = true)
@Composable
fun LinkScreenPreview() {
    PreviewChrome(selectedTab = FlipPadTab.LINK, transportShort = "WIFI", rttMs = 7) {
        LinkScreen(
            activeMode = TransportMode.WIFI_UDP,
            status = TransportStatus(
                mode = TransportMode.WIFI_UDP,
                state = LinkState.CONNECTED,
                label = "Connected to DESKTOP-WIN",
                rttMs = 7,
                detail = "192.168.1.42:37284",
            ),
            settings = FlipPadSettings(
                savedWifiHost = "192.168.1.42",
                savedTailscaleIp = "100.88.12.5",
            ),
            bondedHosts = listOf(BondedHost("DESKTOP-WIN", "AA:BB:CC:DD:EE:FF")),
            btHasPermission = true,
            btEnabled = true,
            btRegistered = true,
            btDiagnostics = HidDiagnostics(),
            discoveredHosts = listOf(
                DiscoveredHost("DESKTOP-WIN", "192.168.1.42", 37284, "windows", "100.88.12.5"),
            ),
            isScanning = false,
            diagnosticsLog = listOf(
                "22:14:01 [HUB] ConnectionHub initialized",
                "22:14:03 [WIFI] Welcome from DESKTOP-WIN (rtt 7ms)",
            ),
            onSwitchMode = {},
            onConnect = {},
            onDisconnect = {},
            onRequestBtPermission = {},
            onRefreshBonded = {},
            onRegisterBt = {},
            onSwitchDescriptor = {},
            onScanLan = {},
            onConnectDiscovered = {},
            onUpdateSettings = {},
            onPreviewSound = {},
            onTriggerOledDim = {},
            onClearLog = {},
            onShowMessage = {},
            onOpenSettings = {},
        )
    }
}

@Preview(name = "SETTINGS - meris lvx GYRO", widthDp = 360, heightDp = 772, showBackground = true)
@Composable
fun SettingsScreenPreview() {
    PreviewChrome(
        selectedTab = FlipPadTab.LINK,
        transportShort = "WIFI",
        rttMs = 7,
        oledTitle = "settings",
        settingsOpen = true,
    ) {
        SettingsScreen(
            settings = FlipPadSettings(),
            sensorKind = MotionEngine.SensorKind.GYROSCOPE,
            sensorHealth = MotionEngine.SensorHealth.OK,
            airMouseAvailable = true,
            tiltSteeringAvailable = true,
            updateState = UpdateState.Idle,
            onBack = {},
            onUpdateSettings = {},
            onCalibrateGyro = {},
            onResetGyroBias = {},
            onChangeGamepadGyroMode = {},
            onPreviewSound = {},
            onTriggerOledDim = {},
            onSetUpdateMode = {},
            onCheckForUpdates = {},
            onDownloadAndInstallUpdate = {},
            onCancelUpdate = {},
            onInstallReadyUpdate = {},
            onOpenInstallPermission = {},
            onShowMessage = {},
        )
    }
}
