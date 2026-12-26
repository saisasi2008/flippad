package dev.flippad.ui

import android.content.res.Configuration
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flippad.BuildConfig
import dev.flippad.bluetooth.FlipPadHidDescriptor
import dev.flippad.data.GamepadGyroMode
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
import dev.flippad.updater.UpdateState
import dev.flippad.updater.isSafeReleaseUrl
import dev.flippad.updater.shouldShowAvailablePopup
import dev.flippad.updater.shouldShowUpdatingPopup
import java.util.Locale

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
    val clutchActive by viewModel.clutchActive.collectAsStateWithLifecycle()
    val sensorHealth by viewModel.sensorHealth.collectAsStateWithLifecycle()
    val steeringAngle by viewModel.steeringAngle.collectAsStateWithLifecycle()
    val steeringAngleDeg by viewModel.steeringAngleDeg.collectAsStateWithLifecycle()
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
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val dismissedUpdateVersion by viewModel.updateBannerDismissedVersion.collectAsStateWithLifecycle()
    val dismissedPopupVersion by viewModel.updatePopupDismissedVersion.collectAsStateWithLifecycle()
    val updateCancelledForSession by viewModel.updateCancelledForSession.collectAsStateWithLifecycle()

    val appContext = LocalContext.current.applicationContext
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(Unit) {
        viewModel.attachUpdater(appContext)
    }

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

                val bannerRelease = when (val s = updateState) {
                    is UpdateState.Available -> s.release
                    is UpdateState.Ready -> s.release
                    is UpdateState.Countdown -> s.release
                    is UpdateState.NeedsPermission -> s.release
                    else -> null
                }
                if (selectedTab != FlipPadTab.LINK &&
                    bannerRelease != null &&
                    dismissedUpdateVersion != bannerRelease.version
                ) {
                    val isReady = updateState is UpdateState.Ready
                    val accent = if (isReady || updateState is UpdateState.Countdown) {
                        FlipPadColors.StatusGreen
                    } else {
                        FlipPadColors.FlipperAmber
                    }
                    val bannerText = when (val s = updateState) {
                        is UpdateState.Ready -> "Update v${bannerRelease.version} ready to install"
                        is UpdateState.Countdown -> "Updating to v${bannerRelease.version} in ${s.secondsRemaining}s…"
                        is UpdateState.NeedsPermission -> "Allow installs for v${bannerRelease.version}"
                        else -> "FlipPad v${bannerRelease.version} available"
                    }
                    val actionLabel = if (isReady) "INSTALL" else "VIEW"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(FlipPadColors.FlipperWash)
                            .border(0.5.dp, FlipPadColors.FlipperDim)
                            .clickable {
                                if (isReady) {
                                    viewModel.installReadyUpdate()
                                } else {
                                    viewModel.selectTab(FlipPadTab.LINK)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = bannerText,
                            color = FlipPadColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = actionLabel,
                            color = accent,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Black,
                            fontSize = 9.sp,
                            letterSpacing = 0.6.sp,
                        )
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss update banner",
                            tint = FlipPadColors.TextMuted,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { viewModel.dismissUpdateBanner(bannerRelease.version) },
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (selectedTab) {
                    FlipPadTab.PAD -> TouchpadScreen(
                        pointerSensitivity = settings.pointerSensitivity,
                        scrollSensitivity = settings.scrollSensitivity,
                        gyroActive = airMouseActive,
                        clutchActive = clutchActive,
                        onClutchChange = viewModel::setClutchActive,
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
                        val gyroMode = settings.gamepadGyroMode
                        val isTiltMode = gyroMode == GamepadGyroMode.TILT_STEER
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
                            gyroEnabled = when (gyroMode) {
                                GamepadGyroMode.OFF -> false
                                GamepadGyroMode.TILT_STEER -> tiltSteeringActive
                                GamepadGyroMode.AIR_MOUSE, GamepadGyroMode.RIGHT_STICK -> airMouseActive
                            },
                            gyroAvailable = when (gyroMode) {
                                GamepadGyroMode.OFF -> false
                                GamepadGyroMode.TILT_STEER -> viewModel.motionEngine.tiltSteeringAvailable
                                GamepadGyroMode.AIR_MOUSE, GamepadGyroMode.RIGHT_STICK -> viewModel.motionEngine.airMouseAvailable
                            },
                            gamepadGyroMode = gyroMode,
                            gyroActivationMode = settings.gyroActivationMode,
                            currentSteeringProvider = viewModel::currentSteering,
                            sensorHealth = sensorHealth,
                            sensorKind = viewModel.motionEngine.sensorKind,
                            btGamepadUnsupported = btGamepadUnsupported,
                            steeringAngle = steeringAngle,
                            steeringAngleDeg = steeringAngleDeg,
                            switchSwapFaceButtons = settings.switchSwapFaceButtons,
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
                            onCycleGyroMode = viewModel::cycleGamepadGyroMode,
                            onRecenterGyro = {
                                if (isTiltMode) viewModel.recenterTilt() else viewModel.calibrateGyro()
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
                        onResetGyroBias = viewModel::resetGyroBias,
                        onChangeGamepadGyroMode = viewModel::changeGamepadGyroMode,
                        updateState = updateState,
                        onSetUpdateMode = viewModel::setUpdateMode,
                        onCheckForUpdates = viewModel::checkForUpdates,
                        onDownloadAndInstallUpdate = viewModel::downloadAndInstallUpdate,
                        onCancelUpdate = viewModel::cancelUpdate,
                        onInstallReadyUpdate = viewModel::installReadyUpdate,
                        onOpenInstallPermission = viewModel::openInstallPermissionSettings,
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

        // Modal popup: Update Available (shown on app open when not auto-installing)
        if (pendingQrConnect == null &&
            shouldShowAvailablePopup(updateState, dismissedPopupVersion)
        ) {
            val avail = updateState as UpdateState.Available
            val release = avail.release
            AlertDialog(
                onDismissRequest = { viewModel.dismissUpdatePopup(release.version) },
                containerColor = FlipPadColors.SurfaceCharcoal,
                titleContentColor = FlipPadColors.TextPrimary,
                textContentColor = FlipPadColors.TextMuted,
                title = {
                    Text(
                        text = "Update Available: v${release.version}",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} → v${release.version}" +
                                if (release.apkSize > 0L) {
                                    String.format(Locale.US, " (%.1f MB)", release.apkSize / (1024.0 * 1024.0))
                                } else {
                                    ""
                                },
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = FlipPadColors.FlipperAmber,
                        )
                        if (release.releaseNotes.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(FlipPadColors.BgObsidian, RoundedCornerShape(4.dp))
                                    .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(4.dp))
                                    .padding(8.dp),
                            ) {
                                Text(
                                    text = release.releaseNotes,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    color = FlipPadColors.TextPrimary,
                                    maxLines = 8,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isSafeReleaseUrl(release.releaseUrl)) {
                            Text(
                                text = "View release on GitHub",
                                color = FlipPadColors.StatusCyan,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                modifier = Modifier.clickable {
                                    runCatching { uriHandler.openUri(release.releaseUrl) }
                                        .onFailure { viewModel.showMessage("Could not open browser") }
                                },
                            )
                        }
                        Text(
                            text = "SHA-256 verified before install. Android shows a 1-tap system confirm dialog.",
                            fontSize = 10.sp,
                            color = FlipPadColors.TextMuted,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = viewModel::downloadAndInstallUpdate) {
                        Text(
                            text = "UPDATE NOW",
                            color = FlipPadColors.FlipperOrange,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissUpdatePopup(release.version) }) {
                        Text(
                            text = "LATER",
                            color = FlipPadColors.TextMuted,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                },
            )
        }

        // Modal popup: Auto/Active Updating FlipPad with live progress, countdown & Cancel button
        if (pendingQrConnect == null &&
            shouldShowUpdatingPopup(updateState, updateCancelledForSession)
        ) {
            val activeState = updateState
            val release = when (activeState) {
                is UpdateState.Downloading -> activeState.release
                is UpdateState.Verifying -> activeState.release
                is UpdateState.Countdown -> activeState.release
                is UpdateState.NeedsPermission -> activeState.release
                else -> null
            }
            if (release != null) {
                AlertDialog(
                    onDismissRequest = { /* Require explicit Cancel button to avoid accidental abort */ },
                    containerColor = FlipPadColors.SurfaceCharcoal,
                    titleContentColor = FlipPadColors.TextPrimary,
                    textContentColor = FlipPadColors.TextMuted,
                    title = {
                        Text(
                            text = if (activeState is UpdateState.NeedsPermission) {
                                "Allow Installs for v${release.version}"
                            } else {
                                "Updating FlipPad v${release.version}…"
                            },
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (activeState) {
                                is UpdateState.Downloading -> {
                                    val progress = activeState.progress
                                    if (progress != null) {
                                        LinearProgressIndicator(
                                            progress = { progress },
                                            color = FlipPadColors.StatusCyan,
                                            trackColor = FlipPadColors.BgObsidian,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(3.dp)),
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            color = FlipPadColors.StatusCyan,
                                            trackColor = FlipPadColors.BgObsidian,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(3.dp)),
                                        )
                                    }
                                    val pct = progress?.let { "${(it * 100f).toInt().coerceIn(0, 100)}% • " }.orEmpty()
                                    val bytesText = if (activeState.totalBytes > 0L) {
                                        String.format(
                                            Locale.US,
                                            "%s%.1f / %.1f MB",
                                            pct,
                                            activeState.bytesDownloaded / (1024.0 * 1024.0),
                                            activeState.totalBytes / (1024.0 * 1024.0),
                                        )
                                    } else {
                                        String.format(Locale.US, "%.1f MB downloaded", activeState.bytesDownloaded / (1024.0 * 1024.0))
                                    }
                                    Text(
                                        text = bytesText,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = FlipPadColors.StatusCyan,
                                    )
                                }

                                is UpdateState.Verifying -> {
                                    LinearProgressIndicator(
                                        color = FlipPadColors.FlipperAmber,
                                        trackColor = FlipPadColors.BgObsidian,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(3.dp)),
                                    )
                                    Text(
                                        text = "Verifying SHA-256 checksum & APK package…",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = FlipPadColors.FlipperAmber,
                                    )
                                }

                                is UpdateState.Countdown -> {
                                    LinearProgressIndicator(
                                        progress = { 1f },
                                        color = FlipPadColors.StatusGreen,
                                        trackColor = FlipPadColors.BgObsidian,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(3.dp)),
                                    )
                                    Text(
                                        text = "Opening installer in ${activeState.secondsRemaining}s…",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = FlipPadColors.StatusGreen,
                                    )
                                    Text(
                                        text = "Android requires a 1-tap confirm on the system Update dialog.",
                                        fontSize = 10.sp,
                                        color = FlipPadColors.TextMuted,
                                    )
                                }

                                is UpdateState.NeedsPermission -> {
                                    Text(
                                        text = "Allow \"Install unknown apps\" to finish updating to v${release.version}. Return to FlipPad afterwards to continue.",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = FlipPadColors.FlipperAmber,
                                    )
                                }

                                else -> Unit
                            }
                        }
                    },
                    confirmButton = {
                        if (activeState is UpdateState.NeedsPermission) {
                            TextButton(onClick = viewModel::openInstallPermissionSettings) {
                                Text(
                                    text = "ALLOW",
                                    color = FlipPadColors.FlipperOrange,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::cancelUpdate) {
                            Text(
                                text = "CANCEL",
                                color = FlipPadColors.StatusRed,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    },
                )
            }
        }
    }
}
