package app.meowsync.core.util

import platform.Foundation.NSLog

/** iOS actual：`NSLog` 承载警告级日志（tag+msg+异常串，与 android `Log.w` 同信息面）。 */
internal actual fun platformLogWarn(tag: String, msg: String, e: Throwable) {
    NSLog("%@: %@: %@", tag, msg, e.message ?: e.toString())
}
