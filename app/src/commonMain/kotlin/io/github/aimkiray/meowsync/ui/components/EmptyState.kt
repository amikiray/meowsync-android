package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState

/**
 * §13.3/§6.20 空态：图标 + 主文案 + 可选副文案 + 可选 action 钮——转发
 * `PixelEmptyState`（48dp 像素图标 `pxBorder` + `title` 主文 + `bodySm` 副文
 * + Outline actionLabel 钮，F-07）。
 * 调用方仍传 M3 图标矢量，槽位透明兼容。
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    PixelEmptyState(
        icon = icon,
        title = title,
        supporting = subtitle,
        actionLabel = actionLabel,
        onAction = onAction,
        modifier = modifier.fillMaxSize(),
    )
}
