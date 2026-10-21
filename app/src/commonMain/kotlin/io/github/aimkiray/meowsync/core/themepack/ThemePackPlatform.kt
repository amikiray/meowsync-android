package io.github.aimkiray.meowsync.core.themepack

import okio.FileSystem
import okio.Path

/**
 * 主题包平台缝（themepack-candidate-A 规格 §5.2 末块，形制对齐
 * `core/data/DataPlatform.kt` 的 `settingsDataStorePath` Any? 注入口径）。
 */

/** themes 根目录：androidMain = `context.filesDir/themes`；iosMain = NSDocumentDirectory/themes（context 忽略） */
internal expect fun themePacksRoot(context: Any?): Path

/** 暂存目录：androidMain = `context.cacheDir/themepack-scratch`；iosMain = NSCachesDirectory/themepack-scratch */
internal expect fun themePacksScratch(context: Any?): Path

/** packId 取值域（SettingsRepository 白名单共用此正则——单一事实源，规格 §4.1/D8） */
val PACK_ID_PATTERN = Regex("qq\\d{5,10}|p[0-9a-f]{12}")

/** 皮肤包导入能力：双端 = true（iOS 导入通道已开——picker actual + DI + 本开关三件齐活；原 §8.2 v1 降级解除） */
internal expect val themePackImportSupported: Boolean

/**
 * 只读 zip 文件系统视图——okio `FileSystem.openZip` 声明在 okio 自身
 * `zlibMain` 中间源集（jvm+native 共享），不进其 commonMain 元数据，故
 * common 侧不可直呼，经本缝下沉到两 actual（同名调用 `fs.openZip`）。
 * 返回 fs 为只读；entry 以 `/` 根下 Path 枚举/读取。
 *
 * @throws okio.IOException 非 zip / EOCD 缺失 / 结构坏（调用方按层归位错误码）
 */
internal expect fun openZipFileSystem(fs: FileSystem, zipPath: Path): FileSystem
