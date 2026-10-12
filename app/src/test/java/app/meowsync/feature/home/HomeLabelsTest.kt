package app.meowsync.feature.home

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * home quick action 下载卡 caption 规则（[downloadsQuickLabel]）：
 * N>0 → 「下载 · N」，否则（0/负值）→ 「下载」。
 */
class HomeLabelsTest {

    @Test
    fun `downloadsQuickLabel - 零与负值只显示下载`() {
        assertEquals("下载", downloadsQuickLabel(0))
        assertEquals("下载", downloadsQuickLabel(-3))
    }

    @Test
    fun `downloadsQuickLabel - 正数显示下载计数`() {
        assertEquals("下载 · 1", downloadsQuickLabel(1))
        assertEquals("下载 · 20", downloadsQuickLabel(20))
    }
}
