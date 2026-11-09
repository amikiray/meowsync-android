package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * §9.6 队列快照——`queue_snapshot` 表单行 `json` 载荷。
 * `track` 为完整序列化（恢复后无需网络即可重建 MediaItem）。
 */
@Serializable
data class QueueSnapshot(
    // version 强制落盘：全局 encodeDefaults=false 会吞掉=VERSION 的默认值——
    // 不落盘则解码恒回填默认，restoreSnapshot 的版本闸形同虚设（异版本载荷
    // 无法识别）。字段级 @EncodeDefault 不改 JsonUtil 全局策略。
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val version: Int = VERSION,
    val savedAt: Long,
    val items: List<SnapshotItem>,
    val currentIndex: Int,
    val nextUpCount: Int,
    val order: PlaybackOrder = PlaybackOrder.LINEAR,
    // F1 向后兼容载荷：仍随快照落盘，但恢复时被 settings 偏好覆盖——
    // loopMode 真源 = `settings.loopMode`（校准在 `QueueManager.restoreSnapshot`
    // 锁外预读 + 锁内填充完成），勿以本字段推断用户模式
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
