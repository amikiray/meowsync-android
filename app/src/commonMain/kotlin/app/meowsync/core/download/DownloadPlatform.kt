package app.meowsync.core.download

/**
 * `DownloadLayout` 的平台文件句柄抽象（T1 解耦层）。
 *
 * - androidMain：`actual typealias PlatformFile = java.io.File`——
 *   DownloadLayout 的 File 型 API 面被 DownloadLayoutTest 等冻结测试钉死，
 *   typealias 使 common 声明在 Android 上逐位等价原 java.io.File 行为；
 * - iosMain：okio `Path` + `FileSystem.SYSTEM` 包装。
 *
 * expect class 只声明 common 代码用到的成员；androidMain/iOS 侧拿到的是
 * 平台完整 File/Path，可继续使用各自原生 API。
 */
expect class PlatformFile {
    // Java getter 不能被 actual typealias 匹配为 Kotlin val，故用 getXxx() 方法形
    fun getName(): String
    fun getAbsolutePath(): String

    fun listFiles(): Array<PlatformFile>?
    fun mkdirs(): Boolean
    fun delete(): Boolean
    fun lastModified(): Long

    constructor(parent: PlatformFile, child: String)
}

/** `file` 相对 `base` 的路径串（Android 等价 `file.relativeTo(base).path`） */
internal expect fun platformRelativePath(file: PlatformFile, base: PlatformFile): String

/** RFC 1866 表单解码（'+'→' '，%XX→UTF-8）——Android 等价 `URLDecoder.decode` */
internal expect fun formUrlDecode(value: String): String

/**
 * http(s) URL 的最后一段 decoded path segment（Android 等价
 * `toHttpUrlOrNull()?.pathSegments?.lastOrNull()`）；无法解析→null。
 */
internal expect fun lastUrlPathSegment(url: String): String?

/** `file` 所在文件系统可用字节数（Android 等价 `StatFs(path).availableBytes`） */
internal expect fun platformAvailableBytes(file: PlatformFile): Long
