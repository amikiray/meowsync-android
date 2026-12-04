package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
 * - `playback` 三路合流（QM 事件镜像字段透传 + `_poll` 样本经 `queueState`
 *   属主投影判据覆写位）与 `queueState` 透传、`POSITION_POLL_MS` 心跳节拍
 *  （`pollPositionHeartbeat`）；属主闸在投影期（R2 终案）——钉「翻转即
 *   投影 0」「新属主首样本不擦」「FakeQueuePlayer 真决策链」；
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

        /** `_poll` 样本注位探针——走唯一写口 `emitPoll`（`_poll` private 后直写不可达） */
        fun pumpPoll(positionMs: Long, bufferedMs: Long, ownerQueueId: Long?) =
            emitPoll(positionMs, bufferedMs, ownerQueueId)

        /** `pollPositionHeartbeat` 探针（protected → 测试直调口） */
        suspend fun runHeartbeat(ownerQueueId: () -> Long?, readPosition: () -> Pair<Long, Long>) =
            pollPositionHeartbeat(ownerQueueId, readPosition)
    }

    private fun TestScope.newManager() =
        QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(), backgroundScope)

    private fun TestScope.newController(qm: QueueManager, iosLike: Boolean = false) =
        TestControllerCore(qm, testSettingsRepository(), backgroundScope, iosLike)

    // ── 合流/透传/心跳 ──

    @Test
    fun `playback 三路合流 - 事件镜像透传、owned poll 样本位置缓冲覆写`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        runCurrent()                                        // stateIn(Eagerly) 起收
        assertEquals(PlaybackUiState.IDLE, ctl.playback.value)

        qm.playQueue(tracks(3), 0, src)
        runCurrent()
        // owned 样本（ownerQueueId == current.queueId）→ 投影透传；空队/
        // misowned 样本一律落 (0,0)（投影判据安全向）
        ctl.pumpPoll(12_345, 6_789, ownerQueueId = qm.queueState.value.current!!.queueId)
        qm.reportPlaybackError("boom")
        runCurrent()
        // 位置/缓冲取 poll 心跳；error 取 QM 事件镜像——三源合一逐字语义
        assertEquals(12_345, ctl.playback.value.positionMs)
        assertEquals(6_789, ctl.playback.value.bufferedMs)
        assertEquals("boom", ctl.playback.value.error)
        // R4-03 戳断言：owned 帧基准戳 = 现 current.queueId
        assertEquals(
            qm.queueState.value.current!!.queueId,
            ctl.playback.value.progressOwnerQueueId,
        )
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
        qm.playQueue(tracks(2), 0, src)
        val qid = qm.queueState.value.current!!.queueId
        var pos = 1_000L
        var buf = 500L
        val job = launch { ctl.runHeartbeat({ qid }) { pos to buf } }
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
    fun `pollPositionHeartbeat - 样本属主标签经投影判据 owned→misowned→owned`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        qm.playQueue(tracks(2), 0, src)
        val qid = qm.queueState.value.current!!.queueId
        var sampledQid: Long? = qid
        var pos = 1_000L
        var buf = 500L
        val job = launch { ctl.runHeartbeat({ sampledQid }) { pos to buf } }
        runCurrent()
        assertEquals(1_000, ctl.playback.value.positionMs)
        assertEquals(500, ctl.playback.value.bufferedMs)
        // 陈旧样本：自供异 queueId（切歌窗内 player 未换项）→ 投影判
        // misowned → (0,0)（旧曲位置不得盖到新曲名下；冻结/残留即病灶）
        sampledQid = qid + 100
        pos = 9_999; buf = 8_888
        advanceTimeBy(PlaybackControllerCore.POSITION_POLL_MS)
        runCurrent()
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        // 属主标签追平 current → owned → 读值透传
        sampledQid = qid
        pos = 2_000; buf = 600
        advanceTimeBy(PlaybackControllerCore.POSITION_POLL_MS)
        runCurrent()
        assertEquals(2_000, ctl.playback.value.positionMs)
        assertEquals(600, ctl.playback.value.bufferedMs)
        job.cancel()
    }

    @Test
    fun `emitPoll - 属主标签原样直写 投影判 misowned→00 owned→透传钳零`() = runTest {
        val qm = newManager()
        val ctl = newController(qm)
        qm.playQueue(tracks(2), 0, src)
        runCurrent()
        val qid = qm.queueState.value.current!!.queueId
        ctl.pumpPoll(3_000, 1_500, ownerQueueId = qid + 100)   // 异属主样本 → 投影 (0,0)
        runCurrent()
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        // R4-03 戳断言：misowned→(0,0) 帧基准戳仍 = 现 current.queueId（非异属主/null）
        assertEquals(qid, ctl.playback.value.progressOwnerQueueId)
        ctl.pumpPoll(-7, -9, ownerQueueId = qid)               // owned 负值 → 钳 0（原语义）
        runCurrent()
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        ctl.pumpPoll(4_000, 2_000, ownerQueueId = qid)         // owned → 透传
        runCurrent()
        assertEquals(4_000, ctl.playback.value.positionMs)
        assertEquals(2_000, ctl.playback.value.bufferedMs)
    }

    @Test
    fun `playback 投影闸 - owned 样本挂屏中 current 翻转即投影00 不推心跳拍`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = newController(qm)
        qm.playQueue(tracks(3), 0, src)
        runCurrent()
        val qidA = qm.queueState.value.current!!.queueId

        // A 曲 owned 样本落屏（R2-01 病灶形态：旧曲位挂到新曲名下近一拍）
        ctl.pumpPoll(73_000, 81_000, ownerQueueId = qidA)
        runCurrent()
        assertEquals(73_000, ctl.playback.value.positionMs)
        assertEquals(81_000, ctl.playback.value.bufferedMs)

        // current.queueId 翻转（A→B）：投影接收 queue 更新即判挂屏样本
        // misowned——(B,0) 同帧原子落定，不等下一拍轮询（不推 POSITION_POLL_MS）
        player.listener?.onItemTransition(1)
        runCurrent()
        assertEquals(1, ctl.queueState.value.currentIndex)
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        // R4-03 戳断言：misowned→(0,0) 帧基准戳仍是 B（投影属主=现 current，非 A/null）
        assertEquals(
            ctl.queueState.value.current!!.queueId,
            ctl.playback.value.progressOwnerQueueId,
        )
    }

    @Test
    fun `playback 投影闸 - 新属主首个 owned 样本不被擦`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = newController(qm)
        qm.playQueue(tracks(3), 0, src)
        runCurrent()
        ctl.pumpPoll(73_000, 81_000, ownerQueueId = qm.queueState.value.current!!.queueId)
        runCurrent()

        // R3-02 序钉：current 翻转 commit 与 B 属主首样本写入落在**同一调度
        // 帧**（不先 drain——store.update 同步翻 B 后即写样本；生产=B 心跳
        // 先于任何过渡 work 落地）。若「翻转即复位」watcher 复活，它在本次
        // drain 内就会把 B 首样本擦回 (0,0)——旧序（drain 后才写）钉不住
        // 该竞写形态。`翻转即投影00` 钉已单列覆盖 settle 后无新心跳的零回退。
        player.listener?.onItemTransition(1)
        val qidB = qm.queueState.value.current!!.queueId
        ctl.pumpPoll(2_500, 3_500, ownerQueueId = qidB)

        // drain 后 B 值透传：投影对 qsB+pB 判 owned，无第二写者擦除（R2-02：
        // watcher 延迟复位擦新属主首样本的竞写形态已结构性缺席）
        runCurrent()
        assertEquals(1, ctl.queueState.value.currentIndex)
        assertEquals(2_500, ctl.playback.value.positionMs)
        assertEquals(3_500, ctl.playback.value.bufferedMs)
        // R4-03 戳断言：owned 透传帧基准戳 = 新属主 queueId
        assertEquals(qidB, ctl.playback.value.progressOwnerQueueId)
        runCurrent()                                          // 再泵一轮——样本滞留
        assertEquals(2_500, ctl.playback.value.positionMs)
        assertEquals(3_500, ctl.playback.value.bufferedMs)
        assertEquals(qidB, ctl.playback.value.progressOwnerQueueId)
    }

    @Test
    fun `pollSampleOf 决策链 - 重建滞留旧 queueId 样本判 misowned 投影00`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = newController(qm)
        qm.playQueue(tracks(2), 0, src)
        runCurrent()
        val oldItems = player.items.toList()
        val oldQueueId = player.currentQueueId!!
        assertEquals(oldQueueId, qm.queueState.value.current!!.queueId)

        // 真决策链（R2-03：与 android 默认 pollSampler 同式——pollSampleOf
        // 采样三值 → emitPoll 携 ownerQueueId 写入 → pollSampleOwned 投影
        // 裁决，非注入 bool）：owned 样本 → 读值透传
        player.positionMs = 12_345
        player.bufferedPositionMs = 6_789
        val s1 = pollSampleOf(player)
        assertTrue(pollSampleOwned(qm.queueState.value, s1.third))
        ctl.pumpPoll(s1.first, s1.second, s1.third)
        runCurrent()
        assertEquals(12_345, ctl.playback.value.positionMs)
        assertEquals(6_789, ctl.playback.value.bufferedMs)

        // 同曲同位整列重建——track.id 同、queueId 实例翻新（F-02 形态）：
        // 异 source 绕开 playQueue 同队重选守卫（QueueManager.kt:255）→ mint
        // 新 queueId；store.current 换新 qid，fake 滞留旧实例身份（样本滞后
        // 于翻转——生产=player 未换项窗）
        val src2 = QueueSource(QueueItemSourceType.PLAYLIST, "pl-2", "另一歌单")
        qm.playQueue(tracks(2), 0, src2)
        runCurrent()
        val newQueueId = qm.queueState.value.current!!.queueId
        assertTrue(newQueueId != oldQueueId)
        player.items = oldItems                                   // fake 滞留旧 qid
        player.positionMs = 9_999
        player.bufferedPositionMs = 8_888

        // 采样得旧属主 → 投影判 misowned → (0,0)（陈旧样本不落新条目名下）
        val s2 = pollSampleOf(player)
        assertEquals(oldQueueId, s2.third)
        assertTrue(!pollSampleOwned(qm.queueState.value, s2.third))
        ctl.pumpPoll(s2.first, s2.second, s2.third)
        runCurrent()
        assertEquals(0, ctl.playback.value.positionMs)
        assertEquals(0, ctl.playback.value.bufferedMs)
        // R4-03 戳断言：(0,0) 帧基准戳 = 新条目 queueId（投影属主=现 current）
        assertEquals(newQueueId, ctl.playback.value.progressOwnerQueueId)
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

        ctl.seekTo(5_000, expectedQueueId = null)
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
    fun `seekTo expectedQueueId 属主校验 - 异条目丢弃 同条目与 null 生效`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = newController(qm)
        qm.playQueue(tracks(2), 0, src)
        runCurrent()
        val qidA = qm.queueState.value.current!!.queueId
        // 切到第二条目（current=A→B）——seek 命令携发起条目身份供锁内校验
        player.listener?.onItemTransition(1)
        runCurrent()
        val qidB = qm.queueState.value.current!!.queueId
        assertTrue(qidB != qidA)
        val baseOps = player.ops.size

        // R5-02 变异点校验：旧帧命令（手势发起于 A）current 已 B → 整条丢弃，
        // player 位置/ops 不动（残拖/旧组合帧回调不误动新条目）
        ctl.seekTo(5_000, expectedQueueId = qidA)
        assertEquals(baseOps, player.ops.size)

        // 同条目戳与无约束（null——iOS 遥控/既有调用点）照常生效
        ctl.seekTo(5_000, expectedQueueId = qidB)
        ctl.seekTo(6_000, expectedQueueId = null)
        assertEquals(
            listOf("seekToPosition(5000)", "seekToPosition(6000)"),
            player.ops.drop(baseOps).filterNot { it == "play" },
        )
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
    fun `setVolume - 钳制写播放器与偏好且不拉起服务`() = runTest {
        val qm = newManager()
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val settings = testSettingsRepository()
        val ctl = TestControllerCore(qm, settings, backgroundScope)
        runCurrent()
        val baseEnsures = ctl.events.count { it == "ensure" }

        ctl.setVolume(0.54f)
        runCurrent()
        assertEquals("setVolume(0.54)", player.ops.last())
        assertEquals(0.54f, player.volume, 0.000001f)
        assertEquals(0.54f, settings.playbackVolume.first(), 0.000001f)
        assertEquals(0.54f, ctl.playback.value.volume, 0.000001f)
        assertEquals(baseEnsures, ctl.events.count { it == "ensure" })
        assertEquals(1, ctl.threadWraps)

        ctl.setVolume(1.4f)
        assertEquals("setVolume(1.0)", player.ops.last())
        assertEquals(1f, player.volume, 0.000001f)
        assertEquals(1f, settings.playbackVolume.first(), 0.000001f)
    }

    @Test
    fun `setVolume - detach 记标量 不拉起且 reattach 重放`() = runTest {
        val qm = newManager()
        val first = FakeQueuePlayer()
        qm.attachPlayer(first)
        val settings = testSettingsRepository()
        val ctl = TestControllerCore(qm, settings, backgroundScope)
        runCurrent()
        val baseEnsures = ctl.events.count { it == "ensure" }
        qm.detachPlayer()

        ctl.setVolume(0.23f)
        runCurrent()
        assertFalse(first.ops.any { it == "setVolume(0.23)" })
        assertEquals(0.23f, ctl.playback.value.volume, 0.000001f)
        assertEquals(0.23f, settings.playbackVolume.first(), 0.000001f)
        assertEquals(baseEnsures, ctl.events.count { it == "ensure" })

        val second = FakeQueuePlayer()
        qm.attachPlayer(second)
        assertTrue(second.ops.any { it == "setVolume(0.23)" })
        assertEquals(0.23f, second.volume, 0.000001f)
    }

    @Test
    fun `setVolume - 并发滚轮突发与 observeSettingsVolume 共行不回跳`() = runTest {
        val settings = testSettingsRepository()
        settings.setUiChrome(SettingsRepository.UI_CHROME_IPOD)
        val qm = QueueManager(
            FakeQueueSnapshotDao(),
            JsonUtil.json,
            TrackRegistry(),
            settings,
            backgroundScope,
        )
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        val ctl = TestControllerCore(qm, settings, backgroundScope)
        val observer = backgroundScope.launch { qm.observeSettingsVolume() }
        runCurrent()
        assertEquals(0.5f, player.volume, 0.000001f)
        player.ops.clear()

        val j1 = launch { ctl.setVolume(0.54f) }
        val j2 = launch { ctl.setVolume(0.58f) }
        val j3 = launch { ctl.setVolume(0.62f) }
        j1.join()
        j2.join()
        j3.join()
        runCurrent()

        val written = player.ops
            .filter { it.startsWith("setVolume(") }
            .map { it.removePrefix("setVolume(").removeSuffix(")").toFloat() }
        assertTrue(written.isNotEmpty())
        for (i in 1 until written.size) {
            assertTrue(
                written[i] >= written[i - 1],
                "volume regressed backwards in burst: $written",
            )
        }
        assertEquals(0.62f, player.volume, 0.000001f)
        assertEquals(0.62f, settings.playbackVolume.first(), 0.000001f)
        observer.cancel()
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
