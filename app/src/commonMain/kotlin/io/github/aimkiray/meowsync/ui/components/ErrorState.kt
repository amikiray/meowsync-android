package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * §13.3/§6.20 错误态：`PixelIcons.SquareAlert`（`pxError`）+ 消息 +
 * 可选重试 `PixelButton(Outline)`（retryable=false 时不给）。
 */
@Composable
fun ErrorState(
    message: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(PixelIcons.SquareAlert),
            contentDescription = null,
            tint = io.github.aimkiray.meowsync.ui.pixel.chromeColor(PixelColors.pxError),
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(16.dp))
        PixelText(
            text = message,
            style = PixelTypography.body,
            color = PixelColors.pxTextDim,
            textAlign = TextAlign.Center,
        )
        if (onRetry != null) {
            Spacer(Modifier.height(20.dp))
            PixelButton(
                label = "重试",
                onClick = onRetry,
                size = PixelButtonSize.Medium,
                variant = PixelButtonVariant.Outline,
            )
        }
    }
}
