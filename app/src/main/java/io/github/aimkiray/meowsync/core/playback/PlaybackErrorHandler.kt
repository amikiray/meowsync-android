package io.github.aimkiray.meowsync.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import io.github.aimkiray.meowsync.core.network.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * §8.8 播放错误处理：`Player.Listener.onPlayerError` 分类 →
 * `SKIP_NEXT`（Unplayable / vault 403·404）/ `PAUSE_NETWORK`（IO 网络错、
 * IO_UNSPECIFIED 携带 ApiException 5xx/429 或超时的可恢复故障，等恢复）/
 * `SESSION_EXPIRED`（401 + x-ms-auth）/ `LOG_ONLY`（其他，记录+toast 出口）。
 *
 * 分类核心 `classify` 为纯函数（参数已提取，JVM 可测）——§8.8 语义表本体已
 * 上提 common `classifyPlaybackError`（PlaybackErrorPolicy.kt），此处仅做
 * media3 errorCode → io* 语义标记映射与 [ErrorAction] 桥接；media3 异常链
 * 解构在 `onPlayerError`（Android 集成面，assembleDebug/真机验收）。
 *
 * ⚠ 线程约定：`onPlayerError` 在播放器应用线程（主线程）触发；`QueueManager`→
 * `QueuePlayer` 调用有应用-looper 约束，而注入的 ApplicationScope 是 Default——
 * 协程必须显式 `Dispatchers.Main.immediate` 落回主线程。
 */
class PlaybackErrorHandler(
    private val queueManager: QueueManager,
    private val sessionManager: SessionManager,
    private val scope: CoroutineScope,
) : Player.Listener {

    /** §8.8 动作出口——与 common [PlaybackErrorAction] 同名同序（classify 桥接映射） */
    enum class ErrorAction { SKIP_NEXT, PAUSE_NETWORK, SESSION_EXPIRED, LOG_ONLY }

    /**
     * 纯分类逻辑（§8.8 表逐行）——委托 common [classifyPlaybackError]；
     * `transientIo`=cause 链含可恢复网络故障标记（见 [isTransientIoCause]）。
     */
    fun classify(
        errorCode: Int,
        unplayableReason: UnplayableReason?,
        httpStatus: Int?,
        authMarked: Boolean,
        transientIo: Boolean = false,
    ): ErrorAction = ErrorAction.valueOf(
        // 桥接约定前提：本枚举与 common `PlaybackErrorAction` 同名同序——
        // 单侧改枚举名/序即抛 IllegalArgumentException（防单侧漂移）
        classifyPlaybackError(
            unplayableReason = unplayableReason,
            httpStatus = httpStatus,
            authMarked = authMarked,
            transientIo = transientIo,
            ioNetworkFailed =
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            ioNetworkTimeout =
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            ioUnspecified = errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        ).name,
    )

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
