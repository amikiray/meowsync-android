package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 像素菜单行项——`DropdownMenu` 壳内的定高行：44dp 行高钉死 + 12dp
 * 横 padding + `body` 字垂直居中。
 *
 * 取代 M3 `DropdownMenuItem`：M3 项按文本行高膨胀，Skiko（iOS）与 Android
 * 对 fusion_pixel_12 的字体度量不同 → 同代码 iOS 项实测 ~49pt / Android
 * ~44-47dp。定高后两端行高一致，度量差不再外溢。
 *
 * disabled 走 `enabled`（不可点）+ 调用方压 `color=pxTextDim`（M3 对自定义
 * text 槽本就不自动置灰，视觉口径不变）。
 */
@Composable
fun PixelMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = PixelColors.pxText,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PixelText(
            text = text,
            style = PixelTypography.body,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
