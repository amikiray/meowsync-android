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
     * 返回新 items（播放序）；调用方置 `currentIndex := 0`，`nextUpIds` 不变
     *（身份集合即事实源——成员身份不随重排改变，见 [anchorNextUp]）。
     */
    fun shuffledOrder(
        items: List<QueueItem>,
        currentIndex: Int,
        nextUpIds: Set<Long>,
        random: Random = Random.Default,
    ): List<QueueItem> {
        val current = items.getOrNull(currentIndex) ?: return items
        val nextUpItems = items.filter { it.queueId != current.queueId && it.queueId in nextUpIds }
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
     * 调用方的 `nextUpIds` 字段即本集合本身——仅按 `seq` 还原会把后插入的
     * NextUp 推到队尾，成员窗口不变式须由本锚定重建。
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
     * B1 产品决策「ENDED/队尾之后回哪首」单源——回落点 = **队首 index 0**
     * （整队从头重播），非平台默认的当前项/尾曲原地重播。
     *
     * 双守卫皆为**调用端现状口径的显式参数**（各端判据形状不一，函数不替
     * 调用方裁决）：
     * - `replayAllowed`：回落许可——播放端 ENDED 检出（ExoPlayer
     *   `Player.STATE_ENDED` / `IosQueuePlayer.ended` 位 /
     *   `QueuePlayer.STATE_ENDED`）；锁屏 next 钮的「队尾回卷许可」同位传入
     *   `loopMode != LoopMode.NONE`（与 [skipTarget] 模回卷同决策源）。
     * - `hasCurrent`：存在可回落的当前队列——ExoPlayer `mediaItemCount > 0` /
     *   `IosQueuePlayer` `logicalIndex in slots.indices` /
     *   `QueuePlayer.currentIndex >= 0`；锁屏 enablement 恒传 true
     *   （不查队列非空——旧语义逐字保留）。
     *
     * 双双成立 → 回落点 0；否则 null（调用方跳过回落直接播/禁用）。
     */
    fun endedReplayIndex(replayAllowed: Boolean, hasCurrent: Boolean): Int? =
        if (replayAllowed && hasCurrent) 0 else null

    /**
     * ENDED 检出的播放意图裁决（§8.8）：自然播完 → 清 `shouldBePlaying`
     *（播完留 pWR=true 是平台事实而非意图，防 detach→attach 对播完队列回放
     * 陈旧意图）；**失败派生 ENDED** → 保留——失败≠播完，`retryCurrent`
     * 退避重试的意图门与失败跳曲后续播意图都靠记账位存活。
     *
     * `endedIsFailure` 由 `QueuePlayer` 平台实现供——iOS `IosQueuePlayer`
     * 失败槽面（`slot.failed` / 物化项 `status==Failed` 即 ENDED 同派生源），
     * android 恒 false（media3 错误落 IDLE 不产 ENDED 派生）。
     */
    fun clearsPlayIntentOnEnded(playbackState: Int, endedIsFailure: Boolean): Boolean =
        playbackState == QueuePlayer.STATE_ENDED && !endedIsFailure

    /**
     * §9.4 拖动后的 NextUp 重算（集合语义——旧 `±1` 边界算术的身份表达）：
     * 边界 = `currentIndex + nextUpIds.size`（NextUp 末位下标）。
     * 拖出边界 → 集合 `-` 被拖成员；拖入边界 → 集合 `+` 被拖成员；
     * 同侧移动 → 集合不变。与旧计数语义逐位等价——窗口不变式下成员集
     * 恰为 `items[currentIndex+1 .. currentIndex+size]`，拖出/拖入的
     * 成员增减即 `size∓1`/`±1`。
     */
    fun nextUpIdsAfterMove(
        currentIndex: Int,
        nextUpIds: Set<Long>,
        fromIndex: Int,
        toIndex: Int,
        movedQueueId: Long,
    ): Set<Long> {
        val boundary = currentIndex + nextUpIds.size      // NextUp 末位下标
        val fromInside = fromIndex <= boundary
        val toInside = toIndex <= boundary
        return when {
            fromInside && !toInside -> nextUpIds - movedQueueId
            !fromInside && toInside -> nextUpIds + movedQueueId
            else -> nextUpIds
        }
    }

    /**
     * §9.4 `removeQueueItem` 后的下标/NextUp 重算（集合语义）：
     * - 移除前项 → currentIndex--
     * - 移除当前项 → ExoPlayer 自动接下一项（下标不变指向原下一项；移除队尾则夹到末位）；
     *   原 NextUp 头被提升为 current → 集合 `-` 提升项 queueId
     * - 移除成员 → 集合 `-` 被删成员 queueId
     * （非成员 `queueId` 的 `-` 运算是幂等 no-op——旧「窗口内才 −1」的
     *   位置判据收敛为身份判据，窗口不变式下逐位等价）
     *
     * @param promotedQueueId 仅当 `removedIndex == currentIndex` 且移除后同
     *   下标存在后继项时为该后继项（= 被提升为 current 的原 NextUp 头）的
     *   `queueId`；否则 null
     * @return (newCurrentIndex, newNextUpIds)；newSize = 移除后的 items.size
     */
    fun afterRemove(
        removedIndex: Int,
        currentIndex: Int,
        nextUpIds: Set<Long>,
        removedQueueId: Long,
        promotedQueueId: Long?,
        newSize: Int,
    ): Pair<Int, Set<Long>> {
        val newIndex = when {
            removedIndex < currentIndex -> currentIndex - 1
            else -> min(currentIndex, newSize - 1)
        }
        var ids = nextUpIds - removedQueueId
        if (promotedQueueId != null) ids = ids - promotedQueueId
        return newIndex to ids
    }
}
