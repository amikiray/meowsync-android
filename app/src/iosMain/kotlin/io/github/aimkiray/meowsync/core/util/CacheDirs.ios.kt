package io.github.aimkiray.meowsync.core.util

import coil3.PlatformContext
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.IOException
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

/**
 * iOS actual：`NSCachesDirectory` 内容清空——删子项不删目录本体；
 * 任一子项删除失败抛 `IOException`（对齐 `CacheDirs.android.kt` 契约，避免上层误报“已清理”）。
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformClearAppCacheDir(context: PlatformContext) {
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
        val path = "$dir/$child"
        if (!fm.removeItemAtPath(path, null)) failed = true
    }
    if (failed) throw IOException("failed to clear some cache entries")
}
