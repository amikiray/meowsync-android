@file:OptIn(ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.util

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix._CLOCK_MONOTONIC_RAW
import platform.posix.clock_gettime_nsec_np

/**
 * iOS actual：`clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW)`（纳秒 → 毫秒）——
 * 对齐 android `SystemClock.elapsedRealtime` 的完整语义：**单调**、**含 deep
 * sleep**、且不随 NTP/用户校时跳变（`StreamUrlResolver` 60s TTL 与
 * `IosQueuePlayer` 90min 超龄刷新都以本时钟作差值基线）。
 *
 * Darwin 依据：Apple Libc `gen/clock_gettime.c`（自 Libc-1158.1.2 / iOS 10 起）
 * 将 `CLOCK_MONOTONIC_RAW` 实现为 `mach_continuous_time()`，再按
 * `mach_timebase_info` 的 numer/denom 换算为纳秒。`mach_continuous_time()`
 * 是含休眠的 mach 绝对时钟；`mach_absolute_time()`（即 `CLOCK_UPTIME_RAW`）
 * 与 `NSProcessInfo.systemUptime` 均在深睡期间停走，故不再使用。
 *
 * 不用 `CLOCK_MONOTONIC`：Darwin 的实现是 `gettimeofday() - kern.boottime`
 * （墙上时钟差）——睡眠虽计入，但 NTP/校时跳变会传导，破坏 TTL 的单调语义。
 *
 * K/N 互操作：platform lib 未导出 `mach_continuous_time` / `mach_timebase_info`
 * 符号（klib metadata 检索为空），而 `platform.posix` 导出了 `clock_gettime_nsec_np`
 * 与 `_CLOCK_MONOTONIC_RAW`，由 Libc 在内部完成上述同一换算——无需 cinterop、
 * 无需 `@SymbolName`（该注解在 K/N 已 internal 弃用）。
 */
internal actual fun platformMonotonicMillis(): Long =
    (clock_gettime_nsec_np(_CLOCK_MONOTONIC_RAW) / 1_000_000uL).toLong()
