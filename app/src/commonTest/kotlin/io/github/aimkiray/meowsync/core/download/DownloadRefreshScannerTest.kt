package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `DownloadRefreshScanner` 纯函数钉测——`scanCandidates` 候选过滤与
 * `isStaleBinding` 过期判据（同文件 internal 直测）。
 * 扫描循环（节奏/429/单飞/现值复检）见 androidUnitTest
 * `DownloadRefreshScannerLoopTest`——真 `TrackDownloadManager` 装配依赖
 * 平台件（PlatformFile 根目录/KeyValueStore），commonTest 不可构造。
 */
class DownloadRefreshScannerTest {

    private fun track(id: String) = Track(id = id, name = "t-$id")

    private fun row(
        id: String,
        state: DownloadState,
        downloadedAt: Long? = 1_000L,
    ) = DownloadEntity(
        trackId = id, playlistId = null, state = state, progress = 1f,
        filePath = null, bytes = 0, totalBytes = null,
        coverPath = null, lyricsPath = null,
        downloadedAt = downloadedAt, error = null, updatedAt = 1,
    )

    private fun hit(updatedAt: String?) =
        UnlockManualHit(source = "youtube", mediaId = "dQw4w9WgXcQ", updatedAt = updatedAt)

    // ── scanCandidates ──

    @Test
    fun `候选过滤 - bv_ yt_ qq_ COMPLETED 行入候选 收单集外仍滤除`() {
        // T17：换源闸换口 isUnlockManualTrackId（服务端 UNLOCK_MANUAL_TRACK_RES
        // 镜像）——qq_/bv_/yt_ 自有源曲可手动绑定，陈旧工件同该重下，故入
        // 「检查音源更新」候选；形不达收单集的前缀串与 file_/mix_/ext_ 仍滤除
        val ids = listOf(
            "123",
            "qq_004b3F0m0YgHhD",
            "bv_BV1xx411c7mD",
            "bv_BV1xx411c7mD_p2",
            "yt_dQw4w9WgXcQ",
            "qq_0034abc",            // songmid 不足 10 位——收单集拒
            "yt_dQw4w9WgXc",         // videoId 非 11 位——拒
            "file_a/b.mp3",          // 自有源无绑定概念——服务端同拒
            "mix_9",
            "ext_9",
        )
        val rows = ids.associate { it to row(it, DownloadState.COMPLETED) }
        val out = scanCandidates(ids.map(::track), rows)
        assertEquals(
            listOf(
                "123",
                "qq_004b3F0m0YgHhD",
                "bv_BV1xx411c7mD",
                "bv_BV1xx411c7mD_p2",
                "yt_dQw4w9WgXcQ",
            ),
            out.map { it.id },
        )
    }

    @Test
    fun `候选过滤 - 仅 COMPLETED 行入选`() {
        val ids = listOf("1", "2", "3", "4", "5")
        val rows = mapOf(
            "1" to row("1", DownloadState.COMPLETED),
            "2" to row("2", DownloadState.QUEUED),
            "3" to row("3", DownloadState.RUNNING),
            "4" to row("4", DownloadState.PAUSED),
            "5" to row("5", DownloadState.FAILED),
        )
        assertEquals(listOf("1"), scanCandidates(ids.map(::track), rows).map { it.id })
    }

    @Test
    fun `候选过滤 - 无下载行排除`() {
        assertEquals(
            emptyList(),
            scanCandidates(listOf(track("123")), emptyMap()).map { it.id },
        )
    }

    @Test
    fun `候选过滤 - distinctBy 同曲多入列只扫一次`() {
        val rows = mapOf("123" to row("123", DownloadState.COMPLETED))
        val out = scanCandidates(listOf(track("123"), track("123"), track("456")), rows)
        assertEquals(listOf("123"), out.map { it.id })
    }

    // ── isStaleBinding ──

    private val nowMs = 1_775_001_600_000L    // 2026-04-01 00:00:00Z

    @Test
    fun `过期 - updatedAt 晚于 downloadedAt`() {
        assertTrue(isStaleBinding(hit("2026-03-01 00:00:00"), row("1", DownloadState.COMPLETED, downloadedAt = 1_000L), nowMs))
    }

    @Test
    fun `不过期 - updatedAt 等于或早于 downloadedAt`() {
        // 同戳（1s 边）不判过期——spec：boundAt > downloadedAt 严格大于
        assertFalse(isStaleBinding(hit("1970-01-01 00:00:01"), row("1", DownloadState.COMPLETED, downloadedAt = 1_000L), nowMs))
        assertFalse(isStaleBinding(hit("1970-01-01 00:00:00"), row("1", DownloadState.COMPLETED, downloadedAt = 1_000L), nowMs))
    }

    @Test
    fun `不过期 - updatedAt 解析失败`() {
        assertFalse(isStaleBinding(hit("garbage"), row("1", DownloadState.COMPLETED), nowMs))
        assertFalse(isStaleBinding(hit(null), row("1", DownloadState.COMPLETED), nowMs))
        assertFalse(isStaleBinding(hit("2026/03/01"), row("1", DownloadState.COMPLETED), nowMs))
    }

    @Test
    fun `不过期 - 未来戳超 now 加 5min 防御窗`() {
        // now+6min 的戳 = 服务端钟疯快——按不可判定跳过
        val futureMs = nowMs + 6L * 60 * 1000
        val futureText = "2026-04-01 00:06:00"
        assertEquals(futureMs, io.github.aimkiray.meowsync.core.util.sqliteUtcMs(futureText))
        assertFalse(isStaleBinding(hit(futureText), row("1", DownloadState.COMPLETED, downloadedAt = 1_000L), nowMs))
        // 窗内（+4min）仍正常判过期
        assertTrue(isStaleBinding(hit("2026-04-01 00:04:00"), row("1", DownloadState.COMPLETED, downloadedAt = 1_000L), nowMs))
    }

    @Test
    fun `过期 - downloadedAt null 异常行按 0 比`() {
        assertTrue(
            isStaleBinding(hit("2026-03-01 00:00:00"), row("1", DownloadState.COMPLETED, downloadedAt = null), nowMs),
        )
    }
}
