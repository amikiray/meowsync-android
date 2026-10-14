package app.meowsync.feature.playlist

import androidx.compose.ui.unit.dp
import app.meowsync.core.data.DownloadStates
import app.meowsync.feature.downloads.downloadStateNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * UX 修复落地的纯逻辑：下载反馈状态感知（`downloadStateNotice`——已迁
 * feature/downloads/DownloadNotices.kt 共享，本文件回归其判定契约）、
 * srv_ 删除确认正文（[srvDeleteDialogText]）、nc_ 外链（[neteasePlaylistUrl]）。
 */
class PlaylistUxLogicTest {

    // ── downloadStateNotice：对齐 PlayerViewModel.download 的判定与文案 ──

    @Test
    fun `single track completed - 已下载`() {
        val states = mapOf("t1" to DownloadStates.COMPLETED)
        assertEquals("已下载", downloadStateNotice(states, listOf("t1")))
    }

    @Test
    fun `single track in flight - 已在下载队列中`() {
        for (state in listOf(
            DownloadStates.QUEUED,
            DownloadStates.RUNNING,
            DownloadStates.PAUSED,
        )) {
            // kotlin.test 签名为 (expected, actual, message)——message 挪尾
            assertEquals(
                "已在下载队列中",
                downloadStateNotice(mapOf("t1" to state), listOf("t1")),
                "state=$state 应报已在下载队列中",
            )
        }
    }

    @Test
    fun `single track failed cancelled or unknown - null 走入队路径`() {
        assertNull(downloadStateNotice(mapOf("t1" to DownloadStates.FAILED), listOf("t1")))
        assertNull(downloadStateNotice(mapOf("t1" to DownloadStates.CANCELLED), listOf("t1")))
        assertNull(downloadStateNotice(emptyMap(), listOf("t1")))
    }

    @Test
    fun `all tracks completed - 已下载`() {
        val states = mapOf(
            "t1" to DownloadStates.COMPLETED,
            "t2" to DownloadStates.COMPLETED,
        )
        assertEquals("已下载", downloadStateNotice(states, listOf("t1", "t2")))
    }

    @Test
    fun `all tracks in flight - 已在下载队列中`() {
        val states = mapOf(
            "t1" to DownloadStates.QUEUED,
            "t2" to DownloadStates.RUNNING,
            "t3" to DownloadStates.PAUSED,
        )
        assertEquals("已在下载队列中", downloadStateNotice(states, listOf("t1", "t2", "t3")))
    }

    @Test
    fun `mixed states - null 走入队路径（completed+queued 混合不报计数）`() {
        val states = mapOf(
            "t1" to DownloadStates.COMPLETED,
            "t2" to DownloadStates.QUEUED,
            "t3" to DownloadStates.FAILED,
        )
        assertNull(downloadStateNotice(states, listOf("t1", "t2", "t3")))
    }

    @Test
    fun `empty track list - null（调用方另行提示没有可下载曲目）`() {
        assertNull(downloadStateNotice(mapOf("t1" to DownloadStates.COMPLETED), emptyList()))
    }

    // ── srv_ 删除确认正文：镜像/非镜像两口径（与 ArchivesTab 同文案）──

    @Test
    fun `srv delete dialog text - mirror`() {
        assertEquals(
            "将删除服务器上的镜像及其已下载文件；我的歌单不受影响。",
            srvDeleteDialogText(mirror = true),
        )
    }

    @Test
    fun `srv delete dialog text - non mirror`() {
        assertEquals(
            "将删除该云端歌单及服务器上对应的已下载文件。",
            srvDeleteDialogText(mirror = false),
        )
    }

    @Test
    fun `lib remove dialog text`() {
        assertEquals(
            "将同步删除 Web 端同名歌单；服务器上的镜像与已下载文件也会一并清理。",
            LIB_REMOVE_DIALOG_TEXT,
        )
    }

    // ── nc_ 外链 ──

    @Test
    fun `netease playlist url`() {
        assertEquals(
            "https://music.163.com/#/playlist?id=33894312",
            neteasePlaylistUrl("33894312"),
        )
    }

    // ── 下载钮文案行宽下限 ──

    @Test
    fun `download label min row width`() {
        // 3×120dp/钮 + 2×8dp 间距——Medium 480 居中档图标+文案，Compact 328 弃图标保「下载到本机」
        assertEquals(376.dp, DOWNLOAD_LABEL_MIN_ROW)
    }
}
