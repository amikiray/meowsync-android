package io.github.aimkiray.meowsync.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * W0 换肤：M3 `Typography` 各档映射到 `ui/pixel/PixelTypography` 字级
 * （DESIGN.md §3.2）。未换皮控件的字体兜底——保证 Material 组件在迁移期
 * 也走像素双字族；`letterSpacing = 0`（像素体不加字距）。
 */
val MeowTypography: Typography
    @Composable get() {
        val display = PixelTypography.display
        val title = PixelTypography.title
        val titleSm = PixelTypography.titleSm
        val body = PixelTypography.body
        val bodySm = PixelTypography.bodySm
        val caption = PixelTypography.caption
        return remember(display, title, titleSm, body, bodySm, caption) {
            Typography(
                displayLarge = display,
                displayMedium = display,
                displaySmall = title,
                headlineLarge = title,
                headlineMedium = title,
                headlineSmall = titleSm,
                titleLarge = title,
                titleMedium = title,
                titleSmall = titleSm,
                bodyLarge = body,
                bodyMedium = body,
                bodySmall = bodySm,
                labelLarge = body,
                labelMedium = caption,
                labelSmall = caption,
            )
        }
    }
