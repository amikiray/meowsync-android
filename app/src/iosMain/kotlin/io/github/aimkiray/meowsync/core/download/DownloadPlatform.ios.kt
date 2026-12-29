package io.github.aimkiray.meowsync.core.download

import kotlinx.cinterop.ExperimentalForeignApi
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.NSLock
import platform.Foundation.NSNumber
import platform.Foundation.NSRecursiveLock

/**
 * iOS actual：okio `Path` + `FileSystem.SYSTEM` 包装。
 * 语义尽力对齐 java.io.File（listFiles 失败→null、mkdirs 已存在→false、
 * lastModified 缺失→0）；个别边角（相对路径语义、异常粒度）与 JVM 有出入，
 * T1 仅承担编译职责，行为对齐留待 iOS 实现期校验。
 */
actual class PlatformFile private constructor(internal val path: Path) {

    actual constructor(parent: PlatformFile, child: String) : this(parent.path / child)

    /**
     * 绝对路径根入口（W2a：`LocalFileLocator`（Phase-3 起由
     * `TrackDownloadManager` 实现）/`DownloadLayout` 的 `filesDir` 根——
     * expect 面只要求 (parent, child) 双参 ctor，本 ctor
     * 为 iosMain 平台扩展面；Android 侧 `java.io.File(path)` 天然存在）。
     */
    constructor(absolutePath: String) : this(absolutePath.toPath())

    actual fun getName(): String = path.name
    actual fun getAbsolutePath(): String = path.toString()

    actual fun exists(): Boolean = FileSystem.SYSTEM.exists(path)

    actual fun getParentFile(): PlatformFile? = path.parent?.let { PlatformFile(it) }

    actual fun listFiles(): Array<PlatformFile>? =
        runCatching { FileSystem.SYSTEM.list(path) }.getOrNull()
            ?.map { PlatformFile(it) }
            ?.toTypedArray()

    @OptIn(ExperimentalForeignApi::class)
    actual fun mkdirs(): Boolean {
        val created =
            if (FileSystem.SYSTEM.exists(path)) false
            else runCatching { FileSystem.SYSTEM.createDirectories(path) }.isSuccess
        // D2 备份排除：本侧 mkdirs 目标即下载布局目录（downloads/ 与 .tmp/，
        // 见 DownloadLayout 全部调用点）——内容均可再下载，按 Apple iCloud
        // 数据存储口径不该进备份。目录级标记对子树（含 rename 落位的工件）
        // 递归生效；幂等、已存在路径同样补标，失败静默不挡目录语义。
        runCatching {
            NSURL.fileURLWithPath(getAbsolutePath())
                .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        }
        return created
    }

    actual fun delete(): Boolean =
        runCatching { FileSystem.SYSTEM.delete(path) }.isSuccess

    actual fun renameTo(dest: PlatformFile): Boolean =
        runCatching { FileSystem.SYSTEM.atomicMove(path, dest.path) }.isSuccess

    actual fun lastModified(): Long =
        FileSystem.SYSTEM.metadataOrNull(path)?.lastModifiedAtMillis ?: 0L
}

internal actual fun platformRelativePath(file: PlatformFile, base: PlatformFile): String {
    val f = file.path.normalized()
    val b = base.path.normalized()
    // 根不匹配（相对/绝对混用）对齐 android `File.relativeTo` 的
    // IllegalArgumentException——静默回退绝对路径会把含 container UUID 的
    // 路径写进 DB，重装后工件全失联；fail-fast 暴露调用方缺陷。
    // require 为不变量防御：生产唯一调用面 `layout.relative`（TDM 收尾/
    // placePart）的 file/base 同根由 DownloadLayout 构造保证；实际触发面
    // 落在 runTask 的 catch(Throwable) 归因（FAILED 落行，非崩溃）。
    // rename 落位后才触发的理论孤儿工件无清扫路径——不可达登记（D3 记档）
    require(f.root == b.root) {
        "file 与 base 根不匹配：$f vs $b"
    }
    val fSegs = f.segments
    val bSegs = b.segments
    var i = 0
    while (i < fSegs.size && i < bSegs.size && fSegs[i] == bSegs[i]) i++
    val ups = List(bSegs.size - i) { ".." }
    return (ups + fSegs.drop(i)).joinToString("/")
}

internal actual fun formUrlDecode(value: String): String =
    percentDecode(value, plusAsSpace = true, strict = true)

internal actual fun lastUrlPathSegment(url: String): String? {
    // OkHttp 口径的最小镜像：仅 http/https scheme；authority 后首个 '/' 起为 path；
    // 非法或截断的 '%' 转义按字面保留（不抛 IllegalArgumentException），与 OkHttp HttpUrl 一致。
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = url.substring(0, schemeEnd)
    if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
        return null
    }
    val rest = url.substring(schemeEnd + 3)
    val pathStart = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
    if (pathStart < 0 || rest[pathStart] != '/') return ""
    val path = rest.substring(pathStart).substringBefore('?').substringBefore('#')
    return percentDecode(path.split('/').last(), plusAsSpace = false, strict = false)
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun platformAvailableBytes(file: PlatformFile): Long {
    // 优先查 APFS purgeable-aware 可用容量，避免低估可用空间误报 INSUFFICIENT_STORAGE
    val url = NSURL.fileURLWithPath(file.getAbsolutePath())
    val values = url.resourceValuesForKeys(
        listOf(NSURLVolumeAvailableCapacityForImportantUsageKey),
        error = null,
    )
    val important = (values?.get(NSURLVolumeAvailableCapacityForImportantUsageKey) as? NSNumber)
        ?.longLongValue
    if (important != null && important >= 0L) return important
    val attrs = NSFileManager.defaultManager
        .attributesOfFileSystemForPath(file.getAbsolutePath(), null) ?: return 0L
    return (attrs[NSFileSystemFreeSize] as? NSNumber)?.longLongValue ?: 0L
}

