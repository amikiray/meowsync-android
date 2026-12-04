package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * U-LAYOUT U3 纯逻辑测试：播放页双栏判定/封面边长、队列底栏统计文案、
 * 歌词页迷你运输行时间——全部 JVM 直测。
 */
class PlayerLayoutLogicTest {

    // ── isPlayerTwoPane（宽 > 高 且 宽 ≥ 700dp）──

    @Test
    fun `isPlayerTwoPane - 横屏达标进入双栏`() {
        assertTrue(isPlayerTwoPane(1280.dp, 744.dp))   // tab-l
        assertTrue(isPlayerTwoPane(720.dp, 300.dp))    // Flip 横屏 ≈720×332dp 扣顶栏
        assertTrue(isPlayerTwoPane(840.dp, 600.dp))
    }

    @Test
    fun `isPlayerTwoPane - 宽不足或竖屏不进入`() {
        assertFalse(isPlayerTwoPane(699.dp, 300.dp))   // 差 1dp 不达 700 阈
        assertFalse(isPlayerTwoPane(800.dp, 1224.dp))  // 竖屏宽<高
        assertFalse(isPlayerTwoPane(700.dp, 700.dp))   // 宽不大于高（近方形）
        assertFalse(isPlayerTwoPane(360.dp, 720.dp))   // 手机竖屏
    }

    // ── isPlayerTwoPaneCompact（内容高 <384dp → 运输组钉底紧凑布局）──

    @Test
    fun `isPlayerTwoPaneCompact - 短高视口进入紧凑`() {
        assertTrue(isPlayerTwoPaneCompact(199.dp))   // Flip 外屏横屏实测内容高
        assertTrue(isPlayerTwoPaneCompact(332.dp))
        assertTrue(isPlayerTwoPaneCompact(383.dp))   // 阈下 1dp
    }

    @Test
    fun `isPlayerTwoPaneCompact - 足高视口保持常规布局`() {
        assertFalse(isPlayerTwoPaneCompact(384.dp))  // 恰在阈值
        assertFalse(isPlayerTwoPaneCompact(428.dp))
        assertFalse(isPlayerTwoPaneCompact(744.dp))  // tab-l
    }

    // ── twoPaneCoverSize = min(高−48, 左栏宽−48)，下限 0 ──

    @Test
    fun `twoPaneCoverSize - 常规与受限分支`() {
        assertEquals(696.dp, twoPaneCoverSize(1280.dp, 744.dp))  // min(696, 752)=696 高受限
        assertEquals(192.dp, twoPaneCoverSize(720.dp, 300.dp))   // min(252, 192)=192 左栏宽受限
        assertEquals(152.dp, twoPaneCoverSize(700.dp, 200.dp))   // min(152, 172)=152
    }

    @Test
    fun `twoPaneCoverSize - 极端视口下限为 0`() {
        assertEquals(0.dp, twoPaneCoverSize(700.dp, 20.dp))
    }

    // ── ipodNowPlayingCoverSize = min(128, (行高−20)/1.25)，下限 0 ──

    @Test
    fun `ipodNowPlayingCoverSize - 典型 LCD 预留上下 10dp`() {
        val rowHeight = 162.4.dp   // 520dpi 整机 LCD：内容 232dp × 70%
        val cover = ipodNowPlayingCoverSize(rowHeight)
        assertEquals(113.92f, cover.value, 0.001f)
        val margin = (rowHeight.value - cover.value * 1.25f) / 2f
        assertEquals(10f, margin, 0.001f)
    }

    @Test
    fun `ipodNowPlayingCoverSize - 高行仍受 128dp 上限`() {
        assertEquals(128.dp, ipodNowPlayingCoverSize(180.dp))
        assertEquals(128.dp, ipodNowPlayingCoverSize(240.dp))
    }

