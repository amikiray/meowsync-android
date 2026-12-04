package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Serialized as `pixel` / `ipod` in SettingsRepository; converted at the theme boundary. */
enum class UiChrome { Pixel, Ipod }

val LocalUiChrome = staticCompositionLocalOf { UiChrome.Pixel }

/** `silver` | `black` — body only; LCD brightness is theme_mode. */
val LocalDeviceColor = staticCompositionLocalOf { "silver" }

@Composable
internal fun isIpodChrome(): Boolean = LocalUiChrome.current == UiChrome.Ipod

internal val IpodStatusBarHeight = 20.dp
internal val IpodMenuRowHeight = 26.67.dp
internal val IpodMediaRowHeight = 48.dp

/** tannerv LeftPanel `box-shadow: 0 0 24px black` onto the preview. */
internal val IpodSplitPreviewShadowWidth = 24.dp

/** Square Ken Burns cover: `height: 100%; right: 0` (overflows under the menu). */
internal fun kenBurnsSquareSide(paneHeight: Dp): Dp = paneHeight

/** How far the square cover extends under a 50% menu pane. */
internal fun kenBurnsUnderMenu(paneWidth: Dp, paneHeight: Dp): Dp =
    (paneHeight - paneWidth).coerceAtLeast(0.dp)

/** LCD list-row floor. Menu rows are intrinsic; this is the measured 26.67 CSS px ordinary-row reference. */
internal val IpodLcdRowMinHeight = IpodMenuRowHeight

/** Frame every route when persisted chrome is iPod, including onboarding/login. */
internal fun ipodFrameEnabled(chrome: UiChrome): Boolean = chrome == UiChrome.Ipod

/**
 * Resolved persisted chrome is the [LocalUiChrome] value on every destination.
 * Auth never overrides it to Pixel.
 */
internal fun uiChromeForRoute(persisted: UiChrome, route: String?): UiChrome {
    route // destination does not change chrome
    return persisted
}

/**
 * Startup gate: do not compose AppScaffold from a provisional Pixel default.
 * [chromeResolved] is true once the persisted `ui_chrome` flow has emitted.
 */
internal fun startupReady(destination: Any?, chromeResolved: Boolean): Boolean =
    destination != null && chromeResolved

/** First-frame startup surface. Failure is independent of chrome resolution. */
internal enum class StartupSurface { Loading, Failure, Scaffold }

/**
 * Gate [StartupSurface.Scaffold] (AppScaffold) only.
 * A known [failure] sentinel must surface immediately even if chrome has not emitted.
 */
internal fun startupSurface(
    destination: Any?,
    chromeResolved: Boolean,
    failure: Any,
): StartupSurface = when {
    destination === failure -> StartupSurface.Failure
    !startupReady(destination, chromeResolved) -> StartupSurface.Loading
    else -> StartupSurface.Scaffold
}

/**
 * Auth form compact vs the LCD/content slot, not the window.
 * LCD 260 and Pixel fold cover 428 are compact; Pixel MIX Flip 720 is not.
 */
internal fun authFormCompact(slotHeight: Dp): Boolean = slotHeight < 500.dp

/** iPod frame already consumed system bars; Pixel auth still pads them. */
internal fun authFormAppliesStatusBarsPadding(ipodChrome: Boolean): Boolean = !ipodChrome

/**
 * iPod LCD sits in a fixed-height top bezel (<= 252 dp) above the click wheel;
 * subtracting window-level IME insets inside that slot collapses auth forms to 0 dp.
 * Pixel full-screen auth still applies `.imePadding()` so fields scroll above the keyboard.
 */
internal fun authFormAppliesImePadding(ipodChrome: Boolean): Boolean = !ipodChrome

/** Extra-tight vertical pad so 登录 / 连接并保存 fit the 260 dp LCD. */
internal fun authFormVerticalPadding(ipodChrome: Boolean, compact: Boolean): Dp =
    if (ipodChrome && compact) 8.dp else 16.dp

/** Auth hero lock/title: LCD body text, Pixel brand primary. */
internal fun authHeroColor(ipodChrome: Boolean, text: Color, primary: Color): Color =
    if (ipodChrome) text else primary
