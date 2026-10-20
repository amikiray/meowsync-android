package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState

/**
 * 批次收尾沿判定（纯函数，双端共用）——自 iosMain `IosDownloadNotifier`
 * 平移 commonMain：android `DownloadExecutorService` 批次收口通知与
 * iOS `IosDownloadNotifier` 对拍同一判定矩阵（iosTest/commonTest 双钉）。
 */

/**
 * `onRows` 批次沿判定结果（n7 纯函数产物——三态：活跃中/归零播报/归零不播）：
 * - [sawActive]/[batchStartMs]：新闩值与批起点回写宿主字段；
 * - [armAuth]：活跃帧到达→权限申请时机（宿主侧一次门收口；android 侧
 *   POST_NOTIFICATIONS 由 MainActivity 会话路径申请，本臂仅 iOS 消费）；
 * - [notifyDone]>0：本批完成数→播报。
 */
internal data class BatchEdgeDecision(
    val sawActive: Boolean,
    val batchStartMs: Long,
    val armAuth: Boolean,
    val notifyDone: Int,
)

/**
 * `observeAll` 行帧→批次沿判定（纯函数，iosTest 钉三态）：
 * - 活跃帧（RUNNING/QUEUED>0）：闩置位、首活跃帧定批起点=nowMs（批间
 *   重臂——再活跃时批起点刷新，跨批不累计虚报）、权限臂置位；
 * - 归零帧且闩未置（冷启首帧/杀进程前批已完成的存量展示）：不播；
 * - 归零帧且闩已置（批收尾沿）：计本批完成（`downloadedAt>=batchStartMs`
 *   的 COMPLETED——历史完成不进分母）→ >0 播报、=0 不播
 *   （PAUSED/FAILED 归零面——取消语义=物理删行，无 CANCELLED 行态）。
 */
internal fun decideBatchEdge(
    rows: List<DownloadEntity>,
    sawActive: Boolean,
    batchStartMs: Long,
    nowMs: Long,
): BatchEdgeDecision {
    val active = rows.count {
        it.state == DownloadState.RUNNING || it.state == DownloadState.QUEUED
    }
    if (active > 0) {
        return BatchEdgeDecision(
            sawActive = true,
            batchStartMs = if (sawActive) batchStartMs else nowMs,
            armAuth = true,
            notifyDone = 0,
        )
    }
    if (!sawActive) {
        return BatchEdgeDecision(
            sawActive = false,
            batchStartMs = batchStartMs,
            armAuth = false,
            notifyDone = 0,
        )
    }
    val done = rows.count {
        it.state == DownloadState.COMPLETED &&
            (it.downloadedAt ?: Long.MIN_VALUE) >= batchStartMs
    }
    return BatchEdgeDecision(
        sawActive = false,
        batchStartMs = batchStartMs,
        armAuth = false,
        notifyDone = done,
    )
}
