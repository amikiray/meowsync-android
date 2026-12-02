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
 * Presentation-only shell wrapper. One [content] call site in both modes so
 * Scaffold/NavHost identity survives Pixel↔iPod and auth↔Home. Disabled =
 * a full-size neutral container (no cap, body paint, padding, bezel, or wheel).
 * Enabled = centered ≤450.dp column that owns body gradient, padding, and bezel;
 * the outer Box is a non-device surround. Compact/roomy only toggles [showWheel].
 */
@Composable
fun IpodDeviceFrame(
    enabled: Boolean,
    showWheel: Boolean,
    deviceColor: String,
    wheel: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val chrome = if (enabled) ipodDeviceChrome(deviceColor) else null
    val lcd = if (enabled) LocalIpodColors.current else null
    Box(
        Modifier
            .fillMaxSize()
            .then(if (enabled) Modifier.background(Color.Black) else Modifier),
        contentAlignment = if (enabled) Alignment.Center else Alignment.TopStart,
    ) {
        Column(
            Modifier
                .then(if (enabled) Modifier.widthIn(max = IpodFrameMaxWidth) else Modifier)
                .fillMaxWidth()
                .fillMaxHeight()
                .then(
                    if (chrome != null) {
                        Modifier
                            .background(chrome.bodyBrush)
                            .padding(horizontal = 18.dp, vertical = 14.dp)
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(
                        if (lcd != null) {
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black)
                                .padding(7.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(lcd.background)
                        } else {
                            Modifier
                        },
                    ),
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
