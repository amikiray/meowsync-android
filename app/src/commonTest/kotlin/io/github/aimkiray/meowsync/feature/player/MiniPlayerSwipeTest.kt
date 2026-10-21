package io.github.aimkiray.meowsync.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * R2 横滑切歌映射钉测：`miniSwipeAction` 净水平位移 → 跳曲方向——左滑（负）
 * 达阈 → NEXT、右滑（正）达阈 → PREVIOUS（标准方向）；阈内净位移与阈值非正
 * 不跳曲（松手仅回弹）。
 */
class MiniPlayerSwipeTest {

    @Test
    fun `miniSwipeAction - 左滑达阈判 NEXT`() {
        assertEquals(MiniSwipeAction.NEXT, miniSwipeAction(-48f, 48f))   // 恰阈即触发
        assertEquals(MiniSwipeAction.NEXT, miniSwipeAction(-200f, 48f))
    }

    @Test
    fun `miniSwipeAction - 右滑达阈判 PREVIOUS`() {
        assertEquals(MiniSwipeAction.PREVIOUS, miniSwipeAction(48f, 48f))
        assertEquals(MiniSwipeAction.PREVIOUS, miniSwipeAction(200f, 48f))
    }

    @Test
    fun `miniSwipeAction - 阈内净位移不跳曲`() {
        assertNull(miniSwipeAction(0f, 48f))
        assertNull(miniSwipeAction(47.9f, 48f))
        assertNull(miniSwipeAction(-47.9f, 48f))
    }

    @Test
    fun `miniSwipeAction - 阈值非正禁用`() {
        assertNull(miniSwipeAction(-999f, 0f))
        assertNull(miniSwipeAction(999f, -1f))
    }
}
