package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * `PlaybackControllerCore` 命令门面/合流骨架 commonTest 钉测——P1 上提后
 * 单源钉死（两端 actual 命令体已合并到此；平台执行体由各自侧壳钉测/集成
 * 验收覆盖）。
 *
 * 覆盖：
 * - `playback` 双源合流（QM 事件镜像字段透传 + `_poll` 位覆写）与
 *   `queueState` 透传、`POSITION_POLL_MS` 心跳节拍（`pollPositionHeartbeat`）；
 * - 14 命令的「线程收口→拉起→委派 QueueManager」骨架：`onPlayerThread`
 *   包裹计数、每命令恰好一次 `ensureServiceUp`（`setSpeed`/`clearError`
 *   不拉起——与原两端逐字口径一致）、QM/player 落点逐个钉死；
 * - `playQueue` 前后奏缝：ios 式 `beforePlayQueue`（前奏见空队）+
 *   `afterPlayQueueEnqueued`（尾步见新队）；android 式 no-op 前奏 +
 *   QM 内部 `requestPlayer→playerActivator` 拉起（记账先行顺序不变式）；
 * - `playerActivator` 接线：core init 注入的钩默认分发到 `ensureServiceUp`。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerCoreTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-1", "测试歌单")

    private fun track(id: String) = Track(id = id, name = "t$id")
    private fun tracks(n: Int) = (1..n).map { track("$it") }

    /**
     * 缝观测壳——默认形态 = android 轮廓（直调收口/no-op 前奏/activator→
     * ensureServiceUp）；`iosLike=true` 时覆写前后奏为 iOS 口径
     *（beforePlayQueue→ensureServiceUp、尾步记账）。`events` 记账顺序断言
     * 前后奏/拉起时序；`threadWraps`/`blockingRuns` 钉两条线程收口的
     * 包裹面。
     */
    private class TestControllerCore(
        queueManager: QueueManager,
        settings: SettingsRepository,
        scope: CoroutineScope,
        private val iosLike: Boolean = false,
    ) : PlaybackControllerCore(queueManager, settings, scope) {
        val events = mutableListOf<String>()
        var threadWraps = 0
        var blockingRuns = 0

        override fun ensureServiceUp() {
            events += "ensure"
        }

        override suspend fun <T> onPlayerThread(block: suspend () -> T): T {
            threadWraps++
            return block()
        }

        override fun runOnPlayerThread(block: () -> Unit) {
            blockingRuns++
            block()
        }

        // iOS 口径：attach 先于记账；android 口径（默认）：no-op
        override fun beforePlayQueue() {
            if (iosLike) {
                events += "pre@${queueManager.queueState.value.items.size}"
                ensureServiceUp()
            }
        }

        override suspend fun afterPlayQueueEnqueued() {
            events += "post@${queueManager.queueState.value.items.size}"
        }

        /** `_poll` 位覆写探针——走唯一写口 `emitPoll`（`_poll` private 后直写不可达） */
        fun pumpPoll(positionMs: Long, bufferedMs: Long, owned: Boolean = true) =
            emitPoll(positionMs, bufferedMs, owned)

        /** `pollPositionHeartbeat` 探针（protected → 测试直调口） */
        suspend fun runHeartbeat(isOwned: () -> Boolean, readPosition: () -> Pair<Long, Long>) =
            pollPositionHeartbeat(isOwned, readPosition)
    }

    private fun TestScope.newManager() =
        QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(), backgroundScope)

    private fun TestScope.newController(qm: QueueManager, iosLike: Boolean = false) =
        TestControllerCore(qm, testSettingsRepository(), backgroundScope, iosLike)

    // ── 合流/透传/心跳 ──

    @Test
    fun `playback 双源合流 - 事件镜像透传、poll 位置缓冲覆写`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        runCurrent()                                        // stateIn(Eagerly) 起收
        assertEquals(PlaybackUiState.IDLE, ctl.playback.value)

        ctl.pumpPoll(12_345, 6_789)
        qm.reportPlaybackError("boom")
        runCurrent()
        // 位置/缓冲取 poll 心跳；error 取 QM 事件镜像——两源合一逐字语义
        assertEquals(12_345, ctl.playback.value.positionMs)
        assertEquals(6_789, ctl.playback.value.bufferedMs)
        assertEquals("boom", ctl.playback.value.error)
    }

    @Test
    fun `queueState 透传同一实例 - 队列变化直达`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = newController(qm)
        assertTrue(ctl.queueState === qm.queueState)
        qm.playQueue(tracks(3), 0, src)
        assertEquals(3, ctl.queueState.value.items.size)
    }

    @Test
    fun `pollPositionHeartbeat - 每拍读源喂 playback 位 负值钳零`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        var pos = 1_000L
        var buf = 500L
        val job = launch { ctl.runHeartbeat({ true }) { pos to buf } }
        runCurrent()
        assertEquals(1_000, ctl.playback.value.positionMs)
        assertEquals(500, ctl.playback.value.bufferedMs)
        pos = 2_000; buf = -3                                // 负缓冲 → 钳 0
        advanceTimeBy(PlaybackControllerCore.POSITION_POLL_MS)
        runCurrent()
        assertEquals(2_000, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        advanceTimeBy(PlaybackControllerCore.POSITION_POLL_MS)   // 再一拍同值
        runCurrent()
        assertEquals(2_000, ctl.playback.value.positionMs)
        job.cancel()
    }

    @Test
    fun `pollPositionHeartbeat - 属主闸 owned→misowned→owned 翻转序 real→0→real`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        var owned = true
        var pos = 1_000L
        var buf = 500L
        val job = launch { ctl.runHeartbeat({ owned }) { pos to buf } }
        runCurrent()
        assertEquals(1_000, ctl.playback.value.positionMs)
        assertEquals(500, ctl.playback.value.bufferedMs)
        // 切歌窗：镜像样本陈旧 → misowned → 双字段钳 (0,0)（旧曲位置不得盖
        // 到新曲名下；冻结/残留即病灶）
        owned = false
        pos = 9_999; buf = 8_888
        advanceTimeBy(PlaybackControllerCore.POSITION_POLL_MS)
        runCurrent()
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        // 镜像追平 → owned 恢复 → 读值透传
        owned = true
        pos = 2_000; buf = 600
        advanceTimeBy(PlaybackControllerCore.POSITION_POLL_MS)
        runCurrent()
        assertEquals(2_000, ctl.playback.value.positionMs)
        assertEquals(600, ctl.playback.value.bufferedMs)
        job.cancel()
    }

    @Test
    fun `emitPoll - misowned 写双字段零 owned 透传钳零`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        runCurrent()
        ctl.pumpPoll(3_000, 1_500, owned = false)            // misowned → (0,0)
        runCurrent()
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        ctl.pumpPoll(-7, -9, owned = true)                   // owned 负值 → 钳 0（原语义）
        runCurrent()
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        ctl.pumpPoll(4_000, 2_000, owned = true)             // owned → 透传
        runCurrent()
        assertEquals(4_000, ctl.playback.value.positionMs)
        assertEquals(2_000, ctl.playback.value.bufferedMs)
    }

    // ── 命令门面：收口→拉起→委派 ──

    @Test
    fun `命令门面 - play pause togglePlayPause 逐环落 QueueManager`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = newController(qm)
        qm.playQueue(tracks(3), 0, src)
        runCurrent()
        val baseOps = player.ops.size
        val baseEnsures = ctl.events.count { it == "ensure" }

        ctl.pause()
        ctl.play()
        ctl.togglePlayPause()                               // 播放中 → pause
        ctl.togglePlayPause()                               // 暂停 → play
        assertEquals(
            listOf("pause", "play", "pause", "play"),
            player.ops.drop(baseOps),
        )
        // 每命令恰一次拉起钩 + onPlayerThread 收口
        assertEquals(baseEnsures + 4, ctl.events.count { it == "ensure" })
        assertEquals(4, ctl.threadWraps)
    }

    @Test
    fun `命令门面 - seek next previous skip seekToPosition playAtQueueId 落点`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = newController(qm)
        qm.playQueue(tracks(4), 0, src)
        runCurrent()
        val baseOps = player.ops.size
        val baseEnsures = ctl.events.count { it == "ensure" }

        ctl.seekTo(5_000)
        ctl.next()                                          // 0→1
        ctl.previous()                                      // 1→0
        ctl.skipByOffset(2)                                 // 0→2
        ctl.seekToPosition(3)                               // playAt(3)
        val tailQueueId = qm.queueState.value.items[0].queueId
        ctl.playAtQueueId(tailQueueId)                      // 3→0
        assertEquals(
            listOf(
                "seekToPosition(5000)",
                "seekToIndex(1,0)",
                "seekToIndex(0,0)",
                "seekToIndex(2,0)",
                "seekToIndex(3,0)",
                "seekToIndex(0,0)",
            ),
            player.ops.drop(baseOps).filterNot { it == "play" },
        )
        assertEquals(baseEnsures + 6, ctl.events.count { it == "ensure" })
    }

    @Test
    fun `命令门面 - toggleLoop toggleShuffle 落 QueueManager 模式位`() = runTest {
        val qm = newManager()
        qm.attachPlayer(FakeQueuePlayer())
        val ctl = newController(qm)
        qm.playQueue(tracks(3), 0, src)
        runCurrent()
        val baseEnsures = ctl.events.count { it == "ensure" }

        // 空偏好 → DEFAULT_LOOP_MODE（=ALL）经 init collect 落镜像——切环自 ALL 起
        assertEquals(LoopMode.ALL, ctl.queueState.value.loopMode)
        ctl.toggleLoop()
        assertEquals(LoopMode.ONE, ctl.queueState.value.loopMode)
        ctl.toggleLoop()
        assertEquals(LoopMode.NONE, ctl.queueState.value.loopMode)
        ctl.toggleLoop()
        assertEquals(LoopMode.ALL, ctl.queueState.value.loopMode)
        ctl.toggleShuffle()
        assertEquals(PlaybackOrder.SHUFFLED, ctl.queueState.value.order)
        ctl.toggleShuffle()
        assertEquals(PlaybackOrder.LINEAR, ctl.queueState.value.order)
        assertEquals(baseEnsures + 5, ctl.events.count { it == "ensure" })
    }

    @Test
    fun `setSpeed - 生效当前播放器、DataStore 持久化 不走拉起`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val settings = testSettingsRepository()
        val ctl = TestControllerCore(qm, settings, backgroundScope)
        qm.playQueue(tracks(2), 0, src)
        runCurrent()
        val baseEnsures = ctl.events.count { it == "ensure" }

        ctl.setSpeed(1.5f)
        assertEquals("setSpeed(1.5)", player.ops.last())
        assertEquals(1.5f, settings.playbackSpeed.first())
        // 原两端口径：setSpeed 不经 ensureServiceUp（倍速落点自身幂等）
        assertEquals(baseEnsures, ctl.events.count { it == "ensure" })
        assertEquals(1, ctl.threadWraps)
    }

    @Test
    fun `clearError - runOnPlayerThread 收口单清源`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        qm.reportPlaybackError("boom")
        runCurrent()
        assertEquals("boom", ctl.playback.value.error)

        ctl.clearError()
        runCurrent()
        assertNull(ctl.playback.value.error)
        assertEquals(1, ctl.blockingRuns)
        assertTrue(ctl.events.none { it == "ensure" })      // 不拉起
    }

    // ── playQueue 前后奏缝 + activator 接线 ──

    @Test
    fun `playQueue - iOS 口径前奏 ensure 先于建队 尾步钩见新队`() = runTest {
        val qm = newManager()
        qm.attachPlayer(FakeQueuePlayer())
        val ctl = newController(qm, iosLike = true)
        ctl.playQueue(tracks(3), 0, src, PlaybackOrder.LINEAR)
        // pre 见空队（前奏先于 QM 记账）→ ensure；attach 已在则 activator 不点火；
        // post 见新队（尾步在 QM 落定之后）
        assertEquals(listOf("pre@0", "ensure", "post@3"), ctl.events)
        assertEquals(3, qm.queueState.value.items.size)
        assertEquals(1, ctl.threadWraps)
    }

    @Test
    fun `playQueue - android 口径前奏 no-op QM 内部 activator 拉起 尾步钩`() = runTest {
        val qm = newManager()
        // 不 attach player——QM `requestPlayer→playerActivator` 拉起（生产为
        // ensureController→buildAsync；测里落 default onPlayerActivator=ensure）
        val ctl = newController(qm)
        ctl.playQueue(tracks(2), 0, src, PlaybackOrder.LINEAR)
        // 前奏无 "ensure"（android 前奏 no-op——先行拉起会打乱记账/连接序）；
        // QM 记账途中点火 activator（default → ensureServiceUp）；尾步见新队
        assertEquals(listOf("ensure", "post@2"), ctl.events)
        assertEquals(2, qm.queueState.value.items.size)
    }

    @Test
    fun `playerActivator - core init 接线默认分发 ensureServiceUp`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        val activator = qm.playerActivator
        assertTrue(activator != null)
        activator()
        assertEquals(listOf("ensure"), ctl.events)
    }
}
