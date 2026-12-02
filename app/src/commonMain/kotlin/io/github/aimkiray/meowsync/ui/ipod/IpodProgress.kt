package io.github.aimkiray.meowsync.ui.ipod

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal val IpodProgressLabelWidth = 40.dp
internal val IpodProgressBarHeight = 16.dp
internal val IpodProgressBarSpacing = 8.dp

internal fun ipodProgressFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

/**
 * Upstream TrackProgress geometry: 40px elapsed / flexible glossy bar / 40px remaining.
 * The normal bar has no persistent thumb; the diamond exists only while scrubbing.
 */
@Composable
fun IpodProgressRow(
    elapsed: String,
    remaining: String,
    fraction: Float,
    modifier: Modifier = Modifier,
    scrubbing: Boolean = false,
) {
    val lcd = LocalIpodColors.current
    Row(
        modifier.fillMaxWidth().height(IpodProgressBarHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = elapsed,
            color = lcd.text,
            style = IpodTypography.caption,
            maxLines = 1,
            textAlign = TextAlign.Start,
            modifier = Modifier.width(IpodProgressLabelWidth),
        )
        Box(
            Modifier
                .weight(1f)
                .padding(horizontal = IpodProgressBarSpacing)
                .height(IpodProgressBarHeight),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(lcd.progressTrack.copy(alpha = 0.35f))
                    .border(1.dp, lcd.textSecondary.copy(alpha = 0.18f), RectangleShape),
            )
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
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
            if (scrubbing) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val x = (maxWidth - 10.dp) * fraction.coerceIn(0f, 1f)
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = x)
                            .size(10.dp)
                            .rotate(45f)
                            .clip(RectangleShape)
                            .background(Color(0xFFE8E8E8))
                            .border(1.dp, Color(0xFF777777), RectangleShape),
                    )
                }
            }
        }
        Text(
            text = remaining,
            color = lcd.text,
            style = IpodTypography.caption,
            maxLines = 1,
            textAlign = TextAlign.End,
            modifier = Modifier.width(IpodProgressLabelWidth),
        )
    }
}
