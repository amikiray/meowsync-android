package io.github.aimkiray.meowsync.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * W0 换肤：M3 `Typography` 各档映射到 `ui/pixel/PixelTypography` 字级
 * （DESIGN.md §3.2）。未换皮控件的字体兜底——保证 Material 组件在迁移期
 * 也走像素双字族；`letterSpacing = 0`（像素体不加字距）。
 */
val MeowTypography: Typography
    @Composable get() = Typography(
        displayLarge = PixelTypography.display,
        displayMedium = PixelTypography.display,
        displaySmall = PixelTypography.title,
        headlineLarge = PixelTypography.title,
        headlineMedium = PixelTypography.title,
        headlineSmall = PixelTypography.titleSm,
        titleLarge = PixelTypography.title,
        titleMedium = PixelTypography.title,
        titleSmall = PixelTypography.titleSm,
        bodyLarge = PixelTypography.body,
        bodyMedium = PixelTypography.body,
        bodySmall = PixelTypography.bodySm,
        labelLarge = PixelTypography.body,
        labelMedium = PixelTypography.caption,
        labelSmall = PixelTypography.caption,
    )
