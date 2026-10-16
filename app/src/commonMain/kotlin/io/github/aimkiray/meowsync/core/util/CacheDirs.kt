package io.github.aimkiray.meowsync.core.util

import coil3.PlatformContext

/**
 * 应用级缓存目录清空（`SettingsViewModel.clearCaches` 的 `cacheDir` 段）——
 * 删目录**内容**不删目录本体；单项失败抛出让调用侧归一「缓存清理失败」。
 * - androidMain：`context.cacheDir.listFiles().forEach(deleteRecursively)`
 *   逐字委托（`PlatformContext` 在 Android 即 `Context` typealias）；
 * - iosMain：`NSCachesDirectory` 同口径清空。
 */
internal expect fun platformClearAppCacheDir(context: PlatformContext)
