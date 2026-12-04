package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome

/**
 * DESIGN.md §2 调色板——10 语义槽 + 状态色。
 *
 * 使用 `PixelColors.pxXxx`（@Composable getter 读 [LocalPixelColors]）；
 * 主题内由 `PixelTheme` 按暗/亮提供 [PixelDarkColors]/[PixelLightColors]。
 */
@Immutable
class PixelColorScheme(
    /** 屏幕底色 */
    val pxBg: Color,
    /** 面板/卡片底 */
    val pxSurface: Color,
    /** 抬升块：chip 底、条带、sheet 底 */
    val pxSurfaceHi: Color,
    /** 品牌荧光绿 */
    val pxPrimary: Color,
    /** 主色弱化：禁用描边、次要强调 */
    val pxPrimaryDim: Color,
    /** 压在 pxPrimary 上的文字/图标 */
    val pxOnPrimary: Color,
    /** 正文主文字 */
    val pxText: Color,
    /** 次要文字 */
    val pxTextDim: Color,
    /** 默认描边/切角线 */
    val pxBorder: Color,
    /** 亮描边：悬浮面板、选中框上边光 */
    val pxBorderHi: Color,
    val pxError: Color,
    /** 警告/VIP/无损等黄标签 */
    val pxWarn: Color,
    /** 下载中/进行中 */
    val pxInfo: Color,
    /** 遮罩/对话框底色 */
    val pxScrim: Color,
    /** 硬投影色 */
    val pxShadow: Color,
)

/** DESIGN.md §2.1 暗色主调色板（默认） */
val PixelDarkColors = PixelColorScheme(
    pxBg = Color(0xFF0B0F0B),
    pxSurface = Color(0xFF111511),
    pxSurfaceHi = Color(0xFF1C241C),
    pxPrimary = Color(0xFF7CFC4E),
    pxPrimaryDim = Color(0xFF3E8F2A),
    pxOnPrimary = Color(0xFF06240A),
    pxText = Color(0xFFE2E8DD),
    pxTextDim = Color(0xFFB9C6B2),
    pxBorder = Color(0xFF4C5A48),
    pxBorderHi = Color(0xFF7A8F74),
    pxError = Color(0xFFFF5D5D),
    pxWarn = Color(0xFFFFC93B),
    pxInfo = Color(0xFF4ECDC4),
    pxScrim = Color(0x9E000000),
    pxShadow = Color(0xFF000000),
)

/** DESIGN.md §2.2 亮色次调色板 */
val PixelLightColors = PixelColorScheme(
    pxBg = Color(0xFFEDF2E4),
    pxSurface = Color(0xFFF7FAF0),
    pxSurfaceHi = Color(0xFFE1E9D3),
    pxPrimary = Color(0xFF2E7D18),
    pxPrimaryDim = Color(0xFF6E9C58),
    pxOnPrimary = Color(0xFFF4FCEB),
    pxText = Color(0xFF1A2415),
    pxTextDim = Color(0xFF4C5A48),
    pxBorder = Color(0xFF8FA184),
    pxBorderHi = Color(0xFF5C6E54),
    pxError = Color(0xFFB3261E),
    pxWarn = Color(0xFF8F6A00),
    pxInfo = Color(0xFF00696B),
    pxScrim = Color(0x9E000000),
    pxShadow = Color(0x4D1A2415),
)

val LocalPixelColors = staticCompositionLocalOf { PixelDarkColors }

/** 组件内取色入口：`PixelColors.pxPrimary`。值跟随 [LocalPixelColors]。 */
object PixelColors {
    val pxBg: Color @Composable get() = LocalPixelColors.current.pxBg
    val pxSurface: Color @Composable get() = LocalPixelColors.current.pxSurface
    val pxSurfaceHi: Color @Composable get() = LocalPixelColors.current.pxSurfaceHi
    val pxPrimary: Color @Composable get() = LocalPixelColors.current.pxPrimary
    val pxPrimaryDim: Color @Composable get() = LocalPixelColors.current.pxPrimaryDim
    val pxOnPrimary: Color @Composable get() = LocalPixelColors.current.pxOnPrimary
    val pxText: Color @Composable get() = LocalPixelColors.current.pxText
    val pxTextDim: Color @Composable get() = LocalPixelColors.current.pxTextDim
    val pxBorder: Color @Composable get() = LocalPixelColors.current.pxBorder
    val pxBorderHi: Color @Composable get() = LocalPixelColors.current.pxBorderHi
    val pxError: Color @Composable get() = LocalPixelColors.current.pxError
    val pxWarn: Color @Composable get() = LocalPixelColors.current.pxWarn
    val pxInfo: Color @Composable get() = LocalPixelColors.current.pxInfo
    val pxScrim: Color @Composable get() = LocalPixelColors.current.pxScrim
    val pxShadow: Color @Composable get() = LocalPixelColors.current.pxShadow
}

/** Map a Pixel token to the LCD equivalent when iPod chrome is on. Unknown colors pass through. */
@Composable
internal fun chromeColor(pixel: Color): Color {
    if (!isIpodChrome()) return pixel
    val lcd = LocalIpodColors.current
    val p = LocalPixelColors.current
    return when (pixel) {
        p.pxText -> lcd.text
        p.pxTextDim -> lcd.textSecondary
        p.pxPrimary -> lcd.selectedBottom
        p.pxPrimaryDim -> lcd.selectedTop
        p.pxOnPrimary -> lcd.selectedForeground
        p.pxError -> lcd.error
        p.pxBg -> lcd.background
        p.pxSurface, p.pxSurfaceHi -> lcd.surface
        p.pxBorder, p.pxBorderHi -> lcd.divider
        p.pxInfo -> lcd.selectedBottom
        p.pxWarn -> lcd.text
        p.pxScrim -> Color.Black.copy(alpha = 0.45f)
        p.pxShadow -> Color.Transparent
        else -> pixel
    }
}
