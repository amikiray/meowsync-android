package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

/** Reference wheel in tvillarete/ipod-classic-js is 220 CSS px. */
internal const val WHEEL_GLYPH_REF_DP = 220f

/** Mouse / stylus / unknown. Touch uses [WHEEL_TOUCH_STEP_DEG]. */
internal const val WHEEL_POINTER_STEP_DEG = 15f

/** Android finger. Matches tannerv TOUCH_ANGLE_OFFSET_THRESHOLD. */
internal const val WHEEL_TOUCH_STEP_DEG = 23f

/** Up-click slop. A stepped gesture never clicks. */
internal const val WHEEL_CLICK_SLOP_PX = 15f

/** MENU long-press. Does not also fire the tap. Center long-press is a no-op. */
internal const val WHEEL_MENU_LONG_PRESS_MS = 400

internal enum class WheelRegion {
    None,
    Menu,
    Previous,
    Next,
    PlayPause,
    Center,
}

/** Signed angle change wrapped into (-π, π]. */
internal fun wheelAngleDelta(prevRad: Float, nextRad: Float): Float {
    var delta = nextRad - prevRad
    val pi = PI.toFloat()
    val twoPi = pi * 2f
    while (delta > pi) delta -= twoPi
    while (delta <= -pi) delta += twoPi
    return delta
}

internal fun wheelStepRadians(degrees: Float): Float = degrees * (PI.toFloat() / 180f)

/**
 * Adds [deltaRad] to [accRad]. One tick of ±1 when |acc| reaches [stepRad];
 * the new accumulator keeps the remainder. [stepRad] ≤ 0 never ticks.
 */
internal fun wheelRotateTicks(accRad: Float, deltaRad: Float, stepRad: Float): Pair<Float, Int> {
    if (stepRad <= 0f) return (accRad + deltaRad) to 0
    val acc = accRad + deltaRad
    return when {
        acc >= stepRad -> (acc - stepRad) to 1
        acc <= -stepRad -> (acc + stepRad) to -1
        else -> acc to 0
    }
}

/**
 * Inner disc → [WheelRegion.Center]. Outside the rim → [WheelRegion.None].
 * Otherwise 90° sectors: top menu, right next, bottom play-pause, left previous.
 * The ring is innerR ≤ r ≤ outerR.
 */
internal fun wheelPointerRegion(dx: Float, dy: Float, outerR: Float, innerR: Float): WheelRegion {
    if (outerR <= 0f) return WheelRegion.None
    val r = hypot(dx, dy)
    if (r > outerR) return WheelRegion.None
    if (r < innerR) return WheelRegion.Center
    val angle = atan2(dy, dx)
    val q = (PI / 4.0).toFloat()
    return when {
        angle >= -q && angle < q -> WheelRegion.Next
        angle >= q && angle < 3f * q -> WheelRegion.PlayPause
        angle >= -3f * q && angle < -q -> WheelRegion.Menu
        else -> WheelRegion.Previous
    }
}

