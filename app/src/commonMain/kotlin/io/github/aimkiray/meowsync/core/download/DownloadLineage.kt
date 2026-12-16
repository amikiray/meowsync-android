package io.github.aimkiray.meowsync.core.download

import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath

internal val PlatformFile.diskPath get() = getAbsolutePath().toPath()
internal fun PlatformFile.diskLength(): Long? =
    FileSystem.SYSTEM.metadataOrNull(diskPath)?.takeIf { it.isRegularFile && it.symlinkTarget == null }?.size

internal fun PlatformFile.removeDownloadPart() {
    val fs = FileSystem.SYSTEM
    val metadata = fs.metadataOrNull(diskPath)
    if (metadata != null && (!metadata.isRegularFile || metadata.symlinkTarget != null)) {
        throw IOException("not a regular download file")
    }
    fs.delete(diskPath)
    if (fs.metadataOrNull(diskPath) != null) throw IOException("download cleanup failed")
}

internal class DownloadLengthException : IOException("incomplete download length")

internal fun DownloadResult.requireComplete(part: PlatformFile) {
    if (part.diskLength() != bytes || (totalBytes != null && totalBytes != bytes)) {
        throw DownloadLengthException()
    }
}

internal data class ResumeValidator(val etag: String, val total: Long?, val ext: String? = null)

internal class DownloadLineage(private val marker: PlatformFile, private val key: String) {
    fun read(): ResumeValidator? = runCatching {
        val size = marker.diskLength() ?: return null
        if (size > 512) return null
        val fields = platformReadText(marker).split('\n')
        if ((fields.size != 3 && fields.size != 4) || fields[0] != key || !strongEtag.matches(fields[1])) return null
        val total = fields[2].toLongOrNull()?.takeIf { it >= -1 } ?: return null
        val ext = fields.getOrNull(3)?.takeIf { lineageExt.matches(it) }
        ResumeValidator(fields[1], total.takeIf { it >= 0 }, ext)
    }.getOrNull()

    fun clear() = marker.removeDownloadPart()

    fun record(etag: String?, total: Long?) {
        if (etag != null && strongEtag.matches(etag)) {
            marker.getParentFile()?.mkdirs()
            platformWriteText(marker, "$key\n$etag\n${total ?: -1}")
        }
    }

    /** 音频主体落盘 .part 后记录真实扩展名（供副工件期中断后的 100% .part 复用，避免无后缀 URL 误落 .mp3） */
    fun recordExt(ext: String) {
        if (!lineageExt.matches(ext)) return
        val current = read() ?: return
        marker.getParentFile()?.mkdirs()
        platformWriteText(marker, "$key\n${current.etag}\n${current.total ?: -1}\n$ext")
    }
}

// Accept a conservative subset of strong opaque tags; never persist URLs or signed headers.
private val strongEtag = Regex("\"[A-Za-z0-9._-]{1,128}\"")
private val lineageExt = Regex("[a-z0-9]{1,5}")
private val fullTail = Regex("""(?i)bytes +(\d+)-(\d+)/(\d+)""")

/** A response to bytes=start- must cover the whole tail, not merely start at that offset. */
internal fun completeRangeTotal(header: String?, start: Long, length: Long?, knownTotal: Long?): Long {
    val fields = header?.trim()?.let(fullTail::matchEntire)?.groupValues
    val first = fields?.get(1)?.toLongOrNull()
    val last = fields?.get(2)?.toLongOrNull()
    val total = fields?.get(3)?.toLongOrNull()
    if (first != start || total == null || total <= start || last != total - 1 ||
        (length != null && length != total - start) || (knownTotal != null && knownTotal != total)
    ) throw DownloadRangeMismatchException(first ?: -1, start)
    return total
}
