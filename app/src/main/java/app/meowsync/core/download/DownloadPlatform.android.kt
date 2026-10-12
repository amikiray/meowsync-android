package app.meowsync.core.download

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