    @Test
    fun `ipodNowPlayingCoverSize - 紧凑行按倒影装配件收缩`() {
        assertEquals(64.dp, ipodNowPlayingCoverSize(100.dp))   // (100−20)/1.25
    }

    @Test
    fun `ipodNowPlayingCoverSize - 极端行高下限为 0`() {
        assertEquals(0.dp, ipodNowPlayingCoverSize(20.dp))
        assertEquals(0.dp, ipodNowPlayingCoverSize(10.dp))
        assertEquals(0.dp, ipodNowPlayingCoverSize(0.dp))
    }

    // ── ipodNowPlayingTrackPositionLabel & ipodTrackSwitchDirection ──

    @Test
    fun `ipodNowPlayingTrackPositionLabel - 有效索引格式化为 1-based 分数`() {
        assertEquals("1 / 67", ipodNowPlayingTrackPositionLabel(0, 67))
        assertEquals("67 / 67", ipodNowPlayingTrackPositionLabel(66, 67))
        assertEquals("1 / 1", ipodNowPlayingTrackPositionLabel(0, 1))
    }

    @Test
    fun `ipodNowPlayingTrackPositionLabel - 空队列或越界返回 null`() {
        assertEquals(null, ipodNowPlayingTrackPositionLabel(-1, 0))
        assertEquals(null, ipodNowPlayingTrackPositionLabel(0, 0))
        assertEquals(null, ipodNowPlayingTrackPositionLabel(-1, 10))
        assertEquals(null, ipodNowPlayingTrackPositionLabel(10, 10))
        assertEquals(null, ipodNowPlayingTrackPositionLabel(0, -3))
    }

    @Test
    fun `ipodTrackSwitchDirection - 前进后退与首尾回卷方向正确`() {
        assertEquals(1, ipodTrackSwitchDirection(0, 1, 10))
        assertEquals(-1, ipodTrackSwitchDirection(5, 4, 10))
        assertEquals(1, ipodTrackSwitchDirection(9, 0, 10))
        assertEquals(-1, ipodTrackSwitchDirection(0, 9, 10))
        assertEquals(1, ipodTrackSwitchDirection(0, 1, 2))
        assertEquals(-1, ipodTrackSwitchDirection(1, 0, 2))
    }

    @Test
    fun `ipodTrackSwitchDirection - 非法索引或空队列安全回退前进方向`() {
        assertEquals(1, ipodTrackSwitchDirection(-1, 0, 10))
        assertEquals(1, ipodTrackSwitchDirection(0, -1, 10))
        assertEquals(1, ipodTrackSwitchDirection(10, 0, 10))
        assertEquals(1, ipodTrackSwitchDirection(0, 10, 10))
        assertEquals(1, ipodTrackSwitchDirection(0, 0, 0))
    }

    // ── queueSummaryText（全部时长已知才拼总时长）──

    @Test
    fun `queueSummaryText - 空队列与时长未知只报首数`() {
        assertEquals("共 0 首", queueSummaryText(emptyList()))
        assertEquals("共 1 首", queueSummaryText(listOf(0L)))          // 防「共 1 首 · 0 秒」
        assertEquals("共 2 首", queueSummaryText(listOf(180_000L, 0L)))
    }

    @Test
    fun `queueSummaryText - 全时长已知拼总时长`() {
        assertEquals("共 2 首 · 7 分钟", queueSummaryText(listOf(180_000L, 240_000L)))
        assertEquals("共 2 首 · 1 小时 1 分", queueSummaryText(listOf(3_600_000L, 60_000L)))
    }

    // ── lyricsTimeLabel ──

    @Test
    fun `lyricsTimeLabel - 总长已知拼位置斜线总长`() {
        assertEquals("1:05/4:20", lyricsTimeLabel(65_000L, 260_000L))
    }

    @Test
    fun `lyricsTimeLabel - 总长未知仅位置`() {
        assertEquals("1:05", lyricsTimeLabel(65_000L, 0L))
    }
}
