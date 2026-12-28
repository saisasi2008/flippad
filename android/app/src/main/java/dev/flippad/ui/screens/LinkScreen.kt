package dev.flippad.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.audio.SwitchSoundProfile
import dev.flippad.bluetooth.HidDiagnostics
import dev.flippad.data.FlipPadSettings
import dev.flippad.data.GamepadGyroMode
import dev.flippad.data.HostProfile
import dev.flippad.data.UpdateMode
import dev.flippad.domain.BondedHost
import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.LinkState
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus
import dev.flippad.sensors.MotionEngine
import dev.flippad.transport.DiscoveredHost
import dev.flippad.transport.PendingPairApproval
import dev.flippad.transport.UsbSubMode
import dev.flippad.transport.WakeOnLan
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.DomedLedJewel
import dev.flippad.ui.components.DotMatrixVuColumn
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.OledBracketBox
import dev.flippad.ui.components.OledCavity
import dev.flippad.ui.components.SegmentedHardwareTabs
import dev.flippad.ui.components.SilkscreenRule
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.RedHatMonoFamily
import dev.flippad.updater.UpdateState
import kotlinx.coroutines.delay

private val redactIpv4Regex = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
private val redactMacRegex = Regex("""\b[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}\b""")
private val redactFpRegex = Regex("""\b(?:[0-9A-Fa-f]{2}:){7,}[0-9A-Fa-f]{2}\b""")
private val redactVerifyCodeRegex = Regex("""(?i)(code\s*[=:]\s*)[0-9A-F]{4}-?[0-9A-F]{4}""")
private val hostTokenRegex = Regex("""^[A-Za-z0-9._:\-\[\]]+$""")

private fun redactDiagnosticsLog(lines: List<String>): String =
    lines.joinToString("\n") { line ->
        line
            .replace(redactVerifyCodeRegex, "$1[REDACTED]")
            .replace(redactFpRegex, "[FP-REDACTED]")
            .replace(redactMacRegex, "[MAC-REDACTED]")
            .replace(redactIpv4Regex, "[IP-REDACTED]")
    }

/**
 * Streamlined `meris lvx` Link screen — strictly Transport, Pairing/Verify Code,
 * Saved/Discovered PCs, Wake-on-LAN, and Diagnostics Log.
 * ALL preferences, Gyro/Racing tuning, Sound/Display & App Updates live in SettingsScreen.
 */
