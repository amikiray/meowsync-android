@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.meowsync.core.data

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
 * 初值乐观（online/unmetered 均 true）：monitor 注册后立即回投当前路径——
 * 与 `ServerReachability.reachable` 乐观初值同口径，防冷启动闪断判定；
 * 首张 path 若 unsatisfied 会立即纠正。
 */
@OptIn(ExperimentalAtomicApi::class)
class IosConnectivityObserver : ConnectivityObserver {

    private val _isOnline = MutableStateFlow(true)
    override val isOnline: Flow<Boolean> = _isOnline.asStateFlow()

    /** NWPathMonitor 回调线程（专用串行队列）写、主线程读——须原子量 */
    private val unmetered = AtomicBoolean(true)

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
            dispatch_queue_create("app.meowsync.connectivity", null)
    }
}
