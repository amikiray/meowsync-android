package io.github.aimkiray.meowsync.core.util

import coil3.PlatformContext
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.IOException
import platform.Foundation.NSBundle
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURLCache
import platform.Foundation.NSUserDomainMask

/**
 * iOS system/daemon-managed subdirectories inside `Library/Caches` that must not be blindly
 * unlinked during in-app cache clearing: UIKit `Snapshots`, `com.apple.*` (including
 * `com.apple.nsurlsessiond` active background download staging), and the app's live CFNetwork
 * URLCache directory (`<bundleId>`, which is cleared safely via `NSURLCache.removeAllCachedResponses`).
 */
internal fun shouldSkipIosCacheEntry(name: String, bundleId: String? = null): Boolean =
    name == "Snapshots" ||
        name.startsWith("com.apple.") ||
        (!bundleId.isNullOrEmpty() && name == bundleId)

/**
 * iOS actual：`NSCachesDirectory` 应用缓存清空——先经官方 API 清空共享 `NSURLCache`，再删应用自有子项
 * （跳过 `Snapshots`、`com.apple.*` 与 `<bundleId>` 活跃 URLCache 目录，避免误伤进行中的后台下载或
 * 强删在用 SQLite 导致误报失败）；若应用自有子项删除失败且仍存在，抛 `IOException` 对齐 Android。
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformClearAppCacheDir(context: PlatformContext) {
    NSURLCache.sharedURLCache.removeAllCachedResponses()
    val fm = NSFileManager.defaultManager
    val bundleId = NSBundle.mainBundle.bundleIdentifier
    val dir = fm.URLForDirectory(
        directory = NSCachesDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = false,
        error = null,
    )?.path ?: return
    val children = fm.contentsOfDirectoryAtPath(dir, null) ?: return
    var failed = false
    for (child in children) {
        val name = child as? String ?: continue
        if (shouldSkipIosCacheEntry(name, bundleId)) continue
        val path = "$dir/$name"
        if (!fm.removeItemAtPath(path, null) && fm.fileExistsAtPath(path)) {
            failed = true
        }
    }
    if (failed) throw IOException("failed to clear some cache entries")
}
