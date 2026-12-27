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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.BuildConfig
import dev.flippad.audio.SwitchSoundProfile
import dev.flippad.bluetooth.HidDiagnostics
import dev.flippad.data.FlipPadSettings
import dev.flippad.data.GamepadGyroMode
import dev.flippad.data.GyroActivationMode
import dev.flippad.data.HostProfile
import dev.flippad.data.RacingGyroPreset
import dev.flippad.data.UpdateMode
import dev.flippad.data.applyRacingGyroPreset
import dev.flippad.domain.BondedHost
import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.LinkState
import dev.flippad.domain.TargetOs
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus
import dev.flippad.sensors.GyroFilterMode
import dev.flippad.sensors.GyroSpace
import dev.flippad.sensors.MotionEngine
import dev.flippad.sensors.SteeringCurveType
import dev.flippad.sensors.SteeringPlaneMode
import dev.flippad.sensors.TiltFilterMode
import dev.flippad.transport.DiscoveredHost
import dev.flippad.transport.PendingPairApproval
import dev.flippad.ui.components.HardwareCard
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.SegmentedHardwareTabs
import dev.flippad.ui.components.StatusLed
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.updater.ReleaseAssets
import dev.flippad.updater.UpdateState
import dev.flippad.updater.isSafeReleaseUrl

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LinkScreen(
    activeMode: TransportMode,
    status: TransportStatus,
    settings: FlipPadSettings,
    bondedHosts: List<BondedHost>,
    btHasPermission: Boolean,
    btEnabled: Boolean,
    btRegistered: Boolean,
    btDiagnostics: HidDiagnostics = HidDiagnostics(),
    discoveredHosts: List<DiscoveredHost>,
    pendingApproval: PendingPairApproval? = null,
    hostProfiles: List<HostProfile> = emptyList(),
    isScanning: Boolean,
    diagnosticsLog: List<String>,
    onSwitchMode: (TransportMode) -> Unit,
    onConnect: (target: String?) -> Unit,
    onDisconnect: () -> Unit,
    onRequestBtPermission: () -> Unit,
    onRefreshBonded: () -> Unit,
    onRegisterBt: () -> Unit,
    onMakeBtDiscoverable: () -> Unit = {},
    onTestBtWiggle: () -> Unit = {},
    onSwitchDescriptor: (HidDescriptorProfile) -> Unit,
    onScanLan: () -> Unit,
    onConnectDiscovered: (DiscoveredHost) -> Unit,
    onConnectHostProfile: (HostProfile) -> Unit = {},
    onDeleteHostProfile: (String) -> Unit = {},
    onSendWol: (String) -> Unit = {},
    onUpdateSettings: ((FlipPadSettings) -> FlipPadSettings) -> Unit,
    onPreviewSound: (SwitchSoundProfile) -> Unit,
    onTriggerOledDim: () -> Unit,
    onClearLog: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    sensorKind: MotionEngine.SensorKind = MotionEngine.SensorKind.GYROSCOPE,
    sensorHealth: MotionEngine.SensorHealth = MotionEngine.SensorHealth.OK,
    airMouseAvailable: Boolean = true,
    tiltSteeringAvailable: Boolean = true,
    onCalibrateGyro: () -> Unit = {},
    onResetGyroBias: () -> Unit = {},
    onChangeGamepadGyroMode: (GamepadGyroMode) -> Unit = {},
    updateState: UpdateState = UpdateState.Idle,
    onSetUpdateMode: (UpdateMode) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onDownloadAndInstallUpdate: () -> Unit = {},
    onCancelUpdate: () -> Unit = {},
    onInstallReadyUpdate: () -> Unit = {},
    onOpenInstallPermission: () -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    var wifiHostDraft by remember(settings.savedWifiHost) { mutableStateOf(settings.savedWifiHost) }
    var tailscaleDraft by remember(settings.savedTailscaleIp) { mutableStateOf(settings.savedTailscaleIp) }
    var wifiPortDraft by remember(settings.wifiPort) { mutableStateOf(settings.wifiPort.toString()) }
    var pinDraft by remember(settings.savedPin) { mutableStateOf(settings.savedPin) }
    var wolMacDraft by remember(settings.savedWolMac) { mutableStateOf(settings.savedWolMac) }
    var logExpanded by remember { mutableStateOf(false) }
    var btHelpExpanded by remember { mutableStateOf(false) }
    var manualWifiExpanded by remember { mutableStateOf(false) }
    var advancedGyroExpanded by remember { mutableStateOf(false) }

    val statusColor = when (status.state) {
        LinkState.CONNECTED -> FlipPadColors.StatusGreen
        LinkState.CONNECTING -> FlipPadColors.FlipperAmber
        LinkState.ERROR -> FlipPadColors.StatusRed
        LinkState.IDLE -> FlipPadColors.TextMuted
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(FlipPadColors.BgObsidian)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Transport Switcher cards
        HardwareCard(
            title = "Transport Link",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    StatusLed(statusColor, size = 6.dp)
                    Text(
                        text = buildString {
                            append(status.state.name)
                            status.rttMs?.let { append(" • ${it}ms") }
                        },
                        color = statusColor,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TransportModeCard(
                    label = "BT HID",
                    sub = "ZERO PC APP",
                    icon = Icons.Rounded.Bluetooth,
                    selected = activeMode == TransportMode.BLUETOOTH_HID,
                    onClick = { onSwitchMode(TransportMode.BLUETOOTH_HID) },
                    modifier = Modifier.weight(1f),
                )
                TransportModeCard(
                    label = "WI-FI",
                    sub = "LAN / TS",
                    icon = Icons.Rounded.Wifi,
                    selected = activeMode == TransportMode.WIFI_UDP,
                    onClick = { onSwitchMode(TransportMode.WIFI_UDP) },
                    modifier = Modifier.weight(1f),
                )
                TransportModeCard(
                    label = "USB ADB",
                    sub = "CABLE LOW-MS",
                    icon = Icons.Rounded.Cable,
                    selected = activeMode == TransportMode.USB_ADB,
                    onClick = { onSwitchMode(TransportMode.USB_ADB) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = status.label + (status.detail?.let { " — $it" } ?: ""),
                color = FlipPadColors.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!status.incompatibilityHint.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(FlipPadColors.ErrorWash, RoundedCornerShape(3.dp))
                        .border(1.dp, FlipPadColors.StatusRed.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
                        .padding(8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Rounded.WarningAmber, null, tint = FlipPadColors.StatusRed, modifier = Modifier.size(16.dp))
                    Text(
                        text = status.incompatibilityHint.orEmpty(),
                        color = FlipPadColors.TextPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                    )
                }
            }
        }

        // Mode-specific connection panel
        when (activeMode) {
            TransportMode.BLUETOOTH_HID -> {
                HardwareCard(
                    title = "Bluetooth Quick Connect",
                    trailing = {
                        MicroBadge(
                            text = if (status.state == LinkState.CONNECTED) "CONNECTED" else if (btRegistered) "READY" else "NO PC APP",
                            textColor = if (status.state == LinkState.CONNECTED || btRegistered) FlipPadColors.StatusGreen else FlipPadColors.TextMuted,
                        )
                    },
                ) {
                    if (!btHasPermission) {
                        TactileButton(
                            label = "GRANT BLUETOOTH PERMISSION",
                            active = true,
                            onClick = onRequestBtPermission,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 38.dp,
                            fontSize = 10.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                    } else if (!btEnabled) {
                        Text(
                            text = "Bluetooth is OFF. Turn on Bluetooth in Android settings.",
                            color = FlipPadColors.FlipperAmber,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                    }

                    if (bondedHosts.isNotEmpty()) {
                        Text(
                            text = "PAIRED PCS — TAP TO CONNECT",
                            color = FlipPadColors.StatusGreen,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                        )
                        Spacer(Modifier.height(5.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            bondedHosts.forEach { host ->
                                val isThisConnected = status.state == LinkState.CONNECTED && status.label == host.name
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(FlipPadColors.BgObsidian, RoundedCornerShape(4.dp))
                                        .border(
                                            1.dp,
                                            if (isThisConnected) FlipPadColors.StatusGreen else FlipPadColors.BorderHairline,
                                            RoundedCornerShape(4.dp),
                                        )
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = host.name,
                                            color = FlipPadColors.TextPrimary,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (isThisConnected) "Connected • Bluetooth HID" else host.address,
                                            color = if (isThisConnected) FlipPadColors.StatusGreen else FlipPadColors.TextMuted,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                        )
                                    }
                                    TactileButton(
                                        label = if (isThisConnected) "DISCONNECT" else "CONNECT",
                                        active = true,
                                        accent = if (isThisConnected) FlipPadColors.StatusRed else FlipPadColors.FlipperOrange,
                                        onClick = {
                                            if (isThisConnected) onDisconnect() else onConnect(host.address)
                                        },
                                        hapticsEnabled = settings.hapticsEnabled,
                                        height = 34.dp,
                                        fontSize = 9.sp,
                                        modifier = Modifier.width(88.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(FlipPadColors.BgObsidian, RoundedCornerShape(4.dp))
                                .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(4.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "Works on Windows, Mac, Linux & TVs with zero PC app. Tap Pair New PC below, then add your phone in your PC's Bluetooth settings.",
                                color = FlipPadColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        TactileButton(
                            label = "PAIR NEW PC (120s)",
                            active = true,
                            accent = FlipPadColors.StatusCyan,
                            onClick = onMakeBtDiscoverable,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 36.dp,
                            fontSize = 10.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TactileButton(
                            label = "",
                            icon = Icons.Rounded.Refresh,
                            onClick = onRefreshBonded,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 36.dp,
                            modifier = Modifier.width(40.dp),
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { btHelpExpanded = !btHelpExpanded }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "ADVANCED / TROUBLESHOOTING",
                            color = FlipPadColors.TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                        )
                        Icon(
                            imageVector = if (btHelpExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = FlipPadColors.TextMuted,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    AnimatedVisibility(visible = btHelpExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "DESCRIPTOR PROFILE",
                                color = FlipPadColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                            )
                            SegmentedHardwareTabs(
                                items = listOf("COMBO ALL", "KB+MOUSE+MEDIA"),
                                selectedIndex = if (settings.descriptorProfile == HidDescriptorProfile.COMBO_ALL) 0 else 1,
                                onSelect = { idx ->
                                    val next = if (idx == 0) HidDescriptorProfile.COMBO_ALL else HidDescriptorProfile.MOUSE_KB_MEDIA
                                    onSwitchDescriptor(next)
                                },
                                hapticsEnabled = settings.hapticsEnabled,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                TactileButton(
                                    label = if (btRegistered) "RE-REGISTER SDP" else "REGISTER SDP",
                                    onClick = onRegisterBt,
                                    hapticsEnabled = settings.hapticsEnabled,
                                    height = 32.dp,
                                    fontSize = 9.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                TactileButton(
                                    label = "TEST CURSOR",
                                    active = status.state == LinkState.CONNECTED,
                                    accent = FlipPadColors.StatusCyan,
                                    onClick = onTestBtWiggle,
                                    hapticsEnabled = settings.hapticsEnabled,
                                    height = 32.dp,
                                    fontSize = 9.sp,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
                                    .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "DESC ${btDiagnostics.descriptorBytes}B • PROTO ${btDiagnostics.protocolLabel}",
                                    color = FlipPadColors.TextMuted,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp,
                                )
                                Text(
                                    text = "TX ${btDiagnostics.reportsSent} / FAIL ${btDiagnostics.reportsFailed}",
                                    color = if (btDiagnostics.reportsFailed > 0L) FlipPadColors.StatusRed else FlipPadColors.StatusGreen,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.sp,
                                )
                            }

                            if (!btDiagnostics.lastSendError.isNullOrBlank()) {
                                Text(
                                    text = btDiagnostics.lastSendError,
                                    color = FlipPadColors.StatusRed,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp,
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
                                    .border(1.dp, FlipPadColors.FlipperDim, RoundedCornerShape(3.dp))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text("Cursor won't move on Windows?", color = FlipPadColors.FlipperAmber, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 9.sp)
                                Text("1. Forget pairing on BOTH Windows PC and Phone.", color = FlipPadColors.TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                                Text("2. Tap PAIR NEW PC (120s) above.", color = FlipPadColors.TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                                Text("3. On Windows: Bluetooth -> Add device -> pair phone.", color = FlipPadColors.TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                                Text("4. Tap CONNECT, then TEST CURSOR. If still blocked, switch to KB+MOUSE+MEDIA and re-pair once.", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                            }
                        }
                    }
                }
            }

            TransportMode.WIFI_UDP -> {
                HardwareCard(
                    title = "Wi-Fi Quick Connect",
                    trailing = {
                        MicroBadge(
                            text = status.rttMs?.let { "${it} ms" } ?: if (discoveredHosts.isNotEmpty()) "${discoveredHosts.size} READY" else "AUTO",
                            textColor = if (status.state == LinkState.CONNECTED || discoveredHosts.isNotEmpty()) FlipPadColors.StatusGreen else FlipPadColors.TextMuted,
                        )
                    },
                ) {
                    if (pendingApproval != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(FlipPadColors.BgObsidian, RoundedCornerShape(4.dp))
                                .border(1.dp, FlipPadColors.FlipperOrange, RoundedCornerShape(4.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "APPROVE ON ${pendingApproval.hostName.uppercase()}",
                                color = FlipPadColors.FlipperAmber,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                            )
                            Text(
                                text = "Click Allow on your PC popup. Verify code matches:",
                                color = FlipPadColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(FlipPadColors.KeycapPressed, RoundedCornerShape(3.dp))
                                    .border(1.dp, FlipPadColors.FlipperDim, RoundedCornerShape(3.dp))
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = pendingApproval.verifyCode,
                                    color = FlipPadColors.FlipperAmber,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                )
                            }
                            TactileButton(
                                label = "CANCEL REQUEST",
                                active = true,
                                accent = FlipPadColors.StatusRed,
                                onClick = onDisconnect,
                                hapticsEnabled = settings.hapticsEnabled,
                                height = 32.dp,
                                fontSize = 9.sp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    if (discoveredHosts.isNotEmpty()) {
                        Text("NEARBY PCS — TAP TO CONNECT", color = FlipPadColors.StatusGreen, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 9.sp)
                        Spacer(Modifier.height(5.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            discoveredHosts.forEach { host ->
                                val isThisConnected = status.state == LinkState.CONNECTED && status.label == host.name
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(FlipPadColors.BgObsidian, RoundedCornerShape(4.dp))
                                        .border(
                                            1.dp,
                                            if (isThisConnected) FlipPadColors.StatusGreen else FlipPadColors.StatusGreen.copy(alpha = 0.45f),
                                            RoundedCornerShape(4.dp),
                                        )
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = buildString {
                                                append(host.name)
                                                if (host.encSupported) append(" • E2E")
                                            },
                                            color = FlipPadColors.TextPrimary,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (isThisConnected) "Connected • ${status.rttMs ?: 0}ms" else host.ip,
                                            color = if (isThisConnected) FlipPadColors.StatusGreen else FlipPadColors.TextMuted,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                        )
                                    }
                                    TactileButton(
                                        label = if (isThisConnected) "DISCONNECT" else "CONNECT",
                                        active = true,
                                        accent = if (isThisConnected) FlipPadColors.StatusRed else FlipPadColors.StatusGreen,
                                        onClick = {
                                            if (isThisConnected) onDisconnect() else onConnectDiscovered(host)
                                        },
                                        hapticsEnabled = settings.hapticsEnabled,
                                        height = 34.dp,
                                        fontSize = 9.sp,
                                        modifier = Modifier.width(88.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(FlipPadColors.BgObsidian, RoundedCornerShape(4.dp))
                                .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(4.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "Looking for FlipPad on your Wi-Fi… Open FlipPad Companion on your PC and it will appear here automatically.",
                                color = FlipPadColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        TactileButton(
                            label = if (isScanning) "SCANNING..." else "RESCAN WI-FI",
                            active = isScanning,
                            onClick = onScanLan,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 34.dp,
                            fontSize = 9.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (status.state == LinkState.CONNECTED || status.state == LinkState.CONNECTING) {
                            TactileButton(
                                label = "DISCONNECT",
                                active = true,
                                accent = FlipPadColors.StatusRed,
                                onClick = onDisconnect,
                                hapticsEnabled = settings.hapticsEnabled,
                                height = 34.dp,
                                fontSize = 9.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    val offlineSaved = hostProfiles.filter { p ->
                        discoveredHosts.none { d -> d.ip == p.lanIp || (d.hostId != null && d.hostId == p.id) }
                    }
                    if (offlineSaved.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("SAVED PCS (${offlineSaved.size})", color = FlipPadColors.StatusCyan, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        Spacer(Modifier.height(4.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            offlineSaved.forEach { profile ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
                                        .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = profile.name,
                                            color = FlipPadColors.TextPrimary,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = profile.lanIp.ifBlank { profile.tailscaleIp },
                                            color = FlipPadColors.TextMuted,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TactileButton(
                                            label = "LINK",
                                            active = true,
                                            onClick = { onConnectHostProfile(profile) },
                                            hapticsEnabled = settings.hapticsEnabled,
                                            height = 28.dp,
                                            fontSize = 9.sp,
                                            modifier = Modifier.width(48.dp),
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete profile",
                                            tint = FlipPadColors.TextMuted,
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clickable { onDeleteHostProfile(profile.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { manualWifiExpanded = !manualWifiExpanded }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "ADVANCED / MANUAL IP & TAILSCALE",
                            color = FlipPadColors.TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                        )
                        Icon(
                            imageVector = if (manualWifiExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = FlipPadColors.TextMuted,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    AnimatedVisibility(visible = manualWifiExpanded) {
                        Column(modifier = Modifier.padding(top = 6.dp)) {
                            HardwareTextField("LAN IP (e.g. 192.168.1.42)", wifiHostDraft, { wifiHostDraft = it }, Modifier.fillMaxWidth())
                            Spacer(Modifier.height(5.dp))
                            HardwareTextField("Tailscale IP (100.x.y.z)", tailscaleDraft, { tailscaleDraft = it }, Modifier.fillMaxWidth())
                            Spacer(Modifier.height(5.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                HardwareTextField(
                                    "Port",
                                    wifiPortDraft,
                                    { wifiPortDraft = it },
                                    Modifier.weight(1f),
                                    keyboardType = KeyboardType.Number,
                                )
                                HardwareTextField(
                                    "PIN (optional)",
                                    pinDraft,
                                    { pinDraft = it },
                                    Modifier.weight(1f),
                                    keyboardType = KeyboardType.Number,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            TactileButton(
                                label = "CONNECT MANUAL IP",
                                active = true,
                                onClick = {
                                    val portInt = wifiPortDraft.toIntOrNull()?.coerceIn(1, 65535) ?: 37284
                                    val host = wifiHostDraft.trim().ifEmpty { tailscaleDraft.trim() }
                                    onUpdateSettings {
                                        it.copy(
                                            savedWifiHost = wifiHostDraft.trim(),
                                            savedTailscaleIp = tailscaleDraft.trim(),
                                            wifiPort = portInt,
                                            savedPin = pinDraft.trim(),
                                        )
                                    }
                                    if (host.isNotEmpty()) onConnect("$host:$portInt") else onShowMessage("Enter a LAN or Tailscale IP")
                                },
                                hapticsEnabled = settings.hapticsEnabled,
                                height = 34.dp,
                                fontSize = 9.sp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            TransportMode.USB_ADB -> {
                HardwareCard(
                    title = "USB Cable (ADB Tunnel)",
                    trailing = {
                        MicroBadge(
                            text = status.rttMs?.let { "${it} ms" } ?: "127.0.0.1:${settings.usbPort}",
                            textColor = if (status.rttMs != null) FlipPadColors.StatusGreen else FlipPadColors.TextMuted,
                        )
                    },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
                            .border(1.dp, FlipPadColors.FlipperDim, RoundedCornerShape(3.dp))
                            .padding(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "1. Connect your phone via USB cable",
                                color = FlipPadColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                            )
                            Text(
                                text = "2. FlipPad Companion auto-bridges USB, or run:",
                                color = FlipPadColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                            )
                            Text(
                                text = "   adb reverse tcp:${settings.usbPort} tcp:${settings.usbPort}",
                                color = FlipPadColors.FlipperAmber,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                            )
                            Text(
                                text = "3. Tap CONNECT USB below (sub-5ms wire latency!)",
                                color = FlipPadColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TactileButton(
                        label = if (status.state == LinkState.CONNECTED) "DISCONNECT USB" else "CONNECT USB",
                        active = true,
                        accent = if (status.state == LinkState.CONNECTED) FlipPadColors.StatusRed else FlipPadColors.StatusGreen,
                        onClick = {
                            if (status.state == LinkState.CONNECTED) onDisconnect() else onConnect("127.0.0.1:${settings.usbPort}")
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 40.dp,
                        fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Wake-on-LAN Card
        HardwareCard(
            title = "Wake-on-LAN (WoL)",
            trailing = { MicroBadge(text = "UDP :9", textColor = FlipPadColors.StatusCyan) },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HardwareTextField(
                    label = "PC MAC (AA:BB:CC:DD:EE:FF)",
                    value = wolMacDraft,
                    onValueChange = { wolMacDraft = it },
                    modifier = Modifier.weight(1.4f),
                )
                TactileButton(
                    label = "WAKE PC",
                    active = true,
                    accent = FlipPadColors.StatusCyan,
                    onClick = { onSendWol(wolMacDraft) },
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 46.dp,
                    fontSize = 9.sp,
                    modifier = Modifier.weight(0.7f),
                )
            }
        }

        // Settings Card
        HardwareCard(title = "Settings & Tuning") {
            Text("TARGET OS", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
            Spacer(Modifier.height(4.dp))
            SegmentedHardwareTabs(
                items = listOf("WIN", "LINUX", "MAC"),
                selectedIndex = settings.targetOs.ordinal,
                onSelect = { idx -> onUpdateSettings { it.copy(targetOs = TargetOs.entries[idx]) } },
                hapticsEnabled = settings.hapticsEnabled,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))
            LabeledSlider(
                label = "Pointer Sensitivity",
                valueText = "${String.format("%.1f", settings.pointerSensitivity)}x",
                value = settings.pointerSensitivity,
                range = 0.4f..4.0f,
                onValueChange = { v -> onUpdateSettings { it.copy(pointerSensitivity = v) } },
            )
            LabeledSlider(
                label = "Scroll Sensitivity",
                valueText = "${String.format("%.1f", settings.scrollSensitivity)}x",
                value = settings.scrollSensitivity,
                range = 0.4f..3.5f,
                onValueChange = { v -> onUpdateSettings { it.copy(scrollSensitivity = v) } },
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("MOTION SENSOR", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    MicroBadge(
                        text = sensorKind.label,
                        textColor = if (sensorKind == MotionEngine.SensorKind.NONE) FlipPadColors.StatusRed else FlipPadColors.StatusCyan,
                    )
                    MicroBadge(
                        text = sensorHealth.label,
                        textColor = when (sensorHealth) {
                            MotionEngine.SensorHealth.OK -> FlipPadColors.StatusGreen
                            MotionEngine.SensorHealth.CALIBRATING,
                            MotionEngine.SensorHealth.UNRELIABLE,
                            -> FlipPadColors.FlipperAmber
                            MotionEngine.SensorHealth.NO_SENSOR,
                            MotionEngine.SensorHealth.REGISTER_FAILED,
                            MotionEngine.SensorHealth.NO_DATA,
                            -> FlipPadColors.StatusRed
                        },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            if (!airMouseAvailable && !tiltSteeringAvailable) {
                Text(
                    text = "No motion sensor detected — use Touchpad & virtual sticks.",
                    color = FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
            } else {
                if (airMouseAvailable) {
                    LabeledSlider(
                        label = "Gyro Sensitivity",
                        valueText = "${String.format("%.1f", settings.gyroSensitivity)}x",
                        value = settings.gyroSensitivity,
                        range = 0.2f..5.0f,
                        onValueChange = { v -> onUpdateSettings { it.copy(gyroSensitivity = v) } },
                    )
                    LabeledSlider(
                        label = "Gyro Deadzone",
                        valueText = "${String.format("%.1f", settings.gyroDeadzone)} °/s",
                        value = settings.gyroDeadzone,
                        range = 0.0f..10.0f,
                        onValueChange = { v -> onUpdateSettings { it.copy(gyroDeadzone = v) } },
                    )
                    LabeledSlider(
                        label = "Gyro Acceleration",
                        valueText = if (settings.gyroAccel <= 1.05f) "OFF (1.0x)" else "${String.format("%.2f", settings.gyroAccel)}x",
                        value = settings.gyroAccel,
                        range = 1.0f..3.0f,
                        onValueChange = { v -> onUpdateSettings { it.copy(gyroAccel = v) } },
                    )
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
                    Spacer(Modifier.height(4.dp))
                    TactileButton(
                        label = if (sensorKind == MotionEngine.SensorKind.GYROSCOPE) {
                            "CALIBRATE GYRO (HOLD STILL)"
                        } else {
                            "RECENTER ORIENTATION"
                        },
                        onClick = onCalibrateGyro,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 32.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                } else {
                    Text(
                        text = "Tilt-only sensor — Air-Mouse disabled; use Touchpad for cursor.",
                        color = FlipPadColors.FlipperAmber,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                if (tiltSteeringAvailable) {
                    Spacer(Modifier.height(6.dp))
                    Text("RACING PRESETS", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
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
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(if (selected) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated)
                                    .border(
                                        1.dp,
                                        if (selected) FlipPadColors.FlipperOrange else FlipPadColors.BorderHairline,
                                        RoundedCornerShape(3.dp),
                                    )
                                    .clickable { onUpdateSettings { applyRacingGyroPreset(it, preset) } }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = preset.label.uppercase(),
                                    color = if (selected) FlipPadColors.FlipperOrange else FlipPadColors.TextPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 8.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    SettingSwitchRow(
                        label = "Invert Steering",
                        checked = settings.tiltInvertSteer,
                        onCheckedChange = { c ->
                            onUpdateSettings { it.copy(tiltInvertSteer = c) }
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("STEERING PLANE", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    Spacer(Modifier.height(4.dp))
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
                    Spacer(Modifier.height(6.dp))
                    Text("TILT FILTER", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    Spacer(Modifier.height(4.dp))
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
                    Spacer(Modifier.height(6.dp))
                    Text("CURVE TYPE", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    Spacer(Modifier.height(4.dp))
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
                    Spacer(Modifier.height(6.dp))
                    LabeledSlider(
                        label = "Tilt Max Angle",
                        valueText = "${settings.tiltMaxAngleDeg.toInt()}°",
                        value = settings.tiltMaxAngleDeg,
                        range = 15f..90f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltMaxAngleDeg = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                    )
                    LabeledSlider(
                        label = "Tilt Deadzone",
                        valueText = "${String.format("%.1f", settings.tiltDeadzoneDeg)}°",
                        value = settings.tiltDeadzoneDeg,
                        range = 0f..15f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltDeadzoneDeg = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                    )
                    if (settings.tiltCurveType != SteeringCurveType.LINEAR) {
                        LabeledSlider(
                            label = "Tilt Curve",
                            valueText = String.format("%.2f", settings.tiltExponent),
                            value = settings.tiltExponent,
                            range = 0.5f..3.0f,
                            onValueChange = { v ->
                                onUpdateSettings { it.copy(tiltExponent = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                            },
                        )
                    }
                    if (settings.tiltFilterMode == TiltFilterMode.GYRO_ONE_EURO) {
                        LabeledSlider(
                            label = "1€ Responsiveness (β)",
                            valueText = String.format("%.2f", settings.tiltBeta),
                            value = settings.tiltBeta,
                            range = 0.0f..0.40f,
                            onValueChange = { v ->
                                onUpdateSettings { it.copy(tiltBeta = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                            },
                        )
                        LabeledSlider(
                            label = "1€ Base Cutoff",
                            valueText = "${String.format("%.1f", settings.tiltMinCutoffHz)} Hz",
                            value = settings.tiltMinCutoffHz,
                            range = 0.5f..8.0f,
                            onValueChange = { v ->
                                onUpdateSettings { it.copy(tiltMinCutoffHz = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                            },
                        )
                    }
                    if (settings.tiltFilterMode != TiltFilterMode.RAW) {
                        LabeledSlider(
                            label = "Counter-Steer / RTC Boost",
                            valueText = "${String.format("%.1f", settings.tiltRtcBoost)}×",
                            value = settings.tiltRtcBoost,
                            range = 1.0f..3.0f,
                            onValueChange = { v ->
                                onUpdateSettings { it.copy(tiltRtcBoost = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                            },
                        )
                    }
                    if (settings.tiltSteeringPlane == SteeringPlaneMode.GRAVITY_HYBRID) {
                        LabeledSlider(
                            label = "Gravity Anchor (τ_g)",
                            valueText = "${String.format("%.1f", settings.tiltAnchorTauGSec)} s",
                            value = settings.tiltAnchorTauGSec,
                            range = 0.4f..3.0f,
                            onValueChange = { v ->
                                onUpdateSettings { it.copy(tiltAnchorTauGSec = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                            },
                        )
                    }
                    SettingSwitchRow(
                        label = "Vibration / Tap Notch Filter",
                        checked = settings.tiltNotchEnabled,
                        onCheckedChange = { c ->
                            onUpdateSettings { it.copy(tiltNotchEnabled = c, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                    )
                    if (settings.tiltNotchEnabled) {
                        LabeledSlider(
                            label = "Notch Center Freq",
                            valueText = "${settings.tiltNotchFreqHz.toInt()} Hz",
                            value = settings.tiltNotchFreqHz,
                            range = 15f..40f,
                            onValueChange = { v ->
                                onUpdateSettings { it.copy(tiltNotchFreqHz = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                            },
                        )
                    }
                    LabeledSlider(
                        label = "Anti-Deadzone (Legacy)",
                        valueText = "${(settings.tiltAntiDeadzone * 100).toInt()}%",
                        value = settings.tiltAntiDeadzone,
                        range = 0f..0.45f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(tiltAntiDeadzone = v, racingGyroPreset = RacingGyroPreset.CUSTOM) }
                        },
                    )
                    Text(
                        text = "Use 0% for BT HID, ViGEm/XInput & DSU analog steering. Only raise (5–22%) for legacy games or keyboard A/D fallback.",
                        color = FlipPadColors.TextMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.sp,
                        lineHeight = 11.sp,
                    )
                }

                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(3.dp))
                        .background(FlipPadColors.BgObsidian)
                        .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                        .clickable { advancedGyroExpanded = !advancedGyroExpanded }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "ADVANCED GYRO",
                        color = FlipPadColors.FlipperAmber,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                    )
                    Icon(
                        imageVector = if (advancedGyroExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Toggle advanced gyro",
                        tint = FlipPadColors.FlipperAmber,
                        modifier = Modifier.size(16.dp),
                    )
                }
                AnimatedVisibility(visible = advancedGyroExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
                            .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("GAMEPAD GYRO MODE", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        SegmentedHardwareTabs(
                            items = listOf("OFF", "MOUSE", "R-STICK", "TILT"),
                            selectedIndex = settings.gamepadGyroMode.ordinal,
                            onSelect = { idx -> onChangeGamepadGyroMode(GamepadGyroMode.entries[idx]) },
                            hapticsEnabled = settings.hapticsEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Text("GYRO ACTIVATION", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        SegmentedHardwareTabs(
                            items = listOf("TOGGLE", "L2", "R2", "L2/R2"),
                            selectedIndex = settings.gyroActivationMode.ordinal,
                            onSelect = { idx ->
                                onUpdateSettings { it.copy(gyroActivationMode = GyroActivationMode.entries[idx]) }
                            },
                            hapticsEnabled = settings.hapticsEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Text("GYRO SPACE", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        SegmentedHardwareTabs(
                            items = listOf("PLAYER", "LOCAL", "WORLD"),
                            selectedIndex = settings.gyroSpace.ordinal,
                            onSelect = { idx ->
                                onUpdateSettings { it.copy(gyroSpace = GyroSpace.entries[idx]) }
                            },
                            hapticsEnabled = settings.hapticsEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Text("FILTER MODE", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        SegmentedHardwareTabs(
                            items = listOf("ISO", "1€", "TIERED", "RAW"),
                            selectedIndex = settings.gyroFilterMode.ordinal,
                            onSelect = { idx ->
                                onUpdateSettings { it.copy(gyroFilterMode = GyroFilterMode.entries[idx]) }
                            },
                            hapticsEnabled = settings.hapticsEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        LabeledSlider(
                            label = "Vertical Scale (16:9)",
                            valueText = "${String.format("%.2f", settings.gyroVerticalScale)}x",
                            value = settings.gyroVerticalScale,
                            range = 0.4f..1.6f,
                            onValueChange = { v -> onUpdateSettings { it.copy(gyroVerticalScale = v) } },
                        )
                        if (settings.gyroFilterMode == GyroFilterMode.TIERED_JSM) {
                            LabeledSlider(
                                label = "Tiered Smooth Thresh.",
                                valueText = "${String.format("%.1f", settings.gyroSmoothThresholdDps)} °/s",
                                value = settings.gyroSmoothThresholdDps,
                                range = 0f..40f,
                                onValueChange = { v -> onUpdateSettings { it.copy(gyroSmoothThresholdDps = v) } },
                            )
                        }
                        LabeledSlider(
                            label = "Lead Compensation",
                            valueText = if (settings.gyroLeadCompMs < 0.5f) "OFF" else "${String.format("%.0f", settings.gyroLeadCompMs)} ms",
                            value = settings.gyroLeadCompMs,
                            range = 0f..20f,
                            onValueChange = { v -> onUpdateSettings { it.copy(gyroLeadCompMs = v) } },
                        )
                        LabeledSlider(
                            label = "Trigger Dampening",
                            valueText = if (settings.gyroTriggerDampening < 0.01f) "OFF" else "${(settings.gyroTriggerDampening * 100).toInt()}%",
                            value = settings.gyroTriggerDampening,
                            range = 0f..0.9f,
                            onValueChange = { v -> onUpdateSettings { it.copy(gyroTriggerDampening = v) } },
                        )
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

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(FlipPadColors.SurfaceCharcoal, RoundedCornerShape(3.dp))
                                .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "SAVED BIAS (°/s)",
                                    color = FlipPadColors.TextMuted,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 8.sp,
                                )
                                Text(
                                    text = String.format(
                                        "X %.2f  Y %.2f  Z %.2f",
                                        settings.gyroBiasX,
                                        settings.gyroBiasY,
                                        settings.gyroBiasZ,
                                    ),
                                    color = FlipPadColors.StatusCyan,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.sp,
                                )
                            }
                            TactileButton(
                                label = "RESET BIAS",
                                accent = FlipPadColors.StatusRed,
                                onClick = onResetGyroBias,
                                hapticsEnabled = settings.hapticsEnabled,
                                height = 28.dp,
                                fontSize = 8.sp,
                                modifier = Modifier.width(86.dp),
                            )
                        }

                        SettingSwitchRow(
                            label = "DSU Motion Stream (:26760)",
                            checked = settings.dsuStreamEnabled,
                            onCheckedChange = { c -> onUpdateSettings { it.copy(dsuStreamEnabled = c) } },
                        )
                        Text(
                            text = "Streams raw gyro/accel over Wi-Fi or USB to PC companion (:26760) for Cemu, Dolphin, Ryujinx, and RPCS3.",
                            color = FlipPadColors.TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 8.sp,
                            lineHeight = 11.sp,
                        )
                    }
                }
            }
            SettingSwitchRow(
                label = "Switch Swap A↔B / X↔Y",
                checked = settings.switchSwapFaceButtons,
                onCheckedChange = { c -> onUpdateSettings { it.copy(switchSwapFaceButtons = c) } },
            )
            LabeledSlider(
                label = "Chord Timing",
                valueText = "${settings.chordIntervalMs} ms",
                value = settings.chordIntervalMs.toFloat(),
                range = 0f..100f,
                onValueChange = { v -> onUpdateSettings { it.copy(chordIntervalMs = v.toLong()) } },
            )

            Spacer(Modifier.height(6.dp))
            Text("MECHANICAL SOUND", color = FlipPadColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SwitchSoundProfile.entries.forEach { profile ->
                    val selected = settings.soundProfile == profile
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (selected) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated)
                            .border(1.dp, if (selected) FlipPadColors.FlipperOrange else FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                            .clickable {
                                onUpdateSettings { it.copy(soundProfile = profile) }
                                onPreviewSound(profile)
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = profile.label.uppercase(),
                            color = if (selected) FlipPadColors.FlipperOrange else FlipPadColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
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
            Spacer(Modifier.height(6.dp))
            TactileButton(
                label = "ENTER OLED DIM MODE (DOUBLE-TAP TO WAKE)",
                onClick = onTriggerOledDim,
                hapticsEnabled = settings.hapticsEnabled,
                height = 36.dp,
                fontSize = 9.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // App Updates Card
        AppUpdatesCard(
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

        // Collapsible Live Diagnostics Log
        HardwareCard(
            title = "Diagnostics (${diagnosticsLog.size})",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy log",
                        tint = FlipPadColors.FlipperAmber,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable {
                                clipboard.setText(AnnotatedString(diagnosticsLog.joinToString("\n")))
                                onShowMessage("Copied ${diagnosticsLog.size} log lines")
                            },
                    )
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Clear log",
                        tint = FlipPadColors.TextMuted,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable(onClick = onClearLog),
                    )
                    Icon(
                        imageVector = if (logExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Toggle log",
                        tint = FlipPadColors.FlipperOrange,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { logExpanded = !logExpanded },
                    )
                }
            },
        ) {
            AnimatedVisibility(visible = logExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
                        .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                        .padding(6.dp),
                ) {
                    Text(
                        text = if (diagnosticsLog.isEmpty()) "No events logged yet." else diagnosticsLog.takeLast(40).joinToString("\n"),
                        color = FlipPadColors.StatusGreen.copy(alpha = 0.9f),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        lineHeight = 12.sp,
                    )
                }
            }
            if (!logExpanded) {
                Text(
                    text = diagnosticsLog.lastOrNull() ?: "Tap chevron to inspect live link events",
                    color = FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { logExpanded = true },
                )
            }
        }
    }
}

@Composable
private fun TransportModeCard(
    label: String,
    sub: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(3.dp))
            .background(if (selected) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) FlipPadColors.FlipperOrange else FlipPadColors.BorderStrong, RoundedCornerShape(3.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) FlipPadColors.FlipperOrange else FlipPadColors.TextMuted,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            color = if (selected) FlipPadColors.FlipperOrange else FlipPadColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Black,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = sub,
            color = FlipPadColors.TextMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 7.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun HardwareTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontFamily = FontFamily.Monospace, fontSize = 9.sp, maxLines = 1) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = FlipPadColors.TextPrimary),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = FlipPadColors.FlipperOrange,
            unfocusedBorderColor = FlipPadColors.BorderStrong,
            focusedContainerColor = FlipPadColors.BgObsidian,
            unfocusedContainerColor = FlipPadColors.BgObsidian,
            cursorColor = FlipPadColors.FlipperOrange,
        ),
        modifier = modifier,
    )
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = FlipPadColors.TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
            Text(valueText, color = FlipPadColors.FlipperOrange, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = FlipPadColors.FlipperOrange,
                activeTrackColor = FlipPadColors.FlipperOrange,
                inactiveTrackColor = FlipPadColors.BorderStrong,
            ),
            modifier = Modifier.height(28.dp),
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
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = FlipPadColors.TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = FlipPadColors.TextDark,
                checkedTrackColor = FlipPadColors.FlipperOrange,
                uncheckedThumbColor = FlipPadColors.TextMuted,
                uncheckedTrackColor = FlipPadColors.KeycapElevated,
                uncheckedBorderColor = FlipPadColors.BorderStrong,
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
    val badgeColor: androidx.compose.ui.graphics.Color
    when (updateState) {
        UpdateState.Idle -> {
            badgeText = "v${BuildConfig.VERSION_NAME}"
            badgeColor = FlipPadColors.TextMuted
        }

        UpdateState.Checking -> {
            badgeText = "CHECKING..."
            badgeColor = FlipPadColors.FlipperAmber
        }

        is UpdateState.UpToDate -> {
            badgeText = "UP TO DATE"
            badgeColor = FlipPadColors.StatusGreen
        }

        is UpdateState.Available -> {
            badgeText = "v${updateState.release.version} AVAIL"
            badgeColor = FlipPadColors.FlipperAmber
        }

        is UpdateState.Downloading -> {
            val pct = updateState.progress?.let { (it * 100f).toInt().coerceIn(0, 100) }
            badgeText = if (pct != null) "DL $pct%" else "DOWNLOADING"
            badgeColor = FlipPadColors.StatusCyan
        }

        is UpdateState.Verifying -> {
            badgeText = "VERIFYING..."
            badgeColor = FlipPadColors.StatusCyan
        }

        is UpdateState.Countdown -> {
            badgeText = "INSTALL ${updateState.secondsRemaining}s"
            badgeColor = FlipPadColors.StatusGreen
        }

        is UpdateState.Ready -> {
            badgeText = "READY"
            badgeColor = FlipPadColors.StatusGreen
        }

        is UpdateState.NeedsPermission -> {
            badgeText = "ALLOW INSTALLS"
            badgeColor = FlipPadColors.FlipperAmber
        }

        is UpdateState.Error -> {
            badgeText = "ERROR"
            badgeColor = FlipPadColors.StatusRed
        }
    }

    val modeDescription = when (settings.updateMode) {
        UpdateMode.AUTO_INSTALL ->
            "On app open, downloads & opens update prompt automatically with a Cancel button (Android requires 1-tap confirm)."

        UpdateMode.NOTIFY_ONLY ->
            "On app open (up to once every 24h), shows a popup when a newer release is available."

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

    HardwareCard(
        title = "App Updates",
        trailing = {
            MicroBadge(text = badgeText, textColor = badgeColor)
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Current: v${BuildConfig.VERSION_NAME}",
                color = FlipPadColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
            )
            if (settings.lastUpdateCheckMs > 0L) {
                Text(
                    text = formatLastChecked(settings.lastUpdateCheckMs),
                    color = FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "UPDATE MODE",
            color = FlipPadColors.TextMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
        )
        Spacer(Modifier.height(4.dp))
        SegmentedHardwareTabs(
            items = listOf("AUTO", "NOTIFY", "MANUAL"),
            selectedIndex = settings.updateMode.ordinal,
            onSelect = { idx -> onSetUpdateMode(UpdateMode.entries[idx]) },
            hapticsEnabled = settings.hapticsEnabled,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = modeDescription,
            color = FlipPadColors.TextMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            lineHeight = 12.sp,
        )

        if (updateState is UpdateState.Downloading) {
            Spacer(Modifier.height(8.dp))
            val progress = updateState.progress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    color = FlipPadColors.StatusCyan,
                    trackColor = FlipPadColors.BgObsidian,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            } else {
                LinearProgressIndicator(
                    color = FlipPadColors.StatusCyan,
                    trackColor = FlipPadColors.BgObsidian,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            }
            Spacer(Modifier.height(4.dp))
            val dlText = if (updateState.totalBytes > 0L) {
                "Downloading v${updateState.release.version}: ${formatMb(updateState.bytesDownloaded)} / ${formatMb(updateState.totalBytes)}"
            } else {
                "Downloading v${updateState.release.version}: ${formatMb(updateState.bytesDownloaded)}"
            }
            Text(
                text = dlText,
                color = FlipPadColors.StatusCyan,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
            )
        }

        if (updateState is UpdateState.Verifying) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                color = FlipPadColors.FlipperAmber,
                trackColor = FlipPadColors.BgObsidian,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Verifying SHA-256 checksum & APK package info…",
                color = FlipPadColors.FlipperAmber,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
            )
        }

        if (updateState is UpdateState.Countdown) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { 1f },
                color = FlipPadColors.StatusGreen,
                trackColor = FlipPadColors.BgObsidian,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Opening installer for v${updateState.release.version} in ${updateState.secondsRemaining}s…",
                color = FlipPadColors.StatusGreen,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
            )
        }

        if (updateState is UpdateState.NeedsPermission) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FlipPadColors.FlipperWash, RoundedCornerShape(3.dp))
                    .border(1.dp, FlipPadColors.FlipperDim, RoundedCornerShape(3.dp))
                    .padding(8.dp),
            ) {
                Text(
                    text = "Allow \"Install unknown apps\" for FlipPad once to install v${updateState.release.version}. Return here afterwards to continue.",
                    color = FlipPadColors.FlipperAmber,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                )
            }
        }

        if (updateState is UpdateState.Error) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FlipPadColors.ErrorWash, RoundedCornerShape(3.dp))
                    .border(1.dp, FlipPadColors.StatusRed.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = FlipPadColors.StatusRed,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = updateState.message,
                    color = FlipPadColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                )
            }
        }

        if (activeRelease != null && (updateState is UpdateState.Available || updateState is UpdateState.Ready || updateState is UpdateState.NeedsPermission)) {
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FlipPadColors.BgObsidian, RoundedCornerShape(3.dp))
                    .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "RELEASE v${activeRelease.version}",
                        color = FlipPadColors.FlipperAmber,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    )
                    if (activeRelease.apkSize > 0L) {
                        Text(
                            text = formatMb(activeRelease.apkSize),
                            color = FlipPadColors.TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                        )
                    }
                }
                if (activeRelease.releaseNotes.isNotBlank()) {
                    Text(
                        text = activeRelease.releaseNotes,
                        color = FlipPadColors.TextMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        lineHeight = 12.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isSafeReleaseUrl(activeRelease.releaseUrl)) {
                    Row(
                        modifier = Modifier
                            .clickable { onOpenReleaseUrl(activeRelease.releaseUrl) }
                            .padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "Open GitHub release",
                            tint = FlipPadColors.StatusCyan,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "View release on GitHub",
                            color = FlipPadColors.StatusCyan,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            TactileButton(
                label = if (updateState is UpdateState.Checking) "CHECKING..." else "CHECK FOR UPDATES",
                icon = Icons.Rounded.Refresh,
                onClick = onCheckForUpdates,
                enabled = !isBusy,
                hapticsEnabled = settings.hapticsEnabled,
                height = 36.dp,
                fontSize = 9.sp,
                modifier = Modifier.weight(1f),
            )
            when (updateState) {
                is UpdateState.Available -> {
                    TactileButton(
                        label = "DOWNLOAD & INSTALL",
                        icon = Icons.Rounded.SystemUpdate,
                        active = true,
                        accent = FlipPadColors.FlipperOrange,
                        onClick = onDownloadAndInstallUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 36.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1f),
                    )
                }

                is UpdateState.Error -> if (updateState.release != null) {
                    TactileButton(
                        label = "RETRY UPDATE",
                        icon = Icons.Rounded.SystemUpdate,
                        active = true,
                        accent = FlipPadColors.FlipperOrange,
                        onClick = onDownloadAndInstallUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 36.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1f),
                    )
                }

                is UpdateState.Ready -> {
                    TactileButton(
                        label = "INSTALL NOW",
                        icon = Icons.Rounded.SystemUpdate,
                        active = true,
                        accent = FlipPadColors.StatusGreen,
                        onClick = onInstallReadyUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 36.dp,
                        fontSize = 9.sp,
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
                        accent = FlipPadColors.StatusRed,
                        onClick = onCancelUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 36.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1f),
                    )
                }

                is UpdateState.NeedsPermission -> {
                    TactileButton(
                        label = "CANCEL",
                        active = true,
                        accent = FlipPadColors.StatusRed,
                        onClick = onCancelUpdate,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 36.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(0.7f),
                    )
                    TactileButton(
                        label = "ALLOW UNKNOWN APPS",
                        active = true,
                        accent = FlipPadColors.FlipperAmber,
                        onClick = onOpenInstallPermission,
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 36.dp,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1.2f),
                    )
                }

                else -> Unit
            }
        }
        if (updateState is UpdateState.Available || updateState is UpdateState.Ready) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "SHA-256 verified before install. Android shows a 1-tap system Update prompt.",
                color = FlipPadColors.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 8.sp,
            )
        }
    }
}

private fun formatMb(bytes: Long): String =
    String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

private fun formatLastChecked(lastMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - lastMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "Checked just now"
        diffSec < 3600L -> "Checked ${diffSec / 60L}m ago"
        diffSec < 86_400L -> "Checked ${diffSec / 3600L}h ago"
        else -> "Checked ${diffSec / 86_400L}d ago"
    }
}
