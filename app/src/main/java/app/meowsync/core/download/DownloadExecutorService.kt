package app.meowsync.core.download

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import app.meowsync.core.data.DownloadStates
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * §11.2 自管前台服务（`foregroundServiceType="dataSync"`，manifest 已注册）：
 * 活跃下载 >0 时由 [DownloadServiceController.ensureForeground] 拉起，
 * 挂聚合进度通知；队列清空 → `stopSelf`。
 *
 * 生命周期是「通知宿主」而非任务宿主：任务实际跑在
 * `TrackDownloadManager` 的 applicationScope（进程级），服务被杀不影响
 * Room 状态机；进程死亡残留 RUNNING 由下次冷启动 `recoverStaleStates`
 * 回 QUEUED 续跑（§11.4）。
 *
 * 注入 `TrackDownloadManager` 的副作用：service 拉起即实例化 manager，
 * 其 init 路径完成状态机恢复——保证「service 起 ⇒ 队列续跑」。
 */
@AndroidEntryPoint
class DownloadExecutorService : Service() {

    @Inject lateinit var downloads: TrackDownloadManager
    @Inject lateinit var notifier: DownloadNotifier

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null
    private var foreground = false

    /** 本服务存活期≈一次活跃批——通知 done 计数只计此点之后完成的行 */
    private var sessionStartMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        sessionStartMs = System.currentTimeMillis()
        notifier.ensureChannel()
        enterForeground()
        collectJob = serviceScope.launch {
            downloads.downloads.collect { rows ->
                val active = rows.count {
                    it.state == DownloadStates.RUNNING || it.state == DownloadStates.QUEUED
                }
                if (active == 0) {
                    stopSelf()
                } else {
                    notifier.notify(notifier.build(rows, sessionStartMs))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 与新 worker 的 ACTION_RUN intent 竞序：查最新行快照，仍有活跃
            // （含排队中）则忽略本次 STOP——活跃下载中被旧 STOP 误杀前台
            serviceScope.launch {
                val stillActive = downloads.downloads.first().any {
                    it.state == DownloadStates.RUNNING || it.state == DownloadStates.QUEUED
                }
                if (!stillActive) stopSelf()
            }
            return START_NOT_STICKY
        }
        enterForeground()
        // START_STICKY：服务被杀后若系统拉起，manager 的 Room 状态机自然接管
        return START_STICKY
    }

    override fun onDestroy() {
        collectJob?.cancel()
        serviceScope.cancel()
        if (foreground) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            foreground = false
        }
        super.onDestroy()
    }

    private fun enterForeground() {
        if (foreground) return
        runCatching {
            ServiceCompat.startForeground(
                this,
                DownloadNotifier.NOTIFICATION_ID,
                notifier.build(emptyList()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }.onSuccess {
            foreground = true
        }.onFailure {
            // startForeground 失败不可裸奔（ANR/后台限制）——直接收尾
            stopSelf()
        }
    }

    companion object {
        const val ACTION_RUN = "app.meowsync.download.RUN"
        const val ACTION_STOP = "app.meowsync.download.STOP"
    }
}
