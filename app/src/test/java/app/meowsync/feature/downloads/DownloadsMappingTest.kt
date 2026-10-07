package app.meowsync.feature.downloads

import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.DownloadStates
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.Artist
import app.meowsync.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §11.5 行渲染映射 + 文案归一（纯函数） */
class DownloadsMappingTest {

    private fun entity(
        state: String,
        progress: Float = 0f,
        bytes: Long = 0,
        totalBytes: Long? = null,
        error: String? = null,
        playlistId: String? = null,
    ) = DownloadEntity(
        trackId = "33894312",
        playlistId = playlistId,
        state = state,
        progress = progress,
        filePath = null,
        bytes = bytes,
        totalBytes = totalBytes,
        coverPath = null,
        lyricsPath = null,
        downloadedAt = null,
        error = error,
        updatedAt = 0,
    )

    private val track = Track(
        id = "33894312",
        name = "晴天",
        ar = listOf(Artist(name = "周杰伦")),
    )

    @Test
    fun `row uses track name and artists when registry hit`() {
        val row = entity(DownloadStates.RUNNING, progress = 0.4f).toRowUi(track)
        assertEquals("晴天", row.title)
        assertEquals("周杰伦", row.subtitle)
        assertEquals("下载中", row.stateLabel)
        assertEquals(0.4f, row.progress, 0.001f)
        assertTrue(row.inFlight)
    }

    @Test
    fun `row falls back to trackId without registry hit`() {
        val row = entity(DownloadStates.QUEUED, playlistId = "srv_1").toRowUi(null)
        assertEquals("33894312", row.title)
        assertEquals("歌单：srv_1", row.subtitle)
    }

    @Test
    fun `completed row is not in flight`() {
        val row = entity(DownloadStates.COMPLETED, progress = 1f).toRowUi(track)
        assertFalse(row.inFlight)
        assertEquals("已完成", row.stateLabel)
    }

    @Test
    fun `failed row surfaces mapped error`() {
        val row = entity(DownloadStates.FAILED, error = "INSUFFICIENT_STORAGE").toRowUi(track)
        assertEquals("存储空间不足", row.errorText)
    }

    @Test
    fun `network pause copy`() {
        assertEquals("网络断开，恢复后自动继续", errorLabel(TrackDownloadManager.ERR_NETWORK))
        assertEquals("登录已过期，请重新登录", errorLabel("AUTH"))
        assertEquals("服务器错误（404）", errorLabel("HTTP_404"))
        assertNull(errorLabel(null))
        assertNull(errorLabel(""))
    }

    @Test
    fun `state labels cover all states`() {
        assertEquals("排队中", stateLabel(DownloadStates.QUEUED))
        assertEquals("下载中", stateLabel(DownloadStates.RUNNING))
        assertEquals("已暂停", stateLabel(DownloadStates.PAUSED))
        assertEquals("已完成", stateLabel(DownloadStates.COMPLETED))
        assertEquals("失败", stateLabel(DownloadStates.FAILED))
        assertEquals("已取消", stateLabel(DownloadStates.CANCELLED))
    }

    @Test
    fun `formatBytes renders sizes`() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("10.0 MB", formatBytes(10L * 1024 * 1024))
        assertEquals("2.0 GB", formatBytes(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun `size text joins bytes and total`() {
        val row = entity(
            DownloadStates.RUNNING,
            bytes = 5 * 1024 * 1024,
            totalBytes = 10L * 1024 * 1024,
        ).toRowUi(track)
        assertEquals("5.0 MB / 10.0 MB", row.sizeText)
    }

    @Test
    fun `progress is clamped into 0-1`() {
        val row = entity(DownloadStates.RUNNING, progress = 1.7f).toRowUi(track)
        assertEquals(1f, row.progress, 0.001f)
    }
}
