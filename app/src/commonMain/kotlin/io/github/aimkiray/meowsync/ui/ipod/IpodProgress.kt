package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToLong
import kotlin.math.sqrt

internal val IpodProgressLabelWidth = 40.dp
internal val IpodProgressBarHeight = 16.dp
internal val IpodProgressBarSpacing = 8.dp

/**
 * Tabular monospace timestamp style for [IpodProgressRow] elapsed/remaining labels.
 * Uses [IpodTypography.duration] (`FontFamily.Monospace` + `"tnum"`) at `11.sp` so
 * `0..9` and `:` share identical advance widths across OEM ROMs (including ZUI where
 * `FontFamily.Default` ignores `"tnum"`) while fitting up to `−59:59` inside [IpodProgressLabelWidth].
 */
internal fun ipodProgressLabelStyle(scrubbing: Boolean): TextStyle =
    IpodTypography.duration.copy(
        fontSize = 11.sp,
        lineHeight = 13.2.sp,
        fontWeight = if (scrubbing) FontWeight.SemiBold else FontWeight.Normal,
    )

/** WCAG AA scrub accent for Light (`selectedBottom` #347AB5) and Dark (`selectedTop` #3CB8FF) LCDs. */
internal fun ipodScrubAccentColor(lcd: IpodColors): Color =
    if (lcd.background.luminance() < 0.5f) lcd.selectedTop else lcd.selectedBottom

/** Upstream `transition: width 0.1s` on the glossy fill. */
internal const val IPOD_PROGRESS_FILL_ANIMATION_MS = 100

internal fun ipodProgressFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

/** Horizontal bar tap/drag mapping: clamped x fraction of the exact bar width. */
internal fun ipodBarFraction(xPx: Float, widthPx: Int): Float =
    if (widthPx <= 0) 0f else (xPx / widthPx).coerceIn(0f, 1f)

/** Drag fraction to absolute track position: linear in the bar width, clamped. */
internal fun ipodBarDragPositionMs(fraction: Float, durationMs: Long): Long =
    if (durationMs <= 0L) {
        0L
    } else {
        (fraction.coerceIn(0f, 1f) * durationMs).roundToLong().coerceIn(0L, durationMs)
    }

/**
 * Horizontal center of the rotated Aqua Diamond scrubber clamped strictly inside
 * `[halfExtentPx, barWidthPx - halfExtentPx]` so the diamond never clips at 0% or 100%.
 */
internal fun ipodScrubberDiamondCenterX(
    fraction: Float,
    barWidthPx: Float,
    halfExtentPx: Float,
): Float {
    if (barWidthPx <= 0f) return 0f
    val clampedFrac = fraction.coerceIn(0f, 1f)
    val clampedHalf = halfExtentPx.coerceAtLeast(0f)
    if (barWidthPx <= clampedHalf * 2f) return barWidthPx / 2f
    return (barWidthPx * clampedFrac).coerceIn(clampedHalf, barWidthPx - clampedHalf)
}

internal val IpodAquaTrackReflectionHeight = 6.dp
private val IpodScrubberDiamondSide = 11.dp
private val IpodScrubberDiamondCornerRadius = 2.5.dp

/**
 * Shared faithful `tannerv.com/ipod` Aqua glass bar (`gloss-blue.svg` +
 * `gloss-overlay.svg` + `scrubber.svg` Aqua Diamond + subtle 6 dp floor reflection).
 * Used by both [IpodProgressRow] and [IpodVolumeRow]. The 6 dp reflection paints
 * directly below the bar bounds without changing the 16 dp layout height.
 */
