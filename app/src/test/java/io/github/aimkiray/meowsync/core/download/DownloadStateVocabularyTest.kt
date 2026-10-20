package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.DownloadState.Companion.Transition
import io.github.aimkiray.meowsync.core.data.DownloadStateConverters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §11.4 下载状态机词表/迁移表/codec 钉测——与 `DownloadStateMachineTest`
 * 同族（其行为面钉「迁移被正确执行」，本类钉「词表与迁移表本身」）：
 *
 * - 词表密封：`state` 列面词集恰为 5 词——新增词表外状态在 Kotlin 面
 *   不可构造（非法词写不进实体，编译期即破）；
 * - CANCELLED 幽灵态收口：历史常量表声明但 0 生产写点（取消语义=物理
 *   删行）——词表已移除，`fromWire`/DB codec 双钉「不可达且坍缩终态」；
 * - 迁移表完整性：`LIVE_TRANSITIONS` 恰为实测 10 条活迁移（SPEC §11.4
 *   旧图 7 条的对账结果——∅→Q/Q→PAUSED/R→Q/COMPLETED→Q 为实线多出的
 *   边，→CANCELLED 为实线不存在的边）；`CONTRACT_ONLY_TRANSITIONS`
 *   恰为 `markComplete` 2 条契约保留路径；
 * - 非法组合显式化：词表外组合（COMPLETED+filePath=null 之属）不可经
 *   状态词构造——codec 未知词坍缩 FAILED 而非保留原词。
 */
class DownloadStateVocabularyTest {

    private val codecs = DownloadStateConverters()

    // ── 词表（5 词——wire 逐字对齐历史常量表，列面字面量零漂移） ──

    @Test
    fun `词表恰为 5 词且 wire 字面量逐字不变`() {
        assertEquals(5, DownloadState.entries.size)
        assertEquals(
            setOf("QUEUED", "RUNNING", "PAUSED", "COMPLETED", "FAILED"),
            DownloadState.entries.map { it.wire }.toSet(),
        )
        // wire == name 双钉：SQL 字面（Daos.kt @Query）与 enum 序名同词
        DownloadState.entries.forEach { assertEquals(it.name, it.wire) }
    }

    @Test
    fun `CANCELLED 幽灵态不可达——词表无此词且解码不入表`() {
        // 生产写点=0（取消=deleteById 物理删行）；词表移除后本钉防幽灵回归
        assertTrue(DownloadState.entries.none { it.wire == "CANCELLED" })
        assertNull(DownloadState.fromWire("CANCELLED"))
        // 存量库若有历史 CANCELLED 行：codec 坍缩 FAILED（终态可重试可删，不崩读）
        assertEquals(DownloadState.FAILED, codecs.wireToState("CANCELLED"))
    }

    // ── codec（TEXT 列 ↔ 枚举） ──

    @Test
    fun `codec 全词往返无损`() {
        DownloadState.entries.forEach {
            assertEquals(it, codecs.wireToState(codecs.stateToWire(it)))
            assertEquals(it, DownloadState.fromWire(it.wire))
        }
    }

    @Test
    fun `codec 未知词与死词坍缩 FAILED`() {
        assertEquals(DownloadState.FAILED, codecs.wireToState("TOTALLY_UNKNOWN"))
        assertEquals(DownloadState.FAILED, codecs.wireToState("queued"))   // 大小写不入表
        assertEquals(DownloadState.FAILED, codecs.wireToState(""))
    }

    @Test
    fun `fromWire 原貌解码——未知词归 null 供调用方判`() {
        assertNull(DownloadState.fromWire(null))
        assertNull(DownloadState.fromWire("TOTALLY_UNKNOWN"))
        assertNull(DownloadState.fromWire("queued"))
    }

    // ── 迁移表（SPEC §11.4 对账：10 活 + 2 契约保留） ──

    @Test
    fun `LIVE_TRANSITIONS 恰为实测 10 条活迁移`() {
        assertEquals(
            setOf(
                Transition(null, DownloadState.QUEUED),          // enqueue 建行
                Transition(DownloadState.FAILED, DownloadState.QUEUED),      // resume/retryFailed/重排队
                Transition(DownloadState.PAUSED, DownloadState.QUEUED),      // resume/onOnline/重排队
                Transition(DownloadState.COMPLETED, DownloadState.QUEUED),   // D9 自愈重排队
                Transition(DownloadState.QUEUED, DownloadState.RUNNING),     // markRunningIfQueued
                Transition(DownloadState.QUEUED, DownloadState.PAUSED),      // pauseIfActive
                Transition(DownloadState.RUNNING, DownloadState.PAUSED),     // pauseIfActive/failIfActive(NETWORK)
                Transition(DownloadState.RUNNING, DownloadState.COMPLETED),  // completeIfRunning
                Transition(DownloadState.RUNNING, DownloadState.FAILED),     // failIfActive
                Transition(DownloadState.RUNNING, DownloadState.QUEUED),     // recoverStaleRunning
            ),
            DownloadState.LIVE_TRANSITIONS,
        )
    }

    @Test
    fun `CONTRACT_ONLY_TRANSITIONS 恰为 markComplete 2 条契约保留路径`() {
        assertEquals(
            setOf(
                Transition(DownloadState.PAUSED, DownloadState.COMPLETED),
                Transition(DownloadState.FAILED, DownloadState.COMPLETED),
            ),
            DownloadState.CONTRACT_ONLY_TRANSITIONS,
        )
        // 两表不交——契约保留路径不算活迁移（SPEC 对账口径的钉死面）
        assertTrue(
            DownloadState.LIVE_TRANSITIONS
                .intersect(DownloadState.CONTRACT_ONLY_TRANSITIONS)
                .isEmpty(),
        )
    }

    @Test
    fun `迁移目标与来源全在词表内（表本身不含幽灵词）`() {
        (DownloadState.LIVE_TRANSITIONS + DownloadState.CONTRACT_ONLY_TRANSITIONS)
            .forEach { t ->
                assertTrue(t.to in DownloadState.entries)
                t.from?.let { assertTrue(it in DownloadState.entries) }
            }
    }
}
