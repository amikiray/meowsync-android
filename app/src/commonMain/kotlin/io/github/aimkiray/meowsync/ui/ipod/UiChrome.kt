package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Serialized as `pixel` / `ipod` in SettingsRepository; converted at the theme boundary. */
enum class UiChrome { Pixel, Ipod }

val LocalUiChrome = staticCompositionLocalOf { UiChrome.Pixel }

/** `silver` | `black` — body only; LCD brightness is theme_mode. */
val LocalDeviceColor = staticCompositionLocalOf { "silver" }

@Composable
internal fun isIpodChrome(): Boolean = LocalUiChrome.current == UiChrome.Ipod
