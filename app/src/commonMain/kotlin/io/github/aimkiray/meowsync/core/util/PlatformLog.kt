package io.github.aimkiray.meowsync.core.util

/**
 * 平台警告日志窄口（commonMain 无 `android.util.Log`）——
 * - androidMain：`Log.w(tag, msg, e)` 逐字委托；
 * - iosMain：`NSLog` 等价输出（含异常串）。
 */
internal expect fun platformLogWarn(tag: String, msg: String, e: Throwable)