/**
 * tannerv click wheel: one circular surface, center disc at [Alignment.Center],
 * SVG glyphs scaled from a 220 dp reference. One pointer owns the ring —
 * a rotate step suppresses the up-click. Play-pause always draws the
 * triangle and both pause bars.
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
    onRotate: (Int) -> Unit = {},
) {
    if (diameter <= 0.dp) return
    val chrome = ipodDeviceChrome(deviceColor)
    val playPauseLabel = if (playing) "暂停" else "播放"
    val selectSize = selectDiameter.coerceAtLeast(0.dp)
    val selectRatio = if (diameter > 0.dp) selectDiameter / diameter else 0f
    val scale = diameter.value / WHEEL_GLYPH_REF_DP
    val inset = 12.dp * scale
    val menuClick = rememberUpdatedState(onMenuClick)
    val menuLong = rememberUpdatedState(onMenuLongClick)
    val selectClick = rememberUpdatedState(onSelectClick)
    val playClick = rememberUpdatedState(onPlayPauseClick)
    val previousClick = rememberUpdatedState(onPreviousClick)
    val nextClick = rememberUpdatedState(onNextClick)
    val rotate = rememberUpdatedState(onRotate)
    val hit = 48.dp
    val side = ((diameter - maxOf(selectSize, hit)) / 2).coerceAtLeast(hit)
    Box(
        modifier
            .size(diameter)
            .clip(CircleShape)
            .background(chrome.wheel)
            .border(1.dp, chrome.controlBorder, CircleShape)
            .pointerInput(selectRatio) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    val stepRad = wheelStepRadians(
                        if (down.type == PointerType.Touch) {
                            WHEEL_TOUCH_STEP_DEG
                        } else {
                            WHEEL_POINTER_STEP_DEG
                        },
                    )
                    val origin = down.position
                    var latest = origin
                    var acc = 0f
                    var stepped = false
                    var longFired = false
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val outerR = minOf(size.width, size.height) / 2f
                    val innerR = outerR * selectRatio.coerceAtLeast(0f)
                    fun regionOf(pos: Offset): WheelRegion = wheelPointerRegion(
                        pos.x - center.x,
                        pos.y - center.y,
                        outerR,
                        innerR,
                    )
                    var lastAngle: Float? = ringAngle(origin, center, outerR, innerR)
                    val downRegion = regionOf(origin)

                    fun track(change: PointerInputChange) {
                        latest = change.position
                        if (!change.pressed) {
                            if (stepped) change.consume()
                            return
                        }
                        val angle = ringAngle(change.position, center, outerR, innerR)
                        val prev = lastAngle
                        lastAngle = angle
                        if (prev == null || angle == null) return
                        acc = drainWheelTicks(acc, wheelAngleDelta(prev, angle), stepRad) { tick ->
                            stepped = true
                            rotate.value(tick)
                        }
                        if (stepped) change.consume()
                    }

                    val released = withTimeoutOrNull(WHEEL_MENU_LONG_PRESS_MS.toLong()) {
                        readUntilUp(pointerId, ::track)
                        true
                    } == true
                    if (!released) {
                        val offset = (latest - origin).getDistance()
                        if (
                            !stepped &&
                            offset < WHEEL_CLICK_SLOP_PX &&
                            downRegion == WheelRegion.Menu
                        ) {
                            longFired = true
                            menuLong.value()
                        }
                        readUntilUp(pointerId, ::track)
                    }
                    val offset = (latest - origin).getDistance()
                    if (!stepped && !longFired && offset < WHEEL_CLICK_SLOP_PX) {
                        val region = regionOf(latest).let { hitRegion ->
                            if (hitRegion == WheelRegion.None) downRegion else hitRegion
                        }
                        when (region) {
                            WheelRegion.Menu -> menuClick.value()
                            WheelRegion.Previous -> previousClick.value()
                            WheelRegion.Next -> nextClick.value()
                            WheelRegion.PlayPause -> playClick.value()
                            WheelRegion.Center -> selectClick.value()
                            WheelRegion.None -> Unit
                        }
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
                    .clip(CircleShape)
                    .background(chrome.control)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0f to insetShadow,
                                    0.55f to insetShadow.copy(alpha = 0.28f),
                                    1f to Color.Transparent,
                                ),
                            ),
                        )
                    }
                    .border(1.dp, chrome.controlBorder, CircleShape),
            )
        }
        WheelGlyph(
            icon = IpodClickWheelIcons.Menu,
            width = WheelMenuBox.first * scale,
            height = WheelMenuBox.second * scale,
            tint = chrome.icon,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = inset),
        )
        WheelGlyph(
            icon = IpodClickWheelIcons.Rewind,
            width = WheelSkipBox.first * scale,
            height = WheelSkipBox.second * scale,
            tint = chrome.icon,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = inset),
        )
        WheelGlyph(
            icon = IpodClickWheelIcons.FastForward,
            width = WheelSkipBox.first * scale,
            height = WheelSkipBox.second * scale,
            tint = chrome.icon,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = inset),
        )
        WheelGlyph(
            icon = IpodClickWheelIcons.PlayPause,
            width = WheelPlayPauseBox.first * scale,
            height = WheelPlayPauseBox.second * scale,
            tint = chrome.icon,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = inset),
        )
        WheelA11y(
            contentDescription = "菜单",
            onClick = onMenuClick,
            onLongClick = onMenuLongClick,
            longClickLabel = "返回首页",
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(hit),
        )
        WheelA11y(
            contentDescription = "上一曲",
            onClick = onPreviousClick,
            modifier = Modifier.align(Alignment.CenterStart).width(side).height(hit),
        )
        WheelA11y(
            contentDescription = "下一曲",
            onClick = onNextClick,
            modifier = Modifier.align(Alignment.CenterEnd).width(side).height(hit),
        )
        WheelA11y(
            contentDescription = playPauseLabel,
            onClick = onPlayPauseClick,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(hit),
        )
        WheelA11y(
            contentDescription = "选择",
            onClick = onSelectClick,
            modifier = Modifier.align(Alignment.Center).size(maxOf(selectSize, hit)),
        )
    }
}

@Composable
private fun WheelGlyph(
    icon: ImageVector,
    width: Dp,
    height: Dp,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Image(
        imageVector = icon,
        contentDescription = null,
        colorFilter = ColorFilter.tint(tint),
        contentScale = ContentScale.Fit,
        alignment = Alignment.Center,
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

private fun ringAngle(pos: Offset, center: Offset, outerR: Float, innerR: Float): Float? {
    val dx = pos.x - center.x
    val dy = pos.y - center.y
    val r = hypot(dx, dy)
    if (r < innerR || r > outerR) return null
    return atan2(dy, dx)
}

private fun drainWheelTicks(
    accRad: Float,
    deltaRad: Float,
    stepRad: Float,
    onTick: (Int) -> Unit,
): Float {
    var acc = accRad
    var delta = deltaRad
    var guard = 0
    while (guard++ < 48) {
        val (next, tick) = wheelRotateTicks(acc, delta, stepRad)
        delta = 0f
        acc = next
        if (tick == 0) return acc
        onTick(tick)
    }
    return acc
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
