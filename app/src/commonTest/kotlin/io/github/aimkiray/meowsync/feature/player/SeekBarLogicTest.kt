package io.github.aimkiray.meowsync.feature.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * SeekBar pending 归还纯逻辑：`pendingSeekSettled` 方向感知判定——
 * 落入 ±750ms 容差窗即归还；前向须轮询越过目标（P≥T），后向以发起侧水位
 * 判落地（P<from：播放位置只前漂，着陆前陈旧轮询恒 ≥from、暂停恒等——
 * P<from 唯一含义 = 后向不连续已发生）。覆盖后向落地漂移盲区
 *（旧 `P<=T` 条款对落地后漂出容差窗失守，pending 冻结到超时前跳）。
 */
class SeekBarLogicTest {

    // ── 后向 seek（from=50000 → pending=20000）──

    @Test
    fun `pendingSeekSettled - 后向陈旧大值不误触发归还`() {
        // seek 着陆前轮询仍是发起侧旧值（播放单调前漂恒 ≥from）→ 钉住不归还
        assertFalse(pendingSeekSettled(50_000L, 20_000L, 50_000L)) // P==from：暂停/原位
        assertFalse(pendingSeekSettled(50_500L, 20_000L, 50_000L)) // 陈旧轮询前漂
    }

    @Test
    fun `pendingSeekSettled - 后向落入容差窗或低于发起侧即归还`() {
        assertTrue(pendingSeekSettled(20_100L, 20_000L, 50_000L))  // 容差内
        assertTrue(pendingSeekSettled(20_750L, 20_000L, 50_000L))  // 容差窗边界
        assertTrue(pendingSeekSettled(19_800L, 20_000L, 50_000L))  // <from（容差内）
        assertTrue(pendingSeekSettled(19_000L, 20_000L, 50_000L))  // <from（超容差）
    }

    @Test
    fun `pendingSeekSettled - 后向落地后前漂出容差窗不冻结`() {
        // 2× 倍速：首轮着陆轮询漂 1s 越过目标——|P−T|>750 且 P>T，
        // 旧 `P<=T` 失守（pending 冻结到 1.5s 超时→前跳）；P<from 判落地补盲区
        assertTrue(pendingSeekSettled(21_000L, 20_000L, 50_000L))
        // 3× 漂 1.5s 同理；低于 from 的任意读数皆判落地（轮询不倒退，
        // 低于发起侧水位必为不连续之后——含漂移越过目标的全部区间）
        assertTrue(pendingSeekSettled(21_500L, 20_000L, 50_000L))
        assertTrue(pendingSeekSettled(30_000L, 20_000L, 50_000L))
        // 严格 < 边界：漂至 from 之下仍判落地（P==from 属陈旧侧，见上例）
        assertTrue(pendingSeekSettled(49_999L, 20_000L, 50_000L))
    }

    // ── 前向 seek（from=20000 → pending=50000）──

    @Test
    fun `pendingSeekSettled - 前向陈旧小值不误触发归还`() {
        assertFalse(pendingSeekSettled(20_000L, 50_000L, 20_000L))
        assertFalse(pendingSeekSettled(40_000L, 50_000L, 20_000L))  // 追平途中
        assertFalse(pendingSeekSettled(49_249L, 50_000L, 20_000L)) // 容差窗外 1ms
    }

    @Test
    fun `pendingSeekSettled - 前向落入容差窗或越过目标即归还`() {
        assertTrue(pendingSeekSettled(49_400L, 50_000L, 20_000L))  // 容差内
        assertTrue(pendingSeekSettled(49_250L, 50_000L, 20_000L))  // 容差窗边界
        assertTrue(pendingSeekSettled(50_500L, 50_000L, 20_000L))  // 越侧
        assertTrue(pendingSeekSettled(51_000L, 50_000L, 20_000L))  // 纯越侧（超容差）
    }

    // ── 原位 / 微距 seek ──

    @Test
    fun `pendingSeekSettled - 原位与微距走容差路径`() {
        // from == pending（原位 seek）：归前向分支，轮询原值即容差命中
        assertTrue(pendingSeekSettled(20_000L, 20_000L, 20_000L))
        // from ≈ pending（后向微距）：发起侧水位仅微超目标，容差内即归还
        assertTrue(pendingSeekSettled(20_100L, 20_000L, 20_100L))
        // ≥from 侧超容差仍未落地（P<from 不成立的陈旧前漂值）→ 不归还
        assertFalse(pendingSeekSettled(20_900L, 20_000L, 20_100L))
    }

    // ── 容差窗 750ms 边界 ──

    @Test
    fun `pendingSeekSettled - 容差边界恰 750 归还 窗外按方向判定`() {
        // 前向：容差边界命中 / 窗外未越侧不归还
        assertTrue(pendingSeekSettled(49_250L, 50_000L, 20_000L))  // |−750| 恰界
        assertFalse(pendingSeekSettled(49_249L, 50_000L, 20_000L)) // |−751| 窗外
        // 后向：容差边界命中 / 出窗仍判落地（P<from=已落地后前漂，非陈旧侧）
        assertTrue(pendingSeekSettled(20_750L, 20_000L, 50_000L))  // |+750| 恰界
        assertTrue(pendingSeekSettled(20_751L, 20_000L, 50_000L))  // |+751| 出窗但 <from
        // 窗外但已越侧（前向 ≥T / 后向 <from）→ 仍归还
        assertTrue(pendingSeekSettled(50_751L, 50_000L, 20_000L))
        assertTrue(pendingSeekSettled(19_249L, 20_000L, 50_000L))
    }
}
