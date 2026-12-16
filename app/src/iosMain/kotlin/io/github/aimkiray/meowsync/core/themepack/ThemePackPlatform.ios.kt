@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.themepack

import io.github.aimkiray.meowsync.core.data.documentDirectoryPath
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask

/**
 * iOS actual（§5.2 平台缝）：
 * `themes` 落 `NSDocumentDirectory/themes`（context 忽略），暂存落
 * `NSCachesDirectory/themepack-scratch`（系统可回收）。
 * 导入通道已开（picker actual 归 `SettingsPlatform.ios.kt` +
 * `iosDataModule` ThemePackStore 单件），[themePackImportSupported]=true
 * 渲染「主题包」入口——原 §8.2 v1 降级解除。
 */
internal actual fun themePacksRoot(context: Any?): Path {
    val path = "${documentDirectoryPath()}/themes".toPath()
    runCatching {
        FileSystem.SYSTEM.createDirectories(path)
        NSURL.fileURLWithPath(path.toString()).setResourceValue(
            true,
            forKey = NSURLIsExcludedFromBackupKey,
            error = null,
        )
    }
    return path
}

internal actual fun themePacksScratch(context: Any?): Path =
    "${cachesDirectoryPath()}/themepack-scratch".toPath()

internal actual val themePackImportSupported: Boolean = true

/** okio `FileSystem.openZip`（okio zlibMain 声明）——native 侧同型委托 */
internal actual fun openZipFileSystem(fs: FileSystem, zipPath: Path): FileSystem =
    fs.openZip(zipPath)

/** `NSCachesDirectory` 路径串——与 `documentDirectoryPath`（core/data）同款 NSFileManager 口径 */
private fun cachesDirectoryPath(): String {
    val dir = NSFileManager.defaultManager.URLForDirectory(
        directory = NSCachesDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )
    return requireNotNull(dir?.path) { "NSCachesDirectory 不可解析" }
}
