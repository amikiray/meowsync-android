package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

internal val IpodProgressLabelWidth = 40.dp

/** Upstream scrubber labels use narrower 30px columns (TrackProgress uses 40px). */
internal val IpodProgressScrubLabelWidth = 30.dp
internal val IpodProgressBarHeight = 16.dp
internal val IpodProgressBarSpacing = 8.dp

/** Upstream `transition: width 0.1s` on the glossy fill — the diamond rides it. */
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
 * Upstream TrackProgress/Scrubber row: elapsed label / flexible glossy bar /
 * remaining label. Exact upstream visual states:
 * - normal: glossy blue fill, no thumb (TrackProgress, 40px labels);
 * - scrubbing: fill transparent, ONLY the blue diamond bead marks the position
 *   (Scrubber, 30px labels — upstream `Progress $isTransparent` + `Diamond`).
 * The diamond is the upstream scrubber.svg spec: rounded square rotated 45°,
 * radial `#2DD7FF → #18A0EA` at brightness(0.85), height = bar height, centered
 * horizontally on the position so half overflows the fill end (`right: -8px`).
 * The fill width animates on the upstream 100 ms CSS transition; touch drags
 * bypass the animation so the bead tracks the finger 1:1.
 */
@Composable
fun IpodProgressRow(
    elapsed: String,
    remaining: String,
    fraction: Float,
    modifier: Modifier = Modifier,
    scrubbing: Boolean = false,
    labelWidth: Dp = if (scrubbing) IpodProgressScrubLabelWidth else IpodProgressLabelWidth,
    animateFraction: Boolean = true,
    dragCallbacks: IpodBarDragCallbacks? = null,
) {
    val lcd = LocalIpodColors.current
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
                color = lcd.text,
                style = IpodTypography.caption,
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
                    .background(lcd.progressTrack.copy(alpha = 0.35f))
                    .border(1.dp, lcd.textSecondary.copy(alpha = 0.18f), RectangleShape),
            )
            // Upstream: the blue gloss fill still occupies its width in scrub mode
            // (the diamond rides its end) but renders fully transparent.
            if (!scrubbing) {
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
            }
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
            if (scrubbing) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // scrubber.svg intrinsic geometry: a 13-unit rounded rect inside
                    // a 19-unit viewport rendered at bar height — the unrotated
                    // square side is therefore height × 13/19, not the full height.
                    val diamond = IpodProgressBarHeight * 13f / 19f
                    val x = maxWidth * shownFraction - diamond / 2
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = x)
                            .size(diamond)
                            .rotate(45f)
                            .clip(RoundedCornerShape(percent = 23))
                            .background(
                                Brush.radialGradient(
                                    // brightness(0.85) pre-multiplied onto the
                                    // upstream #2DD7FF → #18A0EA radial ramp.
                                    0f to Color(0xFF26B7D9),
                                    1f to Color(0xFF1488C7),
                                ),
                            ),
                    )
                }
            }
        }
        Box(Modifier.width(labelWidth)) {
            Text(
                text = remaining,
                color = lcd.text,
                style = IpodTypography.caption,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.End,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}
