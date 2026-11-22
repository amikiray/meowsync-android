package io.github.aimkiray.meowsync.core.download

import kotlinx.coroutines.flow.Flow

/**
 * T4 common 窄口集：`DownloadEngine` 对宿主件的最小依赖面。
 *
 * T2/T3 已把持久层（`DownloadDao`/`DownloadEntity`/`DownloadState`）与设置层
 * （`SettingsRepository`）迁入 commonMain——引擎直接引用真型，本文件只收编
 * 仍滞留 androidMain / 纯宿主概念的窄口：在线态读口（`ConnectivityObserver`
 * 仍 android）、前台服务门面、网络能力信号、wakelock、日志。
 * iOS 侧 Phase-4（D1/D3）以 NWPathMonitor/NSURLSession 语义实现同口；
 * 接口面按 `TrackDownloadManager` 原实际调用集逐方法裁剪，宁窄勿宽。
 */

/**
 * 引擎对在线态/计量性的最小读口（= androidMain `ConnectivityObserver` 接口面；
 * Android 侧经 `ConnectivityDownloadNetworkPort` 薄包委托，iOS 由 NWPathMonitor 喂）。
 */
interface DownloadNetworkPort {
    /** 在线态流（变化才发）；实现须保证在线翻转即时可达（onLost 直发 false 类语义） */
    val isOnline: Flow<Boolean>

    /** 当前在线快照（非挂起读口） */
    fun isOnlineNow(): Boolean

    /** 当前默认网络是否非计量（Wi-Fi/以太网）——§11.2 wifi_only 调度用 */
    fun isUnmeteredNow(): Boolean
}

/**
 * §11.2 前台服务启停门面（引擎对 Android `startForegroundService` 的唯一依赖点；
 * JVM 单测 fake 断言调用）。iOS 无 FGS 概念——D1 实现可空转。
 */
interface DownloadServiceController {
    /** 活跃任务 0→>0：拉起 dataSync FGS（后台启动限制下失败仅吞掉，不影响任务） */
    fun ensureForeground()

    /**
     * 活跃任务归零：请服务收尾——Android 实现为存活实例直达
     * `DownloadExecutorService.peekInstance()?.requestStopIfIdle()`（不走
     * ACTION_STOP intent：服务未运行时会被反向拉起 FGS 闪空帧）
     */
    fun requestStop()
}

/**
 * 默认网络能力变化信号（metered↔unmetered 切换等 **不改变** `isOnline` 的事件）。
 * Wi-Fi only 门（§11.2）的唤醒源之一：Android 实现注册 ConnectivityManager
 * 默认网络回调；JVM 单测以 fake 手动发射；iOS 由 NWPathMonitor 喂（Phase-4）。
 */
interface NetworkChangeSignal {
    /** onAvailable/onCapabilitiesChanged/onLost 任一触发发 Unit */
    val changes: Flow<Unit>
}

/**
 * 活跃下载期持锁口（Android=`PARTIAL_WAKE_LOCK`）：首个 worker 起跑 acquire、
 * 全停 release。JVM 单测以 [DownloadWakeLock.NOOP]/fake 替换；
 * iOS 无 wakelock 概念——D1 由 background NSURLSession 语义承接，实现可空转。
 */
interface DownloadWakeLock {
    fun acquire()
    fun release()

    companion object {
        /** 单测/兜底默认实现：不持锁 */
        val NOOP: DownloadWakeLock = object : DownloadWakeLock {
            override fun acquire() {}
            override fun release() {}
        }
    }
}

/**
 * 引擎宿主日志口。Android actual 落 `android.util.Log`（runCatching 静默——
 * JVM 单测未 mock android.util.Log）；iOS 由 NSLog/空实现承接。
 */
interface DownloadLogger {
    fun info(msg: String)
    /** Legacy callers may supply a cause; platform sinks must not log it. */
    fun warn(msg: String, e: Throwable? = null)

    companion object {
        /** 单测/兜底默认实现：不落盘 */
        val NOOP: DownloadLogger = object : DownloadLogger {
            override fun info(msg: String) {}
            override fun warn(msg: String, e: Throwable?) {}
        }
    }
}
