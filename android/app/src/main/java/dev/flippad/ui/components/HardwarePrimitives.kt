package dev.flippad.ui.components

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.ui.theme.FlipPadColors

enum class FlipPadTab(val label: String, val icon: ImageVector) {
    PAD("PAD", Icons.Rounded.TouchApp),
    GAME("GAME", Icons.Rounded.SportsEsports),
    KEY("KEY", Icons.Rounded.Keyboard),
    DECK("DECK", Icons.Rounded.Dashboard),
    LINK("LINK", Icons.Rounded.Link),
}

fun View.flippadTick(enabled: Boolean) {
    if (enabled) {
        performHapticFeedback(
            HapticFeedbackConstants.CLOCK_TICK,
            HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
        )
    }
}

fun View.flippadClick(enabled: Boolean) {
    if (enabled) {
        performHapticFeedback(
            HapticFeedbackConstants.VIRTUAL_KEY,
            HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
        )
    }
}

@Composable
fun StatusLed(
    color: Color,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.size(size + 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size + 4.dp)
                .background(color.copy(alpha = 0.24f), CircleShape),
        )
        Box(
            modifier = Modifier
                .size(size)
                .background(color, CircleShape),
        )
    }
}

@Composable
fun HardwareCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    borderColor: Color = FlipPadColors.BorderHairline,
    backgroundColor: Color = FlipPadColors.SurfaceCharcoal,
    contentPadding: PaddingValues = PaddingValues(10.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        color = backgroundColor,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .drawBehind {
                    // Subtle top-edge milled bezel highlight
                    drawLine(
                        color = FlipPadColors.SpecularTop,
                        start = Offset(8f, 1f),
                        end = Offset(size.width - 8f, 1f),
                        strokeWidth = 1f,
                    )
                }
                .padding(contentPadding),
        ) {
            if (title != null || trailing != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (title != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(11.dp)
                                    .background(FlipPadColors.FlipperOrange, CircleShape),
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = title.uppercase(),
                                style = MaterialTheme.typography.titleSmall,
                                color = FlipPadColors.FlipperAmber,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    trailing?.invoke()
                }
            }
            content()
        }
    }
}

