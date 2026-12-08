package io.github.aimkiray.meowsync.core.util

import coil3.PlatformContext
import java.io.IOException

/**
 * Android actual：`context.cacheDir` 内容清空——按 `CacheDirs.kt` 契约，
 * 任一条目删除失败且仍存在时抛 IOException 供调用方感知。
 */
internal actual fun platformClearAppCacheDir(context: PlatformContext) {
    context.cacheDir?.listFiles()?.forEach { entry ->
        if (!entry.deleteRecursively() && entry.exists()) {
            throw IOException("Failed to delete cache entry: ${entry.name}")
        }
    }
}
