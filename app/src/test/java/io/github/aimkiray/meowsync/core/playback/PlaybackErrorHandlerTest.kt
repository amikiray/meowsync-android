package io.github.aimkiray.meowsync.core.playback

import android.os.Bundle
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.CleartextPolicyException
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.SharedPrefsCookieStore
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §8.8 `classify` 判定表逐行：
 * 401+x-ms-auth → SESSION_EXPIRED（最高优先）
 * Unplayable → SKIP_NEXT；vault 403/404 → SKIP_NEXT；
 * IO 网络错 / IO_UNSPECIFIED+transientIo → PAUSE_NETWORK；其余 → LOG_ONLY
 *
 * `FakePlaybackException` 走 5 参 protected 构造（纯字段赋值）避开
 * `SystemClock.elapsedRealtime`——JVM 单测可构造 PlaybackException。
 */
private class FakePlaybackException(errorCode: Int, cause: Throwable? = null) :
    PlaybackException("test", cause, errorCode, Bundle.EMPTY, /* timestampMs= */ 0L)

class PlaybackErrorHandlerTest {

    private fun handler(
        queueManager: QueueManager = QueueManager(
            FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(),
            CoroutineScope(Dispatchers.Unconfined),
        ),
        scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
    ): PlaybackErrorHandler = PlaybackErrorHandler(
        queueManager = queueManager,
        sessionManager = SessionManager(SessionCookieJar(SharedPrefsCookieStore(MapSharedPreferences()))),
        scope = scope,
    )

    private fun classify(
        errorCode: Int = 0,
        unplayable: UnplayableReason? = null,
        httpStatus: Int? = null,
        authMarked: Boolean = false,
        transientIo: Boolean = false,
    ) = handler().classify(errorCode, unplayable, httpStatus, authMarked, transientIo)

    @Test
    fun `401 加 x-ms-auth 头 - SESSION_EXPIRED 最高优先`() = runTest {
        assertEquals(
            PlaybackErrorHandler.ErrorAction.SESSION_EXPIRED,
            classify(httpStatus = 401, authMarked = true),
        )
        // 同时裹 Unplayable 也先判会话失效
        assertEquals(
            PlaybackErrorHandler.ErrorAction.SESSION_EXPIRED,
            classify(unplayable = UnplayableReason.UNLOCK_FAILED, httpStatus = 401, authMarked = true),
        )
        // 401 无 auth 头不判会话失效
        assertEquals(
            PlaybackErrorHandler.ErrorAction.LOG_ONLY,
            classify(httpStatus = 401, authMarked = false),
        )
    }

    @Test
    fun `UnplayableException 分类全值域 - SKIP_NEXT`() = runTest {
        for (reason in UnplayableReason.entries) {
            assertEquals(
                "reason=$reason",
                PlaybackErrorHandler.ErrorAction.SKIP_NEXT,
                classify(unplayable = reason),
            )
        }
    }

    @Test
    fun `vault 403 与 404 - SKIP_NEXT`() = runTest {
        assertEquals(PlaybackErrorHandler.ErrorAction.SKIP_NEXT, classify(httpStatus = 403))
        assertEquals(PlaybackErrorHandler.ErrorAction.SKIP_NEXT, classify(httpStatus = 404))
        // 429 限流与 5xx 服务端临时故障走退避重试（PAUSE_NETWORK）；其余 4xx 仅记录
        assertEquals(PlaybackErrorHandler.ErrorAction.PAUSE_NETWORK, classify(httpStatus = 500))
        assertEquals(PlaybackErrorHandler.ErrorAction.PAUSE_NETWORK, classify(httpStatus = 429))
        assertEquals(PlaybackErrorHandler.ErrorAction.LOG_ONLY, classify(httpStatus = 400))
    }

