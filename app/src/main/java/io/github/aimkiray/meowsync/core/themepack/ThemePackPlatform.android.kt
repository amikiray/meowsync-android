package io.github.aimkiray.meowsync.core.themepack

import android.content.Context
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip

/**
 * Android actual：主题包存储根/暂存根 + zip 读缝（§5.2 平台缝）。
 * `context` 取 applicationContext——与 `settingsDataStorePath` 同口径
 * （忘传 Context 即 error，防静默写错目录）。
 */
internal actual fun themePacksRoot(context: Any?): Path {
    val ctx = (context as? Context)?.applicationContext
        ?: error("themePacksRoot 需要 android Context")
    return ctx.filesDir.resolve("themes").absolutePath.toPath()
}

internal actual fun themePacksScratch(context: Any?): Path {
    val ctx = (context as? Context)?.applicationContext
        ?: error("themePacksScratch 需要 android Context")
    return ctx.cacheDir.resolve("themepack-scratch").absolutePath.toPath()
}

/** Android = true（导入入口渲染；§8.2 iOS 降级不适用本端） */
internal actual val themePackImportSupported: Boolean = true

/**
 * okio `FileSystem.openZip` 在 okio zlibMain（jvm+native 共享集）声明——
 * android 侧经本缝逐字委托；返回只读 zip 视图。
 */
internal actual fun openZipFileSystem(fs: FileSystem, zipPath: Path): FileSystem =
    fs.openZip(zipPath)
