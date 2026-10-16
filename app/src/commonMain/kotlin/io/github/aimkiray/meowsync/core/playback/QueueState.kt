package io.github.aimkiray.meowsync.core.playback

/** §9.1 播放序：LINEAR=插入序；SHUFFLED=乱序后顺序（items 物理序即播放序） */
enum class PlaybackOrder { LINEAR, SHUFFLED }

/** §9.1 循环：NONE→REPEAT_MODE_OFF / ALL→REPEAT_MODE_ALL / ONE→REPEAT_MODE_ONE */
enum class LoopMode { NONE, ALL, ONE }

/**
 * §9.1 队列状态（唯一事实源）。`items` 是**有效播放序**——`items[i]` 即「第 i 个播的」，
 * ExoPlayer media item 列表与之一一对应（单一索引空间，`shuffleModeEnabled` 恒 false）。
 */
data class QueueState(
    val items: List<QueueItem> = emptyList(),
    val currentIndex: Int = -1,            // items 下标；空队列 -1
    val nextUpCount: Int = 0,              // NextUp 区段长度：items[currentIndex+1 .. +nextUpCount)
    val order: PlaybackOrder = PlaybackOrder.LINEAR,
    val loopMode: LoopMode = LoopMode.NONE,
    val source: QueueSource? = null,       // 队列创建来源
    val revision: Long = 0,                // 变更计数（UI 重组锚）
) {
    val previousCount: Int get() = currentIndex.coerceAtLeast(0)
    val current: QueueItem? get() = items.getOrNull(currentIndex)
    val nextUp: List<QueueItem>
        get() = items.subList(
            currentIndex + 1,
            (currentIndex + 1 + nextUpCount).coerceAtMost(items.size),
        )
    val mainQueue: List<QueueItem>
        get() = items.subList(
            (currentIndex + 1 + nextUpCount).coerceIn(0, items.size),
            items.size,
        )

    companion object { val EMPTY = QueueState() }
}
