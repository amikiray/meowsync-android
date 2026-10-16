package io.github.aimkiray.meowsync.feature.home

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * home quick action 下载卡 label 规则（[downloadsQuickLabel]，S-02）：
 * N>0 → 「本机下载 · N」，否则（0/负值）→ 「本机下载」。
 * 「本机下载」与底栏「已下载」（服务端歌单）分域消歧。
 */
class HomeLabelsTest {

    @Test
    fun `downloadsQuickLabel - 零与负值只显示本机下载`() {
        assertEquals("本机下载", downloadsQuickLabel(0))
        assertEquals("本机下载", downloadsQuickLabel(-3))
    }

    @Test
    fun `downloadsQuickLabel - 正数显示本机下载计数`() {
        assertEquals("本机下载 · 1", downloadsQuickLabel(1))
        assertEquals("本机下载 · 20", downloadsQuickLabel(20))
    }
}
