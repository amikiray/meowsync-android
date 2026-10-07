package app.meowsync.core.playback

import androidx.media3.common.PlaybackException
import app.meowsync.core.network.SessionCookieJar
import app.meowsync.core.network.SessionManager
import app.meowsync.core.network.SharedPrefsCookieStore
import app.meowsync.core.util.JsonUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * §8.8 `classify` 判定表逐行：
 * 401+x-ms-auth → SESSION_EXPIRED（最高优先）
 * Unplayable → SKIP_NEXT；vault 403/404 → SKIP_NEXT；
 * IO 网络错 → PAUSE_NETWORK；其余 → LOG_ONLY
 */
class PlaybackErrorHandlerTest {

    private fun handler(): PlaybackErrorHandler = PlaybackErrorHandler(
        queueManager = QueueManager(
            FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(),
            CoroutineScope(Dispatchers.Unconfined),
        ),
        sessionManager = SessionManager(SessionCookieJar(SharedPrefsCookieStore(MapSharedPreferences()))),
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    private fun classify(
        errorCode: Int = 0,
        unplayable: UnplayableReason? = null,
        httpStatus: Int? = null,
        authMarked: Boolean = false,
    ) = handler().classify(errorCode, unplayable, httpStatus, authMarked)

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
    fun `其他错误 - LOG_ONLY`() = runTest {
        assertEquals(PlaybackErrorHandler.ErrorAction.LOG_ONLY, classify(errorCode = 1000))
        assertEquals(PlaybackErrorHandler.ErrorAction.LOG_ONLY, classify())
    }
}
