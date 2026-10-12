package app.meowsync.feature.player

import coil3.PlatformContext
import platform.Foundation.NSLog
import platform.Foundation.NSProcessInfo

/**
 * iOS actual（占位）：Toast 无 iOS 等价——notice 走 `NSLog` 留痕，对齐
 * `core/util/PlatformLog.ios.kt` 的占位口径（同信息面，不静默吞）。
 */
internal actual fun showShortToast(context: PlatformContext, message: String) {
    NSLog("MiniPlayer notice: %@", message)
}

/**
 * iOS actual：`systemUptime`（秒，自开机单调时钟）→毫秒——与
 * `PointerInputChange.uptimeMillis`（`UITouch.timestamp` 基）同基。
 */
internal actual fun platformUptimeMillis(): Long =
    (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()
