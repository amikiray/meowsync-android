package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

internal val IpodProgressLabelWidth = 40.dp
internal val IpodProgressBarHeight = 16.dp
internal val IpodProgressBarSpacing = 8.dp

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
 * Touch-drag contract for one progress bar. Fractions are exact bar-relative
 * (0..1). [onEnd] reports commit=true for a normal release, false for cancel.
 */
class IpodBarDragCallbacks(
    val onDown: (Float) -> Unit,
    val onDrag: (Float) -> Unit,
    val onEnd: (commit: Boolean) -> Unit,
)

/**
 * TrackProgress/Scrubber row: elapsed label / flexible glossy bar / remaining
 * label. Both states are thumb/diamond-free (product deviation from tannerv):
 * glossy blue fill + track + gloss overlay, keeping uniform 40 dp label
 * columns so timestamps never jump width or clip into the bar. Active
 * [scrubbing] morphs in place with a crisp 1.5 dp accent border, a 2 dp
 * leading-edge highlight hairline strictly inside the bar bounds, and bold
 * accent-tinted timestamps. The fill width animates on the upstream 100 ms CSS
 * transition; touch drags bypass the animation so the fill tracks the finger 1:1.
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
    val labelStyle = if (scrubbing) {
        IpodTypography.caption.copy(
            fontWeight = FontWeight.Bold,
            fontFeatureSettings = "tnum",
        )
    } else {
        IpodTypography.caption.copy(fontFeatureSettings = "tnum")
    }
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
        Box(Modifier.width(labelWidth)) {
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
        Box(barModifier) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(lcd.progressTrack.copy(alpha = 0.35f)),
            )
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(shownFraction)
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color(0xFF3C94DE),
                                0.45f to Color(0xFF17A1E9),
                                0.55f to Color(0xFF2DD7FF),
                                1f to Color(0xFF18A0EA),
                            ),
                        ),
                    ),
            )
            // gloss-overlay.svg approximation: restrained vertical light/dark glazing.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color(0x38575757),
                                0.48f to Color(0x12FFFFFF),
                                0.55f to Color(0x3B242424),
                                1f to Color(0x00FBFBFB),
                            ),
                        ),
                    ),
            )
            // Crisp border + active-scrub leading-edge hairline kept strictly inside bar bounds.
            Box(
                Modifier
                    .fillMaxSize()
                    .border(
                        width = if (scrubbing) 1.5.dp else 1.dp,
                        color = if (scrubbing) scrubAccent else lcd.textSecondary.copy(alpha = 0.18f),
                        shape = RectangleShape,
                    )
                    .drawWithContent {
                        drawContent()
                        if (scrubbing) {
                            val hairlinePx = minOf(2.dp.toPx(), size.width)
                            if (hairlinePx > 0f) {
                                val maxLeft = (size.width - hairlinePx).coerceAtLeast(0f)
                                val x = (size.width * shownFraction - hairlinePx / 2f).coerceIn(0f, maxLeft)
                                drawRect(
                                    color = scrubAccent,
                                    topLeft = Offset(x, 0f),
                                    size = Size(hairlinePx, size.height),
                                )
                            }
                        }
                    },
            )
        }
        Box(Modifier.width(labelWidth)) {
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
