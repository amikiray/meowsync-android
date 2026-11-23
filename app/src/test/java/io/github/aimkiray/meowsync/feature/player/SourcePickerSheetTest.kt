package io.github.aimkiray.meowsync.feature.player

import io.github.aimkiray.meowsync.core.model.UnlockCandidate
import io.github.aimkiray.meowsync.ui.components.switchSourceMenuVisible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `SourcePickerSheet.kt` §3.4 纯函数回归（本仓无 Compose UI 测试先例——
 * 仓库级验收表 §630 批注「纯逻辑 JVM 测」口径；排序/时长差/徽标映射是
 * 终审信息面，全走纯函数可测形）。
 */
class SourcePickerSheetTest {

    private fun cand(source: String, mediaId: String, dur: Double? = null) =
        UnlockCandidate(source = source, mediaId = mediaId, title = mediaId, durationSec = dur)

    // ── sortUnlockCandidates ──

    @Test
    fun `sort - duration proximity ascending`() {
        val sorted = sortUnlockCandidates(
            listOf(
                cand("youtube", "far", 300.0),
                cand("bilibili", "near", 241.0),
                cand("youtube", "mid", 250.0),
            ),
            trackDurationMs = 240_000,
        )
        assertEquals(listOf("near", "mid", "far"), sorted.map { it.mediaId })
    }

    @Test
    fun `sort - missing and nonpositive durations go last`() {
        val sorted = sortUnlockCandidates(
            listOf(
                cand("youtube", "nodur"),
                cand("bilibili", "near", 239.0),
                cand("youtube", "zero", 0.0),
                cand("bilibili", "neg", -5.0),
            ),
            trackDurationMs = 240_000,
        )
        // 有时长者先按贴近序，缺席/非正殿后（殿后组内保输入序：nodur→zero→neg）
        assertEquals(listOf("near", "nodur", "zero", "neg"), sorted.map { it.mediaId })
    }

    @Test
    fun `sort - ties keep stable source order`() {
        // 同 |diff| 平手（238/242/238 全 Δ=2）——sortedBy 稳定，保输入序
        val sorted = sortUnlockCandidates(
            listOf(
                cand("youtube", "ytA", 238.0),
                cand("bilibili", "bvB", 242.0),
                cand("youtube", "ytC", 238.0),
            ),
            trackDurationMs = 240_000,
        )
        assertEquals(listOf("ytA", "bvB", "ytC"), sorted.map { it.mediaId })
    }

    @Test
    fun `sort - nonpositive track duration returns input order`() {
        val input = listOf(cand("youtube", "b", 300.0), cand("bilibili", "a", 100.0))
        assertEquals(input.map { it.mediaId }, sortUnlockCandidates(input, 0L).map { it.mediaId })
        assertEquals(input.map { it.mediaId }, sortUnlockCandidates(input, -1L).map { it.mediaId })
    }

    // ── unlockDurationDiffLabel ──

    @Test
    fun `diff label - rounds and signs`() {
        assertEquals("+3s", unlockDurationDiffLabel(240_000, 243.0))
        assertEquals("-12s", unlockDurationDiffLabel(240_000, 228.0))
        assertEquals("±0s", unlockDurationDiffLabel(240_000, 240.0))
        // 四舍五入（roundToInt）：240.4s → ±0s、240.5s → +1s（round half up）
        assertEquals("±0s", unlockDurationDiffLabel(240_000, 240.4))
        assertEquals("+1s", unlockDurationDiffLabel(240_000, 240.6))
    }

    @Test
    fun `diff label - absent or nonpositive inputs yield null`() {
        assertNull(unlockDurationDiffLabel(240_000, null))
        assertNull(unlockDurationDiffLabel(240_000, 0.0))
        assertNull(unlockDurationDiffLabel(240_000, -3.0))
        assertNull(unlockDurationDiffLabel(0, 240.0))       // file_ 曲 durationMs 可为 0
        assertNull(unlockDurationDiffLabel(-1, 240.0))
    }

    // ── unlockSourceBadge / unlockSourceName ──

    @Test
    fun `source badge - known and fallback`() {
        assertEquals("YT", unlockSourceBadge("youtube"))
        assertEquals("B站", unlockSourceBadge("bilibili"))
        assertEquals("NIC", unlockSourceBadge("nicovideo"))   // 未知源前 3 位大写兜底
        assertEquals("SRC", unlockSourceBadge(null))
        assertEquals("SRC", unlockSourceBadge(""))
    }

    @Test
    fun `source name - full names and badge fallback`() {
        assertEquals("YouTube", unlockSourceName("youtube"))
        assertEquals("B站", unlockSourceName("bilibili"))
        assertEquals("NIC", unlockSourceName("nicovideo"))
        assertEquals("SRC", unlockSourceName(null))
    }

