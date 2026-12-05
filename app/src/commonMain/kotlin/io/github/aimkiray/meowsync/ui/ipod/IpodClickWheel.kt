package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.time.TimeSource
import kotlinx.coroutines.withTimeoutOrNull

/** Reference wheel in tvillarete/ipod-classic-js is 220 CSS px. */
internal const val WHEEL_GLYPH_REF_DP = 220f

/** Mouse / stylus / unknown. Touch uses [WHEEL_TOUCH_STEP_DEG]. */
internal const val WHEEL_POINTER_STEP_DEG = 15f

/** Android finger. Matches upstream TOUCH_ANGLE_OFFSET_THRESHOLD. */
internal const val WHEEL_TOUCH_STEP_DEG = 23f

/** Pan-distance click thresholds: mouse/non-touch 5 px, touch 15 px. */
internal const val WHEEL_CLICK_SLOP_PX = 5f
internal const val WHEEL_TOUCH_CLICK_SLOP_PX = 15f

/** Upstream useLongPressHandler threshold for MENU and center. */
internal const val WHEEL_LONG_PRESS_MS = 500
internal const val WHEEL_MENU_LONG_PRESS_MS = WHEEL_LONG_PRESS_MS

/** Upstream post-gesture click suppression reset. */
internal const val WHEEL_CLICK_SUPPRESS_RESET_MS = 50L

/** Center disc dead-zone radius ratio: avoids polar singularity jitter on center taps. */
internal const val WHEEL_CENTER_DEAD_ZONE_RATIO = 0.45f

/** Defensive cap on emitted wheel ticks per single pointer sample. */
internal const val WHEEL_ACCUMULATOR_MAX_TICKS_PER_SAMPLE = 6

/** Velocity resets after this tick gap, matching upstream/Rockbox. */
internal const val WHEEL_VELOCITY_TIMEOUT_MS = 250L

/** Instantaneous tick-rate cap (ticks/sec) keeping synchronous multi-tick bursts finite. */
internal const val WHEEL_VELOCITY_MAX_INSTANT_RATE = 60f

internal enum class WheelRegion {
    None,
    Menu,
    Previous,
    Next,
    PlayPause,
    Center,
}

/** One raw wheel tick. Menus convert [velocity] to a skip count; scrubbing uses direction only. */
data class IpodWheelRotation(
    val direction: Int,
    val velocity: Float,
)

/** Upstream velocity tiers (ticks/sec): >=0→1, >=6→3, >=10→5, >=14→8. */
internal fun wheelVelocitySkip(velocity: Float): Int = when {
    velocity >= 14f -> 8
    velocity >= 10f -> 5
    velocity >= 6f -> 3
    else -> 1
}

/**
 * Selection-owner delta for one raw wheel tick. Velocity expansion is deliberately
 * installed at this owner boundary, never in the global wheel pipeline: Cover Flow
 * and scrub owners consume [IpodWheelRotation.direction] without multiplication.
 */
internal fun wheelSelectionDelta(rotation: IpodWheelRotation): Int =
    rotation.direction * wheelVelocitySkip(rotation.velocity)

/**
 * Upstream tick velocity smoother. A direction change, first tick, or a gap over
 * 250 ms resets to zero; otherwise `(15*old + 1000/msSinceLastTick)/16`.
 */
internal class WheelVelocityTracker(
    private val nowMs: () -> Long,
) {
    var velocity: Float = 0f
        private set
    private var lastTickMs = -1L
    private var lastDirection = 0

    fun tick(direction: Int): Float {
        val now = nowMs()
        val elapsed = now - lastTickMs
        velocity = if (
            direction != lastDirection || lastTickMs < 0L || elapsed > WHEEL_VELOCITY_TIMEOUT_MS
        ) {
            0f
        } else {
            val instantRate = (1000f / elapsed.coerceAtLeast(1L).toFloat())
                .coerceAtMost(WHEEL_VELOCITY_MAX_INSTANT_RATE)
            (15f * velocity + instantRate) / 16f
        }
        lastTickMs = now
        lastDirection = direction
        return velocity
    }

    fun reset() {
        velocity = 0f
        lastTickMs = -1L
        lastDirection = 0
    }
}

