package dev.flippad.ui.screens

import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.PointerMath
import dev.flippad.domain.TargetOs
import dev.flippad.sensors.MotionEngine
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.DotMatrixVuColumn
import dev.flippad.ui.components.HoldTouchButton
import dev.flippad.ui.components.OledBracketBox
import dev.flippad.ui.components.OledCavity
import dev.flippad.ui.components.SilkscreenRule
import dev.flippad.ui.components.SteelFootswitch
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.components.flippadTick
import dev.flippad.ui.theme.FlipPadColors
import dev.flippad.ui.theme.HankenGroteskFamily
import dev.flippad.ui.theme.LocalReducedMotion
import dev.flippad.ui.theme.RedHatMonoFamily
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Shared live multi-touch OLED touchpad surface reused by BOTH `TouchpadScreen` (PAD tab)
 * and `KeyboardScreen` (portrait KEY tab) — zero duplicate gesture, reticle, or VU code.
 */
@Composable
fun TouchpadSurface(
    pointerSensitivity: Float,
    scrollSensitivity: Float,
    gyroActive: Boolean,
    gyroAvailable: Boolean,
    hapticsEnabled: Boolean,
    onMouseDelta: (dx: Int, dy: Int, wheel: Int, pan: Int, buttonsOverride: Int?) -> Unit,
    onButtonChange: (buttonMask: Int, pressed: Boolean) -> Unit,
    onQuickClick: (buttonMask: Int) -> Unit,
    onZoomStep: (wheelDelta: Int) -> Unit,
    onThreeFingerGesture: (direction: String) -> Unit = {},
    modifier: Modifier = Modifier,
    clutchActive: Boolean = false,
    tiltSteeringAvailable: Boolean = false,
    sensorHealth: MotionEngine.SensorHealth = MotionEngine.SensorHealth.OK,
    sensorKind: MotionEngine.SensorKind = MotionEngine.SensorKind.GYROSCOPE,
    heldButtons: Int = 0,
    onHeldButtonsChange: (Int) -> Unit = {},
    showBottomHint: Boolean = true,
    targetOs: TargetOs = TargetOs.WINDOWS,
    onVelXChange: (Float) -> Unit = {},
    onVelYChange: (Float) -> Unit = {},
    onDragHoldChange: (Boolean) -> Unit = {},
    externalVelX: Float = 0f,
    externalVelY: Float = 0f,
    externalStatusLabel: String? = null,
    externalMomentumJob: Job? = null,
    onMomentumJobChange: ((Job?) -> Unit)? = null,
    topRightOverlay: (@Composable () -> Unit)? = null,
    bottomBarContent: (@Composable () -> Unit)? = null,
) {
    val view: View = LocalView.current
    val coroutineScope = rememberCoroutineScope()
    var localMomentumJob by remember { mutableStateOf<Job?>(null) }
    val activeMomentumJob = if (onMomentumJobChange != null) externalMomentumJob else localMomentumJob
    val setMomentumJob: (Job?) -> Unit = { job ->
        if (onMomentumJobChange != null) {
            onMomentumJobChange(job)
        } else {
            localMomentumJob = job
        }
    }
    var gestureLabel by remember { mutableStateOf("READY") }
    var dragHoldActive by remember { mutableStateOf(false) }
    var activePointers by remember { mutableIntStateOf(0) }
    val touchPoints = remember { mutableStateListOf<Offset>() }
    val matrixCells = remember { HashMap<Long, Float>(128) }
    val matrixLastPos = remember { HashMap<Long, Offset>(4) }
    val pressedScratch = remember { ArrayList<androidx.compose.ui.input.pointer.PointerInputChange>(6) }
    val liveIdsScratch = remember { HashSet<Long>(6) }
    val prevPositionsScratch = remember { HashMap<androidx.compose.ui.input.pointer.PointerId, Offset>(6) }
    val tapPulses = remember { mutableStateListOf<Triple<Offset, Long, Boolean>>() }
    var matrixHasCells by remember { mutableStateOf(false) }
    var matrixFrameTick by remember { mutableIntStateOf(0) }
    val reducedMotion = LocalReducedMotion.current
    var velLevelX by remember { mutableFloatStateOf(0f) }
    var velLevelY by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val threeFingerThresholdPx = remember(density) { with(density) { 56.dp.toPx() } }
    val matrixPitchPx = remember(density) { with(density) { 14.dp.toPx() } }
    val doubleTapRadiusPx = remember(density) { with(density) { 24.dp.toPx() } }
    val tapSlopPx = remember(density) { with(density) { 10.dp.toPx() } }
    val pinchDeadzonePx = remember(density) { with(density) { 1.1.dp.toPx() } }
    val dpPerPx = remember(density) { 1f / density.density.coerceAtLeast(0.5f) }

    fun packCellKey(gx: Int, gy: Int): Long =
        (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)

    fun stampMatrixAt(pos: Offset, radiusCells: Int = 2, maxDist: Float = 2.55f) {
        val gx = kotlin.math.round(pos.x / matrixPitchPx).toInt()
        val gy = kotlin.math.round(pos.y / matrixPitchPx).toInt()
        for (oy in -radiusCells..radiusCells) {
            for (ox in -radiusCells..radiusCells) {
                val d = hypot(ox.toFloat(), oy.toFloat())
                if (d <= maxDist - 0.2f) {
                    val key = packCellKey(gx + ox, gy + oy)
                    val boost = (1f - d / maxDist).coerceIn(0f, 1f)
                    val prev = matrixCells[key] ?: 0f
                    if (boost > prev) matrixCells[key] = boost
                }
            }
        }
        matrixHasCells = true
    }

    fun stampMatrixSegment(from: Offset?, to: Offset) {
        if (from == null) {
            stampMatrixAt(to)
            return
        }
        val dist = hypot(to.x - from.x, to.y - from.y)
        val step = matrixPitchPx * 0.45f
        val count = (dist / step).toInt().coerceIn(1, 16)
        for (i in 1..count) {
            val t = i.toFloat() / count.toFloat()
            stampMatrixAt(Offset(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t))
        }
    }

    val latestSens by rememberUpdatedState(pointerSensitivity)
    val latestScrollSens by rememberUpdatedState(scrollSensitivity)
    val latestGyroActive by rememberUpdatedState(gyroActive)
    val latestClutchActive by rememberUpdatedState(clutchActive)
    val latestGyroAvailable by rememberUpdatedState(gyroAvailable)
    val latestTiltAvailable by rememberUpdatedState(tiltSteeringAvailable)
    val latestSensorHealth by rememberUpdatedState(sensorHealth)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    val latestOnDelta by rememberUpdatedState(onMouseDelta)
    val latestOnQuickClick by rememberUpdatedState(onQuickClick)
    val latestOnZoom by rememberUpdatedState(onZoomStep)
    val latestOnThreeFinger by rememberUpdatedState(onThreeFingerGesture)
    val latestOnBtnChange by rememberUpdatedState(onButtonChange)
    val latestHeldButtons by rememberUpdatedState(heldButtons)
    val latestTargetOs by rememberUpdatedState(targetOs)
    val latestActiveMomentum by rememberUpdatedState(activeMomentumJob)
    val latestSetMomentum by rememberUpdatedState(setMomentumJob)

    fun idleStatusLabel(): String = when {
        !latestGyroAvailable && latestTiltAvailable -> "TILT-ONLY"
        !latestGyroAvailable -> "NO GYRO"
        !latestGyroActive -> "READY"
        latestClutchActive -> "CLUTCHED"
        latestSensorHealth == MotionEngine.SensorHealth.CALIBRATING -> "CALIBRATING…"
        latestSensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED -> "SENSOR ERR"
        latestSensorHealth == MotionEngine.SensorHealth.UNRELIABLE -> "UNRELIABLE"
        latestSensorHealth == MotionEngine.SensorHealth.NO_DATA -> "STALLED"
        else -> "GYRO AIR"
    }

    LaunchedEffect(gyroActive, clutchActive, sensorHealth, gyroAvailable, tiltSteeringAvailable) {
        if (activePointers == 0 && !dragHoldActive) {
            gestureLabel = idleStatusLabel()
        }
    }

    val hasActiveTouchAnim = !reducedMotion &&
        (touchPoints.isNotEmpty() || matrixHasCells || tapPulses.isNotEmpty())
    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            matrixCells.clear()
            matrixHasCells = false
            tapPulses.clear()
            matrixFrameTick += 1
        }
    }
    LaunchedEffect(hasActiveTouchAnim) {
        if (!hasActiveTouchAnim) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            val now = withFrameNanos { it }
            val dtSec = if (lastNs == 0L) 0.016f else ((now - lastNs).coerceIn(1_000_000L, 48_000_000L) / 1_000_000_000f)
            lastNs = now
            val decay = dtSec * 3.8f
            val it = matrixCells.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val next = entry.value - decay
                if (next <= 0.02f) it.remove() else entry.setValue(next)
            }
            if (matrixCells.isEmpty()) matrixHasCells = false
            tapPulses.removeAll { (now - it.second) > 260_000_000L }
            matrixFrameTick += 1
            if (touchPoints.isEmpty() && matrixCells.isEmpty() && tapPulses.isEmpty()) break
        }
    }

    LaunchedEffect(activePointers) {
        if (activePointers == 0) {
            velLevelX = 0f
            velLevelY = 0f
            onVelXChange(0f)
            onVelYChange(0f)
        }
    }

    LaunchedEffect(velLevelX) { onVelXChange(velLevelX) }
    LaunchedEffect(velLevelY) { onVelYChange(velLevelY) }
    LaunchedEffect(dragHoldActive) { onDragHoldChange(dragHoldActive) }

    DisposableEffect(Unit) {
        onDispose {
            latestActiveMomentum?.cancel()
            latestSetMomentum(null)
            if (dragHoldActive) {
                dragHoldActive = false
                if ((latestHeldButtons and MouseButtons.LEFT) == 0) {
                    latestOnBtnChange(MouseButtons.LEFT, false)
                }
            }
        }
    }

    val xAcc = remember { PointerMath.FractionalAccumulator() }
    val yAcc = remember { PointerMath.FractionalAccumulator() }
    val scrollYAcc = remember { PointerMath.FractionalAccumulator() }
    val scrollXAcc = remember { PointerMath.FractionalAccumulator() }
    val pinchAcc = remember { PointerMath.FractionalAccumulator() }

    OledCavity(
        modifier = modifier,
        cornerRadius = 12.dp,
        borderColor = if (dragHoldActive) FlipPadColors.LedAmberCore else FlipPadColors.OledVoid,
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = "Multi-touch trackpad"
                        onClick(label = "Left click") {
                            latestOnQuickClick(MouseButtons.LEFT)
                            true
                        }
                        customActions = listOf(
                            CustomAccessibilityAction("Right click") {
                                latestOnQuickClick(MouseButtons.RIGHT)
                                true
                            },
                            CustomAccessibilityAction("Middle click") {
                                latestOnQuickClick(MouseButtons.MIDDLE)
                                true
                            },
                            CustomAccessibilityAction("Scroll up") {
                                latestOnDelta(0, 0, 3, 0, null)
                                true
                            },
                            CustomAccessibilityAction("Scroll down") {
                                latestOnDelta(0, 0, -3, 0, null)
                                true
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        var lastSingleTapUpTime = 0L
                        var lastSingleTapPos = Offset.Zero

                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            latestActiveMomentum?.cancel()
                            latestSetMomentum(null)

                            val gestureStartTime = firstDown.uptimeMillis
                            val startPos = firstDown.position
                            var maxFingerCount = 1
                            var totalTravel = 0f
                            prevPositionsScratch.clear()
                            prevPositionsScratch[firstDown.id] = firstDown.position
                            var prevPinchDist: Float? = null
                            var isDoubleTapDrag = false
                            var ownedDragHold = false
                            var threeFingerDx = 0f
                            var threeFingerDy = 0f
                            var threeFingerFired = false
                            var pinchFired = false
                            var lastScrollVelY = 0f
                            var lastScrollVelX = 0f
                            var lastScrollEventMs = 0L
                            var lastUpMs = gestureStartTime

                            xAcc.reset()
                            yAcc.reset()
                            scrollYAcc.reset()
                            scrollXAcc.reset()
                            pinchAcc.reset()

                            if (gestureStartTime - lastSingleTapUpTime < 260L &&
                                hypot(startPos.x - lastSingleTapPos.x, startPos.y - lastSingleTapPos.y) < doubleTapRadiusPx
                            ) {
                                isDoubleTapDrag = true
                                ownedDragHold = (latestHeldButtons and MouseButtons.LEFT) == 0
                                dragHoldActive = true
                                gestureLabel = "DRAG HOLD"
                                view.flippadTick(latestHaptics)
                                if (ownedDragHold) {
                                    latestOnBtnChange(MouseButtons.LEFT, true)
                                }
                            } else {
                                gestureLabel = "1F MOVE"
                            }

                            touchPoints.clear()
                            touchPoints.add(firstDown.position)
                            var lastActivePt: Offset? = firstDown.position
                            matrixLastPos.clear()
                            matrixLastPos[firstDown.id.value] = firstDown.position
                            if (reducedMotion) matrixCells.clear()
                            stampMatrixAt(firstDown.position)
                            matrixFrameTick += 1
                            activePointers = 1
                            firstDown.consume()

                            var gestureCompleted = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val isCanceled = event.type == PointerEventType.Exit ||
                                        event.changes.any { !it.pressed && it.isConsumed }
                                    pressedScratch.clear()
                                    liveIdsScratch.clear()
                                    for (ch in event.changes) {
                                        lastUpMs = maxOf(lastUpMs, ch.uptimeMillis)
                                        if (ch.pressed) {
                                            pressedScratch.add(ch)
                                            liveIdsScratch.add(ch.id.value)
                                        }
                                    }
                                    val pressed = pressedScratch
                                    activePointers = pressed.size
                                    touchPoints.clear()
                                    if (reducedMotion) matrixCells.clear()
                                    for (change in pressed) {
                                        touchPoints.add(change.position)
                                        if (reducedMotion) {
                                            stampMatrixAt(change.position)
                                        } else {
                                            stampMatrixSegment(matrixLastPos[change.id.value], change.position)
                                        }
                                        matrixLastPos[change.id.value] = change.position
                                    }
                                    if (pressed.isNotEmpty()) {
                                        lastActivePt = pressed[0].position
                                    }
                                    matrixLastPos.keys.retainAll(liveIdsScratch)
                                    if (reducedMotion) matrixFrameTick += 1

                                    if (isCanceled) {
                                        gestureCompleted = false
                                        break
                                    }
                                    if (pressed.isEmpty()) {
                                        gestureCompleted = true
                                        break
                                    }

                                    if (pressed.size > maxFingerCount) {
                                        maxFingerCount = pressed.size
                                        if (isDoubleTapDrag) {
                                            isDoubleTapDrag = false
                                            dragHoldActive = false
                                            if (ownedDragHold && (latestHeldButtons and MouseButtons.LEFT) == 0) {
                                                latestOnBtnChange(MouseButtons.LEFT, false)
                                            }
                                            ownedDragHold = false
                                        }
                                        prevPinchDist = null
                                    }

                                    when {
                                        pressed.size == 1 && maxFingerCount == 1 -> {
                                            val c = pressed[0]
                                            val prev = prevPositionsScratch[c.id] ?: c.previousPosition
                                            val rawDx = c.position.x - prev.x
                                            val rawDy = c.position.y - prev.y
                                            val dpDx = rawDx * dpPerPx
                                            val dpDy = rawDy * dpPerPx
                                            totalTravel += hypot(rawDx, rawDy)
                                            velLevelX = (abs(dpDx) / 14f).coerceIn(0f, 1f)
                                            velLevelY = (abs(dpDy) / 14f).coerceIn(0f, 1f)
                                            val dx = xAcc.apply(rawDx, latestSens * 1.15f)
                                            val dy = yAcc.apply(rawDy, latestSens * 1.15f)
                                            if (dx != 0 || dy != 0) {
                                                val btnMask = if (isDoubleTapDrag) {
                                                    latestHeldButtons or MouseButtons.LEFT
                                                } else {
                                                    null
                                                }
                                                latestOnDelta(dx, dy, 0, 0, btnMask)
                                            }
                                            if (!isDoubleTapDrag) gestureLabel = "1F MOVE"
                                            prevPinchDist = null
                                        }

                                        pressed.size >= 3 -> {
                                            var sumDx = 0f
                                            var sumDy = 0f
                                            for (p in pressed) {
                                                val prev = prevPositionsScratch[p.id] ?: p.previousPosition
                                                sumDx += p.position.x - prev.x
                                                sumDy += p.position.y - prev.y
                                            }
                                            val avgDx = sumDx / pressed.size
                                            val avgDy = sumDy / pressed.size
                                            threeFingerDx += avgDx
                                            threeFingerDy += avgDy
                                            totalTravel += hypot(avgDx, avgDy)
                                            velLevelX = (abs(avgDx * dpPerPx) / 12f).coerceIn(0f, 1f)
                                            velLevelY = (abs(avgDy * dpPerPx) / 12f).coerceIn(0f, 1f)
                                            gestureLabel = "3F GESTURE"
                                            if (!threeFingerFired) {
                                                val threshold = threeFingerThresholdPx
                                                val isMac = latestTargetOs == TargetOs.MACOS
                                                when {
                                                    threeFingerDy < -threshold && abs(threeFingerDy) > abs(threeFingerDx) * 1.2f -> {
                                                        threeFingerFired = true
                                                        view.flippadTick(latestHaptics)
                                                        gestureLabel = if (isMac) "MISSION CTL" else "TASK VIEW"
                                                        latestOnThreeFinger("up")
                                                    }
                                                    threeFingerDy > threshold && abs(threeFingerDy) > abs(threeFingerDx) * 1.2f -> {
                                                        threeFingerFired = true
                                                        view.flippadTick(latestHaptics)
                                                        gestureLabel = "DESKTOP"
                                                        latestOnThreeFinger("down")
                                                    }
                                                    threeFingerDx < -threshold && abs(threeFingerDx) > abs(threeFingerDy) * 1.2f -> {
                                                        threeFingerFired = true
                                                        view.flippadTick(latestHaptics)
                                                        gestureLabel = if (isMac) "SPACE NEXT" else "DESK NEXT"
                                                        latestOnThreeFinger("left")
                                                    }
                                                    threeFingerDx > threshold && abs(threeFingerDx) > abs(threeFingerDy) * 1.2f -> {
                                                        threeFingerFired = true
                                                        view.flippadTick(latestHaptics)
                                                        gestureLabel = if (isMac) "SPACE PREV" else "DESK PREV"
                                                        latestOnThreeFinger("right")
                                                    }
                                                }
                                            }
                                        }

                                        pressed.size == 2 && maxFingerCount == 2 -> {
                                            val p0 = pressed[0]
                                            val p1 = pressed[1]
                                            val prev0 = prevPositionsScratch[p0.id] ?: p0.previousPosition
                                            val prev1 = prevPositionsScratch[p1.id] ?: p1.previousPosition

                                            val avgDx = ((p0.position.x - prev0.x) + (p1.position.x - prev1.x)) / 2f
                                            val avgDy = ((p0.position.y - prev0.y) + (p1.position.y - prev1.y)) / 2f
                                            val dpAvgDx = avgDx * dpPerPx
                                            val dpAvgDy = avgDy * dpPerPx
                                            totalTravel += hypot(avgDx, avgDy)
                                            velLevelX = (abs(dpAvgDx) / 12f).coerceIn(0f, 1f)
                                            velLevelY = (abs(dpAvgDy) / 12f).coerceIn(0f, 1f)

                                            val dist = hypot(p0.position.x - p1.position.x, p0.position.y - p1.position.y)
                                            val lastDist = prevPinchDist
                                            prevPinchDist = dist

                                            if (lastDist != null) {
                                                val pinchDelta = dist - lastDist
                                                val maxAxisMove = maxOf(abs(avgDx), abs(avgDy))
                                                if (abs(pinchDelta) > pinchDeadzonePx && abs(pinchDelta) > maxAxisMove * 1.1f) {
                                                    val zSteps = pinchAcc.apply(pinchDelta * dpPerPx, 0.14f)
                                                    if (zSteps != 0) {
                                                        pinchFired = true
                                                        gestureLabel = "PINCH ZOOM"
                                                        latestOnZoom(zSteps)
                                                    }
                                                    lastScrollVelY = 0f
                                                    lastScrollVelX = 0f
                                                } else {
                                                    // Unified natural scroll polarity: drag down -> wheel +, drag right -> pan -
                                                    val wheel = scrollYAcc.apply(dpAvgDy, latestScrollSens * 0.16f)
                                                    val pan = scrollXAcc.apply(-dpAvgDx, latestScrollSens * 0.14f)
                                                    if (abs(dpAvgDy) < 0.4f) {
                                                        lastScrollVelY *= 0.4f
                                                    } else {
                                                        lastScrollVelY = lastScrollVelY * 0.55f + dpAvgDy * 0.45f
                                                    }
                                                    if (abs(dpAvgDx) < 0.4f) {
                                                        lastScrollVelX *= 0.4f
                                                    } else {
                                                        lastScrollVelX = lastScrollVelX * 0.55f + dpAvgDx * 0.45f
                                                    }
                                                    lastScrollEventMs = lastUpMs
                                                    if (wheel != 0 || pan != 0) {
                                                        gestureLabel = "2F SCROLL"
                                                        latestOnDelta(0, 0, wheel, pan, null)
                                                    }
                                                }
                                            } else {
                                                gestureLabel = "2F TOUCH"
                                            }
                                        }
                                    }

                                    prevPositionsScratch.clear()
                                    for (p in pressed) {
                                        prevPositionsScratch[p.id] = p.position
                                        p.consume()
                                    }
                                }
                            } finally {
                                val liftPt = lastActivePt
                                if (!reducedMotion && liftPt != null) {
                                    val liftNow = System.nanoTime()
                                    stampMatrixAt(liftPt, radiusCells = 3, maxDist = 3.4f)
                                    if (tapPulses.size >= 4) tapPulses.removeAt(0)
                                    tapPulses.add(Triple(liftPt, liftNow, isDoubleTapDrag))
                                    matrixFrameTick += 1
                                } else if (reducedMotion) {
                                    matrixCells.clear()
                                    matrixHasCells = false
                                    tapPulses.clear()
                                    matrixFrameTick += 1
                                }
                                matrixLastPos.clear()
                                activePointers = 0
                                touchPoints.clear()
                                velLevelX = 0f
                                velLevelY = 0f
                                if (isDoubleTapDrag) {
                                    dragHoldActive = false
                                    if (ownedDragHold && (latestHeldButtons and MouseButtons.LEFT) == 0) {
                                        latestOnBtnChange(MouseButtons.LEFT, false)
                                    }
                                    ownedDragHold = false
                                }
                            }

                            val duration = (lastUpMs - gestureStartTime).coerceAtLeast(0L)
                            if (isDoubleTapDrag) {
                                gestureLabel = "DRAG END"
                            } else if (!gestureCompleted) {
                                gestureLabel = idleStatusLabel()
                            } else if (duration < 240L && totalTravel < tapSlopPx && !threeFingerFired && !pinchFired) {
                                when (maxFingerCount) {
                                    1 -> {
                                        view.flippadTick(latestHaptics)
                                        latestOnQuickClick(MouseButtons.LEFT)
                                        gestureLabel = "L-CLICK"
                                        lastSingleTapUpTime = lastUpMs
                                        lastSingleTapPos = startPos
                                    }
                                    2 -> {
                                        view.flippadTick(latestHaptics)
                                        latestOnQuickClick(MouseButtons.RIGHT)
                                        gestureLabel = "R-CLICK"
                                    }
                                    else -> {
                                        view.flippadTick(latestHaptics)
                                        latestOnQuickClick(MouseButtons.MIDDLE)
                                        gestureLabel = "M-CLICK"
                                    }
                                }
                            } else if (maxFingerCount == 2 &&
                                !pinchFired &&
                                (abs(lastScrollVelY) > 2.4f || abs(lastScrollVelX) > 2.4f) &&
                                lastUpMs - lastScrollEventMs < 70L
                            ) {
                                val initVy = lastScrollVelY.coerceIn(-34f, 34f)
                                val initVx = lastScrollVelX.coerceIn(-34f, 34f)
                                val job = coroutineScope.launch {
                                    var vy = initVy
                                    var vx = initVx
                                    val momYAcc = PointerMath.FractionalAccumulator()
                                    val momXAcc = PointerMath.FractionalAccumulator()
                                    while (abs(vy) > 0.5f || abs(vx) > 0.5f) {
                                        val stepY = momYAcc.apply(vy, latestScrollSens * 0.15f)
                                        val stepX = momXAcc.apply(-vx, latestScrollSens * 0.13f)
                                        velLevelY = (abs(vy) / 20f).coerceIn(0f, 1f)
                                        velLevelX = (abs(vx) / 20f).coerceIn(0f, 1f)
                                        if (stepY != 0 || stepX != 0) latestOnDelta(0, 0, stepY, stepX, null)
                                        vy *= 0.86f
                                        vx *= 0.86f
                                        delay(16L)
                                    }
                                    velLevelY = 0f
                                    velLevelX = 0f
                                    gestureLabel = idleStatusLabel()
                                }
                                latestSetMomentum(job)
                            } else {
                                gestureLabel = idleStatusLabel()
                            }
                        }
                    },
            ) {
                // Subtle reticle grid & touch rings inside OLED glass cavity
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = 36.dp.toPx()
                    val gridColor = FlipPadColors.OledDotOff.copy(alpha = 0.65f)
                    var x = step
                    while (x < size.width) {
                        drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), 1f)
                        x += step
                    }
                    var y = step
                    while (y < size.height) {
                        drawLine(gridColor, Offset(0f, y), Offset(size.width, y), 1f)
                        y += step
                    }

                    // Concept A: Phosphor Matrix (discrete OLED LED pixels matching the VU columns)
                    @Suppress("UNUSED_EXPRESSION")
                    matrixFrameTick
                    val pitch = matrixPitchPx
                    val minDotR = 1.55.dp.toPx()
                    val spanDotR = 2.05.dp.toPx()
                    matrixCells.forEach { (key, energy) ->
                        val gx = (key shr 32).toInt()
                        val gy = key.toInt()
                        val px = gx * pitch
                        val py = gy * pitch
                        val rad = minDotR + spanDotR * energy
                        val col = when {
                            dragHoldActive && energy > 0.72f -> FlipPadColors.LedAmberCore.copy(alpha = 0.95f * energy)
                            dragHoldActive -> FlipPadColors.LedAmberSpec.copy(alpha = 0.70f * energy)
                            energy > 0.80f -> FlipPadColors.LedAmberCore.copy(alpha = energy)
                            energy > 0.50f -> FlipPadColors.LedAmberSpec.copy(alpha = 0.76f * energy)
                            else -> FlipPadColors.OledInk.copy(alpha = 0.64f * energy)
                        }
                        drawCircle(col, rad, Offset(px, py))
                    }

                    // Pixel-snapped concentric tap/lift wave (16 discrete dots, 260 ms)
                    if (!reducedMotion && tapPulses.isNotEmpty()) {
                        val nowNs = System.nanoTime()
                        tapPulses.forEach { (pt, tsNs, isAmber) ->
                            val age = ((nowNs - tsNs).coerceAtLeast(0L) / 260_000_000f).coerceIn(0f, 1f)
                            val ringR = (14f + 44f * age).dp.toPx()
                            val dotR = 2.2.dp.toPx() * (1f - age * 0.4f)
                            val baseCol = if (isAmber) FlipPadColors.LedAmberCore else FlipPadColors.OledInk
                            val alpha = (if (isAmber) 0.68f else 0.58f) * (1f - age)
                            val steps = 16
                            for (i in 0 until steps) {
                                val ang = (i.toDouble() / steps) * (Math.PI * 2.0)
                                val sx = kotlin.math.round((pt.x + kotlin.math.cos(ang).toFloat() * ringR) / pitch) * pitch
                                val sy = kotlin.math.round((pt.y + kotlin.math.sin(ang).toFloat() * ringR) / pitch) * pitch
                                drawCircle(baseCol.copy(alpha = alpha), dotR, Offset(sx, sy))
                            }
                        }
                    }

                    // Razor-tiny domed amber pilot jewel directly under each active fingertip
                    val jewelR = 3.2.dp.toPx()
                    touchPoints.forEach { pt ->
                        drawCircle(FlipPadColors.LedAmberCore, jewelR, pt)
                        drawCircle(
                            color = FlipPadColors.LedAmberSpec.copy(alpha = 0.94f),
                            radius = jewelR * 0.34f,
                            center = Offset(pt.x - jewelR * 0.28f, pt.y - jewelR * 0.28f),
                        )
                    }
                }

                // Flanking vertical dot-matrix VU columns responding to velocity
                DotMatrixVuColumn(
                    level = maxOf(velLevelX, externalVelX),
                    columns = 3,
                    rows = 12,
                    dotSize = 3.dp,
                    dotGap = 2.5.dp,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 10.dp),
                )
                DotMatrixVuColumn(
                    level = maxOf(velLevelY, externalVelY),
                    columns = 3,
                    rows = 12,
                    dotSize = 3.dp,
                    dotGap = 2.5.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 10.dp),
                )

                // Show center readout only while gyro air mouse is active (multi-touch pad text removed)
                if (activePointers == 0 && !dragHoldActive && gyroActive) {
                    Text(
                        text = "air mouse active",
                        color = FlipPadColors.OledMicro.copy(alpha = 0.82f),
                        fontFamily = HankenGroteskFamily,
                        fontWeight = FontWeight.Light,
                        fontSize = 20.sp,
                        letterSpacing = (-0.25).sp,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                // Top OLED bracket status strip
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val statusTint = when {
                        dragHoldActive -> FlipPadColors.OledAmber
                        activePointers > 0 -> FlipPadColors.OledInk
                        gyroActive && (
                            sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                                sensorHealth == MotionEngine.SensorHealth.NO_DATA
                            ) -> FlipPadColors.StatusErrOled
                        gyroActive && (
                            sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                                sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                            ) -> FlipPadColors.StatusWarnOled
                        !gyroAvailable && tiltSteeringAvailable -> FlipPadColors.StatusWarnOled
                        !gyroAvailable -> FlipPadColors.OledMicro
                        gyroActive -> FlipPadColors.StatusCyanOled
                        else -> FlipPadColors.OledInkSecondary
                    }
                    OledBracketBox(
                        text = externalStatusLabel ?: gestureLabel,
                        textColor = statusTint,
                        strokeColor = statusTint.copy(alpha = 0.5f),
                    )
                    if (topRightOverlay != null) {
                        topRightOverlay()
                    } else {
                        OledBracketBox(
                            text = if (activePointers > 0) "${activePointers}F" else if (gyroActive && sensorKind != MotionEngine.SensorKind.NONE) {
                                "${sensorKind.label} ${String.format(Locale.US, "%.1f", pointerSensitivity)}×"
                            } else {
                                "0F • ${String.format(Locale.US, "%.1f", pointerSensitivity)}×"
                            },
                            textColor = FlipPadColors.OledMicro,
                            strokeColor = FlipPadColors.OledStroke.copy(alpha = 0.5f),
                        )
                    }
                }

                // Legible micro gesture hint (`>= 10.5.sp`, `6.99:1` AA on `#101114`)
                if (showBottomHint) {
                    Text(
                        text = "1F left  •  2F scroll/pinch/right  •  3F swipe/mid  •  2×tap drag",
                        color = FlipPadColors.OledMicro,
                        fontFamily = RedHatMonoFamily,
                        fontSize = 10.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
            if (bottomBarContent != null) {
                bottomBarContent()
            }
        }
    }
}

