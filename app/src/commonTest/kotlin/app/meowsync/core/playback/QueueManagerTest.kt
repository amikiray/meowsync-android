package app.meowsync.core.playback

import app.meowsync.core.model.Track
import app.meowsync.core.util.JsonUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §9.3/§9.4/§9.6 QueueManager 行为测试（`FakeQueuePlayer` 记录调用序列） */
class QueueManagerTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-9", "测试歌单")

    private lateinit var dao: FakeQueueSnapshotDao
    private lateinit var player: FakeQueuePlayer
    private lateinit var registry: TrackRegistry
    private lateinit var qm: QueueManager

    private fun track(id: String) = Track(id = id, name = "song-$id")
    private fun tracks(prefix: String, n: Int) = (1..n).map { track("$prefix$it") }

    @BeforeTest
    fun setUp() {
        dao = FakeQueueSnapshotDao()
        player = FakeQueuePlayer()
        registry = TrackRegistry()
    }

    private fun CoroutineScope.newManager() =
        QueueManager(dao, JsonUtil.json, registry, this).also { it.attachPlayer(player) }

    private fun QueueState.ids() = items.map { it.track.id }

    @Test
    fun `playQueue - 建立线性队列并开播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        val s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "n3", "n4"), s.ids())
        assertEquals(1, s.currentIndex)
        assertEquals(PlaybackOrder.LINEAR, s.order)
        assertEquals(src, s.source)
        assertTrue(player.isPlaying)
        assertTrue(player.ops.contains("setQueue(4,1,0)"))
        assertEquals(4, registry.size)
    }

    @Test
    fun `playQueue - SHUFFLED 时当前曲锚定 index0 其余重排`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("s", 10), startIndex = 3, source = src, order = PlaybackOrder.SHUFFLED)
        val s = qm.queueState.value
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(0, s.currentIndex)
        assertEquals("s4", s.current?.track?.id)
        assertEquals(10, s.items.size)
        assertEquals(setOf("s1", "s2", "s3", "s5", "s6", "s7", "s8", "s9", "s10"),
            s.items.drop(1).map { it.track.id }.toSet())
        assertTrue(player.ops.any { it.startsWith("setQueue(10,0,") })
    }

    @Test
    fun `addNext - 落 currentIndex+1 并计入 NextUp`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 0, source = src)
        qm.addNext(track("x1"))
        qm.addNext(listOf(track("x2"), track("x3")))
        val s = qm.queueState.value
        assertEquals(listOf("n1", "x2", "x3", "x1", "n2", "n3", "n4"), s.ids())
        assertEquals(3, s.nextUpCount)
        assertEquals(listOf("x2", "x3", "x1"), s.nextUp.map { it.track.id })
        assertEquals(listOf("n2", "n3", "n4"), s.mainQueue.map { it.track.id })
        assertTrue(player.ops.contains("insertItems(1,1)"))
        assertTrue(player.ops.contains("insertItems(1,2)"))
    }

    @Test
    fun `appendToNextUp - 落 NextUp 尾部`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 0, source = src)
        qm.addNext(track("x1"))
        qm.appendToNextUp(listOf(track("x2"), track("x3")))
        val s = qm.queueState.value
        assertEquals(listOf("n1", "x1", "x2", "x3", "n2", "n3", "n4", "n5"), s.ids())
        assertEquals(3, s.nextUpCount)
        assertTrue(player.ops.contains("insertItems(2,2)"))
    }

    @Test
    fun `addToQueue - 追加末尾不动 NextUp`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.addNext(track("x1"))
        qm.addToQueue(listOf(track("y1"), track("y2")))
        val s = qm.queueState.value
        assertEquals(listOf("n1", "x1", "n2", "n3", "y1", "y2"), s.ids())
        assertEquals(1, s.nextUpCount)
        assertTrue(player.ops.contains("insertItems(4,2)"))
    }

    @Test
    fun `skipByOffset - loop NONE 尾部越界走 seekToEnd`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 2), startIndex = 1, source = src)
        qm.skipToNext()
        assertTrue(player.ops.contains("seekToEnd"))
        assertFalse(player.ops.any { it.startsWith("seekToIndex") })
    }

    @Test
    fun `skipByOffset - loop ALL 尾部越界回卷到 0`() = runTest {
        qm = newManager()
        qm.setLoopMode(LoopMode.ALL)
        qm.playQueue(tracks("n", 2), startIndex = 1, source = src)
        assertEquals(QueuePlayer.REPEAT_ALL, player.repeatMode)
        qm.skipToNext()
        assertTrue(player.ops.contains("seekToIndex(0,0)"))
        assertEquals(0, qm.queueState.value.currentIndex)
    }

    @Test
    fun `skipToPrevious - 头部越界 NONE 夹到 0`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.skipToPrevious()
        assertTrue(player.ops.contains("seekToIndex(0,0)"))
    }

    @Test
    fun `moveQueueItem - 区间限制与 NextUp 重算`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 0, source = src)
        qm.addNext(listOf(track("x1"), track("x2")))        // NextUp=[x1,x2] 下标 1,2
        // 拖出 NextUp（x2: 2→4，落在下标 4）
        qm.moveQueueItem(2, 4)
        var s = qm.queueState.value
        assertEquals(listOf("n1", "x1", "n2", "n3", "x2", "n4", "n5"), s.ids())
        assertEquals(1, s.nextUpCount)
        assertTrue(player.ops.contains("moveItem(2,4)"))
        // 拖回（4→1）
        qm.moveQueueItem(4, 1)
        s = qm.queueState.value
        assertEquals(listOf("n1", "x2", "x1", "n2", "n3", "n4", "n5"), s.ids())
        assertEquals(2, s.nextUpCount)
        // previous/current 禁拖
        assertTrue(runCatching { qm.moveQueueItem(0, 3) }
            .exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { qm.moveQueueItem(3, 0) }
            .exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `removeQueueItem - 前项移除 currentIndex 前移`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 2, source = src)
        qm.removeQueueItem(0)
        val s = qm.queueState.value
        assertEquals(listOf("n2", "n3", "n4"), s.ids())
        assertEquals(1, s.currentIndex)
        assertEquals("n3", s.current?.track?.id)
        assertTrue(player.ops.contains("removeItems(0,1)"))
    }

    @Test
    fun `removeQueueItem - 移除当前项原 NextUp 头提升`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        qm.addNext(track("x1"))                              // NextUp=[x1] 下标 2
        qm.removeQueueItem(1)                                // 移除 current n2 → x1 提升
        val s = qm.queueState.value
        assertEquals(listOf("n1", "x1", "n3", "n4"), s.ids())
        assertEquals(1, s.currentIndex)
        assertEquals("x1", s.current?.track?.id)
        assertEquals(0, s.nextUpCount)
    }

    @Test
    fun `removeQueueItem - 清空队列 stop 且 currentIndex -1`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 1), startIndex = 0, source = src)
        qm.removeQueueItem(0)
        val s = qm.queueState.value
        assertTrue(s.items.isEmpty())
        assertEquals(-1, s.currentIndex)
        assertTrue(player.ops.contains("stop"))
        assertEquals(0, registry.size)
    }

    @Test
    fun `clearNextUp - 仅清 NextUp 区段`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 0, source = src)
        qm.addNext(listOf(track("x1"), track("x2")))
        qm.clearNextUp()
        val s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "n3", "n4", "n5"), s.ids())
        assertEquals(0, s.nextUpCount)
        assertTrue(player.ops.contains("removeItems(1,2)"))
    }

    @Test
    fun `replaceUpcoming - 保留 previous+current 清空后续并追加`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 1, source = src)
        qm.addNext(track("x1"))
        qm.replaceUpcoming(tracks("r", 2), QueueSource(QueueItemSourceType.SEARCH, null, "搜索"))
        val s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "r1", "r2"), s.ids())
        assertEquals(0, s.nextUpCount)
        assertEquals(1, s.currentIndex)
        assertTrue(player.ops.contains("removeItems(2,4)"))
        assertTrue(player.ops.contains("insertItems(2,2)"))
    }

    @Test
    fun `togglePlaybackOrder - shuffle 后 unshuffle 还原插入序`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 6), startIndex = 2, source = src)
        qm.addNext(listOf(track("x1"), track("x2")))        // NextUp=[x1,x2]
        qm.setPlaybackOrder(PlaybackOrder.SHUFFLED)
        var s = qm.queueState.value
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(0, s.currentIndex)
        assertEquals("n3", s.current?.track?.id)
        assertEquals(listOf("x1", "x2"), s.nextUp.map { it.track.id })   // NextUp 锚定保序
        assertEquals(5, s.mainQueue.size)   // 8 项 = current1 + nextUp2 + main5
        // 还原
        qm.setPlaybackOrder(PlaybackOrder.LINEAR)
        s = qm.queueState.value
        assertEquals(PlaybackOrder.LINEAR, s.order)
        // 插入序：n1..n6 在前（seq 递增），x1/x2 后插入 seq 在后
        assertEquals(listOf("n1", "n2", "n3", "n4", "n5", "n6", "x1", "x2"), s.ids())
        assertEquals(2, s.currentIndex)
        assertEquals("n3", s.current?.track?.id)
    }

    @Test
    fun `toggleLoopMode - Finamp 次序 NONE-ALL-ONE-NONE`() = runTest {
        qm = newManager()
        assertEquals(LoopMode.NONE, qm.queueState.value.loopMode)
        qm.toggleLoopMode()
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)
        assertEquals(QueuePlayer.REPEAT_ALL, player.repeatMode)
        qm.toggleLoopMode()
        assertEquals(LoopMode.ONE, qm.queueState.value.loopMode)
        assertEquals(QueuePlayer.REPEAT_ONE, player.repeatMode)
        qm.toggleLoopMode()
        assertEquals(LoopMode.NONE, qm.queueState.value.loopMode)
        assertEquals(QueuePlayer.REPEAT_OFF, player.repeatMode)
    }

    @Test
    fun `MAX_QUEUE_SIZE - 超限抛 QueueFullException`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        assertTrue(runCatching { qm.addToQueue(tracks("b", QueueManager.MAX_QUEUE_SIZE - 2)) }
            .exceptionOrNull() is QueueFullException)
        assertTrue(
            runCatching { qm.playQueue(tracks("h", QueueManager.MAX_QUEUE_SIZE + 1), 0, src) }
                .exceptionOrNull() is QueueFullException,
        )
        // 队列未被污染
        assertEquals(3, qm.queueState.value.items.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `快照防抖 - 500ms 内多次变更汇聚一次写`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.addNext(track("x1"))
        advanceTimeBy(499)
        assertNull(dao.stored)
        advanceTimeBy(2)
        assertNotNull(dao.stored)
        assertEquals(1, dao.saveCount)
    }

    @Test
    fun `快照 round-trip - 恢复同序同位且不自动播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 2, source = src)
        qm.addNext(track("x1"))
        qm.setLoopMode(LoopMode.ALL)
        qm.writeSnapshot()                                   // 防抖旁路直写
        val savedJson = dao.stored!!.json

        // 新实例模拟冷启
        val dao2 = FakeQueueSnapshotDao()
        dao2.stored = dao.stored
        val player2 = FakeQueuePlayer()
        val registry2 = TrackRegistry()
        val qm2 = QueueManager(dao2, JsonUtil.json, registry2, this)
        qm2.attachPlayer(player2)
        assertTrue(qm2.restoreSnapshot())

        val s = qm2.queueState.value
        assertEquals(listOf("n1", "n2", "n3", "x1", "n4", "n5"), s.ids())
        assertEquals(2, s.currentIndex)
        assertEquals(1, s.nextUpCount)
        assertEquals(LoopMode.ALL, s.loopMode)
        assertEquals(src, s.source)
        assertEquals("n3", s.current?.track?.id)
        assertFalse(player2.isPlaying)                       // 恢复后不自动播（§9.6）
        assertFalse(player2.playWhenReady)
        assertTrue(player2.ops.contains("setQueue(6,2,0)"))
        assertEquals(6, registry2.size)
        // encodeDefaults=false → version=1 不落盘；按解码后语义断言版本
        assertEquals(1, JsonUtil.json.decodeFromString<QueueSnapshot>(savedJson).version)
    }

    @Test
    fun `restoreSnapshot - 空表与坏行兜底返回 false`() = runTest {
        qm = newManager()
        assertFalse(qm.restoreSnapshot())                    // 无行
        dao.stored = app.meowsync.core.data.QueueSnapshotEntity(1, "{bad json", 0)
        assertFalse(qm.restoreSnapshot())                    // 解析失败 → 删行
        assertNull(dao.stored)
    }

    @Test
    fun `noteFailureAndSkip - 连失败 3 次停播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 0, source = src)
        assertTrue(qm.noteFailureAndSkip("UNLOCK_FAILED"))
        assertEquals(1, qm.queueState.value.currentIndex)    // 已跳下一首
        assertEquals("UNLOCK_FAILED",
            qm.queueState.value.items[0].failedReason)       // 原项已标失败
        assertTrue(qm.noteFailureAndSkip("TRIAL_ONLY"))
        assertEquals(2, qm.queueState.value.currentIndex)
        assertFalse(qm.noteFailureAndSkip("HTTP_404"))       // 第 3 次 → 停播
        assertFalse(player.isPlaying)
        assertEquals(2, qm.queueState.value.currentIndex)
    }

    @Test
    fun `detach 期间建立队列 - attachPlayer 时同步给播放器并续播`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, this)   // 不 attach 先建队
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.ops.contains("setQueue(3,1,0)"))
        assertTrue(late.isPlaying)                            // playWhenReady 语义回放
    }

    // ── 评审回归 ──

    @Test
    fun `自动连播 - 前进 transition 消费 NextUp 窗口`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 2), startIndex = 0, source = src)
        qm.addNext(listOf(track("x1"), track("x2")))
        var s = qm.queueState.value
        assertEquals(listOf("n1", "x1", "x2", "n2"), s.ids())
        assertEquals(2, s.nextUpCount)

        // 模拟 ExoPlayer 自动连播：fake 侧推进（与播放器事件同通道）
        player.seekToIndex(1, 0)
        s = qm.queueState.value
        assertEquals(1, s.currentIndex)
        assertEquals(1, s.nextUpCount)                        // x1 播完 → 窗口收缩为 [x2]
        assertEquals(listOf("x2"), s.nextUp.map { it.track.id })
        assertEquals(listOf("n2"), s.mainQueue.map { it.track.id })

        player.seekToIndex(2, 0)
        s = qm.queueState.value
        assertEquals(2, s.currentIndex)
        assertEquals(0, s.nextUpCount)                        // 窗口耗尽——主队列未被吸入
        assertEquals(listOf("n2"), s.mainQueue.map { it.track.id })

        // 窗口已空：clearNextUp 不得误删 main 项 n2
        qm.clearNextUp()
        assertEquals(listOf("n1", "x1", "x2", "n2"), qm.queueState.value.ids())
        assertEquals("n2", qm.queueState.value.items.last().track.id)
    }

    @Test
    fun `replaceUpcoming - 空队列首项提升为 current`() = runTest {
        qm = newManager()
        qm.replaceUpcoming(tracks("r", 2), src)
        val s = qm.queueState.value
        assertEquals(listOf("r1", "r2"), s.ids())
        assertEquals(0, s.currentIndex)                       // 不变式：items 非空则 current 非 null
        assertEquals("r1", s.current?.track?.id)
        assertEquals(0, s.nextUpCount)
        assertFalse(player.isPlaying)                         // 提升不自动播
    }

    @Test
    fun `playQueue - LINEAR startIndex 越界双侧夹取`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 99, source = src)
        var s = qm.queueState.value
        assertEquals(2, s.currentIndex)
        assertEquals("n3", s.current?.track?.id)
        assertTrue(player.ops.contains("setQueue(3,2,0)"))    // 播放器收到的同为夹取值
        qm.playQueue(tracks("n", 3), startIndex = -5, source = src)
        s = qm.queueState.value
        assertEquals(0, s.currentIndex)
        assertTrue(player.ops.contains("setQueue(3,0,0)"))
    }

    @Test
    fun `playAt - 未挂接期落定 currentIndex 意图不丢`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, this) // 不 attach
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.playAt(2)
        assertEquals(2, qm.queueState.value.currentIndex)
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.ops.contains("setQueue(3,2,0)"))      // attach 按落定位置续播
        assertTrue(late.isPlaying)
    }

    @Test
    fun `skipByOffset - 未挂接期推进 currentIndex`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, this)
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.skipToNext()
        assertEquals(1, qm.queueState.value.currentIndex)
        qm.skipToPrevious()
        assertEquals(0, qm.queueState.value.currentIndex)
    }

    @Test
    fun `playAtQueueId - queueId 实时解析跳播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 0, source = src)
        val target = qm.queueState.value.items[2].queueId
        qm.playAtQueueId(target)
        assertEquals(2, qm.queueState.value.currentIndex)
        assertTrue(player.ops.contains("seekToIndex(2,0)"))
        // 未知 queueId → no-op
        qm.playAtQueueId(Long.MAX_VALUE)
        assertEquals(2, qm.queueState.value.currentIndex)
    }

    @Test
    fun `detachPlayer - 解挂前采样位置进快照且 playback 归零`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        player.positionMs = 42_000
        qm.detachPlayer()
        qm.writeSnapshot()
        val snap = JsonUtil.json.decodeFromString<QueueSnapshot>(dao.stored!!.json)
        assertEquals(42_000, snap.positionMs)                 // 采样到的末位置落盘
        val p = qm.playback.value
        assertEquals(QueuePlayer.STATE_IDLE, p.playbackState)
        assertEquals(0, p.durationMs)
        assertEquals(0, p.bufferedMs)
        assertEquals(1f, p.speed, 0.001f)
        assertFalse(p.isPlaying)
        assertEquals(42_000, p.positionMs)                    // 位置镜像保留供恢复
    }

    // ── 在播曲再点短路（同队同曲 = 重选当前，不重建队列）──

    @Test
    fun `playQueue - 同队同曲暂停态再点续播不重建`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        qm.pause()                                            // 落暂停态
        val revBefore = qm.queueState.value.revision
        val opsBefore = player.ops.toList()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)   // 同队同曲再点
        val s = qm.queueState.value
        assertEquals(revBefore, s.revision)                   // 队列未重建
        assertEquals(1, s.currentIndex)
        assertEquals(listOf("n1", "n2", "n3", "n4"), s.ids())
        // 仅补一次 play()——无 setQueue 重建、无 seekToIndex 归零
        assertEquals(listOf("play"), player.ops.drop(opsBefore.size))
        assertTrue(player.isPlaying)
    }

    @Test
    fun `playQueue - 同队同曲播放中再点纯 no-op`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        assertTrue(player.isPlaying)
        val revBefore = qm.queueState.value.revision
        val opsBefore = player.ops.toList()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        val s = qm.queueState.value
        assertEquals(revBefore, s.revision)
        assertEquals(1, s.currentIndex)
        // play()/setQueue() 均不再调——纯 no-op
        assertEquals(emptyList(), player.ops.drop(opsBefore.size))
    }

    @Test
    fun `playQueue - 同曲异源再点走正常重建`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        player.positionMs = 8_000
        val revBefore = qm.queueState.value.revision
        // 同 id 曲在另一歌单被点 = 切队意图，守卫不命中
        val otherSrc = QueueSource(QueueItemSourceType.PLAYLIST, "pl-other", "另一歌单")
        qm.playQueue(tracks("n", 4), startIndex = 1, source = otherSrc)
        val s = qm.queueState.value
        assertEquals(revBefore + 1, s.revision)               // 整队重建
        assertEquals(otherSrc, s.source)
        assertEquals(0L, player.positionMs)                   // 播放位归零
        assertEquals(2, player.ops.count { it.startsWith("setQueue") })
    }

    @Test
    fun `playQueue - 同曲同源 SHUFFLED 乱序意图不被吞`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        val revBefore = qm.queueState.value.revision
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src, order = PlaybackOrder.SHUFFLED)
        val s = qm.queueState.value
        assertEquals(revBefore + 1, s.revision)               // 正常乱序重建
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(0, s.currentIndex)                       // 乱序锚定 index0
        assertEquals("n2", s.current?.track?.id)
        assertEquals(2, player.ops.count { it.startsWith("setQueue") })
    }

    @Test
    fun `playQueue - 同队不同曲再点正常重建`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        val revBefore = qm.queueState.value.revision
        qm.playQueue(tracks("n", 4), startIndex = 2, source = src)   // 点 n3 ≠ current n2
        val s = qm.queueState.value
        assertEquals(revBefore + 1, s.revision)
        assertEquals(2, s.currentIndex)
        assertEquals("n3", s.current?.track?.id)
        assertTrue(player.ops.contains("setQueue(4,2,0)"))
    }
}
