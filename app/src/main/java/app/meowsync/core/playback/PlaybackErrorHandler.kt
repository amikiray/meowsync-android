package app.meowsync.core.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import app.meowsync.core.network.SessionManager
import app.meowsync.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * §8.8 播放错误处理：`Player.Listener.onPlayerError` 分类 →
 * `SKIP_NEXT`（Unplayable / vault 403·404）/ `PAUSE_NETWORK`（IO 网络错，等恢复）/
 * `SESSION_EXPIRED`（401 + x-ms-auth）/ `LOG_ONLY`（其他，记录+toast 出口）。
 *
 * 分类核心 `classify` 为纯函数（参数已提取，JVM 可测）；media3 异常链解构在
 * `onPlayerError`（Android 集成面，assembleDebug/真机验收）。
 */
@Singleton
class PlaybackErrorHandler @Inject constructor(
    private val queueManager: QueueManager,
    private val sessionManager: SessionManager,
    @ApplicationScope private val scope: CoroutineScope,
) : Player.Listener {

    enum class ErrorAction { SKIP_NEXT, PAUSE_NETWORK, SESSION_EXPIRED, LOG_ONLY }

    /** 纯分类逻辑（§8.8 表逐行） */
    fun classify(
        errorCode: Int,
        unplayableReason: UnplayableReason?,
        httpStatus: Int?,
        authMarked: Boolean,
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
        else -> ErrorAction.LOG_ONLY
    }

    override fun onPlayerError(error: PlaybackException) {
        val unplayable = error.causeChain().filterIsInstance<UnplayableException>().firstOrNull()
        val httpErr = error.causeChain()
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        val authMarked = httpErr?.headerFields?.keys
            ?.any { it.equals("x-ms-auth", ignoreCase = true) } == true
        val action = classify(
            errorCode = error.errorCode,
            unplayableReason = unplayable?.reason,
            httpStatus = httpErr?.responseCode,
            authMarked = authMarked,
        )
        when (action) {
            ErrorAction.SKIP_NEXT -> {
                val reason = unplayable?.reason?.name
                    ?: httpErr?.responseCode?.let { "HTTP_$it" }
                    ?: "UNKNOWN"
                scope.launch {
                    // ≥3 连失败由 QueueManager 停播并返回 false → 提示兜底
                    val skipped = queueManager.noteFailureAndSkip(reason)
                    if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
                }
            }
            ErrorAction.PAUSE_NETWORK -> scope.launch {
                queueManager.pause()
                queueManager.reportPlaybackError("网络中断，已暂停")
            }
            ErrorAction.SESSION_EXPIRED -> scope.launch { sessionManager.onSessionExpired() }
            ErrorAction.LOG_ONLY -> queueManager.reportPlaybackError(
                error.message ?: "播放失败（${error.errorCode}）",
            )
        }
    }

    /** cause 链（不含自身）：UnplayableException 经 IOException 包裹、Http 错为 datasource 异常 */
    private fun PlaybackException.causeChain(): Sequence<Throwable> =
        generateSequence(cause) { it.cause }
}