internal actual fun platformWriteText(file: PlatformFile, text: String) {
    FileSystem.SYSTEM.write(file.path) { writeUtf8(text) }
}

internal actual fun platformReadText(file: PlatformFile): String =
    FileSystem.SYSTEM.read(file.path) { readUtf8() }

/**
 * iOS actual：`NSURL.fileURLWithPath(...).absoluteString`——`file:///abs/path`
 * 形态（android `File.toURI()` 产出 `file:/abs/path`，scheme 一致、斜杠数
 * 差异不影响 `file:` 前缀判定与 AVPlayer/NSURL 装载）。
 */
internal actual fun platformFileUri(file: PlatformFile): String =
    NSURL.fileURLWithPath(file.getAbsolutePath()).absoluteString
        ?: "file://${file.getAbsolutePath()}"   // absoluteString 理论非空——兜底直拼

/**
 * iOS actual：NSLock 守卫的 HashMap——`remove(key, value)` 按 ConcurrentHashMap
 * 条件移除语义实现；集合视图（keys/values/entries）返回快照副本，锁外迭代安全。
 * T4 仅编译义务，Phase-2/4 真机并发校验。
 */
internal actual class PlatformConcurrentMap<K, V> actual constructor() : MutableMap<K, V> {
    private val map = HashMap<K, V>()
    private val lock = NSLock()

    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    actual fun remove(key: K, value: V): Boolean = locked {
        if (map[key] == value) {
            map.remove(key)
            true
        } else {
            false
        }
    }

    actual fun putIfAbsent(key: K, value: V): V? = locked {
        if (map.containsKey(key)) map[key] else {
            map[key] = value
            null
        }
    }

    override val size: Int get() = locked { map.size }
    override fun isEmpty(): Boolean = locked { map.isEmpty() }
    override fun containsKey(key: K): Boolean = locked { map.containsKey(key) }
    override fun containsValue(value: V): Boolean = locked { map.containsValue(value) }
    override fun get(key: K): V? = locked { map[key] }
    override fun put(key: K, value: V): V? = locked { map.put(key, value) }
    override fun putAll(from: Map<out K, V>): Unit = locked { map.putAll(from) }
    override fun remove(key: K): V? = locked { map.remove(key) }
    override fun clear(): Unit = locked { map.clear() }
    override val keys: MutableSet<K> get() = locked { map.keys.toMutableSet() }
    override val values: MutableCollection<V> get() = locked { map.values.toMutableList() }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() = locked {
            map.entries.mapTo(LinkedHashSet(map.size)) { (k, v) ->
                DetachedMutableEntry(k, v)
            }
        }
}

private class DetachedMutableEntry<K, V>(
    override val key: K,
    override var value: V,
) : MutableMap.MutableEntry<K, V> {
    override fun setValue(newValue: V): V {
        val old = value
        value = newValue
        return old
    }
}

/**
 * iOS actual：NSRecursiveLock 薄包（对齐 Android `ReentrantLock` 可重入语义）。
 */
internal actual class PlatformLock actual constructor() {
    private val nsLock = NSRecursiveLock()

    actual fun lock() {
        nsLock.lock()
    }

    actual fun unlock() {
        nsLock.unlock()
    }
}

private fun hexValue(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}

/** %XX 字节段 UTF-8 解码；`plusAsSpace` 模拟 URLDecoder 的 '+'→' '，`strict=false` 对齐 OkHttp 保留非法 '%' */
private fun percentDecode(value: String, plusAsSpace: Boolean, strict: Boolean): String {
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        when {
            plusAsSpace && c == '+' -> {
                out.append(' ')
                i++
            }
            c == '%' -> {
                val bytes = ArrayList<Byte>()
                var literalPercent = false
                while (i < value.length && value[i] == '%') {
                    val hasTwoChars = i + 2 < value.length
                    val hi = if (hasTwoChars) hexValue(value[i + 1]) else -1
                    val lo = if (hasTwoChars) hexValue(value[i + 2]) else -1
                    if (hi < 0 || lo < 0) {
                        if (strict) {
                            if (!hasTwoChars) {
                                throw IllegalArgumentException("Incomplete trailing escape (%) in $value")
                            }
                            throw IllegalArgumentException("Illegal hex characters in escape (%) in $value")
                        }
                        literalPercent = true
                        i++
                        break
                    }
                    bytes += ((hi shl 4) or lo).toByte()
                    i += 3
                }
                if (bytes.isNotEmpty()) {
                    out.append(bytes.toByteArray().decodeToString(throwOnInvalidSequence = false))
                }
                if (literalPercent) {
                    out.append('%')
                }
            }
            else -> {
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}
