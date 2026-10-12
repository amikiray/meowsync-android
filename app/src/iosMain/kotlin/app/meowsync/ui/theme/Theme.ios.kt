package app.meowsync.ui.theme

import androidx.compose.runtime.Composable

/**
 * iOS actual：no-op。statusBarStyle 由宿主 `UIViewController.preferredStatusBarStyle`
 * / `Info.plist` 管，ComposeUIViewController 包壳在 T6b 落地时按 `dark` 接线；
 * common 侧无 `LocalView` 等价物。
 */
@Composable
internal actual fun SystemBarAppearanceEffect(dark: Boolean) = Unit
