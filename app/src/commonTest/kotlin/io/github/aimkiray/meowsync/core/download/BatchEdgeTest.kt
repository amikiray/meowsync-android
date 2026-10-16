package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadStates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * commonMain `decideBatchEdge` 批次沿转移矩阵钉测——android
 * `DownloadExecutorService` 批收口通知与 iOS `IosDownloadNotifier`
 * 对拍的同一判定面（iosTest `IosDownloadNotifierBatchTest` 同矩阵双钉）：
 *
 * - 0→N（活跃帧）：闩置位 + 批起点=nowMs + 权限臂；
 * - N→0（批收尾沿）：本批 `downloadedAt>=batchStartMs` 的 COMPLETED
 *   计数播报，历史完成不进分母；FAILED/PAUSED 混杂只计完成；
 * - 失败/暂停全灭归零面：无完成不播、闩复位；
 * - 冷启首帧豁免：闩未置的存量 COMPLETED 不播；
 * - 批间重臂：归零后再活跃批起点刷新，跨批不累计虚报；
 * - 归零沿幂等：闩复位后同帧重放不重播（STOP 与 collect 双路径兜底）。
 */
class BatchEdgeTest {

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
    fun `0 到 N 活跃帧置闩定批起点并臂权限`() {
        val d = decideBatchEdge(
            listOf(row(DownloadStates.RUNNING), row(DownloadStates.QUEUED)),
            sawActive = false, batchStartMs = 0, nowMs = 1_000,
        )
        assertTrue(d.sawActive)
        assertTrue(d.armAuth)
        assertEquals(1_000, d.batchStartMs)
        assertEquals(0, d.notifyDone)
    }

    @Test
    fun `N 到 0 批收尾沿播报本批完成数（历史完成不进分母）`() {
        val rows = listOf(
            row(DownloadStates.COMPLETED, downloadedAt = 900),   // 批前存量——不计
            row(DownloadStates.COMPLETED, downloadedAt = 1_100),
            row(DownloadStates.COMPLETED, downloadedAt = 1_200),
        )
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertFalse(d.sawActive)        // 闩复位
        assertFalse(d.armAuth)
        assertEquals(2, d.notifyDone)
        assertEquals(1_000, d.batchStartMs)
    }

    @Test
    fun `N 到 0 完成失败混杂只计本批 COMPLETED`() {
        val rows = listOf(
            row(DownloadStates.COMPLETED, downloadedAt = 1_100),
            row(DownloadStates.FAILED),
            row(DownloadStates.FAILED),
            row(DownloadStates.PAUSED),
        )
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertFalse(d.sawActive)
        assertEquals(1, d.notifyDone)
    }

    @Test
    fun `N→0 全灭归零面（FAILED PAUSED CANCELLED）无完成不播`() {
        val rows = listOf(
            row(DownloadStates.PAUSED),
            row(DownloadStates.FAILED),
            row(DownloadStates.CANCELLED),
            row(DownloadStates.COMPLETED, downloadedAt = 900),   // 批前存量——不计
        )
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertFalse(d.sawActive)
        assertEquals(0, d.notifyDone)
    }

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
    fun `批间重臂——归零后再活跃批起点刷新跨批不累计`() {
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
        // 第二批：再活跃→新批起点=新 nowMs（首批完成帧 1_100 < 2_000 不入下批分母）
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
    fun `归零沿幂等——闩复位后同帧重放不重播`() {
        // 收尾沿播报后闩已复位；STOP 兜底路径对同帧快照再判一次须不重复播报
        val rows = listOf(row(DownloadStates.COMPLETED, downloadedAt = 1_100))
        val edge = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_200)
        assertEquals(1, edge.notifyDone)
        val replay = decideBatchEdge(
            rows,
            sawActive = edge.sawActive, batchStartMs = edge.batchStartMs, nowMs = 1_300,
        )
        assertEquals(0, replay.notifyDone)
        assertFalse(replay.sawActive)
    }

    @Test
    fun `N-i downloadedAt 恰等于 batchStartMs 计入本批（判定含端点）`() {
        // `>=` 端点钉：与批起点同毫秒完成的行属本批——`<` 会漏掉同戳完成
        val rows = listOf(row(DownloadStates.COMPLETED, downloadedAt = 1_000))
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertFalse(d.sawActive)
        assertEquals(1, d.notifyDone)
    }

    @Test
    fun `downloadedAt 缺失的 COMPLETED 行不计入本批`() {
        val rows = listOf(row(DownloadStates.COMPLETED, downloadedAt = null))
        val d = decideBatchEdge(rows, sawActive = true, batchStartMs = 1_000, nowMs = 1_300)
        assertEquals(0, d.notifyDone)
    }

    @Test
    fun `活跃帧中再活跃帧不刷批起点（批内帧不打扰）`() {
        // 批中帧（闩已置）批起点保持首活跃帧时刻——批内不漂移
        val mid = decideBatchEdge(
            listOf(row(DownloadStates.RUNNING), row(DownloadStates.COMPLETED, downloadedAt = 1_050)),
            sawActive = true, batchStartMs = 1_000, nowMs = 1_500,
        )
        assertTrue(mid.sawActive)
        assertEquals(1_000, mid.batchStartMs)   // 不刷成 1_500
        assertEquals(0, mid.notifyDone)
    }
}
