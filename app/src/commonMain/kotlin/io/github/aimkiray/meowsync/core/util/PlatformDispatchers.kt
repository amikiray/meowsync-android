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

/**
 * 主线程调度器窄口——播放器域的线程契约收口：`QueuePlayer` 全部方法须在
 * 播放器应用线程（Android = 主 looper，ExoPlayer 校验）调用，iOS 侧
 * AVPlayer 同为主线程约束；`ServerSwitchJanitor.migrate`（含
 * `QueueManager.clearAll → player.stop/clear`）因此必须在主线程执行。
 *
 * 业务代码不直接写 `Dispatchers.Main`（K/N 宿主若无 Main 协程调度器，
 * 须有单一回落出口）：
 * - androidMain：`Dispatchers.Main.immediate`——已在主线程时零派发；
 * - iosMain：`Dispatchers.Main.immediate`（Darwin 主 dispatch 队列；
 *   `immediate` 使已在主队列的调用零派发）。
 */
internal expect val platformMainDispatcher: CoroutineDispatcher
