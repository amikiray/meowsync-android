package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2

/**
 * ClassiPod-style click wheel: circular surface, MENU / prev / select / next /
 * play-pause, plus ring rotate (pointer angle). Long-press seek is omitted.
 * Long-press on MENU does not also fire tap. Play-pause draws the
 * triangle and both pause bars in every playback state.
 */
@OptIn(ExperimentalFoundationApi::class)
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
    val wheelSize = diameter
    val selectSize = selectDiameter.coerceAtLeast(0.dp)
    val hit = 48.dp
    val selectHit = maxOf(selectSize, hit)
    val sideWidth = ((wheelSize - selectHit) / 2).coerceAtLeast(hit)
    val sideHeight = (wheelSize - hit * 2).coerceAtLeast(hit)
    val rotateLatest = rememberUpdatedState(onRotate)
    val selectRatio = if (diameter > 0.dp) {
        (selectDiameter / diameter).coerceIn(0.15f, 0.55f)
    } else {
        0.35f
    }
    Box(
        modifier
            .size(wheelSize)
            .clip(CircleShape)
            .pointerInput(selectRatio) {
                val stepRad = 0.35f
                val twoPi = (2.0 * PI).toFloat()
                var lastAngle: Float? = null
                var acc = 0f
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull() ?: continue
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val dx = change.position.x - center.x
                        val dy = change.position.y - center.y
                        val dist = kotlin.math.sqrt(dx * dx + dy * dy)
                        val outer = minOf(size.width, size.height) / 2f
                        val inner = outer * selectRatio
                        if (dist < inner || dist > outer) {
                            lastAngle = null
                            acc = 0f
                            continue
                        }
                        val angle = atan2(dy, dx)
                        if (change.pressed) {
                            val prev = lastAngle
                            lastAngle = angle
                            if (prev != null) {
                                var delta = angle - prev
                                if (delta > PI) delta -= twoPi
                                if (delta < -PI) delta += twoPi
                                acc += delta
                                if (acc > stepRad) {
                                    acc = 0f
                                    rotateLatest.value(1)
                                    change.consume()
                                } else if (acc < -stepRad) {
                                    acc = 0f
                                    rotateLatest.value(-1)
                                    change.consume()
                                }
                            }
                        } else {
                            lastAngle = null
                            acc = 0f
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(chrome.wheel, CircleShape)
                .padding(12.dp),
        ) {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "MENU",
                    color = chrome.accent,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.clearAndSetSemantics { },
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Canvas(
                        Modifier
                            .size(20.dp, 10.dp)
                            .clearAndSetSemantics { },
                    ) {
                        drawPreviousButton(chrome.icon)
                    }
                    SelectDisc(
                        diameter = selectSize,
                        chrome = chrome,
                    )
                    Canvas(
                        Modifier
                            .size(20.dp, 10.dp)
                            .clearAndSetSemantics { },
                    ) {
                        drawNextButton(chrome.icon)
                    }
                }
                Canvas(
                    Modifier
                        .size(26.dp, 12.dp)
                        .clearAndSetSemantics { },
                ) {
                    drawPlayPauseButton(chrome.icon)
                }
            }
        }
        WheelHit(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(hit),
            onClick = onMenuClick,
            onLongClick = onMenuLongClick,
            longClickLabel = "返回首页",
            contentDescription = "菜单",
        )
        WheelHit(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(sideWidth)
                .height(sideHeight),
            onClick = onPreviousClick,
            contentDescription = "上一曲",
        )
        WheelHit(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(sideWidth)
                .height(sideHeight),
            onClick = onNextClick,
            contentDescription = "下一曲",
        )
        WheelHit(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(hit),
            onClick = onPlayPauseClick,
            contentDescription = playPauseLabel,
        )
        WheelHit(
            modifier = Modifier
                .align(Alignment.Center)
                .size(selectHit),
            onClick = onSelectClick,
            contentDescription = "选择",
        )
    }
}

@Composable
private fun SelectDisc(diameter: Dp, chrome: IpodDeviceChrome) {
    if (diameter <= 0.dp) return
    Box(
        Modifier
            .size(diameter)
            .clip(CircleShape)
            .background(chrome.innerButtonBrush)
            .border(1.dp, chrome.controlBorder, CircleShape),
    ) {
        IpodNoiseOverlay(
            alpha = chrome.noiseAlpha,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WheelHit(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
) {
    Box(
        modifier
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = longClickLabel,
            )
            .semantics {
                this.contentDescription = contentDescription
                this.role = Role.Button
            },
    )
}

/** Reference box 20×10. Path-for-path from ClassiPod PreviousButtonCustomPainter. */
private fun DrawScope.drawPreviousButton(color: Color) {
    val sx = size.width / 20f
    val sy = size.height / 10f
    if (sx <= 0f || sy <= 0f) return
    scale(sx, sy, pivot = Offset.Zero) {
        val right = Path().apply {
            moveTo(10f, 5f)
            lineTo(20f, 10f)
            lineTo(20f, 0f)
            close()
        }
        drawPath(right, color)
        val left = Path().apply {
            moveTo(1f, 5f)
            lineTo(11f, 10f)
            lineTo(11f, 0f)
            close()
        }
        drawPath(left, color)
        drawRect(color, topLeft = Offset(0f, 0f), size = Size(20f * 0.03f, 10f))
    }
}

/** Reference box 20×10. Path-for-path from ClassiPod NextButtonCustomPainter. */
private fun DrawScope.drawNextButton(color: Color) {
    val sx = size.width / 20f
    val sy = size.height / 10f
    if (sx <= 0f || sy <= 0f) return
    scale(sx, sy, pivot = Offset.Zero) {
        val w = 20f
        val left = Path().apply {
            moveTo(w - 10f, 5f)
            lineTo(w - 20f, 10f)
            lineTo(w - 20f, 0f)
            close()
        }
        drawPath(left, color)
        val right = Path().apply {
            moveTo(w, 5f)
            lineTo(w - 10f, 10f)
            lineTo(w - 10f, 0f)
            close()
        }
        drawPath(right, color)
        drawRect(color, topLeft = Offset(w, 0f), size = Size(w * 0.03f, 10f))
    }
}

/**
 * Reference box 26×12. Path-for-path from ClassiPod PlayPauseButtonCustomPainter.
 * Triangle and both pause bars are drawn in every playback state.
 */
private fun DrawScope.drawPlayPauseButton(color: Color) {
    val sx = size.width / 26f
    val sy = size.height / 12f
    if (sx <= 0f || sy <= 0f) return
    scale(sx, sy, pivot = Offset.Zero) {
        val w = 26f
        val h = 12f
        val triangle = Path().apply {
            moveTo(12f, 6f)
            lineTo(0f, 12f)
            lineTo(0f, 0f)
            close()
        }
        drawPath(triangle, color)
        drawRect(
            color,
            topLeft = Offset(w * 0.6923077f, h * 0.08333333f),
            size = Size(w * 0.07692308f, h * 0.8333333f),
        )
        drawRect(
            color,
            topLeft = Offset(w * 0.9230769f, h * 0.08333333f),
            size = Size(w * 0.07692308f, h * 0.8333333f),
        )
    }
}
