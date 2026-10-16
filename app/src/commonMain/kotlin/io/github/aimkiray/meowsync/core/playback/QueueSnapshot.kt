package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.serialization.Serializable

/**
 * §9.6 队列快照——`queue_snapshot` 表单行 `json` 载荷。
 * `track` 为完整序列化（恢复后无需网络即可重建 MediaItem）。
 */
@Serializable
data class QueueSnapshot(
    val version: Int = VERSION,
    val savedAt: Long,
    val items: List<SnapshotItem>,
    val currentIndex: Int,
    val nextUpCount: Int,
    val order: PlaybackOrder = PlaybackOrder.LINEAR,
    val loopMode: LoopMode = LoopMode.NONE,
    val source: QueueSource? = null,
    val positionMs: Long = 0,
) {
    @Serializable
    data class SnapshotItem(
        val queueId: Long,
        val seq: Long,
        val track: Track,
        val source: QueueSource,
    )

    companion object { const val VERSION = 1 }
}