@Composable
fun TouchpadScreen(
    pointerSensitivity: Float,
    scrollSensitivity: Float,
    gyroActive: Boolean,
    gyroAvailable: Boolean,
    hapticsEnabled: Boolean,
    onMouseDelta: (dx: Int, dy: Int, wheel: Int, pan: Int, buttonsOverride: Int?) -> Unit,
    onButtonChange: (buttonMask: Int, pressed: Boolean) -> Unit,
    onQuickClick: (buttonMask: Int) -> Unit,
    onZoomStep: (wheelDelta: Int) -> Unit,
    onThreeFingerGesture: (direction: String) -> Unit = {},
    onToggleGyro: () -> Unit,
    onCalibrateGyro: () -> Unit,
    modifier: Modifier = Modifier,
    clutchActive: Boolean = false,
    onClutchChange: (Boolean) -> Unit = {},
    tiltSteeringAvailable: Boolean = false,
    sensorHealth: MotionEngine.SensorHealth = MotionEngine.SensorHealth.OK,
    sensorKind: MotionEngine.SensorKind = MotionEngine.SensorKind.GYROSCOPE,
) {
    val view: View = LocalView.current
    val density = LocalDensity.current
    val dpPerPx = remember(density) { 1f / density.density.coerceAtLeast(0.5f) }
    var scrollThumbY by remember { mutableFloatStateOf(-1f) }
    var heldButtons by remember { mutableIntStateOf(0) }
    var dragHoldActive by remember { mutableStateOf(false) }
    var velLevelY by remember { mutableFloatStateOf(0f) }
    var scrollLabelOverride by remember { mutableStateOf<String?>(null) }
    var sharedMomentumJob by remember { mutableStateOf<Job?>(null) }
    val latestScrollSens by rememberUpdatedState(scrollSensitivity)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)
    val latestOnDelta by rememberUpdatedState(onMouseDelta)
    val edgeScrollAcc = remember { PointerMath.FractionalAccumulator() }

    LaunchedEffect(scrollThumbY) {
        if (scrollThumbY < 0f) velLevelY = 0f
    }

    DisposableEffect(Unit) {
        onDispose {
            sharedMomentumJob?.cancel()
            sharedMomentumJob = null
            val toRelease = heldButtons
            heldButtons = 0
            if (toRelease != 0) {
                if ((toRelease and MouseButtons.LEFT) != 0) onButtonChange(MouseButtons.LEFT, false)
                if ((toRelease and MouseButtons.RIGHT) != 0) onButtonChange(MouseButtons.RIGHT, false)
                if ((toRelease and MouseButtons.MIDDLE) != 0) onButtonChange(MouseButtons.MIDDLE, false)
                if ((toRelease and MouseButtons.BACK) != 0) onButtonChange(MouseButtons.BACK, false)
                if ((toRelease and MouseButtons.FORWARD) != 0) onButtonChange(MouseButtons.FORWARD, false)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Primary Trackpad OLED Cavity + Knurled Aluminum Scroll Groove
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(FlipPadColors.ChassisChannel)
                .padding(bottom = 0.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            TouchpadSurface(
                pointerSensitivity = pointerSensitivity,
                scrollSensitivity = scrollSensitivity,
                gyroActive = gyroActive,
                gyroAvailable = gyroAvailable,
                hapticsEnabled = hapticsEnabled,
                onMouseDelta = onMouseDelta,
                onButtonChange = onButtonChange,
                onQuickClick = onQuickClick,
                onZoomStep = onZoomStep,
                onThreeFingerGesture = onThreeFingerGesture,
                clutchActive = clutchActive,
                tiltSteeringAvailable = tiltSteeringAvailable,
                sensorHealth = sensorHealth,
                sensorKind = sensorKind,
                heldButtons = heldButtons,
                onHeldButtonsChange = { heldButtons = it },
                onDragHoldChange = { dragHoldActive = it },
                externalVelY = velLevelY,
                externalStatusLabel = scrollLabelOverride,
                externalMomentumJob = sharedMomentumJob,
                onMomentumJobChange = { sharedMomentumJob = it },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )

            // Knurled turned-aluminum vertical edge scroll groove (48dp wide for WCAG touch target)
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                FlipPadColors.SteelBevelLo,
                                FlipPadColors.SteelCapHi,
                                FlipPadColors.SteelBevelLo,
                            ),
                        ),
                    )
                    .border(
                        1.dp,
                        if (scrollThumbY >= 0f) FlipPadColors.LedAmberCore else FlipPadColors.ChassisChannel.copy(alpha = 0.25f),
                        RoundedCornerShape(10.dp),
                    )
                    .semantics {
                        contentDescription = "Vertical scroll strip"
                        customActions = listOf(
                            CustomAccessibilityAction("Scroll up") {
                                latestOnDelta(0, 0, 3, 0, null)
                                true
                            },
                            CustomAccessibilityAction("Scroll down") {
                                latestOnDelta(0, 0, -3, 0, null)
                                true
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            sharedMomentumJob?.cancel()
                            sharedMomentumJob = null
                            val pid = down.id
                            down.consume()
                            edgeScrollAcc.reset()
                            var prevY = down.position.y
                            scrollThumbY = down.position.y
                            scrollLabelOverride = "SCROLL"
                            view.flippadTick(latestHaptics)

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (event.type == PointerEventType.Exit ||
                                        event.changes.any { it.id == pid && !it.pressed && it.isConsumed }
                                    ) {
                                        break
                                    }
                                    val c = event.changes.firstOrNull { it.id == pid } ?: break
                                    if (!c.pressed) {
                                        c.consume()
                                        break
                                    }
                                    // Unified natural scroll polarity matching 2F scroll (drag down -> wheel +)
                                    val dyDp = (c.position.y - prevY) * dpPerPx
                                    prevY = c.position.y
                                    scrollThumbY = c.position.y.coerceIn(0f, size.height.toFloat())
                                    velLevelY = (abs(dyDp) / 10f).coerceIn(0f, 1f)
                                    val wheel = edgeScrollAcc.apply(dyDp, latestScrollSens * 0.20f)
                                    if (wheel != 0) latestOnDelta(0, 0, wheel, 0, null)
                                    c.consume()
                                }
                            } finally {
                                scrollThumbY = -1f
                                velLevelY = 0f
                                scrollLabelOverride = null
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    var y = 26.dp.toPx()
                    while (y < size.height - 26.dp.toPx()) {
                        drawLine(
                            color = Color.Black.copy(alpha = 0.22f),
                            start = Offset(9.dp.toPx(), y),
                            end = Offset(size.width - 9.dp.toPx(), y),
                            strokeWidth = 1.4f,
                        )
                        drawLine(
                            color = Color.White.copy(alpha = 0.45f),
                            start = Offset(9.dp.toPx(), y + 1.4f),
                            end = Offset(size.width - 9.dp.toPx(), y + 1.4f),
                            strokeWidth = 1f,
                        )
                        y += 10.dp.toPx()
                    }
                    if (scrollThumbY >= 0f) {
                        drawRoundRect(
                            color = FlipPadColors.LedAmberCore,
                            topLeft = Offset(5.dp.toPx(), (scrollThumbY - 14.dp.toPx()).coerceAtLeast(4f)),
                            size = Size(size.width - 10.dp.toPx(), 28.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = "Scroll up",
                    tint = FlipPadColors.InkEngraved,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .size(16.dp),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Scroll down",
                    tint = FlipPadColors.InkEngraved,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 6.dp)
                        .size(16.dp),
                )
            }
        }

        ChannelSpacer(5.dp)

        // Lower Ceramic Switch Module (3 concentric steel footswitches + utility caps)
        CeramicPanel(
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        ) {
            SilkscreenRule(label = "left  •  mid  •  right")
            Spacer(Modifier.height(6.dp))

            // Primary Click Rail: concentric brushed-steel tactile footswitches with LED jewels
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SteelFootswitch(
                    label = "L",
                    ledLit = dragHoldActive || (heldButtons and MouseButtons.LEFT) != 0,
                    holdMode = true,
                    switchSize = 56.dp,
                    hapticsEnabled = hapticsEnabled,
                    onPressChange = { down ->
                        heldButtons = if (down) heldButtons or MouseButtons.LEFT else heldButtons and MouseButtons.LEFT.inv()
                        onButtonChange(MouseButtons.LEFT, down)
                    },
                )
                SteelFootswitch(
                    label = "M",
                    ledLit = (heldButtons and MouseButtons.MIDDLE) != 0,
                    holdMode = true,
                    switchSize = 48.dp,
                    hapticsEnabled = hapticsEnabled,
                    onPressChange = { down ->
                        heldButtons = if (down) heldButtons or MouseButtons.MIDDLE else heldButtons and MouseButtons.MIDDLE.inv()
                        onButtonChange(MouseButtons.MIDDLE, down)
                    },
                )
                SteelFootswitch(
                    label = "R",
                    ledLit = (heldButtons and MouseButtons.RIGHT) != 0,
                    holdMode = true,
                    switchSize = 56.dp,
                    hapticsEnabled = hapticsEnabled,
                    onPressChange = { down ->
                        heldButtons = if (down) heldButtons or MouseButtons.RIGHT else heldButtons and MouseButtons.RIGHT.inv()
                        onButtonChange(MouseButtons.RIGHT, down)
                    },
                )
            }

            Spacer(Modifier.height(10.dp))

            // Secondary Utility Control Row (zero settings sprawl — live controls only, >=48dp touch height!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TactileButton(
                    label = if (gyroActive) "" else "BACK",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = { onQuickClick(MouseButtons.BACK) },
                    hapticsEnabled = hapticsEnabled,
                    height = 48.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Browser back",
                    modifier = if (gyroActive) Modifier.width(48.dp) else Modifier.weight(1f),
                )
                TactileButton(
                    label = if (gyroActive) "" else "FWD",
                    icon = Icons.AutoMirrored.Rounded.ArrowForward,
                    onClick = { onQuickClick(MouseButtons.FORWARD) },
                    hapticsEnabled = hapticsEnabled,
                    height = 48.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Browser forward",
                    modifier = if (gyroActive) Modifier.width(48.dp) else Modifier.weight(1f),
                )
                if (gyroActive) {
                    HoldTouchButton(
                        label = if (clutchActive) "PAUSED" else "CLUTCH",
                        accent = FlipPadColors.AmberInkCeramic,
                        hapticsEnabled = hapticsEnabled,
                        onPressChange = onClutchChange,
                        modifier = Modifier
                            .weight(1.15f)
                            .height(48.dp),
                    )
                }
                TactileButton(
                    label = when {
                        !gyroAvailable && tiltSteeringAvailable -> "TILT-ONLY"
                        !gyroAvailable -> "NO GYRO"
                        gyroActive && sensorHealth == MotionEngine.SensorHealth.CALIBRATING -> "CAL…"
                        gyroActive && sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED -> "ERR"
                        gyroActive && sensorHealth == MotionEngine.SensorHealth.NO_DATA -> "STALLED"
                        gyroActive && sensorHealth == MotionEngine.SensorHealth.UNRELIABLE -> "UNREL."
                        gyroActive -> "AIR ON"
                        else -> "GYRO AIR"
                    },
                    icon = Icons.Rounded.ScreenRotation,
                    active = gyroActive,
                    enabled = gyroAvailable,
                    ledColor = when {
                        !gyroAvailable -> FlipPadColors.StatusErrCeramic
                        gyroActive && (
                            sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                                sensorHealth == MotionEngine.SensorHealth.NO_DATA
                            ) -> FlipPadColors.StatusErrOled
                        gyroActive && (
                            sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                                sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                            ) -> FlipPadColors.StatusWarnOled
                        gyroActive -> FlipPadColors.LedAmberCore
                        else -> FlipPadColors.LedOff
                    },
                    onClick = onToggleGyro,
                    hapticsEnabled = hapticsEnabled,
                    height = 48.dp,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(if (gyroActive) 1.05f else 1.25f),
                )
                if (gyroActive) {
                    TactileButton(
                        label = "",
                        icon = Icons.Rounded.MyLocation,
                        iconTint = FlipPadColors.AmberInkCeramic,
                        onClick = onCalibrateGyro,
                        hapticsEnabled = hapticsEnabled,
                        height = 48.dp,
                        contentDescriptionOverride = "Recenter air mouse",
                        modifier = Modifier.width(48.dp),
                    )
                }
            }
        }
    }
}