/** JS Math.round(x), including its half-up negative-number behavior. */
private fun jsRound(x: Float): Int = floor(x + 0.5f).toInt()

/** Rounded CSS-degree angle of [pos] around [center], matching getAngleBetweenPoints. */
internal fun wheelAngleDegrees(pos: Offset, center: Offset): Int =
    jsRound(atan2(pos.y - center.y, pos.x - center.x) * 180f / PI.toFloat())

/** Normalizes a raw degree delta to the shortest circular step in `(-180, 180]`. */
internal fun wheelNormalizedAngleDelta(angleDeltaDeg: Int): Int {
    var d = angleDeltaDeg % 360
    if (d > 180) d -= 360
    if (d <= -180) d += 360
    return d
}

/**
 * Circular scroll direction from a raw degree delta. Uses exact shortest-arc
 * normalization in `(-180, 180]` so brisk spins (> 2×threshold) preserve their
 * true direction while `±180°` wraparounds still step in the right direction.
 * Positive is clockwise (screen coordinates, forward scroll); negative counter-clockwise.
 */
internal fun wheelScrollDirection(angleDeltaDeg: Int, thresholdDeg: Float): Int {
    thresholdDeg
    return if (wheelNormalizedAngleDelta(angleDeltaDeg) > 0) 1 else -1
}

/**
 * Continuous angular accumulator for click-wheel rotation. Preserves fractional
 * angular remainder across ticks and emits multiple ticks on fast spins without
 * losing progress or inverting direction past 2×threshold.
 */
internal class WheelAngleAccumulator(
    private val thresholdDeg: Float,
) {
    private var lastAngleDeg: Int? = null
    internal var accumulatedDeg: Float = 0f
        private set

    fun advance(angleDeg: Int, onTick: (direction: Int) -> Unit) {
        val prev = lastAngleDeg
        lastAngleDeg = angleDeg
        if (prev == null || thresholdDeg <= 0f) return
        val step = wheelNormalizedAngleDelta(angleDeg - prev)
        accumulatedDeg += step
        var emitted = 0
        while (abs(accumulatedDeg) >= thresholdDeg && emitted < WHEEL_ACCUMULATOR_MAX_TICKS_PER_SAMPLE) {
            val dir = if (accumulatedDeg > 0f) 1 else -1
            accumulatedDeg -= dir * thresholdDeg
            emitted++
            onTick(dir)
        }
        // Preserve invariant `abs(accumulatedDeg) < thresholdDeg` even when capped,
        // so a stationary or slightly reversed follow-up sample never fires phantom ticks.
        if (abs(accumulatedDeg) >= thresholdDeg) {
            accumulatedDeg = 0f
        }
    }

    fun reset() {
        lastAngleDeg = null
        accumulatedDeg = 0f
    }
}

/**
 * Guard around the polar singularity at the exact wheel center: micro-jitters
 * while tapping the center disc must not emit phantom rotation ticks or cancel
 * a center click.
 */
internal fun wheelInAngleDeadZone(
    pos: Offset,
    center: Offset,
    centerRadiusPx: Float,
): Boolean = centerRadiusPx > 0f &&
    hypot(pos.x - center.x, pos.y - center.y) < centerRadiusPx * WHEEL_CENTER_DEAD_ZONE_RATIO

/**
 * Feeds one pointer sample into [accumulator], resetting the angular anchor
 * whenever the pointer enters the center dead-zone so dragging across the
 * center re-anchors cleanly on exit without firing phantom jump ticks.
 */
internal fun wheelTrackAngleSample(
    pos: Offset,
    center: Offset,
    centerRadiusPx: Float,
    accumulator: WheelAngleAccumulator,
    onTick: (direction: Int) -> Unit,
) {
    if (wheelInAngleDeadZone(pos, center, centerRadiusPx)) {
        accumulator.reset()
    } else {
        accumulator.advance(wheelAngleDegrees(pos, center), onTick)
    }
}

