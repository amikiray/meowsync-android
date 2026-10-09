package app.meowsync.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import app.meowsync.ui.pixel.PixelColorScheme
import app.meowsync.ui.pixel.PixelDarkColors
import app.meowsync.ui.pixel.PixelLightColors
import app.meowsync.ui.pixel.PixelTheme

/**
 * W0 换肤：M3 `colorScheme` 同步映射像素色板（兜底未换皮控件不跑版）。
 * 权威调色板见 `ui/pixel/PixelColors.kt`（DESIGN.md §2）。
 */
private fun pixelM3Colors(p: PixelColorScheme, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = p.pxPrimary,
        onPrimary = p.pxOnPrimary,
        primaryContainer = p.pxPrimaryDim,
        onPrimaryContainer = p.pxText,
        secondary = p.pxInfo,
        onSecondary = p.pxBg,
        secondaryContainer = p.pxSurfaceHi,
        onSecondaryContainer = p.pxText,
        tertiary = p.pxWarn,
        onTertiary = p.pxBg,
        background = p.pxBg,
        onBackground = p.pxText,
        surface = p.pxSurface,
        onSurface = p.pxText,
        surfaceVariant = p.pxSurfaceHi,
        onSurfaceVariant = p.pxTextDim,
        surfaceTint = p.pxPrimary,
        surfaceDim = p.pxBg,
        surfaceBright = p.pxSurfaceHi,
        surfaceContainerLowest = p.pxBg,
        surfaceContainerLow = p.pxSurface,
        surfaceContainer = p.pxSurface,
        surfaceContainerHigh = p.pxSurfaceHi,
        surfaceContainerHighest = p.pxSurfaceHi,
        inverseSurface = p.pxText,
        inverseOnSurface = p.pxBg,
        inversePrimary = p.pxPrimaryDim,
        outline = p.pxBorder,
        outlineVariant = p.pxPrimaryDim,
        error = p.pxError,
        onError = p.pxBg,
        errorContainer = p.pxError,
        onErrorContainer = p.pxBg,
        scrim = p.pxScrim,
    )
} else {
    lightColorScheme(
        primary = p.pxPrimary,
        onPrimary = p.pxOnPrimary,
        primaryContainer = p.pxSurfaceHi,
        onPrimaryContainer = p.pxText,
        secondary = p.pxInfo,
        onSecondary = p.pxSurface,
        secondaryContainer = p.pxSurfaceHi,
        onSecondaryContainer = p.pxText,
        tertiary = p.pxWarn,
        onTertiary = p.pxSurface,
        background = p.pxBg,
        onBackground = p.pxText,
        surface = p.pxSurface,
        onSurface = p.pxText,
        surfaceVariant = p.pxSurfaceHi,
        onSurfaceVariant = p.pxTextDim,
        surfaceTint = p.pxPrimary,
        surfaceDim = p.pxSurfaceHi,
        surfaceBright = p.pxSurface,
        surfaceContainerLowest = p.pxSurface,
        surfaceContainerLow = p.pxSurface,
        surfaceContainer = p.pxSurface,
        surfaceContainerHigh = p.pxSurfaceHi,
        surfaceContainerHighest = p.pxSurfaceHi,
        inverseSurface = p.pxText,
        inverseOnSurface = p.pxBg,
        inversePrimary = p.pxPrimaryDim,
        outline = p.pxBorder,
        outlineVariant = p.pxPrimaryDim,
        error = p.pxError,
        onError = p.pxSurface,
        errorContainer = p.pxError,
        onErrorContainer = p.pxSurface,
        scrim = p.pxScrim,
    )
}

/**
 * §13.3 `theme_mode` 三态：`system`（默认）/ `dark` / `light`。
 * 取值域由 SettingsRepository.THEME_MODES 约束，未知值回落 system。
 *
 * W0：`PixelTheme` 提供 `LocalPixelColors`/`LocalPixelEffects`（CRT 扫描线
 * 默认开、reduced-motion 随系统），M3 壳继续兜未换皮控件。
 *
 * 系统栏图标对比度：MainActivity 的裸 `enableEdgeToEdge()`（SystemBarStyle.auto）
 * 只在 onCreate 按系统 uiMode 打一次 isAppearance 标——in-app `theme_mode`
 * 偏离系统时（如系统浅色+应用深色）图标深浅与底色失配。此处按解析后的
 * `dark` 覆写状态栏/导航栏图标亮度；`uiMode` 在 configChanges 中不重建
 * Activity，`isSystemInDarkTheme()` 驱动的重组会让本副作用持续跟随系统。
 */
@Composable
fun MeowSyncTheme(
    themeMode: String = "system",
    scanlinesEnabled: Boolean = true,
    ditherEnabled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val pixelColors = if (dark) PixelDarkColors else PixelLightColors
    PixelTheme(
        darkTheme = dark,
        scanlinesEnabled = scanlinesEnabled,
        ditherEnabled = ditherEnabled,
    ) {
        MaterialTheme(
            colorScheme = pixelM3Colors(pixelColors, dark),
            typography = MeowTypography,
            content = content,
        )
    }
}
