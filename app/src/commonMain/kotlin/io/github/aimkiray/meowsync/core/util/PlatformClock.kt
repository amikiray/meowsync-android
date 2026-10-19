package io.github.aimkiray.meowsync.core.util

/**
 * 平台单调钟毫秒值——`StreamUrlResolver` 60s TTL 缓存的时钟基线（S3-5：
 * 不随 NTP/用户校时跳变）。
 *
 * - androidMain actual：`SystemClock.elapsedRealtime()`——与搬迁前调用逐字
 *   同一（含 deep sleep 计时；勿换 `uptimeMillis`——语义不同）；
 * - iosMain actual：`clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW)`——含 deep
 *   sleep 的单调基线（`systemUptime`/`CLOCK_UPTIME_RAW` 深睡停走，不用）；
 * - JVM 单测语境（android.jar stub 抛 RuntimeException）由调用方探测回落
 *   `TimeSource.Monotonic`（JVM=System.nanoTime 同源单调钟）。
 */
internal expect fun platformMonotonicMillis(): Long
