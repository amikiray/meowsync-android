package io.github.aimkiray.meowsync.core.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §10.1 LRC 解析：时间戳/多标签展开/offset 语义/元数据剥离/行内增强剥除 */
class LrcParserTest {

    @Test
    fun `标准时间戳 mm-ss-xx 与 mm-ss-xxx`() {
        val lines = LrcParser.parse("[00:12.34]第一句\n[01:05.678]第二句")
        assertEquals(2, lines.size)
        assertEquals(12340L, lines[0].timeMs)
        assertEquals("第一句", lines[0].text)
        assertEquals(65678L, lines[1].timeMs)
    }

    @Test
    fun `毫秒分位右补零到三位`() {
        // .5→500 .25→250 .123→123
        val lines = LrcParser.parse("[00:01.5]a\n[00:02.25]b\n[00:03.123]c")
        assertEquals(1500L, lines[0].timeMs)
        assertEquals(2250L, lines[1].timeMs)
        assertEquals(3123L, lines[2].timeMs)
    }

    @Test
    fun `一行多时间戳展开为多行`() {
        val lines = LrcParser.parse("[00:10.00][00:20.00]重复段落")
        assertEquals(2, lines.size)
        assertEquals(10000L, lines[0].timeMs)
        assertEquals(20000L, lines[1].timeMs)
        assertEquals("重复段落", lines[0].text)
    }

    @Test
    fun `offset 正值整体提前 - 显示时间等于标签减 offset`() {
        val lines = LrcParser.parse("[offset:+500]\n[00:10.00]正偏移")
        assertEquals(9500L, lines[0].timeMs)
        val neg = LrcParser.parse("[offset:-250]\n[00:10.00]负偏移")
        assertEquals(10250L, neg[0].timeMs)
    }

    @Test
    fun `offset 截断到 0 不为负`() {
        val lines = LrcParser.parse("[offset:+20000]\n[00:10.00]x")
        assertEquals(0L, lines[0].timeMs)
    }

    @Test
    fun `fallbackOffsetMs - 译文缺 offset 时用主词兜底`() {
        val main = "[offset:+1000]\n[00:10.00]主词"
        val trans = "[00:10.00]译文"
        // 主词 offsetMs 抽取
        assertEquals(1000L, LrcParser.offsetMs(main))
        assertNull(LrcParser.offsetMs(trans))
        // 译文以主词 offset 解析 → 同样提前 1000ms
        assertEquals(9000L, LrcParser.parse(trans, fallbackOffsetMs = LrcParser.offsetMs(main))[0].timeMs)
        // 自带 offset 时以自带为准
        val transOwn = "[offset:+200]\n[00:10.00]译文"
        assertEquals(9800L, LrcParser.parse(transOwn, fallbackOffsetMs = 1000L)[0].timeMs)
    }

    @Test
    fun `非时间戳元数据标签被剥离`() {
        val lines = LrcParser.parse("[ti:标题]\n[ar:歌手]\n[al:专辑]\n[00:01.00]正文")
        assertEquals(1, lines.size)
        assertEquals("正文", lines[0].text)
    }

    @Test
    fun `行内增强时间标签剥除`() {
        // <mm:ss.xx> karaoke 标签剥除后文本合并
        val lines = LrcParser.parse("[00:10.00]<00:10.10>拼<00:10.40>凑<00:10.80>词")
        assertEquals(1, lines.size)
        assertEquals("拼凑词", lines[0].text)
    }

    @Test
    fun `空文本与无时间戳行返回空表`() {
        assertTrue(LrcParser.parse(null).isEmpty())
        assertTrue(LrcParser.parse("").isEmpty())
        assertTrue(LrcParser.parse("   \n\n ").isEmpty())
        assertTrue(LrcParser.parse("没有\n时间戳的\n歌词").isEmpty())
        assertTrue(LrcParser.parse("[ti:a]\n[ar:b]").isEmpty())
        // 时间戳后纯空文本行被丢弃
        assertEquals(2, LrcParser.parse("[00:01.00]有字\n[00:05.00]\n[00:10.00]还有").size)
    }

    @Test
    fun `结果按 timeMs 稳定排序`() {
        val lines = LrcParser.parse("[00:20.00]后\n[00:10.00]先")
        assertEquals(10000L, lines[0].timeMs)
        assertEquals("先", lines[0].text)
        assertEquals(20000L, lines[1].timeMs)
    }
}
