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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.data.TrackpadMode
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.PointerMath
import dev.flippad.sensors.MotionMath
import dev.flippad.ui.theme.FlipPadColors
import kotlin.math.abs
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
 * Detects gesture cancellation using public Compose APIs (Compose 1.7 keeps
 * PointerEvent.motionEvent internal). On Android ACTION_CANCEL / palm rejection,
 * Compose drops change.pressed so every gesture's finally {} block releases inputs cleanly.
 */
private fun isPointerCanceled(event: PointerEvent, pointerId: PointerId): Boolean {
    return event.type == PointerEventType.Exit ||
        event.changes.any { it.id == pointerId && !it.pressed && it.isConsumed }
}

/**
 * Multi-touch-safe analog thumbstick tracking its own PointerId so simultaneous
 * stick + ABXY + trigger touches never steal or cancel each other.
 */
@Composable
fun AnalogStickPad(
    label: String,
    externalX: Float = 0f,
    externalY: Float = 0f,
    size: Dp = 132.dp,
    accent: Color = FlipPadColors.FlipperOrange,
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
    // Read ONLY inside Canvas / graphicsLayer (Draw phase) so thumb moves cause ZERO recompositions
    val thumbXState = remember { mutableFloatStateOf(0f) }
    val thumbYState = remember { mutableFloatStateOf(0f) }
    val draggingState = remember { mutableStateOf(false) }
    var clickHeld by remember { mutableStateOf(false) }

    val latestOnMove by rememberUpdatedState(onMove)
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestOnStickClick by rememberUpdatedState(onStickClick)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    val latestExponent by rememberUpdatedState(responseExponent)
    val latestDeadzone by rememberUpdatedState(innerDeadzone)
    val latestExternalX by rememberUpdatedState(externalX)
    val latestExternalY by rememberUpdatedState(externalY)

    Box(
        modifier = modifier
            .size(size)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId: PointerId = down.id
                    draggingState.value = true
                    view.flippadTick(latestHaptics)
                    latestOnPress(true)

                    val geometricCenter = Offset(this.size.width / 2f, this.size.height / 2f)
                    val maxRadius = (minOf(this.size.width, this.size.height) * 0.36f).coerceAtLeast(1f)
                    // Soft floating origin when thumb lands near center prevents sudden initial snap
                    val downDist = hypot(down.position.x - geometricCenter.x, down.position.y - geometricCenter.y)
                    val origin = if (downDist <= maxRadius * 0.45f) down.position else geometricCenter

                    fun emitFrom(pos: Offset) {
                        var dx = pos.x - origin.x
                        var dy = pos.y - origin.y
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
            val drawX = if (dragging) thumbXState.floatValue else latestExternalX.coerceIn(-1f, 1f)
            val drawY = if (dragging) thumbYState.floatValue else latestExternalY.coerceIn(-1f, 1f)

            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val outerR = minOf(this.size.width, this.size.height) * 0.47f
            val travelR = minOf(this.size.width, this.size.height) * 0.36f
            val knobR = minOf(this.size.width, this.size.height) * 0.21f

            // Outer housing
            drawCircle(FlipPadColors.SurfaceCharcoal, outerR, center)
            drawCircle(
                color = if (dragging) accent else FlipPadColors.BorderStrong,
                radius = outerR,
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )
            // Deadzone ring & crosshair
            drawCircle(
                color = FlipPadColors.BorderHairline,
                radius = travelR * 0.55f,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawLine(
                color = FlipPadColors.BorderHairline,
                start = Offset(center.x - outerR + 10.dp.toPx(), center.y),
                end = Offset(center.x + outerR - 10.dp.toPx(), center.y),
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = FlipPadColors.BorderHairline,
                start = Offset(center.x, center.y - outerR + 10.dp.toPx()),
                end = Offset(center.x, center.y + outerR - 10.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
            )
            // Knob tether line
            val knobCenter = Offset(center.x + drawX * travelR, center.y + drawY * travelR)
            if (dragging || abs(drawX) > 0.03f || abs(drawY) > 0.03f) {
                drawLine(
                    color = accent.copy(alpha = 0.55f),
                    start = center,
                    end = knobCenter,
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            // Thumb knob
            drawCircle(
                color = if (dragging) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated,
                radius = knobR,
                center = knobCenter,
            )
            drawCircle(
                color = if (dragging) accent else FlipPadColors.FlipperDim,
                radius = knobR,
                center = knobCenter,
                style = Stroke(width = 2.dp.toPx()),
            )
            drawCircle(
                color = if (dragging) accent else FlipPadColors.TextMuted.copy(alpha = 0.5f),
                radius = knobR * 0.3f,
                center = knobCenter,
            )
        }
        Text(
            text = label,
            color = FlipPadColors.TextMuted.copy(alpha = 0.7f),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .graphicsLayer {
                    val dragging = draggingState.value
                    val dx = if (dragging) thumbXState.floatValue else latestExternalX
                    val dy = if (dragging) thumbYState.floatValue else latestExternalY
                    alpha = if (!dragging && abs(dx) < 0.05f && abs(dy) < 0.05f) 1f else 0f
                },
        )
        if (stickClickLabel != null && onStickClick != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (clickHeld) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated)
                    .border(
                        width = 1.dp,
                        color = if (clickHeld) accent else FlipPadColors.BorderStrong,
                        shape = RoundedCornerShape(4.dp),
                    )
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
                    }
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stickClickLabel,
                    color = if (clickHeld) accent else FlipPadColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Black,
                    fontSize = 8.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * 8-way multi-touch-safe D-Pad tracking its own PointerId.
 */
@Composable
fun DPadControl(
    size: Dp = 128.dp,
    hapticsEnabled: Boolean = true,
    onDirection: (dx: Int, dy: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    var curDx by remember { mutableStateOf(0) }
    var curDy by remember { mutableStateOf(0) }
    val arrowPath = remember { Path() }
    val latestOnDir by rememberUpdatedState(onDirection)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    Box(
        modifier = modifier
            .size(size)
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
            val arm = w * 0.34f
            val armOffset = (w - arm) / 2f
            val r = CornerRadius(4.dp.toPx(), 4.dp.toPx())

            // Cross housing
            drawRoundRect(FlipPadColors.KeycapElevated, Offset(armOffset, 2f), Size(arm, h - 4f), r)
            drawRoundRect(FlipPadColors.KeycapElevated, Offset(2f, armOffset), Size(w - 4f, arm), r)
            drawRoundRect(FlipPadColors.BorderStrong, Offset(armOffset, 2f), Size(arm, h - 4f), r, style = Stroke(1.dp.toPx()))
            drawRoundRect(FlipPadColors.BorderStrong, Offset(2f, armOffset), Size(w - 4f, arm), r, style = Stroke(1.dp.toPx()))
            // Mask inner overlap cleanly
            drawRect(FlipPadColors.KeycapElevated, Offset(armOffset + 2f, armOffset + 2f), Size(arm - 4f, arm - 4f))

            fun drawArrow(active: Boolean, tip: Offset, p1: Offset, p2: Offset) {
                arrowPath.reset()
                arrowPath.moveTo(tip.x, tip.y)
                arrowPath.lineTo(p1.x, p1.y)
                arrowPath.lineTo(p2.x, p2.y)
                arrowPath.close()
                drawPath(arrowPath, if (active) FlipPadColors.FlipperOrange else FlipPadColors.TextMuted)
            }

            // Up highlight & glyph
            if (curDy < 0) drawRoundRect(FlipPadColors.KeycapPressed, Offset(armOffset + 2f, 4f), Size(arm - 4f, h * 0.33f), r)
            if (curDy > 0) drawRoundRect(FlipPadColors.KeycapPressed, Offset(armOffset + 2f, h * 0.67f - 4f), Size(arm - 4f, h * 0.33f), r)
            if (curDx < 0) drawRoundRect(FlipPadColors.KeycapPressed, Offset(4f, armOffset + 2f), Size(w * 0.33f, arm - 4f), r)
            if (curDx > 0) drawRoundRect(FlipPadColors.KeycapPressed, Offset(w * 0.67f - 4f, armOffset + 2f), Size(w * 0.33f, arm - 4f), r)

            val cx = w / 2f
            val cy = h / 2f
            val tri = w * 0.065f
            drawArrow(curDy < 0, Offset(cx, h * 0.14f), Offset(cx - tri, h * 0.25f), Offset(cx + tri, h * 0.25f))
            drawArrow(curDy > 0, Offset(cx, h * 0.86f), Offset(cx - tri, h * 0.75f), Offset(cx + tri, h * 0.75f))
            drawArrow(curDx < 0, Offset(w * 0.14f, cy), Offset(w * 0.25f, cy - tri), Offset(w * 0.25f, cy + tri))
            drawArrow(curDx > 0, Offset(w * 0.86f, cy), Offset(w * 0.75f, cy - tri), Offset(w * 0.75f, cy + tri))
            // Center dot
            drawCircle(FlipPadColors.BorderHairline, w * 0.06f, Offset(cx, cy))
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
 * Hold-safe multi-touch button (tracks exact PointerId press & release so simultaneous buttons work!).
 */
@Composable
fun HoldTouchButton(
    label: String,
    accent: Color = FlipPadColors.FlipperOrange,
    glyphKind: FaceGlyphKind = FaceGlyphKind.TEXT,
    circular: Boolean = false,
    hapticsEnabled: Boolean = true,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    val shape = if (circular) RoundedCornerShape(50) else RoundedCornerShape(4.dp)

    Box(
        modifier = modifier
            .clip(shape)
            .background(if (pressed) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated)
            .border(if (pressed) 1.5.dp else 1.dp, if (pressed) accent else FlipPadColors.BorderStrong, shape)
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
        val fg = if (pressed) accent else FlipPadColors.TextPrimary
        when (glyphKind) {
            FaceGlyphKind.TEXT -> Text(
                text = label,
                color = fg,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                fontSize = if (label.length <= 2) 14.sp else 10.sp,
                maxLines = 1,
                softWrap = false,
            )
            FaceGlyphKind.PS_CROSS -> Canvas(Modifier.size(16.dp)) {
                val stroke = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round)
                drawLine(fg, Offset(2f, 2f), Offset(size.width - 2f, size.height - 2f), stroke.width, stroke.cap)
                drawLine(fg, Offset(size.width - 2f, 2f), Offset(2f, size.height - 2f), stroke.width, stroke.cap)
            }
            FaceGlyphKind.PS_CIRCLE -> Canvas(Modifier.size(16.dp)) {
                drawCircle(fg, size.minDimension * 0.42f, style = Stroke(2.4.dp.toPx()))
            }
            FaceGlyphKind.PS_SQUARE -> Canvas(Modifier.size(15.dp)) {
                drawRect(fg, Offset(2f, 2f), Size(size.width - 4f, size.height - 4f), style = Stroke(2.4.dp.toPx()))
            }
            FaceGlyphKind.PS_TRIANGLE -> Canvas(Modifier.size(16.dp)) {
                val p = Path().apply {
                    moveTo(size.width / 2f, 1.5f)
                    lineTo(size.width - 1.5f, size.height - 2f)
                    lineTo(1.5f, size.height - 2f)
                    close()
                }
                drawPath(p, fg, style = Stroke(2.2.dp.toPx()))
            }
        }
    }
}

/**
 * Pressure/analog trigger strip (L2 / R2): vertical or horizontal drag sets 0..1 pressure continuously.
 */
@Composable
fun AnalogTriggerPad(
    label: String,
    accent: Color = FlipPadColors.FlipperOrange,
    hapticsEnabled: Boolean = true,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    val density = LocalDensity.current
    val dragSlopPx = remember(density) { with(density) { 10.dp.toPx() } }
    var value by remember { mutableFloatStateOf(0f) }
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(FlipPadColors.KeycapElevated)
            .border(1.dp, if (value > 0.05f) accent else FlipPadColors.BorderStrong, RoundedCornerShape(3.dp))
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
                            // Instant full-pressure tap AND continuous handoff at threshold (zero 1.0 -> 0.15 snap)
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
                drawRect(
                    color = accent.copy(alpha = 0.28f),
                    size = Size(size.width * value, size.height),
                )
                drawRect(
                    color = accent,
                    topLeft = Offset(0f, size.height - 3.dp.toPx()),
                    size = Size(size.width * value, 3.dp.toPx()),
                )
            }
        }
        Text(
            text = if (value > 0.05f) "$label ${(value * 100).toInt()}%" else label,
            color = if (value > 0.05f) accent else FlipPadColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Signature Steam Deck / Steam Controller grooved concentric-ring trackpad.
 * Multi-touch PointerId-isolated, supporting MOUSE_LOOK, SCROLL, RIGHT_STICK, and DPAD modes.
 */
@Composable
fun SteamTrackpad(
    label: String,
    mode: TrackpadMode,
    sensitivity: Float = 1.4f,
    scrollSensitivity: Float = 1.0f,
    accent: Color = FlipPadColors.FlipperOrange,
    size: Dp = 108.dp,
    hapticsEnabled: Boolean = true,
    onMouseDelta: (dx: Int, dy: Int, wheel: Int, pan: Int) -> Unit,
    onTapClick: (buttonMask: Int) -> Unit,
    onStickMove: (x: Float, y: Float) -> Unit,
    onDpad: (dx: Int, dy: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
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
                    try {
                        if (activeMode == TrackpadMode.DPAD) {
                            emitDpad(down.position)
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            if (isPointerCanceled(event, pid)) {
                                canceled = true
                                event.changes.forEach { it.consume() }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pid } ?: break
                            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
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
                                    if (dx != 0 || dy != 0) {
                                        latestOnMouse(dx, dy, 0, 0)
                                    }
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
                                TrackpadMode.DPAD -> {
                                    emitDpad(pos)
                                }
                            }
                        }
                    } finally {
                        touching = false
                        touchPos = Offset.Unspecified
                        val elapsed = System.currentTimeMillis() - startAt
                        when (activeMode) {
                            TrackpadMode.MOUSE_LOOK -> {
                                if (!canceled && elapsed < 220L && totalTravel < 16f) {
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

            // Recessed Steam dish housing
            drawCircle(FlipPadColors.TrackpadDish, outerR, center)

            // Iconic concentric haptic grooves (zero per-frame list allocation)
            val ringColor = if (touching) accent.copy(alpha = 0.24f) else FlipPadColors.TrackpadGroove
            for (i in TRACKPAD_RING_FACTORS.indices) {
                drawCircle(
                    color = ringColor,
                    radius = outerR * TRACKPAD_RING_FACTORS[i],
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            // Cardinal cross ticks
            val tickColor = if (touching) accent.copy(alpha = 0.5f) else FlipPadColors.BorderStrong
            val tLen = outerR * 0.14f
            drawLine(tickColor, Offset(center.x, center.y - outerR + 3f), Offset(center.x, center.y - outerR + tLen), 1.5.dp.toPx())
            drawLine(tickColor, Offset(center.x, center.y + outerR - 3f), Offset(center.x, center.y + outerR - tLen), 1.5.dp.toPx())
            drawLine(tickColor, Offset(center.x - outerR + 3f, center.y), Offset(center.x - outerR + tLen, center.y), 1.5.dp.toPx())
            drawLine(tickColor, Offset(center.x + outerR - 3f, center.y), Offset(center.x + outerR - tLen, center.y), 1.5.dp.toPx())

            // Active DPAD wedge highlight
            if (mode == TrackpadMode.DPAD) {
                val activeDot = 6.dp.toPx()
                if (dpadY < 0) drawCircle(accent, activeDot, Offset(center.x, center.y - outerR * 0.55f))
                if (dpadY > 0) drawCircle(accent, activeDot, Offset(center.x, center.y + outerR * 0.55f))
                if (dpadX < 0) drawCircle(accent, activeDot, Offset(center.x - outerR * 0.55f, center.y))
                if (dpadX > 0) drawCircle(accent, activeDot, Offset(center.x + outerR * 0.55f, center.y))
            }

            // Radial glow following finger
            if (touching && touchPos != Offset.Unspecified) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.42f), Color.Transparent),
                        center = touchPos,
                        radius = outerR * 0.65f,
                    ),
                    radius = outerR * 0.96f,
                    center = center,
                )
                drawCircle(accent, 4.dp.toPx(), touchPos)
                drawCircle(accent.copy(alpha = 0.7f), 11.dp.toPx(), touchPos, style = Stroke(1.3.dp.toPx()))
            }

            // Crisp outer bezel rim
            drawCircle(
                color = if (touching) accent else FlipPadColors.BorderStrong,
                radius = outerR,
                center = center,
                style = Stroke(width = if (touching) 2.dp.toPx() else 1.4.dp.toPx()),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            Text(
                text = when (mode) {
                    TrackpadMode.MOUSE_LOOK -> "MOUSE"
                    TrackpadMode.SCROLL -> "SCROLL"
                    TrackpadMode.RIGHT_STICK -> "R-STICK"
                    TrackpadMode.DPAD -> "D-PAD"
                },
                color = if (touching) accent else FlipPadColors.FlipperAmber.copy(alpha = 0.78f),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                fontSize = 8.sp,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = label,
                color = FlipPadColors.TextMuted.copy(alpha = 0.65f),
                fontFamily = FontFamily.Monospace,
                fontSize = 7.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Rear grip paddle button (L4 / L5 / R4 / R5) styled like Steam Deck back paddles.
 */
@Composable
fun GripPaddleButton(
    label: String,
    remapBadge: String? = null,
    isRightSide: Boolean = false,
    accent: Color = FlipPadColors.FlipperOrange,
    hapticsEnabled: Boolean = true,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    val shape = if (isRightSide) {
        RoundedCornerShape(topStart = 10.dp, bottomStart = 4.dp, topEnd = 3.dp, bottomEnd = 3.dp)
    } else {
        RoundedCornerShape(topEnd = 10.dp, bottomEnd = 4.dp, topStart = 3.dp, bottomStart = 3.dp)
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(if (pressed) FlipPadColors.KeycapPressed else FlipPadColors.KeycapElevated)
            .border(if (pressed) 1.5.dp else 1.dp, if (pressed) accent else FlipPadColors.BorderStrong, shape)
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
        // Accent grip edge bar
        Box(
            modifier = Modifier
                .align(if (isRightSide) Alignment.CenterEnd else Alignment.CenterStart)
                .size(width = 3.dp, height = 18.dp)
                .background(if (pressed) accent else FlipPadColors.FlipperDim),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = label,
                color = if (pressed) accent else FlipPadColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                fontSize = 10.sp,
                maxLines = 1,
                softWrap = false,
            )
            if (!remapBadge.isNullOrBlank()) {
                Text(
                    text = remapBadge.take(5).uppercase(),
                    color = if (pressed) FlipPadColors.FlipperAmber else FlipPadColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 7.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Iconic glowing circular STEAM / HOME hardware button with original geometric crank-link glyph.
 */
@Composable
fun SteamEmblemButton(
    accent: Color = FlipPadColors.FlipperOrange,
    hapticsEnabled: Boolean = true,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view: View = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val latestOnPress by rememberUpdatedState(onPressChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (pressed) accent.copy(alpha = 0.28f) else FlipPadColors.SurfaceCharcoal)
            .border(if (pressed) 2.dp else 1.5.dp, if (pressed) accent else FlipPadColors.FlipperDim, RoundedCornerShape(50))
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
        Canvas(modifier = Modifier.size(22.dp)) {
            val fg = if (pressed) FlipPadColors.TextPrimary else accent
            val hub = Offset(size.width * 0.68f, size.height * 0.34f)
            val knee = Offset(size.width * 0.44f, size.height * 0.68f)
            val socket = Offset(size.width * 0.16f, size.height * 0.56f)
            drawLine(fg, socket, knee, 2.5.dp.toPx(), StrokeCap.Round)
            drawLine(fg, knee, hub, 3.dp.toPx(), StrokeCap.Round)
            drawCircle(fg, size.minDimension * 0.22f, hub, style = Stroke(2.dp.toPx()))
            drawCircle(fg, size.minDimension * 0.08f, hub)
            drawCircle(fg, size.minDimension * 0.12f, knee)
        }
    }
}

/**
 * Compact pill `•••` Quick Menu button matching Steam Deck quick-access button.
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
        accent = FlipPadColors.FlipperOrange,
        onClick = onClick,
        hapticsEnabled = hapticsEnabled,
        height = 28.dp,
        fontSize = 11.sp,
        modifier = modifier,
    )
}
