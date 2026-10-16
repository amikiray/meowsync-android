@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.themepack

import io.github.aimkiray.meowsync.core.data.documentDirectoryPath
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

/**
 * iOS actual（§5.2 平台缝 / §8.2 v1 导入降级）：
 * `themes` 落 `NSDocumentDirectory/themes`（context 忽略），暂存落
 * `NSCachesDirectory/themepack-scratch`（系统可回收）。
 * v1 导入入口不渲染——[themePackImportSupported]=false；store/parser 本体
 * KMP 干净（okio 双端日用），开导入 = picker actual + DI + 开关，不改契约。
 */
internal actual fun themePacksRoot(context: Any?): Path =
    "${documentDirectoryPath()}/themes".toPath()

internal actual fun themePacksScratch(context: Any?): Path =
    "${cachesDirectoryPath()}/themepack-scratch".toPath()

internal actual val themePackImportSupported: Boolean = false

/** okio `FileSystem.openZip`（okio zlibMain 声明）——native 侧同型委托 */
internal actual fun openZipFileSystem(fs: FileSystem, zipPath: Path): FileSystem =
    fs.openZip(zipPath)

/** `NSCachesDirectory` 路径串——与 `documentDirectoryPath`（core/data）同款 NSFileManager 口径 */
private fun cachesDirectoryPath(): String {
    val dir = NSFileManager.defaultManager.URLForDirectory(
        directory = NSCachesDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = false,
        error = null,
    )
    return requireNotNull(dir?.path) { "NSCachesDirectory 不可解析" }
}
