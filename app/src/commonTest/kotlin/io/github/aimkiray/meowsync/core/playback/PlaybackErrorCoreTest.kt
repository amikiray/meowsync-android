package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * `PlaybackErrorCore` 四臂分发 + 瞬时退避链 commonTest 钉测——P1 上提后
 * 单源钉死（对照 androidUnitTest `PlaybackErrorHandlerTest` 同口径链路用例；
 * 原两端近逐字的 `handleTransientError`/`when` 分发已合并到此）。
 *
 * 时钟模型：`launchOnPlayerThread` 缝覆写为 testScope 内联 launch（生产默认
 * `Dispatchers.Main.immediate`——commonTest 无 `Dispatchers.setMain` 面，
 * 与 androidUnitTest `Dispatchers.setMain(StandardTestDispatcher)` 等价的
 * 虚拟钟控制由覆写提供）；`delay` 全落 `testScheduler`，`advanceTimeBy` 驱动。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackErrorCoreTest {

    private val src = QueueSource(QueueItemSourceType.QUEUE, null, "q")

    private fun track(id: String) = Track(id = id, name = "t$id")

    /**
     * 缝观测壳——`launchOnPlayerThread` 覆写为测试 scope 直发（线程收口语义
     * 换虚拟调度器，分发/簿记/退避判定全走 core 真实现）；`fire*` 镜像两端
     * 壳 `when` 分发臂的调用序（新错误到达先 `cancelInFlightRetry` 再进臂）。
     */
    private class TestErrorCore(
        queueManager: QueueManager,
        sessionManager: SessionManager,
        scope: CoroutineScope,
    ) : PlaybackErrorCore(queueManager, sessionManager, scope) {
        var launches = 0

        override fun launchOnPlayerThread(block: suspend () -> Unit): Job {
            launches++
            return scope.launch { block() }
        }

        /** 换项在途退避作废（android `onMediaItemTransition` / iOS queueId 边沿对等面） */
        fun onTransition() = cancelInFlightRetry()

        fun fireTransient(reason: String, retryAfterMs: Long? = null, rateLimited: Boolean = false) {
            cancelInFlightRetry()
            handleTransientError(reason, retryAfterMs, rateLimited)
        }

        fun fireSkipNext(reason: String) {
            cancelInFlightRetry()
            dispatchSkipNext(reason)
        }

        fun fireSessionExpired() {
            cancelInFlightRetry()
            dispatchSessionExpired()
        }

        fun fireLogOnly(message: String) {
            cancelInFlightRetry()
            dispatchLogOnly(message)
        }
    }

    private data class Rig(
        val core: TestErrorCore,
        val player: FakeQueuePlayer,
        val qm: QueueManager,
        val sessionManager: SessionManager,
    )

    private fun TestScope.newRig(): Rig {
        val player = FakeQueuePlayer()
        val qm = QueueManager(
            FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(),
            backgroundScope,
        )
        qm.attachPlayer(player)
        val sm = testSessionManager()
        return Rig(TestErrorCore(qm, sm, backgroundScope), player, qm, sm)
    }

    private suspend fun Rig.playN(n: Int) {
        qm.playQueue(
            tracks = (1..n).map { track("n$it") },
            startIndex = 0,
            source = src,
        )
    }

    // ── 瞬时错误退避链（对照 android 同型用例逐环）──

    @Test
    fun `瞬时错误 - 1s-2s-4s 退避重试当前项不跳格`() = runTest {
        val rig = newRig()
        rig.playN(3)
        val baseOps = rig.player.ops.size

        rig.core.fireTransient("HTTP_429", rateLimited = true)   // attempt1 → 1s
        assertEquals("请求太频繁，稍后自动重试", rig.qm.playback.value.error)
        advanceTimeBy(999); runCurrent()
        assertEquals(baseOps, rig.player.ops.size, "退避中不得动播放器")
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf("play"), rig.player.ops.drop(baseOps))   // retryCurrent→play

        rig.player.playbackState = QueuePlayer.STATE_IDLE        // 重试再败（ERROR 壳）
        rig.core.fireTransient("HTTP_429")                        // attempt2 → 2s
        advanceTimeBy(1_999); runCurrent()
        assertEquals(1, rig.player.ops.drop(baseOps).count { it == "play" })
        advanceTimeBy(1); runCurrent()
        assertEquals(2, rig.player.ops.drop(baseOps).count { it == "play" })

        rig.player.playbackState = QueuePlayer.STATE_IDLE
        rig.core.fireTransient("HTTP_429")                        // attempt3 → 4s
        advanceTimeBy(3_999); runCurrent()
        assertEquals(2, rig.player.ops.drop(baseOps).count { it == "play" })
        advanceTimeBy(1); runCurrent()
        assertEquals(3, rig.player.ops.drop(baseOps).count { it == "play" })

        // 重试不跳格：仍在原项、无 seekToIndex、未标 failedReason
        assertEquals(0, rig.qm.queueState.value.currentIndex)
        assertNull(rig.qm.queueState.value.items[0].failedReason)
        assertTrue(rig.player.ops.drop(baseOps).none { it.startsWith("seekToIndex") })
    }

    @Test
    fun `瞬时错误 - Retry-After 服从服务端延迟`() = runTest {
        val rig = newRig()
        rig.playN(3)
        val baseOps = rig.player.ops.size
        rig.core.fireTransient("HTTP_429", retryAfterMs = 30_000)
        advanceTimeBy(29_999); runCurrent()
        assertEquals(baseOps, rig.player.ops.size)
        advanceTimeBy(1); runCurrent()
        assertTrue(rig.player.ops.drop(baseOps).contains("play"))
    }

    @Test
    fun `瞬时错误 - 重试耗尽收口失败跳曲链不留 ERROR 壳`() = runTest {
        val rig = newRig()
        rig.playN(3)
        rig.core.fireTransient("HTTP_429"); advanceTimeBy(1_000); runCurrent()  // retry1
        rig.core.fireTransient("HTTP_429"); advanceTimeBy(2_000); runCurrent()  // retry2
        rig.core.fireTransient("HTTP_429"); advanceTimeBy(4_000); runCurrent()  // retry3
        val opsBefore = rig.player.ops.size
        rig.core.fireTransient("HTTP_429")   // attempt4 > MAX → noteFailureAndSkip
        runCurrent()
        assertTrue(rig.player.ops.drop(opsBefore).contains("seekToIndex(1,0)"))
        assertEquals(1, rig.qm.queueState.value.currentIndex)
        assertEquals("HTTP_429", rig.qm.queueState.value.items[0].failedReason)
    }

    @Test
    fun `瞬时错误 - 无当前项直接收口提示兜底`() = runTest {
        val rig = newRig()
        // 空队：queueId==null → 不进退避支，直接收口 noteFailureAndSkip（false）→ 兜底提示
        rig.core.fireTransient("NETWORK")
        runCurrent()
        assertEquals("连续播放失败，已停止", rig.qm.playback.value.error)
        assertTrue(rig.player.ops.none { it == "play" })
    }

    @Test
    fun `瞬时错误 - 换项在途退避作废不反夺新项`() = runTest {
        val rig = newRig()
        rig.playN(3)
        val baseOps = rig.player.ops.size
        rig.core.fireTransient("NETWORK")                        // attempt1 → 1s 在途
        rig.core.onTransition()                                   // 换项作废（两端壳各自检出后同调本口）
        advanceTimeBy(10_000); runCurrent()
        assertTrue(rig.player.ops.drop(baseOps).none { it == "play" })
    }

    @Test
    fun `瞬时错误 - 新错误到达重置退避序列`() = runTest {
        val rig = newRig()
        rig.playN(3)
        val baseOps = rig.player.ops.size
        rig.core.fireTransient("NETWORK")                        // attempt1 → 1s
        advanceTimeBy(400)
        rig.core.fireTransient("NETWORK")                        // attempt2 → 2s（前序作废）
        advanceTimeBy(600); runCurrent()                          // t=1.0s：旧序列到点不得触发
        assertTrue(rig.player.ops.drop(baseOps).none { it == "play" })
        advanceTimeBy(1_400); runCurrent()                        // t=2.4s：新序列 2s 到点
        assertEquals(1, rig.player.ops.drop(baseOps).count { it == "play" })
    }

    @Test
    fun `瞬时错误 - 提示选型 rateLimited vs 网络瞬断`() = runTest {
        val rig = newRig()
        rig.playN(3)
        rig.core.fireTransient("HTTP_429", rateLimited = true)
        assertEquals("请求太频繁，稍后自动重试", rig.qm.playback.value.error)
        rig.core.fireTransient("NETWORK", rateLimited = false)
        assertEquals("网络中断，稍后自动重试", rig.qm.playback.value.error)
    }

    // ── 其余三臂分发 ──

    @Test
    fun `SKIP_NEXT 臂 - 标 failedReason 跳后继 连失败封顶提示`() = runTest {
        val rig = newRig()
        rig.playN(3)
        val baseOps = rig.player.ops.size
        rig.core.fireSkipNext("UNLOCK_FAILED")
        runCurrent()
        assertEquals(1, rig.qm.queueState.value.currentIndex)
        assertEquals("UNLOCK_FAILED", rig.qm.queueState.value.items[0].failedReason)
        assertTrue(rig.player.ops.drop(baseOps).contains("seekToIndex(1,0)"))
    }

    @Test
    fun `SESSION_EXPIRED 臂 - 会话落 LOGGED_OUT`() = runTest {
        val rig = newRig()
        rig.core.fireSessionExpired()
        runCurrent()
        assertEquals(SessionManager.SessionState.LOGGED_OUT, rig.sessionManager.state.value)
    }

    @Test
    fun `LOG_ONLY 臂 - 提示落镜像并暂停收口 预算复位`() = runTest {
        val rig = newRig()
        rig.playN(3)
        val baseOps = rig.player.ops.size
        rig.core.fireTransient("NETWORK")                        // attempt1 记账
        rig.core.fireLogOnly("硬错误提示")
        runCurrent()
        assertEquals("硬错误提示", rig.qm.playback.value.error)
        assertEquals(listOf("pause"), rig.player.ops.drop(baseOps))
        // 用户再次起播后，LOG_ONLY 已复位预算——下一瞬时错误回 attempt1（1s 而非 2s）
        rig.qm.play()
        val afterPlayOps = rig.player.ops.size
        rig.core.fireTransient("NETWORK")
        advanceTimeBy(999); runCurrent()
        assertTrue(rig.player.ops.drop(afterPlayOps).none { it == "play" })
        advanceTimeBy(1); runCurrent()
        assertEquals(1, rig.player.ops.drop(afterPlayOps).count { it == "play" })
    }
}
