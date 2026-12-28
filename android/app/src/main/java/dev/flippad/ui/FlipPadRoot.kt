package dev.flippad.ui

import android.app.Activity
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flippad.BuildConfig
import dev.flippad.bluetooth.FlipPadHidDescriptor
import dev.flippad.data.GamepadGyroMode
import dev.flippad.domain.LinkState
import dev.flippad.domain.TransportMode
import dev.flippad.ui.components.AnodizedChassisFrame
import dev.flippad.ui.components.BottomHardwareNav
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.FlipPadTab
import dev.flippad.ui.components.OledDotProgressBar
import dev.flippad.ui.components.OledDimOverlay
import dev.flippad.ui.components.TopHardwareBar
import dev.flippad.ui.screens.DeckScreen
import dev.flippad.ui.screens.GamepadScreen
import dev.flippad.ui.screens.KeyboardScreen
import dev.flippad.ui.screens.LinkScreen
import dev.flippad.ui.screens.SettingsScreen
import dev.flippad.ui.screens.TouchpadScreen
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.FlipPadMotion
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.LocalReducedMotion
import dev.flippad.ui.theme.RedHatMonoFamily
import dev.flippad.updater.UpdateState
import dev.flippad.updater.isSafeReleaseUrl
import dev.flippad.updater.shouldShowAvailablePopup
import dev.flippad.updater.shouldShowUpdatingPopup
import java.util.Locale

