package io.github.aimkiray.meowsync.core.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

// ── T4 拆分：本文件收编 `TrackDownloadManager` 原 android 尾部 impl ──
// 引擎本体已平移 commonMain；以下类仍为纯 android 实现（Koin 装配见 DownloadModule）。
// P1：`ApiDownloadPlanResolver` 亦上提 commonMain（与 iosMain 对拍实现合并单源）。

/**
 * `DownloadTransport` 生产实现：`OkHttpDownloader` 薄包（§11 方案 B 执行体）。
 * F-01 收敛后执行体直产 common 型——`download()` 返回 `DownloadResult`，
 * `OkHttpDownloader.HttpFailure` 为 `DownloadHttpException` 子类
 *（`code`+`authMarked` 双带——引擎据此 `401 && authMarked → AUTH`，
 * 裸 401 → `HTTP_401`，D8）——零映射直通，不再剥 `"HTTP <code>: "` 前缀。
 * 一参 `onStart` 旧口桥到二参形（丢弃余量——旧口调用方不消费 D4 信息）。
 */
class OkHttpDownloadTransport(
    private val downloader: OkHttpDownloader,
) : DownloadTransport {
    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult =
        download(url, partFile, { total, _ -> onStart(total) }, onProgress)

    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult = downloader.download(url, partFile, onStart, onProgress)

    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        resumeGate: DownloadResumeGate?,
        onStart: suspend (Long?, Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult = downloader.downloadWithLineage(url, partFile, resumeGate?.lineage, onStart, onProgress)
}

/**
 * common 口 `DownloadNetworkPort` 的 Android 实现：`ConnectivityObserver`
 * 薄包（接口面逐方法同名委托——T3 域组件，本类只做接线不加行为）。
 */
class ConnectivityDownloadNetworkPort(
    private val observer: ConnectivityObserver,
) : DownloadNetworkPort {
    override val isOnline: Flow<Boolean> = observer.isOnline
    override fun isOnlineNow(): Boolean = observer.isOnlineNow()
    override fun isUnmeteredNow(): Boolean = observer.isUnmeteredNow()
}

/**
 * common 口 `DownloadLogger` 的 Android 实现：`android.util.Log` 薄包。
 * JVM 单测未 mock android.util.Log——runCatching 静默，prod 正常落 logcat
 * （口径与搬迁前引擎内 logWarn/logInfo 一致）。
 */
class LogDownloadLogger : DownloadLogger {
    override fun info(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    override fun warn(msg: String, e: Throwable?) {
        runCatching { Log.w(TAG, msg) }
    }

    private companion object {
        const val TAG = "TrackDownloadManager"
    }
}

/**
 * ConnectivityManager 默认网络回调包装（§11.2 wifi_only 调度用；接口见 common `DownloadPorts`）。
 * 仅在 `NET_CAPABILITY_NOT_METERED` 计量性状态发生真实变化（或网络丢失/切换）时发射信号，
 * 过滤 Wi-Fi RSSI / 5G 带宽估算抖动触发的无效 `onCapabilitiesChanged` 唤醒。
 */
class ConnectivityManagerChangeSignal(
    context: Context,
) : NetworkChangeSignal {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override val changes: Flow<Unit> = callbackFlow {
        val lock = Any()
        var lastUnmetered: Boolean? = null
        fun emitIfChanged(unmetered: Boolean?) {
            val changed = synchronized(lock) {
                if (unmetered == lastUnmetered) {
                    false
                } else {
                    lastUnmetered = unmetered
                    true
                }
            }
            if (changed) trySend(Unit)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val unmetered = cm?.getNetworkCapabilities(network)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                emitIfChanged(unmetered)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                emitIfChanged(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            }

            override fun onLost(network: Network) {
                emitIfChanged(null)
            }
        }
        val registered = cm != null && runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }.isSuccess
        awaitClose {
            if (registered) runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }.conflate()
}