/** CSS-pixel rectangle for one padded wheel glyph container. */
internal data class WheelRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom
}

internal data class WheelHitboxes(
    val menu: WheelRect,
    val previous: WheelRect,
    val next: WheelRect,
    val playPause: WheelRect,
    val centerX: Float,
    val centerY: Float,
    val centerRadius: Float,
)

private const val WHEEL_BUTTON_PADDING = 24f // 12 CSS px on every side
private const val MENU_HIT_W = 45f + WHEEL_BUTTON_PADDING
private const val MENU_HIT_H = 17f + WHEEL_BUTTON_PADDING
private const val SKIP_HIT_W = 25f + WHEEL_BUTTON_PADDING
private const val SKIP_HIT_H = 16f + WHEEL_BUTTON_PADDING
private const val PLAY_HIT_W = 27f + WHEEL_BUTTON_PADDING
private const val PLAY_HIT_H = 15f + WHEEL_BUTTON_PADDING

/** Rectangular padded glyph containers, in the same CSS-px-like unit as [diameter]. */
internal fun wheelHitboxes(diameter: Float, centerDiameter: Float): WheelHitboxes {
    val cx = diameter / 2f
    val cy = diameter / 2f
    return WheelHitboxes(
        menu = WheelRect(cx - MENU_HIT_W / 2f, 0f, cx + MENU_HIT_W / 2f, MENU_HIT_H),
        previous = WheelRect(0f, cy - SKIP_HIT_H / 2f, SKIP_HIT_W, cy + SKIP_HIT_H / 2f),
        next = WheelRect(
            diameter - SKIP_HIT_W,
            cy - SKIP_HIT_H / 2f,
            diameter,
            cy + SKIP_HIT_H / 2f,
        ),
        playPause = WheelRect(
            cx - PLAY_HIT_W / 2f,
            diameter - PLAY_HIT_H,
            cx + PLAY_HIT_W / 2f,
            diameter,
        ),
        centerX = cx,
        centerY = cy,
        centerRadius = centerDiameter / 2f,
    )
}

/** Rectangular edge hitboxes plus the center disc; no ring-sector click geometry. */
internal fun wheelPointerRegion(
    x: Float,
    y: Float,
    diameter: Float,
    centerDiameter: Float,
): WheelRegion {
    if (diameter <= 0f || x < 0f || x > diameter || y < 0f || y > diameter) {
        return WheelRegion.None
    }
    val hitboxes = wheelHitboxes(diameter, centerDiameter)
    if (hypot(x - hitboxes.centerX, y - hitboxes.centerY) <= hitboxes.centerRadius) {
        return WheelRegion.Center
    }
    return when {
        hitboxes.menu.contains(x, y) -> WheelRegion.Menu
        hitboxes.previous.contains(x, y) -> WheelRegion.Previous
        hitboxes.next.contains(x, y) -> WheelRegion.Next
        hitboxes.playPause.contains(x, y) -> WheelRegion.PlayPause
        else -> WheelRegion.None
    }
}

/**
 * Single-pass Gaussian CDF radial stops approximating CSS
 * `box-shadow: <color> 0px 1em 3em inset` on the 90 px center disc
 * (`R = 45 px`, `offsetY = 0.356 * R`, `maxRadius = 1.356 * R`).
 */