@Composable
internal fun IpodAquaGlossTrack(
    fraction: Float,
    showFill: Boolean,
    showDiamond: Boolean,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val isDarkLcd = lcd.background.luminance() < 0.5f
    // Keep animated/toggled draw inputs in State holders read only inside onDrawWithContent
    // so drawWithCache does not rebuild all gradients/strokes on every playback tick or scrub frame.
    val fractionState = rememberUpdatedState(fraction.coerceIn(0f, 1f))
    val showFillState = rememberUpdatedState(showFill)
    val showDiamondState = rememberUpdatedState(showDiamond)
    val baseColor = lcd.progressTrack.copy(alpha = if (isDarkLcd) 0.35f else 0.25f)
    val borderColor = lcd.textSecondary.copy(alpha = 0.22f)

    Box(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) {
                return@drawWithCache onDrawWithContent { drawContent() }
            }
            val fillBrush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.00f to Color(0xFF3C94DE),
                    0.45f to Color(0xFF17A1E9),
                    0.55f to Color(0xFF18A0EA),
                    1.00f to Color(0xFF2DD7FF),
                ),
                startY = 0f,
                endY = h,
            )
            val glossOverlayBrush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.00f to Color(0x38575757),
                    0.42f to Color(0x14FFFFFF),
                    0.55f to Color(0x00FBFBFB),
                    1.00f to Color(0x3B242424),
                ),
                startY = 0f,
                endY = h,
            )
            val strokePx = 1.dp.toPx()
            val halfStroke = strokePx / 2f
            val borderStroke = Stroke(width = strokePx)
            val borderSize = Size(
                (w - strokePx).coerceAtLeast(0f),
                (h - strokePx).coerceAtLeast(0f),
            )
            val reflH = IpodAquaTrackReflectionHeight.toPx()
            val reflTrackBrush = if (reflH > 0f) {
                Brush.verticalGradient(
                    colors = listOf(
                        lcd.progressTrack.copy(alpha = if (isDarkLcd) 0.14f else 0.11f),
                        Color.Transparent,
                    ),
                    startY = h,
                    endY = h + reflH,
                )
            } else {
                null
            }
            val reflFillBrush = if (reflH > 0f) {
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.00f to Color(0xFF2DD7FF).copy(alpha = 0.22f),
                        0.50f to Color(0xFF18A0EA).copy(alpha = 0.08f),
                        1.00f to Color.Transparent,
                    ),
                    startY = h,
                    endY = h + reflH,
                )
            } else {
                null
            }
            val specStroke = 0.8.dp.toPx()
            val diamondStroke = Stroke(width = specStroke)
            val diamondSide = minOf(IpodScrubberDiamondSide.toPx(), h / sqrt(2f))
            val diamondHalfDiag = diamondSide * sqrt(2f) / 2f
            val cornerPx = minOf(IpodScrubberDiamondCornerRadius.toPx(), diamondSide * 0.25f)
            val diamondSize = Size(diamondSide, diamondSide)
            val diamondCorner = CornerRadius(cornerPx, cornerPx)
            val diamondTopLeftLocal = Offset(-diamondSide / 2f, -diamondSide / 2f)
            val diamondFillBrush = Brush.radialGradient(
                colors = listOf(Color(0xFF2DD7FF), Color(0xFF18A0EA)),
                center = Offset.Zero,
                radius = (diamondSide * 0.72f).coerceAtLeast(1f),
            )
            val specInset = specStroke * 0.8f
            val specSide = (diamondSide - specInset * 2f).coerceAtLeast(0f)
            val specTopLeftLocal = Offset(diamondTopLeftLocal.x + specInset, diamondTopLeftLocal.y + specInset)
            val specCorner = CornerRadius((cornerPx - specInset * 0.5f).coerceAtLeast(0f))
            val diamondSpecBrush = if (specSide > 0f) {
                Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.45f),
                        Color.Transparent,
                    ),
                    start = specTopLeftLocal,
                    end = Offset.Zero,
                )
            } else {
                null
            }
            val glowRadius = (diamondHalfDiag * 1.15f).coerceAtLeast(1f)
            val reflGlowBrush = if (reflH > 0f && diamondHalfDiag > 0f) {
                Brush.radialGradient(
                    colorStops = arrayOf(
                        0.00f to Color(0xFF2DD7FF).copy(alpha = 0.22f),
                        0.55f to Color(0xFF18A0EA).copy(alpha = 0.08f),
                        1.00f to Color.Transparent,
                    ),
                    center = Offset.Zero,
                    radius = glowRadius,
                )
            } else {
                null
            }

            onDrawWithContent {
                drawContent()
                val clampedFraction = fractionState.value
                val drawFill = showFillState.value
                val drawDiamond = showDiamondState.value
                val fillW = if (drawFill) (w * clampedFraction).coerceIn(0f, w) else 0f

                // 1. Track base.
                drawRect(color = baseColor, topLeft = Offset.Zero, size = Size(w, h))

                // 2. Exact `gloss-blue.svg` luminous aqua fill (bottom glow #2DD7FF).
                if (drawFill && fillW > 0f) {
                    drawRect(
                        brush = fillBrush,
                        topLeft = Offset.Zero,
                        size = Size(fillW, h),
                    )
                }

                // 3. Exact `gloss-overlay.svg` glass glaze across the full track.
                drawRect(
                    brush = glossOverlayBrush,
                    topLeft = Offset.Zero,
                    size = Size(w, h),
                )

                // 4. Crisp 1 dp outer glass hairline border.
                drawRect(
                    color = borderColor,
                    topLeft = Offset(halfStroke, halfStroke),
                    size = borderSize,
                    style = borderStroke,
                )

                // 5. Exact `scrubber.svg` gleaming Aqua Diamond (Scrub mode).
                var diamondCenterX = 0f
                if (drawDiamond) {
                    diamondCenterX = ipodScrubberDiamondCenterX(clampedFraction, w, diamondHalfDiag)
                    val cy = h / 2f

                    translate(left = diamondCenterX, top = cy) {
                        rotate(degrees = 45f, pivot = Offset.Zero) {
                            drawRoundRect(
                                brush = diamondFillBrush,
                                topLeft = diamondTopLeftLocal,
                                size = diamondSize,
                                cornerRadius = diamondCorner,
                            )
                            if (diamondSpecBrush != null) {
                                drawRoundRect(
                                    brush = diamondSpecBrush,
                                    topLeft = specTopLeftLocal,
                                    size = Size(specSide, specSide),
                                    cornerRadius = specCorner,
                                    style = diamondStroke,
                                )
                            }
                            drawRoundRect(
                                color = Color(0xFF0F6EB0),
                                topLeft = diamondTopLeftLocal,
                                size = diamondSize,
                                cornerRadius = diamondCorner,
                                style = diamondStroke,
                            )
                        }
                    }
                }

                // 6. Subtle 6 dp glass floor reflection directly beneath the 16 dp bar.
                if (reflH > 0f && reflTrackBrush != null && reflFillBrush != null) {
                    clipRect(left = 0f, top = h, right = w, bottom = h + reflH) {
                        drawRect(
                            brush = reflTrackBrush,
                            topLeft = Offset(0f, h),
                            size = Size(w, reflH),
                        )
                        if (drawFill && fillW > 0f) {
                            drawRect(
                                brush = reflFillBrush,
                                topLeft = Offset(0f, h),
                                size = Size(fillW, reflH),
                            )
                        }
                        if (drawDiamond && reflGlowBrush != null) {
                            translate(left = diamondCenterX, top = h) {
                                drawCircle(
                                    brush = reflGlowBrush,
                                    radius = glowRadius,
                                    center = Offset.Zero,
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

/**
 * Touch-drag contract for one progress bar. Fractions are exact bar-relative
 * (0..1). [onEnd] reports commit=true for a normal release, false for cancel.
 */
class IpodBarDragCallbacks(
    val onDown: (Float) -> Unit,
    val onDrag: (Float) -> Unit,
    val onEnd: (commit: Boolean) -> Unit,
)

/**
 * TrackProgress/Scrubber row: elapsed label / flexible Aqua glass bar / remaining
 * label. Normal playback shows the glossy blue Aqua fill; active [scrubbing] shows
 * the transparent glass track with the gleaming Aqua Diamond scrubber. Uniform
 * 40 dp label columns keep timestamps stationary. The fill/diamond animates on the
 * upstream 100 ms CSS transition; touch drags bypass animation for 1:1 tracking.
 */
@Composable
fun IpodProgressRow(
    elapsed: String,
    remaining: String,
    fraction: Float,
    modifier: Modifier = Modifier,
    scrubbing: Boolean = false,
    labelWidth: Dp = IpodProgressLabelWidth,
    animateFraction: Boolean = true,
    dragCallbacks: IpodBarDragCallbacks? = null,
) {
    val lcd = LocalIpodColors.current
    val scrubAccent = ipodScrubAccentColor(lcd)
    val labelColor = if (scrubbing) scrubAccent else lcd.text
    val labelStyle = ipodProgressLabelStyle(scrubbing)
    val animatedFraction by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(IPOD_PROGRESS_FILL_ANIMATION_MS),
        label = "ipodProgressFill",
    )
    val shownFraction = if (animateFraction) animatedFraction else fraction.coerceIn(0f, 1f)
    Row(
        modifier.fillMaxWidth().height(IpodProgressBarHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Upstream labels are fixed grid columns whose text NEVER clips (CSS has
        // no overflow:hidden here — wide digit combos overflow the column
        // visually). The fixed-width Box is the layout slot; softWrap=false lets
        // the single-line text render past it instead of clipping glyphs.
        Box(Modifier.widthIn(min = labelWidth)) {
            Text(
                text = elapsed,
                color = labelColor,
                style = labelStyle,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Start,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
        val barModifier = Modifier
            .weight(1f)
            .padding(horizontal = IpodProgressBarSpacing)
            .height(IpodProgressBarHeight)
            .then(
                if (dragCallbacks != null) {
                    Modifier.pointerInput(dragCallbacks) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val widthPx = size.width
                            down.consume()
                            dragCallbacks.onDown(ipodBarFraction(down.position.x, widthPx))
                            var commit = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                        ?: break
                                    // Read the up transition BEFORE consuming anything:
                                    // consume() marks the down/up aspect consumed too,
                                    // and liftoff while the finger is still moving makes
                                    // the up event itself report positionChanged() — the
                                    // position branch would consume the release and
                                    // changedToUp() would never fire, starving the loop
                                    // forever with the lane pinned and the wheel dead.
                                    val wentUp = change.changedToUp()
                                    if (change.positionChanged()) {
                                        dragCallbacks.onDrag(ipodBarFraction(change.position.x, widthPx))
                                        change.consume()
                                    }
                                    if (wentUp) {
                                        commit = true
                                        change.consume()
                                        break
                                    }
                                    if (!change.pressed) {
                                        break
                                    }
                                }
                            } finally {
                                dragCallbacks.onEnd(commit)
                            }
                        }
                    }
                } else {
                    Modifier
                },
            )
        IpodAquaGlossTrack(
            fraction = shownFraction,
            showFill = !scrubbing,
            showDiamond = scrubbing,
            modifier = barModifier,
        )
        Box(Modifier.widthIn(min = labelWidth)) {
            Text(
                text = remaining,
                color = labelColor,
                style = labelStyle,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.End,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}
