package dev.flippad.ui.components

import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.data.TrackpadMode
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.PointerMath
import dev.flippad.sensors.MotionMath
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.RedHatMonoFamily
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow

private val TRACKPAD_RING_FACTORS = floatArrayOf(0.88f, 0.72f, 0.56f, 0.40f, 0.24f)

/**
 * Scaled radial deadzone + non-linear response curve for smooth virtual thumbsticks.
 */
internal fun applyScaledRadialDeadzone(
    rawX: Float,
    rawY: Float,
    innerDeadzone: Float = 0.08f,
    outerDeadzone: Float = 0.04f,
    exponent: Float = 1.0f,
): Pair<Float, Float> {
    val mag = hypot(rawX, rawY)
    if (mag <= innerDeadzone || mag <= 1e-5f) return 0f to 0f
    val clampedMag = mag.coerceAtMost(1f)
    val denom = (1f - innerDeadzone - outerDeadzone).coerceAtLeast(1e-4f)
    val scaled = ((clampedMag - innerDeadzone) / denom).coerceIn(0f, 1f)
    val curved = if (exponent == 1.0f) scaled else scaled.toDouble().pow(exponent.toDouble()).toFloat()
    return (rawX / mag * curved) to (rawY / mag * curved)
}

/**
 * Detects gesture cancellation using public Compose APIs.
 */
private fun isPointerCanceled(event: PointerEvent, pointerId: PointerId): Boolean {
    return event.type == PointerEventType.Exit ||
        event.changes.any { it.id == pointerId && it.isConsumed }
}

/**
 * Multi-touch-safe analog thumbstick with recessed matte-black gimbal well
 * and spun-metal anodized joystick cap.
 * Reads ONLY inside Canvas / graphicsLayer (Draw phase) -> ZERO recompositions during thumb motion.
 */
