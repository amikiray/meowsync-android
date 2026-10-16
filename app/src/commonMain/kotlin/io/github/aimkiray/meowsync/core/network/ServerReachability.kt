package io.github.aimkiray.meowsync.core.network

import kotlinx.coroutines.flow.StateFlow

/**
 * 服务器可达性——OfflineBanner「离线」语义真源：**本 app 的离线 = meowsync
 * 服务器不可达**（非系统 VALIDATED；动机与看门狗机制全貌见 androidMain
 * actual KDoc）。
 *
 * expect class 只声明 commonMain（AppScaffold 离线细条）用到的成员；
 * androidMain `actual class` 即全量实现（contact 证活记账 + 自适应探测
 * 循环 + 连通性边沿戳醒，类名/构造/成员面逐字保留）；iosMain actual 同为
 * 真实现——机制逐环镜像 android：contact 证活经 common `MeowSyncTransport`
 * 插件记账（等价 `ServerContactInterceptor`）、看门狗可达 45s/不可达 6s
 * 自适应 /ping、`ConnectivityObserver`（NWPathMonitor）边沿戳醒重估，
 * `kotlin.concurrent.atomics` 代 `@Volatile`——见 iosMain actual KDoc 全貌。
 */
expect class ServerReachability {
    /** true = 服务器可达（乐观初值——首个探测失败会即时纠正） */
    val reachable: StateFlow<Boolean>
}
