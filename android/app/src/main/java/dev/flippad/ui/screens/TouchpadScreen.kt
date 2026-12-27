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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.PointerMath
import dev.flippad.sensors.MotionEngine
import dev.flippad.ui.components.CeramicPanel
import dev.flippad.ui.components.ChannelSpacer
import dev.flippad.ui.components.CornerBracketOverlay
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
import dev.flippad.ui.theme.RedHatMonoFamily
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    var velLevelX by remember { mutableFloatStateOf(0f) }
    var velLevelY by remember { mutableFloatStateOf(0f) }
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

    LaunchedEffect(gyroActive, clutchActive, sensorHealth, gyroAvailable, tiltSteeringAvailable) {
        if (activePointers == 0 && !dragHoldActive && scrollThumbY < 0f) {
            gestureLabel = idleStatusLabel()
        }
    }

    // Decay VU impulses back to 0 cleanly when touch ends so the VU loop goes idle
    LaunchedEffect(activePointers, scrollThumbY) {
        if (activePointers == 0 && scrollThumbY < 0f) {
            velLevelX = 0f
            velLevelY = 0f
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
        modifier = modifier.fillMaxSize(),
    ) {
        // Primary Trackpad OLED Cavity + Knurled Aluminum Scroll Groove
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(FlipPadColors.ChassisChannel)
                .padding(bottom = 0.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            OledCavity(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        var lastSingleTapUpTime = 0L
                        var lastSingleTapPos = Offset.Zero

                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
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
                                            velLevelX = (abs(rawDx) / 36f).coerceIn(0f, 1f)
                                            velLevelY = (abs(rawDy) / 36f).coerceIn(0f, 1f)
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
                                                val prev = prevPositions[p.id] ?: p.previousPosition
                                                sumDx += p.position.x - prev.x
                                                sumDy += p.position.y - prev.y
                                            }
                                            val avgDx = sumDx / pressed.size
                                            val avgDy = sumDy / pressed.size
                                            threeFingerDx += avgDx
                                            threeFingerDy += avgDy
                                            totalTravel += hypot(avgDx, avgDy)
                                            velLevelX = (abs(avgDx) / 28f).coerceIn(0f, 1f)
                                            velLevelY = (abs(avgDy) / 28f).coerceIn(0f, 1f)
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
                                            velLevelX = (abs(avgDx) / 30f).coerceIn(0f, 1f)
                                            velLevelY = (abs(avgDy) / 30f).coerceIn(0f, 1f)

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
                                velLevelX = 0f
                                velLevelY = 0f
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
                                val initialVel = lastScrollVelY.coerceIn(-85f, 85f)
                                momentumJob = coroutineScope.launch {
                                    var vel = initialVel
                                    val momAcc = PointerMath.FractionalAccumulator()
                                    while (abs(vel) > 1.2f) {
                                        val step = momAcc.apply(vel, latestScrollSens * 0.06f)
                                        velLevelY = (abs(vel) / 48f).coerceIn(0f, 1f)
                                        if (step != 0) latestOnDelta(0, 0, step, 0, null)
                                        vel *= 0.86f
                                        delay(16L)
                                    }
                                    velLevelY = 0f
                                    gestureLabel = idleStatusLabel()
                                }
                            } else {
                                gestureLabel = idleStatusLabel()
                            }
                        }
                    },
                cornerRadius = 12.dp,
                borderColor = if (dragHoldActive) FlipPadColors.LedAmberCore else FlipPadColors.OledVoid,
                contentPadding = PaddingValues(0.dp),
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

                    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    val crossColor = FlipPadColors.OledStroke.copy(alpha = 0.45f)
                    drawLine(crossColor, Offset(size.width / 2f, 24f), Offset(size.width / 2f, size.height - 24f), 1.1f, pathEffect = dash)
                    drawLine(crossColor, Offset(24f, size.height / 2f), Offset(size.width - 24f, size.height / 2f), 1.1f, pathEffect = dash)
                    drawCircle(crossColor, 10.dp.toPx(), Offset(size.width / 2f, size.height / 2f), style = Stroke(1.1f))

                    touchPoints.forEach { pt ->
                        drawCircle(FlipPadColors.LedAmberCore.copy(alpha = 0.16f), 32.dp.toPx(), pt)
                        drawCircle(FlipPadColors.OledInk.copy(alpha = 0.85f), 16.dp.toPx(), pt, style = Stroke(1.3.dp.toPx()))
                        drawCircle(FlipPadColors.LedAmberCore, 4.dp.toPx(), pt)
                    }
                }

                CornerBracketOverlay(
                    color = if (dragHoldActive) FlipPadColors.LedAmberCore else FlipPadColors.OledInk.copy(alpha = 0.24f),
                    length = 14.dp,
                    inset = 10.dp,
                )

                // Flanking vertical dot-matrix VU columns responding to velocity
                DotMatrixVuColumn(
                    level = velLevelX,
                    columns = 3,
                    rows = 12,
                    dotSize = 3.dp,
                    dotGap = 2.5.dp,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 10.dp),
                )
                DotMatrixVuColumn(
                    level = velLevelY,
                    columns = 3,
                    rows = 12,
                    dotSize = 3.dp,
                    dotGap = 2.5.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 10.dp),
                )

                // Center lowercase hint (fades out cleanly while touching)
                if (activePointers == 0 && !dragHoldActive) {
                    Text(
                        text = if (gyroActive) "air mouse active" else "multi-touch pad",
                        color = FlipPadColors.OledMicro.copy(alpha = 0.65f),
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
                        !gyroAvailable -> FlipPadColors.StatusErrOled
                        gyroActive -> FlipPadColors.StatusCyanOled
                        else -> FlipPadColors.OledInkSecondary
                    }
                    OledBracketBox(
                        text = gestureLabel,
                        textColor = statusTint,
                        strokeColor = statusTint.copy(alpha = 0.5f),
                    )
                    OledBracketBox(
                        text = if (activePointers > 0) "${activePointers}F" else if (gyroActive && sensorKind != MotionEngine.SensorKind.NONE) {
                            "${sensorKind.label} ${String.format("%.1f", pointerSensitivity)}×"
                        } else {
                            "0F • ${String.format("%.1f", pointerSensitivity)}×"
                        },
                        textColor = FlipPadColors.OledMicro,
                        strokeColor = FlipPadColors.OledStroke.copy(alpha = 0.5f),
                    )
                }

                // Legible micro gesture hint (`>= 10.5.sp`, `6.99:1` AA on `#101114`)
                Text(
                    text = "1F left  •  2F scroll/right  •  3F swipe/mid  •  2×tap drag",
                    color = FlipPadColors.OledMicro,
                    fontFamily = RedHatMonoFamily,
                    fontSize = 10.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }

            // Knurled turned-aluminum vertical edge scroll groove
            Box(
                modifier = Modifier
                    .width(44.dp)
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
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val pid = down.id
                            down.consume()
                            edgeScrollAcc.reset()
                            var prevY = down.position.y
                            scrollThumbY = down.position.y
                            gestureLabel = "SCROLL"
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
                                    velLevelY = (abs(dy) / 22f).coerceIn(0f, 1f)
                                    val wheel = edgeScrollAcc.apply(dy, latestScrollSens * 0.08f)
                                    if (wheel != 0) latestOnDelta(0, 0, wheel, 0, null)
                                    c.consume()
                                }
                            } finally {
                                scrollThumbY = -1f
                                velLevelY = 0f
                                gestureLabel = idleStatusLabel()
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

            // Secondary Utility Control Row (zero settings sprawl — live controls only!)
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
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Browser back",
                    modifier = if (gyroActive) Modifier.width(46.dp) else Modifier.weight(1f),
                )
                TactileButton(
                    label = if (gyroActive) "" else "FWD",
                    icon = Icons.AutoMirrored.Rounded.ArrowForward,
                    onClick = { onQuickClick(MouseButtons.FORWARD) },
                    hapticsEnabled = hapticsEnabled,
                    height = 44.dp,
                    fontSize = 10.5.sp,
                    contentDescriptionOverride = "Browser forward",
                    modifier = if (gyroActive) Modifier.width(46.dp) else Modifier.weight(1f),
                )
                if (gyroActive) {
                    HoldTouchButton(
                        label = if (clutchActive) "PAUSED" else "CLUTCH",
                        accent = FlipPadColors.AmberInkCeramic,
                        hapticsEnabled = hapticsEnabled,
                        onPressChange = onClutchChange,
                        modifier = Modifier
                            .weight(1.15f)
                            .height(44.dp),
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
                    height = 44.dp,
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
                        height = 44.dp,
                        contentDescriptionOverride = "Recenter air mouse",
                        modifier = Modifier.width(46.dp),
                    )
                }
            }
        }
    }
}
