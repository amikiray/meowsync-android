package io.github.aimkiray.meowsync.ui.components

import androidx.compose.runtime.Composable
import io.github.aimkiray.meowsync.core.network.ApiException
import io.ktor.client.network.sockets.SocketTimeoutException
import kotlinx.io.IOException

/**
 * §13.5 屏级状态约定：`Loading` → 骨架/Spinner；`Error` → ErrorState+重试；
 * `Ready` 空数据 → EmptyState（由调用侧判空）。
 */
sealed interface ScreenState<out T> {
    data object Loading : ScreenState<Nothing>
    data class Ready<T>(val data: T) : ScreenState<T>
    data class Error(val message: String, val retryable: Boolean = true) : ScreenState<Nothing>
}

/**
 * Throwable → 用户可读文案（§4.13/§6.6 归一：429 提示、超时、通用网络错误）。
 * 异常类型用 KMP 公共名：`SocketTimeoutException`（ktor-client-core expect，
 * JVM actual = java.net.SocketTimeoutException 的 typealias）与
 * `kotlinx.io.IOException`（JVM actual = java.io.IOException typealias）——
 * Android 侧 `is` 判定与原 java 类型逐位等价，iOS 落到 ktor/kotlinx-io 公共类。
 */
fun Throwable.userMessage(): String = when (this) {
    is ApiException -> when {
        code == 429 -> "请求太频繁，稍后再试"
        !message.isNullOrBlank() -> message
        else -> "请求失败 ($code)"
    }
    is SocketTimeoutException -> "请求超时，请重试"
    // 与 loginErrorMessage 口径统一（INIT-FLOW-HARDENING 单元 C）
    is IOException -> "网络错误：无法连接服务器"
    else -> message?.takeIf { it.isNotBlank() } ?: "操作失败"
}

/**
 * §13.5 三态分发辅助：Loading→[loading]、Error→[ErrorState]、Ready→[content]。
 * Ready 数据为空的屏在 [content] 内自行落 EmptyState。
 */
@Composable
fun <T> ScreenState<T>.Render(
    onRetry: () -> Unit = {},
    loading: @Composable () -> Unit = { LoadingBox() },
    content: @Composable (T) -> Unit,
) {
    when (this) {
        is ScreenState.Loading -> loading()
        is ScreenState.Error -> ErrorState(message = message, onRetry = if (retryable) onRetry else null)
        is ScreenState.Ready -> content(data)
    }
}
