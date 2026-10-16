package io.github.aimkiray.meowsync.core.util

import kotlinx.coroutines.CoroutineDispatcher

/**
 * 阻塞 IO 调度器窄口（`SettingsViewModel.clearCaches` 的磁盘清理段）——
 * `Dispatchers.IO` 在非 JVM 目标上是 internal（iOS 无该 dispatcher）。
 * - androidMain：`Dispatchers.IO` 逐字委托；
 * - iosMain：`Dispatchers.Default`（kotlinx-coroutines 对非 JVM 平台的
 *   IO 请求本就回落 Default——同型语义）。
 */
internal expect val platformIoDispatcher: CoroutineDispatcher
