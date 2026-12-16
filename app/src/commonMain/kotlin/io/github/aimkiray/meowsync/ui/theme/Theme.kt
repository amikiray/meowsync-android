package io.github.aimkiray.meowsync.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.themepack.ThemePack
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.ui.ipod.IpodColors
import io.github.aimkiray.meowsync.ui.ipod.IpodDarkColors
import io.github.aimkiray.meowsync.ui.ipod.IpodLightColors
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalDeviceColor
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalUiChrome
import io.github.aimkiray.meowsync.ui.ipod.UiChrome
import io.github.aimkiray.meowsync.ui.ipod.ipodDeviceChrome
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

/** ThemePackStore 的 CompositionLocal 面——null = 无包能力（未装配/预览壳），theme_id 包值自动退化为 pixel */
val LocalThemePackSource = staticCompositionLocalOf<ThemePackStore?> { null }

/**
 * Mutable override slot so [IpodDeviceFrame] can coordinate system-bar icon darkness
 * (e.g., light icons over black landscape letterbox bars) through [MeowSyncTheme]'s single
 * [SystemBarAppearanceEffect] without clobbering or leaking across unframed/disposed transitions.
 */
internal val LocalSystemBarDarkOverride = compositionLocalOf<MutableState<Boolean?>?> { null }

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
 * （预览壳/降级屏）或 `load` 空/抛 → 恒 pixel（读侧防御自愈，§5.3）。
 *
 * 系统栏图标对比度：MainActivity 的裸 `enableEdgeToEdge()`（SystemBarStyle.auto）
 * 只在 onCreate 按系统 uiMode 打一次 isAppearance 标——in-app `theme_mode`
 * 偏离系统时（如系统浅色+应用深色）图标深浅与底色失配。[SystemBarAppearanceEffect]
 * 按解析后的 `dark` 覆写状态栏/导航栏图标亮度；`uiMode` 在 configChanges
 * 中不重建 Activity，`isSystemInDarkTheme()` 驱动的重组会让本副作用持续
 * 跟随系统。
 */
internal fun normalizeIpodDeviceColor(deviceColor: String): String =
    if (deviceColor in SettingsRepository.DEVICE_COLORS) {
        deviceColor
    } else {
        SettingsRepository.DEFAULT_DEVICE_COLOR
    }

