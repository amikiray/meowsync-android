package app.meowsync.core.data

import app.meowsync.core.download.DownloadLayout
import app.meowsync.core.download.PlatformFile
import kotlinx.coroutines.flow.Flow

/**
 * `LocalFileLocator` 的 iOS 装配实现（W2a）——命中口径与 Android
 * `TrackDownloadManager` 逐字同构：**COMPLETED 行 + 文件存在**。
 *
 * iOS 下载流水线（Phase 4 D1–D3）未建——当前 `downloads` 表在 iOS 恒无
 * COMPLETED+工件对，各查口自然落空，`StreamUrlResolver` 本地短路不触发，
 * 走网络解析；D1–D3 落文件/登记入行后本类即刻生效，无需再改。
 *
 * `markComplete` 为 no-op：Android 侧亦无生产调用方（下载收口走
 * `completeIfRunning` 条件写），iOS 下载未建期间保持空实现防误写。
 */
class IosLocalFileLocator(
    private val dao: DownloadDao,
    private val layout: DownloadLayout,
) : LocalFileLocator {

    override suspend fun audioFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.filePath?.let(::existingArtifact)

    override suspend fun coverFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.coverPath?.let(::existingArtifact)

    override suspend fun lyricsFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.lyricsPath?.let(::existingArtifact)

    private fun existingArtifact(rel: String): PlatformFile? =
        layout.resolve(rel).takeIf { it.exists() }

    override suspend fun entry(trackId: String): DownloadEntity? = dao.byTrackId(trackId)

    override fun observeDownloads(): Flow<List<DownloadEntity>> = dao.observeAll()

    /** iOS 下载域未建（Phase 4）——留 no-op（Android 侧亦无生产调用方） */
    override suspend fun markComplete(trackId: String) = Unit
}