internal fun ipodCenterButtonInsetStops(
    shadowColor: Color,
    isBlack: Boolean,
): Array<Pair<Float, Color>> = if (isBlack) {
    arrayOf(
        0.00f to Color.Transparent,
        0.25f to shadowColor.copy(alpha = 0.05f),
        0.45f to shadowColor.copy(alpha = 0.14f),
        0.62f to shadowColor.copy(alpha = 0.28f),
        0.74f to shadowColor.copy(alpha = 0.45f),
        0.85f to shadowColor.copy(alpha = 0.62f),
        0.94f to shadowColor.copy(alpha = 0.74f),
        1.00f to shadowColor.copy(alpha = 0.84f),
    )
} else {
    arrayOf(
        0.00f to Color.Transparent,
        0.25f to shadowColor.copy(alpha = 0.03f),
        0.45f to shadowColor.copy(alpha = 0.09f),
        0.62f to shadowColor.copy(alpha = 0.20f),
        0.74f to shadowColor.copy(alpha = 0.33f),
        0.85f to shadowColor.copy(alpha = 0.47f),
        0.94f to shadowColor.copy(alpha = 0.59f),
        1.00f to shadowColor.copy(alpha = 0.68f),
    )
}

/**
 * Upstream click wheel: fixed circular surface, rectangular padded glyph hitboxes,
 * rotation originating anywhere on the root, velocity-sensitive ticks, and separate
 * 500 ms MENU/center long presses. A rotation suppresses the release click; the
 * suppression latch resets 50 ms after the gesture.
 */
