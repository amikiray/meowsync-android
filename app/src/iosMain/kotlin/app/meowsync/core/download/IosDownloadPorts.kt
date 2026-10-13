@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.meowsync.core.download

import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.model.Track
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import okio.IOException
import platform.Foundation.NSLog
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.darwin.dispatch_queue_create

/**
 * Phase-3 DI 就位件：iOS 下载域端口实现/占位。
 *
 * 真件：`IosDownloadNetworkPort`（observer 薄包）/ `IosNetworkChangeSignal`
 * （NWPathMonitor）/ `IosDownloadServiceController`（FGS 缺位空转）/
 * `IosDownloadLogger`（NSLog）。
 *
 * Phase-4 占位：`IosDownloadTransportStub` / `IosDownloadPlanResolverStub`——
 * iOS 下载宿主（NSURLSession background `.part`+Range 传输、`ApiDownloadPlanResolver`
 * 的 ktor/ServerUrlProvider 平移）属 Phase 4 D1–D3。占位期语义：
 * `TrackDownloadManager` 引擎本体（Room 状态机/队列 UI/`LocalFileLocator`
 * 命中口径/purgeForServerSwitch）全功能可用；enqueue 行由 plan 占位
 * `DownloadUnplayableException` 落 `FAILED(UNPLAYABLE:IOS_PHASE4_PENDING)`——
 * 不 crash、不写残件，真机可用性属 Phase 4。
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
        private val QUEUE = dispatch_queue_create("app.meowsync.download.netchange", null)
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
        NSLog("%@: %@", TAG, msg)
    }

    override fun warn(msg: String, e: Throwable?) {
        NSLog("%@: %@: %@", TAG, msg, e?.message ?: e?.toString() ?: "")
    }

    private companion object {
        const val TAG = "TrackDownloadManager"
    }
}

/**
 * `DownloadTransport` Phase-4 占位：NSURLSession background 传输（`.part`+
 * Range 续传/206-Content-Range 校验/416 清档重试语义）未建——恒抛
 * [IOException]，引擎归因 `FAILED(IO:...)`；语义契约见 common
 * `DownloadTransport` KDoc（占位不实现一半语义）。
 */
class IosDownloadTransportStub : DownloadTransport {
    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult = throw IOException(
        "iOS download transport pending (Phase 4 D1)",
    )
}

/**
 * `DownloadPlanResolver` Phase-4 占位：`ApiDownloadPlanResolver`（androidMain，
 * okhttp `HttpUrl.Builder` + `ServerUrlStore` + `OkHttpClient` 直调 qq/lyric）
 * 的 ktor `URLBuilder`/`ServerUrlProvider`/`HttpClient` 平移属 Phase-4 D2。
 * `audioUrl` 恒抛 [DownloadUnplayableException]——引擎落
 * `FAILED(UNPLAYABLE:IOS_PHASE4_PENDING)`；副工件查口返回 null（无害——
 * 音频不落地时副工件本不消费）。
 */
class IosDownloadPlanResolverStub : DownloadPlanResolver {
    override suspend fun audioUrl(trackId: String, track: Track?): String =
        throw DownloadUnplayableException("IOS_PHASE4_PENDING", trackId)

    override suspend fun coverArtifact(track: Track?): RemoteArtifact? = null

    override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? = null
}
