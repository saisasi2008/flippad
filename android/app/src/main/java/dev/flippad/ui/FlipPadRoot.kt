package dev.flippad.ui

import android.content.res.Configuration
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flippad.bluetooth.FlipPadHidDescriptor
import dev.flippad.data.GamepadLayoutPreset
import dev.flippad.domain.LinkState
import dev.flippad.domain.TransportMode
import dev.flippad.ui.components.BottomHardwareNav
import dev.flippad.ui.components.FlipPadTab
import dev.flippad.ui.components.OledDimOverlay
import dev.flippad.ui.components.TopHardwareBar
import dev.flippad.ui.screens.DeckScreen
import dev.flippad.ui.screens.GamepadScreen
import dev.flippad.ui.screens.KeyboardScreen
import dev.flippad.ui.screens.LinkScreen
import dev.flippad.ui.screens.TouchpadScreen
import dev.flippad.ui.theme.FlipPadColors

@Composable
fun FlipPadRoot(
    viewModel: FlipPadViewModel,
    onRequestBtPermission: () -> Unit,
    onMakeBtDiscoverable: () -> Unit = {},
) {
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val customMacros by viewModel.customMacros.collectAsStateWithLifecycle()
    val customLayouts by viewModel.customLayouts.collectAsStateWithLifecycle()
    val activeLayouts by viewModel.activeLayouts.collectAsStateWithLifecycle()
    val gamepadEditMode by viewModel.gamepadEditMode.collectAsStateWithLifecycle()
    val selectedControlId by viewModel.selectedControlId.collectAsStateWithLifecycle()
    val activeMode by viewModel.activeMode.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val batteryLevel by viewModel.batteryLevel.collectAsStateWithLifecycle()
    val airMouseActive by viewModel.airMouseActive.collectAsStateWithLifecycle()
    val tiltSteeringActive by viewModel.tiltSteeringActive.collectAsStateWithLifecycle()
    val sensorHealth by viewModel.sensorHealth.collectAsStateWithLifecycle()
    val steeringAngle by viewModel.steeringAngle.collectAsStateWithLifecycle()
    val landscapeLocked by viewModel.landscapeLocked.collectAsStateWithLifecycle()
    val bondedHosts by viewModel.bondedHosts.collectAsStateWithLifecycle()
    val btHasPermission by viewModel.btHasPermission.collectAsStateWithLifecycle()
    val btEnabled by viewModel.btEnabled.collectAsStateWithLifecycle()
    val btRegistered by viewModel.btRegistered.collectAsStateWithLifecycle()
    val btDiagnostics by viewModel.btDiagnostics.collectAsStateWithLifecycle()
    val discoveredHosts by viewModel.discoveredHosts.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()
    val hostProfiles by viewModel.hostProfiles.collectAsStateWithLifecycle()
    val activeAppProfile by viewModel.activeAppProfile.collectAsStateWithLifecycle()
    val foregroundAppName by viewModel.foregroundAppName.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val diagnosticsLog by viewModel.diagnosticsLog.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
    val pendingQrConnect by viewModel.pendingQrConnect.collectAsStateWithLifecycle()

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val transportShort = when (activeMode) {
        TransportMode.BLUETOOTH_HID -> "BT"
        TransportMode.WIFI_UDP -> "WIFI"
        TransportMode.USB_ADB -> "USB"
    }
    val statusColor = when (status.state) {
        LinkState.CONNECTED -> FlipPadColors.StatusGreen
        LinkState.CONNECTING -> FlipPadColors.FlipperAmber
        LinkState.ERROR -> FlipPadColors.StatusRed
        LinkState.IDLE -> FlipPadColors.TextMuted
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FlipPadColors.BgObsidian)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Keep top bar compact; hide only in landscape GAME fullscreen for max thumb room
            val hideChrome = isLandscape && selectedTab == FlipPadTab.GAME && landscapeLocked
            if (!hideChrome) {
                TopHardwareBar(
                    transportShort = transportShort,
                    statusColor = statusColor,
                    rttMs = status.rttMs,
                    batteryPercent = batteryLevel,
                    oledDimActive = settings.oledDimMode,
                    onTransportClick = { viewModel.selectTab(FlipPadTab.LINK) },
                    onOledToggle = viewModel::toggleOledDim,
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                when (selectedTab) {
                    FlipPadTab.PAD -> TouchpadScreen(
                        pointerSensitivity = settings.pointerSensitivity,
                        scrollSensitivity = settings.scrollSensitivity,
                        gyroActive = airMouseActive,
                        gyroAvailable = viewModel.motionEngine.airMouseAvailable,
                        tiltSteeringAvailable = viewModel.motionEngine.tiltSteeringAvailable,
                        sensorHealth = sensorHealth,
                        sensorKind = viewModel.motionEngine.sensorKind,
                        hapticsEnabled = settings.hapticsEnabled,
                        onMouseDelta = viewModel::sendMouseDelta,
                        onButtonChange = viewModel::setMouseButton,
                        onQuickClick = viewModel::quickClick,
                        onZoomStep = viewModel::zoomWheel,
                        onThreeFingerGesture = viewModel::handleThreeFingerGesture,
                        onToggleGyro = viewModel::toggleGyro,
                        onCalibrateGyro = viewModel::calibrateGyro,
                    )

                    FlipPadTab.GAME -> {
                        val activeLayout = remember(activeLayouts, settings.gamepadLayoutPreset, isLandscape) {
                            viewModel.activeGamepadLayout(settings.gamepadLayoutPreset, isLandscape)
                        }
                        val isRacing = settings.gamepadLayoutPreset == GamepadLayoutPreset.RACING
                        val btGamepadUnsupported = activeMode == TransportMode.BLUETOOTH_HID &&
                            !FlipPadHidDescriptor.supportsReportId(
                                settings.descriptorProfile,
                                FlipPadHidDescriptor.REPORT_ID_GAMEPAD,
                            )
                        GamepadScreen(
                            activeLayout = activeLayout,
                            customLayouts = customLayouts,
                            glyphStyle = settings.gamepadGlyphStyle,
                            layoutPreset = settings.gamepadLayoutPreset,
                            editMode = gamepadEditMode,
                            selectedControlId = selectedControlId,
                            landscapeLocked = landscapeLocked,
                            gyroEnabled = if (isRacing) tiltSteeringActive else airMouseActive,
                            gyroAvailable = if (isRacing) {
                                viewModel.motionEngine.tiltSteeringAvailable
                            } else {
                                viewModel.motionEngine.airMouseAvailable
                            },
                            sensorHealth = sensorHealth,
                            sensorKind = viewModel.motionEngine.sensorKind,
                            btGamepadUnsupported = btGamepadUnsupported,
                            steeringAngle = steeringAngle,
                            pointerSensitivity = settings.pointerSensitivity,
                            scrollSensitivity = settings.scrollSensitivity,
                            hapticsEnabled = settings.hapticsEnabled,
                            onGamepadState = viewModel::sendGamepad,
                            onControlPress = viewModel::handleControlPress,
                            onTrackpadMouseDelta = { dx, dy, wheel, pan ->
                                viewModel.sendMouseDelta(dx, dy, wheel, pan, null)
                            },
                            onTrackpadTapClick = viewModel::quickClick,
                            onChangeGlyph = viewModel::changeGlyphStyle,
                            onChangePreset = viewModel::changeLayoutPreset,
                            onLoadCustomLayout = viewModel::loadCustomGamepadLayout,
                            onDeleteCustomLayout = viewModel::deleteCustomGamepadLayout,
                            onToggleLandscapeLock = viewModel::toggleLandscapeLock,
                            onToggleGyro = viewModel::toggleGyro,
                            onRecenterGyro = {
                                if (isRacing) viewModel.recenterTilt() else viewModel.calibrateGyro()
                            },
                            onToggleEditMode = viewModel::toggleGamepadEditMode,
                            onSelectControl = viewModel::selectGamepadControl,
                            onUpdateControl = { cfg -> viewModel.updateGamepadControl(isLandscape, cfg) },
                            onToggleSnapToGrid = { viewModel.toggleGamepadSnapToGrid(isLandscape) },
                            onMirrorLayout = { viewModel.mirrorGamepadLayout(isLandscape) },
                            onSaveCustomLayout = { name -> viewModel.saveCustomGamepadLayout(name, isLandscape) },
                            onResetLayout = { viewModel.resetGamepadLayout(isLandscape) },
                        )
                    }

                    FlipPadTab.KEY -> KeyboardScreen(
                        imeQuickBarKeys = settings.imeQuickBarKeys,
                        hapticsEnabled = settings.hapticsEnabled,
                        onKeyTap = viewModel::tapKey,
                        onSendText = viewModel::sendText,
                        onQuickChip = viewModel::sendQuickChip,
                        onUpdateImeQuickBar = { list ->
                            viewModel.updateSettings { it.copy(imeQuickBarKeys = list) }
                        },
                    )

                    FlipPadTab.DECK -> DeckScreen(
                        targetOs = settings.targetOs,
                        builtInMacros = viewModel.builtInMacrosForCurrentOs(),
                        customMacros = customMacros,
                        activeAppProfile = activeAppProfile,
                        foregroundAppName = foregroundAppName,
                        hapticsEnabled = settings.hapticsEnabled,
                        onSystemCommand = viewModel::sendSystemCommand,
                        onQuickChip = viewModel::sendQuickChip,
                        onTypeClipboard = viewModel::typeClipboardText,
                        onRunMacro = viewModel::runMacro,
                        onSaveCustomMacro = viewModel::saveCustomMacro,
                        onDeleteCustomMacro = viewModel::deleteCustomMacro,
                        onExportJson = viewModel::exportAllJson,
                        onImportJson = viewModel::importAllJson,
                        onShowMessage = viewModel::showMessage,
                    )

                    FlipPadTab.LINK -> LinkScreen(
                        activeMode = activeMode,
                        status = status,
                        settings = settings,
                        bondedHosts = bondedHosts,
                        btHasPermission = btHasPermission,
                        btEnabled = btEnabled,
                        btRegistered = btRegistered,
                        btDiagnostics = btDiagnostics,
                        discoveredHosts = discoveredHosts,
                        pendingApproval = pendingApproval,
                        hostProfiles = hostProfiles,
                        isScanning = isScanning,
                        diagnosticsLog = diagnosticsLog,
                        onSwitchMode = viewModel::switchMode,
                        onConnect = viewModel::connect,
                        onDisconnect = viewModel::disconnect,
                        onRequestBtPermission = onRequestBtPermission,
                        onRefreshBonded = viewModel::refreshBluetoothState,
                        onRegisterBt = viewModel::registerBt,
                        onMakeBtDiscoverable = onMakeBtDiscoverable,
                        onTestBtWiggle = viewModel::sendBtTestWiggle,
                        onSwitchDescriptor = viewModel::switchDescriptor,
                        onScanLan = viewModel::scanLan,
                        onConnectDiscovered = viewModel::connectDiscovered,
                        onConnectHostProfile = viewModel::connectHostProfile,
                        onDeleteHostProfile = viewModel::deleteHostProfile,
                        onSendWol = viewModel::sendWakeOnLan,
                        onUpdateSettings = viewModel::updateSettings,
                        onPreviewSound = viewModel::previewSound,
                        onTriggerOledDim = { viewModel.setOledDim(true) },
                        onClearLog = viewModel::clearLog,
                        onShowMessage = viewModel::showMessage,
                        sensorKind = viewModel.motionEngine.sensorKind,
                        sensorHealth = sensorHealth,
                        airMouseAvailable = viewModel.motionEngine.airMouseAvailable,
                        tiltSteeringAvailable = viewModel.motionEngine.tiltSteeringAvailable,
                        onCalibrateGyro = viewModel::calibrateGyro,
                    )
                }

                // Tactile floating hardware status pill toast
                androidx.compose.animation.AnimatedVisibility(
                    visible = toastMessage != null,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp),
                ) {
                    toastMessage?.let { msg ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier
                                .background(FlipPadColors.KeycapPressed, RoundedCornerShape(999.dp))
                                .border(1.dp, FlipPadColors.FlipperOrange.copy(alpha = 0.85f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(FlipPadColors.FlipperOrange, CircleShape),
                            )
                            Text(
                                text = msg,
                                color = FlipPadColors.FlipperAmber,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            if (!hideChrome) {
                BottomHardwareNav(
                    selectedTab = selectedTab,
                    onSelect = viewModel::selectTab,
                    hapticsEnabled = settings.hapticsEnabled,
                )
            }
        }

        // Fullscreen OLED ultra-dim overlay (double-tap to wake!)
        if (settings.oledDimMode) {
            OledDimOverlay(
                transportShort = transportShort,
                batteryPercent = batteryLevel,
                onWake = { viewModel.setOledDim(false) },
            )
        }

        // Explicit user confirmation before connecting via flippad://connect deep-link / QR
        pendingQrConnect?.let { qr ->
            val endpoint = buildString {
                append(qr.lanIp.ifBlank { qr.tailscaleIp })
                append(":").append(qr.port)
                if (qr.lanIp.isNotBlank() && qr.tailscaleIp.isNotBlank()) {
                    append(" (TS: ").append(qr.tailscaleIp).append(")")
                }
            }
            AlertDialog(
                onDismissRequest = viewModel::dismissQrConnect,
                containerColor = FlipPadColors.SurfaceCharcoal,
                titleContentColor = FlipPadColors.TextPrimary,
                textContentColor = FlipPadColors.TextMuted,
                title = {
                    Text(
                        text = "Pair with ${qr.hostName}?",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Address: $endpoint",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        Text(
                            text = "Fingerprint: ${qr.fingerprint.ifBlank { "(none provided)" }}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = FlipPadColors.FlipperAmber,
                        )
                        Text(
                            text = "Only connect if you recognize this PC and its fingerprint matches the FlipPad companion window.",
                            fontSize = 11.sp,
                            color = FlipPadColors.TextMuted,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = viewModel::confirmQrConnect) {
                        Text("CONNECT", color = FlipPadColors.FlipperOrange, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissQrConnect) {
                        Text("CANCEL", color = FlipPadColors.TextMuted)
                    }
                },
            )
        }
    }
}
