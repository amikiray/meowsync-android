package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.PlaylistAppendOutcome
import io.github.aimkiray.meowsync.core.data.PlaylistCreateAndAppendOutcome
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.feature.downloads.downloadStateNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * UX 修复落地的纯逻辑：下载反馈状态感知（`downloadStateNotice`——已迁
 * feature/downloads/DownloadNotices.kt 共享，本文件回归其判定契约）、
 * srv_ 删除确认正文（[srvDeleteDialogText]）、nc_ 外链（[neteasePlaylistUrl]）、
 * download-refresh ⋮ 菜单下载域 gating（[downloadMenuFacts]）、菜单空态
 * 判定（[hasManagementMenuItems] + [DownloadMenuFacts.hasAnyItem]）与扫描
 * 终态 notice（[scanSummaryText]）。
 */
class PlaylistUxLogicTest {

    // ── downloadStateNotice：对齐 PlayerViewModel.download 的判定与文案 ──

    @Test
    fun `single track completed - 已下载`() {
        val states = mapOf("t1" to DownloadState.COMPLETED)
        assertEquals("已下载", downloadStateNotice(states, listOf("t1")))
    }

    @Test
    fun `single track in flight - 已在下载队列中`() {
        for (state in listOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.PAUSED,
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
    fun `single track failed or unknown - null 走入队路径`() {
        assertNull(downloadStateNotice(mapOf("t1" to DownloadState.FAILED), listOf("t1")))
        // CANCELLED 幽灵态已自词表移除（取消=物理删行，不可构造）
        assertNull(downloadStateNotice(emptyMap(), listOf("t1")))
    }

    @Test
    fun `all tracks completed - 已下载`() {
        val states = mapOf(
            "t1" to DownloadState.COMPLETED,
            "t2" to DownloadState.COMPLETED,
        )
        assertEquals("已下载", downloadStateNotice(states, listOf("t1", "t2")))
    }

    @Test
    fun `all tracks in flight - 已在下载队列中`() {
        val states = mapOf(
            "t1" to DownloadState.QUEUED,
            "t2" to DownloadState.RUNNING,
            "t3" to DownloadState.PAUSED,
        )
        assertEquals("已在下载队列中", downloadStateNotice(states, listOf("t1", "t2", "t3")))
    }

    @Test
    fun `mixed states - null 走入队路径（completed、queued 混合不报计数）`() {
        val states = mapOf(
            "t1" to DownloadState.COMPLETED,
            "t2" to DownloadState.QUEUED,
            "t3" to DownloadState.FAILED,
        )
        assertNull(downloadStateNotice(states, listOf("t1", "t2", "t3")))
    }

    @Test
    fun `empty track list - null（调用方另行提示没有可下载曲目）`() {
        assertNull(downloadStateNotice(mapOf("t1" to DownloadState.COMPLETED), emptyList()))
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

    // ── downloadMenuFacts：⋮ 菜单「检查音源更新」/「删除已下载（N）」挂载闸 ──

    private fun row(trackId: String, state: DownloadState) = DownloadEntity(
        trackId = trackId,
        playlistId = null,
        state = state,
        progress = 0f,
        filePath = null,
        bytes = 0,
        totalBytes = null,
        coverPath = null,
        lyricsPath = null,
        downloadedAt = null,
        error = null,
        updatedAt = 0,
    )

    @Test
    fun `downloadMenuFacts - COMPLETED 数值 id 计 updatable，任意状态行计 downloaded`() {
        val facts = downloadMenuFacts(
            mapOf(
                "111" to row("111", DownloadState.COMPLETED),
                "222" to row("222", DownloadState.QUEUED),
                "file_x" to row("file_x", DownloadState.COMPLETED),
            ),
        )
        assertEquals(DownloadMenuFacts(updatable = 1, downloaded = 3), facts)
    }

    @Test
    fun `downloadMenuFacts - 非数值 id 与超 20 位数字行不计 updatable`() {
        val facts = downloadMenuFacts(
            mapOf(
                "qq_1" to row("qq_1", DownloadState.COMPLETED),
                "bv_abc" to row("bv_abc", DownloadState.COMPLETED),
                // 21 位数字——超 NETEASE_ID_BOUNDED_RE 闸（自有源曲不收僵尸绑定）
                "123456789012345678901" to row("123456789012345678901", DownloadState.COMPLETED),
            ),
        )
        assertEquals(DownloadMenuFacts(updatable = 0, downloaded = 3), facts)
    }

    @Test
    fun `downloadMenuFacts - 空表双零`() {
        assertEquals(DownloadMenuFacts(0, 0), downloadMenuFacts(emptyMap()))
    }

    // ── ⋮ 菜单空态判定（P-1）：hasManagementMenuItems + DownloadMenuFacts.hasAnyItem ──

    @Test
    fun `hasManagementMenuItems - srv uploads 伪单全藏`() {
        assertFalse(
            hasManagementMenuItems(
                PlaylistIdCodec.Scope.SRV,
                isUploads = true,
                ncNeteaseId = null,
            ),
        )
    }

    @Test
    fun `hasManagementMenuItems - srv 普通单恒有「删除歌单」`() {
        assertTrue(
            hasManagementMenuItems(PlaylistIdCodec.Scope.SRV, false, null),
        )
    }

    @Test
    fun `hasManagementMenuItems - lib 恒有「从曲库移除」`() {
        assertTrue(
            hasManagementMenuItems(PlaylistIdCodec.Scope.LIB, false, null),
        )
    }

    @Test
    fun `hasManagementMenuItems - nc 依赖数字 nid`() {
        assertTrue(
            hasManagementMenuItems(PlaylistIdCodec.Scope.NC, false, "33894312"),
        )
        assertFalse(
            hasManagementMenuItems(PlaylistIdCodec.Scope.NC, false, null),
        )
    }

    @Test
    fun `hasManagementMenuItems - null scope 空`() {
        assertFalse(hasManagementMenuItems(null, false, null))
    }

    @Test
    fun `DownloadMenuFacts hasAnyItem - 双零为空（uploads 无下载行 → ⋮ 钮藏）`() {
        assertFalse(DownloadMenuFacts(0, 0).hasAnyItem)
        // uploads 有下载行：file_ id 不计 updatable，仅 downloaded>0——
        // 菜单挂「删除已下载」，钮仍在
        assertTrue(DownloadMenuFacts(0, 2).hasAnyItem)
        assertTrue(DownloadMenuFacts(1, 3).hasAnyItem)
    }

    // ── scanSummaryText：扫描终态 → snackbar 四态文案 ──

    private fun done(
        requeued: Int = 0,
        failed: Int = 0,
        cancelled: Boolean = false,
    ) = DownloadRefreshScanner.ScanState.Done(
        ownerKey = "srv_42",
        total = 3,
        requeued = requeued,
        failed = failed,
        cancelled = cancelled,
    )

    @Test
    fun `scanSummaryText - 有重下无失败`() {
        assertEquals(
            "发现 2 首音源更新，已重新加入下载",
            scanSummaryText(done(requeued = 2)),
        )
    }

    @Test
    fun `scanSummaryText - 有重下有失败`() {
        assertEquals(
            "发现 1 首音源更新，已重新加入下载（2 首检查失败）",
            scanSummaryText(done(requeued = 1, failed = 2)),
        )
    }

    @Test
    fun `scanSummaryText - 全最新仅失败`() {
        assertEquals(
            "检查完成：音源均为最新（1 首未能检查）",
            scanSummaryText(done(failed = 1)),
        )
    }

    @Test
    fun `scanSummaryText - 全最新无失败`() {
        assertEquals("已下载歌曲音源均为最新", scanSummaryText(done()))
    }

    @Test
    fun `scanSummaryText - 取消无重下`() {
        assertEquals("已取消检查", scanSummaryText(done(cancelled = true)))
    }

    @Test
    fun `scanSummaryText - 取消已重下优先报数`() {
        assertEquals(
            "已取消检查，已重下 2 首",
            scanSummaryText(done(requeued = 2, cancelled = true)),
        )
    }

    // ── playlistAppendNotice：「添加到歌单」回执 → notice（候选规格 B §D；
    //    Playlist/Search/Player/Queue/History 五宿主 VM 共用同一份映射）──

    private fun outcome(
        result: PlaylistAppendResult,
        playlistName: String = "歌单A",
    ) = PlaylistAppendOutcome(result, playlistName)

    @Test
    fun `playlistAppendNotice - ADDED 报已加入`() {
        assertEquals(
            "已加入《歌单A》",
            playlistAppendNotice(outcome(PlaylistAppendResult.ADDED), "曲"),
        )
    }

    @Test
    fun `playlistAppendNotice - RESTORED 同已加入口径`() {
        assertEquals(
            "已加入《歌单A》",
            playlistAppendNotice(outcome(PlaylistAppendResult.RESTORED), "曲"),
        )
    }

    @Test
    fun `playlistAppendNotice - EXISTS 带曲名报已在`() {
        assertEquals(
            "「新曲」已在《歌单A》里",
            playlistAppendNotice(outcome(PlaylistAppendResult.EXISTS), "新曲"),
        )
    }

    @Test
    fun `playlistAppendNotice - NOT_FOUND 与 INVALID 归并失败`() {
        assertEquals(
            "加入歌单失败",
            playlistAppendNotice(outcome(PlaylistAppendResult.NOT_FOUND, ""), "曲"),
        )
        assertEquals(
            "加入歌单失败",
            playlistAppendNotice(outcome(PlaylistAppendResult.INVALID), "曲"),
        )
    }

    @Test
    fun `parseNeteaseSongIdInput 解析纯数字与网易云分享链接`() {
        assertEquals("186016", parseNeteaseSongIdInput("186016"))
        assertEquals("186016", parseNeteaseSongIdInput("https://music.163.com/#/song?id=186016"))
        assertEquals("186016", parseNeteaseSongIdInput("https://music.163.com/song?foo=1&id=186016&bar=2"))
        assertEquals("186016", parseNeteaseSongIdInput("https://music.163.com/song/186016"))
        assertNull(parseNeteaseSongIdInput("周杰伦 晴天"))
    }

    @Test
    fun `playlistCreateAndAppendNotice 与 playlistUpdateErrorMessage 文案映射`() {
        assertEquals(
            "已创建《深夜》并加入歌曲",
            playlistCreateAndAppendNotice(
                PlaylistCreateAndAppendOutcome(true, "local_pl_1", "深夜", false, PlaylistAppendResult.ADDED),
            ),
        )
        assertEquals(
            "已创建《深夜(2)》（重名已自动编号）并加入歌曲",
            playlistCreateAndAppendNotice(
                PlaylistCreateAndAppendOutcome(true, "local_pl_2", "深夜(2)", true, PlaylistAppendResult.ADDED),
            ),
        )
        assertEquals("请输入歌单名称", playlistCreateAndAppendNotice(PlaylistCreateAndAppendOutcome(false)))
        assertEquals("已存在同名歌单", playlistUpdateErrorMessage(PlaylistUpdateError.DUPLICATE_NAME))
        assertEquals("封面链接不受支持", playlistUpdateErrorMessage(PlaylistUpdateError.BAD_COVER))
    }
}
