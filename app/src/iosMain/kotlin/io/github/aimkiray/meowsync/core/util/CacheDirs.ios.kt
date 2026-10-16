package io.github.aimkiray.meowsync.core.util

import coil3.PlatformContext
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

/**
 * iOS actual：`NSCachesDirectory` 内容清空——删子项不删目录本体；
 * 单项删除失败静默（对齐 android `File.deleteRecursively` 的不抛口径，
 * 调用侧 `runCatching` 成败判据不变）。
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
    for (child in children) {
        val path = "$dir/$child"
        fm.removeItemAtPath(path, null)
    }
}
