package io.github.aimkiray.meowsync.core.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.ui.nav.NavTrampolineActivity
import io.github.aimkiray.meowsync.ui.nav.PendingNavigation

/** §11.2 前台服务启停门面实现（接口 `DownloadServiceController` 已迁 common `DownloadPorts`） */
class ContextDownloadServiceController(
    private val context: Context,
) : DownloadServiceController {
    override fun ensureForeground() {
        runCatching {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadExecutorService::class.java)
                    .setAction(DownloadExecutorService.ACTION_RUN),
            )
        }
        // Android 12+ 后台 FGS 启动限制：enqueue 正常由前台 UI 触发；
        // 进程恢复场景若被系统拒绝，下载仍由 Room 状态机照常推进，仅无前台通知。
    }

    override fun requestStop() {
        // N7：startService(ACTION_STOP) 在服务未运行时会反向拉起一次 FGS——
        // onCreate 先 enterForeground 挂占位帧再被 ACTION_STOP 收掉，通知栏
        // 闪一帧空进度；改为存活实例直达（服务不在即无可停，天然免拉起）。
        // 仍走服务内同款「快照仍活跃则忽略」竞序守卫（requestStopIfIdle）。
        DownloadExecutorService.peekInstance()?.requestStopIfIdle()
    }
}

/**
 * §11.2 下载聚合通知：channel `meowsync_downloads`，单条聚合进度条
 * 「正在下载 x/y」，点击回 `downloads` 路由（MainActivity extra 约定
 * `navigate_to=downloads`，消费侧归 U5/U7）。
 */
