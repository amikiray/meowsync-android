package io.github.aimkiray.meowsync.core.util

import coil3.PlatformContext

/**
 * Android actual：`context.cacheDir` 内容清空——与原 `SettingsViewModel.clearCaches`
 * 内联代码逐字同一调用链（`PlatformContext` 在 Android 即 `Context` typealias）。
 */
internal actual fun platformClearAppCacheDir(context: PlatformContext) {
    context.cacheDir?.listFiles()?.forEach { it.deleteRecursively() }
}
