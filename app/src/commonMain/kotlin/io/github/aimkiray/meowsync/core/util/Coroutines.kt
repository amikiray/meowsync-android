package io.github.aimkiray.meowsync.core.util

import kotlinx.coroutines.CancellationException

/**
 * Like [runCatching], but rethrows [CancellationException] so coroutine
 * cancellation is never swallowed as a domain/UI error.
 */
inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Result.failure(t)
}