private sealed interface RootDestination {
    data object Settings : RootDestination
    data class Tab(val tab: FlipPadTab) : RootDestination
}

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
    val usbSubMode by viewModel.usbSubMode.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val batteryLevel by viewModel.batteryLevel.collectAsStateWithLifecycle()
    val airMouseActive by viewModel.airMouseActive.collectAsStateWithLifecycle()
    val tiltSteeringActive by viewModel.tiltSteeringActive.collectAsStateWithLifecycle()
    val clutchActive by viewModel.clutchActive.collectAsStateWithLifecycle()
    val sensorHealth by viewModel.sensorHealth.collectAsStateWithLifecycle()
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
    val pendingSharedText by viewModel.pendingSharedText.collectAsStateWithLifecycle()
    val pcClipboardText by viewModel.pcClipboardText.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val dismissedUpdateVersion by viewModel.updateBannerDismissedVersion.collectAsStateWithLifecycle()
    val dismissedPopupVersion by viewModel.updatePopupDismissedVersion.collectAsStateWithLifecycle()
    val updateCancelledForSession by viewModel.updateCancelledForSession.collectAsStateWithLifecycle()

    val appContext = LocalContext.current.applicationContext
    val uriHandler = LocalUriHandler.current
    val view = LocalView.current
    val reducedMotion = LocalReducedMotion.current
    var settingsOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.attachUpdater(appContext)
    }

    // Keep system status/nav bar icons dark on silver chassis, light on OLED dim scrim
    LaunchedEffect(settings.oledDimMode, view) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val lightBars = !settings.oledDimMode
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    BackHandler(enabled = settings.oledDimMode) {
        viewModel.setOledDim(false)
    }

    BackHandler(enabled = !settings.oledDimMode && settingsOpen) {
        settingsOpen = false
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val transportShort = when (activeMode) {
        TransportMode.BLUETOOTH_HID -> "BT"
        TransportMode.WIFI_UDP -> "WIFI"
        TransportMode.USB_ADB -> "USB"
    }
    val statusColor = when (status.state) {
        LinkState.CONNECTED -> FlipPadColors.StatusOkCeramic
        LinkState.CONNECTING -> FlipPadColors.StatusWarnCeramic
        LinkState.ERROR -> FlipPadColors.StatusErrCeramic
        LinkState.IDLE -> FlipPadColors.InkMuted
    }
    val isTiltModeActive = selectedTab == FlipPadTab.GAME &&
        settings.gamepadGyroMode == GamepadGyroMode.TILT_STEER &&
        tiltSteeringActive
    val oledTitle = when {
        settingsOpen -> "settings"
        isTiltModeActive -> settings.racingGyroPreset.label.lowercase()
        else -> selectedTab.oledTitle
    }
    val topVuLevel = when {
        isTiltModeActive -> 0.55f
        status.state == LinkState.CONNECTED -> {
            val rtt = status.rttMs
            if (rtt != null) (1f - rtt / 120f).coerceIn(0.28f, 0.78f) else 0.45f
        }
        status.state == LinkState.CONNECTING || isScanning -> 0.35f
        else -> 0f
    }

    val hideChrome = isLandscape &&
        (selectedTab == FlipPadTab.GAME || selectedTab == FlipPadTab.KEY) &&
        landscapeLocked &&
        !settingsOpen

    Box(modifier = Modifier.fillMaxSize()) {
        AnodizedChassisFrame(
            showEngravedBadge = !hideChrome,
            modifier = Modifier
                .fillMaxSize()
                .background(FlipPadColors.ChassisTop)
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .imePadding()
                .then(if (settings.oledDimMode) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (!hideChrome) {
                    TopHardwareBar(
                        transportShort = transportShort,
                        statusColor = statusColor,
                        rttMs = status.rttMs,
                        batteryPercent = batteryLevel,
                        oledDimActive = settings.oledDimMode,
                        oledTitle = oledTitle,
                        activityLevel = topVuLevel,
                        settingsOpen = settingsOpen,
                        onTransportClick = {
                            settingsOpen = false
                            viewModel.selectTab(FlipPadTab.LINK)
                        },
                        onSettingsClick = { settingsOpen = !settingsOpen },
                        onOledToggle = viewModel::toggleOledDim,
                    )
                    ChannelSpacer(5.dp)

                    val bannerRelease = when (val s = updateState) {
                        is UpdateState.Available -> s.release
                        is UpdateState.Ready -> s.release
                        is UpdateState.Countdown -> s.release
                        is UpdateState.NeedsPermission -> s.release
                        else -> null
                    }
                    if (!settingsOpen &&
                        bannerRelease != null &&
                        dismissedUpdateVersion != bannerRelease.version
                    ) {
                        val isReady = updateState is UpdateState.Ready
                        val accent = if (isReady || updateState is UpdateState.Countdown) {
                            FlipPadColors.StatusOkCeramic
                        } else {
                            FlipPadColors.AmberInkCeramic
                        }
                        val bannerText = when (val s = updateState) {
                            is UpdateState.Ready -> "Update v${bannerRelease.version} ready to install"
                            is UpdateState.Countdown -> "Updating to v${bannerRelease.version} in ${s.secondsRemaining}s…"
                            is UpdateState.NeedsPermission -> "Allow installs for v${bannerRelease.version}"
                            else -> "FlipPad v${bannerRelease.version} available"
                        }
                        val actionLabel = if (isReady) "INSTALL" else "OPEN"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(FlipPadColors.AmberWashCeramic)
                                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                .semantics { role = Role.Button }
                                .clickable(role = Role.Button) {
                                    if (isReady) {
                                        viewModel.installReadyUpdate()
                                    } else {
                                        settingsOpen = true
                                    }
                                }
                                .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = "App update available",
                                tint = accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = bannerText,
                                color = FlipPadColors.InkPrimary,
                                fontFamily = HankenGroteskFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = actionLabel,
                                color = accent,
                                fontFamily = RedHatMonoFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 10.5.sp,
                                letterSpacing = 0.4.sp,
                            )
                            IconButton(
                                onClick = { viewModel.dismissUpdateBanner(bannerRelease.version) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Dismiss update banner",
                                    tint = FlipPadColors.InkSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        ChannelSpacer(5.dp)
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    val destination: RootDestination = if (settingsOpen) {
                        RootDestination.Settings
                    } else {
                        RootDestination.Tab(selectedTab)
                    }
                    AnimatedContent(
                        targetState = destination,
                        transitionSpec = {
                            if (reducedMotion) {
                                fadeIn(tween(90)) togetherWith fadeOut(tween(70))
                            } else {
                                (fadeIn(tween(180, easing = FlipPadMotion.EaseOutMech)) +
                                    slideInVertically(tween(180, easing = FlipPadMotion.EaseOutMech)) { 10 }) togetherWith
                                    fadeOut(tween(90, easing = FlipPadMotion.EaseOutMech))
                            }
                        },
                        label = "screenSwap",
                    ) { dest ->
                        if (dest is RootDestination.Settings) {
                            SettingsScreen(
                                settings = settings,
                                sensorKind = viewModel.motionEngine.sensorKind,
                                sensorHealth = sensorHealth,
                                airMouseAvailable = viewModel.motionEngine.airMouseAvailable,
                                tiltSteeringAvailable = viewModel.motionEngine.tiltSteeringAvailable,
                                updateState = updateState,
                                onBack = { settingsOpen = false },
                                onUpdateSettings = viewModel::updateSettings,
                                onCalibrateGyro = viewModel::calibrateGyro,
                                onResetGyroBias = viewModel::resetGyroBias,
                                onChangeGamepadGyroMode = viewModel::changeGamepadGyroMode,
                                onPreviewSound = viewModel::previewSound,
                                onTriggerOledDim = { viewModel.setOledDim(true) },
                                onSetUpdateMode = viewModel::setUpdateMode,
                                onCheckForUpdates = viewModel::checkForUpdates,
                                onDownloadAndInstallUpdate = viewModel::downloadAndInstallUpdate,
                                onCancelUpdate = viewModel::cancelUpdate,
                                onInstallReadyUpdate = viewModel::installReadyUpdate,
                                onOpenInstallPermission = viewModel::openInstallPermissionSettings,
                                onShowMessage = viewModel::showMessage,
                            )
                        } else {
                            when ((dest as RootDestination.Tab).tab) {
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
                                        steeringAngleFlow = viewModel.steeringAngle,
                                        steeringAngleDegFlow = viewModel.steeringAngleDeg,
                                        racingPresetLabel = settings.racingGyroPreset.label.lowercase(),
                                        tiltMaxAngleDeg = settings.tiltMaxAngleDeg,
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
                                    landscapeLocked = landscapeLocked,
                                    onToggleLandscapeLock = viewModel::toggleLandscapeLock,
                                    pointerSensitivity = settings.pointerSensitivity,
                                    scrollSensitivity = settings.scrollSensitivity,
                                    gyroActive = airMouseActive,
                                    gyroAvailable = viewModel.motionEngine.airMouseAvailable,
                                    tiltSteeringAvailable = viewModel.motionEngine.tiltSteeringAvailable,
                                    sensorHealth = sensorHealth,
                                    sensorKind = viewModel.motionEngine.sensorKind,
                                    onToggleGyro = viewModel::toggleGyro,
                                    onMouseDelta = viewModel::sendMouseDelta,
                                    onMouseButtonChange = viewModel::setMouseButton,
                                    onMouseQuickClick = viewModel::quickClick,
                                    onMouseZoomStep = viewModel::zoomWheel,
                                    onThreeFingerGesture = viewModel::handleThreeFingerGesture,
                                    onKeyTap = viewModel::tapKey,
                                    onSendText = viewModel::sendText,
                                    onQuickChip = viewModel::sendQuickChip,
                                    onImeReplace = viewModel::replaceImeText,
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
                                    pcClipboardText = pcClipboardText,
                                    hapticsEnabled = settings.hapticsEnabled,
                                    onSystemCommand = viewModel::sendSystemCommand,
                                    onQuickChip = viewModel::sendQuickChip,
                                    onTypeClipboard = viewModel::typeClipboardText,
                                    onRequestPcClipboard = viewModel::requestPcClipboard,
                                    onPushPcClipboard = viewModel::pushPcClipboard,
                                    onClearPcClipboard = viewModel::clearPcClipboard,
                                    onRunMacro = viewModel::runMacro,
                                    onSaveCustomMacro = viewModel::saveCustomMacro,
                                    onDeleteCustomMacro = viewModel::deleteCustomMacro,
                                    onExportJson = viewModel::exportAllJson,
                                    onImportJson = viewModel::importAllJson,
                                    onShowMessage = viewModel::showMessage,
                                )

                                FlipPadTab.LINK -> LinkScreen(
                                    activeMode = activeMode,
                                    usbSubMode = usbSubMode,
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
                                    onSelectUsbSubMode = viewModel::setUsbSubMode,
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
                                    onOpenSettings = { settingsOpen = true },
                                )
                            }
                        }
                    }

                    // Recessed OLED status pill toast
                    androidx.compose.animation.AnimatedVisibility(
                        visible = toastMessage != null,
                        enter = fadeIn(tween(140)) + slideInVertically(tween(160)) { -it / 2 },
                        exit = fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 2 },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp),
                    ) {
                        toastMessage?.let { msg ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .background(FlipPadColors.OledBg, RoundedCornerShape(999.dp))
                                    .border(1.dp, FlipPadColors.OledStroke, RoundedCornerShape(999.dp))
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(FlipPadColors.LedAmberCore, CircleShape),
                                )
                                Text(
                                    text = msg,
                                    color = FlipPadColors.OledAmber,
                                    fontFamily = RedHatMonoFamily,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                if (!hideChrome) {
                    ChannelSpacer(5.dp)
                    BottomHardwareNav(
                        selectedTab = selectedTab,
                        settingsOpen = settingsOpen,
                        onSelect = { tab ->
                            settingsOpen = false
                            viewModel.selectTab(tab)
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                    )
                }
            }
        }

        // Preserved fullscreen OLED ultra-dim night scrim (double-tap to wake!)
        if (settings.oledDimMode) {
            OledDimOverlay(
                transportShort = transportShort,
                batteryPercent = batteryLevel,
                onWake = { viewModel.setOledDim(false) },
            )
        }

        // Dialog 1: QR Deep-Link Pairing Confirmation (suppressed while OLED dimmed)
        if (!settings.oledDimMode) pendingQrConnect?.let { qr ->
            val endpoint = buildString {
                append(qr.lanIp.ifBlank { qr.tailscaleIp })
                append(":").append(qr.port)
                if (qr.lanIp.isNotBlank() && qr.tailscaleIp.isNotBlank()) {
                    append(" (TS: ").append(qr.tailscaleIp).append(")")
                }
            }
            val qrIp = qr.lanIp.ifBlank { qr.tailscaleIp }
            val normQrFp = qr.fingerprint.replace(":", "").lowercase()
            val matchingSaved = hostProfiles.firstOrNull {
                (qrIp.isNotBlank() && (it.lanIp == qrIp || it.tailscaleIp == qrIp)) ||
                    it.name.equals(qr.hostName, ignoreCase = true)
            }
            val savedFp = matchingSaved?.tofuFingerprint.orEmpty()
            val fpMismatch = matchingSaved != null &&
                savedFp.isNotBlank() &&
                normQrFp.isNotBlank() &&
                savedFp.replace(":", "").lowercase() != normQrFp
            var overrideConfirmed by remember(qr, fpMismatch) { mutableStateOf(!fpMismatch) }
            val endpointValid = qrIp.isNotBlank() && qr.port in 1..65535
            AlertDialog(
                onDismissRequest = viewModel::dismissQrConnect,
                containerColor = FlipPadColors.Ceramic,
                titleContentColor = FlipPadColors.InkPrimary,
                textContentColor = FlipPadColors.InkSecondary,
                title = {
                    Text(
                        text = if (fpMismatch) "Fingerprint changed for ${qr.hostName}!" else "Pair with ${qr.hostName}?",
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        color = if (fpMismatch) FlipPadColors.StatusErrCeramic else FlipPadColors.InkPrimary,
                    )
                },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = "Address: $endpoint",
                            fontFamily = RedHatMonoFamily,
                            fontSize = 11.sp,
                            color = FlipPadColors.InkPrimary,
                        )
                        if (!endpointValid) {
                            Text(
                                text = "Invalid host address or port in QR link.",
                                fontFamily = HankenGroteskFamily,
                                fontSize = 12.sp,
                                color = FlipPadColors.StatusErrCeramic,
                            )
                        }
                        Text(
                            text = "New fingerprint: ${qr.fingerprint.ifBlank { "(none provided)" }}",
                            fontFamily = RedHatMonoFamily,
                            fontSize = 11.sp,
                            color = if (fpMismatch) FlipPadColors.StatusErrCeramic else FlipPadColors.AmberInkCeramic,
                        )
                        if (fpMismatch) {
                            Text(
                                text = "Saved fingerprint: $savedFp",
                                fontFamily = RedHatMonoFamily,
                                fontSize = 11.sp,
                                color = FlipPadColors.InkPrimary,
                            )
                            Text(
                                text = "WARNING: This PC's identity key changed. Only proceed if you reinstalled or rotated keys on your own PC.",
                                fontFamily = HankenGroteskFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = FlipPadColors.StatusErrCeramic,
                            )
                            TextButton(onClick = { overrideConfirmed = !overrideConfirmed }) {
                                Text(
                                    text = if (overrideConfirmed) "[x] I trust this new fingerprint" else "[ ] I trust this new fingerprint",
                                    fontFamily = RedHatMonoFamily,
                                    fontSize = 11.sp,
                                    color = FlipPadColors.StatusErrCeramic,
                                )
                            }
                        } else {
                            Text(
                                text = "Only connect if you recognize this PC and its fingerprint matches the FlipPad companion window.",
                                fontFamily = HankenGroteskFamily,
                                fontSize = 12.sp,
                                color = FlipPadColors.InkSecondary,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = endpointValid && overrideConfirmed,
                        onClick = { viewModel.confirmQrConnect(allowFingerprintOverride = fpMismatch && overrideConfirmed) },
                    ) {
                        Text(
                            text = if (fpMismatch) "REPLACE & CONNECT" else "CONNECT",
                            color = when {
                                !endpointValid || !overrideConfirmed -> FlipPadColors.InkMuted
                                fpMismatch -> FlipPadColors.StatusErrCeramic
                                else -> FlipPadColors.AmberInkCeramic
                            },
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissQrConnect) {
                        Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                    }
                },
            )
        }

        // Dialog 1b: Confirm Shared Text (ACTION_SEND) — full scrollable preview, no hidden tail
        if (!settings.oledDimMode) pendingSharedText?.let { shared ->
            val hasNewlines = shared.contains('\n') || shared.contains('\r')
            AlertDialog(
                onDismissRequest = viewModel::dismissSharedText,
                containerColor = FlipPadColors.Ceramic,
                titleContentColor = FlipPadColors.InkPrimary,
                textContentColor = FlipPadColors.InkSecondary,
                title = {
                    Text(
                        text = "Send shared text to PC?",
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    )
                },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = "${shared.length} chars (will be typed verbatim on the focused PC window)",
                            fontFamily = HankenGroteskFamily,
                            fontSize = 11.5.sp,
                            color = FlipPadColors.InkSecondary,
                        )
                        if (hasNewlines) {
                            Text(
                                text = "Contains line breaks — pressing Enter may run commands in a terminal.",
                                fontFamily = HankenGroteskFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.5.sp,
                                color = FlipPadColors.StatusWarnCeramic,
                            )
                        }
                        if (shared.length >= 2_000) {
                            Text(
                                text = "Truncated to 2,000 characters max.",
                                fontFamily = HankenGroteskFamily,
                                fontSize = 11.5.sp,
                                color = FlipPadColors.StatusErrCeramic,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(FlipPadColors.CeramicWell, RoundedCornerShape(6.dp))
                                .border(1.dp, FlipPadColors.HairlineRule, RoundedCornerShape(6.dp))
                                .padding(8.dp),
                        ) {
                            Text(
                                text = shared,
                                fontFamily = RedHatMonoFamily,
                                fontSize = 11.sp,
                                color = FlipPadColors.InkPrimary,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = viewModel::confirmSharedText) {
                        Text("TYPE TEXT", color = FlipPadColors.AmberInkCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissSharedText) {
                        Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                    }
                },
            )
        }

        // Dialog 2: Update Available
        val avail = if (!settings.oledDimMode &&
            pendingQrConnect == null &&
            pendingSharedText == null &&
            shouldShowAvailablePopup(updateState, dismissedPopupVersion)
        ) {
            updateState as? UpdateState.Available
        } else {
            null
        }
        if (avail != null) {
            val release = avail.release
            AlertDialog(
                onDismissRequest = { viewModel.dismissUpdatePopup(release.version) },
                containerColor = FlipPadColors.Ceramic,
                titleContentColor = FlipPadColors.InkPrimary,
                textContentColor = FlipPadColors.InkSecondary,
                title = {
                    Text(
                        text = "Update Available: v${release.version}",
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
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
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.5.sp,
                            color = FlipPadColors.AmberInkCeramic,
                        )
                        if (release.releaseNotes.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(FlipPadColors.OledBg, RoundedCornerShape(6.dp))
                                    .border(1.dp, FlipPadColors.ChassisChannel, RoundedCornerShape(6.dp))
                                    .padding(10.dp),
                            ) {
                                Text(
                                    text = release.releaseNotes,
                                    fontFamily = RedHatMonoFamily,
                                    fontSize = 10.5.sp,
                                    lineHeight = 14.sp,
                                    color = FlipPadColors.OledInkSecondary,
                                    maxLines = 8,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isSafeReleaseUrl(release.releaseUrl)) {
                            Box(
                                modifier = Modifier
                                    .size(width = 220.dp, height = 48.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(role = Role.Button) {
                                        runCatching { uriHandler.openUri(release.releaseUrl) }
                                            .onFailure { viewModel.showMessage("Could not open browser") }
                                    },
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = "View release on GitHub",
                                    color = FlipPadColors.StatusCyanCeramic,
                                    fontFamily = RedHatMonoFamily,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                        Text(
                            text = "SHA-256 verified before install. Android shows a 1-tap system confirm dialog.",
                            fontFamily = HankenGroteskFamily,
                            fontSize = 11.5.sp,
                            color = FlipPadColors.InkSecondary,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = viewModel::downloadAndInstallUpdate) {
                        Text(
                            text = "UPDATE NOW",
                            color = FlipPadColors.AmberInkCeramic,
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissUpdatePopup(release.version) }) {
                        Text(
                            text = "LATER",
                            color = FlipPadColors.InkSecondary,
                            fontFamily = HankenGroteskFamily,
                        )
                    }
                },
            )
        }

        // Dialog 3: Active Update Progress / Verifying / Countdown / Permission
        if (!settings.oledDimMode &&
            pendingQrConnect == null &&
            pendingSharedText == null &&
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
                    onDismissRequest = {
                        if (activeState is UpdateState.NeedsPermission) {
                            viewModel.dismissUpdatePopup(release.version)
                        }
                    },
                    containerColor = FlipPadColors.Ceramic,
                    titleContentColor = FlipPadColors.InkPrimary,
                    textContentColor = FlipPadColors.InkSecondary,
                    title = {
                        Text(
                            text = if (activeState is UpdateState.NeedsPermission) {
                                "Allow Installs for v${release.version}"
                            } else {
                                "Updating FlipPad v${release.version}…"
                            },
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (activeState) {
                                is UpdateState.Downloading -> {
                                    OledDotProgressBar(
                                        progress = activeState.progress,
                                        fillColor = FlipPadColors.StatusCyanOled,
                                    )
                                    val pct = activeState.progress?.let { "${(it * 100f).toInt().coerceIn(0, 100)}% • " }.orEmpty()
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
                                        fontFamily = RedHatMonoFamily,
                                        fontSize = 11.sp,
                                        color = FlipPadColors.StatusCyanCeramic,
                                    )
                                }

                                is UpdateState.Verifying -> {
                                    OledDotProgressBar(
                                        progress = null,
                                        fillColor = FlipPadColors.OledAmber,
                                    )
                                    Text(
                                        text = "Verifying SHA-256 checksum & APK package…",
                                        fontFamily = RedHatMonoFamily,
                                        fontSize = 11.sp,
                                        color = FlipPadColors.StatusWarnCeramic,
                                    )
                                }

                                is UpdateState.Countdown -> {
                                    OledDotProgressBar(
                                        progress = 1f,
                                        fillColor = FlipPadColors.StatusOkOled,
                                    )
                                    Text(
                                        text = "Opening installer in ${activeState.secondsRemaining}s…",
                                        fontFamily = RedHatMonoFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.sp,
                                        color = FlipPadColors.StatusOkCeramic,
                                    )
                                    Text(
                                        text = "Android requires a 1-tap confirm on the system Update dialog.",
                                        fontFamily = HankenGroteskFamily,
                                        fontSize = 11.5.sp,
                                        color = FlipPadColors.InkSecondary,
                                    )
                                }

                                is UpdateState.NeedsPermission -> {
                                    Text(
                                        text = "Allow \"Install unknown apps\" to finish updating to v${release.version}. Return to FlipPad afterwards to continue.",
                                        fontFamily = HankenGroteskFamily,
                                        fontSize = 12.sp,
                                        color = FlipPadColors.AmberInkCeramic,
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
                                    color = FlipPadColors.AmberInkCeramic,
                                    fontFamily = HankenGroteskFamily,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::cancelUpdate) {
                            Text(
                                text = "CANCEL",
                                color = FlipPadColors.StatusErrCeramic,
                                fontFamily = HankenGroteskFamily,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    },
                )
            }
        }
    }
}
