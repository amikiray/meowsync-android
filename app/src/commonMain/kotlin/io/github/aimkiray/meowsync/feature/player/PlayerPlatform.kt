package io.github.aimkiray.meowsync.feature.player

import coil3.PlatformContext

/**
 * 播放域平台接缝（T6d-S3 KMP 化集中点，形制对齐 `core/util/CacheDirs.kt` 等
 * `platform*` 窄口——`PlatformContext` 在 Android 即 `Context` typealias）。
 */

/**
 * MiniPlayer notice 的 Toast 兜底（无 snackbar 宿主——队列满等边缘提示）。
 * - androidMain：`Toast.makeText(context, msg, LENGTH_SHORT).show()` 逐字委托；
 * - iosMain：`AppNotices` 投递（AppScaffold 全局 `PixelSnackbarHost` 消费），
 *   `NSLog` 兜底留痕（对齐 `core/util/PlatformLog.ios.kt` 口径，不静默吞）。
 */
internal expect fun showShortToast(context: PlatformContext, message: String)

/**
 * 与指针事件 `uptimeMillis` 同基的单调时钟（毫秒）——PlayerScreen 下拉关闭的
 * `VelocityTracker` 首点时间戳须与后续 `PointerInputChange.uptimeMillis` 同基：
 * 基线错位（如墙钟 epoch）会把首段位移/时间解算成失真速度、误触 fling 关层。
 * - androidMain：`SystemClock.uptimeMillis()`（`MotionEvent.eventTime` 同基）；
 * - iosMain：`NSProcessInfo.systemUptime` 秒→毫秒（`UITouch.timestamp` 同基）。
 */
internal expect fun platformUptimeMillis(): Long
