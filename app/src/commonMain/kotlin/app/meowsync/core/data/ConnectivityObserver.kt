package app.meowsync.core.data

import kotlinx.coroutines.flow.Flow

/**
 * U2 在线态观察口（U3 `StreamUrlResolver` 无网判定 / U4 Wi-Fi only 调度 /
 * U2 `SyncRepository` 回网补拉消费）。
 */
interface ConnectivityObserver {
    /** 在线态流：默认网络具备 NET_CAPABILITY_VALIDATED 即 true；变化才发 */
    val isOnline: Flow<Boolean>

    /** 当前快照（非挂起读口） */
    fun isOnlineNow(): Boolean

    /** 当前默认网络是否非计量（Wi-Fi/以太网）——§11.2 wifi_only 调度用 */
    fun isUnmeteredNow(): Boolean
}
