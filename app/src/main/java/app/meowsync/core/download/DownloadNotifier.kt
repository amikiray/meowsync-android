package app.meowsync.core.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.DownloadStates
import app.meowsync.ui.nav.NavTrampolineActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * §11.2 前台服务启停门面（manager 对 Android `startForegroundService` 的唯一依赖点；
 * JVM 单测 fake 断言调用）。
 */
interface DownloadServiceController {
    /** 活跃任务 0→>0：拉起 dataSync FGS（后台启动限制下失败仅吞掉，不影响任务） */
    fun ensureForeground()

    /** 活跃任务归零：请服务收尾（ACTION_STOP → stopSelf） */
    fun requestStop()
}

@Singleton
class ContextDownloadServiceController @Inject constructor(
    @ApplicationContext private val context: Context,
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
        runCatching {
            context.startService(
                Intent(context, DownloadExecutorService::class.java)
                    .setAction(DownloadExecutorService.ACTION_STOP),
            )
        }
    }
}

/**
 * §11.2 下载聚合通知：channel `meowsync_downloads`，单条聚合进度条
 * 「正在下载 x/y」，点击回 `downloads` 路由（MainActivity extra 约定
 * `navigate_to=downloads`，消费侧归 U5/U7）。
 */
@Singleton
class DownloadNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    fun ensureChannel() {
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
    }

    /**
     * 聚合进度通知：x = 活跃数，y = 本批活跃+完成总数口径见 contentText。
     *
     * - rows 空：FGS 启动占位帧（首帧数据未达）——不报 "0/0" 假数，
     *   挂不定进度条占位，真实数据到达后立即被 collect 侧覆盖。
     * - [sessionStartMs]：本批起点（service 存活期≈一次活跃批）——done
     *   只计此戳之后完成的行，全历史 COMPLETED 不进分母。
     */
    fun build(rows: List<DownloadEntity>, sessionStartMs: Long? = null): Notification {
        ensureChannel()
        // D-10 round-3：getActivity 直达透明跳板 NavTrampolineActivity——
        // HyperOS 存活态直达 MainActivity 的 PI 被 delivered-to-top 吞掉；
        // broadcast 间接层是 Android 12+ trampoline 限制对象且 HyperOS BAL 拦截，
        // Activity 跳板是合规收口（与播放会话 sessionActivity 同一路径）
        val intent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, NavTrampolineActivity::class.java)
                .setAction(ACTION_NAVIGATE)
                .putExtra(EXTRA_NAVIGATE_TO, ROUTE_DOWNLOADS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(intent)
        if (rows.isEmpty()) {
            return builder
                // res/strings 归 U1/U5 域——通知文案本类内联，避免跨域改动
                .setContentTitle("准备下载…")
                .setProgress(0, 0, true)
                .build()
        }
        val active = rows.count {
            it.state == DownloadStates.RUNNING || it.state == DownloadStates.QUEUED
        }
        val done = rows.count {
            it.state == DownloadStates.COMPLETED &&
                (sessionStartMs == null || (it.downloadedAt ?: Long.MIN_VALUE) >= sessionStartMs)
        }
        val total = active + done
        val progressPct = aggregatePercent(rows, active)
        return builder
            .setContentTitle("正在下载 $active/$total")
            .setContentText("已完成 $done · 共 $total 首")
            .setProgress(100, progressPct, progressPct < 0)
            .build()
    }

    /** 进度均值（0..100）；全部无 totalBytes 时返回 -1 → 不定进度条 */
    private fun aggregatePercent(rows: List<DownloadEntity>, activeCount: Int): Int {
        if (activeCount == 0) return 100
        val active = rows.filter {
            it.state == DownloadStates.RUNNING || it.state == DownloadStates.QUEUED
        }
        val known = active.filter { it.totalBytes != null && it.totalBytes!! > 0 }
        if (known.isEmpty()) return -1
        val sum = known.fold(0f) { acc, e -> acc + e.progress.coerceIn(0f, 1f) }
        return (sum / activeCount * 100).toInt().coerceIn(0, 100)
    }

    fun notify(notification: Notification) {
        manager?.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val CHANNEL_ID = "meowsync_downloads"
        const val CHANNEL_NAME = "下载"
        const val NOTIFICATION_ID = 4104

        /** 通知导航 intent action（PI → NavTrampolineActivity → MainActivity 共用） */
        const val ACTION_NAVIGATE = "app.meowsync.action.NAVIGATE"
        const val EXTRA_NAVIGATE_TO = "navigate_to"
        const val ROUTE_DOWNLOADS = "downloads"
    }
}
