package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadStates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `decideBatchEdge`（n7 抽出的 `IosDownloadNotifier.onRows` 批次沿判定
 * 纯函数）三态钉死——冷启豁免/批间重臂/无完成不播：
 *
 * - 冷启首帧豁免：未见活跃闩未置→存量 COMPLETED 行不播报；
 * - 活跃帧：闩置位+首帧批起点=nowMs+权限臂；
 * - 批收尾沿：本批 `downloadedAt>=batchStartMs` 的 COMPLETED 计数播报，
 *   历史完成不进分母；
 * - PAUSED/FAILED/CANCELLED 归零面：无完成不播报、闩复位；
 * - 批间重臂：归零后再活跃→批起点刷新，跨批不累计虚报。
 */
class IosDownloadNotifierBatchTest {

    private var seq = 0

    private fun row(state: String, downloadedAt: Long? = null) = DownloadEntity(
        trackId = "t${seq++}",
        playlistId = null,
        state = state,
        progress = 0f,
        filePath = null,
        bytes = 0,
        totalBytes = null,
        coverPath = null,
        lyricsPath = null,
        downloadedAt = downloadedAt,
        error = null,
        updatedAt = 0,
    )

    @Test
    fun `冷启首帧存量完成不播（未见过活跃豁免）`() {
        val rows = listOf(
            row(DownloadStates.COMPLETED, downloadedAt = 500),
            row(DownloadStates.COMPLETED, downloadedAt = 600),
        )
        val d = decideBatchEdge(rows, sawActive = false, batchStartMs = 0, nowMs = 1_000)
        assertFalse(d.sawActive)
        assertFalse(d.armAuth)
        assertEquals(0, d.notifyDone)
    }

    @Test
    fun `活跃帧置闩定批起点并臂权限`() {
        val rows = listOf(
            row(DownloadStates.RUNNING),
            row(DownloadStates.QUEUED),
        )
        val d = decideBatchEdge(rows, sawActive = false, batchStartMs = 0, nowMs = 1_000)
        assertTrue(d.sawActive)
        assertTrue(d.armAuth)
        assertEquals(1_000, d.batchStartMs)
        assertEquals(0, d.notifyDone)
    }

    @Test
    fun `批收尾沿播报本批完成数（历史完成不进分母）`() {
        val rows = listOf(
            row(DownloadStates.COMPLETED, downloadedAt = 900),   // 批前存量——不计
            row(DownloadStates.COMPLETED, downloadedAt = 1_100),
            row(DownloadStates.COMPLETED, downloadedAt = 1_200),
            row(DownloadStates.FAILED),
        )
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertFalse(d.sawActive)        // 闩复位
        assertFalse(d.armAuth)
        assertEquals(2, d.notifyDone)
    }

    @Test
    fun `批以暂停失败归零——无完成不播`() {
        val rows = listOf(
            row(DownloadStates.PAUSED),
            row(DownloadStates.FAILED),
            row(DownloadStates.COMPLETED, downloadedAt = 900),   // 批前存量——不计
        )
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertFalse(d.sawActive)
        assertEquals(0, d.notifyDone)
    }

    @Test
    fun `批间重臂——归零后再活跃批起点刷新`() {
        // 第一批：活跃→归零（完成 1 首播报）
        val first = decideBatchEdge(
            listOf(row(DownloadStates.RUNNING)),
            sawActive = false, batchStartMs = 0, nowMs = 1_000,
        )
        assertEquals(1_000, first.batchStartMs)
        val edge = decideBatchEdge(
            listOf(row(DownloadStates.COMPLETED, downloadedAt = 1_100)),
            sawActive = first.sawActive, batchStartMs = first.batchStartMs, nowMs = 1_200,
        )
        assertEquals(1, edge.notifyDone)
        assertFalse(edge.sawActive)
        // 第二批：再活跃→新批起点=新 nowMs（首批完成帧时间 1_100 < 2_000 不入下批分母）
        val second = decideBatchEdge(
            listOf(row(DownloadStates.QUEUED)),
            sawActive = edge.sawActive, batchStartMs = edge.batchStartMs, nowMs = 2_000,
        )
        assertTrue(second.sawActive)
        assertEquals(2_000, second.batchStartMs)
        val edge2 = decideBatchEdge(
            listOf(
                row(DownloadStates.COMPLETED, downloadedAt = 1_100),   // 首批存量
                row(DownloadStates.COMPLETED, downloadedAt = 2_100),
            ),
            sawActive = second.sawActive, batchStartMs = second.batchStartMs, nowMs = 2_200,
        )
        assertEquals(1, edge2.notifyDone)   // 只计二批新增的 1 首——跨批不累计虚报
    }

    @Test
    fun `downloadedAt 缺失的 COMPLETED 行不计入本批`() {
        val rows = listOf(
            row(DownloadStates.COMPLETED, downloadedAt = null),
        )
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertEquals(0, d.notifyDone)
    }
}
