package io.github.aimkiray.meowsync.ui.theme

import androidx.compose.ui.graphics.Color
import io.github.aimkiray.meowsync.ui.pixel.PixelDarkColors
import io.github.aimkiray.meowsync.ui.pixel.PixelLightColors

/**
 * §13.3 主题色板——荧光绿 accent（呼应 Web 端绿色霓虹风，res/colors.xml
 * `meow_green` 同源）。
 *
 * W0 起**权威调色板在 `ui/pixel/PixelColors.kt`**（DESIGN.md §2 的 10 语义
 * 槽+状态色）；下列旧 `*Color` 常量保留为兼容别名（值=像素 token），
 * `Theme.kt` 的 M3 colorScheme 已直接取像素板。
 */
val MeowGreen = PixelDarkColors.pxPrimary
val MeowGreenDim = PixelDarkColors.pxPrimaryDim

// ── 暗色方案（= PixelDarkColors 槽位映射）──
val DarkPrimary = PixelDarkColors.pxPrimary
val DarkOnPrimary = PixelDarkColors.pxOnPrimary
val DarkPrimaryContainer = PixelDarkColors.pxPrimaryDim
val DarkOnPrimaryContainer = PixelDarkColors.pxText
val DarkSecondary = PixelDarkColors.pxInfo
val DarkOnSecondary = PixelDarkColors.pxBg
val DarkTertiary = PixelDarkColors.pxWarn
val DarkOnTertiary = PixelDarkColors.pxBg
val DarkBackground = PixelDarkColors.pxBg
val DarkOnBackground = PixelDarkColors.pxText
val DarkSurface = PixelDarkColors.pxSurface
val DarkOnSurface = PixelDarkColors.pxText
val DarkSurfaceVariant = PixelDarkColors.pxSurfaceHi
val DarkOnSurfaceVariant = PixelDarkColors.pxTextDim
val DarkOutline = PixelDarkColors.pxBorder
val DarkError = PixelDarkColors.pxError
val DarkOnError = PixelDarkColors.pxBg

// ── 亮色方案（= PixelLightColors 槽位映射）──
val LightPrimary = PixelLightColors.pxPrimary
val LightOnPrimary = PixelLightColors.pxOnPrimary
val LightPrimaryContainer = PixelLightColors.pxSurfaceHi
val LightOnPrimaryContainer = PixelLightColors.pxText
val LightSecondary = PixelLightColors.pxInfo
val LightOnSecondary = PixelLightColors.pxSurface
val LightTertiary = PixelLightColors.pxWarn
val LightOnTertiary = PixelLightColors.pxSurface
val LightBackground = PixelLightColors.pxBg
val LightOnBackground = PixelLightColors.pxText
val LightSurface = PixelLightColors.pxSurface
val LightOnSurface = PixelLightColors.pxText
val LightSurfaceVariant = PixelLightColors.pxSurfaceHi
val LightOnSurfaceVariant = PixelLightColors.pxTextDim
val LightOutline = PixelLightColors.pxBorder
val LightError = PixelLightColors.pxError
val LightOnError = PixelLightColors.pxSurface
