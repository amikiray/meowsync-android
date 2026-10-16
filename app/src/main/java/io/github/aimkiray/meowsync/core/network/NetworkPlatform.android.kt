package io.github.aimkiray.meowsync.core.network

import javax.net.ssl.SSLException

/** Android actual：`SSLException` 全族命中——与原 `e is SSLException` 逐字同一判据。 */
internal actual fun isSslError(e: Throwable): Boolean = e is SSLException
