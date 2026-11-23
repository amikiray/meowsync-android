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
     * `pollSampleOwned` 属主判据表驱动七形（`_poll` 属主闸的判据件——
     * 双件证：index 判镜像落格 + `track.id==mediaId` 兜「整列重建同下标
     * 异曲」窗；同 `track.id` 双份入队由 index+queueId 联合区分）：
     * owned / index 漂移 / INDEX_UNSET / null current / 同下标异 mediaId /
     * 同 track.id 异 index / null mediaId。
     */
    @Test
    fun `pollSampleOwned - 双件证七形表驱动`() {
        // 基线队列：qid1/t1 · qid2/t2 · qid3/t3，current = qid2（index 1）
        val items = listOf(item(1), item(2), item(3))
        val base = state(items, currentIndex = 1)
        // 同 track.id 双份队形：qid4 与 qid2 同载 t2，current 仍 qid2（index 1）
        val dupItems = listOf(item(1), item(2), item(4, trackId = "t2"), item(3))
        val dup = state(dupItems, currentIndex = 1)

        data class Case(
            val name: String,
            val state: QueueState,
            val playerIndex: Int,
            val playerMediaId: String?,
            val want: Boolean,
        )

        val cases = listOf(
            // owned：index 落格 ∧ queueId 等 ∧ mediaId 等——全件证齐才放行
            Case("owned", base, playerIndex = 1, playerMediaId = "t2", want = true),
            // index 漂移：镜像落后一曲——样本落 items[0]=qid1 ≠ current qid2
            Case("index漂移", base, playerIndex = 0, playerMediaId = "t1", want = false),
            // INDEX_UNSET(-1)/越界：getOrNull → null → false
            Case("INDEX_UNSET", base, playerIndex = -1, playerMediaId = "t2", want = false),
            Case("越界index", base, playerIndex = 9, playerMediaId = "t2", want = false),
            // null current：无记账锚 → false
            Case(
                "null current",
                state(items, currentIndex = -1),
                playerIndex = 1,
                playerMediaId = "t2",
                want = false,
            ),
            // 同下标异 mediaId：整列重建兜——queueId 合但 mediaId 不符 → false
            Case("同下标异mediaId", base, playerIndex = 1, playerMediaId = "tX", want = false),
            // 同 track.id 异 index：items[2]=qid4/t2——mediaId 合但 queueId 实例
            // 不符 → false（mediaId 不可独任，QueueItem queueId 实例语义）
            Case("同track.id异index", dup, playerIndex = 2, playerMediaId = "t2", want = false),
            // null mediaId → false
            Case("null mediaId", base, playerIndex = 1, playerMediaId = null, want = false),
        )
        for (c in cases) {
            assertEquals(
                c.want,
                pollSampleOwned(c.state, c.playerIndex, c.playerMediaId),
                "case=${c.name}",
            )
        }
    }
}
