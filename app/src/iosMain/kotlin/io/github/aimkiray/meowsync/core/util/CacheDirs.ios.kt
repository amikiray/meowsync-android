package io.github.aimkiray.meowsync.core.util

import coil3.PlatformContext
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.IOException
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURLCache
import platform.Foundation.NSUserDomainMask

/**
 * iOS system/daemon-managed subdirectories inside `Library/Caches` that must not be blindly
 * deleted during in-app cache clearing (e.g. UIKit `Snapshots`, `com.apple.nsurlsessiond` active
 * background download staging, and other `com.apple.*` OS caches).
 */
internal fun shouldSkipIosCacheEntry(name: String): Boolean =
    name == "Snapshots" || name.startsWith("com.apple.")

/**
 * iOS actual：`NSCachesDirectory` 应用缓存清空——先清理共享 `NSURLCache`，再删应用自有子项
 * （跳过 `Snapshots` 与 `com.apple.*` 系统/后台下载目录，避免误伤进行中的后台下载或因系统占用
 * 误报失败）；若应用自有子项删除失败且仍存在，抛 `IOException` 对齐 `CacheDirs.android.kt`。
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformClearAppCacheDir(context: PlatformContext) {
    NSURLCache.sharedURLCache.removeAllCachedResponses()
    val fm = NSFileManager.defaultManager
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
        if (shouldSkipIosCacheEntry(name)) continue
        val path = "$dir/$name"
        if (!fm.removeItemAtPath(path, null) && fm.fileExistsAtPath(path)) {
            failed = true
        }
    }
    if (failed) throw IOException("failed to clear some cache entries")
}
