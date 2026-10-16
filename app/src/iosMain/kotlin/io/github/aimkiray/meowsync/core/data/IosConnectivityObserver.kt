@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.data

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_queue_create

/**
 * `ConnectivityObserver` 的 iOS 实现——`NWPathMonitor`（IOS-ADAPTATION-SPEC §7.5）。
 *
 * 语义差异（spec §7.5 定案）：NWPathMonitor 没有 ConnectivityManager
 * `NET_CAPABILITY_VALIDATED` 等价——`isOnline` 只表达「有可用网络路径」；
 * 「离线=服务器不可达」的真源始终是 `ServerReachability` 的 /ping 证活，
 * 与 Android「系统信号只当重估触发」的分工同构。
 *
 * `isUnmeteredNow`：`!isExpensive && !isConstrained`（spec §7.5 口径——
 * `NET_CAPABILITY_NOT_METERED` 的 iOS 对应物是反向 expensive/constrained 位；
 * Low Data Mode 即 constrained）。wifi_only 下载调度属 Phase 4 消费面，
 * 本判定先行就位。
 *
 * 初值保守（online/unmetered 均 false，D3 对拍定案）：monitor 首张 path
 * 前读到的不是「真实值」只是占位——Android `isOnlineNow()` 同步读系统态
 * 无此窗口，iOS 只能挑无害方向。各消费侧「误离线」均可自愈而「误在线/
 * 误非计量」有实害：引擎失败归因 false→PAUSED(NETWORK)（联网自愈）优于
 * 误判在线→FAILED（须手动 retry）；wifi_only 门 false→等首帧（networkSignal
 * 唤醒，毫秒级）优于蜂窝烧量；resolver 短路 NO_NETWORK_LOCAL_ONLY 与
 * sync 首拉延迟同为可逆向。`ServerReachability` 的乐观初值独立持有
 * （防闪横幅属 UI 口径），不经本类。
 */
@OptIn(ExperimentalAtomicApi::class)
class IosConnectivityObserver : ConnectivityObserver {

    private val _isOnline = MutableStateFlow(false)
    override val isOnline: Flow<Boolean> = _isOnline.asStateFlow()

    /** NWPathMonitor 回调线程（专用串行队列）写、主线程读——须原子量 */
    private val unmetered = AtomicBoolean(false)

    private val monitor = nw_path_monitor_create()

    init {
        nw_path_monitor_set_update_handler(monitor) { path ->
            _isOnline.value = nw_path_get_status(path) == nw_path_status_satisfied
            unmetered.store(!nw_path_is_expensive(path) && !nw_path_is_constrained(path))
        }
        nw_path_monitor_set_queue(monitor, MONITOR_QUEUE)
        nw_path_monitor_start(monitor)
    }

    /** 当前快照（非挂起读口）——NWPathMonitor 缓存的末次路径判定 */
    override fun isOnlineNow(): Boolean = _isOnline.value

    override fun isUnmeteredNow(): Boolean = unmetered.load()

    /**
     * 宿主 teardown 口（app 进程生命周期内常驻 DI 单体，正常不调用；
     * 供测试/未来重建场景停 monitor——`isOnline` 流与快照位保留末值）。
     */
    fun close() {
        nw_path_monitor_cancel(monitor)
    }

    private companion object {
        private val MONITOR_QUEUE =
            dispatch_queue_create("io.github.aimkiray.meowsync.connectivity", null)
    }
}
