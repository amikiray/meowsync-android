package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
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
    private val searchSrc = QueueSource(QueueItemSourceType.SEARCH, null, "搜索：kw")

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

    // QM 的 ApplicationScope 测试等价物 = backgroundScope：同 scheduler，
    // 无限 collect 不阻 runTest 完成校验（收尾自动取消）。
    // coroutines-test 1.11：advanceUntilIdle 只清前台任务——backgroundScope
    // 工作需 runCurrent() 或 advanceTimeBy() 驱动
    private fun TestScope.newManager(settings: SettingsRepository = testSettingsRepository()) =
        QueueManager(dao, JsonUtil.json, registry, settings, backgroundScope)
            .also { it.attachPlayer(player) }

    private fun QueueState.ids() = items.map { it.track.id }

    private fun storedSnapshot() = JsonUtil.json.decodeFromString<QueueSnapshot>(checkNotNull(dao.stored).json)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.flushSnapshot() {
        advanceTimeBy(QueueManager.SNAPSHOT_DEBOUNCE_MS)
        runCurrent()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.positionPolls(count: Int) {
        repeat(count) {
            advanceTimeBy(PlaybackControllerCore.POSITION_POLL_MS)
            if (player.isPlaying) player.positionMs += PlaybackControllerCore.POSITION_POLL_MS
            qm.onPositionHeartbeat()
            runCurrent()
        }
    }

    @Test
    fun `active position writes once per interval and resumes after a failed upsert`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 1), 0, src)
        runCurrent()
        flushSnapshot()
        val initialWrites = dao.saveCount
        val polls = (QueueManager.POSITION_SNAPSHOT_MS / PlaybackControllerCore.POSITION_POLL_MS).toInt()
        positionPolls(polls - 1)
        assertEquals(initialWrites, dao.saveCount)
        positionPolls(1)
        flushSnapshot()
        assertEquals(initialWrites + 1, dao.saveCount)
        assertEquals(QueueManager.POSITION_SNAPSHOT_MS, storedSnapshot().positionMs)

        dao.beforeUpsert = { error("disk unavailable") }
        positionPolls(polls)
        flushSnapshot()
        assertEquals(initialWrites + 1, dao.saveCount)
        dao.beforeUpsert = null
        positionPolls(polls)
        flushSnapshot()
        assertEquals(initialWrites + 2, dao.saveCount)
        assertEquals(QueueManager.POSITION_SNAPSHOT_MS * 3, storedSnapshot().positionMs)

        qm.pause()
        qm.seekTo(4_200L)
        runCurrent()
        flushSnapshot()
        assertEquals(4_200L, storedSnapshot().positionMs)
        val pausedWrites = dao.saveCount
        positionPolls(polls * 2)
        assertEquals(pausedWrites, dao.saveCount)
        player.positionMs = 5_000L
        qm.detachPlayer()
        runCurrent()
        assertEquals(5_000L, storedSnapshot().positionMs)
    }

    @Test
    fun `slow checkpoint cannot overwrite the next item or undo clear`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        qm = newManager()
        qm.playQueue(tracks("n", 2), 0, src)
        runCurrent()
        flushSnapshot()
        dao.beforeUpsert = {
            started.complete(Unit)
            release.await()
        }
        val polls = (QueueManager.POSITION_SNAPSHOT_MS / PlaybackControllerCore.POSITION_POLL_MS).toInt()
        try {
            positionPolls(polls)
            flushSnapshot()
            assertTrue(started.isCompleted)
            qm.playAt(1, 123L)
            runCurrent()
            flushSnapshot()
        } finally {
            dao.beforeUpsert = null
            release.complete(Unit)
        }
        runCurrent()
        val next = storedSnapshot()
        assertEquals("n2", next.items[next.currentIndex].track.id)
        assertEquals(123L, next.positionMs)

        positionPolls(polls) // a new checkpoint is pending when clear takes over
        qm.clearAll()
        runCurrent()
        flushSnapshot()
        assertTrue(storedSnapshot().items.isEmpty())
        assertEquals(0L, storedSnapshot().positionMs)
    }

    @Test
    fun `clear resets source and order in memory and on restart without resetting loop preference`() = runTest {
        val settings = testSettingsRepository()
        qm = newManager(settings)
        qm.playQueue(tracks("n", 2), 0, src, order = PlaybackOrder.SHUFFLED)
        qm.setLoopMode(LoopMode.ONE)
        runCurrent()
        qm.clearAll()
        qm.writeSnapshot()
        val stored = storedSnapshot()
        assertNull(stored.source)
        assertEquals(PlaybackOrder.LINEAR, stored.order)
        assertEquals(LoopMode.ONE, stored.loopMode)
        assertEquals(LoopMode.ONE, qm.queueState.value.loopMode)

        val restored = QueueManager(dao, JsonUtil.json, TrackRegistry(), settings, backgroundScope)
        assertFalse(restored.restoreSnapshot())
        assertEquals(LoopMode.ONE, restored.queueState.value.loopMode)
        for (manager in listOf(qm, restored)) {
            manager.addToQueue(listOf(track("new")))
            assertNull(manager.queueState.value.source)
            assertEquals(PlaybackOrder.LINEAR, manager.queueState.value.order)
            assertEquals(QueueItemSourceType.QUEUE, manager.queueState.value.current?.source?.type)
        }
    }

    @Test
    fun `only READY for the retried queue instance clears its failure reason`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), 0, src)
        qm.noteFailureAndSkip("first-item failure")
        qm.noteFailureAndSkip("first attempt")
        qm.playAt(1)

        // An old item's READY must not clear the current item's error.
        player.currentIndex = 0
        player.playbackState = QueuePlayer.STATE_READY
        player.listener?.onStateChanged()
        assertEquals("first attempt", qm.queueState.value.current?.failedReason)
        player.currentIndex = 1
        player.playbackState = QueuePlayer.STATE_BUFFERING
        player.listener?.onStateChanged()
        assertEquals("first attempt", qm.queueState.value.current?.failedReason)
        qm.noteFailureAndSkip("retry failed")
        assertEquals("retry failed", qm.queueState.value.items[1].failedReason)

        qm.playAt(1)
        player.playbackState = QueuePlayer.STATE_READY
        player.listener?.onStateChanged()
        assertNull(qm.queueState.value.current?.failedReason)
        assertEquals("first-item failure", qm.queueState.value.items[0].failedReason)
    }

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
    fun `addNext - 落 currentIndex＋1 并计入 NextUp`() = runTest {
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
        qm.setLoopMode(LoopMode.NONE)                          // 显式不循环（不吃默认/瞬态）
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
        qm.setLoopMode(LoopMode.NONE)                          // NONE 才夹取（ALL 会回卷队尾）
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.skipToPrevious()
        assertTrue(player.ops.contains("seekToIndex(0,0)"))
    }

    // ── B4：用户显式跳曲 → 换项后恢复播放（暂停态 next/prev 不空换）──

    @Test
    fun `skipToNext - 暂停态换项后起播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.pause()                                            // 落暂停态
        assertFalse(player.playWhenReady)
        val opsBefore = player.ops.size
        qm.skipToNext()
        assertEquals(1, qm.queueState.value.currentIndex)
        // seek 落项 → 记账 → 补播（与 playAtLocked 同序）
        assertEquals(listOf("seekToIndex(1,0)", "play"), player.ops.drop(opsBefore))
        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
        assertTrue(qm.playback.value.playingIntent)
    }

    @Test
    fun `skipToPrevious - 暂停态回退后起播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 2, source = src)
        qm.pause()
        val opsBefore = player.ops.size
        qm.skipToPrevious()
        assertEquals(1, qm.queueState.value.currentIndex)
        assertEquals(listOf("seekToIndex(1,0)", "play"), player.ops.drop(opsBefore))
        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
    }

    @Test
    fun `skipToNext - 播放态回归换项续播不破坏`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        assertTrue(player.isPlaying)
        val opsBefore = player.ops.size
        qm.skipToNext()
        assertEquals(1, qm.queueState.value.currentIndex)
        // 显式跳曲重断言 pWR——seek 照常、play 补播幂等同值（无事件沿）
        assertEquals(listOf("seekToIndex(1,0)", "play"), player.ops.drop(opsBefore))
        assertTrue(player.isPlaying)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `noteFailureAndSkip - 暂停态内部收口跳曲不置播放意图`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.pause()
        val opsBefore = player.ops.size
        assertTrue(qm.noteFailureAndSkip("HTTP_404"))
        assertEquals(1, qm.queueState.value.currentIndex)     // 换项照常
        // 内部路径不动播放意图——pause 态不被失败跳曲反夺
        assertTrue(player.ops.drop(opsBefore).none { it == "play" })
        assertFalse(player.playWhenReady)
        assertFalse(qm.playback.value.playingIntent)
    }

    @Test
    fun `skipToNext - REPEAT_ALL 暂停态队尾回卷起播`() = runTest {
        qm = newManager()
        qm.setLoopMode(LoopMode.ALL)
        qm.playQueue(tracks("n", 2), startIndex = 1, source = src)
        qm.pause()
        qm.skipToNext()
        assertEquals(0, qm.queueState.value.currentIndex)     // 模回卷队首
        assertTrue(player.ops.contains("seekToIndex(0,0)"))
        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
    }

    @Test
    fun `skipToNext - REPEAT_OFF 暂停态队尾自然 ENDED 不救回`() = runTest {
        qm = newManager()
        qm.setLoopMode(LoopMode.NONE)                          // 显式 REPEAT_OFF 语义钉
        qm.playQueue(tracks("n", 2), startIndex = 1, source = src)
        qm.pause()
        val opsBefore = player.ops.size
        qm.skipToNext()
        // 非循环越界 = 播完即止——显式跳曲也不把 ENDED 救成播放
        assertEquals(listOf("seekToEnd"), player.ops.drop(opsBefore))
        assertEquals(QueuePlayer.STATE_ENDED, player.playbackState)
        assertFalse(player.playWhenReady)
        assertFalse(qm.playback.value.playingIntent)
    }

    @Test
    fun `skipToNext - 空队 no-op 不误起播`() = runTest {
        qm = newManager()                                     // 未建队
        qm.skipToNext()
        assertTrue(player.ops.none { it == "play" || it.startsWith("seekTo") })
        assertFalse(qm.playback.value.playingIntent)
    }

    @Test
    fun `skipToPrevious - 暂停态队首夹取重启当前曲起播`() = runTest {
        qm = newManager()
        qm.setLoopMode(LoopMode.NONE)                          // NONE 才夹取（ALL 会回卷队尾）
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.pause()
        val opsBefore = player.ops.size
        qm.skipToPrevious()
        assertEquals(0, qm.queueState.value.currentIndex)     // NONE 头部夹 0
        assertEquals(listOf("seekToIndex(0,0)", "play"), player.ops.drop(opsBefore))
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `skipToNext - 未挂接期显式跳曲带播放意图 attach 续播`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope)
        var activated = 0
        qm.playerActivator = { activated++ }
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src, playWhenReady = false)
        assertEquals(0, activated)                            // 暂停意图建队不拉起
        qm.skipToNext()
        assertEquals(1, qm.queueState.value.currentIndex)
        assertEquals(1, activated)                            // 显式跳曲→意图活→拉起闭环
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.ops.contains("setQueue(3,1,0)"))
        assertTrue(late.isPlaying)                            // attach 按意图起播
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
    fun `replaceUpcoming - 保留 previous、current 清空后续并追加`() = runTest {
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
    fun `togglePlaybackOrder - shuffle 后 unshuffle 还原插入序并保持 NextUp 紧随当前曲`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 6), startIndex = 2, source = src)
        qm.addNext(listOf(track("x1"), track("x2")))        // NextUp=[x1,x2]
        qm.setPlaybackOrder(PlaybackOrder.SHUFFLED)
        var s = qm.queueState.value
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(0, s.currentIndex)
        assertEquals("n3", s.current?.track?.id)
        assertEquals(listOf("x1", "x2"), s.nextUp.map { it.track.id })   // NextUp 锚定保序
        assertEquals(2, s.nextUpCount)
        assertEquals(5, s.mainQueue.size)   // 8 项 = current1 + nextUp2 + main5
        // 还原：previous/main 按 seq 还原插入序，但 NextUp 身份不丢——仍紧随当前曲
        qm.setPlaybackOrder(PlaybackOrder.LINEAR)
        s = qm.queueState.value
        assertEquals(PlaybackOrder.LINEAR, s.order)
        assertEquals(listOf("n1", "n2", "n3", "x1", "x2", "n4", "n5", "n6"), s.ids())
        assertEquals(2, s.currentIndex)
        assertEquals("n3", s.current?.track?.id)
        assertEquals(listOf("x1", "x2"), s.nextUp.map { it.track.id })
        assertEquals(2, s.nextUpCount)
        assertEquals(listOf("n4", "n5", "n6"), s.mainQueue.map { it.track.id })
    }

    // ── Round 2：setPlaybackOrder 整列重排后 NextUp 身份不变量（queueId 锚定）──

    @Test
    fun `setPlaybackOrder - LINEAR 重排后 NextUp 身份保持且紧随当前曲`() = runTest {
        qm = newManager()
        // 乱序态下入队：current=n1，随后点播 x1/x2 成为 NextUp
        qm.playQueue(tracks("n", 5), startIndex = 0, source = src, order = PlaybackOrder.SHUFFLED)
        qm.addNext(listOf(track("x1"), track("x2")))
        var s = qm.queueState.value
        assertEquals(listOf("x1", "x2"), s.nextUp.map { it.track.id })

        val revBefore = s.revision
        qm.setPlaybackOrder(PlaybackOrder.LINEAR)

        s = qm.queueState.value
        assertEquals(PlaybackOrder.LINEAR, s.order)
        assertEquals(listOf("x1", "x2"), s.nextUp.map { it.track.id })   // 同一批曲仍属 NextUp
        assertEquals(2, s.nextUpCount)                                   // 计数与身份集合同步
        assertEquals(listOf("n1", "x1", "x2", "n2", "n3", "n4", "n5"), s.ids())
        assertEquals("n1", s.current?.track?.id)
        assertEquals(listOf("n2", "n3", "n4", "n5"), s.mainQueue.map { it.track.id })
        assertEquals(revBefore + 1, s.revision)                          // revision 语义不变
        assertTrue(player.ops.any { it.startsWith("setQueue(7,0,") })    // 整列重建仍下发播放器
    }

    @Test
    fun `clearNextUp - LINEAR 重排后只清原 NextUp 不误删主队列`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 0, source = src, order = PlaybackOrder.SHUFFLED)
        qm.addNext(listOf(track("x1"), track("x2")))
        qm.setPlaybackOrder(PlaybackOrder.LINEAR)

        qm.clearNextUp()

        val s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "n3", "n4", "n5"), s.ids())      // x1/x2 被清，n4/n5 保留
        assertEquals(0, s.nextUpCount)
        assertEquals(listOf("n2", "n3", "n4", "n5"), s.mainQueue.map { it.track.id })
        assertTrue(player.ops.contains("removeItems(1,2)"))
    }

    @Test
    fun `setPlaybackOrder - SHUFFLED 往返后 NextUp 身份不丢`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 0, source = src)
        qm.addNext(listOf(track("x1"), track("x2")))

        qm.setPlaybackOrder(PlaybackOrder.SHUFFLED)
        var s = qm.queueState.value
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(0, s.currentIndex)
        assertEquals(listOf("x1", "x2"), s.nextUp.map { it.track.id })
        assertEquals(2, s.nextUpCount)

        // 往返：乱序 → 线性 → 乱序，NextUp 仍是同一批曲（线性重排不得污染身份）
        qm.setPlaybackOrder(PlaybackOrder.LINEAR)
        qm.setPlaybackOrder(PlaybackOrder.SHUFFLED)
        s = qm.queueState.value
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(0, s.currentIndex)
        assertEquals("n1", s.current?.track?.id)
        assertEquals(listOf("x1", "x2"), s.nextUp.map { it.track.id })
        assertEquals(2, s.nextUpCount)
        assertEquals(7, s.items.size)

        qm.clearNextUp()
        s = qm.queueState.value
        assertEquals(setOf("n1", "n2", "n3", "n4", "n5"), s.ids().toSet())
        assertEquals(0, s.nextUpCount)
    }

    @Test
    fun `toggleLoopMode - Finamp 次序 NONE-ALL-ONE-NONE`() = runTest {
        qm = newManager()
        // 未泵 init collect——此时读到的是 QueueState 瞬态占位 NONE，
        // 非用户默认读回（默认面钉测见下方「空偏好默认 ALL」用例）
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

    // ── F1：loopMode 真源 = SettingsRepository 用户偏好 ──

    private fun prefsWithLoop(mode: String) =
        preferencesOf(SettingsRepository.KEY_LOOP_MODE to mode)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `init - loopMode 从 settings 偏好恢复`() = runTest {
        qm = QueueManager(
            dao, JsonUtil.json, registry,
            testSettingsRepository(prefsWithLoop("ALL")), backgroundScope,
        )
        runCurrent()                                            // init 恢复读落定
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)
        qm.attachPlayer(player)
        assertEquals(QueuePlayer.REPEAT_ALL, player.repeatMode)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `init - 空偏好默认列表循环 ALL 镜像并投影播放器`() = runTest {
        // 钉默认面：空偏好 → repo 读口兜底 DEFAULT_LOOP_MODE（=ALL）→ 镜像+投影
        qm = QueueManager(
            dao, JsonUtil.json, registry,
            testSettingsRepository(), backgroundScope,
        )
        runCurrent()                                            // init collect 首发落定
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)
        qm.attachPlayer(player)
        assertEquals(QueuePlayer.REPEAT_ALL, player.repeatMode)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `skipToNext - 空偏好默认 ALL 队尾回卷 0 不落 ToEnd`() = runTest {
        // 复合钉（本 feature 的用户面行为差）：从未写过偏好的用户——空偏好
        // 经 init collect 落定 DEFAULT_LOOP_MODE（=ALL），队尾按下一首回卷
        // 队首续播；旧默认 NONE 时代同路径落 seekToEnd → ENDED。
        qm = newManager()                                     // 空偏好——不播种 loop 键
        runCurrent()                                          // init collect 首发落定 ALL
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)
        qm.playQueue(tracks("n", 3), startIndex = 2, source = src)   // 当前即队尾
        assertEquals(QueuePlayer.REPEAT_ALL, player.repeatMode)
        qm.skipToNext()
        assertTrue(player.ops.contains("seekToIndex(0,0)"))   // 回卷队首——非 seekToEnd
        assertTrue(player.ops.none { it == "seekToEnd" })
        assertEquals(0, qm.queueState.value.currentIndex)
        assertTrue(player.playbackState != QueuePlayer.STATE_ENDED)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `init - 脏 loopMode 偏好自愈为默认 ALL`() = runTest {
        qm = QueueManager(
            dao, JsonUtil.json, registry,
            testSettingsRepository(prefsWithLoop("BOGUS")), backgroundScope,
        )
        runCurrent()
        // 白名单外 → repo 读口兜底 DEFAULT_LOOP_MODE（=ALL）自愈
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)
    }

    @Test
    fun `toLoopModeOrDefault - 白名单外脏串与 null 兜底用户默认 ALL`() {
        assertEquals(LoopMode.ALL, "BOGUS".toLoopModeOrDefault())
        assertEquals(LoopMode.ALL, null.toLoopModeOrDefault())
        assertEquals(LoopMode.NONE, "NONE".toLoopModeOrDefault())
        assertEquals(LoopMode.ONE, "ONE".toLoopModeOrDefault())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `setLoopMode - 写穿 settings 偏好`() = runTest {
        val settings = testSettingsRepository()
        qm = newManager(settings)
        qm.setLoopMode(LoopMode.ONE)
        assertEquals(QueuePlayer.REPEAT_ONE, player.repeatMode) // 立即投影播放器
        runCurrent()                                            // fire-and-forget 写落定
        assertEquals("ONE", settings.loopMode.first())
    }

    @Test
    fun `restoreSnapshot - settings 偏好 NONE 覆盖快照 ALL`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        qm.setLoopMode(LoopMode.ALL)
        qm.writeSnapshot()                                      // 快照 loopMode=ALL（遗留字段照写）
        val dao2 = FakeQueueSnapshotDao().also { it.stored = dao.stored }
        val player2 = FakeQueuePlayer()
        // 冷启新装：显式偏好 NONE → settings 覆盖快照 ALL 并校准 repeatMode
        //（空偏好现即默认 ALL——覆盖方向的钉测须显式播种 NONE）
        val qm2 = QueueManager(dao2, JsonUtil.json, TrackRegistry(),
            testSettingsRepository(prefsWithLoop("NONE")), backgroundScope)
        qm2.attachPlayer(player2)
        assertTrue(qm2.restoreSnapshot())
        assertEquals(LoopMode.NONE, qm2.queueState.value.loopMode)
        assertEquals(QueuePlayer.REPEAT_OFF, player2.repeatMode)
    }

    @Test
    fun `restoreSnapshot - 未写偏好默认 ALL 覆盖快照 NONE`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        qm.setLoopMode(LoopMode.NONE)
        qm.writeSnapshot()                                      // 快照 loopMode=NONE（旧默认时代遗留载荷）
        val dao2 = FakeQueueSnapshotDao().also { it.stored = dao.stored }
        val player2 = FakeQueuePlayer()
        // 老用户升级路径：快照存 NONE、新偏好键从未写——repo 读口兜底
        // DEFAULT_LOOP_MODE（=ALL）经 restoreSnapshot 锁外预读覆盖快照字段，
        // 镜像与 player.repeatMode 同校准（与上例「偏好胜快照」同向同机制）
        val qm2 = QueueManager(dao2, JsonUtil.json, TrackRegistry(),
            testSettingsRepository(), backgroundScope)
        qm2.attachPlayer(player2)
        assertTrue(qm2.restoreSnapshot())
        assertEquals(LoopMode.ALL, qm2.queueState.value.loopMode)
        assertEquals(QueuePlayer.REPEAT_ALL, player2.repeatMode)
    }

    // ── B2：loopMode 偏好热同步（init collect 替代一次性 fill） ──

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `loopMode - settings 外部写热同步镜像 collect 不直触 player`() = runTest {
        val settings = testSettingsRepository()
        qm = newManager(settings)
        runCurrent()
        // 空偏好首发即 DEFAULT_LOOP_MODE（=ALL）落镜像
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)
        // 设置页等外部写口直改偏好真源 → collect 热同步镜像（B2）
        settings.setLoopMode("NONE")
        runCurrent()
        assertEquals(LoopMode.NONE, qm.queueState.value.loopMode)
        // collect 侧 repeatMode 校准时机按平台分派：JVM runTest 缺 Main 时
        // withContext(Main.immediate) 降级、写延至下一事件沿对账；native 上
        // Main.immediate 内联即落 player。殊途同归——事件沿后恒与镜像一致。
        player.listener?.onStateChanged()                      // 模拟播放器事件沿
        assertEquals(QueuePlayer.REPEAT_OFF, player.repeatMode)
        // 显式 ALL 同样经热同步落地——setLoopMode 回声亦被同值短路吸收
        settings.setLoopMode("ALL")
        runCurrent()
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)
    }

    // ── B3：通知/外部控制器直改 player.repeatMode → QM 回写链 ──

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onRepeatModeChanged - 外部写回写镜像并写穿偏好`() = runTest {
        val settings = testSettingsRepository()
        qm = newManager(settings)
        // 通知循环钮/SystemUI 径路：直写 player.repeatMode → 事件上抛 QM
        player.repeatMode = QueuePlayer.REPEAT_ALL
        assertEquals(LoopMode.ALL, qm.queueState.value.loopMode)      // 镜像回写
        runCurrent()
        assertEquals("ALL", settings.loopMode.first())                // 偏好写穿
        // QM 命令路径触发的同值事件经镜像守卫幂等吸收——repeatMode 保持落定
        qm.setLoopMode(LoopMode.ONE)
        assertEquals(QueuePlayer.REPEAT_ONE, player.repeatMode)
        assertEquals(LoopMode.ONE, qm.queueState.value.loopMode)
        player.repeatMode = QueuePlayer.REPEAT_OFF
        assertEquals(LoopMode.NONE, qm.queueState.value.loopMode)
    }

    // ── F3：自然播完回卷钉测（FakeQueuePlayer.simulateNaturalEnd） ──

    @Test
    fun `自然播完 - REPEAT_ALL 队尾回卷到 0 且不扰动 NextUp`() = runTest {
        qm = newManager()
        qm.setLoopMode(LoopMode.ALL)
        qm.playQueue(tracks("n", 3), startIndex = 2, source = src) // 当前即队尾
        val nextUpBefore = qm.queueState.value.nextUpCount
        player.simulateNaturalEnd()
        val s = qm.queueState.value
        assertEquals(0, s.currentIndex)                           // 队尾自然完 → 回卷
        assertEquals(nextUpBefore, s.nextUpCount)                 // NextUp 窗口不被回卷扰动
        assertTrue(player.isPlaying)
        assertTrue(player.playWhenReady)                          // 播放意图保留
        assertTrue(qm.playback.value.playingIntent)               // 公开镜像同口径
        assertTrue(player.playbackState != QueuePlayer.STATE_ENDED)
    }

    @Test
    fun `自然播完 - REPEAT_ONE 原地重播不消费 NextUp`() = runTest {
        qm = newManager()
        qm.setLoopMode(LoopMode.ONE)
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        qm.addNext(track("x1"))
        player.positionMs = 5000
        player.simulateNaturalEnd()
        val s = qm.queueState.value
        assertEquals(0, s.currentIndex)                           // 不移位
        assertEquals(1, s.nextUpCount)                            // NextUp 不被消费
        assertEquals(0, player.positionMs)                        // seek0 原地重播
        assertTrue(player.isPlaying)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `自然播完 - REPEAT_OFF 队尾落 ENDED 清播放意图`() = runTest {
        qm = newManager()
        qm.setLoopMode(LoopMode.NONE)                          // 显式 REPEAT_OFF 语义钉
        qm.playQueue(tracks("n", 2), startIndex = 1, source = src)
        player.simulateNaturalEnd()
        assertEquals(QueuePlayer.STATE_ENDED, player.playbackState)
        assertEquals(QueuePlayer.STATE_ENDED, qm.playback.value.playbackState)
        assertFalse(qm.playback.value.playingIntent)              // ENDED 检出 → 意图清
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertFalse(late.playWhenReady)                           // 播完队列不回放锚
    }

    @Test
    fun `removeQueueItem - 移除队尾当前项播放器落 ENDED`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 2, source = src)
        qm.removeQueueItem(2)                                     // 队尾当前项 → ExoPlayer 契约 ENDED
        val s = qm.queueState.value
        assertEquals(1, s.currentIndex)                           // 夹到新末位
        assertEquals(QueuePlayer.STATE_ENDED, player.playbackState)
        assertFalse(qm.playback.value.playingIntent)              // ENDED 检出 → 意图清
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
        // F1：loopMode 真源在偏好——新装 settings 带 ALL 才保持原断言口径
        val settings2 =
            testSettingsRepository(preferencesOf(SettingsRepository.KEY_LOOP_MODE to "ALL"))
        val qm2 = QueueManager(dao2, JsonUtil.json, registry2, settings2, backgroundScope)
        qm2.attachPlayer(player2)
        assertTrue(qm2.restoreSnapshot())

        val s = qm2.queueState.value
        assertEquals(listOf("n1", "n2", "n3", "x1", "n4", "n5"), s.ids())
        assertEquals(2, s.currentIndex)
        assertEquals(1, s.nextUpCount)
        assertEquals(LoopMode.ALL, s.loopMode)
        assertEquals(QueuePlayer.REPEAT_ALL, player2.repeatMode)
        assertEquals(src, s.source)
        assertEquals("n3", s.current?.track?.id)
        assertFalse(player2.isPlaying)                       // 恢复后不自动播（§9.6）
        assertFalse(player2.playWhenReady)
        assertTrue(player2.ops.contains("setQueue(6,2,0)"))
        assertEquals(6, registry2.size)
        // F5：version 经 @EncodeDefault(ALWAYS) 显式落盘——版本闸有真载荷可判
        assertTrue(savedJson.contains("\"version\":1"))
        assertEquals(1, JsonUtil.json.decodeFromString<QueueSnapshot>(savedJson).version)
    }

    @Test
    fun `restoreSnapshot - 空表与坏行兜底返回 false`() = runTest {
        qm = newManager()
        assertFalse(qm.restoreSnapshot())                    // 无行
        dao.stored = io.github.aimkiray.meowsync.core.data.QueueSnapshotEntity(1, "{bad json", 0)
        assertFalse(qm.restoreSnapshot())                    // 解析失败 → 删行
        assertNull(dao.stored)
    }

    @Test
    fun `restoreSnapshot - version 不符拒绝恢复并删行`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        qm.writeSnapshot()
        // F5：version 现显式落盘——伪造异版本载荷（其余字段保持合法）验版本闸实拦
        val foreign = dao.stored!!.json.replace("\"version\":1", "\"version\":2")
        assertTrue(foreign.contains("\"version\":2"))
        val dao2 = FakeQueueSnapshotDao().also {
            it.stored = io.github.aimkiray.meowsync.core.data.QueueSnapshotEntity(1, foreign, 0)
        }
        val player2 = FakeQueuePlayer()
        // 冷启新装：活队列为空才走到快照闸（活队列优先短路须绕开）
        val qm2 = QueueManager(dao2, JsonUtil.json, TrackRegistry(),
            testSettingsRepository(), backgroundScope)
        qm2.attachPlayer(player2)
        assertFalse(qm2.restoreSnapshot())                   // 版本闸拒绝
        assertNull(dao2.stored)                              // 异版本行已清
        assertTrue(qm2.queueState.value.items.isEmpty())     // 未落成队列
    }

    @Test
    fun `restoreSnapshot - 恢复载荷整列重铸 queueId 不沿用磁盘 id（R6-03）`() = runTest {
        // 磁盘载荷含 queueId=1/2 条目（旧进程写出的原值——VERSION=1 合法帧）
        val diskItems = listOf(
            QueueSnapshot.SnapshotItem(queueId = 1, seq = 1, track = track("a1"), source = src),
            QueueSnapshot.SnapshotItem(queueId = 2, seq = 2, track = track("a2"), source = src),
        )
        dao.stored = io.github.aimkiray.meowsync.core.data.QueueSnapshotEntity(
            id = 1,
            json = JsonUtil.json.encodeToString(
                QueueSnapshot(
                    savedAt = 0L,
                    items = diskItems,
                    currentIndex = 0,
                    nextUpCount = 0,
                    order = PlaybackOrder.LINEAR,
                    loopMode = LoopMode.NONE,
                    source = src,
                    positionMs = 5_000,
                ),
            ),
            updatedAt = 0,
        )
        qm = newManager()
        // R6-03 反例序：新进程用户先播 B——本进程 mint 水位从 1 起，
        // B 条目铸 queueId=1（与磁盘载荷撞号）；随后 clearAll 落空队
        qm.playQueue(listOf(track("b1")), 0, src)
        runCurrent()
        assertEquals(1L, qm.queueState.value.current!!.queueId)
        qm.clearAll()
        runCurrent()

        // 恢复：活队列空 → 装回磁盘载荷——整列重铸发新实例身份
        assertTrue(qm.restoreSnapshot())
        val restored = qm.queueState.value.items
        assertEquals(listOf("a1", "a2"), restored.map { it.track.id })
        // 恢复条目 queueId 全 ≠1（不撞 B 已铸值）且逐位 ≠ 磁盘载荷原值
        assertTrue(restored.none { it.queueId == 1L })
        restored.forEachIndexed { i, item ->
            assertTrue(item.queueId != diskItems[i].queueId)
        }
        assertEquals(restored.map { it.queueId }.sorted(), restored.map { it.queueId })

        // 迟到的 B 命令（发起时 current=B 的 queueId=1）：current 已是重铸
        // 恢复条目 → 锁内 expectedQueueId 校验拒（不寻 A 的位置）
        assertEquals(5_000L, player.positionMs)                // setQueue 落位
        qm.seekTo(60_000, expectedQueueId = 1L)
        runCurrent()
        assertEquals(5_000L, player.positionMs)
        assertTrue(player.ops.none { it.startsWith("seekToPosition") })
    }

    @Test
    fun `restoreSnapshot - SHUFFLED 快照保磁盘 seq 插入序 还原 LINEAR 不乱（R7-02）`() = runTest {
        // 磁盘载荷按播放（乱序）序存 [B,A]——seq 记插入序（A=1/B=2，与列表序
        // 非单调）。旧实现按列表序重铸 seq 会把 B 洗成 seq=1 → unshuffle
        // 还原成 [B,A]（B 由「下一首」变「上一首」的插入序错乱）
        val diskItems = listOf(
            QueueSnapshot.SnapshotItem(queueId = 7, seq = 2, track = track("b1"), source = src),
            QueueSnapshot.SnapshotItem(queueId = 8, seq = 1, track = track("a1"), source = src),
        )
        dao.stored = io.github.aimkiray.meowsync.core.data.QueueSnapshotEntity(
            id = 1,
            json = JsonUtil.json.encodeToString(
                QueueSnapshot(
                    savedAt = 0L,
                    items = diskItems,
                    currentIndex = 0,
                    nextUpCount = 0,
                    order = PlaybackOrder.SHUFFLED,
                    loopMode = LoopMode.NONE,
                    source = src,
                    positionMs = 5_000,
                ),
            ),
            updatedAt = 0,
        )
        qm = newManager()
        assertTrue(qm.restoreSnapshot())

        var s = qm.queueState.value
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(listOf("b1", "a1"), s.ids())              // 播放序原样装回
        assertEquals(0, s.currentIndex)
        // queueId 整列重铸不沿用磁盘 id；seq 保留磁盘插入序（R7-02）
        assertTrue(s.items.none { it.queueId == 7L || it.queueId == 8L })
        assertEquals(2L, s.items[0].seq)                       // B 的 seq=2
        assertEquals(1L, s.items[1].seq)                       // A 的 seq=1

        // 关乱序 → 按 seq 还原插入序 [A,B]；current 跟 B 落 index 1
        qm.setPlaybackOrder(PlaybackOrder.LINEAR)
        s = qm.queueState.value
        assertEquals(PlaybackOrder.LINEAR, s.order)
        assertEquals(listOf("a1", "b1"), s.ids())
        assertEquals(1, s.currentIndex)
        assertEquals("b1", s.current?.track?.id)

        // seq 水位抬过恢复集——后铸条目排在恢复序列之后
        //（否则后插入的曲在下次 unshuffle 时插进恢复序列中段）
        qm.addToQueue(listOf(track("c1")))
        s = qm.queueState.value
        assertEquals(listOf("a1", "b1", "c1"), s.ids())
        assertEquals(3L, s.items.last().seq)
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
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope)   // 不 attach 先建队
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
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope) // 不 attach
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
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope)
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

    // ── P1/P2 回归：缓冲期意图口径 + 未挂接期拉起闭环 + 外部意图回写 ──

    @Test
    fun `togglePlayPause - 缓冲期 pWR＝true isPlaying＝false 点按即暂停`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        // 缓冲期窗口：意图在播但实物未响（原死窗——isPlaying 口径把暂停误翻 play）
        player.isPlaying = false
        player.playbackState = QueuePlayer.STATE_BUFFERING
        val opsBefore = player.ops.toList()
        qm.togglePlayPause()
        assertEquals(listOf("pause"), player.ops.drop(opsBefore.size))
        assertFalse(player.playWhenReady)
        assertFalse(qm.playback.value.playWhenReady)
        // 再点 → play（意图位双向可翻转，不被死窗卡死）
        qm.togglePlayPause()
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `togglePlayPause - ENDED 态 pWR 残留 true 按播完处理`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        // ExoPlayer 播完仍留 pWR=true——图标口径「显示▶点下必 play」。
        // fake 已模拟平台 no-op：ENDED 态裸 play() 记 play-ended-stuck 且留
        // ENDED（假绿无处遁形）——真钉要求 QM 先 seek 回曲首再播
        player.playbackState = QueuePlayer.STATE_ENDED
        val opsBefore = player.ops.toList()
        qm.togglePlayPause()
        assertEquals(listOf("seekToIndex(0,0)", "play"), player.ops.drop(opsBefore.size))
        assertTrue(player.isPlaying)
        assertEquals(QueuePlayer.STATE_READY, player.playbackState)
    }

    @Test
    fun `play - ENDED 态复活回队首再播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        player.playbackState = QueuePlayer.STATE_ENDED
        val opsBefore = player.ops.toList()
        qm.play()
        // B1 产品决策：ENDED 后按播 = 整队从队首重播——seek 目标是 0 而非
        // 尾曲原位（旧 `seekToIndex(1,0)` 是 media3 默认的当前项重播）
        assertEquals(listOf("seekToIndex(0,0)", "play"), player.ops.drop(opsBefore.size))
        assertTrue(player.ops.none { it == "play-ended-stuck" })
        assertTrue(player.isPlaying)
        assertEquals(0, qm.queueState.value.currentIndex)           // 镜像回队首
    }

    @Test
    fun `togglePlayPause - ENDED 态队尾复活同样回队首`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 2, source = src)   // ENDED 于队尾
        player.playbackState = QueuePlayer.STATE_ENDED
        val opsBefore = player.ops.toList()
        qm.togglePlayPause()
        assertEquals(listOf("seekToIndex(0,0)", "play"), player.ops.drop(opsBefore.size))
        assertEquals(0, qm.queueState.value.currentIndex)
    }

    @Test
    fun `onStateChanged - ENDED 检出清 shouldBePlaying detach 后 attach 不回放`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 2), startIndex = 0, source = src)
        // 平台 ENDED 事件（自然播完/seekCurrentToEnd 同通道）——记账意图即清
        player.playbackState = QueuePlayer.STATE_ENDED
        player.listener?.onStateChanged()
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        // 播完队列不回放陈旧意图：attach 落定暂停而非续播
        assertFalse(late.playWhenReady)
        assertFalse(late.isPlaying)
    }

    @Test
    fun `seekCurrentToEnd - 落 ENDED 经事件通道清意图`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 2), startIndex = 0, source = src)
        player.seekCurrentToEnd()                                  // fake 置 ENDED + 上报
        assertEquals(QueuePlayer.STATE_ENDED, player.playbackState)
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertFalse(late.playWhenReady)
    }

    @Test
    fun `detach - 意图存活时镜像 pWR 保意图位 图标与 toggle 判据一致`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 2), startIndex = 0, source = src)
        qm.detachPlayer()
        // 未挂接期镜像 pWR=shouldBePlaying——意图存活显 ⏸
        val p = qm.playback.value
        assertTrue(p.playWhenReady)
        assertTrue(p.playingIntent)
        assertFalse(p.isPlaying)
        // toggle 判据同口径：detach 期点按即 pause（意图可关）
        qm.togglePlayPause()
        assertFalse(qm.playback.value.playWhenReady)
        assertFalse(qm.playback.value.playingIntent)
    }

    @Test
    fun `play - 空队列不记意图不拉起 后续 attach 不开播`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope)   // 不 attach
        var activated = 0
        qm.playerActivator = { activated++ }
        qm.play()                                             // 空队 play → 纯 no-op
        assertEquals(0, activated)
        assertFalse(qm.playback.value.playingIntent)
        // 后续入队不自动开播——陈旧 shouldBePlaying 不再漂移
        qm.addNext(track("x1"))
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertFalse(late.playWhenReady)
        assertFalse(late.isPlaying)
    }

    @Test
    fun `playQueue - 未挂接期建队回调拉起钩 attach 回放意图`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope)  // 不 attach
        var activated = 0
        qm.playerActivator = { activated++ }
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        assertEquals(1, activated)                             // 拉起钩被回调
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.ops.contains("setQueue(3,1,0)"))
        assertTrue(late.isPlaying)                             // attach 按记账意图续播
    }

    @Test
    fun `pause - 未挂接期回调拉起钩 暂停意图随 attach 落定`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope)
        var activated = 0
        qm.playerActivator = { activated++ }
        // 暂停意图建队不拉起（无播放意图）；detach 期 pause 仍回调拉起钩——
        // 挂接后把「已暂停」落定到播放器，防拉起链带过期播放意图落地
        qm.playQueue(tracks("n", 2), startIndex = 0, source = src, playWhenReady = false)
        assertEquals(0, activated)
        qm.pause()
        assertEquals(1, activated)
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertFalse(late.playWhenReady)
        assertFalse(late.isPlaying)
    }

    @Test
    fun `onPlayWhenReadyChanged - 外部暂停意图回写记账 detach 后不回放旧意图`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 0, source = src)
        assertTrue(player.playWhenReady)
        // 外部控制（通知栏暂停/音频焦点）直接翻转播放器 pWR——事件回写记账
        player.flipPlayWhenReady(false)
        player.isPlaying = false
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        // shouldBePlaying 已随外部暂停翻 false——attach 回放出暂停而非旧播放意图
        assertFalse(late.playWhenReady)
        assertFalse(late.isPlaying)
    }

    // ── F-01 反例钉（R-queue-cluster ③）：delta<0 回退/回卷后窗口随 currentIndex 重建 ──

    /**
     * 回退后窗口重锚定：`items=[n1..n5] cur=2`，`addNext(x1)` →
     * items=[n1,n2,n3,x1,n4,n5]、nextUp=[x1@3]；`skipToPrevious` 回退到 1
     * ——新窗口 items[2]=n3 的 queueId 入集（旧「窗口即计数切片」语义逐位
     * 恢复），滞留成员 x1 滑出窗口出集；随后 `clearNextUp` 的 state 身份删
     * 与 player 连续位段删删到同一区间——修复前 state 删 x1(下标3)/player
     * 删 n3(下标2) → 两侧 items 永久 desync。
     */
    @Test
    fun `回退 transition - NextUp 窗口随 currentIndex 回滑重建 clearNextUp 双侧一致`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 5), startIndex = 2, source = src)
        qm.addNext(track("x1"))
        var s = qm.queueState.value
        assertEquals(listOf("x1"), s.nextUp.map { it.track.id })

        qm.skipToPrevious()                                       // transition cur 2→1
        s = qm.queueState.value
        assertEquals(1, s.currentIndex)
        assertEquals("n2", s.current?.track?.id)
        // 回滑窗口 items[2]=n3 入集；x1 已滑出窗口（投影与旧窗口语义一致：
        // 待播=[n3]、x1 落回队列区前部——播放序实际亦 n3 先于 x1）
        assertEquals(listOf("n3"), s.nextUp.map { it.track.id })
        assertEquals(1, s.nextUpCount)
        assertEquals(listOf("x1", "n4", "n5"), s.mainQueue.map { it.track.id })

        qm.clearNextUp()
        s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "x1", "n4", "n5"), s.ids())
        assertEquals(0, s.nextUpCount)
        assertTrue(player.ops.contains("removeItems(2,1)"))
        // 双轨删同区间的直接证据：state 与 player 槽位逐位一致
        assertEquals(s.ids(), player.items.map { it.track.id })
    }

    /**
     * 「被回卷重新领先的曲」补回集：前进 transition 消费掉的成员（出集）在
     * 回退后重新落入新窗口 → 按位次重新入集；窗口外的旧成员出集。
     * items=[n1,x2,x1,n2,n3,n4] cur=0 ids={x2,x1}；前进 0→1 消费 x2
     *（ids→{x1}）；回退 1→0 窗口回滑为 items[1..1]={x2}——x2 补回、x1 出集
     *（与旧计数窗口逐位同口径）。
     */
    @Test
    fun `回退 transition - 前进消费成员回退后随窗口位次补回`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 0, source = src)
        qm.addNext(track("x1"))
        qm.addNext(track("x2"))                                   // items=[n1,x2,x1,n2,n3,n4]
        var s = qm.queueState.value
        assertEquals(listOf("x2", "x1"), s.nextUp.map { it.track.id })

        player.seekToIndex(1, 0)                                  // 前进 transition 消费 x2
        s = qm.queueState.value
        assertEquals(1, s.currentIndex)
        assertEquals(listOf("x1"), s.nextUp.map { it.track.id })

        qm.skipToPrevious()                                       // 回退 1→0
        s = qm.queueState.value
        assertEquals(0, s.currentIndex)
        assertEquals(listOf("x2"), s.nextUp.map { it.track.id })  // x2 重新领先 → 补回集
        assertEquals(1, s.nextUpCount)
        assertEquals(listOf("x1", "n2", "n3", "n4"), s.mainQueue.map { it.track.id })
        // 窗口不变式恢复后 clearNextUp 仍双轨同区间
        qm.clearNextUp()
        assertEquals(
            qm.queueState.value.ids(),
            player.items.map { it.track.id },
        )
    }

    // ── F-02 反例钉（R-queue-cluster ⑤-漏报 ii，JVM 侧等价链） ──

    /**
     * `[F(败@0 滞留), X(当前@1)]` 删队尾当前项 X → 夹位 F 的结构性 ENDED：
     * iOS `ended` 位 ENDED 恒按自然播完清——滞留 `slot.failed`（fake 等价物
     * `endedIsFailure`）不得把该 ENDED 误判为失败派生而保 `shouldBePlaying`
     *（修复前意图误留 → detach→attach 回放陈旧意图、`retryCurrent` 门误放行）。
     * 前置锚先证失败派生 ENDED 确实保意图（retryCurrent 门放行），再证
     * 结构性 ENDED 落地后意图已清（门拦截 + attach 不回放）。
     */
    @Test
    fun `removeQueueItem - 队尾当前项移除落结构性ENDED 滞留失败面不误留意图`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 2), startIndex = 1, source = src) // cur=1=队尾
        // 滞留失败面供值（iOS slot.failed→派生 ENDED 等价序列）→ 意图保留
        player.endedIsFailure = true
        player.playbackState = QueuePlayer.STATE_ENDED
        player.listener?.onStateChanged()
        val opsBefore = player.ops.size
        qm.retryCurrent()
        assertTrue(
            player.ops.drop(opsBefore).any { it.startsWith("play") },
            "前置锚：失败派生 ENDED 未保留意图（retryCurrent 门被拦）",
        )

        qm.removeQueueItem(1)                                      // 删队尾当前项 → 结构性 ENDED
        assertEquals(QueuePlayer.STATE_ENDED, player.playbackState)
        assertFalse(player.endedIsFailure)                         // 结构性 ENDED 清失败派生位
        // 意图已清：retryCurrent 门拦截（不再有 play* 下落）
        val opsBeforeRetry = player.ops.size
        qm.retryCurrent()
        assertTrue(
            player.ops.drop(opsBeforeRetry).none { it.startsWith("play") },
            "结构性 ENDED 后滞留失败面误留意图——retryCurrent 门误放行",
        )
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertFalse(late.playWhenReady, "结构性 ENDED 意图误留——attach 回放陈旧意图")
        assertFalse(late.isPlaying)
    }

    // ── 换源重物化（§5.3 refreshCurrentStream）──

    @Test
    fun `refreshCurrentStream - 非正播同曲走清物化支 零播放扰动`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)   // current=n2
        val opsBefore = player.ops.size
        qm.refreshCurrentStream("n1")                                 // n1 在队非 current → F-01 清物化支
        qm.refreshCurrentStream("nonexistent")                        // 不在队 → 零调用
        // 非 current 同 id 项也收 refreshItem——fake 记账即调用面缝；
        // fake 无物化槽模型行为 no-op，真实缝在 iOS 槽清账（iosTest 钉）
        assertEquals(listOf("refreshItem(0)"), player.ops.drop(opsBefore))
        assertEquals("n2", qm.queueState.value.current?.track?.id)
        assertTrue(player.isPlaying)                                  // 在播意图零扰动
    }

    @Test
    fun `refreshCurrentStream - 同曲双份入队 current 与非 current 副本同刷`() = runTest {
        qm = newManager()
        // 同 track.id 双份入队（F-01 附带面——非 current 副本的滞留物化槽同清）
        qm.playQueue(listOf(track("n1"), track("n2"), track("n1")), startIndex = 2, source = src)
        val opsBefore = player.ops.size
        qm.refreshCurrentStream("n1")
        // 下标 0（非 current→清物化支）+ 下标 2（current→保位重物化支）同达
        assertEquals(listOf("refreshItem(0)", "refreshItem(2)"), player.ops.drop(opsBefore))
        assertEquals(2, qm.queueState.value.currentIndex)
    }

    @Test
    fun `refreshCurrentStream - refreshItem 平台异常吞掉 尾步不跳过`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        player.positionMs = 42_000
        // F-04：平台层抛错（非 looper/released player）不穿透——意图重断言/
        // refreshPlayback/schedulePersist 尾步照走（记账不被改写故无腐化）
        player.refreshItemInterceptor = { throw RuntimeException("platform boom") }
        qm.refreshCurrentStream("n2")
        qm.writeSnapshot()
        val snap = JsonUtil.json.decodeFromString<QueueSnapshot>(dao.stored!!.json)
        assertEquals(42_000, snap.positionMs)                         // 位置簿记尾步留证
        // 意图未丢：detach→attach 按 shouldBePlaying 回放仍续播
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.playWhenReady, "refreshItem 异常穿透丢了意图重断言")
        assertTrue(late.isPlaying)
    }

    @Test
    fun `refreshCurrentStream - 未挂接同曲 no-op 不拉起`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope)
        var activated = 0
        qm.playerActivator = { activated++ }
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        // playQueue 未挂接建队+播放意图自身走一次拉起钩（P2 语义）——归零后只测 refresh 腿
        activated = 0
        qm.refreshCurrentStream("n2")
        assertEquals(0, activated)                                    // 无物化产物——不白拉起
        // attach 回放自会走新链（§5.3）——挂接照旧按记账意图续播
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.ops.contains("setQueue(3,1,0)"))
        assertTrue(late.isPlaying)
    }

    @Test
    fun `refreshCurrentStream - 正播同曲 refreshItem 保位、意图间隙改写后重断言`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src)
        player.positionMs = 42_000
        // 间隙改写模拟：物化序列中途外部控制把 pWR 翻 false（Exo 序列的
        // playWhenReady=false 断声沿/ENDED 检出同通道）——QM 序列尾重断言
        player.refreshItemInterceptor = { player.flipPlayWhenReady(false) }
        val opsBefore = player.ops.size
        qm.refreshCurrentStream("n2")
        assertEquals(listOf("refreshItem(1)"), player.ops.drop(opsBefore))
        // 位置簿记：refreshPlayback 采样实时位——快照载荷留 42s
        qm.writeSnapshot()
        val snap = JsonUtil.json.decodeFromString<QueueSnapshot>(dao.stored!!.json)
        assertEquals(42_000, snap.positionMs)
        // 意图重断言证据：detach→attach 按 shouldBePlaying 回放——若间隙
        // 清零未被重断言，回放落定的是暂停而非续播
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.playWhenReady, "间隙改写未被重断言——attach 回放丢播放意图")
        assertTrue(late.isPlaying)
        assertTrue(late.ops.contains("setQueue(3,1,42000)"))          // 原位续播
    }

    @Test
    fun `refreshCurrentStream - 暂停态同曲 refreshItem 后不反夺意图`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 3), startIndex = 1, source = src, playWhenReady = false)
        assertFalse(player.playWhenReady)
        val opsBefore = player.ops.size
        qm.refreshCurrentStream("n2")
        assertEquals(listOf("refreshItem(1)"), player.ops.drop(opsBefore))
        qm.detachPlayer()
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertFalse(late.playWhenReady)                               // 暂停意图保真
        assertFalse(late.isPlaying)
    }

    // ── 点歌 op：insertNextAndPlay（点曲即播、不替换队列）──

    @Test
    fun `insertNextAndPlay - LINEAR 队列插 NextUp 头并跳播 原序与队列级 source 保留`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        val opsBefore = player.ops.size
        qm.insertNextAndPlay(track("x1"), searchSrc)
        val s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "x1", "n3", "n4"), s.ids())   // n→n+1 原序保持 新项落 cur+1
        assertEquals(2, s.currentIndex)
        assertEquals("x1", s.current?.track?.id)
        assertEquals(
            listOf("insertItems(2,1)", "seekToIndex(2,0)", "play"),
            player.ops.drop(opsBefore),
        )
        assertEquals(searchSrc, s.items[2].source)                    // 条目级来源=传入 SEARCH
        assertEquals(src, s.source)                                   // 队列级归属不篡夺
        assertEquals(0, s.nextUpCount)                                // 窗头并入即被跳播消费出集
        assertTrue(player.isPlaying)
    }

    @Test
    fun `insertNextAndPlay - 既有 NextUp 成员跳播后新成员出集旧成员保留`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 0, source = src)
        qm.addNext(track("x1"))                                       // 既有 NextUp 成员
        val opsBefore = player.ops.size
        qm.insertNextAndPlay(track("x2"), searchSrc)
        val s = qm.queueState.value
        // 新成员窗头并入位（insertItems 落 cur+1，x1 被推到其后）——跳播
        // 前进 delta=1 消费窗头新成员出集，旧成员 x1 仍留集
        assertEquals(listOf("n1", "x2", "x1", "n2", "n3", "n4"), s.ids())
        assertEquals(
            listOf("insertItems(1,1)", "seekToIndex(1,0)", "play"),
            player.ops.drop(opsBefore),
        )
        assertEquals(1, s.currentIndex)
        assertEquals(listOf("x1"), s.nextUp.map { it.track.id })
        assertEquals(1, s.nextUpCount)
    }

    @Test
    fun `insertNextAndPlay - 空队列首项提升 current 并开播`() = runTest {
        qm = newManager()
        val opsBefore = player.ops.size
        qm.insertNextAndPlay(track("x1"), searchSrc)
        val s = qm.queueState.value
        assertEquals(listOf("x1"), s.ids())                           // 即建成单曲队列
        assertEquals(0, s.currentIndex)
        assertEquals(
            listOf("insertItems(0,1)", "seekToIndex(0,0)", "play"),
            player.ops.drop(opsBefore),
        )
        assertTrue(player.isPlaying)
        assertTrue(qm.playback.value.playingIntent)
    }

    @Test
    fun `insertNextAndPlay - 空队列未挂接记账拉起 attach 回放开播`() = runTest {
        qm = QueueManager(dao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope) // 不 attach
        var activated = 0
        qm.playerActivator = { activated++ }
        qm.insertNextAndPlay(track("x1"), searchSrc)
        val s = qm.queueState.value
        assertEquals(listOf("x1"), s.ids())
        assertEquals(0, s.currentIndex)
        assertEquals(1, activated)                                    // P2 拉起钩闭环
        assertTrue(qm.playback.value.playingIntent)                   // 记账播放意图成立
        val late = FakeQueuePlayer()
        qm.attachPlayer(late)
        assertTrue(late.ops.contains("setQueue(1,0,0)"))
        assertTrue(late.isPlaying)                                    // attach 按意图起播
    }

    @Test
    fun `insertNextAndPlay - 同 id 在队非 current 位去重跳播不产副本`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 0, source = src)
        val opsBefore = player.ops.size
        qm.insertNextAndPlay(track("n3"), searchSrc)                  // n3 已在下标 2
        val s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "n3", "n4"), s.ids())         // 无副本入队
        assertEquals(2, s.currentIndex)
        assertEquals(listOf("seekToIndex(2,0)", "play"), player.ops.drop(opsBefore))
        assertTrue(player.ops.none { it.startsWith("insertItems") })
    }

    @Test
    fun `insertNextAndPlay - 同 id 命中 current 从头重播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 1, source = src)
        player.positionMs = 8_000
        val opsBefore = player.ops.size
        qm.insertNextAndPlay(track("n2"), searchSrc)                  // n2 即 current——D1 统一口径重播
        val s = qm.queueState.value
        assertEquals(listOf("n1", "n2", "n3", "n4"), s.ids())
        assertEquals(1, s.currentIndex)
        assertEquals(listOf("seekToIndex(1,0)", "play"), player.ops.drop(opsBefore))
        assertEquals(0L, player.positionMs)                           // 从头起播
        assertTrue(player.isPlaying)
    }

    @Test
    fun `insertNextAndPlay - 满队抛 QueueFullException 状态零变更`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("f", QueueManager.MAX_QUEUE_SIZE), startIndex = 0, source = src)
        val before = qm.queueState.value
        val opsBefore = player.ops.toList()
        assertTrue(
            runCatching { qm.insertNextAndPlay(track("x1"), searchSrc) }
                .exceptionOrNull() is QueueFullException,
        )
        assertEquals(before, qm.queueState.value)                     // 队列未被污染（含 revision）
        assertEquals(opsBefore, player.ops)
    }

    @Test
    fun `insertNextAndPlay - SHUFFLED 队列物理序 cur+1 插入跳播`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("s", 6), startIndex = 2, source = src, order = PlaybackOrder.SHUFFLED)
        var s = qm.queueState.value
        assertEquals(0, s.currentIndex)                               // 乱序锚定 index0
        val orderBefore = s.ids()
        val opsBefore = player.ops.size
        qm.insertNextAndPlay(track("x1"), searchSrc)
        s = qm.queueState.value
        assertEquals(PlaybackOrder.SHUFFLED, s.order)
        assertEquals(orderBefore.size + 1, s.items.size)
        assertEquals(orderBefore.take(1) + "x1" + orderBefore.drop(1), s.ids()) // 物理序紧跟位
        assertEquals(1, s.currentIndex)
        assertEquals("x1", s.current?.track?.id)
        assertEquals(
            listOf("insertItems(1,1)", "seekToIndex(1,0)", "play"),
            player.ops.drop(opsBefore),
        )
    }

    @Test
    fun `insertNextAndPlay - 快照含新曲 currentIndex 与 NextUp 计数落终态`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("n", 4), startIndex = 0, source = src)
        qm.addNext(track("x1"))                                       // 遗留成员——终态窗内仍 1
        qm.insertNextAndPlay(track("x2"), searchSrc)
        qm.writeSnapshot()
        val snap = storedSnapshot()
        val s = qm.queueState.value
        assertEquals(s.ids(), snap.items.map { it.track.id })
        assertTrue(snap.items.any { it.track.id == "x2" })            // 新曲落盘
        assertEquals(s.currentIndex, snap.currentIndex)
        assertEquals(1, snap.currentIndex)
        assertEquals(s.nextUpCount, snap.nextUpCount)                 // 计数与终态一致
        assertEquals(1, snap.nextUpCount)
        assertEquals(searchSrc, snap.items[snap.currentIndex].source) // 条目级来源随快照
    }

    @Test
    fun `setVolume - exact value reaches fake player and playback mirror`() = runTest {
        qm = newManager()
        qm.setVolume(0.74f)
        assertEquals(0.74f, player.volume, 0.000001f)
        assertEquals(0.74f, qm.playback.value.volume, 0.000001f)
        assertTrue(player.ops.any { it == "setVolume(0.74)" })

        qm.setVolume(1.4f)
        assertEquals(1f, player.volume, 0.000001f)
        assertEquals(1f, qm.playback.value.volume, 0.000001f)
    }

    @Test
    fun `setVolume - never schedules queue snapshot`() = runTest {
        qm = newManager()
        qm.playQueue(tracks("v", 2), 0, src)
        flushSnapshot()
        val writes = dao.saveCount
        qm.setVolume(0.36f)
        flushSnapshot()
        qm.setVolume(0.72f)
        flushSnapshot()
        assertEquals(writes, dao.saveCount)
    }

    @Test
    fun `volume scalar survives detach and is replayed on attach`() = runTest {
        qm = newManager()
        qm.setVolume(0.23f)
        qm.detachPlayer()
        assertEquals(0.23f, qm.playback.value.volume, 0.000001f)

        val nextPlayer = FakeQueuePlayer()
        qm.attachPlayer(nextPlayer)
        assertEquals(0.23f, nextPlayer.volume, 0.000001f)
        assertEquals(0.23f, qm.playback.value.volume, 0.000001f)
        assertTrue(nextPlayer.ops.any { it == "setVolume(0.23)" })
    }

    @Test
    fun `external volume edge writes back mirror and preference without queue snapshot`() = runTest {
        val settings = testSettingsRepository()
        qm = newManager(settings)
        qm.playQueue(tracks("w", 1), 0, src)
        flushSnapshot()
        val writes = dao.saveCount

        player.volume = 0.82f
        runCurrent()
        assertEquals(0.82f, qm.playback.value.volume, 0.000001f)
        assertEquals(0.82f, settings.playbackVolume.first(), 0.000001f)
        flushSnapshot()
        assertEquals(writes, dao.saveCount)
    }

    @Test
    fun `observeSettingsVolume - switches live player across iPod and Pixel without persisting default`() = runTest {
        val settings = testSettingsRepository()
        settings.setUiChrome(SettingsRepository.UI_CHROME_IPOD)
        qm = newManager(settings)

        val job = backgroundScope.launch { qm.observeSettingsVolume() }
        runCurrent()
        assertEquals(0.5f, player.volume, 0.000001f)
        assertEquals(0.5f, qm.playback.value.volume, 0.000001f)

        // Switching to Pixel with unset saved volume immediately raises live gain to 1.0f.
        settings.setUiChrome(SettingsRepository.UI_CHROME_PIXEL)
        runCurrent()
        assertEquals(1.0f, player.volume, 0.000001f)
        assertEquals(1.0f, qm.playback.value.volume, 0.000001f)

        // Switching back to iPod returns to 0.5f, proving default volume was never persisted.
        settings.setUiChrome(SettingsRepository.UI_CHROME_IPOD)
        runCurrent()
        assertEquals(0.5f, player.volume, 0.000001f)
        assertEquals(0.5f, qm.playback.value.volume, 0.000001f)

        // Once explicitly persisted, chrome switches preserve the saved volume.
        settings.setPlaybackVolume(0.72f)
        runCurrent()
        assertEquals(0.72f, player.volume, 0.000001f)
        settings.setUiChrome(SettingsRepository.UI_CHROME_PIXEL)
        runCurrent()
        assertEquals(0.72f, player.volume, 0.000001f)
        job.cancel()
    }

    @Test
    fun `observeSettingsVolume - setVolume 抛错经 onError 上报且不中断后续同步`() = runTest {
        val settings = testSettingsRepository()
        settings.setUiChrome(SettingsRepository.UI_CHROME_IPOD)
        val delegate = FakeQueuePlayer()
        var failNext = false
        val flakyPlayer = object : QueuePlayer by delegate {
            override var volume: Float
                get() = delegate.volume
                set(value) {
                    if (failNext) {
                        failNext = false
                        throw IllegalStateException("player volume write failed")
                    }
                    delegate.volume = value
                }
        }
        qm = newManager(settings)
        qm.attachPlayer(flakyPlayer)
        failNext = true
        val errors = mutableListOf<Throwable>()
        val job = backgroundScope.launch {
            qm.observeSettingsVolume(onError = { errors += it })
        }
        runCurrent()
        assertEquals(1, errors.size)
        assertTrue(errors.single() is IllegalStateException)

        // Observer stays alive and applies subsequent volume changes cleanly.
        settings.setPlaybackVolume(0.76f)
        runCurrent()
        assertEquals(0.76f, delegate.volume, 0.000001f)
        job.cancel()
    }
}
