package io.github.aimkiray.meowsync.core.download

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

    fun exists(): Boolean
    fun getParentFile(): PlatformFile?
    fun listFiles(): Array<PlatformFile>?
    fun mkdirs(): Boolean
    fun delete(): Boolean
    fun renameTo(dest: PlatformFile): Boolean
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

/**
 * `file` 覆写 UTF-8 文本（Android 等价 `File.writeText`——父目录须已存在，
 * 不在此建；java `writeText` 是 Kotlin 扩展函数不能被 expect 成员/typealias
 * 匹配，故以顶层 expect 函数收口）。
 */
internal expect fun platformWriteText(file: PlatformFile, text: String)

/** `file` UTF-8 文本读入（Android 等价 `File.readText`；与 [platformWriteText] 对称口） */
internal expect fun platformReadText(file: PlatformFile): String

/**
 * `file://` URI 终链串——`StreamUrlResolver` 本地完成件短路产物。
 * androidMain actual：`File.toURI().toString()`（`file:/abs/path` 形态，
 * 与搬迁前 `downloads.audioFile(...)?.toURI().toString()` 逐字同一调用链）；
 * iosMain actual：`NSURL.fileURLWithPath(...).absoluteString`。
 */
internal expect fun platformFileUri(file: PlatformFile): String

/**
 * 引擎活跃态表（`activeJobs`/`trackRefs`/`lastPersist*`）的并发 map 抽象（T4 解耦层）。
 *
 * - androidMain：`actual typealias = java.util.concurrent.ConcurrentHashMap`——含
 *   双参 `remove` 条件移除，与搬迁前逐位等价；
 * - iosMain：NSLock 守卫的 HashMap 薄包（T4 仅编译义务，Phase-2/4 真机并发校验）。
 *
 * 继承 `MutableMap` 使引擎 `map[k]`/`map[k]=v`/`.size`/`.values` 等原调用点
 * 逐字保留；`Job.invokeOnCompletion` 回调在非挂起语境跑——Mutex 守卫方案
 * 在此不可用（lock 是 suspend），故取本 expect 薄口保持原并发粒度。
 */
internal expect class PlatformConcurrentMap<K, V>() : MutableMap<K, V> {
    /** ConcurrentHashMap 式条件移除：仅当前值 == [value] 才删（worker 交接防护） */
    fun remove(key: K, value: V): Boolean

    /** ConcurrentHashMap 式「缺席才写」：已存在返回现值，缺席写入并返回 null（in-flight 去重竞争） */
    fun putIfAbsent(key: K, value: V): V?
}

/**
 * 非挂起互斥锁（F1）——`Mutex.lock` 是 suspend、`kotlin.synchronized` 无
 * KMP common 面：`Job.invokeOnCompletion` 回调与 `startWorker` 尾段均为
 * 非挂起语境，「put+0→1 判定+FGS/acquire」与「remove+末位判定+stop/release」
 * 两段须互斥，取平台阻塞锁薄口保持原并发粒度。
 * - androidMain：`java.util.concurrent.locks.ReentrantLock` typealias；
 * - iosMain：NSLock 薄包（`PlatformConcurrentMap` actual 同件同形）。
 */
internal expect class PlatformLock() {
    fun lock()
    fun unlock()
}

/** `kotlin.concurrent.withLock`/`synchronized(lock)` 的 common 对等（内联零开销） */
internal inline fun <T> PlatformLock.withLock(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