@Composable
fun LinkScreen(
    activeMode: TransportMode,
    usbSubMode: UsbSubMode = UsbSubMode.AOA,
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
    onSelectUsbSubMode: (UsbSubMode) -> Unit = {},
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
    onOpenSettings: () -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    var wifiHostDraft by remember(settings.savedWifiHost) { mutableStateOf(settings.savedWifiHost) }
    var tailscaleDraft by remember(settings.savedTailscaleIp) { mutableStateOf(settings.savedTailscaleIp) }
    var wifiPortDraft by remember(settings.wifiPort) { mutableStateOf(settings.wifiPort.toString()) }
    var pinDraft by remember(settings.savedPin) { mutableStateOf(settings.savedPin) }
    var wolMacDraft by remember(settings.savedWolMac) { mutableStateOf(settings.savedWolMac) }
    var logExpanded by remember { mutableStateOf(false) }
    var btHelpExpanded by remember { mutableStateOf(false) }
    var manualWifiExpanded by remember { mutableStateOf(false) }
    var pendingDeleteProfile by remember { mutableStateOf<HostProfile?>(null) }
    var pendingSwitchMode by remember { mutableStateOf<TransportMode?>(null) }
    var approvalRemainingSec by remember(pendingApproval?.verifyCode) {
        mutableIntStateOf(pendingApproval?.timeoutSec ?: 0)
    }

    LaunchedEffect(pendingApproval?.verifyCode, approvalRemainingSec) {
        if (pendingApproval != null && approvalRemainingSec > 0) {
            delay(1_000L)
            approvalRemainingSec -= 1
        }
    }

    val statusColorCeramic = when (status.state) {
        LinkState.CONNECTED -> FlipPadColors.StatusOkCeramic
        LinkState.CONNECTING -> FlipPadColors.StatusWarnCeramic
        LinkState.ERROR -> FlipPadColors.StatusErrCeramic
        LinkState.IDLE -> FlipPadColors.InkMuted
    }
    val statusColorOled = when (status.state) {
        LinkState.CONNECTED -> FlipPadColors.StatusOkOled
        LinkState.CONNECTING -> FlipPadColors.StatusWarnOled
        LinkState.ERROR -> FlipPadColors.StatusErrOled
        LinkState.IDLE -> FlipPadColors.OledMicro
    }
    val linkVuLevel = when {
        status.state == LinkState.CONNECTED && status.rttMs != null -> (1f - (status.rttMs / 100f)).coerceIn(0.35f, 0.92f)
        status.state == LinkState.CONNECTED -> 0.55f
        isScanning || status.state == LinkState.CONNECTING -> 0.40f
        else -> 0f
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // Recessed OLED Host Monitor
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    DotMatrixVuColumn(
                        level = linkVuLevel,
                        columns = 2,
                        rows = 8,
                        dotSize = 2.5.dp,
                        dotGap = 1.5.dp,
                    )
                    Column {
                        Text(
                            text = "link host",
                            color = FlipPadColors.OledInk,
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.Light,
                            fontSize = 20.sp,
                            letterSpacing = (-0.25).sp,
                        )
                        Text(
                            text = status.label + (status.detail?.let { " • $it" } ?: ""),
                            color = FlipPadColors.OledMicro,
                            fontFamily = RedHatMonoFamily,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OledBracketBox(
                        text = when (activeMode) {
                            TransportMode.BLUETOOTH_HID -> "BT HID"
                            TransportMode.WIFI_UDP -> "WIFI"
                            TransportMode.USB_ADB -> "USB"
                        },
                        textColor = statusColorOled,
                        strokeColor = statusColorOled.copy(alpha = 0.7f),
                    )
                    Text(
                        text = status.rttMs?.let { "${it} ms rtt" } ?: status.state.name.lowercase(),
                        color = FlipPadColors.OledInkSecondary,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                    )
                }
            }
        }

        // Transport Switcher Ceramic Module
        CeramicPanel(
            title = "transport link",
            trailing = {
                MicroBadge(
                    text = status.state.name,
                    textColor = statusColorCeramic,
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TransportModeCard(
                    label = "BT HID",
                    sub = "no pc app",
                    icon = Icons.Rounded.Bluetooth,
                    selected = activeMode == TransportMode.BLUETOOTH_HID,
                    onClick = {
                        if (activeMode != TransportMode.BLUETOOTH_HID && status.state == LinkState.CONNECTED) {
                            pendingSwitchMode = TransportMode.BLUETOOTH_HID
                        } else {
                            onSwitchMode(TransportMode.BLUETOOTH_HID)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                TransportModeCard(
                    label = "WI-FI",
                    sub = "lan / ts",
                    icon = Icons.Rounded.Wifi,
                    selected = activeMode == TransportMode.WIFI_UDP,
                    onClick = {
                        if (activeMode != TransportMode.WIFI_UDP && status.state == LinkState.CONNECTED) {
                            pendingSwitchMode = TransportMode.WIFI_UDP
                        } else {
                            onSwitchMode(TransportMode.WIFI_UDP)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                TransportModeCard(
                    label = "USB",
                    sub = if (usbSubMode == UsbSubMode.AOA) "aoa" else "adb",
                    icon = Icons.Rounded.Cable,
                    selected = activeMode == TransportMode.USB_ADB,
                    onClick = {
                        if (activeMode != TransportMode.USB_ADB && status.state == LinkState.CONNECTED) {
                            pendingSwitchMode = TransportMode.USB_ADB
                        } else {
                            onSwitchMode(TransportMode.USB_ADB)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            if (!status.incompatibilityHint.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(FlipPadColors.StatusErrWashCeramic, RoundedCornerShape(6.dp))
                        .border(1.dp, FlipPadColors.StatusErrCeramic.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = "Transport incompatibility warning",
                        tint = FlipPadColors.StatusErrCeramic,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = status.incompatibilityHint.orEmpty(),
                        color = FlipPadColors.StatusErrCeramic,
                        fontFamily = HankenGroteskFamily,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        // Mode-specific connection panel
        when (activeMode) {
            TransportMode.BLUETOOTH_HID -> {
                CeramicPanel(
                    title = "bluetooth quick connect",
                    trailing = {
                        MicroBadge(
                            text = if (status.state == LinkState.CONNECTED) "CONNECTED" else if (btRegistered) "READY" else "NO PC APP",
                            textColor = if (status.state == LinkState.CONNECTED || btRegistered) FlipPadColors.StatusOkCeramic else FlipPadColors.InkMuted,
                        )
                    },
                ) {
                    if (!btHasPermission) {
                        TactileButton(
                            label = "GRANT BLUETOOTH PERMISSION",
                            enamelFill = true,
                            onClick = onRequestBtPermission,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 44.dp,
                            fontSize = 10.5.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                    } else if (!btEnabled) {
                        Text(
                            text = "Bluetooth is off. Turn on Bluetooth in Android settings.",
                            color = FlipPadColors.StatusWarnCeramic,
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.5.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                    }

                    if (bondedHosts.isNotEmpty()) {
                        SilkscreenRule(label = "paired pcs")
                        Spacer(Modifier.height(6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            bondedHosts.forEach { host ->
                                val isThisConnected = status.state == LinkState.CONNECTED && status.label == host.name
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        DomedLedJewel(lit = isThisConnected, size = 7.dp)
                                        Column {
                                            Text(
                                                text = host.name,
                                                color = FlipPadColors.InkPrimary,
                                                fontFamily = HankenGroteskFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = if (isThisConnected) "Connected • BT HID" else host.address,
                                                color = if (isThisConnected) FlipPadColors.StatusOkCeramic else FlipPadColors.InkMuted,
                                                fontFamily = RedHatMonoFamily,
                                                fontSize = 10.5.sp,
                                            )
                                        }
                                    }
                                    TactileButton(
                                        label = if (isThisConnected) "DROP" else "CONNECT",
                                        enamelFill = !isThisConnected,
                                        active = isThisConnected,
                                        onClick = { if (isThisConnected) onDisconnect() else onConnect(host.address) },
                                        hapticsEnabled = settings.hapticsEnabled,
                                        height = 40.dp,
                                        fontSize = 10.5.sp,
                                        modifier = Modifier.width(92.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "Works on Windows, Mac, Linux & TVs with zero PC app. Tap Pair New PC below, then add your phone in your PC's Bluetooth settings.",
                            color = FlipPadColors.InkSecondary,
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TactileButton(
                            label = "PAIR NEW PC (120s)",
                            enamelFill = true,
                            onClick = {
                                if (!btHasPermission) {
                                    onRequestBtPermission()
                                } else {
                                    onMakeBtDiscoverable()
                                }
                            },
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 48.dp,
                            fontSize = 10.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TactileButton(
                            label = "",
                            icon = Icons.Rounded.Refresh,
                            onClick = onRefreshBonded,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 48.dp,
                            contentDescriptionOverride = "Refresh paired Bluetooth devices",
                            modifier = Modifier.width(48.dp),
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics {
                                role = Role.Button
                                stateDescription = if (btHelpExpanded) "Expanded" else "Collapsed"
                            }
                            .clickable(role = Role.Button) { btHelpExpanded = !btHelpExpanded }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "troubleshooting & sdp profile",
                            color = FlipPadColors.InkSecondary,
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                        )
                        Icon(
                            imageVector = if (btHelpExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = FlipPadColors.InkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    AnimatedVisibility(visible = btHelpExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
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
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                TactileButton(
                                    label = if (btRegistered) "RE-REG SDP" else "REG SDP",
                                    onClick = onRegisterBt,
                                    hapticsEnabled = settings.hapticsEnabled,
                                    height = 40.dp,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                TactileButton(
                                    label = "TEST CURSOR",
                                    active = status.state == LinkState.CONNECTED,
                                    onClick = onTestBtWiggle,
                                    hapticsEnabled = settings.hapticsEnabled,
                                    height = 40.dp,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            OledCavity(
                                cornerRadius = 8.dp,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "DESC ${btDiagnostics.descriptorBytes}B • ${btDiagnostics.protocolLabel}",
                                        color = FlipPadColors.OledInkSecondary,
                                        fontFamily = RedHatMonoFamily,
                                        fontSize = 10.5.sp,
                                    )
                                    Text(
                                        text = "TX ${btDiagnostics.reportsSent} / FAIL ${btDiagnostics.reportsFailed}",
                                        color = if (btDiagnostics.reportsFailed > 0L) FlipPadColors.StatusErrOled else FlipPadColors.StatusOkOled,
                                        fontFamily = RedHatMonoFamily,
                                        fontSize = 10.5.sp,
                                    )
                                }
                            }
                            if (!btDiagnostics.lastSendError.isNullOrBlank()) {
                                Text(
                                    text = btDiagnostics.lastSendError,
                                    color = FlipPadColors.StatusErrCeramic,
                                    fontFamily = RedHatMonoFamily,
                                    fontSize = 10.5.sp,
                                )
                            }
                        }
                    }
                }
            }

            TransportMode.WIFI_UDP -> {
                CeramicPanel(
                    title = "wi-fi quick connect",
                    trailing = {
                        MicroBadge(
                            text = status.rttMs?.let { "${it} ms" } ?: if (discoveredHosts.isNotEmpty()) "${discoveredHosts.size} READY" else "AUTO",
                            textColor = if (status.state == LinkState.CONNECTED || discoveredHosts.isNotEmpty()) FlipPadColors.StatusOkCeramic else FlipPadColors.InkMuted,
                        )
                    },
                ) {
                    if (pendingApproval != null) {
                        OledCavity(
                            cornerRadius = 10.dp,
                            borderColor = FlipPadColors.LedAmberCore,
                            contentPadding = PaddingValues(12.dp),
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Assertive },
                            ) {
                                Text(
                                    text = "approve on ${pendingApproval.hostName.lowercase()}",
                                    color = FlipPadColors.OledAmber,
                                    fontFamily = HankenGroteskFamily,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 13.sp,
                                )
                                Text(
                                    text = "Click Allow on your PC window and confirm code (${approvalRemainingSec}s left):",
                                    color = FlipPadColors.OledInkSecondary,
                                    fontFamily = HankenGroteskFamily,
                                    fontSize = 11.5.sp,
                                )
                                Text(
                                    text = pendingApproval.verifyCode,
                                    color = FlipPadColors.OledInk,
                                    fontFamily = RedHatMonoFamily,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 26.sp,
                                    letterSpacing = 4.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        TactileButton(
                            label = "CANCEL REQUEST",
                            active = true,
                            onClick = onDisconnect,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 40.dp,
                            fontSize = 10.5.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }

                    if (discoveredHosts.isNotEmpty()) {
                        SilkscreenRule(label = "nearby pcs")
                        Spacer(Modifier.height(6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            discoveredHosts.forEach { host ->
                                val isThisConnected = status.state == LinkState.CONNECTED && status.label == host.name
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        DomedLedJewel(lit = isThisConnected, size = 7.dp)
                                        Column {
                                            Text(
                                                text = if (host.encSupported) "${host.name} • E2E" else host.name,
                                                color = FlipPadColors.InkPrimary,
                                                fontFamily = HankenGroteskFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = if (isThisConnected) "Connected • ${status.rttMs ?: 0}ms" else host.ip,
                                                color = if (isThisConnected) FlipPadColors.StatusOkCeramic else FlipPadColors.InkMuted,
                                                fontFamily = RedHatMonoFamily,
                                                fontSize = 10.5.sp,
                                            )
                                        }
                                    }
                                    TactileButton(
                                        label = if (isThisConnected) "DROP" else "CONNECT",
                                        enamelFill = !isThisConnected,
                                        active = isThisConnected,
                                        onClick = { if (isThisConnected) onDisconnect() else onConnectDiscovered(host) },
                                        hapticsEnabled = settings.hapticsEnabled,
                                        height = 40.dp,
                                        fontSize = 10.5.sp,
                                        modifier = Modifier.width(92.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "Scanning for FlipPad on your Wi-Fi… Open FlipPad Companion on your PC and it will appear automatically.",
                            color = FlipPadColors.InkSecondary,
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TactileButton(
                            label = if (isScanning) "SCANNING…" else "RESCAN WI-FI",
                            active = isScanning,
                            onClick = onScanLan,
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 42.dp,
                            fontSize = 10.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (status.state == LinkState.CONNECTED || status.state == LinkState.CONNECTING) {
                            TactileButton(
                                label = "DISCONNECT",
                                onClick = onDisconnect,
                                hapticsEnabled = settings.hapticsEnabled,
                                height = 42.dp,
                                fontSize = 10.5.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    val offlineSaved = hostProfiles.filter { p ->
                        discoveredHosts.none { d -> d.ip == p.lanIp || (d.hostId != null && d.hostId == p.id) }
                    }
                    if (offlineSaved.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        SilkscreenRule(label = "saved pcs (${offlineSaved.size})")
                        Spacer(Modifier.height(4.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            offlineSaved.forEach { profile ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = profile.name,
                                            color = FlipPadColors.InkPrimary,
                                            fontFamily = HankenGroteskFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = profile.lanIp.ifBlank { profile.tailscaleIp },
                                            color = FlipPadColors.InkMuted,
                                            fontFamily = RedHatMonoFamily,
                                            fontSize = 10.5.sp,
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TactileButton(
                                            label = "LINK",
                                            active = true,
                                            onClick = { onConnectHostProfile(profile) },
                                            hapticsEnabled = settings.hapticsEnabled,
                                            height = 38.dp,
                                            fontSize = 10.5.sp,
                                            modifier = Modifier.width(62.dp),
                                        )
                                        IconButton(
                                            onClick = { pendingDeleteProfile = profile },
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = "Delete profile ${profile.name}",
                                                tint = FlipPadColors.InkSecondary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics {
                                role = Role.Button
                                stateDescription = if (manualWifiExpanded) "Expanded" else "Collapsed"
                            }
                            .clickable(role = Role.Button) { manualWifiExpanded = !manualWifiExpanded }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "manual ip & tailscale",
                            color = FlipPadColors.InkSecondary,
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                        )
                        Icon(
                            imageVector = if (manualWifiExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = FlipPadColors.InkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    AnimatedVisibility(visible = manualWifiExpanded) {
                        val parsedPort = wifiPortDraft.trim().toIntOrNull()
                        val portInvalid = wifiPortDraft.isNotBlank() && (parsedPort == null || parsedPort !in 1..65535)
                        val hostTrimmed = wifiHostDraft.trim().ifEmpty { tailscaleDraft.trim() }
                        val hostInvalid = hostTrimmed.isNotEmpty() && !hostTokenRegex.matches(hostTrimmed)
                        Column(modifier = Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            HardwareTextField("LAN IP (e.g. 192.168.1.42)", wifiHostDraft, { wifiHostDraft = it }, Modifier.fillMaxWidth(), isError = wifiHostDraft.isNotBlank() && !hostTokenRegex.matches(wifiHostDraft.trim()))
                            HardwareTextField("Tailscale IP (100.x.y.z)", tailscaleDraft, { tailscaleDraft = it }, Modifier.fillMaxWidth(), isError = tailscaleDraft.isNotBlank() && !hostTokenRegex.matches(tailscaleDraft.trim()))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                HardwareTextField(
                                    "Port (1-65535)",
                                    wifiPortDraft,
                                    { wifiPortDraft = it },
                                    Modifier.weight(1f),
                                    keyboardType = KeyboardType.Number,
                                    isError = portInvalid,
                                )
                                HardwareTextField(
                                    "PIN (optional)",
                                    pinDraft,
                                    { pinDraft = it },
                                    Modifier.weight(1f),
                                    keyboardType = KeyboardType.NumberPassword,
                                    isPassword = true,
                                )
                            }
                            if (portInvalid) {
                                Text(
                                    text = "Port must be between 1 and 65535.",
                                    color = FlipPadColors.StatusErrCeramic,
                                    fontFamily = RedHatMonoFamily,
                                    fontSize = 10.5.sp,
                                )
                            }
                            if (hostInvalid) {
                                Text(
                                    text = "Enter a valid IP address or hostname.",
                                    color = FlipPadColors.StatusErrCeramic,
                                    fontFamily = RedHatMonoFamily,
                                    fontSize = 10.5.sp,
                                )
                            }
                            TactileButton(
                                label = "CONNECT MANUAL IP",
                                enamelFill = true,
                                onClick = {
                                    if (portInvalid) {
                                        onShowMessage("Port must be 1–65535")
                                        return@TactileButton
                                    }
                                    if (hostInvalid || hostTrimmed.isEmpty()) {
                                        onShowMessage("Enter a valid LAN or Tailscale IP")
                                        return@TactileButton
                                    }
                                    val portInt = parsedPort ?: 37284
                                    onUpdateSettings {
                                        it.copy(
                                            savedWifiHost = wifiHostDraft.trim(),
                                            savedTailscaleIp = tailscaleDraft.trim(),
                                            wifiPort = portInt,
                                            savedPin = pinDraft.trim(),
                                        )
                                    }
                                    onConnect("$hostTrimmed:$portInt")
                                },
                                hapticsEnabled = settings.hapticsEnabled,
                                height = 48.dp,
                                fontSize = 10.5.sp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            TransportMode.USB_ADB -> {
                val isAoa = usbSubMode == UsbSubMode.AOA
                CeramicPanel(
                    title = if (isAoa) "usb cable (direct aoa)" else "usb cable (adb tunnel)",
                    trailing = {
                        MicroBadge(
                            text = status.rttMs?.let { "${it} ms" } ?: if (isAoa) "NO USB DEBUG" else "127.0.0.1:${settings.usbPort}",
                            textColor = if (status.rttMs != null) FlipPadColors.StatusOkCeramic else if (isAoa) FlipPadColors.StatusCyanCeramic else FlipPadColors.InkMuted,
                        )
                    },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TactileButton(
                            label = UsbSubMode.AOA.label,
                            active = isAoa,
                            onClick = { onSelectUsbSubMode(UsbSubMode.AOA) },
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 36.dp,
                            fontSize = 10.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TactileButton(
                            label = UsbSubMode.ADB.label,
                            active = !isAoa,
                            onClick = { onSelectUsbSubMode(UsbSubMode.ADB) },
                            hapticsEnabled = settings.hapticsEnabled,
                            height = 36.dp,
                            fontSize = 10.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OledCavity(
                        cornerRadius = 8.dp,
                        contentPadding = PaddingValues(10.dp),
                    ) {
                        if (isAoa) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("1. Plug in USB cable (NO USB Debugging, NO Tethering)", color = FlipPadColors.OledInkSecondary, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                                Text("2. FlipPad Companion switches phone into AOA mode", color = FlipPadColors.OledInkSecondary, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                                Text(
                                    "   Tap ALLOW on Android USB Accessory prompt",
                                    color = FlipPadColors.OledAmber,
                                    fontFamily = RedHatMonoFamily,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 10.5.sp,
                                )
                                Text("3. Sub-1ms direct bulk USB (first PC use needs WinUSB)", color = FlipPadColors.OledInkSecondary, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("1. Connect phone via USB cable (USB Debugging ON)", color = FlipPadColors.OledInkSecondary, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                                Text("2. FlipPad Companion auto-bridges USB, or run:", color = FlipPadColors.OledInkSecondary, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                                Text(
                                    "   adb reverse tcp:${settings.usbPort} tcp:${settings.usbPort}",
                                    color = FlipPadColors.OledAmber,
                                    fontFamily = RedHatMonoFamily,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 10.5.sp,
                                )
                                Text("3. Tap CONNECT USB below (sub-5ms wire latency)", color = FlipPadColors.OledInkSecondary, fontFamily = RedHatMonoFamily, fontSize = 10.5.sp)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val isConnected = status.state == LinkState.CONNECTED
                    val isConnecting = status.state == LinkState.CONNECTING
                    TactileButton(
                        label = when {
                            isConnected -> "DISCONNECT USB"
                            isConnecting -> "CANCEL"
                            isAoa -> "CONNECT USB (AOA)"
                            else -> "CONNECT USB (ADB)"
                        },
                        enamelFill = !isConnected && !isConnecting,
                        active = isConnected || isConnecting,
                        onClick = {
                            if (isConnected || isConnecting) {
                                onDisconnect()
                            } else if (isAoa) {
                                onConnect(null)
                            } else {
                                onConnect("127.0.0.1:${settings.usbPort}")
                            }
                        },
                        hapticsEnabled = settings.hapticsEnabled,
                        height = 46.dp,
                        fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Wake-on-LAN
        CeramicPanel(
            title = "wake-on-lan",
            trailing = { MicroBadge(text = "UDP :9", textColor = FlipPadColors.StatusCyanCeramic) },
        ) {
            val macInvalid = wolMacDraft.isNotBlank() && WakeOnLan.parseMacBytes(wolMacDraft) == null
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HardwareTextField(
                    label = "PC MAC (AA:BB:CC:DD:EE:FF)",
                    value = wolMacDraft,
                    onValueChange = { wolMacDraft = it },
                    modifier = Modifier.weight(1.4f),
                    isError = macInvalid,
                )
                TactileButton(
                    label = "WAKE PC",
                    active = true,
                    onClick = {
                        if (WakeOnLan.parseMacBytes(wolMacDraft) == null) {
                            onShowMessage("Enter a valid MAC (AA:BB:CC:DD:EE:FF)")
                        } else {
                            onSendWol(wolMacDraft)
                        }
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 50.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(0.75f),
                )
            }
            if (macInvalid) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Format: AA:BB:CC:DD:EE:FF (LAN broadcast only).",
                    color = FlipPadColors.StatusErrCeramic,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                )
            }
        }

        // Quick status & controls using all passed sensor/audio/update callbacks
        CeramicPanel(
            title = "instrument status & quick tools",
            trailing = {
                MicroBadge(
                    text = "${sensorKind.label} • ${sensorHealth.label}",
                    textColor = if (sensorHealth == MotionEngine.SensorHealth.OK) FlipPadColors.StatusOkCeramic else FlipPadColors.StatusWarnCeramic,
                )
            },
        ) {
            Text(
                text = "Air-mouse: ${if (airMouseAvailable) "ready" else "n/a"} • Tilt steer: ${if (tiltSteeringAvailable) "ready" else "n/a"} • Gyro mode: ${settings.gamepadGyroMode.label}",
                color = FlipPadColors.InkSecondary,
                fontFamily = RedHatMonoFamily,
                fontSize = 10.5.sp,
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TactileButton(
                    label = "CAL",
                    onClick = onCalibrateGyro,
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Calibrate gyroscope",
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "ZERO",
                    onClick = onResetGyroBias,
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Reset gyro bias",
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "MODE",
                    onClick = {
                        val entries = GamepadGyroMode.entries
                        val next = entries[(settings.gamepadGyroMode.ordinal + 1) % entries.size]
                        onChangeGamepadGyroMode(next)
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Cycle gamepad gyro mode",
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "CHIME",
                    onClick = { onPreviewSound(settings.soundProfile) },
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Preview switch sound",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            val updLabel = when (updateState) {
                UpdateState.Idle -> "UPDATES: IDLE"
                UpdateState.Checking -> "CHECKING…"
                is UpdateState.UpToDate -> "UP TO DATE"
                is UpdateState.Available -> "UPDATE v${updateState.release.version}"
                is UpdateState.Downloading -> "DOWNLOADING…"
                is UpdateState.Verifying -> "VERIFYING…"
                is UpdateState.Countdown -> "INSTALL IN ${updateState.secondsRemaining}s"
                is UpdateState.Ready -> "READY TO INSTALL"
                is UpdateState.NeedsPermission -> "ALLOW INSTALLS"
                is UpdateState.Error -> "UPDATE ERROR"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = updLabel,
                    color = FlipPadColors.InkSecondary,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "MODE: ${settings.updateMode.name.take(4)}",
                    onClick = {
                        val entries = UpdateMode.entries
                        val next = entries[(settings.updateMode.ordinal + 1) % entries.size]
                        onSetUpdateMode(next)
                    },
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 40.dp,
                    fontSize = 10.sp,
                    contentDescriptionOverride = "Cycle update mode",
                    modifier = Modifier.width(92.dp),
                )
                when (updateState) {
                    is UpdateState.Available -> TactileButton("GET", onDownloadAndInstallUpdate, Modifier.width(64.dp), enamelFill = true, hapticsEnabled = settings.hapticsEnabled, height = 40.dp, fontSize = 10.sp)
                    is UpdateState.Downloading, is UpdateState.Verifying, is UpdateState.Countdown -> TactileButton("STOP", onCancelUpdate, Modifier.width(64.dp), active = true, hapticsEnabled = settings.hapticsEnabled, height = 40.dp, fontSize = 10.sp)
                    is UpdateState.Ready -> TactileButton("INST", onInstallReadyUpdate, Modifier.width(64.dp), enamelFill = true, hapticsEnabled = settings.hapticsEnabled, height = 40.dp, fontSize = 10.sp)
                    is UpdateState.NeedsPermission -> TactileButton("PERM", onOpenInstallPermission, Modifier.width(64.dp), enamelFill = true, hapticsEnabled = settings.hapticsEnabled, height = 40.dp, fontSize = 10.sp)
                    else -> TactileButton("CHK", onCheckForUpdates, Modifier.width(64.dp), hapticsEnabled = settings.hapticsEnabled, height = 40.dp, fontSize = 10.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TactileButton(
                    label = "OLED",
                    icon = Icons.Rounded.DarkMode,
                    active = settings.oledDimMode,
                    onClick = onTriggerOledDim,
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 48.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Enable OLED ultra-dim mode",
                    modifier = Modifier.weight(1f),
                )
                TactileButton(
                    label = "SETTINGS",
                    icon = Icons.Rounded.Settings,
                    onClick = onOpenSettings,
                    hapticsEnabled = settings.hapticsEnabled,
                    height = 48.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1.3f),
                )
            }
        }

        // Collapsible Live Diagnostics OLED Terminal
        CeramicPanel(
            title = "diagnostics (${diagnosticsLog.size})",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(redactDiagnosticsLog(diagnosticsLog)))
                            onShowMessage("Copied ${diagnosticsLog.size} redacted log lines")
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy redacted diagnostics log",
                            tint = FlipPadColors.InkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onClearLog,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear diagnostics log",
                            tint = FlipPadColors.InkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { logExpanded = !logExpanded },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (logExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (logExpanded) "Collapse diagnostics log" else "Expand diagnostics log",
                            tint = FlipPadColors.AmberInkCeramic,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
        ) {
            AnimatedVisibility(visible = logExpanded) {
                OledCavity(
                    cornerRadius = 8.dp,
                    contentPadding = PaddingValues(10.dp),
                ) {
                    Text(
                        text = if (diagnosticsLog.isEmpty()) "No events logged yet." else diagnosticsLog.takeLast(40).joinToString("\n"),
                        color = FlipPadColors.OledInkSecondary,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                    )
                }
            }
            if (!logExpanded) {
                Text(
                    text = diagnosticsLog.lastOrNull() ?: "Tap chevron to inspect live link events",
                    color = FlipPadColors.InkSecondary,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp)
                        .clickable { logExpanded = true }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }

    pendingDeleteProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Forget \"${profile.name}\"?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Text(
                    "Removing this saved PC deletes its pinned fingerprint and saved auth token. You will need to pair again next time.",
                    fontFamily = HankenGroteskFamily,
                    fontSize = 12.5.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteProfile = null
                        onDeleteHostProfile(profile.id)
                    },
                ) {
                    Text("FORGET", color = FlipPadColors.StatusErrCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProfile = null }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    pendingSwitchMode?.let { nextMode ->
        AlertDialog(
            onDismissRequest = { pendingSwitchMode = null },
            containerColor = FlipPadColors.Ceramic,
            titleContentColor = FlipPadColors.InkPrimary,
            textContentColor = FlipPadColors.InkSecondary,
            title = {
                Text("Switch transport?", fontFamily = HankenGroteskFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            },
            text = {
                Text(
                    "Switching to ${nextMode.name.replace('_', ' ')} will disconnect the active session.",
                    fontFamily = HankenGroteskFamily,
                    fontSize = 12.5.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingSwitchMode = null
                        onSwitchMode(nextMode)
                    },
                ) {
                    Text("SWITCH", color = FlipPadColors.AmberInkCeramic, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSwitchMode = null }) {
                    Text("CANCEL", color = FlipPadColors.InkSecondary, fontFamily = HankenGroteskFamily)
                }
            },
        )
    }

    if (pendingApproval != null) {
        val codeValid = pendingApproval.verifyCode.isNotBlank()
        AlertDialog(
            onDismissRequest = { /* Require explicit Cancel to avoid accidental pairing abort */ },
            containerColor = FlipPadColors.OledBg,
            titleContentColor = FlipPadColors.OledAmber,
            textContentColor = FlipPadColors.OledInkSecondary,
            title = {
                Text(
                    text = "Pair with ${pendingApproval.hostName}?",
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (codeValid) {
                        Text(
                            text = "Confirm this code matches your PC window, then click Allow on the PC (${approvalRemainingSec}s left):",
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.sp,
                        )
                        Text(
                            text = pendingApproval.verifyCode,
                            color = FlipPadColors.OledInk,
                            fontFamily = RedHatMonoFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 28.sp,
                            letterSpacing = 4.sp,
                        )
                    } else {
                        Text(
                            text = "Missing verification code from host — cancel and retry pairing.",
                            color = FlipPadColors.StatusErrOled,
                            fontFamily = HankenGroteskFamily,
                            fontSize = 12.sp,
                        )
                    }
                }
            },
            confirmButton = {
                if (codeValid) {
                    TextButton(onClick = { onShowMessage("Click Allow on ${pendingApproval.hostName} to finish") }) {
                        Text("WAITING…", color = FlipPadColors.OledAmber, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDisconnect) {
                    Text("CANCEL", color = FlipPadColors.StatusErrOled, fontFamily = HankenGroteskFamily, fontWeight = FontWeight.Bold)
                }
            },
        )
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
            .heightIn(min = 74.dp)
            .semantics {
                role = Role.Tab
                this.selected = selected
            }
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) FlipPadColors.InkPrimary else FlipPadColors.CeramicHi)
            .border(
                1.dp,
                if (selected) FlipPadColors.ChassisChannel else FlipPadColors.HairlineRule,
                RoundedCornerShape(8.dp),
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        DomedLedJewel(lit = selected, size = 6.dp)
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) FlipPadColors.OledInk else FlipPadColors.InkSecondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            color = if (selected) FlipPadColors.OledInk else FlipPadColors.InkPrimary,
            fontFamily = HankenGroteskFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = sub,
            color = if (selected) FlipPadColors.OledMicro else FlipPadColors.InkMuted,
            fontFamily = RedHatMonoFamily,
            fontSize = 10.5.sp,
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
    isError: Boolean = false,
    isPassword: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontFamily = HankenGroteskFamily, fontSize = 11.sp, maxLines = 1) },
        singleLine = true,
        isError = isError,
        visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        textStyle = TextStyle(fontFamily = RedHatMonoFamily, fontSize = 12.sp, color = FlipPadColors.InkPrimary),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = FlipPadColors.InkPrimary,
            unfocusedBorderColor = FlipPadColors.HairlineRule,
            focusedContainerColor = FlipPadColors.CeramicLo,
            unfocusedContainerColor = FlipPadColors.CeramicLo,
            cursorColor = FlipPadColors.AmberInkCeramic,
        ),
        shape = RoundedCornerShape(7.dp),
        modifier = modifier,
    )
}