    // ── 去重（LazyColumn `items` key=source to mediaId 唯一性前提）──

    @Test
    fun `sort - 同源同 mediaId 重复行去重留先现`() {
        // 先 dedup 后 sort——若先排序 300.0 更近会留下错行
        val sorted = sortUnlockCandidates(
            listOf(cand("youtube", "x", 100.0), cand("youtube", "x", 300.0)),
            trackDurationMs = 240_000,
        )
        assertEquals(1, sorted.size)
        assertEquals(100.0, sorted.single().durationSec)
    }

    @Test
    fun `sort - 双缺省 null null 撞键行去重`() {
        // source/mediaId 双缺省撞 (null,null)——旧 `:` 拼接键同撞 "null:null"
        val sorted = sortUnlockCandidates(
            listOf(UnlockCandidate(), UnlockCandidate(), cand("youtube", "y")),
            trackDurationMs = 240_000,
        )
        assertEquals(2, sorted.size)
        assertEquals(1, sorted.count { it.source == null && it.mediaId == null })
    }

    @Test
    fun `sort - 去重后键唯一 不跨源不误删`() {
        // (a,1)(a,1)(b,1)(a,2) → (a,1)(b,1)(a,2)：跨源同 mediaId 不撞键、
        // 同源异 mediaId 不误删
        val sorted = sortUnlockCandidates(
            listOf(
                cand("a", "1", 100.0),
                cand("a", "1", 200.0),
                cand("b", "1", 300.0),
                cand("a", "2", 400.0),
            ),
            trackDurationMs = 240_000,
        )
        assertEquals(3, sorted.size)
        val keys = sorted.map { it.source to it.mediaId }
        assertEquals(keys.size, keys.distinct().size)                 // LazyColumn key 唯一性钉
        val legacyKeys = sorted.map { "${it.source}:${it.mediaId}" }
        assertEquals(legacyKeys.size, legacyKeys.distinct().size)     // 旧拼接键形态同唯一
    }

    @Test
    fun `sort - 非正时长短路支同去重`() {
        val sorted = sortUnlockCandidates(
            listOf(
                cand("youtube", "x", 100.0),
                cand("youtube", "x", 300.0),
                cand("bilibili", "y"),
            ),
            trackDurationMs = 0L,
        )
        // 短路支也走 deduped——重复行折叠与时长缺席无关
        assertEquals(listOf("x", "y"), sorted.map { it.mediaId })
        assertEquals(100.0, sorted[0].durationSec)
    }

    // ── T9/T10：TrackMenuSheet「换源」行出场闸 switchSourceMenuVisible ──
    // 闸本体两子句合取：callback 已接 && id 过服务端收单集 isUnlockManualTrackId
    //（D5 换口——id 真值表全集在 IdPrefixesTest T7，此处钉「闸用了新谓词」
    // 与「callback 半闸」两轴）

    @Test
    fun `switchSourceMenuVisible - 网易数值 id 出项`() {
        assertTrue(switchSourceMenuVisible({}, "33894312"))
        assertTrue(switchSourceMenuVisible({}, "0"))
        assertTrue(switchSourceMenuVisible({}, "12345678901234567890"))
    }

    @Test
    fun `switchSourceMenuVisible - qq_ bv_ yt_ 自有源曲出项（D5 换口钉）`() {
        // 旧 isNeteaseManualUnlockableId 闸下这四条全拒——本表即「换口已落地」钉
        listOf(
            "qq_004b3F0m0YgHhD",
            "bv_BV1xx411c7mD",
            "bv_BV1xx411c7mD_p2",
            "yt_dQw4w9WgXcQ",
        ).forEach { assertTrue("$it 应出「换源」行", switchSourceMenuVisible({}, it)) }
    }

    @Test
    fun `switchSourceMenuVisible - file_ srv_ 等非收单 id 不出项`() {
        listOf(
            "file_uploads/a.mp3",       // file_ 自有源不收（僵尸绑定）
            "srv_42",                   // 歌单/服务端命名空间
            "mix_xxx", "ext_xxx", "local_pl_123",
            "123456789012345678901",    // 21 位数字超 bounded
            "qq_0034abc",               // 7 位短 mid——路由宽集收但收单集拒
            "yt_-aBc_09",               // 9 位短 vid 同上
            "",
        ).forEach { assertFalse("$it 不应出「换源」行", switchSourceMenuVisible({}, it)) }
    }

    @Test
    fun `switchSourceMenuVisible - callback 未接任何 id 不出项（T10 半闸）`() {
        // 透传半闸：宿主不接 onSwitchSource 时收单集内 id 也不渲染
        assertFalse(switchSourceMenuVisible(null, "33894312"))
        assertFalse(switchSourceMenuVisible(null, "qq_004b3F0m0YgHhD"))
        assertFalse(switchSourceMenuVisible(null, "file_x"))
    }
}
