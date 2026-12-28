package dev.flippad.ui.components

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.hypot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.BuildConfig
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.FlipPadMotion
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.LocalReducedMotion
import dev.flippad.ui.theme.RedHatMonoFamily
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

enum class FlipPadTab(
    val label: String,
    val oledTitle: String,
    val icon: ImageVector,
) {
    PAD("pad", "air mouse", Icons.Rounded.TouchApp),
    GAME("game", "gamepad", Icons.Rounded.SportsEsports),
    KEY("key", "keyboard", Icons.Rounded.Keyboard),
    DECK("deck", "macro deck", Icons.Rounded.Dashboard),
    LINK("link", "link host", Icons.Rounded.Link),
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

/**
 * Generates ONE cached 128x128 monochrome anodized stipple grain brush.
 * Zero per-frame allocation — safe for 60-120fps scrolling and racing telemetry.
 */
@Composable
fun rememberAnodizedGrainBrush(): Brush {
    return remember {
        val size = 128
        val pixels = IntArray(size * size)
        val rng = Random(0xF1197AD)
        for (i in pixels.indices) {
            val dark = rng.nextBoolean()
            val alpha = rng.nextInt(7, 17)
            val v = if (dark) 16 else 255
            pixels[i] = (alpha shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bmp = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    }
}

/**
 * Outer stippled brushed-silver anodized aluminum chassis (`#CACCC7 -> #BFC1BC`).
 * Contains engraved bottom-right `flippad [vX.Y.Z]` chassis badge (`#434642`, 5.27:1 AA).
 */
@Composable
fun AnodizedChassisFrame(
    modifier: Modifier = Modifier,
    showEngravedBadge: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val grainBrush = rememberAnodizedGrainBrush()
    val chassisGradient = remember {
        Brush.verticalGradient(
            colors = listOf(
                FlipPadColors.ChassisTop,
                FlipPadColors.ChassisMid,
                FlipPadColors.ChassisBot,
            ),
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(chassisGradient)
            .drawBehind {
                drawRect(brush = grainBrush)
                // Top specular anodized chamfer + subtle bottom lip
                drawLine(
                    color = FlipPadColors.SpecularTop,
                    start = Offset(0f, 1f),
                    end = Offset(size.width, 1f),
                    strokeWidth = 2f,
                )
                drawLine(
                    color = FlipPadColors.BevelLow,
                    start = Offset(0f, size.height - 1f),
                    end = Offset(size.width, size.height - 1f),
                    strokeWidth = 2f,
                )
            },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content,
            )
            if (showEngravedBadge) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 10.dp, bottom = 3.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "flippad [v${BuildConfig.VERSION_NAME}]",
                        color = FlipPadColors.InkEngraved,
                        fontFamily = RedHatMonoFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 10.5.sp,
                        letterSpacing = 0.25.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/**
 * Matte ceramic off-white modular sub-panel (`#F7F7F5 -> #F4F4F1 -> #F1F1EE`)
 * separated inside the chassis by recessed `#16181A` shadow channels.
 */
@Composable
fun CeramicPanel(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    cornerRadius: Dp = 12.dp,
    borderColor: Color = FlipPadColors.ChassisChannel.copy(alpha = 0.14f),
    backgroundColor: Color = FlipPadColors.Ceramic,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val panelBrush = remember(backgroundColor) {
        if (backgroundColor == FlipPadColors.Ceramic) {
            Brush.verticalGradient(
                colors = listOf(
                    FlipPadColors.CeramicHi,
                    FlipPadColors.Ceramic,
                    FlipPadColors.CeramicLo,
                ),
            )
        } else {
            Brush.verticalGradient(colors = listOf(backgroundColor, backgroundColor))
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(panelBrush)
            .border(1.dp, borderColor, shape)
            .drawBehind {
                // Crisp ceramic plate highlight (top) and bevel shadow (bottom)
                drawLine(
                    color = FlipPadColors.CeramicEdgeHi,
                    start = Offset(14f, 1.2f),
                    end = Offset(size.width - 14f, 1.2f),
                    strokeWidth = 1.6f,
                )
                drawLine(
                    color = FlipPadColors.CeramicEdgeLo,
                    start = Offset(14f, size.height - 1.2f),
                    end = Offset(size.width - 14f, size.height - 1.2f),
                    strokeWidth = 1.6f,
                )
            }
            .padding(contentPadding),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (title != null || trailing != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (title != null) {
                        Text(
                            text = title.lowercase(),
                            fontFamily = HankenGroteskFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.5.sp,
                            letterSpacing = 0.25.sp,
                            color = FlipPadColors.InkLabel,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    trailing?.let {
                        Spacer(Modifier.width(8.dp))
                        it()
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 9.dp)
                        .height(1.dp)
                        .background(FlipPadColors.HairlineRule),
                )
            }
            content()
        }
    }
}

/**
 * Recessed matte-black OLED glass cavity (`#0C0D10 -> #101114` with `#17181C` top sheen).
 * ZERO neon borders — depth comes strictly from inset rim contrast and bottom specular lip.
 */
@Composable
fun OledCavity(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    borderColor: Color = FlipPadColors.OledVoid,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val glassBrush = remember {
        Brush.verticalGradient(
            0.0f to FlipPadColors.OledSheen,
            0.22f to FlipPadColors.OledBg,
            1.0f to FlipPadColors.OledVoid,
        )
    }

    Box(
        modifier = modifier
            .drawBehind {
                // Faint lower aluminum lip under recessed OLED glass
                drawLine(
                    color = Color.White.copy(alpha = 0.55f),
                    start = Offset(10f, size.height + 1f),
                    end = Offset(size.width - 10f, size.height + 1f),
                    strokeWidth = 1.5f,
                )
            }
            .clip(shape)
            .background(glassBrush)
            .border(1.dp, borderColor, shape)
            .drawBehind {
                // Subtle top inset dark cavity edge
                drawLine(
                    color = Color.Black.copy(alpha = 0.72f),
                    start = Offset(0f, 1.5f),
                    end = Offset(size.width, 1.5f),
                    strokeWidth = 3f,
                )
            }
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Thin-stroked OLED rounded bracket box, e.g. `[ 01 ]`, `[ GT ]`, `[ 2MS ]`.
 */
@Composable
fun OledBracketBox(
    text: String,
    modifier: Modifier = Modifier,
    textColor: Color = FlipPadColors.OledInk,
    strokeColor: Color = FlipPadColors.OledStroke,
    fillColor: Color = Color.Transparent,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(fillColor)
            .border(1.dp, strokeColor, RoundedCornerShape(4.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontFamily = RedHatMonoFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 10.5.sp,
            letterSpacing = 0.3.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Authentic dot-matrix vertical LED VU / telemetry column.
 * Ballistics: tau_attack = 16ms, tau_decay = 220ms, peak hold = 600ms, fall = 0.95/s.
 * Automatically stops its frame loop when settled at 0 (zero idle CPU/battery).
 */
@Composable
fun DotMatrixVuColumn(
    level: Float,
    modifier: Modifier = Modifier,
    columns: Int = 3,
    rows: Int = 10,
    dotSize: Dp = 3.dp,
    dotGap: Dp = 2.dp,
    invertRows: Boolean = false,
    accentColor: Color = FlipPadColors.LedAmberCore,
) {
    val reducedMotion = LocalReducedMotion.current
    val clampedTarget = level.coerceIn(0f, 1f)
    val latestTarget by rememberUpdatedState(clampedTarget)

    val displayLevelState = remember { mutableFloatStateOf(clampedTarget) }
    val peakLevelState = remember { mutableFloatStateOf(clampedTarget) }
    var peakHoldUntilNanos by remember { mutableLongStateOf(0L) }

    LaunchedEffect(clampedTarget, reducedMotion) {
        if (reducedMotion) {
            // Quantized step readout when reduced motion is enabled
            displayLevelState.floatValue = clampedTarget
            peakLevelState.floatValue = clampedTarget
            return@LaunchedEffect
        }
        val attackTau = 0.016f
        val decayTau = 0.220f
        val holdNanos = 600_000_000L
        val fallPerSec = 0.95f
        var lastNanos = 0L

        while (true) {
            val done = withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
                lastNanos = frameNanos
                val target = latestTarget
                val current = displayLevelState.floatValue
                val tau = if (target > current) attackTau else decayTau
                val coeff = (1f - exp(-dt / tau)).coerceIn(0f, 1f)
                val next = current + (target - current) * coeff
                val settled = abs(next - target) < 0.004f
                displayLevelState.floatValue = if (settled) {
                    if (target <= 0.004f) 0f else target
                } else {
                    next
                }

                var peak = peakLevelState.floatValue
                if (displayLevelState.floatValue >= peak) {
                    peak = displayLevelState.floatValue
                    peakHoldUntilNanos = frameNanos + holdNanos
                } else if (frameNanos > peakHoldUntilNanos) {
                    peak = (peak - fallPerSec * dt).coerceAtLeast(displayLevelState.floatValue)
                }
                val peakSettled = abs(peak - target) < 0.004f && frameNanos >= peakHoldUntilNanos
                peakLevelState.floatValue = if (peakSettled) {
                    if (target <= 0.004f) 0f else target
                } else {
                    peak
                }

                settled && peakSettled
            }
            if (done) break
        }
    }

    val totalW = dotSize * columns + dotGap * (columns - 1)
    val totalH = dotSize * rows + dotGap * (rows - 1)

    Canvas(modifier = modifier.size(width = totalW, height = totalH)) {
        val dPx = dotSize.toPx()
        val gPx = dotGap.toPx()
        val radius = dPx / 2f
        val lvl = displayLevelState.floatValue.coerceIn(0f, 1f)
        val peak = peakLevelState.floatValue.coerceIn(0f, 1f)
        val litRows = (lvl * rows).roundToInt()
        val peakRow = if (peak > 0.02f) ((peak * rows).roundToInt() - 1).coerceIn(0, rows - 1) else -1

        for (r in 0 until rows) {
            val rowNorm = (r + 1).toFloat() / rows.toFloat()
            val yIndex = if (invertRows) r else (rows - 1 - r)
            val cy = yIndex * (dPx + gPx) + radius
            val isLit = r < litRows
            val isPeak = r == peakRow && !reducedMotion

            val color = when {
                isPeak && rowNorm >= 0.85f -> accentColor
                isPeak -> FlipPadColors.OledDotLit
                !isLit -> FlipPadColors.OledDotOff
                rowNorm >= 0.88f -> accentColor
                rowNorm >= 0.70f -> FlipPadColors.LedAmberSpec
                else -> FlipPadColors.OledDotLit
            }

            for (c in 0 until columns) {
                // Slight organic profile across multi-column VU stacks
                val colFade = if (columns > 1 && isLit && r == litRows - 1 && c == columns - 1) 0.78f else 1f
                val cx = c * (dPx + gPx) + radius
                drawCircle(
                    color = if (colFade < 1f) color.copy(alpha = colFade) else color,
                    radius = radius,
                    center = Offset(cx, cy),
                )
            }
        }
    }
}

/**
 * Glossy domed amber-orange incandescent LED jewel.
 * Halo exists ONLY on lit LEDs via opacity fade on a pre-rendered overlay (never animating blur!).
 */
@Composable
fun DomedLedJewel(
    lit: Boolean,
    modifier: Modifier = Modifier,
    coreColor: Color = FlipPadColors.LedAmberCore,
    rimColor: Color = FlipPadColors.LedAmberRim,
    size: Dp = 8.dp,
) {
    val reducedMotion = LocalReducedMotion.current
    val litAlpha by animateFloatAsState(
        targetValue = if (lit) 1f else 0f,
        animationSpec = when {
            reducedMotion -> tween(100)
            lit -> FlipPadMotion.LedOnSpec
            else -> FlipPadMotion.LedOffSpec
        },
        label = "ledAlpha",
    )

    Box(
        modifier = modifier.size(size + 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val lensR = size.toPx() / 2f

            // Recessed bezel ring
            drawCircle(
                color = FlipPadColors.LedOffRing,
                radius = lensR + 1.dp.toPx(),
                center = center,
            )
            // Unlit neutral matte dome
            drawCircle(
                color = FlipPadColors.LedOff,
                radius = lensR,
                center = center,
            )
            // Faint unlit highlight
            drawCircle(
                color = Color.White.copy(alpha = 0.25f),
                radius = lensR * 0.28f,
                center = Offset(center.x - lensR * 0.30f, center.y - lensR * 0.30f),
            )

            // Lit incandescent overlay + pre-baked halo (opacity-only animation)
            if (litAlpha > 0.01f) {
                if (!reducedMotion) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                coreColor.copy(alpha = 0.45f * litAlpha),
                                coreColor.copy(alpha = 0.16f * litAlpha),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = lensR * 2.25f,
                        ),
                        radius = lensR * 2.25f,
                        center = center,
                    )
                }
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            coreColor.copy(alpha = litAlpha),
                            rimColor.copy(alpha = litAlpha),
                        ),
                        center = Offset(center.x - lensR * 0.18f, center.y - lensR * 0.18f),
                        radius = lensR * 1.15f,
                    ),
                    radius = lensR,
                    center = center,
                )
                // Glossy top-left incandescent specular dot
                drawCircle(
                    color = FlipPadColors.LedAmberSpec.copy(alpha = litAlpha * 0.92f),
                    radius = lensR * 0.30f,
                    center = Offset(center.x - lensR * 0.30f, center.y - lensR * 0.30f),
                )
            }
        }
    }
}

/**
 * Legacy StatusLed API mapped cleanly onto DomedLedJewel.
 */
@Composable
fun StatusLed(
    color: Color,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier,
) {
    val isOff = color == FlipPadColors.InkMuted || color == FlipPadColors.LedOff
    DomedLedJewel(
        lit = !isOff,
        coreColor = color,
        rimColor = color.copy(alpha = 0.72f),
        size = size,
        modifier = modifier,
    )
}

/**
 * Hairline `1.dp` silkscreen routing rule with centered label (`— recenter —`, `— calibrate —`).
 */
@Composable
fun SilkscreenRule(
    label: String? = null,
    modifier: Modifier = Modifier,
    color: Color = FlipPadColors.HairlineRule,
    textColor: Color = FlipPadColors.InkSilkscreen,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(color),
        )
        if (!label.isNullOrBlank()) {
            Text(
                text = label.lowercase(),
                color = textColor,
                fontFamily = HankenGroteskFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                letterSpacing = 0.45.sp,
                maxLines = 1,
                softWrap = false,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(color),
            )
        }
    }
}

/**
 * Style A — Matte ceramic-white rotary dial with dark chamfer, indicator tick,
 * and 11-13 pinpoint radial detent dots.
 * Supports vertical drag (180dp full sweep), double-tap reset, detent haptics, and Semantics.
 */
@Composable
fun CeramicRotaryDial(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    defaultValue: Float? = null,
    detents: Int = 11,
    dialSize: Dp = 56.dp,
    peakDotAmber: Boolean = false,
    hapticsEnabled: Boolean = true,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val reducedMotion = LocalReducedMotion.current
    val sweepPx = remember(density) { with(density) { 180.dp.toPx() } }
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    val safeValue = if (value.isFinite()) {
        value.coerceIn(valueRange.start, valueRange.endInclusive)
    } else {
        (defaultValue ?: valueRange.start).coerceIn(valueRange.start, valueRange.endInclusive)
    }
    val rawNorm = ((safeValue - valueRange.start) / span).coerceIn(0f, 1f)
    val latestValue by rememberUpdatedState(safeValue)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestDefault by rememberUpdatedState(defaultValue)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    var lastDetent by remember { mutableIntStateOf((rawNorm * (detents - 1)).roundToInt()) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(rawNorm, isDragging, detents) {
        if (!isDragging) {
            lastDetent = (rawNorm * (detents - 1)).roundToInt()
        }
    }

    val targetDeg = -135f + rawNorm * 270f
    val animDeg by animateFloatAsState(
        targetValue = targetDeg,
        animationSpec = if (reducedMotion || isDragging) tween(0) else FlipPadMotion.DetentSnapSpec,
        label = "dialDeg",
    )

    Column(
        modifier = modifier
            .widthIn(min = 72.dp)
            .semantics {
                contentDescription = label
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(safeValue, valueRange, (detents - 2).coerceAtLeast(0))
                setProgress { target ->
                    if (!target.isFinite()) return@setProgress false
                    val clamped = target.coerceIn(valueRange.start, valueRange.endInclusive)
                    latestOnChange(clamped)
                    true
                }
                if (defaultValue != null) {
                    customActions = listOf(
                        CustomAccessibilityAction("Reset to default") {
                            val def = defaultValue.coerceIn(valueRange.start, valueRange.endInclusive)
                            latestOnChange(def)
                            true
                        },
                    )
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label.lowercase(),
            color = FlipPadColors.InkLabel,
            fontFamily = HankenGroteskFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Box(
            modifier = Modifier
                .size((dialSize + 20.dp).coerceAtLeast(56.dp))
                .pointerInput(valueRange) {
                    detectTapGestures(
                        onDoubleTap = {
                            latestDefault?.let { def ->
                                view.flippadTick(latestHaptics)
                                latestOnChange(def.coerceIn(valueRange.start, valueRange.endInclusive))
                            }
                        },
                    )
                }
                .pointerInput(valueRange, sweepPx, detents) {
                    detectVerticalDragGestures(
                        onDragStart = { isDragging = true },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            val deltaNorm = -dragAmount / sweepPx
                            val nextVal = (latestValue + deltaNorm * span)
                                .coerceIn(valueRange.start, valueRange.endInclusive)
                            val nextNorm = (nextVal - valueRange.start) / span
                            val detentIdx = (nextNorm * (detents - 1)).roundToInt()
                            if (detentIdx != lastDetent) {
                                lastDetent = detentIdx
                                view.flippadTick(latestHaptics)
                            }
                            latestOnChange(nextVal)
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val capR = dialSize.toPx() * 0.42f
                val chamferR = capR + 2.4.dp.toPx()
                val wellR = chamferR + 2.6.dp.toPx()
                val dotRingR = wellR + 4.5.dp.toPx()

                // Radial pinpoint detent dots
                val count = detents.coerceAtLeast(5)
                val activeDot = (rawNorm * (count - 1)).roundToInt()
                for (i in 0 until count) {
                    val t = i.toFloat() / (count - 1).toFloat()
                    val deg = -225f + t * 270f
                    val rad = deg * (PI / 180.0)
                    val dx = center.x + (cos(rad) * dotRingR).toFloat()
                    val dy = center.y + (sin(rad) * dotRingR).toFloat()
                    val passed = i <= activeDot && rawNorm > 0.01f
                    val isPeak = peakDotAmber && i == count - 1 && activeDot == count - 1
                    drawCircle(
                        color = when {
                            isPeak -> FlipPadColors.LedAmberCore
                            passed -> FlipPadColors.InkPrimary
                            else -> FlipPadColors.DetentDotOff
                        },
                        radius = if (isPeak) 2.2.dp.toPx() else 1.55.dp.toPx(),
                        center = Offset(dx, dy),
                    )
                }

                // Soft offset contact shadow (lower-right light falloff)
                drawCircle(
                    color = Color.Black.copy(alpha = if (isDragging) 0.14f else 0.18f),
                    radius = chamferR,
                    center = Offset(center.x + 1.8.dp.toPx(), center.y + 4.dp.toPx()),
                )

                // Recessed ceramic well
                drawCircle(
                    color = FlipPadColors.DetentRingWell,
                    radius = wellR,
                    center = center,
                )

                // Dark chamfer collar
                drawCircle(
                    color = FlipPadColors.KnobChamfer,
                    radius = chamferR,
                    center = center,
                )

                // Matte ceramic knob face
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(FlipPadColors.CeramicHi, FlipPadColors.DetentRingWell),
                        startY = center.y - capR,
                        endY = center.y + capR,
                    ),
                    radius = capR,
                    center = center,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.7f),
                    radius = capR - 0.8.dp.toPx(),
                    center = center,
                    style = Stroke(1.dp.toPx()),
                )

                // Rotating indicator tick mark
                withTransform({ rotate(degrees = animDeg, pivot = center) }) {
                    drawLine(
                        color = if (isDragging) FlipPadColors.AmberInkCeramic else FlipPadColors.InkPrimary,
                        start = Offset(center.x, center.y - capR * 0.25f),
                        end = Offset(center.x, center.y - capR + 3.dp.toPx()),
                        strokeWidth = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .background(FlipPadColors.CeramicWell, RoundedCornerShape(4.dp))
                .border(1.dp, FlipPadColors.HairlineRule, RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = valueText,
                color = if (isDragging) FlipPadColors.AmberInkCeramic else FlipPadColors.InkPrimary,
                fontFamily = RedHatMonoFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 10.5.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Style B — CNC lathe-turned black anodized spun-metal rotary encoder with
 * anisotropic conic SweepGradient sheen rotating with knob angle + curved `( ● )` arc arrows.
 */
@Composable
fun SpunMetalEncoder(
    label: String,
    angleDeg: Float,
    onStepClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 54.dp,
    showArcArrows: Boolean = true,
    hapticsEnabled: Boolean = true,
) {
    val view = LocalView.current
    val reducedMotion = LocalReducedMotion.current
    val animatedAngle by animateFloatAsState(
        targetValue = angleDeg,
        animationSpec = if (reducedMotion) tween(0) else FlipPadMotion.DetentSnapSpec,
        label = "spunAngle",
    )
    val conicBrush = remember {
        Brush.sweepGradient(
            0.00f to FlipPadColors.SpunDark,
            0.14f to FlipPadColors.SpunLobe,
            0.28f to FlipPadColors.SpunDark,
            0.46f to FlipPadColors.SpunLobeHi,
            0.62f to FlipPadColors.SpunDark,
            0.78f to FlipPadColors.SpunLobe,
            0.90f to FlipPadColors.SpunDark,
            1.00f to FlipPadColors.SpunDark,
        )
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = size + if (showArcArrows) 28.dp else 8.dp, height = size + 6.dp)
                .clip(RoundedCornerShape(50))
                .clickable(role = Role.Button) {
                    view.flippadTick(hapticsEnabled)
                    onStepClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val r = size.toPx() * 0.44f

                if (showArcArrows) {
                    val arcR = r + 7.5.dp.toPx()
                    val stroke = Stroke(1.3.dp.toPx(), cap = StrokeCap.Round)
                    val topLeft = Offset(center.x - arcR, center.y - arcR)
                    val arcSize = Size(arcR * 2f, arcR * 2f)
                    drawArc(FlipPadColors.InkSilkscreen.copy(alpha = 0.72f), 145f, 70f, false, topLeft, arcSize, style = stroke)
                    drawArc(FlipPadColors.InkSilkscreen.copy(alpha = 0.72f), -35f, 70f, false, topLeft, arcSize, style = stroke)
                }

                // Contact shadow
                drawCircle(
                    color = Color.Black.copy(alpha = 0.25f),
                    radius = r + 1.5.dp.toPx(),
                    center = Offset(center.x + 1.5.dp.toPx(), center.y + 3.5.dp.toPx()),
                )

                // Rotating anisotropic spun-metal cone
                withTransform({ rotate(degrees = animatedAngle, pivot = center) }) {
                    drawCircle(brush = conicBrush, radius = r, center = center)
                    // Fine concentric lathe micro-grooves
                    for (f in floatArrayOf(0.84f, 0.68f, 0.50f)) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.045f),
                            radius = r * f,
                            center = center,
                            style = Stroke(0.8.dp.toPx()),
                        )
                    }
                    // Laser-etched indicator notch
                    drawLine(
                        color = FlipPadColors.SpunNotch,
                        start = Offset(center.x, center.y - r * 0.34f),
                        end = Offset(center.x, center.y - r + 3.5.dp.toPx()),
                        strokeWidth = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                // Machined chamfer ring
                drawCircle(
                    color = FlipPadColors.SteelOuter,
                    radius = r + 0.5.dp.toPx(),
                    center = center,
                    style = Stroke(1.6.dp.toPx()),
                )
            }
        }
        if (label.isNotEmpty()) {
            Text(
                text = label.lowercase(),
                color = FlipPadColors.InkSilkscreen,
                fontFamily = HankenGroteskFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Concentric turned brushed-steel tactile footswitch with optional domed amber LED jewel above.
 * Press: 55ms -> translationY = 1.5dp, scale = 0.96, shadow collapse.
 * Release: Spring(DampingRatioNoBouncy, StiffnessMedium).
 */
@Composable
fun SteelFootswitch(
    label: String,
    modifier: Modifier = Modifier,
    ledLit: Boolean = false,
    ledColor: Color = FlipPadColors.LedAmberCore,
    holdMode: Boolean = false,
    onClick: () -> Unit = {},
    onPressChange: (Boolean) -> Unit = {},
    hapticsEnabled: Boolean = true,
    switchSize: Dp = 48.dp,
    showLed: Boolean = true,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val clickedPressed by interactionSource.collectIsPressedAsState()
    var holdPressed by remember { mutableStateOf(false) }
    val isPressed = if (holdMode) holdPressed else clickedPressed

    val pressFraction by animateFloatAsState(
        targetValue = if (isPressed) 1f else 0f,
        animationSpec = when {
            reducedMotion -> tween(80)
            isPressed -> FlipPadMotion.SwitchPressSpec
            else -> FlipPadMotion.SwitchReleaseSpec
        },
        label = "footPress",
    )

    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    Column(
        modifier = modifier
            .widthIn(min = 52.dp)
            .semantics {
                role = Role.Button
                contentDescription = label
                if (holdMode) {
                    onClick(label = "Press $label") {
                        scope.launch {
                            latestOnPress(true)
                            try { delay(60L) } finally { latestOnPress(false) }
                        }
                        true
                    }
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (showLed) {
            DomedLedJewel(
                lit = ledLit || isPressed,
                coreColor = ledColor,
                size = 7.dp,
            )
        }

        val hitModifier = if (holdMode) {
            Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    down.consume()
                    holdPressed = true
                    view.flippadTick(latestHaptics)
                    latestOnPress(true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Exit ||
                                event.changes.any { it.id == pid && it.isConsumed }
                            ) {
                                event.changes.forEach { it.consume() }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pid } ?: break
                            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                        }
                    } finally {
                        holdPressed = false
                        latestOnPress(false)
                    }
                }
            }
        } else {
            Modifier.clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
            ) {
                view.flippadTick(hapticsEnabled)
                onClick()
            }
        }

        Box(
            modifier = Modifier
                .size(switchSize.coerceAtLeast(48.dp))
                .then(hitModifier),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (!reducedMotion) {
                            translationY = (1.5.dp.toPx()) * pressFraction
                            val s = 1f - 0.04f * pressFraction
                            scaleX = s
                            scaleY = s
                        }
                    },
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val outerR = size.minDimension * 0.45f
                val bevelR = outerR * 0.87f
                val capR = outerR * 0.72f

                // Directional shadow (collapses smoothly on press)
                val shadowAlpha = 0.28f * (1f - 0.72f * pressFraction)
                if (shadowAlpha > 0.01f) {
                    drawCircle(
                        color = Color.Black.copy(alpha = shadowAlpha),
                        radius = outerR,
                        center = Offset(center.x + 1.5.dp.toPx(), center.y + 3.5.dp.toPx() * (1f - pressFraction)),
                    )
                }

                // Dark outer recessed collar
                drawCircle(color = FlipPadColors.SteelOuter, radius = outerR, center = center)

                // Beveled turned bright steel ring
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(FlipPadColors.SteelBevelHi, FlipPadColors.SteelBevelLo),
                        startY = center.y - bevelR,
                        endY = center.y + bevelR,
                    ),
                    radius = bevelR,
                    center = center,
                )

                // Brushed concentric inner cap
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(FlipPadColors.SteelCapLo, FlipPadColors.SteelCapHi),
                        start = Offset(center.x - capR, center.y - capR),
                        end = Offset(center.x + capR, center.y + capR),
                    ),
                    radius = capR,
                    center = center,
                )
                drawCircle(
                    color = Color.Black.copy(alpha = 0.14f),
                    radius = capR * 0.70f,
                    center = center,
                    style = Stroke(0.8.dp.toPx()),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.5f),
                    radius = capR - 0.6.dp.toPx(),
                    center = center,
                    style = Stroke(0.9.dp.toPx()),
                )
            }
            if (label.length <= 2) {
                Text(
                    text = label.uppercase(),
                    color = FlipPadColors.InkPrimary,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        if (label.length > 2) {
            Text(
                text = label.lowercase(),
                color = FlipPadColors.InkSilkscreen,
                fontFamily = HankenGroteskFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Legacy HardwareCard API mapped cleanly onto CeramicPanel.
 */
@Composable
fun HardwareCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    borderColor: Color = FlipPadColors.ChassisChannel.copy(alpha = 0.14f),
    backgroundColor: Color = FlipPadColors.Ceramic,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    CeramicPanel(
        modifier = modifier,
        title = title,
        trailing = trailing,
        borderColor = borderColor,
        backgroundColor = backgroundColor,
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Crisp ceramic or OLED enamel micro-badge (`>= 10.5.sp` strictly!).
 */
@Composable
fun MicroBadge(
    text: String,
    textColor: Color = FlipPadColors.InkLabel,
    backgroundColor: Color = FlipPadColors.CeramicWell,
    borderColor: Color = FlipPadColors.HairlineRule,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(backgroundColor)
            .border(1.dp, borderColor, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontFamily = RedHatMonoFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 10.5.sp,
            letterSpacing = 0.25.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Milled PBT ceramic keycap / dark anodized steel tactile button.
 * Supports 55ms press -> non-bouncy spring release, optional domed amber LED jewel, and Role.Button.
 */
@Composable
fun TactileButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subLabel: String? = null,
    active: Boolean = false,
    accent: Color = FlipPadColors.AmberInkCeramic,
    enabled: Boolean = true,
    hapticsEnabled: Boolean = true,
    fontSize: TextUnit = 11.sp,
    height: Dp = 44.dp,
    ledColor: Color? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    darkCap: Boolean = false,
    enamelFill: Boolean = false,
    horizontalPadding: Dp = 6.dp,
    useExplicitHeight: Boolean = true,
    contentDescriptionOverride: String? = null,
) {
    val view = LocalView.current
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val pressFrac by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = when {
            reducedMotion -> tween(70)
            pressed -> FlipPadMotion.SwitchPressSpec
            else -> FlipPadMotion.SwitchReleaseSpec
        },
        label = "keyPress",
    )

    val bg = when {
        !enabled -> FlipPadColors.CeramicWell.copy(alpha = 0.65f)
        enamelFill -> FlipPadColors.AmberFillCeramic
        darkCap -> if (active) FlipPadColors.InkPrimary else FlipPadColors.KnobChamfer
        active -> FlipPadColors.InkPrimary
        else -> FlipPadColors.CeramicHi
    }
    val borderColor = when {
        !enabled -> FlipPadColors.HairlineRule.copy(alpha = 0.45f)
        enamelFill -> FlipPadColors.LedAmberRim
        active -> FlipPadColors.ChassisChannel
        darkCap -> FlipPadColors.SteelOuter
        else -> FlipPadColors.HairlineRule
    }
    val fg = when {
        !enabled -> FlipPadColors.InkMuted.copy(alpha = 0.55f)
        enamelFill -> FlipPadColors.OnAmberFill
        darkCap || active -> FlipPadColors.OledInk
        else -> FlipPadColors.InkPrimary
    }
    val effectiveLedColor = ledColor ?: if (active && !enamelFill) FlipPadColors.LedAmberCore else null

    Box(
        modifier = modifier
            .then(if (useExplicitHeight) Modifier.heightIn(min = height) else Modifier)
            .semantics {
                role = Role.Button
                if (contentDescriptionOverride != null) {
                    contentDescription = contentDescriptionOverride
                }
            }
            .graphicsLayer {
                if (!reducedMotion) {
                    translationY = 1.5.dp.toPx() * pressFrac
                    val s = 1f - 0.03f * pressFrac
                    scaleX = s
                    scaleY = s
                }
            }
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
            .drawBehind {
                if (enabled) {
                    val topHi = if (active || darkCap || enamelFill) {
                        Color.White.copy(alpha = 0.16f)
                    } else {
                        Color.White.copy(alpha = 0.85f)
                    }
                    drawLine(topHi, Offset(5f, 1.2f), Offset(size.width - 5f, 1.2f), 1.4f)
                }
                val lipAlpha = (if (active || darkCap || enamelFill) 0.45f else 0.19f) * (1f - 0.6f * pressFrac)
                drawLine(
                    color = Color.Black.copy(alpha = lipAlpha),
                    start = Offset(0f, size.height - 1.5f),
                    end = Offset(size.width, size.height - 1.5f),
                    strokeWidth = 3f,
                )
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
            ) {
                view.flippadTick(hapticsEnabled)
                onClick()
            }
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        if (effectiveLedColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(5.dp)
                    .background(effectiveLedColor, CircleShape),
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
                        contentDescription = if (label.isEmpty()) (contentDescriptionOverride ?: "action") else null,
                        tint = iconTint ?: if (active && !enamelFill && accent != FlipPadColors.AmberInkCeramic) accent else fg,
                        modifier = Modifier.size(16.dp),
                    )
                    if (label.isNotEmpty()) Spacer(Modifier.width(4.dp))
                }
                if (label.isNotEmpty()) {
                    Text(
                        text = label,
                        color = fg,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = fontSize,
                        letterSpacing = 0.25.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (subLabel != null) {
                Text(
                    text = subLabel,
                    color = if (active || darkCap || enamelFill) FlipPadColors.OledInkSecondary else FlipPadColors.InkMuted,
                    fontFamily = RedHatMonoFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Recessed hardware channel segmented selector (`65% | IME | NUM`, `GYRO | INPUT | AUDIO | UPDATE`).
 */
@Composable
fun SegmentedHardwareTabs(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hapticsEnabled: Boolean = true,
    height: Dp = 40.dp,
) {
    val view = LocalView.current
    Row(
        modifier = modifier
            .heightIn(min = height)
            .clip(RoundedCornerShape(8.dp))
            .background(FlipPadColors.CeramicWell)
            .border(1.dp, FlipPadColors.HairlineRule, RoundedCornerShape(8.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items.forEachIndexed { index, item ->
            val isSelected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .semantics {
                        role = Role.Tab
                        selected = isSelected
                    }
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isSelected) FlipPadColors.InkPrimary else Color.Transparent)
                    .clickable(role = Role.Tab) {
                        if (!isSelected) {
                            view.flippadTick(hapticsEnabled)
                            onSelect(index)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = item,
                    color = if (isSelected) FlipPadColors.OledInk else FlipPadColors.InkSecondary,
                    fontFamily = HankenGroteskFamily,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 11.sp,
                    letterSpacing = 0.35.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Recessed matte-black OLED top status bar (`48.dp`), housing:
 * - left micro DotMatrixVuColumn (live link/activity pulse)
 * - lowercase Hanken Grotesk 300 mode title (`air mouse`, `gt racing`, `settings`, ...)
 * - clickable `[ BT ]` / `[ WIFI ]` / `[ USB ]` bracket badge + RTT (`2ms`)
 * - Settings gear button (`>= 40.dp` hit target)
 * - OLED dim toggle button (`>= 40.dp` hit target)
 * - numeric battery readout (`84%`)
 */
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
    oledTitle: String = "air mouse",
    activityLevel: Float = 0.25f,
    settingsOpen: Boolean = false,
    onSettingsClick: (() -> Unit)? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val oledStatusTint = when (statusColor) {
        FlipPadColors.StatusOkCeramic -> FlipPadColors.StatusOkOled
        FlipPadColors.StatusErrCeramic -> FlipPadColors.StatusErrOled
        FlipPadColors.StatusWarnCeramic, FlipPadColors.AmberInkCeramic -> FlipPadColors.OledAmber
        FlipPadColors.InkMuted -> FlipPadColors.OledMicro
        else -> statusColor
    }

    OledCavity(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        cornerRadius = 10.dp,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Left: VU column + lowercase Hanken Grotesk 300 OLED mode title
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                DotMatrixVuColumn(
                    level = activityLevel,
                    columns = 2,
                    rows = 6,
                    dotSize = 2.5.dp,
                    dotGap = 1.5.dp,
                )
                AnimatedContent(
                    targetState = oledTitle,
                    transitionSpec = {
                        if (reducedMotion) {
                            fadeIn(tween(100)) togetherWith fadeOut(tween(80))
                        } else {
                            (fadeIn(tween(180, easing = FlipPadMotion.EaseOutMech)) +
                                slideInVertically(tween(180, easing = FlipPadMotion.EaseOutMech)) { 8 }) togetherWith
                                (fadeOut(tween(110, easing = FlipPadMotion.EaseOutMech)) +
                                    slideOutVertically(tween(110, easing = FlipPadMotion.EaseOutMech)) { -8 })
                        }
                    },
                    label = "oledTitle",
                ) { title ->
                    Text(
                        text = title,
                        color = FlipPadColors.OledInk,
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Light,
                        fontSize = 19.sp,
                        letterSpacing = (-0.3).sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.width(6.dp))

            // Right: [ BT / WIFI / USB ] bracket box, Settings, OLED dim, Battery
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .semantics {
                            role = Role.Button
                            contentDescription = "Connection: $transportShort${rttMs?.let { ", $it ms" }.orEmpty()}. Open Link settings."
                        }
                        .clickable(role = Role.Button, onClick = onTransportClick)
                        .padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    OledBracketBox(
                        text = if (rttMs != null) "$transportShort ${rttMs}ms" else transportShort,
                        textColor = if (rttMs != null) FlipPadColors.OledInk else FlipPadColors.OledInkSecondary,
                        strokeColor = oledStatusTint.copy(alpha = 0.85f),
                    )
                }

                if (onSettingsClick != null) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (settingsOpen) FlipPadColors.LedAmberCore.copy(alpha = 0.22f) else Color.Transparent)
                            .border(
                                1.dp,
                                if (settingsOpen) FlipPadColors.OledAmber else FlipPadColors.OledStroke,
                                RoundedCornerShape(6.dp),
                            )
                            .semantics {
                                role = Role.Button
                                contentDescription = "Settings"
                                selected = settingsOpen
                            }
                            .clickable(role = Role.Button, onClick = onSettingsClick),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = null,
                            tint = if (settingsOpen) FlipPadColors.OledAmber else FlipPadColors.OledInkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (oledDimActive) FlipPadColors.LedAmberCore.copy(alpha = 0.22f) else Color.Transparent)
                        .border(
                            1.dp,
                            if (oledDimActive) FlipPadColors.OledAmber else FlipPadColors.OledStroke,
                            RoundedCornerShape(6.dp),
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = "OLED dim mode"
                            selected = oledDimActive
                            stateDescription = if (oledDimActive) "On" else "Off"
                        }
                        .clickable(role = Role.Button, onClick = onOledToggle),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DarkMode,
                        contentDescription = null,
                        tint = if (oledDimActive) FlipPadColors.OledAmber else FlipPadColors.OledInkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val battColor = when {
                        batteryPercent <= 15 -> FlipPadColors.StatusErrOled
                        batteryPercent <= 35 -> FlipPadColors.StatusWarnOled
                        else -> FlipPadColors.StatusOkOled
                    }
                    Icon(
                        imageVector = Icons.Rounded.BatteryStd,
                        contentDescription = "Battery",
                        tint = battColor,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "${batteryPercent.coerceIn(0, 100)}%",
                        color = FlipPadColors.OledInkSecondary,
                        fontFamily = RedHatMonoFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 10.5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/**
 * Ceramic bottom instrument switch rail with 5 tactile switches topped by domed amber LED jewels
 * and subtle hairline silkscreen routing line linking the switches.
 */
@Composable
fun BottomHardwareNav(
    selectedTab: FlipPadTab,
    onSelect: (FlipPadTab) -> Unit,
    hapticsEnabled: Boolean = true,
    settingsOpen: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    CeramicPanel(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp),
        cornerRadius = 12.dp,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp),
        ) {
            // Subtle silkscreen routing line linking the 5 switches
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 28.dp, end = 28.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(FlipPadColors.HairlineRule),
            )

            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlipPadTab.entries.forEach { tab ->
                    val isActive = !settingsOpen && tab == selectedTab
                    val tint = if (isActive) FlipPadColors.InkPrimary else FlipPadColors.InkMuted
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 54.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .semantics {
                                role = Role.Tab
                                selected = isActive
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                            ) {
                                if (!isActive) {
                                    view.flippadTick(hapticsEnabled)
                                    onSelect(tab)
                                }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        DomedLedJewel(
                            lit = isActive,
                            size = 6.dp,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = tab.label,
                            color = tint,
                            fontFamily = HankenGroteskFamily,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 10.5.sp,
                            letterSpacing = 0.25.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Crisp recessed OLED corner reticle ticks (zero glowing orange brackets).
 */
@Composable
fun CornerBracketOverlay(
    color: Color = FlipPadColors.OledInk.copy(alpha = 0.28f),
    length: Dp = 14.dp,
    strokeWidth: Dp = 1.25.dp,
    inset: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val len = length.toPx()
        val sw = strokeWidth.toPx()
        val pad = inset.toPx()
        val w = size.width
        val h = size.height
        // Top-left
        drawLine(color, Offset(pad, pad), Offset(pad + len, pad), sw, StrokeCap.Round)
        drawLine(color, Offset(pad, pad), Offset(pad, pad + len), sw, StrokeCap.Round)
        // Top-right
        drawLine(color, Offset(w - pad, pad), Offset(w - pad - len, pad), sw, StrokeCap.Round)
        drawLine(color, Offset(w - pad, pad), Offset(w - pad, pad + len), sw, StrokeCap.Round)
        // Bottom-left
        drawLine(color, Offset(pad, h - pad), Offset(pad + len, h - pad), sw, StrokeCap.Round)
        drawLine(color, Offset(pad, h - pad), Offset(pad, h - pad - len), sw, StrokeCap.Round)
        // Bottom-right
        drawLine(color, Offset(w - pad, h - pad), Offset(w - pad - len, h - pad), sw, StrokeCap.Round)
        drawLine(color, Offset(w - pad, h - pad), Offset(w - pad, h - pad - len), sw, StrokeCap.Round)
    }
}

/**
 * Preserved night-room OLED ultra-dim scrim (`#050507`, dim `#99421B` text).
 * Double-tap anywhere to wake.
 */
@Composable
fun OledDimOverlay(
    transportShort: String,
    batteryPercent: Int,
    onWake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val doubleTapSlopPx = remember(density) { with(density) { 48.dp.toPx() } }
    val latestOnWake by rememberUpdatedState(onWake)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(FlipPadColors.OledDimScrim)
            .semantics {
                contentDescription = "OLED dim mode active. Double tap anywhere, hold, or press Back to wake."
                onClick(label = "Wake screen") {
                    latestOnWake()
                    true
                }
            }
            .pointerInput(doubleTapSlopPx) {
                var lastTapUpMs = 0L
                var lastTapPos = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val downId = down.id
                    val downMs = down.uptimeMillis
                    val downPos = down.position
                    var maxTravel = 0f
                    var multiTouch = false
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size > 1) multiTouch = true
                        val primary = event.changes.firstOrNull { it.id == downId }
                        if (primary != null) {
                            maxTravel = maxOf(
                                maxTravel,
                                hypot(primary.position.x - downPos.x, primary.position.y - downPos.y),
                            )
                        }
                        if (pressed.isEmpty()) {
                            val upMs = event.changes.firstOrNull()?.uptimeMillis ?: downMs
                            val dur = upMs - downMs
                            if (!multiTouch && maxTravel < doubleTapSlopPx && dur >= 900L) {
                                lastTapUpMs = 0L
                                latestOnWake()
                            } else if (!multiTouch && dur < 350L && maxTravel < doubleTapSlopPx) {
                                if (lastTapUpMs > 0L &&
                                    upMs - lastTapUpMs <= 450L &&
                                    hypot(downPos.x - lastTapPos.x, downPos.y - lastTapPos.y) < doubleTapSlopPx
                                ) {
                                    lastTapUpMs = 0L
                                    latestOnWake()
                                } else {
                                    lastTapUpMs = upMs
                                    lastTapPos = downPos
                                }
                            }
                            break
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "flippad // $transportShort // $batteryPercent%",
                color = FlipPadColors.OledDimText,
                fontFamily = RedHatMonoFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.5.sp,
                letterSpacing = 0.6.sp,
            )
            Text(
                text = "oled dim  •  double-tap, hold, or Back to wake",
                color = FlipPadColors.OledMicro.copy(alpha = 0.85f),
                fontFamily = HankenGroteskFamily,
                fontSize = 11.sp,
                letterSpacing = 0.3.sp,
            )
        }
    }
}

/**
 * Recessed OLED dot-bar progress meter used inside AppUpdatesCard and modals.
 */
@Composable
fun OledDotProgressBar(
    progress: Float?,
    modifier: Modifier = Modifier,
    segments: Int = 22,
    fillColor: Color = FlipPadColors.OledAmber,
) {
    val clamped = progress?.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(14.dp)
            .semantics {
                if (clamped != null) {
                    progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
                } else {
                    progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                }
            }
            .clip(RoundedCornerShape(4.dp))
            .background(FlipPadColors.OledVoid)
            .border(1.dp, FlipPadColors.ChassisChannel, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 3.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val gap = 3.dp.toPx()
            val segW = ((size.width - gap * (segments - 1)) / segments).coerceAtLeast(2f)
            val litCount = if (clamped != null) (clamped * segments).roundToInt() else segments / 2
            for (i in 0 until segments) {
                val x = i * (segW + gap)
                val isLit = if (clamped != null) i < litCount else (i % 3 == 0)
                drawRoundRect(
                    color = if (isLit) fillColor else FlipPadColors.OledDotOff,
                    topLeft = Offset(x, 0f),
                    size = Size(segW, size.height),
                    cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
                )
            }
        }
    }
}

/**
 * Ceramic channel divider used between stacked sub-panels inside the anodized housing.
 */
@Composable
fun ChannelSpacer(height: Dp = 5.dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .background(FlipPadColors.ChassisChannel),
    )
}
