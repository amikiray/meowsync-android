package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val IpodFrameMaxWidth = 450.dp

internal fun isIpodCompact(width: Dp, height: Dp): Boolean =
    width < 400.dp || height < 520.dp

/**
 * Presentation-only shell wrapper. Disabled = full-size passthrough (no cap,
 * padding, bezel, or wheel). Enabled = centered ≤450.dp column: LCD sibling
 * above the click wheel.
 */
@Composable
fun IpodDeviceFrame(
    enabled: Boolean,
    showWheel: Boolean,
    deviceColor: String,
    wheel: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(Modifier.fillMaxSize()) { content() }
        return
    }
    val chrome = ipodDeviceChrome(deviceColor)
    val lcd = LocalIpodColors.current
    Box(
        Modifier
            .fillMaxSize()
            .background(chrome.bodyBrush),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = IpodFrameMaxWidth)
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(lcd.background),
            ) {
                content()
            }
            if (showWheel) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    wheel()
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
