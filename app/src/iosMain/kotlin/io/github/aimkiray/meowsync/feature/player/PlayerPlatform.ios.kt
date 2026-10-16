package io.github.aimkiray.meowsync.feature.player

import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.github.aimkiray.meowsync.ui.components.AppNotices
import coil3.PlatformContext
import platform.Foundation.NSProcessInfo

/**
 * iOS actual：Toast 无 iOS 等价——升级接 common 全局 notice 通道
 * `AppNotices`（`AppScaffold` 常驻订阅 → `PixelSnackbarHost` 呈现；与 android
 * Toast 同为「跨屏一次性提示」——MiniPlayer 无屏级 snackbar 宿主，队列满
 * 等边缘提示须穿透路由层级）。NSLog 留痕保留：无订阅窗口（AppScaffold
 * 未挂/非壳宿主）`post` 自然丢弃，日志兜底可追，不静默吞。
 */
internal actual fun showShortToast(context: PlatformContext, message: String) {
    AppNotices.post(message)
    iosNsLog("MiniPlayer notice: $message")
}

/**
 * iOS actual：`systemUptime`（秒，自开机单调时钟）→毫秒——与
 * `PointerInputChange.uptimeMillis`（`UITouch.timestamp` 基）同基。
 */
internal actual fun platformUptimeMillis(): Long =
    (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()
