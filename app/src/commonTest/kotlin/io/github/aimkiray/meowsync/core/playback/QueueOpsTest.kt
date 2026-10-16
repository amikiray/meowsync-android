package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §9.4 队列语义纯逻辑（`QueueOps` 全部判定面） */
class QueueOpsTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-1", "歌单")

    private fun item(queueId: Long, seq: Long = queueId) =
        QueueItem(queueId = queueId, seq = seq, track = Track(id = "t$queueId"), source = src)

    private fun items(n: Int) = (1..n).map { item(it.toLong(), it.toLong()) }

    // ── shuffle 开启（§9.4：current 锚定 0 位，NextUp 保序随头，其余重排）──

    @Test
    fun `shuffledOrder - 当前曲锚定 index0 且 NextUp 区段保序`() {
        val list = items(8)                                   // qid 1..8
        val result = QueueOps.shuffledOrder(list, currentIndex = 2, nextUpCount = 2, random = Random(7))
        assertEquals(8, result.size)
        assertEquals(3L, result[0].queueId)                   // items[2] 提升为播放序头
        assertEquals(listOf(4L, 5L), result.subList(1, 3).map { it.queueId })   // NextUp 不打散
        assertEquals(
            setOf(1L, 2L, 6L, 7L, 8L),
            result.subList(3, 8).map { it.queueId }.toSet(),  // previous+main 全体重排进尾段
        )
    }

    @Test
    fun `shuffledOrder - NextUp 为空时仅当前曲锚定`() {
        val list = items(5)
        val result = QueueOps.shuffledOrder(list, currentIndex = 0, nextUpCount = 0, random = Random(1))
        assertEquals(1L, result[0].queueId)
        assertEquals(list.toSet(), result.toSet())
    }

    @Test
    fun `shuffledOrder - currentIndex 越界原样返回`() {
        val list = items(3)
        assertEquals(list, QueueOps.shuffledOrder(list, -1, 0))
        assertEquals(list, QueueOps.shuffledOrder(list, 5, 0))
    }

    // ── shuffle 关闭：sortedBy(seq) 还原插入序 ──

    @Test
    fun `linearOrder - 按 seq 还原插入序`() {
        val list = listOf(item(1, seq = 30), item(2, seq = 10), item(3, seq = 20))
        assertEquals(listOf(2L, 3L, 1L), QueueOps.linearOrder(list).map { it.queueId })
    }

    // ── skipByOffset 四边界（§9.4）──

    @Test
    fun `skipTarget - 区内正常步进`() {
        assertEquals(
            QueueOps.SkipTarget.Index(2),
            QueueOps.skipTarget(currentIndex = 1, offset = 1, size = 3, loopMode = LoopMode.NONE),
        )
        assertEquals(
            QueueOps.SkipTarget.Index(0),
            QueueOps.skipTarget(currentIndex = 1, offset = -1, size = 3, loopMode = LoopMode.NONE),
        )
    }

    @Test
    fun `skipTarget - 尾部越界 loop NONE 走 seekToEnd hack`() {
        assertEquals(
            QueueOps.SkipTarget.ToEnd,
            QueueOps.skipTarget(currentIndex = 2, offset = 1, size = 3, loopMode = LoopMode.NONE),
        )
    }

    @Test
    fun `skipTarget - 尾部越界 loop ALL ONE 模回卷`() {
        assertEquals(
            QueueOps.SkipTarget.Index(0),
            QueueOps.skipTarget(2, 1, 3, LoopMode.ALL),
        )
        assertEquals(
            QueueOps.SkipTarget.Index(0),
            QueueOps.skipTarget(2, 1, 3, LoopMode.ONE),
        )
        // 越界更远同样模回卷
        assertEquals(
            QueueOps.SkipTarget.Index(1),
            QueueOps.skipTarget(2, 5, 3, LoopMode.ALL),
        )
    }

    @Test
    fun `skipTarget - 头部越界 NONE 夹到 0 否则模回卷`() {
        assertEquals(
            QueueOps.SkipTarget.Index(0),
            QueueOps.skipTarget(0, -1, 3, LoopMode.NONE),
        )
        assertEquals(
            QueueOps.SkipTarget.Index(2),
            QueueOps.skipTarget(0, -1, 3, LoopMode.ALL),
        )
        assertEquals(
            QueueOps.SkipTarget.Index(2),
            QueueOps.skipTarget(0, -1, 3, LoopMode.ONE),
        )
        // 大负偏移
        assertEquals(
            QueueOps.SkipTarget.Index(3),
            QueueOps.skipTarget(0, -7, 5, LoopMode.ALL),
        )
    }

    @Test
    fun `skipTarget - 空队列与越界 currentIndex 返回 null`() {
        assertNull(QueueOps.skipTarget(-1, 1, 0, LoopMode.ALL))
        assertNull(QueueOps.skipTarget(9, 1, 3, LoopMode.ALL))
    }

    // ── moveQueueItem 区间限制与 NextUp 边界重算（§9.4）──

    @Test
    fun `moveInBounds - 只允许未来区段拖动`() {
        // currentIndex=1, size=5 → 合法域 [2,4]
        assertTrue(QueueOps.moveInBounds(2, 4, currentIndex = 1, size = 5))
        assertTrue(QueueOps.moveInBounds(4, 2, currentIndex = 1, size = 5))
        assertFalse(QueueOps.moveInBounds(1, 3, currentIndex = 1, size = 5))   // 拖 current
        assertFalse(QueueOps.moveInBounds(0, 4, currentIndex = 1, size = 5))   // 拖 previous
        assertFalse(QueueOps.moveInBounds(3, 0, currentIndex = 1, size = 5))   // 拖到 previous
        assertFalse(QueueOps.moveInBounds(2, 5, currentIndex = 1, size = 5))   // 越界
    }

    @Test
    fun `nextUpCountAfterMove - 拖入拖出边界重算`() {
        // currentIndex=0, nextUpCount=2 → NextUp 占 [1,2]，boundary=2
        assertEquals(1, QueueOps.nextUpCountAfterMove(0, 2, fromIndex = 2, toIndex = 4)) // 拖出
        assertEquals(3, QueueOps.nextUpCountAfterMove(0, 2, fromIndex = 4, toIndex = 1)) // 拖入
        assertEquals(2, QueueOps.nextUpCountAfterMove(0, 2, fromIndex = 1, toIndex = 2)) // 区内
        assertEquals(2, QueueOps.nextUpCountAfterMove(0, 2, fromIndex = 3, toIndex = 4)) // 区外
        // 拖出到边界本身仍算区内（落到 NextUp 末位）
        assertEquals(2, QueueOps.nextUpCountAfterMove(0, 2, fromIndex = 1, toIndex = 2))
        assertEquals(0, QueueOps.nextUpCountAfterMove(0, 0, fromIndex = 2, toIndex = 1)) // 无 NextUp
    }

    // ── removeQueueItem 下标/NextUp 重算（§9.4）──

    @Test
    fun `afterRemove - 移除前项 currentIndex 前移`() {
        // cur=2, nu=1([3]), 删 0 → (1, 1)
        assertEquals(1 to 1, QueueOps.afterRemove(0, 2, 1, newSize = 4))
    }

    @Test
    fun `afterRemove - 移除 NextUp 区段成员`() {
        // cur=2, nu=2([3,4]), 删 3 → (2, 1)
        assertEquals(2 to 1, QueueOps.afterRemove(3, 2, 2, newSize = 4))
        // 删 NextUp 末位（原 size=5 时区段为 [3,4]）同样 -1
        assertEquals(2 to 1, QueueOps.afterRemove(4, 2, 2, newSize = 4))
        // 删 main queue 成员（区段之后）不动 NextUp
        assertEquals(2 to 2, QueueOps.afterRemove(5, 2, 2, newSize = 5))
    }

    @Test
    fun `afterRemove - 移除当前项原 NextUp 头提升为 current`() {
        // cur=2, nu=2([3,4]), 删 2 → 原 3 成为 current → (2, 1)
        assertEquals(2 to 1, QueueOps.afterRemove(2, 2, 2, newSize = 4))
        // 无 NextUp：删 2 → (2, 0)，原 main[3] 成为 current
        assertEquals(2 to 0, QueueOps.afterRemove(2, 2, 0, newSize = 4))
    }

    @Test
    fun `afterRemove - 移除队尾当前项夹到末位`() {
        // cur=4（末位）, 删 4 → newSize=4 → (3, 0)
        assertEquals(3 to 0, QueueOps.afterRemove(4, 4, 0, newSize = 4))
    }
}
