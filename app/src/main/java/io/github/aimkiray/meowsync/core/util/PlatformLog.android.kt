package io.github.aimkiray.meowsync.core.util

import android.util.Log

/** Android actual：`Log.w` 逐字委托（与原 `Log.w(TAG, msg, e)` 调用面无差）。
 *  `runCatching` 兜底：JVM 单测无 Robolectric，`android.util.Log` 是 not-mocked
 *  空桩会抛 RuntimeException——警告日志本身不应成为被测代码路径的失败源，
 *  真机行为不变。 */
internal actual fun platformLogWarn(tag: String, msg: String, e: Throwable) {
    runCatching { Log.w(tag, msg, e) }
}
