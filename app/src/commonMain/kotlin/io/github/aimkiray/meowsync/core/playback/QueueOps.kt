package io.github.aimkiray.meowsync.core.playback

import kotlin.math.min
import kotlin.random.Random

/**
 * §9.4 队列语义纯函数集——全部 JVM 可测，不触 Android/Framework 类。
 * `QueueManager` 只做状态搬运与 `QueuePlayer` 调用，可判逻辑集中在此。
 */
object QueueOps {

    /** `skipByOffset` 结果：跳到指定播放序下标，或 seek 到当前曲尾让播放器自然结束 */
    sealed interface SkipTarget {
        data class Index(val index: Int) : SkipTarget
        data object ToEnd : SkipTarget
    }

    /**
     * §9.4 shuffle 开启：当前曲锚定播放序头、NextUp 区段紧随其后保序——
     * 与 Finamp `NextUpShuffleOrder` 语义一致（NextUp 是「紧接着播」承诺不打散），
     * 其余（previous+main）重排。
     * 返回新 items（播放序）；调用方置 `currentIndex := 0`，
     * `nextUpCount = NextUp 区段长度`（身份不变，见 [anchorNextUp]）。
     */
    fun shuffledOrder(
        items: List<QueueItem>,
        currentIndex: Int,
        nextUpCount: Int,
        random: Random = Random.Default,
    ): List<QueueItem> {
        val current = items.getOrNull(currentIndex) ?: return items
        val nextUpEnd = (currentIndex + 1 + nextUpCount).coerceAtMost(items.size)
        val nextUpItems = items.subList(currentIndex + 1, nextUpEnd)
        val rest = items.toMutableList().apply {
            remove(current)
            removeAll(nextUpItems.toSet())
        }
        return listOf(current) + nextUpItems + rest.shuffled(random)
    }

    /** shuffle 关闭：恢复插入序；返回新 items（调用方按 current.queueId 定新下标） */
    fun linearOrder(items: List<QueueItem>): List<QueueItem> = items.sortedBy { it.seq }

    /**
     * §9.4 整列重排后按 `queueId` 身份重新锚定 NextUp：`items` 中属于
     * `nextUpIds` 的条目必须仍**连续紧随**当前曲（NextUp 是「紧接着播」承诺，
     * 不随 previous/main 的重排散落到队尾）。previous/main 段保持入参相对序，
     * NextUp 段保持入参相对序并整体后移到当前曲之后。
     *
     * 调用方据此置 `nextUpCount = nextUpIds.size`——仅按 `seq` 还原会把后插入的
     * NextUp 推到队尾，旧 `nextUpCount` 便错误指向主队列曲目。
     *
     * `currentQueueId` 不在 `items` 中 → 原样返回（调用方兜底）。
     */
    fun anchorNextUp(
        items: List<QueueItem>,
        currentQueueId: Long,
        nextUpIds: Set<Long>,
    ): List<QueueItem> {
        val currentIndex = items.indexOfFirst { it.queueId == currentQueueId }
        if (currentIndex < 0) return items
        val current = items[currentIndex]
        val before = items.take(currentIndex).filterNot { it.queueId in nextUpIds }
        val after = items.drop(currentIndex + 1).filterNot { it.queueId in nextUpIds }
        val nextUp = items.filter { it.queueId != currentQueueId && it.queueId in nextUpIds }
        return before + current + nextUp + after
    }

    /**
     * §9.4 `skipByOffset` 边界语义：
     * - `target >= n`：loop NONE → `ToEnd`（seek 到曲尾自然结束，保事件链）；否则 `target %= n`
     * - `target < 0`：loop NONE → 0；否则模 wrap
     * size==0 或 currentIndex 越界 → null（调用方 no-op）
     */
    fun skipTarget(currentIndex: Int, offset: Int, size: Int, loopMode: LoopMode): SkipTarget? {
        if (size == 0 || currentIndex !in 0 until size) return null
        var target = currentIndex + offset
        if (target >= size) {
            if (loopMode == LoopMode.NONE) return SkipTarget.ToEnd
            target %= size
        }
        if (target < 0) {
            target = if (loopMode == LoopMode.NONE) 0 else ((target % size) + size) % size
        }
        return SkipTarget.Index(target)
    }

    /** §9.4 `moveQueueItem` 合法域：previous/current 禁拖，只允许未来区段 */
    fun moveInBounds(fromIndex: Int, toIndex: Int, currentIndex: Int, size: Int): Boolean =
        fromIndex in (currentIndex + 1) until size && toIndex in (currentIndex + 1) until size

    /**
     * §9.4 拖动后的 NextUp 重算：边界 = `currentIndex + nextUpCount`。
     * 拖入边界 → +1；拖出边界 → -1；同侧移动 → 不变。
     */
    fun nextUpCountAfterMove(
        currentIndex: Int,
        nextUpCount: Int,
        fromIndex: Int,
        toIndex: Int,
    ): Int {
        val boundary = currentIndex + nextUpCount        // NextUp 末位下标
        val fromInside = fromIndex <= boundary
        val toInside = toIndex <= boundary
        return when {
            fromInside && !toInside -> nextUpCount - 1
            !fromInside && toInside -> nextUpCount + 1
            else -> nextUpCount
        }.coerceAtLeast(0)
    }

    /**
     * §9.4 `removeQueueItem` 后的下标/NextUp 重算：
     * - 移除前项 → currentIndex--
     * - 移除当前项 → ExoPlayer 自动接下一项（下标不变指向原下一项；移除队尾则夹到末位）；
     *   原 NextUp 头被提升为 current → nextUpCount--
     * - 移除 NextUp 区段内项 → nextUpCount--
     *
     * @return (newCurrentIndex, newNextUpCount)；newSize = 移除后的 items.size
     */
    fun afterRemove(
        removedIndex: Int,
        currentIndex: Int,
        nextUpCount: Int,
        newSize: Int,
    ): Pair<Int, Int> {
        val newIndex = when {
            removedIndex < currentIndex -> currentIndex - 1
            else -> min(currentIndex, newSize - 1)
        }
        var nu = nextUpCount
        if (removedIndex in (currentIndex + 1)..(currentIndex + nextUpCount)) nu--
        if (removedIndex == currentIndex && removedIndex < newSize && nu > 0) nu--
        return newIndex to nu.coerceAtLeast(0)
    }
}