    @Test
    fun `IO 网络错 - PAUSE_NETWORK`() = runTest {
        assertEquals(
            PlaybackErrorHandler.ErrorAction.PAUSE_NETWORK,
            classify(errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
        )
        assertEquals(
            PlaybackErrorHandler.ErrorAction.PAUSE_NETWORK,
            classify(errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT),
        )
    }

    @Test
    fun `IO_UNSPECIFIED 携带可恢复网络标记 - PAUSE_NETWORK`() = runTest {
        assertEquals(
            PlaybackErrorHandler.ErrorAction.PAUSE_NETWORK,
            classify(
                errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                transientIo = true,
            ),
        )
        // 无标记的 IO_UNSPECIFIED 仍是 LOG_ONLY
        assertEquals(
            PlaybackErrorHandler.ErrorAction.LOG_ONLY,
            classify(errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED),
        )
        // 标记不扩散到其他 errorCode
        assertEquals(
            PlaybackErrorHandler.ErrorAction.LOG_ONLY,
            classify(errorCode = 1000, transientIo = true),
        )
    }

    @Test
    fun `isTransientIoCause - ApiException 5xx 429 与超时归类`() {
        assertTrue(ApiException(500, "server", httpStatus = 200).isTransientIoCause())
        assertTrue(ApiException(502, "bad gw", httpStatus = 502).isTransientIoCause())
        assertTrue(ApiException(429, "rate", httpStatus = 200).isTransientIoCause())
        assertTrue(ApiException(429, "rate", httpStatus = 429).isTransientIoCause())
        assertTrue(SocketTimeoutException("read timed out").isTransientIoCause())
        // TimeoutCancellationException 构造器为 internal，须经由 withTimeout 获取真实实例
        val timeoutCause = try {
            runBlocking { withTimeout(1) { delay(Long.MAX_VALUE) } }
            error("withTimeout 未超时")
        } catch (e: TimeoutCancellationException) {
            e
        }
        assertTrue(timeoutCause.isTransientIoCause())
        assertFalse(ApiException(404, "nf", httpStatus = 200).isTransientIoCause())
        assertFalse(ApiException(400, "bad", httpStatus = 400).isTransientIoCause())
        assertFalse(IOException("plain io").isTransientIoCause())
    }

    @Test
    fun `其他错误 - LOG_ONLY`() = runTest {
        assertEquals(PlaybackErrorHandler.ErrorAction.LOG_ONLY, classify(errorCode = 1000))
        assertEquals(PlaybackErrorHandler.ErrorAction.LOG_ONLY, classify())
    }

    // ── §8.8 瞬时错误退避重试链（429「请求太频繁」/5xx/瞬断）──
    //
    // 复现口径：快速连跳把 song_url 打到 429 → resolve 抛 ApiException →
    // ExoPlayer IO_UNSPECIFIED+transientIo → PAUSE_NETWORK。修复前一把
    // pause 死等 ERROR 壳；修复后指数退避重激活当前项，耗尽收口
    // noteFailureAndSkip。虚拟钟：`Dispatchers.setMain(StandardTestDispatcher)`
    // —— handler 的 Main.immediate 协程与 delay 全落 testScheduler。

    /** resolve 链 429 的典型错误形态（`IOException("resolve failed", ApiException)`） */
    private fun transient429(retryAfterMs: Long? = null): PlaybackException =
        FakePlaybackException(
            errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            cause = IOException(
                "resolve failed: 请求太频繁",
                ApiException(429, "请求太频繁", httpStatus = 429, retryAfterMs = retryAfterMs),
            ),
        )

    private data class RetryRig(
        val handler: PlaybackErrorHandler,
        val player: FakeQueuePlayer,
        val qm: QueueManager,
        val handlerScope: CoroutineScope,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun kotlinx.coroutines.test.TestScope.retryRig(): RetryRig {
        val main = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(main)
        val player = FakeQueuePlayer()
        val qm = QueueManager(
            FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(),
            backgroundScope,
        )
        qm.attachPlayer(player)
        val handlerScope = CoroutineScope(Job() + main)
        val handler = handler(queueManager = qm, scope = handlerScope)
        return RetryRig(handler, player, qm, handlerScope)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun RetryRig.playN(n: Int) {
        qm.playQueue(
            tracks = (1..n).map { Track(id = "n$it") },
            startIndex = 0,
            source = QueueSource(QueueItemSourceType.QUEUE, null, "q"),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 429 瞬时错误按 1s-2s-4s 退避重试当前项不跳格`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            val err = transient429()

            rig.handler.onPlayerError(err)                       // attempt1 → 1s
            assertEquals("请求太频繁，稍后自动重试", rig.qm.playback.value.error)
            advanceTimeBy(999); runCurrent()
            assertEquals("退避中不得动播放器", baseOps, rig.player.ops.size)
            advanceTimeBy(1); runCurrent()
            assertEquals(listOf("play"), rig.player.ops.drop(baseOps))   // retryCurrent→play

            rig.player.playbackState = QueuePlayer.STATE_IDLE    // 重试再败（ERROR 壳）
            rig.handler.onPlayerError(err)                       // attempt2 → 2s
            advanceTimeBy(1_999); runCurrent()
            assertEquals(1, rig.player.ops.drop(baseOps).count { it == "play" })
            advanceTimeBy(1); runCurrent()
            assertEquals(2, rig.player.ops.drop(baseOps).count { it == "play" })

            rig.player.playbackState = QueuePlayer.STATE_IDLE
            rig.handler.onPlayerError(err)                       // attempt3 → 4s
            advanceTimeBy(3_999); runCurrent()
            assertEquals(2, rig.player.ops.drop(baseOps).count { it == "play" })
            advanceTimeBy(1); runCurrent()
            assertEquals(3, rig.player.ops.drop(baseOps).count { it == "play" })

            // 重试不跳格：仍在原项、无 seekToIndex、未标 failedReason
            assertEquals(0, rig.qm.queueState.value.currentIndex)
            assertNull(rig.qm.queueState.value.items[0].failedReason)
            assertTrue(rig.player.ops.drop(baseOps).none { it.startsWith("seekToIndex") })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 429 带 Retry-After 服从服务端延迟`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            rig.handler.onPlayerError(transient429(retryAfterMs = 30_000))
            advanceTimeBy(29_999); runCurrent()
            assertEquals(baseOps, rig.player.ops.size)
            advanceTimeBy(1); runCurrent()
            assertTrue(rig.player.ops.drop(baseOps).contains("play"))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 重试耗尽收口失败跳曲链不留 ERROR 壳`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val err = transient429()
            rig.handler.onPlayerError(err); advanceTimeBy(1_000); runCurrent()  // retry1
            rig.handler.onPlayerError(err); advanceTimeBy(2_000); runCurrent()  // retry2
            rig.handler.onPlayerError(err); advanceTimeBy(4_000); runCurrent()  // retry3
            val opsBefore = rig.player.ops.size
            rig.handler.onPlayerError(err)   // attempt4 > MAX → noteFailureAndSkip
            runCurrent()
            assertTrue(rig.player.ops.drop(opsBefore).contains("seekToIndex(1,0)"))
            assertEquals(1, rig.qm.queueState.value.currentIndex)
            assertEquals("HTTP_429", rig.qm.queueState.value.items[0].failedReason)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 退避窗内用户 pause 不反夺`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            rig.handler.onPlayerError(transient429())
            rig.qm.pause()                                     // 退避窗内意图改写
            advanceTimeBy(10_000); runCurrent()
            assertTrue(rig.player.ops.drop(baseOps).none { it == "play" })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 退避挂起可取消 scope 取消不重试`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            rig.handler.onPlayerError(transient429())
            rig.handlerScope.cancel()                          // service 消亡等价
            advanceTimeBy(10_000); runCurrent()
            assertEquals(baseOps, rig.player.ops.size)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 退避窗内新错误重置序列`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            val err = transient429()
            rig.handler.onPlayerError(err)                     // attempt1 → 1s
            advanceTimeBy(400)
            rig.handler.onPlayerError(err)                     // attempt2 → 2s（前序作废）
            advanceTimeBy(600); runCurrent()                   // t=1.0s：旧序列到点不得触发
            assertTrue(rig.player.ops.drop(baseOps).none { it == "play" })
            advanceTimeBy(1_400); runCurrent()                 // t=2.4s：新序列 2s 到点
            assertEquals(1, rig.player.ops.drop(baseOps).count { it == "play" })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 终态错误取消在途退避直跳`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            rig.handler.onPlayerError(transient429())          // attempt1 退避在途
            rig.handler.onPlayerError(                         // 终态到达即跳——不候退避
                FakePlaybackException(
                    errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    cause = IOException(
                        "unplayable:${UnplayableReason.UNLOCK_FAILED}",
                        UnplayableException(UnplayableReason.UNLOCK_FAILED, "n1"),
                    ),
                ),
            )
            runCurrent()
            assertTrue(rig.player.ops.drop(baseOps).contains("seekToIndex(1,0)"))
            advanceTimeBy(10_000); runCurrent()                // 陈旧退避不再落地
            assertEquals(0, rig.player.ops.drop(baseOps).count { it == "play" })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - 换项后新错误从头算退避`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            val err = transient429()
            rig.handler.onPlayerError(err)                     // item0 attempt1
            rig.handler.onPlayerError(err)                     // item0 attempt2
            rig.qm.skipToNext()                                // 换项
            // B4：显式跳曲补播 play×1——重锚 ops 基线，仅退避链的 play 入计数
            val opsAfterSkip = rig.player.ops.size
            rig.handler.onMediaItemTransition(
                null, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            )
            rig.handler.onPlayerError(err)                     // item1 → 回 attempt1（1s 非 2s）
            advanceTimeBy(999); runCurrent()
            assertTrue(rig.player.ops.drop(opsAfterSkip).none { it == "play" })
            advanceTimeBy(1); runCurrent()
            assertTrue(rig.player.ops.drop(opsAfterSkip).any { it == "play" })
        } finally {
            Dispatchers.resetMain()
        }
    }

    // ── 线程违归回归（§8.8/blocker）：QueuePlayer 调用须在播放器应用线程 ──

    @Test
    fun `onPlayerError - SKIP_NEXT 的 player 调用落在 Main 线程`() {
        // 线程归属不能比线程名：全量跑时 runTest 链路装入的协程调试探针会把执行中
        // 的线程名改写成 `fake-main @coroutine#N`——改用 Thread 引用同一性断言
        val mainThread = AtomicReference<Thread>()
        val mainExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "fake-main").also { mainThread.set(it) }
        }
        Dispatchers.setMain(mainExecutor.asCoroutineDispatcher())
        try {
            val player = FakeQueuePlayer()
            // handler scope = Default——与生产 @ApplicationScope 一致；修复前协程体
            // 跑在 worker 线程上，下面的线程断言会失败
            val qm = QueueManager(
                FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(),
                CoroutineScope(Dispatchers.Default),
            )
            qm.attachPlayer(player)
            runBlocking {
                qm.playQueue(
                    tracks = listOf(Track(id = "n1"), Track(id = "n2"), Track(id = "n3")),
                    startIndex = 0,
                    source = QueueSource(QueueItemSourceType.QUEUE, null, "q"),
                )
            }
            val baseline = player.opThreads.size
            val seekLatch = player.expect("seekToIndex")

            handler(queueManager = qm, scope = CoroutineScope(Dispatchers.Default))
                .onPlayerError(
                    FakePlaybackException(
                        errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        cause = IOException(
                            "unplayable:${UnplayableReason.UNLOCK_FAILED}",
                            UnplayableException(UnplayableReason.UNLOCK_FAILED, "n1"),
                        ),
                    ),
                )

            assertTrue("未等到 player 调用", seekLatch.await(5, TimeUnit.SECONDS))
            val main = checkNotNull(mainThread.get()) { "fake-main worker 未被创建" }
            val threads = player.opThreadRefs.toList().drop(baseline)
            assertTrue(threads.isNotEmpty())
            assertTrue(
                "player 调用须全在 fake-main：${player.opThreads.toList().drop(baseline)}",
                threads.all { it === main },
            )
        } finally {
            Dispatchers.resetMain()
            mainExecutor.shutdown()
        }
    }

    @Test
    fun `onPlayerError - PAUSE_NETWORK 退避重试的 player 调用落在 Main 线程`() {
        val mainThread = AtomicReference<Thread>()
        val mainExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "fake-main").also { mainThread.set(it) }
        }
        Dispatchers.setMain(mainExecutor.asCoroutineDispatcher())
        try {
            val player = FakeQueuePlayer()
            val qm = QueueManager(
                FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(),
                CoroutineScope(Dispatchers.Default),
            )
            qm.attachPlayer(player)
            runBlocking {
                qm.playQueue(
                    tracks = listOf(Track(id = "n1")),
                    startIndex = 0,
                    source = QueueSource(QueueItemSourceType.QUEUE, null, "q"),
                )
            }
            val baseline = player.opThreads.size
            // 新语义：瞬时错误 1s 退避后经 retryCurrent→play 重激活（不再 pause 死等）
            val playLatch = player.expect("play")

            handler(queueManager = qm, scope = CoroutineScope(Dispatchers.Default))
                .onPlayerError(
                    FakePlaybackException(
                        errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    ),
                )

            assertTrue("未等到 player 调用", playLatch.await(5, TimeUnit.SECONDS))
            val main = checkNotNull(mainThread.get()) { "fake-main worker 未被创建" }
            val threads = player.opThreadRefs.toList().drop(baseline)
            assertTrue(threads.isNotEmpty())
            assertTrue(
                "player 调用须全在 fake-main：${player.opThreads.toList().drop(baseline)}",
                threads.all { it === main },
            )
        } finally {
            Dispatchers.resetMain()
            mainExecutor.shutdown()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onPlayerError - CleartextPolicyException 不误判网络中断且不触发退避重试`() = runTest {
        val rig = retryRig()
        try {
            rig.playN(3)
            val baseOps = rig.player.ops.size
            // 复刻 OkHttpDataSource.open 实机异常链：NETWORK_CONNECTION_FAILED → IOException → ExecutionException → CleartextPolicyException
            val err = FakePlaybackException(
                errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                cause = IOException("open failed", ExecutionException(CleartextPolicyException())),
            )

            rig.handler.onPlayerError(err)
            assertEquals(CLEARTEXT_BLOCKED_PLAYBACK_MESSAGE, rig.qm.playback.value.error)
            advanceTimeBy(10_000); runCurrent()
            // LOG_ONLY 收口播放意图（pause）避免 UI/轮询/idle-stop 卡在播放态，不得触发重试或跳曲
            assertEquals(
                "明文拦截属确定性失败，应暂停收口且不得触发重试或跳曲",
                listOf("pause"),
                rig.player.ops.drop(baseOps),
            )
            assertFalse(rig.qm.playback.value.playingIntent)
            assertEquals(0, rig.qm.queueState.value.currentIndex)
            assertNull(rig.qm.queueState.value.items[0].failedReason)

            // Media3 原生 ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED 同口径
            rig.handler.onPlayerError(
                FakePlaybackException(errorCode = PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED),
            )
            assertEquals(CLEARTEXT_BLOCKED_PLAYBACK_MESSAGE, rig.qm.playback.value.error)
        } finally {
            rig.handlerScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
