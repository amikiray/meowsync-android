package io.github.aimkiray.meowsync.feature.downloads

import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.download.EnqueueResult
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueSource
import kotlinx.coroutines.CancellationException

/**
 * 下载域共享纯函数（S5/S18 修复落地；JVM 可测）。
 *
 * [downloadStateNotice] 原居 `PlaylistViewModel` 文件尾——Search/History/Queue/
 * Player 的下载按钮同口径复用，迁至本文件统一维护；
 * [downloadSourcePlaylistId] 收口「队列来源 → 下载 playlistId」映射：
 * SINGLE 源的 id 是 trackId（下载行 playlistId 会被污染成单曲 id），
 * SEARCH/HISTORY/QUEUE 亦非歌单上下文——只有真列表源才登记 playlistId
 *（DownloadsEntity.playlistId 是 archives「已下载 x」徽标的 join 键）。
 */

/**
 * 入队前状态感知文案（对齐 PlayerViewModel.download 的判定与文案口径）：
 * 全曲已下载 →「已下载」；全曲在队/下载中/已暂停 →「已在下载队列中」；
 * 其余（含混合态/未下载）→ null，调用方入队并报「已加入下载队列」。
 */
internal fun downloadStateNotice(
    states: Map<String, DownloadState>,
    trackIds: List<String>,
): String? = when {
    trackIds.isNotEmpty() && trackIds.all { states[it] == DownloadState.COMPLETED } ->
        "已下载"
    trackIds.isNotEmpty() && trackIds.all {
        states[it] == DownloadState.QUEUED ||
            states[it] == DownloadState.RUNNING ||
            states[it] == DownloadState.PAUSED
    } -> "已在下载队列中"
    else -> null
}

/**
 * F2：单曲入队结果 → 提示文案（Queue/History/Search/Player 单曲入口同
 * 口径）——与 [downloadStateNotice] 的旧早退文案逐条对拍；区别在判读
 * 源：本映射由引擎同事务判后回传，幽灵 COMPLETED 行（行在件亡）回传
 * `ENQUEUED` 走自愈，而非「已下载」早退。`EnqueueResult.FAILED` 为入队
 * 路径异常兜底（manager 已记日志）。
 */
internal fun enqueueResultNotice(result: EnqueueResult): String = when (result) {
    EnqueueResult.ENQUEUED -> "已加入下载队列"
    EnqueueResult.ALREADY_DOWNLOADED -> "已下载"
    EnqueueResult.ALREADY_QUEUED, EnqueueResult.PAUSED -> "已在下载队列中"
    // SKIPPED 仅 redownload(requireStates=) 锁内守卫产出——enqueue 路径
    // 不可达，防御归通用兜底文案
    EnqueueResult.SKIPPED, EnqueueResult.FAILED -> "操作失败，请重试"
}

/**
 * 队列来源 → 应登记的 `DownloadEntity.playlistId`（S18）：
 * 仅 PLAYLIST/ALBUM/ARTIST 等列表形来源的 `source.id` 是歌单/专辑上下文；
 * SINGLE 的 id 是 trackId、SEARCH/HISTORY/QUEUE 不是列表——一律归 null，
 * 防下载行 playlistId 被单曲 id/空串污染。
 */
internal fun downloadSourcePlaylistId(source: QueueSource?): String? = when (source?.type) {
    QueueItemSourceType.PLAYLIST,
    QueueItemSourceType.ALBUM,
    QueueItemSourceType.ARTIST,
    -> source.id?.takeIf { it.isNotBlank() }
    else -> null
}

/** A missing download is a no-op; storage failures must not look like successful deletion. */
internal suspend fun TrackDownloadManager.removeDownloadsWithNotice(
    trackIds: Collection<String>,
    notice: (String) -> Unit,
): Int? = try {
    removeDownloads(trackIds)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    notice("删除下载失败，请重试")
    null
}
