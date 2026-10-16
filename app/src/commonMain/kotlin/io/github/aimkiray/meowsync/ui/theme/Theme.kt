package io.github.aimkiray.meowsync.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import io.github.aimkiray.meowsync.ui.pixel.PixelColorScheme
import io.github.aimkiray.meowsync.ui.pixel.PixelDarkColors
import io.github.aimkiray.meowsync.ui.pixel.PixelLightColors
import io.github.aimkiray.meowsync.ui.pixel.PixelTheme

/**
 * 系统栏（状态栏/导航栏）图标明暗跟随解析后主题，actual 分台：
 * - Android：`WindowCompat.getInsetsController` 覆写 `isAppearanceLight*`
 *   （`schemeOverride` 形参收下不用——WindowCompat 全权处理，色板无需覆写）；
 * - iOS：经 `IosStatusBarAppearance` 桥校写 `darkTheme`+`schemeOverride`——
 *   Swift 容器 `preferredStatusBarStyle` 读前者答字色、`preferredColorScheme`/
 *   `overrideUserInterfaceStyle` 随后者覆写 trait（F-08 双通道同源，T6b 已
 *   实装；common 无 `LocalView` 等价物）。
 *
 * @param dark 解析后暗色（含 system 跟随）。
 * @param schemeOverride 应用强制色板：theme_mode=dark/light → true/false，
 * system → null（iOS 只在强制模式覆写 trait，否则 `isSystemInDarkTheme()`
 * 读覆写值而非系统值致 system 跟随自锁）。
 */
@Composable
internal expect fun SystemBarAppearanceEffect(dark: Boolean, schemeOverride: Boolean?)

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
 * 偏离系统时（如系统浅色+应用深色）图标深浅与底色失配。[SystemBarAppearanceEffect]
 * 按解析后的 `dark` 覆写状态栏/导航栏图标亮度；`uiMode` 在 configChanges
 * 中不重建 Activity，`isSystemInDarkTheme()` 驱动的重组会让本副作用持续
 * 跟随系统。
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
    val schemeOverride = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> null
    }
    SystemBarAppearanceEffect(dark, schemeOverride)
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
