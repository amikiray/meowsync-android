package io.github.aimkiray.meowsync.feature.downloads

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadStates
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.UnplayableReason
import io.github.aimkiray.meowsync.feature.player.failedReasonLabel
import kotlinx.serialization.json.JsonPrimitive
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
        title: String = "",
        artist: String = "",
        durationMs: Long = 0,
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
        title = title,
        artist = artist,
        durationMs = durationMs,
    )

    private val track = Track(
        id = "33894312",
        name = "晴天",
        ar = listOf(Artist(name = "周杰伦")),
    )

    @Test
    fun `row uses track name and artists when registry hit`() {
        // totalBytes 非空 → RUNNING 进度走 0..1 夹取（null 则落 -1f 不定态哨兵，S10）
        val row = entity(
            DownloadStates.RUNNING,
            progress = 0.4f,
            totalBytes = 10L * 1024 * 1024,
        ).toRowUi(track)
        assertEquals("晴天", row.title)
        assertEquals("周杰伦", row.subtitle)
        assertEquals("下载中", row.stateLabel)
        assertEquals(0.4f, row.progress, 0.001f)
        assertTrue(row.inFlight)
    }

    @Test
    fun `entity title and artist snapshot win over registry`() {
        // schema v2 快照列：冷启 registry 未暖也有据可渲；实体列非空时优先于 registry
        val row = entity(
            DownloadStates.COMPLETED,
            title = "七里香",
            artist = "周杰伦",
        ).toRowUi(track)
        assertEquals("七里香", row.title)
        assertEquals("周杰伦", row.subtitle)
    }

    @Test
    fun `entity title alone renders without registry`() {
        val row = entity(DownloadStates.QUEUED, title = "青花瓷").toRowUi(null)
        assertEquals("青花瓷", row.title)
        assertEquals("33894312", row.subtitle)
    }

    @Test
    fun `row falls back to trackId without registry hit`() {
        val row = entity(DownloadStates.QUEUED, playlistId = "srv_1").toRowUi(null)
        assertEquals("33894312", row.title)
        assertEquals("歌单：srv_1", row.subtitle)
    }

    @Test
    fun `durationMs snapshot wins over registry`() {
        // schema v3 快照列：冷启 registry 未暖也有据可播；非零实体列优先于 registry
        val row = entity(DownloadStates.COMPLETED, durationMs = 240_000)
            .toRowUi(track.copy(dt = 123_000))
        assertEquals(240_000L, row.durationMs)
    }

    @Test
    fun `durationMs falls back to registry when column is zero`() {
        // 迁移存量行 durationMs=0 → 回退 registry；registry 也缺 → 0（桩不补 dt）
        assertEquals(240_000L, entity(DownloadStates.COMPLETED).toRowUi(track.copy(dt = 240_000)).durationMs)
        assertEquals(0L, entity(DownloadStates.COMPLETED).toRowUi(track).durationMs)
        assertEquals(0L, entity(DownloadStates.COMPLETED).toRowUi(null).durationMs)
    }

    @Test
    fun `stubTrack hydrates name artists and duration`() {
        // DEF-02/05：registry miss 时行快照桩不再丢 ar/dt → 播放器/队列显示完整
        val row = entity(
            DownloadStates.COMPLETED,
            title = "雨爱",
            artist = "杨丞琳",
            durationMs = 252_000,
        ).toRowUi(null)
        val stub = row.stubTrack()
        assertEquals("33894312", stub.id)
        assertEquals("雨爱", stub.name)
        assertEquals("杨丞琳", stub.artistsText)
        assertEquals(252_000L, stub.durationMs)
    }

    @Test
    fun `stubTrack rejects non-artist subtitle fallbacks`() {
        // subtitle 兜底链的 "歌单：…"/trackId 非艺人——不入 ar，宁显「未知艺术家」
        val playlistRow = entity(DownloadStates.COMPLETED, playlistId = "srv_1").toRowUi(null)
        assertTrue(playlistRow.stubTrack().ar.isEmpty())
        assertEquals("未知艺术家", playlistRow.stubTrack().artistsText)
        val bareRow = entity(DownloadStates.COMPLETED).toRowUi(null)
        assertTrue(bareRow.stubTrack().ar.isEmpty())
        assertEquals(0L, bareRow.stubTrack().durationMs)
    }

    @Test
    fun `stubTrack uses raw artist column not subtitle fallback chain`() {
        // 漏档回归：行渲染时 registry 命中——ar 空但 al 有值 → subtitle 落 albumName
        // 档（渲染兜底链不动，仍显专辑名）；点击播放时 registry 已 miss → 桩只认
        // entity.artist 原始列，专辑名不再漏进 ar 被标成艺人
        val albumOnlyTrack = track.copy(ar = emptyList(), al = JsonPrimitive("叶惠美"))
        val row = entity(DownloadStates.COMPLETED, title = "晴天").toRowUi(albumOnlyTrack)
        assertEquals("叶惠美", row.subtitle)              // subtitle 渲染兜底链保持原样
        assertEquals("", row.artist)                      // artist 原始列 = entity.artist
        assertTrue(row.stubTrack().ar.isEmpty())

        // artist 原始列非空才入 ar——与 subtitle 走到哪一档无关
        val artistRow = entity(DownloadStates.COMPLETED, artist = "周杰伦")
            .toRowUi(albumOnlyTrack)
        assertEquals("周杰伦", artistRow.artist)
        assertEquals("周杰伦", artistRow.stubTrack().artistsText)
    }

    // ── failedReasonLabel（§8.8 播放页错误带文案，feature/player 纯函数）──

    @Test
    fun `failedReasonLabel maps entire UnplayableReason family`() {
        assertEquals("仅试听片段", failedReasonLabel(UnplayableReason.TRIAL_ONLY.name))
        assertEquals("无可用音源", failedReasonLabel(UnplayableReason.UNLOCK_FAILED.name))
        assertEquals("曲目不存在", failedReasonLabel(UnplayableReason.NOT_FOUND.name))
        assertEquals("VIP 曲目暂不可播", failedReasonLabel(UnplayableReason.VIP.name))
        assertEquals("离线且未下载", failedReasonLabel(UnplayableReason.NO_NETWORK_LOCAL_ONLY.name))
        assertEquals("不支持的曲目", failedReasonLabel(UnplayableReason.UNSUPPORTED_ID.name))
        assertEquals("未配置服务器", failedReasonLabel(UnplayableReason.SERVER_NOT_CONFIGURED.name))
        assertEquals("音源地址异常", failedReasonLabel(UnplayableReason.MALFORMED_URL.name))
        // 枚举扩充成员时本断言迫使显式补映射行——不落 else 裸名透出
        assertEquals(8, UnplayableReason.entries.size)
    }

    @Test
    fun `failedReasonLabel handles http unknown and passthrough`() {
        assertEquals("服务器错误（404）", failedReasonLabel("HTTP_404"))
        assertEquals("服务器错误（500）", failedReasonLabel("HTTP_500"))
        assertEquals("播放失败", failedReasonLabel("UNKNOWN"))
        // 未知码/非数字 HTTP 后缀保守原文透出，不臆造文案
        assertEquals("SOMETHING_NEW", failedReasonLabel("SOMETHING_NEW"))
        assertEquals("HTTP_abc", failedReasonLabel("HTTP_abc"))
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
    fun `io and generic error codes stay distinct`() {
        assertEquals("写入失败：ENOSPC", errorLabel("IO:ENOSPC"))
        assertEquals("下载失败：socket closed", errorLabel("ERR:socket closed"))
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
        // 有总长（totalBytes 非空）的 RUNNING 仍走 0..1 夹取
        val row = entity(
            DownloadStates.RUNNING,
            progress = 1.7f,
            totalBytes = 10L * 1024 * 1024,
        ).toRowUi(track)
        assertEquals(1f, row.progress, 0.001f)
        // 负进度同理夹取
        assertEquals(
            0f,
            entity(
                DownloadStates.RUNNING,
                progress = -0.5f,
                totalBytes = 1024,
            ).toRowUi(track).progress,
            0.001f,
        )
    }

    @Test
    fun `running without total bytes exposes -1 indeterminate sentinel`() {
        // S10：服务端未给总长（totalBytes=null）——进度不可夹取，-1f 交 UI
        // 渲染不定态扫描（PixelProgressBar 对负值走扫描态）
        val row = entity(DownloadStates.RUNNING, progress = 0.42f).toRowUi(track)
        assertEquals(-1f, row.progress, 0.001f)
        assertTrue(row.inFlight)
    }

    @Test
    fun `queued and paused keep bounded progress even without total bytes`() {
        // S10：-1f 哨兵仅限 RUNNING——QUEUED/PAUSED 无总长仍 0..1 有界
        assertEquals(
            0.42f,
            entity(DownloadStates.QUEUED, progress = 0.42f).toRowUi(track).progress,
            0.001f,
        )
        assertEquals(
            1f,
            entity(DownloadStates.PAUSED, progress = 1.7f).toRowUi(track).progress,
            0.001f,
        )
        assertEquals(
            0f,
            entity(DownloadStates.PAUSED, progress = -0.5f).toRowUi(track).progress,
            0.001f,
        )
    }

    // ── S6：COMPLETED 副工件备注不走红字错误槽 ──

    @Test
    fun `completed sidecar note lands in noteText not errorText`() {
        // COMPLETED 行 error 列装副工件备注（cover:*/lrc:*）——低度 noteText，
        // 不占 errorText 红字槽
        val row = entity(DownloadStates.COMPLETED, error = "cover:rename").toRowUi(track)
        assertNull(row.errorText)
        assertEquals("封面未保存", row.noteText)

        // 多段备注 `;` 分隔 → 「 · 」并置
        val dual = entity(DownloadStates.COMPLETED, error = "cover:io;lrc:net").toRowUi(track)
        assertNull(dual.errorText)
        assertEquals("封面未保存 · 歌词未保存", dual.noteText)

        // 非 COMPLETED 态不产 noteText
        assertNull(
            entity(DownloadStates.FAILED, error = "cover:rename").toRowUi(track).noteText,
        )
        // COMPLETED 无 error 列 → noteText 也为 null
        assertNull(entity(DownloadStates.COMPLETED).toRowUi(track).noteText)
    }

    @Test
    fun `failed and paused rows still use the error slot`() {
        val paused = entity(DownloadStates.PAUSED, error = TrackDownloadManager.ERR_NETWORK)
            .toRowUi(track)
        assertEquals("网络断开，恢复后自动继续", paused.errorText)
        assertNull(paused.noteText)
        val failed = entity(DownloadStates.FAILED, error = "HTTP_500").toRowUi(track)
        assertEquals("服务器错误（500）", failed.errorText)
        assertNull(failed.noteText)
    }

    // ── S7：UNPLAYABLE:* 码中文归因 + 空后缀不产畸形文案 ──

    @Test
    fun `unplayable error codes map to readable chinese`() {
        assertEquals(
            "曲目不可播放（仅试听片段）",
            errorLabel("UNPLAYABLE:TRIAL_ONLY"),
        )
        assertEquals(
            "曲目不可播放（无可用音源）",
            errorLabel("UNPLAYABLE:UNLOCK_FAILED"),
        )
        assertEquals(
            "曲目不可播放（曲目不存在）",
            errorLabel("UNPLAYABLE:NOT_FOUND"),
        )
        assertEquals(
            "曲目不可播放（未配置服务器）",
            errorLabel("UNPLAYABLE:NO_SERVER_URL"),
        )
        assertEquals(
            "曲目不可播放（不支持的曲目）",
            errorLabel("UNPLAYABLE:UNSUPPORTED_ID"),
        )
        assertEquals(
            "曲目不可播放（音源地址异常）",
            errorLabel("UNPLAYABLE:BAD_URL"),
        )
    }

    @Test
    fun `unplayable unknown or empty suffix stays clean`() {
        // 未知码 → 通用文案无悬挂括号；空后缀（UNPLAYABLE: 结尾）同样不落 `（）`
        assertEquals("曲目不可播放", errorLabel("UNPLAYABLE:WUT"))
        assertEquals("曲目不可播放", errorLabel("UNPLAYABLE:"))
        // HTTP_/IO:/ERR: 空后缀同理不产畸形尾段
        assertEquals("服务器错误", errorLabel("HTTP_"))
        assertEquals("写入失败", errorLabel("IO:"))
        assertEquals("下载失败", errorLabel("ERR:"))
        // 行级端到端：FAILED + UNPLAYABLE 归因进 errorText
        val row = entity(DownloadStates.FAILED, error = "UNPLAYABLE:UNLOCK_FAILED")
            .toRowUi(track)
        assertEquals("曲目不可播放（无可用音源）", row.errorText)
    }

    @Test
    fun `unplayableReasonLabel covers download reason family`() {
        // 下载域私有码 BAD_URL 对位播放侧 MALFORMED_URL 文案
        assertEquals("音源地址异常", unplayableReasonLabel("BAD_URL"))
        assertEquals("未配置服务器", unplayableReasonLabel("NO_SERVER_URL"))
        assertNull(unplayableReasonLabel("WHATEVER"))
    }

    // ── S23：空白专辑名不落空白副标题 ──

    @Test
    fun `blank album name falls through subtitle chain`() {
        // albumName 归一器可能返回空白串——takeIf 挡掉再走 playlistId/trackId 兜底
        val blankAlbum = track.copy(ar = emptyList(), al = JsonPrimitive(""))
        assertEquals(
            "歌单：srv_9",
            entity(DownloadStates.COMPLETED, playlistId = "srv_9")
                .toRowUi(blankAlbum).subtitle,
        )
        assertEquals(
            "33894312",
            entity(DownloadStates.COMPLETED).toRowUi(blankAlbum).subtitle,
        )
        // 非空专辑名照旧落专辑档
        assertEquals(
            "叶惠美",
            entity(DownloadStates.COMPLETED)
                .toRowUi(track.copy(ar = emptyList(), al = JsonPrimitive("叶惠美"))).subtitle,
        )
    }

    @Test
    fun `formatBytes normalizes negative bytes`() {
        // 异常计数/迁移脏值的负字节不产 "-x B" 怪文案
        assertEquals("0 B", formatBytes(-5))
        assertEquals("0 B", formatBytes(-1L shl 40))
    }
}
