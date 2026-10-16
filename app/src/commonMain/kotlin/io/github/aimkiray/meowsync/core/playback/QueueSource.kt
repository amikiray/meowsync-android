package io.github.aimkiray.meowsync.core.playback

import kotlinx.serialization.Serializable

/** §9.1 队列条目来源类型 */
enum class QueueItemSourceType { PLAYLIST, ALBUM, ARTIST, SEARCH, QUEUE, HISTORY, SINGLE }

/**
 * §9.1 队列/条目来源标记（"来自歌单 xx"）。
 * `@Serializable`：随 `QueueSnapshot` 落盘（§9.6）。
 */
@Serializable
data class QueueSource(val type: QueueItemSourceType, val id: String?, val name: String)
