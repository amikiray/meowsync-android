package io.github.aimkiray.meowsync.core.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §10.2 译文/罗马音最近邻附着：±0.5s 窗口、同文压制、无时间戳回退 */
class LyricMergeTest {

    private fun p(t: Long, s: String) = LrcParser.Line(t, s)

    @Test
    fun `±500ms 内译文附着最近主行`() {
        val primary = listOf(p(10000, "行1"), p(20000, "行2"))
        val trans = listOf(p(10300, "T1"), p(19600, "T2"))
        val merged = mergeTranslations(primary, trans)
        assertEquals("T1", merged[0].translation)
        assertEquals("T2", merged[1].translation)
    }

    @Test
    fun `超出 500ms 窗口不附着`() {
        val primary = listOf(p(10000, "行1"), p(20000, "行2"))
        val trans = listOf(p(10600, "太远"))
        val merged = mergeTranslations(primary, trans)
        assertNull(merged[0].translation)
        assertNull(merged[1].translation)
    }

    @Test
    fun `边界恰为 500ms 不附着 - 窗口为严格小于`() {
        val merged = mergeTranslations(listOf(p(10000, "行1")), listOf(p(10500, "T")))
        assertNull(merged[0].translation)
        val inWindow = mergeTranslations(listOf(p(10000, "行1")), listOf(p(10499, "T")))
        assertEquals("T", inWindow[0].translation)
    }

    @Test
    fun `同文译文压制为 null`() {
        val merged = mergeTranslations(listOf(p(10000, "same")), listOf(p(10000, "same")))
        assertNull(merged[0].translation)
    }

    @Test
    fun `空译文与缺译文主行为 null`() {
        val merged = mergeTranslations(listOf(p(10000, "行1")), emptyList())
        assertNull(merged[0].translation)
        assertEquals("行1", merged[0].text)
        assertEquals(10000L, merged[0].timeMs)
    }

    @Test
    fun `译文行多于主行 - 等距取后条 指针不回退`() {
        // 两条译文与主行1等距（各100ms）→ 取后一条；指针不回退后主行2无附着
        val primary = listOf(p(10000, "行1"), p(20000, "行2"))
        val trans = listOf(p(9900, "T前"), p(10100, "T后"))
        val merged = mergeTranslations(primary, trans)
        assertEquals("T后", merged[0].translation)
        assertNull(merged[1].translation)
    }

    @Test
    fun `三源合并 - 罗马音独立附着第三字段`() {
        val primary = listOf(p(10000, "行1"), p(20000, "行2"))
        val trans = listOf(p(10050, "T1"))
        val roma = listOf(p(10050, "R1"), p(20100, "R2"))
        val merged = mergeLyrics(primary, trans, roma)
        assertEquals("T1", merged[0].translation)
        assertEquals("R1", merged[0].romaji)
        assertNull(merged[1].translation)
        assertEquals("R2", merged[1].romaji)
    }

    @Test
    fun `罗马音同文压制`() {
        val merged = mergeLyrics(
            primary = listOf(p(10000, "la la")),
            roma = listOf(p(10000, "la la")),
        )
        assertNull(merged[0].romaji)
    }

    @Test
    fun `plainTextLines - 非同步歌词按行分段 timeMs 哨兵 -1`() {
        val lines = plainTextLines("第一行\n\n  第二行  \n第三行")
        assertEquals(3, lines.size)
        assertEquals("第二行", lines[1].text)
        assertTrue(lines.all { it.timeMs == -1L })
        assertTrue(plainTextLines(null).isEmpty())
    }

    // ── attachTranslations（§10.3 AI 译文后贴，对已合并 LyricLine 就地补译）──

    private fun L(t: Long, s: String, translation: String? = null, romaji: String? = null) =
        LyricLine(t, s, translation, romaji)

    @Test
    fun `attachTranslations - ±500ms 窗附着且保留原行字段`() {
        val lines = listOf(L(10000, "行1", romaji = "R1"), L(20000, "行2"))
        val merged = attachTranslations(lines, listOf(p(10300, "T1"), p(19600, "T2")))
        assertEquals("T1", merged[0].translation)
        assertEquals("R1", merged[0].romaji)              // romaji 不被译文附着抹掉
        assertEquals("T2", merged[1].translation)
    }

    @Test
    fun `attachTranslations - 窗口外与同文空文不附着`() {
        val lines = listOf(L(10000, "same"), L(20000, "行2"))
        val merged = attachTranslations(lines, listOf(p(10600, "太远"), p(20050, "same2")))
        assertNull(merged[0].translation)                  // 窗口外
        assertEquals("same2", merged[1].translation)
        // 同文压制
        val same = attachTranslations(listOf(L(10000, "same")), listOf(p(10000, "same")))
        assertNull(same[0].translation)
    }

    @Test
    fun `attachTranslations - timeMs=-1 哨兵行原样保留`() {
        val lines = plainTextLines("第一行\n第二行")
        val merged = attachTranslations(lines, listOf(p(0, "T")))
        assertEquals(lines, merged)
    }

    @Test
    fun `attachTranslations - 已有译文行不覆盖`() {
        val lines = listOf(L(10000, "行1", translation = "旧译"), L(20000, "行2"))
        val merged = attachTranslations(lines, listOf(p(10000, "新译"), p(20050, "T2")))
        assertEquals("旧译", merged[0].translation)
        assertEquals("T2", merged[1].translation)
    }
}
