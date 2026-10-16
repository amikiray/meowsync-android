package io.github.aimkiray.meowsync.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 手选词源面板展示纯逻辑（lyric-manual.js UI 层）：
 * - `lyricDurationDiffLabel`：候选时长 − 曲目时长的人读「±Xs」，缺侧不挂标；
 * - `lyricSyncTag`：词型三态——滚动词/纯文本/未知（kugou 恒 false 是
 *   诚实缺词型，不是纯文本断言——LyricCandidate 模型注释/web syncTag 同口径）；
 * - `lyricSourceLabel`：源徽标名大写化，缺席归一「未知」。
 */
class LyricPickerUiLogicTest {

    // ── 时长差 ──

    @Test
    fun `durationDiff - 正差挂正号`() {
        assertEquals("+3s", lyricDurationDiffLabel(180_000L, 183.0))
        // 小数秒整秒归一（kugou ms→s 可携小数）
        assertEquals("+2s", lyricDurationDiffLabel(180_000L, 181.6))
    }

    @Test
    fun `durationDiff - 负差负号自带`() {
        assertEquals("-3s", lyricDurationDiffLabel(180_000L, 177.0))
        assertEquals("-12s", lyricDurationDiffLabel(180_000L, 167.6))
    }

    @Test
    fun `durationDiff - 等长挂 ±0s`() {
        assertEquals("±0s", lyricDurationDiffLabel(180_000L, 180.0))
        // 半秒内的零差同样归 ±0s（roundToInt 四舍五入口径）
        assertEquals("±0s", lyricDurationDiffLabel(180_000L, 180.4))
    }

    @Test
    fun `durationDiff - 候选时长缺席或曲目无时长不挂标`() {
        // ytm 候选恒无 durationSec
        assertNull(lyricDurationDiffLabel(180_000L, null))
        // file_ 曲 durationMs 可为 0——无基准不比
        assertNull(lyricDurationDiffLabel(0L, 180.0))
        assertNull(lyricDurationDiffLabel(-1L, 180.0))
    }

    @Test
    fun `durationDiff - 候选时长非正值不挂标`() {
        // durationSec≤0 是上游缺省/异常值而非真实时长——「-180s」伪差标会误导终审
        assertNull(lyricDurationDiffLabel(180_000L, 0.0))
        assertNull(lyricDurationDiffLabel(180_000L, -3.0))
    }

    // ── 词型标 ──

    @Test
    fun `syncTag - synced 恒滚动词`() {
        assertEquals("滚动词", lyricSyncTag(synced = true, source = "lrclib"))
        assertEquals("滚动词", lyricSyncTag(synced = true, source = "kugou"))
        assertEquals("滚动词", lyricSyncTag(synced = true, source = null))
    }

    @Test
    fun `syncTag - kugou 未同步标「未知」而非纯文本`() {
        // kugou search 回包无词型字段，false 是诚实缺省不是断言
        assertEquals("未知", lyricSyncTag(synced = false, source = "kugou"))
        assertEquals("未知", lyricSyncTag(synced = false, source = "KUGOU"))
    }

    @Test
    fun `syncTag - 其余源未同步为纯文本`() {
        assertEquals("纯文本", lyricSyncTag(synced = false, source = "lrclib"))
        assertEquals("纯文本", lyricSyncTag(synced = false, source = "ytm"))
        assertEquals("纯文本", lyricSyncTag(synced = false, source = null))
    }

    // ── 源徽标名 ──

    @Test
    fun `sourceLabel - 裸源名大写化`() {
        assertEquals("LRCLIB", lyricSourceLabel("lrclib"))
        assertEquals("KUGOU", lyricSourceLabel("kugou"))
        assertEquals("YTM", lyricSourceLabel("ytm"))
    }

    @Test
    fun `sourceLabel - 缺席或空白归一未知`() {
        assertEquals("未知", lyricSourceLabel(null))
        assertEquals("未知", lyricSourceLabel(""))
        assertEquals("未知", lyricSourceLabel("   "))
        // 非三路源名原样大写透传（服务端契约漂移防御）
        assertEquals("MUSICXMATCH", lyricSourceLabel("musicxmatch"))
    }
}
