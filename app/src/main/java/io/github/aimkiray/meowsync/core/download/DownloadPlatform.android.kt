package io.github.aimkiray.meowsync.core.download

import android.os.StatFs
import java.net.URLDecoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Android actual：`PlatformFile` 即 `java.io.File`——DownloadLayout API 面与
 * 行为同搬迁前逐位一致（各 actual fun 就是搬迁前原行内表达式）。
 */
actual typealias PlatformFile = java.io.File

internal actual fun platformRelativePath(file: PlatformFile, base: PlatformFile): String =
    file.relativeTo(base).path

internal actual fun formUrlDecode(value: String): String =
    URLDecoder.decode(value, Charsets.UTF_8.name())

internal actual fun lastUrlPathSegment(url: String): String? =
    url.toHttpUrlOrNull()?.pathSegments?.lastOrNull()

internal actual fun platformAvailableBytes(file: PlatformFile): Long =
    StatFs(file.absolutePath).availableBytes

internal actual fun platformWriteText(file: PlatformFile, text: String) {
    file.writeText(text)
}

internal actual fun platformReadText(file: PlatformFile): String = file.readText()

/** Android actual：`File.toURI().toString()`——`file:/abs/path` 形态逐字同一。 */
internal actual fun platformFileUri(file: PlatformFile): String = file.toURI().toString()

/** Android actual：`PlatformConcurrentMap` 即 `ConcurrentHashMap`——与搬迁前逐位等价。 */
internal actual typealias PlatformConcurrentMap<K, V> =
    java.util.concurrent.ConcurrentHashMap<K, V>

/** Android actual：`ReentrantLock`——与 JVM `synchronized` 同语义的阻塞互斥锁。 */
internal actual typealias PlatformLock = java.util.concurrent.locks.ReentrantLock
