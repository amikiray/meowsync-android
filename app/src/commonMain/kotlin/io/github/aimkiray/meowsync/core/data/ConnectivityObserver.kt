package io.github.aimkiray.meowsync.core.data

import kotlinx.coroutines.flow.Flow

/**
 * U2 在线态观察口（U3 `StreamUrlResolver` 无网判定 / U4 Wi-Fi only 调度 /
 * U2 `SyncRepository` 回网补拉消费）。
 */
interface ConnectivityObserver {
    /**
     * 在线态流：默认网络存在且已连接即 true；变化才发。
     * 口径=链路能力（android `NET_CAPABILITY_INTERNET`，**非 VALIDATED**
     * 公网校验——本 app 服务器常在 LAN，VALIDATED 抖动不该误杀播放/同步/
     * 下载；iOS `NWPath satisfied` 同型）；「服务器是否答话」归
     * `ServerReachability` 裁定。
     */
    val isOnline: Flow<Boolean>

    /** 当前快照（非挂起读口） */
    fun isOnlineNow(): Boolean

    /** 当前默认网络是否非计量（Wi-Fi/以太网）——§11.2 wifi_only 调度用 */
    fun isUnmeteredNow(): Boolean
}