@Composable
fun AnalogStickPad(
    label: String,
    externalX: Float = 0f,
    externalY: Float = 0f,
    externalXFlow: StateFlow<Float>? = null,
    size: Dp = 132.dp,
    accent: Color = FlipPadColors.LedAmberCore,
    hapticsEnabled: Boolean = true,
    responseExponent: Float = 1.0f,
    innerDeadzone: Float = 0.08f,
    onMove: (x: Float, y: Float) -> Unit,
    onPressChange: (pressed: Boolean) -> Unit = {},
    stickClickLabel: String? = null,
    onStickClick: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    val scope = rememberCoroutineScope()
    val thumbXState = remember { mutableFloatStateOf(0f) }
    val thumbYState = remember { mutableFloatStateOf(0f) }
    val externalXState = remember { mutableFloatStateOf(externalX) }
    val draggingState = remember { mutableStateOf(false) }
    var clickHeld by remember { mutableStateOf(false) }

    LaunchedEffect(externalXFlow) {
        if (externalXFlow != null) {
            externalXFlow.collect { v -> externalXState.floatValue = v }
        }
    }
    LaunchedEffect(externalX, externalXFlow) {
        if (externalXFlow == null) {
            externalXState.floatValue = externalX
        }
    }

    val latestOnMove by rememberUpdatedState(onMove)
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestOnStickClick by rememberUpdatedState(onStickClick)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    val latestExponent by rememberUpdatedState(responseExponent)
    val latestDeadzone by rememberUpdatedState(innerDeadzone)
    val latestExternalY by rememberUpdatedState(externalY)

    val capConicBrush = remember {
        Brush.sweepGradient(
            0.0f to FlipPadColors.SpunDark,
            0.18f to FlipPadColors.SpunLobe,
            0.35f to FlipPadColors.SpunDark,
            0.55f to FlipPadColors.SpunLobeHi,
            0.78f to FlipPadColors.SpunDark,
            1.0f to FlipPadColors.SpunDark,
        )
    }

    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "$label analog stick" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId: PointerId = down.id
                    draggingState.value = true
                    view.flippadTick(latestHaptics)
                    latestOnPress(true)

                    val initCenter = Offset(this.size.width / 2f, this.size.height / 2f)
                    val initMaxRadius = (minOf(this.size.width, this.size.height) * 0.35f).coerceAtLeast(1f)
                    val downDist = hypot(down.position.x - initCenter.x, down.position.y - initCenter.y)
                    val useDownOrigin = downDist <= initMaxRadius * 0.45f
                    val originOffsetX = if (useDownOrigin) down.position.x - initCenter.x else 0f
                    val originOffsetY = if (useDownOrigin) down.position.y - initCenter.y else 0f

                    fun emitFrom(pos: Offset) {
                        val centerX = this.size.width / 2f
                        val centerY = this.size.height / 2f
                        val maxRadius = (minOf(this.size.width, this.size.height) * 0.35f).coerceAtLeast(1f)
                        val ox = (centerX + originOffsetX).coerceIn(0f, this.size.width.toFloat())
                        val oy = (centerY + originOffsetY).coerceIn(0f, this.size.height.toFloat())
                        var dx = pos.x - ox
                        var dy = pos.y - oy
                        val dist = hypot(dx, dy)
                        if (dist > maxRadius) {
                            dx = dx / dist * maxRadius
                            dy = dy / dist * maxRadius
                        }
                        val rawNx = (dx / maxRadius).coerceIn(-1f, 1f)
                        val rawNy = (dy / maxRadius).coerceIn(-1f, 1f)
                        thumbXState.floatValue = rawNx
                        thumbYState.floatValue = rawNy
                        val (cx, cy) = applyScaledRadialDeadzone(
                            rawX = rawNx,
                            rawY = rawNy,
                            innerDeadzone = latestDeadzone,
                            outerDeadzone = 0.04f,
                            exponent = latestExponent,
                        )
                        latestOnMove(cx, cy)
                    }

                    try {
                        down.consume()
                        emitFrom(down.position)

                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pointerId)) {
                                event.changes.forEach { it.consume() }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            emitFrom(change.position)
                        }
                    } finally {
                        draggingState.value = false
                        thumbXState.floatValue = 0f
                        thumbYState.floatValue = 0f
                        latestOnMove(0f, 0f)
                        latestOnPress(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val dragging = draggingState.value
            val drawX = if (dragging) thumbXState.floatValue else externalXState.floatValue.coerceIn(-1f, 1f)
            val drawY = if (dragging) thumbYState.floatValue else latestExternalY.coerceIn(-1f, 1f)

            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val outerR = minOf(this.size.width, this.size.height) * 0.47f
            val travelR = minOf(this.size.width, this.size.height) * 0.34f
            val knobR = minOf(this.size.width, this.size.height) * 0.22f

            // Machined outer bezel ring on silver chassis
            drawCircle(FlipPadColors.CeramicHi, outerR + 1.dp.toPx(), center)
            // Recessed matte-black gimbal well
            drawCircle(FlipPadColors.OledBg, outerR - 1.5.dp.toPx(), center)
            drawCircle(
                color = if (dragging) accent.copy(alpha = 0.85f) else FlipPadColors.ChassisChannel,
                radius = outerR,
                center = center,
                style = Stroke(width = if (dragging) 2.dp.toPx() else 1.5.dp.toPx()),
            )
            // Gimbal crosshair & deadzone ring
            drawCircle(
                color = FlipPadColors.OledDotOff,
                radius = travelR * 0.56f,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawLine(
                color = FlipPadColors.OledDotOff,
                start = Offset(center.x - outerR + 10.dp.toPx(), center.y),
                end = Offset(center.x + outerR - 10.dp.toPx(), center.y),
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = FlipPadColors.OledDotOff,
                start = Offset(center.x, center.y - outerR + 10.dp.toPx()),
                end = Offset(center.x, center.y + outerR - 10.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
            )

            // Knob position & tether
            val knobCenter = Offset(center.x + drawX * travelR, center.y + drawY * travelR)
            val deflected = dragging || abs(drawX) > 0.03f || abs(drawY) > 0.03f
            if (deflected) {
                drawLine(
                    color = accent.copy(alpha = 0.55f),
                    start = center,
                    end = knobCenter,
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Spun-metal joystick cap sheen rotates with deflection angle
            val angleDeg = if (deflected) (atan2(drawY.toDouble(), drawX.toDouble()) * (180.0 / PI)).toFloat() else 0f
            drawCircle(
                color = Color.Black.copy(alpha = 0.48f),
                radius = knobR,
                center = Offset(knobCenter.x + 1.5.dp.toPx(), knobCenter.y + 3.dp.toPx()),
            )
            withTransform({ rotate(degrees = angleDeg, pivot = knobCenter) }) {
                drawCircle(brush = capConicBrush, radius = knobR, center = knobCenter)
                drawCircle(
                    color = Color.White.copy(alpha = 0.09f),
                    radius = knobR * 0.72f,
                    center = knobCenter,
                    style = Stroke(1.dp.toPx()),
                )
            }
            drawCircle(
                color = if (dragging) accent else FlipPadColors.SteelBevelLo.copy(alpha = 0.5f),
                radius = knobR,
                center = knobCenter,
                style = Stroke(width = 1.6.dp.toPx()),
            )
            drawCircle(
                color = if (dragging) accent else FlipPadColors.OledInkSecondary.copy(alpha = 0.55f),
                radius = knobR * 0.24f,
                center = knobCenter,
            )
        }

        Text(
            text = label,
            color = FlipPadColors.OledInkSecondary,
            fontFamily = RedHatMonoFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 10.5.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 4.dp)
                .graphicsLayer {
                    val dragging = draggingState.value
                    val dx = if (dragging) thumbXState.floatValue else externalXState.floatValue
                    val dy = if (dragging) thumbYState.floatValue else latestExternalY
                    alpha = if (!dragging && abs(dx) < 0.05f && abs(dy) < 0.05f) 1f else 0f
                },
        )

        if (stickClickLabel != null && onStickClick != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(width = 48.dp, height = 40.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "$stickClickLabel stick click"
                        onClick(label = "$stickClickLabel click") {
                            scope.launch {
                                latestOnStickClick?.invoke(true)
                                try { delay(60L) } finally { latestOnStickClick?.invoke(false) }
                            }
                            true
                        }
                    }
                    .pointerInput(stickClickLabel) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val pid = down.id
                            down.consume()
                            clickHeld = true
                            view.flippadTick(latestHaptics)
                            latestOnStickClick?.invoke(true)
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (isPointerCanceled(event, pid)) {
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
                                clickHeld = false
                                latestOnStickClick?.invoke(false)
                            }
                        }
                    },
                contentAlignment = Alignment.BottomEnd,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 34.dp, height = 26.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (clickHeld) FlipPadColors.InkPrimary else FlipPadColors.CeramicHi)
                        .border(
                            width = 1.dp,
                            color = if (clickHeld) accent else FlipPadColors.HairlineRule,
                            shape = RoundedCornerShape(5.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stickClickLabel,
                        color = if (clickHeld) FlipPadColors.OledInk else FlipPadColors.InkPrimary,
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
}

/**
 * 8-way multi-touch-safe D-Pad styled as a dark machined anodized cross on the silver chassis.
 */
@Composable
fun DPadControl(
    size: Dp = 128.dp,
    hapticsEnabled: Boolean = true,
    onDirection: (dx: Int, dy: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    var curDx by remember { mutableIntStateOf(0) }
    var curDy by remember { mutableIntStateOf(0) }
    val arrowPath = remember { Path() }
    val latestOnDir by rememberUpdatedState(onDirection)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "Directional pad" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    down.consume()

                    fun compute(pos: Offset) {
                        val cx = this.size.width / 2f
                        val cy = this.size.height / 2f
                        val nx = (pos.x - cx) / (this.size.width / 2f).coerceAtLeast(1f)
                        val ny = (pos.y - cy) / (this.size.height / 2f).coerceAtLeast(1f)
                        val wasActive = curDx != 0 || curDy != 0
                        val (dx, dy) = MotionMath.dpadSector8Way(nx, ny, wasActive = wasActive)
                        if (dx != curDx || dy != curDy) {
                            curDx = dx
                            curDy = dy
                            if (dx != 0 || dy != 0) view.flippadTick(latestHaptics)
                            latestOnDir(dx, dy)
                        }
                    }

                    try {
                        compute(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pointerId)) {
                                event.changes.forEach { it.consume() }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            compute(change.position)
                        }
                    } finally {
                        curDx = 0
                        curDy = 0
                        latestOnDir(0, 0)
                    }
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val arm = w * 0.36f
            val armOffset = (w - arm) / 2f
            val r = CornerRadius(6.dp.toPx(), 6.dp.toPx())

            // Offset contact shadow
            drawRoundRect(Color.Black.copy(alpha = 0.22f), Offset(armOffset + 1f, 5f), Size(arm, h - 4f), r)
            drawRoundRect(Color.Black.copy(alpha = 0.22f), Offset(3f, armOffset + 4f), Size(w - 4f, arm), r)

            // Machined dark steel cross
            drawRoundRect(FlipPadColors.KnobChamfer, Offset(armOffset, 2f), Size(arm, h - 4f), r)
            drawRoundRect(FlipPadColors.KnobChamfer, Offset(2f, armOffset), Size(w - 4f, arm), r)
            drawRoundRect(FlipPadColors.SteelOuter, Offset(armOffset, 2f), Size(arm, h - 4f), r, style = Stroke(1.2.dp.toPx()))
            drawRoundRect(FlipPadColors.SteelOuter, Offset(2f, armOffset), Size(w - 4f, arm), r, style = Stroke(1.2.dp.toPx()))
            drawRect(FlipPadColors.KnobChamfer, Offset(armOffset + 2f, armOffset + 2f), Size(arm - 4f, arm - 4f))

            if (curDy < 0) drawRoundRect(FlipPadColors.AmberFillCeramic, Offset(armOffset + 3f, 5f), Size(arm - 6f, h * 0.32f), r)
            if (curDy > 0) drawRoundRect(FlipPadColors.AmberFillCeramic, Offset(armOffset + 3f, h * 0.68f - 5f), Size(arm - 6f, h * 0.32f), r)
            if (curDx < 0) drawRoundRect(FlipPadColors.AmberFillCeramic, Offset(5f, armOffset + 3f), Size(w * 0.32f, arm - 6f), r)
            if (curDx > 0) drawRoundRect(FlipPadColors.AmberFillCeramic, Offset(w * 0.68f - 5f, armOffset + 3f), Size(w * 0.32f, arm - 6f), r)

            fun drawArrow(active: Boolean, tip: Offset, p1: Offset, p2: Offset) {
                arrowPath.reset()
                arrowPath.moveTo(tip.x, tip.y)
                arrowPath.lineTo(p1.x, p1.y)
                arrowPath.lineTo(p2.x, p2.y)
                arrowPath.close()
                drawPath(arrowPath, if (active) Color.White else FlipPadColors.OledInkSecondary)
            }

            val cx = w / 2f
            val cy = h / 2f
            val tri = w * 0.068f
            drawArrow(curDy < 0, Offset(cx, h * 0.14f), Offset(cx - tri, h * 0.25f), Offset(cx + tri, h * 0.25f))
            drawArrow(curDy > 0, Offset(cx, h * 0.86f), Offset(cx - tri, h * 0.75f), Offset(cx + tri, h * 0.75f))
            drawArrow(curDx < 0, Offset(w * 0.14f, cy), Offset(w * 0.25f, cy - tri), Offset(w * 0.25f, cy + tri))
            drawArrow(curDx > 0, Offset(w * 0.86f, cy), Offset(w * 0.75f, cy - tri), Offset(w * 0.75f, cy + tri))
            drawCircle(FlipPadColors.OledVoid, w * 0.07f, Offset(cx, cy))
        }
    }
}

enum class FaceGlyphKind {
    TEXT,
    PS_CROSS,
    PS_CIRCLE,
    PS_SQUARE,
    PS_TRIANGLE,
}

/**
 * Hold-safe multi-touch milled ceramic button (`PointerId`-isolated for simultaneous holds).
 */
@Composable
fun HoldTouchButton(
    label: String,
    accent: Color = FlipPadColors.AmberInkCeramic,
    glyphKind: FaceGlyphKind = FaceGlyphKind.TEXT,
    circular: Boolean = false,
    hapticsEnabled: Boolean = true,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    val scope = rememberCoroutineScope()
    val trianglePath = remember { Path() }
    var pressed by remember { mutableStateOf(false) }
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    val shape = if (circular) CircleShape else RoundedCornerShape(7.dp)

    Box(
        modifier = modifier
            .semantics {
                role = Role.Button
                contentDescription = label
                onClick(label = "Press $label") {
                    scope.launch {
                        latestOnPress(true)
                        try { delay(60L) } finally { latestOnPress(false) }
                    }
                    true
                }
            }
            .graphicsLayer {
                translationY = if (pressed) 1.5.dp.toPx() else 0f
                val s = if (pressed) 0.96f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(shape)
            .background(if (pressed) FlipPadColors.InkPrimary else FlipPadColors.CeramicHi)
            .border(
                width = if (pressed) 1.5.dp else 1.dp,
                color = if (pressed) accent else FlipPadColors.HairlineRule,
                shape = shape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    down.consume()
                    pressed = true
                    view.flippadTick(latestHaptics)
                    latestOnPress(true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pid)) {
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
                        pressed = false
                        latestOnPress(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val fg = if (pressed) FlipPadColors.OledInk else FlipPadColors.InkPrimary
        when (glyphKind) {
            FaceGlyphKind.TEXT -> Text(
                text = label,
                color = fg,
                fontFamily = HankenGroteskFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = if (label.length <= 2) 14.sp else 11.sp,
                maxLines = 1,
                softWrap = false,
            )
            FaceGlyphKind.PS_CROSS -> Canvas(Modifier.size(16.dp)) {
                val sw = 2.4.dp.toPx()
                drawLine(fg, Offset(2f, 2f), Offset(size.width - 2f, size.height - 2f), sw, StrokeCap.Round)
                drawLine(fg, Offset(size.width - 2f, 2f), Offset(2f, size.height - 2f), sw, StrokeCap.Round)
            }
            FaceGlyphKind.PS_CIRCLE -> Canvas(Modifier.size(16.dp)) {
                drawCircle(fg, size.minDimension * 0.42f, style = Stroke(2.4.dp.toPx()))
            }
            FaceGlyphKind.PS_SQUARE -> Canvas(Modifier.size(15.dp)) {
                drawRect(fg, Offset(2f, 2f), Size(size.width - 4f, size.height - 4f), style = Stroke(2.4.dp.toPx()))
            }
            FaceGlyphKind.PS_TRIANGLE -> Canvas(Modifier.size(16.dp)) {
                trianglePath.reset()
                trianglePath.moveTo(size.width / 2f, 1.5f)
                trianglePath.lineTo(size.width - 1.5f, size.height - 2f)
                trianglePath.lineTo(1.5f, size.height - 2f)
                trianglePath.close()
                drawPath(trianglePath, fg, style = Stroke(2.2.dp.toPx()))
            }
        }
    }
}

/**
 * Machined trigger strip (L2 / R2 / BRK / GAS) with internal OLED dot-bar fill gauge.
 */
@Composable
fun AnalogTriggerPad(
    label: String,
    accent: Color = FlipPadColors.LedAmberCore,
    hapticsEnabled: Boolean = true,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dragSlopPx = remember(density) { with(density) { 10.dp.toPx() } }
    var value by remember { mutableFloatStateOf(0f) }
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    Box(
        modifier = modifier
            .height(38.dp)
            .semantics {
                role = Role.Button
                contentDescription = "$label analog trigger"
                onClick(label = "Pull $label") {
                    scope.launch {
                        latestOnChange(1f)
                        try { delay(60L) } finally { latestOnChange(0f) }
                    }
                    true
                }
            }
            .clip(RoundedCornerShape(7.dp))
            .background(FlipPadColors.OledBg)
            .border(
                1.dp,
                if (value > 0.05f) accent else FlipPadColors.ChassisChannel,
                RoundedCornerShape(7.dp),
            )
            .pointerInput(dragSlopPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    down.consume()
                    view.flippadTick(latestHaptics)

                    var movedAnalog = false
                    var currentAnalog = 1.0f
                    val startPos = down.position
                    var prevX = down.position.x
                    fun emit(pos: Offset) {
                        val v = if (!movedAnalog) {
                            if (hypot(pos.x - startPos.x, pos.y - startPos.y) > dragSlopPx) {
                                movedAnalog = true
                                prevX = pos.x
                            }
                            1.0f
                        } else {
                            val dx = pos.x - prevX
                            prevX = pos.x
                            val spanPx = (size.width * 0.75f).coerceAtLeast(1f)
                            currentAnalog = (currentAnalog + dx / spanPx).coerceIn(0.15f, 1.0f)
                            currentAnalog
                        }
                        value = v
                        latestOnChange(v)
                    }

                    try {
                        emit(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pid)) {
                                event.changes.forEach { it.consume() }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pid } ?: break
                            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            emit(change.position)
                        }
                    } finally {
                        value = 0f
                        latestOnChange(0f)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (value > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val segs = 12
                val gap = 2.dp.toPx()
                val segW = (size.width - gap * (segs + 1)) / segs
                val lit = (value * segs).toInt().coerceIn(0, segs)
                for (i in 0 until lit) {
                    val c = if (i >= segs - 2) accent else FlipPadColors.OledDotLit
                    drawRoundRect(
                        color = c.copy(alpha = 0.28f),
                        topLeft = Offset(gap + i * (segW + gap), 3.dp.toPx()),
                        size = Size(segW, size.height - 6.dp.toPx()),
                        cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
                    )
                }
                drawRect(
                    color = accent,
                    topLeft = Offset(0f, size.height - 2.5.dp.toPx()),
                    size = Size(size.width * value, 2.5.dp.toPx()),
                )
            }
        }
        Text(
            text = if (value > 0.05f) "$label ${(value * 100).toInt()}%" else label,
            color = if (value > 0.05f) FlipPadColors.OledInk else FlipPadColors.OledInkSecondary,
            fontFamily = RedHatMonoFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 10.5.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Mini recessed OLED concentric-groove trackpad (Steam Deck style in `meris lvx` glass cavity).
 */
@Composable
fun SteamTrackpad(
    label: String,
    mode: TrackpadMode,
    sensitivity: Float = 1.4f,
    scrollSensitivity: Float = 1.0f,
    accent: Color = FlipPadColors.LedAmberCore,
    size: Dp = 108.dp,
    hapticsEnabled: Boolean = true,
    onMouseDelta: (dx: Int, dy: Int, wheel: Int, pan: Int) -> Unit,
    onTapClick: (buttonMask: Int) -> Unit,
    onStickMove: (x: Float, y: Float) -> Unit,
    onDpad: (dx: Int, dy: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    val density = LocalDensity.current
    val tapSlopPx = remember(density) { with(density) { 10.dp.toPx() } }
    var touching by remember { mutableStateOf(false) }
    var touchPos by remember { mutableStateOf(Offset.Unspecified) }
    var dpadX by remember { mutableIntStateOf(0) }
    var dpadY by remember { mutableIntStateOf(0) }

    val latestMode by rememberUpdatedState(mode)
    val latestSens by rememberUpdatedState(sensitivity)
    val latestScrollSens by rememberUpdatedState(scrollSensitivity)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    val latestOnMouse by rememberUpdatedState(onMouseDelta)
    val latestOnClick by rememberUpdatedState(onTapClick)
    val latestOnStick by rememberUpdatedState(onStickMove)
    val latestOnDpad by rememberUpdatedState(onDpad)

    val xAcc = remember { PointerMath.FractionalAccumulator() }
    val yAcc = remember { PointerMath.FractionalAccumulator() }
    val wAcc = remember { PointerMath.FractionalAccumulator() }
    val pAcc = remember { PointerMath.FractionalAccumulator() }

    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "$label trackpad" }
            .pointerInput(Unit) {
                var lastTapUpAt = 0L
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    val startAt = System.currentTimeMillis()
                    val startPos = down.position
                    var prevPos = down.position
                    var totalTravel = 0f
                    val activeMode = latestMode

                    touching = true
                    touchPos = down.position
                    xAcc.reset(); yAcc.reset(); wAcc.reset(); pAcc.reset()
                    view.flippadTick(latestHaptics)
                    down.consume()

                    val maxStickRadius = (minOf(this.size.width, this.size.height) * 0.36f).coerceAtLeast(1f)
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f

                    fun emitDpad(pos: Offset) {
                        val nx = (pos.x - cx) / (this.size.width / 2f)
                        val ny = (pos.y - cy) / (this.size.height / 2f)
                        val thresh = 0.25f
                        val dx = when {
                            nx < -thresh -> -1
                            nx > thresh -> 1
                            else -> 0
                        }
                        val dy = when {
                            ny < -thresh -> -1
                            ny > thresh -> 1
                            else -> 0
                        }
                        if (dx != dpadX || dy != dpadY) {
                            dpadX = dx
                            dpadY = dy
                            if (dx != 0 || dy != 0) view.flippadTick(latestHaptics)
                            latestOnDpad(dx, dy)
                        }
                    }

                    var canceled = false
                    var completedNormally = false
                    try {
                        if (activeMode == TrackpadMode.DPAD) emitDpad(down.position)

                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pid)) {
                                canceled = true
                                event.changes.forEach { it.consume() }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pid } ?: break
                            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                completedNormally = !change.isConsumed
                                change.consume()
                                break
                            }
                            val pos = change.position
                            val rawDx = pos.x - prevPos.x
                            val rawDy = pos.y - prevPos.y
                            totalTravel += hypot(rawDx, rawDy)
                            prevPos = pos
                            touchPos = pos
                            change.consume()

                            when (activeMode) {
                                TrackpadMode.MOUSE_LOOK -> {
                                    val dx = xAcc.apply(rawDx, latestSens * 1.45f)
                                    val dy = yAcc.apply(rawDy, latestSens * 1.45f)
                                    if (dx != 0 || dy != 0) latestOnMouse(dx, dy, 0, 0)
                                }
                                TrackpadMode.SCROLL -> {
                                    val wheel = wAcc.apply(-rawDy, latestScrollSens * 0.09f)
                                    val pan = pAcc.apply(rawDx, latestScrollSens * 0.07f)
                                    if (wheel != 0 || pan != 0) {
                                        view.flippadTick(latestHaptics)
                                        latestOnMouse(0, 0, wheel, pan)
                                    }
                                }
                                TrackpadMode.RIGHT_STICK -> {
                                    val rawVx = ((pos.x - startPos.x) / maxStickRadius).coerceIn(-1f, 1f)
                                    val rawVy = ((pos.y - startPos.y) / maxStickRadius).coerceIn(-1f, 1f)
                                    val (vx, vy) = applyScaledRadialDeadzone(rawVx, rawVy, 0.06f, 0.04f, 1.55f)
                                    latestOnStick(vx, vy)
                                }
                                TrackpadMode.DPAD -> emitDpad(pos)
                            }
                        }
                    } finally {
                        touching = false
                        touchPos = Offset.Unspecified
                        val elapsed = System.currentTimeMillis() - startAt
                        when (activeMode) {
                            TrackpadMode.MOUSE_LOOK -> {
                                if (completedNormally && !canceled && elapsed < 220L && totalTravel < tapSlopPx) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastTapUpAt < 280L) {
                                        lastTapUpAt = 0L
                                        latestOnClick(MouseButtons.RIGHT)
                                    } else {
                                        lastTapUpAt = now
                                        latestOnClick(MouseButtons.LEFT)
                                    }
                                }
                            }
                            TrackpadMode.RIGHT_STICK -> latestOnStick(0f, 0f)
                            TrackpadMode.DPAD -> {
                                dpadX = 0
                                dpadY = 0
                                latestOnDpad(0, 0)
                            }
                            TrackpadMode.SCROLL -> Unit
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val outerR = minOf(this.size.width, this.size.height) * 0.48f

            // Outer ceramic collar + recessed OLED cavity
            drawCircle(FlipPadColors.CeramicHi, outerR + 1.dp.toPx(), center)
            drawCircle(FlipPadColors.OledBg, outerR - 1.dp.toPx(), center)

            val ringColor = if (touching) accent.copy(alpha = 0.25f) else FlipPadColors.OledDotOff
            for (i in TRACKPAD_RING_FACTORS.indices) {
                drawCircle(
                    color = ringColor,
                    radius = outerR * TRACKPAD_RING_FACTORS[i],
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            val tickColor = if (touching) FlipPadColors.OledInk else FlipPadColors.OledStroke
            val tLen = outerR * 0.14f
            drawLine(tickColor, Offset(center.x, center.y - outerR + 3f), Offset(center.x, center.y - outerR + tLen), 1.4.dp.toPx())
            drawLine(tickColor, Offset(center.x, center.y + outerR - 3f), Offset(center.x, center.y + outerR - tLen), 1.4.dp.toPx())
            drawLine(tickColor, Offset(center.x - outerR + 3f, center.y), Offset(center.x - outerR + tLen, center.y), 1.4.dp.toPx())
            drawLine(tickColor, Offset(center.x + outerR - 3f, center.y), Offset(center.x + outerR - tLen, center.y), 1.4.dp.toPx())

            if (mode == TrackpadMode.DPAD) {
                val activeDot = 5.5.dp.toPx()
                if (dpadY < 0) drawCircle(accent, activeDot, Offset(center.x, center.y - outerR * 0.55f))
                if (dpadY > 0) drawCircle(accent, activeDot, Offset(center.x, center.y + outerR * 0.55f))
                if (dpadX < 0) drawCircle(accent, activeDot, Offset(center.x - outerR * 0.55f, center.y))
                if (dpadX > 0) drawCircle(accent, activeDot, Offset(center.x + outerR * 0.55f, center.y))
            }

            if (touching && touchPos != Offset.Unspecified) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.35f), Color.Transparent),
                        center = touchPos,
                        radius = outerR * 0.6f,
                    ),
                    radius = outerR * 0.96f,
                    center = center,
                )
                drawCircle(FlipPadColors.OledInk, 3.5.dp.toPx(), touchPos)
                drawCircle(accent, 10.dp.toPx(), touchPos, style = Stroke(1.3.dp.toPx()))
            }

            drawCircle(
                color = if (touching) accent else FlipPadColors.ChassisChannel,
                radius = outerR,
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = when (mode) {
                    TrackpadMode.MOUSE_LOOK -> "MOUSE"
                    TrackpadMode.SCROLL -> "SCROLL"
                    TrackpadMode.RIGHT_STICK -> "R-STK"
                    TrackpadMode.DPAD -> "D-PAD"
                },
                color = if (touching) FlipPadColors.OledAmber else FlipPadColors.OledInkSecondary,
                fontFamily = RedHatMonoFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 10.5.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Rear grip paddle bar (L4 / L5 / R4 / R5) rendered as machined anodized steel.
 */
@Composable
fun GripPaddleButton(
    label: String,
    remapBadge: String? = null,
    isRightSide: Boolean = false,
    accent: Color = FlipPadColors.LedAmberCore,
    hapticsEnabled: Boolean = true,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    val shape = if (isRightSide) {
        RoundedCornerShape(topStart = 10.dp, bottomStart = 5.dp, topEnd = 4.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topEnd = 10.dp, bottomEnd = 5.dp, topStart = 4.dp, bottomStart = 4.dp)
    }

    Box(
        modifier = modifier
            .semantics {
                role = Role.Button
                contentDescription = if (!remapBadge.isNullOrBlank()) "$label grip paddle ($remapBadge)" else "$label grip paddle"
                onClick(label = "Press $label") {
                    scope.launch {
                        latestOnPress(true)
                        try { delay(60L) } finally { latestOnPress(false) }
                    }
                    true
                }
            }
            .graphicsLayer {
                translationY = if (pressed) 1.dp.toPx() else 0f
                val s = if (pressed) 0.96f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(shape)
            .background(if (pressed) FlipPadColors.InkPrimary else FlipPadColors.KnobChamfer)
            .border(1.dp, if (pressed) accent else FlipPadColors.SteelOuter, shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    down.consume()
                    pressed = true
                    view.flippadTick(latestHaptics)
                    latestOnPress(true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pid)) {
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
                        pressed = false
                        latestOnPress(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .align(if (isRightSide) Alignment.TopEnd else Alignment.TopStart)
                .padding(top = 4.dp, start = 5.dp, end = 5.dp)
                .size(5.dp)
                .background(if (pressed) accent else FlipPadColors.LedOff.copy(alpha = 0.45f), CircleShape),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = label,
                color = FlipPadColors.OledInk,
                fontFamily = RedHatMonoFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 10.5.sp,
                maxLines = 1,
                softWrap = false,
            )
            if (!remapBadge.isNullOrBlank()) {
                Text(
                    text = remapBadge.take(4).uppercase(),
                    color = if (pressed) FlipPadColors.OledAmber else FlipPadColors.OledMicro,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Circular spun-metal HOME / STEAM emblem button with engraved geometric crank-link glyph.
 */
@Composable
fun SteamEmblemButton(
    accent: Color = FlipPadColors.LedAmberCore,
    hapticsEnabled: Boolean = true,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    Box(
        modifier = modifier
            .semantics {
                role = Role.Button
                contentDescription = "Home emblem"
                onClick(label = "Press Home") {
                    scope.launch {
                        latestOnPress(true)
                        try { delay(60L) } finally { latestOnPress(false) }
                    }
                    true
                }
            }
            .graphicsLayer {
                val s = if (pressed) 0.94f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(CircleShape)
            .background(FlipPadColors.SpunDark)
            .border(if (pressed) 2.dp else 1.4.dp, if (pressed) accent else FlipPadColors.SteelBevelLo, CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    down.consume()
                    pressed = true
                    view.flippadTick(latestHaptics)
                    latestOnPress(true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pid)) {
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
                        pressed = false
                        latestOnPress(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(20.dp)) {
            val fg = if (pressed) accent else FlipPadColors.OledInk
            val hub = Offset(size.width * 0.68f, size.height * 0.34f)
            val knee = Offset(size.width * 0.44f, size.height * 0.68f)
            val socket = Offset(size.width * 0.16f, size.height * 0.56f)
            drawLine(fg, socket, knee, 2.3.dp.toPx(), StrokeCap.Round)
            drawLine(fg, knee, hub, 2.7.dp.toPx(), StrokeCap.Round)
            drawCircle(fg, size.minDimension * 0.22f, hub, style = Stroke(1.9.dp.toPx()))
            drawCircle(fg, size.minDimension * 0.08f, hub)
            drawCircle(fg, size.minDimension * 0.11f, knee)
        }
    }
}

/**
 * Compact ceramic `•••` Quick Menu button.
 */
@Composable
fun QuickMenuButton(
    active: Boolean = false,
    hapticsEnabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TactileButton(
        label = "•••",
        active = active,
        accent = FlipPadColors.AmberInkCeramic,
        onClick = onClick,
        hapticsEnabled = hapticsEnabled,
        height = 40.dp,
        fontSize = 11.sp,
        contentDescriptionOverride = "Quick menu",
        modifier = modifier,
    )
}