@Composable
fun MicroBadge(
    text: String,
    textColor: Color = FlipPadColors.TextPrimary,
    backgroundColor: Color = FlipPadColors.KeycapElevated,
    borderColor: Color = FlipPadColors.BorderHairline,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(backgroundColor, RoundedCornerShape(3.dp))
            .border(1.dp, borderColor, RoundedCornerShape(3.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            letterSpacing = 0.5.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun TactileButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subLabel: String? = null,
    active: Boolean = false,
    accent: Color = FlipPadColors.FlipperOrange,
    enabled: Boolean = true,
    hapticsEnabled: Boolean = true,
    fontSize: TextUnit = 11.sp,
    height: Dp = 40.dp,
    ledColor: Color? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
) {
    val view = LocalView.current
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> FlipPadColors.SurfaceCharcoal
            active -> FlipPadColors.KeycapPressed
            else -> FlipPadColors.KeycapElevated
        },
        animationSpec = tween(70),
        label = "btnBg",
    )
    val border by animateColorAsState(
        targetValue = when {
            !enabled -> FlipPadColors.BorderHairline.copy(alpha = 0.5f)
            active -> accent
            else -> FlipPadColors.BorderStrong
        },
        animationSpec = tween(70),
        label = "btnBorder",
    )
    val fg = when {
        !enabled -> FlipPadColors.TextMuted.copy(alpha = 0.45f)
        active -> accent
        else -> FlipPadColors.TextPrimary
    }

    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .drawBehind {
                // Tactile keycap bevel: top specular edge + recessed bottom lip
                if (enabled) {
                    drawLine(
                        color = if (active) accent.copy(alpha = 0.25f) else FlipPadColors.SpecularTop,
                        start = Offset(4f, 1f),
                        end = Offset(size.width - 4f, 1f),
                        strokeWidth = 1f,
                    )
                }
                val lipColor = if (active) accent.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.55f)
                drawLine(
                    color = lipColor,
                    start = Offset(0f, size.height - 1.5f),
                    end = Offset(size.width, size.height - 1.5f),
                    strokeWidth = 3f,
                )
            }
            .clickable(enabled = enabled) {
                view.flippadTick(hapticsEnabled)
                onClick()
            }
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (ledColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(5.dp)
                    .background(ledColor, CircleShape),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = iconTint ?: fg,
                        modifier = Modifier.size(14.dp),
                    )
                    if (label.isNotEmpty()) {
                        Spacer(Modifier.width(4.dp))
                    }
                }
                if (label.isNotEmpty()) {
                    Text(
                        text = label,
                        color = fg,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = fontSize,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (subLabel != null) {
                Text(
                    text = subLabel,
                    color = if (active) accent.copy(alpha = 0.85f) else FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 8.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
fun SegmentedHardwareTabs(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hapticsEnabled: Boolean = true,
) {
    val view = LocalView.current
    Row(
        modifier = modifier
            .height(34.dp)
            .background(FlipPadColors.SurfaceCharcoal, RoundedCornerShape(3.dp))
            .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items.forEachIndexed { index, item ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (selected) FlipPadColors.FlipperOrange else Color.Transparent)
                    .clickable {
                        if (!selected) {
                            view.flippadTick(hapticsEnabled)
                            onSelect(index)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = item,
                    color = if (selected) FlipPadColors.TextDark else FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
fun TopHardwareBar(
    transportShort: String,
    statusColor: Color,
    rttMs: Int?,
    batteryPercent: Int,
    oledDimActive: Boolean,
    onTransportClick: () -> Unit,
    onOledToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Strictly tuned for 360dp portrait floor (720px @ 2x) with zero wrapping/overflow.
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp),
        color = FlipPadColors.SurfaceCharcoal,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Left: Flipper-style pixel brand badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .background(FlipPadColors.FlipperOrange, RoundedCornerShape(2.dp))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "FLIP-PAD",
                            color = FlipPadColors.TextDark,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Black,
                            fontSize = 10.sp,
                            letterSpacing = 0.8.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    // Status dot + transport pill + optional RTT
                    Row(
                        modifier = Modifier
                            .height(26.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(FlipPadColors.KeycapElevated)
                            .border(1.dp, statusColor.copy(alpha = 0.5f), RoundedCornerShape(3.dp))
                            .clickable(onClick = onTransportClick)
                            .padding(horizontal = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StatusLed(color = statusColor, size = 6.dp)
                        Text(
                            text = transportShort,
                            color = FlipPadColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (rttMs != null) {
                            Text(
                                text = "${rttMs}ms",
                                color = FlipPadColors.FlipperAmber,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                                fontSize = 9.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                // Right: OLED Dim toggle + Battery %
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                if (oledDimActive) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated,
                            )
                            .border(
                                1.dp,
                                if (oledDimActive) FlipPadColors.FlipperOrange else FlipPadColors.BorderHairline,
                                RoundedCornerShape(3.dp),
                            )
                            .clickable(onClick = onOledToggle),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BrightnessLow,
                            contentDescription = "OLED dim toggle",
                            tint = if (oledDimActive) FlipPadColors.FlipperOrange else FlipPadColors.TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .height(26.dp)
                            .background(FlipPadColors.KeycapElevated, RoundedCornerShape(3.dp))
                            .border(1.dp, FlipPadColors.BorderHairline, RoundedCornerShape(3.dp))
                            .padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val battColor = when {
                            batteryPercent <= 15 -> FlipPadColors.StatusRed
                            batteryPercent <= 35 -> FlipPadColors.FlipperAmber
                            else -> FlipPadColors.StatusGreen
                        }
                        Icon(
                            imageVector = Icons.Rounded.BatteryStd,
                            contentDescription = "Battery",
                            tint = battColor,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "${batteryPercent.coerceIn(0, 100)}%",
                            color = FlipPadColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(FlipPadColors.BorderHairline),
            )
        }
    }
}

@Composable
fun BottomHardwareNav(
    selectedTab: FlipPadTab,
    onSelect: (FlipPadTab) -> Unit,
    hapticsEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp),
        color = FlipPadColors.SurfaceCharcoal,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(FlipPadColors.BorderHairline),
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlipPadTab.entries.forEach { tab ->
                    val active = tab == selectedTab
                    val tint = if (active) FlipPadColors.FlipperOrange else FlipPadColors.TextMuted
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (!active) {
                                    view.flippadTick(hapticsEnabled)
                                    onSelect(tab)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (active) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth(0.62f)
                                    .height(2.5.dp)
                                    .background(FlipPadColors.FlipperOrange),
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .padding(top = 3.dp)
                                .background(
                                    if (active) FlipPadColors.FlipperWash else Color.Transparent,
                                    RoundedCornerShape(3.dp),
                                )
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = tint,
                                modifier = Modifier.size(19.dp),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = tab.label,
                                color = tint,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (active) FontWeight.Black else FontWeight.SemiBold,
                                fontSize = 9.sp,
                                letterSpacing = 0.7.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CornerBracketOverlay(
    color: Color = FlipPadColors.FlipperDim,
    length: Dp = 14.dp,
    strokeWidth: Dp = 1.5.dp,
    inset: Dp = 6.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val len = length.toPx()
        val sw = strokeWidth.toPx()
        val pad = inset.toPx()
        val w = size.width
        val h = size.height
        // Top-left
        drawLine(color, Offset(pad, pad), Offset(pad + len, pad), sw, StrokeCap.Square)
        drawLine(color, Offset(pad, pad), Offset(pad, pad + len), sw, StrokeCap.Square)
        // Top-right
        drawLine(color, Offset(w - pad, pad), Offset(w - pad - len, pad), sw, StrokeCap.Square)
        drawLine(color, Offset(w - pad, pad), Offset(w - pad, pad + len), sw, StrokeCap.Square)
        // Bottom-left
        drawLine(color, Offset(pad, h - pad), Offset(pad + len, h - pad), sw, StrokeCap.Square)
        drawLine(color, Offset(pad, h - pad), Offset(pad, h - pad - len), sw, StrokeCap.Square)
        // Bottom-right
        drawLine(color, Offset(w - pad, h - pad), Offset(w - pad - len, h - pad), sw, StrokeCap.Square)
        drawLine(color, Offset(w - pad, h - pad), Offset(w - pad, h - pad - len), sw, StrokeCap.Square)
    }
}

@Composable
fun OledDimOverlay(
    transportShort: String,
    batteryPercent: Int,
    onWake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(FlipPadColors.OledScrim)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onWake() })
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "FLIP-PAD // $transportShort // $batteryPercent%",
                color = FlipPadColors.FlipperDim.copy(alpha = 0.7f),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                letterSpacing = 1.sp,
            )
            Text(
                text = "OLED DIM • DOUBLE-TAP TO WAKE",
                color = FlipPadColors.TextMuted.copy(alpha = 0.45f),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 0.8.sp,
            )
        }
    }
}
