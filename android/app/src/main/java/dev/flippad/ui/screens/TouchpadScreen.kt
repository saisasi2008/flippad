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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.ScreenRotation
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.PointerMath
import dev.flippad.sensors.MotionEngine
import dev.flippad.ui.components.CornerBracketOverlay
import dev.flippad.ui.components.HoldTouchButton
import dev.flippad.ui.components.MicroBadge
import dev.flippad.ui.components.TactileButton
import dev.flippad.ui.components.flippadTick
import dev.flippad.ui.theme.FlipPadColors
import kotlin.math.abs
import kotlin.math.hypot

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
    val coroutineScope = rememberCoroutineScope()
    var momentumJob by remember { mutableStateOf<Job?>(null) }
    var gestureLabel by remember { mutableStateOf("READY") }
    var dragHoldActive by remember { mutableStateOf(false) }
    var scrollThumbY by remember { mutableFloatStateOf(-1f) }
    var activePointers by remember { mutableIntStateOf(0) }
    val touchPoints = remember { mutableStateListOf<Offset>() }
    var heldButtons by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val threeFingerThresholdPx = remember(density) { with(density) { 56.dp.toPx() } }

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

    // Immediately sync gestureLabel when gyro toggles, clutch engages, or sensor health changes
    LaunchedEffect(gyroActive, clutchActive, sensorHealth, gyroAvailable, tiltSteeringAvailable) {
        if (activePointers == 0 && !dragHoldActive && scrollThumbY < 0f) {
            gestureLabel = idleStatusLabel()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            momentumJob?.cancel()
            momentumJob = null
            if (dragHoldActive || heldButtons != 0) {
                dragHoldActive = false
                heldButtons = 0
                latestOnBtnChange(MouseButtons.LEFT, false)
                latestOnBtnChange(MouseButtons.RIGHT, false)
                latestOnBtnChange(MouseButtons.MIDDLE, false)
                latestOnBtnChange(MouseButtons.BACK, false)
                latestOnBtnChange(MouseButtons.FORWARD, false)
            }
        }
    }

    val xAcc = remember { PointerMath.FractionalAccumulator() }
    val yAcc = remember { PointerMath.FractionalAccumulator() }
    val scrollYAcc = remember { PointerMath.FractionalAccumulator() }
    val scrollXAcc = remember { PointerMath.FractionalAccumulator() }
    val pinchAcc = remember { PointerMath.FractionalAccumulator() }
    val edgeScrollAcc = remember { PointerMath.FractionalAccumulator() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(FlipPadColors.BgObsidian)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Trackpad + right-edge scroll strip
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Main multi-touch trackpad
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(FlipPadColors.SurfaceCharcoal)
                    .border(
                        1.dp,
                        when {
                            dragHoldActive -> FlipPadColors.FlipperOrange
                            activePointers > 0 -> FlipPadColors.FlipperDim
                            gyroActive -> FlipPadColors.StatusCyan.copy(alpha = 0.6f)
                            else -> FlipPadColors.BorderHairline
                        },
                        RoundedCornerShape(4.dp),
                    )
                    .pointerInput(Unit) {
                        var lastSingleTapUpTime = 0L
                        var lastSingleTapPos = Offset.Zero

                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            // Cancel any ongoing inertial scroll immediately on touch down
                            momentumJob?.cancel()
                            momentumJob = null

                            val gestureStartTime = System.currentTimeMillis()
                            val startPos = firstDown.position
                            var maxFingerCount = 1
                            var totalTravel = 0f
                            var prevPositions = mapOf(firstDown.id to firstDown.position)
                            var prevPinchDist: Float? = null
                            var isDoubleTapDrag = false
                            var threeFingerDx = 0f
                            var threeFingerDy = 0f
                            var threeFingerFired = false
                            var lastScrollVelY = 0f
                            var lastScrollEventMs = 0L

                            xAcc.reset()
                            yAcc.reset()
                            scrollYAcc.reset()
                            scrollXAcc.reset()
                            pinchAcc.reset()

                            // Double-tap + hold engages left-button drag lock
                            if (gestureStartTime - lastSingleTapUpTime < 260L &&
                                hypot(startPos.x - lastSingleTapPos.x, startPos.y - lastSingleTapPos.y) < 42f
                            ) {
                                isDoubleTapDrag = true
                                dragHoldActive = true
                                gestureLabel = "DRAG HOLD"
                                view.flippadTick(latestHaptics)
                                latestOnBtnChange(MouseButtons.LEFT, true)
                            } else {
                                gestureLabel = "1F MOVE"
                            }

                            touchPoints.clear()
                            touchPoints.add(firstDown.position)
                            activePointers = 1
                            firstDown.consume()

                            var gestureCompleted = false
                            try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                activePointers = pressed.size
                                touchPoints.clear()
                                pressed.forEach { touchPoints.add(it.position) }

                                if (pressed.isEmpty()) {
                                    gestureCompleted = true
                                    break
                                }

                                if (pressed.size > maxFingerCount) {
                                    maxFingerCount = pressed.size
                                    if (isDoubleTapDrag) {
                                        isDoubleTapDrag = false
                                        dragHoldActive = false
                                        latestOnBtnChange(MouseButtons.LEFT, false)
                                    }
                                    prevPinchDist = null
                                }

                                when {
                                    pressed.size == 1 && maxFingerCount < 3 -> {
                                        val c = pressed[0]
                                        val prev = prevPositions[c.id] ?: c.previousPosition
                                        val rawDx = c.position.x - prev.x
                                        val rawDy = c.position.y - prev.y
                                        totalTravel += hypot(rawDx, rawDy)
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
                                        // 3-finger precision swipe: Up=TaskView, Down=Desktop, Left/Right=Virtual Desktop
                                        var sumDx = 0f
                                        var sumDy = 0f
                                        for (p in pressed) {
                                            val prev = prevPositions[p.id] ?: p.previousPosition
                                            sumDx += p.position.x - prev.x
                                            sumDy += p.position.y - prev.y
                                        }
                                        val avgDx = sumDx / pressed.size
                                        val avgDy = sumDy / pressed.size
                                        threeFingerDx += avgDx
                                        threeFingerDy += avgDy
                                        totalTravel += hypot(avgDx, avgDy)
                                        gestureLabel = "3F GESTURE"
                                        if (!threeFingerFired) {
                                            val threshold = threeFingerThresholdPx
                                            when {
                                                threeFingerDy < -threshold && abs(threeFingerDy) > abs(threeFingerDx) * 1.2f -> {
                                                    threeFingerFired = true
                                                    view.flippadTick(latestHaptics)
                                                    gestureLabel = "TASK VIEW"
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
                                                    gestureLabel = "DESK NEXT"
                                                    latestOnThreeFinger("left")
                                                }
                                                threeFingerDx > threshold && abs(threeFingerDx) > abs(threeFingerDy) * 1.2f -> {
                                                    threeFingerFired = true
                                                    view.flippadTick(latestHaptics)
                                                    gestureLabel = "DESK PREV"
                                                    latestOnThreeFinger("right")
                                                }
                                            }
                                        }
                                    }

                                    pressed.size == 2 && maxFingerCount == 2 -> {
                                        val p0 = pressed[0]
                                        val p1 = pressed[1]
                                        val prev0 = prevPositions[p0.id] ?: p0.previousPosition
                                        val prev1 = prevPositions[p1.id] ?: p1.previousPosition

                                        val avgDx = ((p0.position.x - prev0.x) + (p1.position.x - prev1.x)) / 2f
                                        val avgDy = ((p0.position.y - prev0.y) + (p1.position.y - prev1.y)) / 2f
                                        totalTravel += hypot(avgDx, avgDy)

                                        val dist = hypot(p0.position.x - p1.position.x, p0.position.y - p1.position.y)
                                        val lastDist = prevPinchDist
                                        prevPinchDist = dist

                                        if (lastDist != null) {
                                            val pinchDelta = dist - lastDist
                                            if (abs(pinchDelta) > 2.2f && abs(pinchDelta) > abs(avgDy) * 0.9f) {
                                                val zSteps = pinchAcc.apply(pinchDelta, 0.055f)
                                                if (zSteps != 0) {
                                                    gestureLabel = "PINCH ZOOM"
                                                    latestOnZoom(zSteps)
                                                }
                                                lastScrollVelY = 0f
                                            } else {
                                                // Natural 2-finger scroll & horizontal pan
                                                val wheel = scrollYAcc.apply(avgDy, latestScrollSens * 0.065f)
                                                val pan = scrollXAcc.apply(-avgDx, latestScrollSens * 0.055f)
                                                lastScrollVelY = lastScrollVelY * 0.55f + avgDy * 0.45f
                                                lastScrollEventMs = System.currentTimeMillis()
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

                                prevPositions = pressed.associate { it.id to it.position }
                                pressed.forEach { it.consume() }
                            }
                            } finally {
                                activePointers = 0
                                touchPoints.clear()
                                if (isDoubleTapDrag) {
                                    dragHoldActive = false
                                    latestOnBtnChange(MouseButtons.LEFT, false)
                                }
                            }

                            val duration = System.currentTimeMillis() - gestureStartTime
                            if (isDoubleTapDrag) {
                                gestureLabel = "DRAG END"
                            } else if (!gestureCompleted) {
                                gestureLabel = idleStatusLabel()
                            } else if (duration < 240L && totalTravel < 20f && !threeFingerFired) {
                                when (maxFingerCount) {
                                    1 -> {
                                        view.flippadTick(latestHaptics)
                                        latestOnQuickClick(MouseButtons.LEFT)
                                        gestureLabel = "L-CLICK"
                                        lastSingleTapUpTime = System.currentTimeMillis()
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
                                abs(lastScrollVelY) > 6f &&
                                System.currentTimeMillis() - lastScrollEventMs < 90L
                            ) {
                                // Inertial momentum scroll decay
                                val initialVel = lastScrollVelY.coerceIn(-85f, 85f)
                                momentumJob = coroutineScope.launch {
                                    var vel = initialVel
                                    val momAcc = PointerMath.FractionalAccumulator()
                                    while (abs(vel) > 1.2f) {
                                        val step = momAcc.apply(vel, latestScrollSens * 0.06f)
                                        if (step != 0) latestOnDelta(0, 0, step, 0, null)
                                        vel *= 0.86f
                                        delay(16L)
                                    }
                                    gestureLabel = idleStatusLabel()
                                }
                            } else {
                                gestureLabel = idleStatusLabel()
                            }
                        }
                    },
            ) {
                // Technical grid + crosshair + active touch ripples
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = 34.dp.toPx()
                    val gridColor = FlipPadColors.BorderHairline.copy(alpha = 0.42f)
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

                    // Dashed center crosshair
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    val crossColor = FlipPadColors.FlipperDim.copy(alpha = 0.45f)
                    drawLine(crossColor, Offset(size.width / 2f, 20f), Offset(size.width / 2f, size.height - 20f), 1.2f, pathEffect = dash)
                    drawLine(crossColor, Offset(20f, size.height / 2f), Offset(size.width - 20f, size.height / 2f), 1.2f, pathEffect = dash)
                    drawCircle(FlipPadColors.FlipperDim.copy(alpha = 0.5f), 10.dp.toPx(), Offset(size.width / 2f, size.height / 2f), style = Stroke(1.2f))

                    // Live touch ripples
                    touchPoints.forEach { pt ->
                        drawCircle(FlipPadColors.FlipperOrange.copy(alpha = 0.16f), 34.dp.toPx(), pt)
                        drawCircle(FlipPadColors.FlipperOrange.copy(alpha = 0.8f), 18.dp.toPx(), pt, style = Stroke(1.5.dp.toPx()))
                        drawCircle(FlipPadColors.FlipperAmber, 4.dp.toPx(), pt)
                    }
                }

                CornerBracketOverlay(
                    color = if (dragHoldActive) FlipPadColors.FlipperOrange else FlipPadColors.FlipperDim,
                    length = 16.dp,
                    inset = 8.dp,
                )

                // Top telemetry strip inside trackpad
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MicroBadge(
                        text = gestureLabel,
                        textColor = when {
                            dragHoldActive -> FlipPadColors.FlipperOrange
                            activePointers > 0 -> FlipPadColors.FlipperAmber
                            gyroActive && (
                                sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                                    sensorHealth == MotionEngine.SensorHealth.NO_DATA
                                ) -> FlipPadColors.StatusRed
                            gyroActive && (
                                sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                                    sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                                ) -> FlipPadColors.FlipperAmber
                            !gyroAvailable -> FlipPadColors.StatusRed.copy(alpha = 0.85f)
                            gyroActive -> FlipPadColors.StatusCyan
                            else -> FlipPadColors.TextMuted
                        },
                        borderColor = when {
                            dragHoldActive -> FlipPadColors.FlipperOrange
                            gyroActive && (
                                sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                                    sensorHealth == MotionEngine.SensorHealth.NO_DATA
                                ) -> FlipPadColors.StatusRed.copy(alpha = 0.7f)
                            gyroActive && (
                                sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                                    sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                                ) -> FlipPadColors.FlipperAmber.copy(alpha = 0.7f)
                            else -> FlipPadColors.BorderHairline
                        },
                    )
                    MicroBadge(
                        text = if (gyroActive && sensorKind != MotionEngine.SensorKind.NONE) {
                            "${sensorKind.label} • ${String.format("%.1f", pointerSensitivity)}x"
                        } else {
                            "SENS ${String.format("%.1f", pointerSensitivity)}x"
                        },
                        textColor = FlipPadColors.TextMuted,
                    )
                }

                // Bottom micro gesture cheat-sheet
                Text(
                    text = "1F:L • 2F:R/SCROLL • 3F:MID/SWIPE DESK\nPINCH:ZOOM • 2×TAP:DRAG • MOMENTUM",
                    color = FlipPadColors.TextMuted.copy(alpha = 0.5f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp,
                    lineHeight = 11.sp,
                    letterSpacing = 0.4.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                )
            }

            // Dedicated right-edge vertical scroll strip (one-handed use!)
            Box(
                modifier = Modifier
                    .width(38.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(FlipPadColors.SurfaceRaised)
                    .border(
                        1.dp,
                        if (scrollThumbY >= 0f) FlipPadColors.FlipperOrange else FlipPadColors.BorderHairline,
                        RoundedCornerShape(4.dp),
                    )
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val pid = down.id
                            down.consume()
                            edgeScrollAcc.reset()
                            var prevY = down.position.y
                            scrollThumbY = down.position.y
                            gestureLabel = "EDGE SCROLL"
                            view.flippadTick(latestHaptics)

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val c = event.changes.firstOrNull { it.id == pid } ?: break
                                    if (!c.pressed) {
                                        c.consume()
                                        break
                                    }
                                    val dy = prevY - c.position.y
                                    prevY = c.position.y
                                    scrollThumbY = c.position.y.coerceIn(0f, size.height.toFloat())
                                    val wheel = edgeScrollAcc.apply(dy, latestScrollSens * 0.08f)
                                    if (wheel != 0) {
                                        latestOnDelta(0, 0, wheel, 0, null)
                                    }
                                    c.consume()
                                }
                            } finally {
                                scrollThumbY = -1f
                                gestureLabel = idleStatusLabel()
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val ribColor = FlipPadColors.BorderStrong
                    var y = 18.dp.toPx()
                    while (y < size.height - 18.dp.toPx()) {
                        drawLine(
                            color = ribColor,
                            start = Offset(9.dp.toPx(), y),
                            end = Offset(size.width - 9.dp.toPx(), y),
                            strokeWidth = 1.5f,
                        )
                        y += 10.dp.toPx()
                    }
                    if (scrollThumbY >= 0f) {
                        drawRect(
                            color = FlipPadColors.FlipperOrange,
                            topLeft = Offset(3.dp.toPx(), (scrollThumbY - 12.dp.toPx()).coerceAtLeast(2f)),
                            size = androidx.compose.ui.geometry.Size(size.width - 6.dp.toPx(), 24.dp.toPx()),
                        )
                    }
                }
                Text(
                    text = "▲",
                    color = FlipPadColors.FlipperDim,
                    fontSize = 8.sp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 4.dp),
                )
                Text(
                    text = "▼",
                    color = FlipPadColors.FlipperDim,
                    fontSize = 8.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp),
                )
            }
        }

        // Primary mouse buttons: [L] [M] [R] (hold-safe for drag!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HoldTouchButton(
                label = "L",
                accent = FlipPadColors.FlipperOrange,
                hapticsEnabled = hapticsEnabled,
                onPressChange = { down ->
                    heldButtons = if (down) heldButtons or MouseButtons.LEFT else heldButtons and MouseButtons.LEFT.inv()
                    onButtonChange(MouseButtons.LEFT, down)
                },
                modifier = Modifier
                    .weight(1.35f)
                    .height(48.dp),
            )
            HoldTouchButton(
                label = "M",
                accent = FlipPadColors.FlipperAmber,
                hapticsEnabled = hapticsEnabled,
                onPressChange = { down ->
                    heldButtons = if (down) heldButtons or MouseButtons.MIDDLE else heldButtons and MouseButtons.MIDDLE.inv()
                    onButtonChange(MouseButtons.MIDDLE, down)
                },
                modifier = Modifier
                    .weight(0.7f)
                    .height(48.dp),
            )
            HoldTouchButton(
                label = "R",
                accent = FlipPadColors.FlipperOrange,
                hapticsEnabled = hapticsEnabled,
                onPressChange = { down ->
                    heldButtons = if (down) heldButtons or MouseButtons.RIGHT else heldButtons and MouseButtons.RIGHT.inv()
                    onButtonChange(MouseButtons.RIGHT, down)
                },
                modifier = Modifier
                    .weight(1.35f)
                    .height(48.dp),
            )
        }

        // Secondary utility bar: [BACK] [FWD] ([CLUTCH]) [GYRO AIR] ([CAL])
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
                height = 38.dp,
                fontSize = 10.sp,
                modifier = if (gyroActive) Modifier.width(38.dp) else Modifier.weight(1f),
            )
            TactileButton(
                label = if (gyroActive) "" else "FWD",
                icon = Icons.AutoMirrored.Rounded.ArrowForward,
                onClick = { onQuickClick(MouseButtons.FORWARD) },
                hapticsEnabled = hapticsEnabled,
                height = 38.dp,
                fontSize = 10.sp,
                modifier = if (gyroActive) Modifier.width(38.dp) else Modifier.weight(1f),
            )
            if (gyroActive) {
                HoldTouchButton(
                    label = if (clutchActive) "PAUSED" else "CLUTCH",
                    accent = FlipPadColors.FlipperAmber,
                    hapticsEnabled = hapticsEnabled,
                    onPressChange = onClutchChange,
                    modifier = Modifier
                        .weight(1.25f)
                        .height(38.dp),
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
                accent = when {
                    gyroActive && (
                        sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                            sensorHealth == MotionEngine.SensorHealth.NO_DATA
                        ) -> FlipPadColors.StatusRed
                    gyroActive && (
                        sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                            sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                        ) -> FlipPadColors.FlipperAmber
                    else -> FlipPadColors.StatusCyan
                },
                enabled = gyroAvailable,
                ledColor = when {
                    !gyroAvailable -> FlipPadColors.StatusRed.copy(alpha = 0.6f)
                    gyroActive && (
                        sensorHealth == MotionEngine.SensorHealth.REGISTER_FAILED ||
                            sensorHealth == MotionEngine.SensorHealth.NO_DATA
                        ) -> FlipPadColors.StatusRed
                    gyroActive && (
                        sensorHealth == MotionEngine.SensorHealth.CALIBRATING ||
                            sensorHealth == MotionEngine.SensorHealth.UNRELIABLE
                        ) -> FlipPadColors.FlipperAmber
                    gyroActive -> FlipPadColors.StatusCyan
                    else -> null
                },
                onClick = onToggleGyro,
                hapticsEnabled = hapticsEnabled,
                height = 38.dp,
                fontSize = 10.sp,
                modifier = Modifier.weight(if (gyroActive) 1.05f else 1.25f),
            )
            if (gyroActive) {
                TactileButton(
                    label = "",
                    icon = Icons.Rounded.MyLocation,
                    iconTint = FlipPadColors.FlipperAmber,
                    onClick = onCalibrateGyro,
                    hapticsEnabled = hapticsEnabled,
                    height = 38.dp,
                    modifier = Modifier.width(38.dp),
                )
            }
        }
    }
}
