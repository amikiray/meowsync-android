package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons

/**
 * Discrete 5-region click wheel. Rotate is a v1 no-op; long-press seek is
 * omitted (seekTo is one-shot). Long-press on MENU does not also fire tap.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IpodClickWheel(
    deviceColor: String,
    playing: Boolean,
    onMenuClick: () -> Unit,
    onMenuLongClick: () -> Unit,
    onSelectClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onNextClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chrome = ipodDeviceChrome(deviceColor)
    val playPauseLabel = if (playing) "暂停" else "播放"
    Box(
        modifier.size(192.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(184.dp)) {
            val radius = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(color = chrome.wheel, radius = radius, center = center)
            drawCircle(
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.28f),
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.18f),
                    ),
                ),
                radius = radius,
                center = center,
            )
            drawCircle(
                color = chrome.accent.copy(alpha = 0.35f),
                radius = radius,
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
            val inner = radius * 0.38f
            drawCircle(brush = chrome.innerButtonBrush, radius = inner, center = center)
            drawCircle(
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.35f),
                        Color.Transparent,
                    ),
                ),
                radius = inner,
                center = center.copy(y = center.y - inner * 0.15f),
            )
            drawCircle(
                color = chrome.accent.copy(alpha = 0.4f),
                radius = inner,
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
        WheelHit(
            modifier = Modifier.align(Alignment.TopCenter),
            onClick = onMenuClick,
            onLongClick = onMenuLongClick,
            longClickLabel = "返回首页",
            contentDescription = "菜单",
        ) {
            IpodText(
                text = "MENU",
                style = IpodTypography.caption,
                color = chrome.accent,
            )
        }
        WheelHit(
            modifier = Modifier.align(Alignment.CenterStart),
            onClick = onPreviousClick,
            contentDescription = "上一曲",
        ) {
            Icon(
                imageVector = PixelIcons.SkipPrevious,
                contentDescription = null,
                tint = chrome.icon,
                modifier = Modifier.size(22.dp),
            )
        }
        WheelHit(
            modifier = Modifier.align(Alignment.CenterEnd),
            onClick = onNextClick,
            contentDescription = "下一曲",
        ) {
            Icon(
                imageVector = PixelIcons.SkipNext,
                contentDescription = null,
                tint = chrome.icon,
                modifier = Modifier.size(22.dp),
            )
        }
        WheelHit(
            modifier = Modifier.align(Alignment.BottomCenter),
            onClick = onPlayPauseClick,
            contentDescription = playPauseLabel,
        ) {
            Icon(
                imageVector = if (playing) PixelIcons.Pause else PixelIcons.Play,
                contentDescription = null,
                tint = chrome.icon,
                modifier = Modifier.size(22.dp),
            )
        }
        WheelHit(
            modifier = Modifier
                .align(Alignment.Center)
                .size(64.dp),
            onClick = onSelectClick,
            contentDescription = "选择",
            hitSize = 64.dp,
        ) {}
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
    hitSize: androidx.compose.ui.unit.Dp = 48.dp,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .size(hitSize)
            .clip(CircleShape)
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
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
