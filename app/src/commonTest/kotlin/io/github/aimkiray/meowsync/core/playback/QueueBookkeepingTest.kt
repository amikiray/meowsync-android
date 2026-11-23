package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals

/** `QueueBookkeeping` 纯函簿记钉测（`QueueOpsTest` 同形表驱动） */
class QueueBookkeepingTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-1", "歌单")

    private fun item(queueId: Long, trackId: String = "t$queueId", seq: Long = queueId) =
        QueueItem(queueId = queueId, seq = seq, track = Track(id = trackId), source = src)

    private fun state(items: List<QueueItem>, currentIndex: Int) =
        QueueState(items = items, currentIndex = currentIndex)

    /**
     * `pollSampleOwned` 属主判据表驱动五形（`_poll` 属主闸的判据件——
     * **queueId 单件证**：`sampledQueueId` 为读源自供的条目实例身份，
     * 与 `current.queueId` 等值即 owned；index/mediaId 双腿已弃——
     * F-02 同下标重建误放行、F-03 索引平移误清零两窗皆由代理判据生）：
     * owned / null current / null sampledQueueId / 异 queueId /
     * items 平移同 queueId 仍 owned（F-03 回归钉）。
     */
    @Test
    fun `pollSampleOwned - queueId 单件证五形表驱动`() {
        // 基线队列：qid1/t1 · qid2/t2 · qid3/t3，current = qid2（index 1）
        val items = listOf(item(1), item(2), item(3))
        val base = state(items, currentIndex = 1)
        // F-03 形态：前项删除致 items 平移——current 仍 qid2 但落 index 0——
        // queueId 单件证不看下标 → 仍 owned（旧 index 判据在此会误清零正主样本）
        val shifted = state(listOf(item(2), item(3)), currentIndex = 0)

        data class Case(
            val name: String,
            val state: QueueState,
            val sampledQueueId: Long?,
            val want: Boolean,
        )

        val cases = listOf(
            // owned：sampledQueueId == current.queueId——单件证齐即放行
            Case("owned", base, sampledQueueId = 2L, want = true),
            // null current：无记账锚 → false
            Case(
                "null current",
                state(items, currentIndex = -1),
                sampledQueueId = 2L,
                want = false,
            ),
            // null sampledQueueId：未握手/读挂默认值 → false（安全向）
            Case("null sampledQueueId", base, sampledQueueId = null, want = false),
            // 异 queueId：整列重建同曲同位（track.id 可同、实例必异）→ false（F-02）
            Case("异queueId", base, sampledQueueId = 99L, want = false),
            // F-03 回归钉：items 平移（前项删除）current 落 index 0——
            // 同一条目 queueId 不变 → owned（索引判据在此误杀）
            Case("items平移同queueId", shifted, sampledQueueId = 2L, want = true),
        )
        for (c in cases) {
            assertEquals(
                c.want,
                pollSampleOwned(c.state, c.sampledQueueId),
                "case=${c.name}",
            )
        }
    }

    /**
     * `pollSampleOf` 采样件表驱动（`_poll` 属主标签的供源——android 默认
     * `pollSampler` 直调本函，R2-03 真决策链钉）：player null →
     * (0,0,null)（attach 前无真样本，null 属主交投影落 0 安全向）；
     * player present → positionMs/bufferedPositionMs/currentQueueId 三值
     * 原样透传；player 无 current（items 空/currentIndex=-1）→
     * currentQueueId=null。纯读源件——不采 queueState（R3-03：归属由
     * 投影判据 `pollSampleOwned` 另读独立送达的 queueState 裁决）。
     */
    @Test
    fun `pollSampleOf - player null 落空样本 present 三值透传`() {
        // attach 前/ detach 后：无读源 → 空样本（null 属主）
        assertEquals(Triple(0L, 0L, null), pollSampleOf(null))

        // present：三 getter 原样透传（FakeQueuePlayer 真 QueuePlayer 实例——
        // currentQueueId 由 items[currentIndex].queueId 派生，同生产口径）
        val player = FakeQueuePlayer().apply {
            items = listOf(item(1), item(2))
            currentIndex = 1
            positionMs = 12_345
            bufferedPositionMs = 6_789
        }
        assertEquals(Triple(12_345L, 6_789L, 2L), pollSampleOf(player))

        // player 在但无 current（空 items）：位置/缓冲仍透传、属主 null
        val idle = FakeQueuePlayer().apply {
            positionMs = 999
            bufferedPositionMs = 888
        }
        assertEquals(Triple(999L, 888L, null), pollSampleOf(idle))
    }
}
