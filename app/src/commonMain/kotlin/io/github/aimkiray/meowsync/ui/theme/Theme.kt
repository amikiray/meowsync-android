package io.github.aimkiray.meowsync.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.themepack.ThemePack
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelColors
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelColorScheme
import io.github.aimkiray.meowsync.ui.pixel.PixelDarkColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelLightColors
import io.github.aimkiray.meowsync.ui.pixel.PixelTabIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelTheme
import kotlinx.coroutines.CancellationException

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

/** ThemePackStore 的 CompositionLocal 面——null = 无包能力（iOS 默认态），theme_id 包值自动退化为 pixel */
val LocalThemePackSource = staticCompositionLocalOf<ThemePackStore?> { null }

/**
 * §13.3 `theme_mode` 三态：`system`（默认）/ `dark` / `light`。
 * 取值域由 SettingsRepository.THEME_MODES 约束，未知值回落 system。
 *
 * W0：`PixelTheme` 提供 `LocalPixelColors`/`LocalPixelEffects`（CRT 扫描线
 * 默认开、reduced-motion 随系统），M3 壳继续兜未换皮控件。
 *
 * themepack-A §5.4：`themeId` = `pixel` | `pack:<packId>`（独立维度，与
 * theme_mode 三态正交）。包激活时明暗轴 = 包自带 `isDark`（theme_mode
 * 休眠——值留着，切回 pixel 即恢复）；色板/decor 经内层
 * CompositionLocalProvider 覆写 `LocalPixelColors`/`LocalPixelDecor`
 * （`PixelTheme` 签名零改动，D6）。`LocalThemePackSource` 未装配
 * （iOS/预览壳）或 `load` 空/抛 → 恒 pixel（读侧防御自愈，§5.3）。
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
    themeId: String = "pixel",            // THEME_ID_PIXEL | "pack:<id>"
    scanlinesEnabled: Boolean = true,
    ditherEnabled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val source = LocalThemePackSource.current
    val packId = themeId.removePrefix(SettingsRepository.THEME_ID_PACK_PREFIX)
        .takeIf { themeId != SettingsRepository.THEME_ID_PIXEL }
    // id 变化沿重载；source==null（iOS/未装配）→ 恒 null → pixel（D6 零接线降级）
    val pack by produceState<ThemePack?>(null, packId, source) {
        value = packId?.let { id ->
            runCatching { source?.load(id) }.getOrElse {
                if (it is CancellationException) throw it    // 协作取消不吞
                null
            }
        }
    }
    // 包激活时明暗轴 = 包自带 isDark（theme_mode 休眠，值留着——切回 pixel 即恢复）；
    // schemeOverride 非 null 等同强制模式（iOS trait 覆写语义正确）
    val dark = pack?.isDark ?: when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val schemeOverride = pack?.isDark ?: when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> null
    }
    SystemBarAppearanceEffect(dark, schemeOverride)
    val pixelColors = pack?.colors ?: if (dark) PixelDarkColors else PixelLightColors
    // PixelDecor 非 data class（引用判等）——remember(pack) 给 LocalPixelDecor
    // 稳定实例，避免每次组合新值触发 staticCompositionLocal 全树失效。
    // v2 新槽（nav_bg/mini_player_bg/mini_cover/tab_*）+ v3 §2 新槽
    //（lyrics_bg/mini_pendant）+ v4 §1 新槽（player_play/pause/prev/next、
    // seek_thumb、player_cover_default、softChrome=!isDark 亮包软 chrome）
    // 同键覆盖——全部 decor 字段取自同一 pack 快照，remember(pack) 键完备性不变。
    val decor = remember(pack) {
        pack?.let {
            PixelDecor(
                mainBgPath = it.decorPaths["main_bg"],
                playerBgPath = it.decorPaths["player_theme_bg"],
                navBgPath = it.decorPaths["nav_bg"],
                navBgNinePatch = it.decorNinePatch["nav_bg"],
                miniPlayerBgPath = it.decorPaths["mini_player_bg"],
                miniCoverPath = it.decorPaths["mini_cover"],
                lyricsBgPath = it.decorPaths["lyrics_bg"],
                miniPendantPath = it.decorPaths["mini_pendant"],
                playerPlayPath = it.decorPaths["player_play"],
                playerPausePath = it.decorPaths["player_pause"],
                playerPrevPath = it.decorPaths["player_prev"],
                playerNextPath = it.decorPaths["player_next"],
                seekThumbPath = it.decorPaths["seek_thumb"],
                playerCoverDefaultPath = it.decorPaths["player_cover_default"],
                softChrome = !it.isDark,
                tabIcons = buildMap {
                    tabPairOf(it.decorPaths, PixelDecor.SLOT_TAB_LIBRARY)?.let { p ->
                        put(PixelDecor.SLOT_TAB_LIBRARY, p)
                    }
                    tabPairOf(it.decorPaths, PixelDecor.SLOT_TAB_ARCHIVE)?.let { p ->
                        put(PixelDecor.SLOT_TAB_ARCHIVE, p)
                    }
                },
            )
        } ?: PixelDecor.None
    }
    val m3 = remember(pixelColors, dark) { pixelM3Colors(pixelColors, dark) }
    PixelTheme(
        darkTheme = dark,
        scanlinesEnabled = scanlinesEnabled,
        ditherEnabled = ditherEnabled,
    ) {
        // 包激活时内层覆写两 Local（PixelTheme 签名零改动的关键）；pixel 态下
        // pixelColors/decor 恰为 PixelTheme 自供值与 LocalPixelDecor 默认值，
        // provides 幂等零变——两 Local 恒挂、不随 pack 分支翻转，content 在组合
        // 树锚点稳定（换肤不丢 rememberNavController/rememberSaveable）
        CompositionLocalProvider(
            LocalPixelColors provides pixelColors,
            LocalPixelDecor provides decor,
        ) {
            MaterialTheme(
                colorScheme = m3,
                typography = MeowTypography,
                content = content,
            )
        }
    }
}

/**
 * 双键齐才成对——manifest 缺 `<slot>_normal`/`<slot>_selected` 任一键即整槽
 * 回落（themepack-decor-v2 §3.4 成对门控第二道闸：Parser 侧已单态不发，
 * 此处兜手工改 manifest/半删 decor 文件）。`internal` 供 commonTest 直测。
 */
internal fun tabPairOf(paths: Map<String, String>, slot: String): PixelTabIcons? =
    paths["${slot}_normal"]?.let { n ->
        paths["${slot}_selected"]?.let { s -> PixelTabIcons(n, s) }
    }
