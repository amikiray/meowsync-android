package io.github.aimkiray.meowsync.core.network

import javax.net.ssl.SSLException

/** Android actual：`SSLException` 全族命中——与原 `e is SSLException` 逐字同一判据。 */
internal actual fun isSslError(e: Throwable): Boolean = e is SSLException

/**
 * Android actual：恒 `false`——OkHttp 引擎无平台私有取消形态（取消一律
 * 经协程 CE 或 `IOException("Canceled")` 表面化，common `isCancellation`
 * 两条判据已覆盖）；本钩为 Darwin 面的 expect 对称落地。
 */
internal actual fun isPlatformCancellation(e: Throwable): Boolean = false
