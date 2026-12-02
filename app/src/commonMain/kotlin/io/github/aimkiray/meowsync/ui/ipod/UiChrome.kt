package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

/** Serialized as `pixel` / `ipod` in SettingsRepository; converted at the theme boundary. */
enum class UiChrome { Pixel, Ipod }

val LocalUiChrome = staticCompositionLocalOf { UiChrome.Pixel }

/** `silver` | `black` — body only; LCD brightness is theme_mode. */
val LocalDeviceColor = staticCompositionLocalOf { "silver" }

@Composable
internal fun isIpodChrome(): Boolean = LocalUiChrome.current == UiChrome.Ipod

/** LCD actionable row minimum (最近播放 / Downloads / IpodListItem). */
internal val IpodLcdRowMinHeight = 48.dp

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