class DownloadNotifier(
    private val context: Context,
) {
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    @Volatile
    private var channelEnsured = false

    fun ensureChannel() {
        if (channelEnsured) return
        val nm = manager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW,   // 进度通知不打扰
                ),
            )
        }
        channelEnsured = true
    }

    /**
     * 聚合进度通知：x = 活跃数，y = 本批活跃+完成总数口径见 contentText。
     *
     * - rows 空：FGS 启动占位帧（首帧数据未达）——不报 "0/0" 假数，
     *   挂不定进度条占位，真实数据到达后立即被 collect 侧覆盖。
     * - [batchStartMs]：本批起点——调用方传 commonMain `decideBatchEdge`
     *   回写的同名闩（首个活跃帧时刻，批间重臂刷新；与 iOS
     *   `batchStartMs` 口径一致）——done 只计此戳之后完成的行，全历史
     *   COMPLETED 不进分母。
     */
    fun build(rows: List<DownloadEntity>, batchStartMs: Long? = null): Notification {
        ensureChannel()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(downloadsTapIntent())
        if (rows.isEmpty()) {
            return builder
                // res/strings 归 U1/U5 域——通知文案本类内联，避免跨域改动
                .setContentTitle("准备下载…")
                .setProgress(0, 0, true)
                .build()
        }
        val active = rows.count {
            it.state == DownloadState.RUNNING || it.state == DownloadState.QUEUED
        }
        val done = rows.count {
            it.state == DownloadState.COMPLETED &&
                (batchStartMs == null || (it.downloadedAt ?: Long.MIN_VALUE) >= batchStartMs)
        }
        val total = active + done
        val progressPct = aggregatePercent(rows, active, done)
        return builder
            .setContentTitle("正在下载 $active/$total")
            .setContentText("已完成 $done · 共 $total 首")
            .setProgress(100, progressPct, progressPct < 0)
            .build()
    }

    /** 批次整体进度（0..100）：计入本批已完成曲目，避免每完一首进度条倒退；全未知时返回 -1 */
    private fun aggregatePercent(rows: List<DownloadEntity>, activeCount: Int, doneCount: Int): Int {
        val total = activeCount + doneCount
        if (total == 0 || activeCount == 0) return 100
        val active = rows.filter {
            it.state == DownloadState.RUNNING || it.state == DownloadState.QUEUED
        }
        val known = active.filter { (it.totalBytes ?: 0L) > 0L }
        if (known.isEmpty() && doneCount == 0) return -1
        val activeSum = known.fold(0f) { acc, e -> acc + e.progress.coerceIn(0f, 1f) }
        return ((doneCount + activeSum) / total * 100).toInt().coerceIn(0, 100)
    }

    fun notify(notification: Notification) {
        manager?.notify(NOTIFICATION_ID, notification)
    }

    /**
     * 批次收尾沿静态通知（对拍 iOS `IosDownloadNotifier.postCompleted`）：
     * title「下载完成」+ text「已完成 N 首」（N=本批完成数，口径经
     * commonMain `decideBatchEdge` 与 iOS 同一判定）。
     *
     * - 独立 [NOTIFICATION_ID_COMPLETED]：与 FGS 进度通知（[NOTIFICATION_ID]）
     *   隔离——服务收口 `stopForeground(STOP_FOREGROUND_REMOVE)` 只摘前台
     *   id，静态完成通知留存通知栏（先发通知再 stopSelf 的顺序保证）。
     * - 非 ongoing + autoCancel：可划走、点击落地 `navigate_to=downloads`
     *   即自消（复用 [downloadsTapIntent] 链路——同 requestCode 0 合理：
     *   PI 等价判定不含 extras，但两通知 intent 本体逐字相同，无覆写问题；
     *   播放侧 `REQUEST_CODE_SESSION_ACTIVITY=1` 注释即此约定）。
     * - IMPORTANCE_LOW channel 复用：与 iOS Banner+List 口径对拍（不打断，
     *   但沉底通知中心可点）。
     */
    fun notifyBatchCompleted(done: Int) {
        ensureChannel()
        // N-j：POST_NOTIFICATIONS 被拒时 notify() 静默丢批——留一行可查痕迹
        if (manager?.areNotificationsEnabled() == false) {
            Log.d(TAG, "notifyBatchCompleted 被通知权限拦截，静默丢弃 done=$done")
            return
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("下载完成")
            .setContentText("已完成 $done 首")
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(downloadsTapIntent())
            .build()
        manager?.notify(NOTIFICATION_ID_COMPLETED, notification)
    }

    /**
     * 通知点击落地 PI：getActivity 直达透明跳板 NavTrampolineActivity——
     * HyperOS 存活态直达 MainActivity 的 PI 被 delivered-to-top 吞掉；
     * broadcast 间接层是 Android 12+ trampoline 限制对象且 HyperOS BAL 拦截，
     * Activity 跳板是合规收口（与播放会话 sessionActivity 同一路径）。
     * 进度通知与批完成通知共用（intent 逐字相同 → 同一 PI 对象）。
     */
    private fun downloadsTapIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, NavTrampolineActivity::class.java)
            .setAction(ACTION_NAVIGATE)
            .putExtra(EXTRA_NAVIGATE_TO, PendingNavigation.ROUTE_DOWNLOADS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val TAG = "DownloadNotifier"

        const val CHANNEL_ID = "meowsync_downloads"
        const val CHANNEL_NAME = "下载"
        const val NOTIFICATION_ID = 4104

        /** 批次完成静态通知 id——与 FGS 进度 [NOTIFICATION_ID] 隔离（免被摘除连带） */
        const val NOTIFICATION_ID_COMPLETED = 4105

        /** 通知导航 intent action（PI → NavTrampolineActivity → MainActivity 共用） */
        const val ACTION_NAVIGATE = "io.github.aimkiray.meowsync.action.NAVIGATE"
        const val EXTRA_NAVIGATE_TO = "navigate_to"

        // navigate_to 路由目标值单源在 commonMain `PendingNavigation`
        //（ROUTE_DOWNLOADS/ROUTE_PLAYER——spec §5.3 常量解耦层），发送侧直引。
    }
}