@Composable
fun MeowSyncTheme(
    themeMode: String = "system",
    themeId: String = "pixel",            // THEME_ID_PIXEL | "pack:<id>"
    uiChrome: String = SettingsRepository.DEFAULT_UI_CHROME,
    deviceColor: String = SettingsRepository.DEFAULT_DEVICE_COLOR,
    scanlinesEnabled: Boolean = true,
    ditherEnabled: Boolean = false,
    /** False while chrome is unresolved or ipod — skip pack I/O, do not rewrite theme_id. */
    applyPack: Boolean = uiChrome != SettingsRepository.UI_CHROME_IPOD,
    content: @Composable () -> Unit,
) {
    val chrome = if (uiChrome == SettingsRepository.UI_CHROME_IPOD) {
        UiChrome.Ipod
    } else {
        UiChrome.Pixel
    }
    val source = LocalThemePackSource.current
    val packId = if (themeId.startsWith(SettingsRepository.THEME_ID_PACK_PREFIX)) {
        themeId.removePrefix(SettingsRepository.THEME_ID_PACK_PREFIX).takeIf { it.isNotEmpty() }
    } else {
        null
    }
    // ipod：包休眠——不 load、不按缺失回写 theme_id。applyPack=false 同样跳过。
    val pack by produceState<ThemePack?>(null, packId, source, applyPack) {
        value = if (!applyPack) {
            null
        } else {
            packId?.let { id ->
                runCatching { source?.load(id) }.getOrElse {
                    if (it is CancellationException) throw it    // 协作取消不吞
                    null
                }
            }
        }
    }
    val lcdDark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    // 包激活时明暗轴 = 包自带 isDark（theme_mode 休眠，值留着——切回 pixel 即恢复）；
    // ipod 下 LCD 明暗始终跟 theme_mode，即使 pack:<id> 仍选中。
    // schemeOverride 非 null 等同强制模式（iOS trait 覆写语义正确）
    val dark = if (chrome == UiChrome.Ipod) {
        lcdDark
    } else {
        pack?.isDark ?: lcdDark
    }
    val schemeOverride = if (chrome == UiChrome.Ipod) {
        when (themeMode) {
            "dark" -> true
            "light" -> false
            else -> null
        }
    } else {
        pack?.isDark ?: when (themeMode) {
            "dark" -> true
            "light" -> false
            else -> null
        }
    }
    val normalizedDeviceColor = normalizeIpodDeviceColor(deviceColor)
    val systemBarDark = if (chrome == UiChrome.Ipod) {
        ipodDeviceChrome(normalizedDeviceColor).isDarkChassis
    } else {
        dark
    }
    val systemBarDarkOverride = remember { mutableStateOf<Boolean?>(null) }
    SystemBarAppearanceHost(systemBarDarkOverride, systemBarDark, schemeOverride)
    val ipodColors = if (lcdDark) IpodDarkColors else IpodLightColors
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
    val m3 = remember(pixelColors, dark, chrome, ipodColors) {
        if (chrome == UiChrome.Ipod) ipodM3Colors(ipodColors, dark) else pixelM3Colors(pixelColors, dark)
    }
    val ipodOn = chrome == UiChrome.Ipod
    PixelTheme(
        darkTheme = dark,
        scanlinesEnabled = scanlinesEnabled && !ipodOn,
        ditherEnabled = ditherEnabled && !ipodOn,
    ) {
        // 包激活时内层覆写两 Local（PixelTheme 签名零改动的关键）；pixel 态下
        // pixelColors/decor 恰为 PixelTheme 自供值与 LocalPixelDecor 默认值，
        // provides 幂等零变——两 Local 恒挂、不随 pack 分支翻转，content 在组合
        // 树锚点稳定（换肤不丢 rememberNavController/rememberSaveable）
        CompositionLocalProvider(
            LocalPixelColors provides pixelColors,
            LocalPixelDecor provides if (ipodOn) PixelDecor.None else decor,
            LocalUiChrome provides chrome,
            LocalIpodColors provides ipodColors,
            LocalDeviceColor provides normalizedDeviceColor,
            LocalSystemBarDarkOverride provides systemBarDarkOverride,
            LocalContentColor provides if (ipodOn) ipodColors.text else pixelColors.pxText,
        ) {
            val ipodTypography = remember { ipodMaterialTypography() }
            MaterialTheme(
                colorScheme = m3,
                typography = if (ipodOn) ipodTypography else MeowTypography,
                content = content,
            )
        }
    }
}

@Composable
private fun SystemBarAppearanceHost(
    overrideState: State<Boolean?>,
    fallbackDark: Boolean,
    schemeOverride: Boolean?,
) {
    // Isolate state read in a leaf composable so IpodDeviceFrame letterbox transitions
    // do not recompose the root MeowSyncTheme / MaterialTheme subtree.
    SystemBarAppearanceEffect(overrideState.value ?: fallbackDark, schemeOverride)
}

private fun ipodM3Colors(c: IpodColors, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = c.selectedBottom,
        onPrimary = c.selectedForeground,
        background = c.background,
        onBackground = c.text,
        surface = c.surface,
        onSurface = c.text,
        onSurfaceVariant = c.textSecondary,
        outline = c.divider,
        error = c.error,
        onError = c.selectedForeground,
        surfaceContainer = c.surface,
        surfaceContainerHigh = c.surface,
        surfaceContainerHighest = c.surface,
    )
} else {
    lightColorScheme(
        primary = c.selectedBottom,
        onPrimary = c.selectedForeground,
        background = c.background,
        onBackground = c.text,
        surface = c.surface,
        onSurface = c.text,
        onSurfaceVariant = c.textSecondary,
        outline = c.divider,
        error = c.error,
        onError = c.selectedForeground,
        surfaceContainer = c.surface,
        surfaceContainerHigh = c.surface,
        surfaceContainerHighest = c.surface,
    )
}

private fun ipodMaterialTypography(): Typography {
    val body = IpodTypography.body
    val title = IpodTypography.title
    val caption = IpodTypography.caption
    return Typography(
        displayLarge = title,
        displayMedium = title,
        displaySmall = title,
        headlineLarge = title,
        headlineMedium = title,
        headlineSmall = title,
        titleLarge = title,
        titleMedium = title,
        titleSmall = caption,
        bodyLarge = body,
        bodyMedium = body,
        bodySmall = caption,
        labelLarge = body,
        labelMedium = caption,
        labelSmall = caption,
    )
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
