package io.github.aimkiray.meowsync.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * MiniPlayer 细进度线手势带纯逻辑：`miniSeekTargetMs` fraction→目标位换算与
 * duration 禁用口径（duration≤0 → null，手势带等效不 seek）。
 */
class MiniPlayerSeekTest {

    // ── miniSeekTargetMs ──

    @Test
    fun `miniSeekTargetMs - fraction 夹取换算目标位`() {
        // requireNotNull 显式解包 Long?（null 即判失败），再走非空断言
        assertEquals(500L, requireNotNull(miniSeekTargetMs(0.5f, 1_000)))
        assertEquals(0L, requireNotNull(miniSeekTargetMs(-0.2f, 1_000)))   // 左越界夹到 0
        assertEquals(1_000L, requireNotNull(miniSeekTargetMs(1.2f, 1_000))) // 右越界夹到满
    }

    @Test
    fun `miniSeekTargetMs - duration 非正返回 null 不 seek`() {
        assertNull(miniSeekTargetMs(0.5f, 0))
        assertNull(miniSeekTargetMs(0.5f, -1))
    }
}
