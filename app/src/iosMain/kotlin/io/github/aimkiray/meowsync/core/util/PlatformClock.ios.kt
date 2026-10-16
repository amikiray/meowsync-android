package io.github.aimkiray.meowsync.core.util

import platform.Foundation.NSProcessInfo

/**
 * iOS actual：`NSProcessInfo.systemUptime`（类属性，monotonic 基线，秒→毫秒）——
 * 对齐 android `SystemClock.elapsedRealtime` 用途：`StreamUrlResolver` 60s TTL
 * 缓存的差值量测只要求单调不跳变，不随 NTP/用户校时漂移。
 * 注：deep sleep 期间本时钟停走（与 elapsedRealtime 含休眠不同）——TTL 语义下
 * 表现为休眠跨度不计入有效期，属保守方向（过期延后而非提前），可接受。
 */
internal actual fun platformMonotonicMillis(): Long =
    (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()
