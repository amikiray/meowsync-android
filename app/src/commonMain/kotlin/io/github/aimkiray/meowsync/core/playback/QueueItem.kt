package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track

/**
 * §9.1 队列条目。`queueId` 实例唯一（同 track 多次入队不混淆）；
 * `seq` 单调插入序列号——unshuffle = `items.sortedBy(seq)`（§9.2）。
 */
data class QueueItem(
    val queueId: Long,
    val seq: Long,
    val track: Track,
    val source: QueueSource,
    val failedReason: String? = null,
)