@Composable
fun IpodClickWheel(
    deviceColor: String,
    playing: Boolean,
    diameter: Dp,
    selectDiameter: Dp,
    onMenuClick: () -> Unit,
    onMenuLongClick: () -> Unit,
    onSelectClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onNextClick: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectLongClick: () -> Unit = {},
    onRotate: (IpodWheelRotation) -> Unit = {},
) {
    if (diameter <= 0.dp) return
    val chrome = ipodDeviceChrome(deviceColor)
    val isBlack = deviceColor == "black"
    val playPauseLabel = if (playing) "暂停" else "播放"
    val selectSize = selectDiameter.coerceAtLeast(0.dp)
    val menuClick = rememberUpdatedState(onMenuClick)
    val menuLong = rememberUpdatedState(onMenuLongClick)
    val selectClick = rememberUpdatedState(onSelectClick)
    val selectLong = rememberUpdatedState(onSelectLongClick)
    val playClick = rememberUpdatedState(onPlayPauseClick)
    val previousClick = rememberUpdatedState(onPreviousClick)
    val nextClick = rememberUpdatedState(onNextClick)
    val rotate = rememberUpdatedState(onRotate)
    val clock = remember { TimeSource.Monotonic.markNow() }
    var pressedRegion by remember { mutableStateOf(WheelRegion.None) }

    val centerPressState = animateFloatAsState(
        targetValue = if (pressedRegion == WheelRegion.Center) 1f else 0f,
        animationSpec = tween(WHEEL_PRESS_ANIMATION_MS),
        label = "wheelCenterPress",
    )
    val menuPress by animateFloatAsState(
        targetValue = if (pressedRegion == WheelRegion.Menu) 1f else 0f,
        animationSpec = tween(WHEEL_PRESS_ANIMATION_MS),
        label = "wheelMenuPress",
    )
    val prevPress by animateFloatAsState(
        targetValue = if (pressedRegion == WheelRegion.Previous) 1f else 0f,
        animationSpec = tween(WHEEL_PRESS_ANIMATION_MS),
        label = "wheelPrevPress",
    )
    val nextPress by animateFloatAsState(
        targetValue = if (pressedRegion == WheelRegion.Next) 1f else 0f,
        animationSpec = tween(WHEEL_PRESS_ANIMATION_MS),
        label = "wheelNextPress",
    )
    val playPress by animateFloatAsState(
        targetValue = if (pressedRegion == WheelRegion.PlayPause) 1f else 0f,
        animationSpec = tween(WHEEL_PRESS_ANIMATION_MS),
        label = "wheelPlayPress",
    )

    val wheelSurfaceBrush = remember(isBlack) {
        if (isBlack) {
            Brush.verticalGradient(listOf(Color(0xFF2D2D2F), Color(0xFF232325)))
        } else {
            Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFF4F5F7)))
        }
    }
    val wellShadow = Color.Black.copy(alpha = if (isBlack) 0.45f else 0.15f)
    val wellHighlight = Color.White.copy(alpha = if (isBlack) 0.14f else 0.65f)
    val rimPressTint = if (isBlack) Color.White else Color.Black
    val rimPressPeakAlpha = if (isBlack) 0.10f else 0.08f

    Box(
        modifier
            .size(diameter)
            .drawWithCache {
                val ringWidth = 1.dp.toPx()
                val outerRadius = size.minDimension / 2f + ringWidth / 2f
                val wellBrush = Brush.verticalGradient(
                    0.00f to wellShadow,
                    0.50f to wellShadow.copy(alpha = wellShadow.alpha * 0.45f),
                    0.82f to wellHighlight.copy(alpha = wellHighlight.alpha * 0.45f),
                    1.00f to wellHighlight,
                    startY = -ringWidth,
                    endY = size.height + ringWidth,
                )
                onDrawBehind {
                    drawCircle(
                        brush = wellBrush,
                        radius = outerRadius,
                        center = center,
                        style = Stroke(width = ringWidth),
                    )
                }
            }
            .clip(CircleShape)
            .background(wheelSurfaceBrush)
            .drawBehind {
                val spotRadius = size.minDimension * 0.28f
                fun drawRimPress(progress: Float, centerOffset: Offset) {
                    if (progress <= 0.001f) return
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                rimPressTint.copy(alpha = rimPressPeakAlpha * progress),
                                Color.Transparent,
                            ),
                            center = centerOffset,
                            radius = spotRadius,
                        ),
                        radius = spotRadius,
                        center = centerOffset,
                    )
                }
                drawRimPress(menuPress, Offset(size.width * 0.5f, size.height * 0.14f))
                drawRimPress(prevPress, Offset(size.width * 0.14f, size.height * 0.5f))
                drawRimPress(nextPress, Offset(size.width * 0.86f, size.height * 0.5f))
                drawRimPress(playPress, Offset(size.width * 0.5f, size.height * 0.86f))
            }
            .border(1.dp, chrome.controlBorder, CircleShape)
            .pointerInput(selectSize, LocalDensity.current.density) {
                val velocity = WheelVelocityTracker { clock.elapsedNow().inWholeMilliseconds }
                var clickSuppressedUntilMs = Long.MIN_VALUE / 4
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    val isTouch = down.type == PointerType.Touch
                    val angleThreshold = if (isTouch) {
                        WHEEL_TOUCH_STEP_DEG
                    } else {
                        WHEEL_POINTER_STEP_DEG
                    }
                    val panThreshold = if (isTouch) {
                        WHEEL_TOUCH_CLICK_SLOP_PX
                    } else {
                        WHEEL_CLICK_SLOP_PX
                    }
                    val densityScale = density
                    val wheelCssSize = size.width / densityScale
                    val centerCssSize = selectSize.value
                    fun regionOf(pos: Offset): WheelRegion = wheelPointerRegion(
                        pos.x / densityScale,
                        pos.y / densityScale,
                        wheelCssSize,
                        centerCssSize,
                    )

                    val origin = down.position
                    var latest = origin
                    var hasScrolled = false
                    var longFired = false
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val centerRadiusPx = (selectSize.value / 2f) * densityScale
                    val accumulator = WheelAngleAccumulator(angleThreshold)
                    wheelTrackAngleSample(origin, center, centerRadiusPx, accumulator) {}
                    val downRegion = regionOf(origin)
                    pressedRegion = downRegion

                    fun track(change: PointerInputChange) {
                        latest = change.position
                        if (!change.pressed) return
                        if ((change.position - origin).getDistance() / densityScale >= panThreshold ||
                            regionOf(change.position) != downRegion
                        ) {
                            pressedRegion = WheelRegion.None
                        }
                        wheelTrackAngleSample(change.position, center, centerRadiusPx, accumulator) { direction ->
                            hasScrolled = true
                            pressedRegion = WheelRegion.None
                            rotate.value(
                                IpodWheelRotation(
                                    direction = direction,
                                    velocity = velocity.tick(direction),
                                ),
                            )
                            change.consume()
                        }
                    }

                    try {
                        val releasedBeforeLongPress = withTimeoutOrNull(WHEEL_LONG_PRESS_MS.toLong()) {
                            readUntilUp(pointerId, ::track)
                            true
                        } == true
                        if (!releasedBeforeLongPress) {
                            if (!hasScrolled) {
                                when (downRegion) {
                                    WheelRegion.Menu -> {
                                        longFired = true
                                        menuLong.value()
                                    }
                                    WheelRegion.Center -> {
                                        longFired = true
                                        selectLong.value()
                                    }
                                    else -> Unit
                                }
                            }
                            readUntilUp(pointerId, ::track)
                        }
                    } finally {
                        pressedRegion = WheelRegion.None
                    }

                    val panDistance = (latest - origin).getDistance() / densityScale
                    val isPress = !hasScrolled &&
                        !longFired &&
                        clock.elapsedNow().inWholeMilliseconds >= clickSuppressedUntilMs &&
                        panDistance < panThreshold
                    if (isPress) {
                        when (regionOf(latest)) {
                            WheelRegion.Menu -> menuClick.value()
                            WheelRegion.Previous -> previousClick.value()
                            WheelRegion.Next -> nextClick.value()
                            WheelRegion.PlayPause -> playClick.value()
                            WheelRegion.Center -> selectClick.value()
                            WheelRegion.None -> Unit
                        }
                    }
                    velocity.reset()
                    if (hasScrolled) {
                        clickSuppressedUntilMs =
                            clock.elapsedNow().inWholeMilliseconds + WHEEL_CLICK_SUPPRESS_RESET_MS
                    }
                }
            },
    ) {
        if (selectSize > 0.dp) {
            val insetShadow = chrome.wheelInnerTop
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(selectSize)
                    .graphicsLayer {
                        val s = 1f - 0.025f * centerPressState.value
                        scaleX = s
                        scaleY = s
                    }
                    .clip(CircleShape)
                    .background(chrome.control)
                    .drawWithCache {
                        val r = size.minDimension / 2f
                        if (r <= 0f) {
                            onDrawBehind {}
                        } else {
                            val centerPoint = Offset(size.width / 2f, size.height / 2f)
                            // Faithful `box-shadow: <color> 0px 1em 3em inset`: single
                            // smooth radially-symmetric Gaussian CDF concave dish +
                            // micro top-rim ambient lip + soft bottom inner catch-light.
                            val concaveDish = Brush.radialGradient(
                                colorStops = ipodCenterButtonInsetStops(insetShadow, isBlack),
                                center = Offset(centerPoint.x, centerPoint.y + r * 0.356f),
                                radius = r * 1.356f,
                            )
                            val topLipAmbient = Brush.radialGradient(
                                colorStops = arrayOf(
                                    0.00f to Color.Transparent,
                                    0.85f to Color.Transparent,
                                    1.00f to Color.Black.copy(alpha = if (isBlack) 0.16f else 0.05f),
                                ),
                                center = Offset(centerPoint.x, centerPoint.y + r * 0.08f),
                                radius = r * 1.02f,
                            )
                            val catchLightInset = 1.5.dp.toPx()
                            val catchLightDiameter = (size.minDimension - catchLightInset * 2f)
                                .coerceAtLeast(0f)
                            val catchLightBrush = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.55f to Color.Transparent,
                                    1.00f to Color.White.copy(
                                        alpha = if (isBlack) 0.10f else 0.42f,
                                    ),
                                ),
                                startY = 0f,
                                endY = size.height,
                            )
                            val catchLightStroke = Stroke(width = 1.dp.toPx())
                            onDrawBehind {
                                drawCircle(
                                    brush = concaveDish,
                                    radius = r,
                                    center = centerPoint,
                                )
                                drawCircle(
                                    brush = topLipAmbient,
                                    radius = r,
                                    center = centerPoint,
                                )
                                if (catchLightDiameter > 0f) {
                                    drawArc(
                                        brush = catchLightBrush,
                                        startAngle = 20f,
                                        sweepAngle = 140f,
                                        useCenter = false,
                                        topLeft = Offset(catchLightInset, catchLightInset),
                                        size = Size(catchLightDiameter, catchLightDiameter),
                                        style = catchLightStroke,
                                    )
                                }
                                val press = centerPressState.value
                                if (press > 0.001f) {
                                    drawCircle(
                                        color = Color.Black.copy(alpha = 0.09f * press),
                                        radius = r,
                                        center = centerPoint,
                                    )
                                }
                            }
                        }
                    }
                    .border(1.dp, chrome.controlBorder, CircleShape),
            )
        }
        WheelGlyph(
            icon = IpodClickWheelIcons.Menu,
            width = WheelMenuBox.first,
            height = WheelMenuBox.second,
            tint = chrome.icon,
            alpha = 1f - 0.35f * menuPress,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
        )
        WheelGlyph(
            icon = IpodClickWheelIcons.Rewind,
            width = WheelSkipBox.first,
            height = WheelSkipBox.second,
            tint = chrome.icon,
            alpha = 1f - 0.35f * prevPress,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp),
        )
        WheelGlyph(
            icon = IpodClickWheelIcons.FastForward,
            width = WheelSkipBox.first,
            height = WheelSkipBox.second,
            tint = chrome.icon,
            alpha = 1f - 0.35f * nextPress,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
        )
        WheelGlyph(
            icon = IpodClickWheelIcons.PlayPause,
            width = WheelPlayPauseBox.first,
            height = WheelPlayPauseBox.second,
            tint = chrome.icon,
            alpha = 1f - 0.35f * playPress,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        )
        WheelA11y(
            contentDescription = "菜单",
            onClick = onMenuClick,
            onLongClick = onMenuLongClick,
            longClickLabel = "返回首页",
            modifier = Modifier.align(Alignment.TopCenter).width(69.dp).height(41.dp),
        )
        WheelA11y(
            contentDescription = "上一曲",
            onClick = onPreviousClick,
            modifier = Modifier.align(Alignment.CenterStart).width(49.dp).height(40.dp),
        )
        WheelA11y(
            contentDescription = "下一曲",
            onClick = onNextClick,
            modifier = Modifier.align(Alignment.CenterEnd).width(49.dp).height(40.dp),
        )
        WheelA11y(
            contentDescription = playPauseLabel,
            onClick = onPlayPauseClick,
            modifier = Modifier.align(Alignment.BottomCenter).width(51.dp).height(39.dp),
        )
        WheelA11y(
            contentDescription = "选择",
            onClick = onSelectClick,
            onLongClick = onSelectLongClick,
            longClickLabel = "长按选择",
            modifier = Modifier.align(Alignment.Center).size(selectSize),
        )
    }
}

/** Tactile press feedback transition duration (ms) for wheel & center buttons. */
private const val WHEEL_PRESS_ANIMATION_MS = 90

@Composable
private fun WheelGlyph(
    icon: ImageVector,
    width: Dp,
    height: Dp,
    tint: Color,
    alpha: Float = 1f,
    modifier: Modifier = Modifier,
) {
    Image(
        imageVector = icon,
        contentDescription = null,
        colorFilter = ColorFilter.tint(tint),
        contentScale = ContentScale.Fit,
        alignment = Alignment.Center,
        alpha = alpha,
        modifier = modifier.size(width, height),
    )
}

@Composable
private fun WheelA11y(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
) {
    Box(
        modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Button
            onClick(label = contentDescription) {
                onClick()
                true
            }
            if (onLongClick != null) {
                onLongClick(label = longClickLabel) {
                    onLongClick()
                    true
                }
            }
        },
    )
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.readUntilUp(
    pointerId: PointerId,
    onChange: (PointerInputChange) -> Unit,
) {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Main)
        val change = event.changes.firstOrNull { it.id == pointerId } ?: continue
        onChange(change)
        if (!change.pressed) return
    }
}
