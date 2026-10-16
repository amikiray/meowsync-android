package io.github.aimkiray.meowsync.core.playback

import android.os.Bundle
import androidx.media3.common.PlaybackException
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.SharedPrefsCookieStore
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        // 其他 4xx/5xx 不跳
        assertEquals(PlaybackErrorHandler.ErrorAction.LOG_ONLY, classify(httpStatus = 500))
        assertEquals(PlaybackErrorHandler.ErrorAction.LOG_ONLY, classify(httpStatus = 429))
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
    fun `onPlayerError - PAUSE_NETWORK 的 player 调用落在 Main 线程`() {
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
            val pauseLatch = player.expect("pause")

            handler(queueManager = qm, scope = CoroutineScope(Dispatchers.Default))
                .onPlayerError(
                    FakePlaybackException(
                        errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    ),
                )

            assertTrue("未等到 player 调用", pauseLatch.await(5, TimeUnit.SECONDS))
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
}
