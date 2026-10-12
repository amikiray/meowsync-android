package app.meowsync.core.util

import android.util.Log

/** Android actual：`Log.w` 逐字委托（与原 `Log.w(TAG, msg, e)` 调用面无差）。 */
internal actual fun platformLogWarn(tag: String, msg: String, e: Throwable) {
    Log.w(tag, msg, e)
}
