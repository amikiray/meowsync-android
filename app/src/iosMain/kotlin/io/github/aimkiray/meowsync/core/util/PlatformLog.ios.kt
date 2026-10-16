package io.github.aimkiray.meowsync.core.util

import platform.Foundation.NSLog

/**
 * NSLog 安全通道——`NSLog("%@", s)` 里 Kotlin String 按 C vararg 约定落成
 * UTF-8 `char*`，`%@` 再按 ObjC `id` 发 `respondsToSelector` →
 * EXC_CRASH(SIGABRT)（G3 实跑取证：401 诊断钩 `onHttpError` 一进 NSLog
 * 即 `objc_opt_respondsToSelector` 崩，ips 142014）。`%s` 读同一 char*
 * 完全对路（UTF-8 原样进 os_log）；`as NSString` 桥不可行（K/N 编译期
 * "cast can never succeed"）。iosMain 全域 NSLog 一律经本口。
 */
internal fun iosNsLog(message: String) {
    NSLog("%s", message)
}

/** iOS actual：`NSLog` 承载警告级日志（tag+msg+异常串，与 android `Log.w` 同信息面）。 */
internal actual fun platformLogWarn(tag: String, msg: String, e: Throwable) {
    iosNsLog("$tag: $msg: ${e.message ?: e.toString()}")
}
