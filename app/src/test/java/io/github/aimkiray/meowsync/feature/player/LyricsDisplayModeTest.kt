package io.github.aimkiray.meowsync.feature.player

import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * §13.4 歌词显示模式纯逻辑测试：visibleLines 行集变换口径、
 * nextLyricDisplayMode 三态循环、lyricDisplayModeLabel 当前态文案——全部 JVM 直测。
 * 模式值用字面量（"dual"/"original"/"translation"）锁持久化契约。
 */
class LyricsDisplayModeTest {

    private val bilingual =
        LyricLine(timeMs = 1_000, text = "原文", translation = "译文", romaji = "roma")

    // ── visibleLines ──

    @Test
    fun `visibleLines - dual 原样返回（三行堆叠全保留，引用不变）`() {
        val lines = listOf(bilingual, LyricLine(2_000, "只有原文"))
        assertSame(lines, visibleLines(lines, "dual"))
    }

    @Test
    fun `visibleLines - original 去译文与罗马音仅留原文`() {
        val out = visibleLines(listOf(bilingual), "original")
        assertEquals(listOf(LyricLine(1_000, "原文")), out)
    }

    @Test
    fun `visibleLines - translation 译文顶上主行且罗马音不显示`() {
        val out = visibleLines(listOf(bilingual), "translation")
        assertEquals(listOf(LyricLine(1_000, "译文")), out)
    }

    @Test
    fun `visibleLines - translation 缺译文或空译文回落原文`() {
        val noTrans = LyricLine(1_000, "原文")
        val blankTrans = LyricLine(2_000, "原文2", translation = "   ")
        val out = visibleLines(listOf(noTrans, blankTrans), "translation")
        assertEquals(
            listOf(LyricLine(1_000, "原文"), LyricLine(2_000, "原文2")),
            out,
        )
    }

    @Test
    fun `visibleLines - 未知 mode 兜底 dual 原样返回`() {
        val lines = listOf(bilingual)
        assertSame(lines, visibleLines(lines, "weird"))
        assertSame(lines, visibleLines(lines, ""))
    }

    @Test
    fun `visibleLines - 行数与 timeMs 不变（点行 seek 语义不动）`() {
        val lines = listOf(bilingual, LyricLine(5_000, "二", translation = "two"))
        val out = visibleLines(lines, "translation")
        assertEquals(2, out.size)
        assertEquals(listOf(1_000L, 5_000L), out.map { it.timeMs })
    }

    // ── nextLyricDisplayMode ──

    @Test
    fun `nextLyricDisplayMode - dual 到 original 到 translation 回 dual`() {
        assertEquals("original", nextLyricDisplayMode("dual"))
        assertEquals("translation", nextLyricDisplayMode("original"))
        assertEquals("dual", nextLyricDisplayMode("translation"))
    }

    @Test
    fun `nextLyricDisplayMode - 未知值回 dual`() {
        assertEquals("dual", nextLyricDisplayMode("bogus"))
        assertEquals("dual", nextLyricDisplayMode(""))
    }

    // ── lyricDisplayModeLabel ──

    @Test
    fun `lyricDisplayModeLabel - 当前态文案`() {
        assertEquals("双语", lyricDisplayModeLabel("dual"))
        assertEquals("原文", lyricDisplayModeLabel("original"))
        assertEquals("译文", lyricDisplayModeLabel("translation"))
        assertEquals("双语", lyricDisplayModeLabel("???"))
    }
}
