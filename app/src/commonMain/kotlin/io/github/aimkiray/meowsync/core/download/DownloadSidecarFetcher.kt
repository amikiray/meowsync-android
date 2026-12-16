package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.coroutines.CancellationException

/**
 * §11.3 副工件拉取协作者（自 `TrackDownloadManager` 平移）——封面/歌词
 * 的 resolver 解析、.part 落位、失败仅记 `notes` 备注（含 resolver 解析
 * 异常——N10，不升级整任务 FAILED）。无自身状态。
 */
internal class DownloadSidecarFetcher(
    private val planResolver: DownloadPlanResolver,
    private val transport: DownloadTransport,
    private val layout: DownloadLayout,
) {

    /** §11.3 封面副工件：失败仅记备注（含 resolver 解析异常——N10，不升级整任务 FAILED） */
    suspend fun fetchCover(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = try {
            planResolver.coverArtifact(track)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "cover:resolve:${e.brief()}"
            return null
        } ?: return null
        if (artifact !is RemoteArtifact.Url) return null
        val tmp = layout.coverPartFile(trackId)
        var placed = false
        return try {
            tmp.removeDownloadPart()
            layout.coverResumePartFile(trackId).removeDownloadPart()
            transport.download(artifact.url, tmp, { _, _ -> }, { _, _ -> }).requireComplete(tmp)
            val path = placePart(tmp, layout.coverFile(trackId, ext))
            if (path != null) {
                placed = true
                path
            } else {
                notes += "cover:rename"
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "cover:${e.brief()}"
            null
        } finally {
            if (!placed) runCatching { tmp.removeDownloadPart() }
        }
    }

    /** §11.3/§10.3 歌词副工件（词源原文——合并形态 LRC：主词+同戳层行，或纯文本）；失败仅记备注（含 resolver 解析异常——N10） */
    suspend fun fetchLyrics(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = try {
            planResolver.lyricsArtifact(trackId, track)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "lrc:resolve:${e.brief()}"
            return null
        } ?: return null
        val tmp = layout.lyricsPartFile(trackId)
        var placed = false
        return try {
            tmp.removeDownloadPart()
            layout.lyricsResumePartFile(trackId).removeDownloadPart()
            when (artifact) {
                is RemoteArtifact.Url ->
                    transport.download(artifact.url, tmp, { _, _ -> }, { _, _ -> }).requireComplete(tmp)
                is RemoteArtifact.Text -> {
                    tmp.getParentFile()?.mkdirs()
                    platformWriteText(tmp, artifact.content)
                }
            }
            val path = placePart(tmp, layout.lyricsFile(trackId, ext))
            if (path != null) {
                placed = true
                path
            } else {
                notes += "lrc:rename"
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "lrc:${e.brief()}"
            null
        } finally {
            if (!placed) runCatching { tmp.removeDownloadPart() }
        }
    }

    private fun placePart(part: PlatformFile, target: PlatformFile): String? {
        val path = layout.relative(target)
        return if (part.renameTo(target)) path else null
    }
}
