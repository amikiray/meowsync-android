package app.meowsync.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import app.meowsync.core.network.ApiException
import app.meowsync.core.network.SessionManager
import app.meowsync.di.ApplicationScope
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

/**
 * §8.8 播放错误处理：`Player.Listener.onPlayerError` 分类 →
 * `SKIP_NEXT`（Unplayable / vault 403·404）/ `PAUSE_NETWORK`（IO 网络错、
 * IO_UNSPECIFIED 携带 ApiException 5xx/429 或超时的可恢复故障，等恢复）/
 * `SESSION_EXPIRED`（401 + x-ms-auth）/ `LOG_ONLY`（其他，记录+toast 出口）。
 *
 * 分类核心 `classify` 为纯函数（参数已提取，JVM 可测）；media3 异常链解构在
 * `onPlayerError`（Android 集成面，assembleDebug/真机验收）。
 *
 * ⚠ 线程约定：`onPlayerError` 在播放器应用线程（主线程）触发；`QueueManager`→
 * `QueuePlayer` 调用有应用-looper 约束，而 `@ApplicationScope` 是 Default——
 * 协程必须显式 `Dispatchers.Main.immediate` 落回主线程。
 */
@Singleton
class PlaybackErrorHandler @Inject constructor(
    private val queueManager: QueueManager,
    private val sessionManager: SessionManager,
    @ApplicationScope private val scope: CoroutineScope,
) : Player.Listener {

    enum class ErrorAction { SKIP_NEXT, PAUSE_NETWORK, SESSION_EXPIRED, LOG_ONLY }

    /** 纯分类逻辑（§8.8 表逐行）。`transientIo`=cause 链含可恢复网络故障标记（见 [isTransientIoCause]） */
    fun classify(
        errorCode: Int,
        unplayableReason: UnplayableReason?,
        httpStatus: Int?,
        authMarked: Boolean,
        transientIo: Boolean = false,
    ): ErrorAction = when {
        // 401 + x-ms-auth → 会话失效（拦截器已报，双保险）
        authMarked && httpStatus == 401 -> ErrorAction.SESSION_EXPIRED
        // IOException 包裹 UnplayableException → 标 failedReason + 跳下一首
        unplayableReason != null -> ErrorAction.SKIP_NEXT
        // vault token/直链失效（重解析已自愈一次，仍失败即跳）
        httpStatus == 403 || httpStatus == 404 -> ErrorAction.SKIP_NEXT
        // 网络类 IO 错：不重跳——暂停等用户/网络恢复重试
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            ErrorAction.PAUSE_NETWORK
        // 解析链可恢复故障（song_url 5xx/429、resolve 超时）经 IO_UNSPECIFIED 透传
        errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED && transientIo ->
            ErrorAction.PAUSE_NETWORK
        else -> ErrorAction.LOG_ONLY
    }

    // headerFields（InvalidResponseCodeException）为 unstable
    @OptIn(UnstableApi::class)
    override fun onPlayerError(error: PlaybackException) {
        val unplayable = error.causeChain().filterIsInstance<UnplayableException>().firstOrNull()
        val httpErr = error.causeChain()
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        val authMarked = httpErr?.headerFields?.keys
            ?.any { it.equals("x-ms-auth", ignoreCase = true) } == true
        val transientIo = error.causeChain().any { it.isTransientIoCause() }
        val action = classify(
            errorCode = error.errorCode,
            unplayableReason = unplayable?.reason,
            httpStatus = httpErr?.responseCode,
            authMarked = authMarked,
            transientIo = transientIo,
        )
        when (action) {
            ErrorAction.SKIP_NEXT -> {
                val reason = unplayable?.reason?.name
                    ?: httpErr?.responseCode?.let { "HTTP_$it" }
                    ?: "UNKNOWN"
                scope.launch(Dispatchers.Main.immediate) {
                    // ≥3 连失败由 QueueManager 停播并返回 false → 提示兜底
                    val skipped = queueManager.noteFailureAndSkip(reason)
                    if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
                }
            }
            ErrorAction.PAUSE_NETWORK -> scope.launch(Dispatchers.Main.immediate) {
                queueManager.pause()
                queueManager.reportPlaybackError("网络中断，已暂停")
            }
            ErrorAction.SESSION_EXPIRED -> scope.launch(Dispatchers.Main.immediate) {
                sessionManager.onSessionExpired()
            }
            ErrorAction.LOG_ONLY -> queueManager.reportPlaybackError(
                error.message ?: "播放失败（${error.errorCode}）",
            )
        }
    }

    /** cause 链（不含自身）：UnplayableException 经 IOException 包裹、Http 错为 datasource 异常 */
    private fun PlaybackException.causeChain(): Sequence<Throwable> =
        generateSequence(cause) { it.cause }
}

/**
 * cause 链单点判定：解析/传输层可恢复网络故障 —— `ApiException` 5xx/429
 *（song_url 限流或服务端故障）、`SocketTimeoutException`（连接/读超时）、
 * `TimeoutCancellationException`（resolve 30s 上限，§8.5）→ `PAUSE_NETWORK` 语义。
 */
internal fun Throwable.isTransientIoCause(): Boolean = when {
    this is ApiException ->
        code == 429 || httpStatus == 429 || code in 500..599 || httpStatus in 500..599
    this is SocketTimeoutException || this is TimeoutCancellationException -> true
    else -> false
}
