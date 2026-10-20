@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.util.iosNsLog
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.darwin.dispatch_queue_create

/**
 * Phase-3 DI 就位件 + Phase-4 真件接线：iOS 下载域端口实现。
 *
 * 真件：`IosDownloadNetworkPort`（observer 薄包）/ `IosNetworkChangeSignal`
 * （NWPathMonitor）/ `IosDownloadServiceController`（FGS 缺位空转）/
 * `IosDownloadLogger`（NSLog）。
 *
 * Phase-4 D1 起 `DownloadTransport`/`DownloadPlanResolver` 由真件承接——
 * `IosUrlSessionDownloadTransport`（NSURLSession `.part`+Range 续传）独立成
 * 文件；`DownloadPlanResolver` 生产实现 `ApiDownloadPlanResolver` P1 起
 * 上提 commonMain 单源（原 `IosDownloadPlanResolver` 平移件已并入）；
 * 本文件只收端口/杂项实现。
 */

/** `DownloadNetworkPort` 的 iOS 实现：`ConnectivityObserver` 薄包（与 android `ConnectivityDownloadNetworkPort` 逐方法同构） */
class IosDownloadNetworkPort(
    private val observer: ConnectivityObserver,
) : DownloadNetworkPort {
    override val isOnline: Flow<Boolean> = observer.isOnline
    override fun isOnlineNow(): Boolean = observer.isOnlineNow()
    override fun isUnmeteredNow(): Boolean = observer.isUnmeteredNow()
}

/**
 * `NetworkChangeSignal` 的 iOS 实现：独占一只 `NWPathMonitor`，任何 path
 * 更新（含 expensive/constrained 位翻转——`isOnline` 不变的 metered 切换）
 * 发 Unit；`conflate` 合帧对齐 android `ConnectivityManagerChangeSignal`。
 * 引擎侧 watcher 已带退避重订阅，故 Flow 不背持久注册义务（collect 期内有效）。
 */
class IosNetworkChangeSignal : NetworkChangeSignal {
    override val changes: Flow<Unit> = callbackFlow {
        val monitor = nw_path_monitor_create()
        nw_path_monitor_set_update_handler(monitor) { trySend(Unit) }
        nw_path_monitor_set_queue(monitor, QUEUE)
        nw_path_monitor_start(monitor)
        awaitClose { nw_path_monitor_cancel(monitor) }
    }.conflate()

    private companion object {
        private val QUEUE = dispatch_queue_create("io.github.aimkiray.meowsync.download.netchange", null)
    }
}

/**
 * `DownloadServiceController` 的 iOS 实现：前台服务概念缺位——空转。
 * iOS 后台下载续跑由 Phase-4 NSURLSession background 体系承接。
 */
class IosDownloadServiceController : DownloadServiceController {
    override fun ensureForeground() {}
    override fun requestStop() {}
}

/** `DownloadLogger` 的 iOS 实现：NSLog（对齐 android `LogDownloadLogger` 的 Log.i/w 面） */
class IosDownloadLogger : DownloadLogger {
    override fun info(msg: String) {
        iosNsLog("$TAG: $msg")
    }

    override fun warn(msg: String, e: Throwable?) {
        iosNsLog("$TAG: $msg: ${e?.message ?: e?.toString() ?: ""}")
    }

    private companion object {
        const val TAG = "TrackDownloadManager"
    }
}
