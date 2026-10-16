package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ApiException
import java.net.SocketTimeoutException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * android actual——原 `PlaybackErrorHandler.kt` 文件内实现逐字迁移：
 * cause 链单点判定：解析/传输层可恢复网络故障 —— `ApiException` 5xx/429
 *（song_url 限流或服务端故障）、`SocketTimeoutException`（连接/读超时）、
 * `TimeoutCancellationException`（resolve 30s 上限，§8.5）→ `PAUSE_NETWORK` 语义。
 */
internal actual fun Throwable.isTransientIoCause(): Boolean = when {
    this is ApiException ->
        code == 429 || httpStatus == 429 || code in 500..599 || httpStatus in 500..599
    this is SocketTimeoutException || this is TimeoutCancellationException -> true
    else -> false
}
