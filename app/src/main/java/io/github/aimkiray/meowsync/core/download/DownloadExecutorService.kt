package io.github.aimkiray.meowsync.core.download

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * §11.2 自管前台服务（`foregroundServiceType="dataSync"`，manifest 已注册）：
 * 活跃下载 >0 时由 [DownloadServiceController.ensureForeground] 拉起，
 * 挂聚合进度通知；队列清空 → `stopSelf`。
 *
 * 批次收尾沿（对拍 iOS `IosDownloadNotifier`）：行流经 commonMain
 * `decideBatchEdge` 同一纯函数判定——活跃→0 收尾沿且本批完成数 >0 时，
 * 先发一条静态完成通知（[DownloadNotifier.notifyBatchCompleted]，
 * 独立 id 不被前景摘除连带），再 `stopSelf`；闩未置的冷启存量帧不播。
 * `sawActive`/`batchStartMs` 即 iOS 同名闩对（N8：批边界由闩重置——
 * STOP/RUN 竞序下跨批完成数不混入，原 `sessionStartMs` 一次性口径废止）。
 *
 * 生命周期是「通知宿主」而非任务宿主：任务实际跑在
 * `TrackDownloadManager` 的 applicationScope（进程级），服务被杀不影响
 * Room 状态机；进程死亡残留 RUNNING 由下次冷启动 `recoverStaleStates`
 * 回 QUEUED 续跑（§11.4）。
 *
 * 注入 `TrackDownloadManager` 的副作用：service 拉起即实例化 manager，
 * 其 init 路径完成状态机恢复——保证「service 起 ⇒ 队列续跑」。
 */
class DownloadExecutorService : Service() {

    private val downloads: TrackDownloadManager by inject()
    private val notifier: DownloadNotifier by inject()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null
    private var foreground = false

    /**
     * 批次沿闩对（commonMain `decideBatchEdge` 状态——iOS `sawActive`/
     * `batchStartMs` 同名字段逐字对拍）：首活跃帧定批起点、归零沿复位，
     * 批间重臂跨批不累计。全经主线程 onRows 读写（collect 与
     * requestStopIfIdle 同在 serviceScope/Main）。
     */
    private var sawActive = false
    private var batchStartMs = 0L
    private var lastNotifyAtMs = 0L
    private var lastNotifiedActive = -1
    private var lastNotifiedDone = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        notifier.ensureChannel()
        enterForeground()
        collectJob = serviceScope.launch {
            // 等待 Room 完成至少一次真实发射（含空表），避免 START_STICKY 冷启在空种子帧误停或空表 conflate 永挂
            downloads.downloadsLoaded.first { it }
            combine(
                downloads.downloads,
                downloads.dispatchBlocked,
            ) { rows, _ -> rows }.collect { rows ->
                onRows(rows)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enterForeground()
        // START_NOT_STICKY：避免进程被系统回收后在后台空拉起僵尸 FGS；未完任务下次前台打开由 Room 状态机自动恢复
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 (targetSdk 35) dataSync FGS 超时回调：无条件停服（避免新 startId 令 stopSelf(startId) 成 no-op）
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        collectJob?.cancel()
        serviceScope.cancel()
        if (foreground) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            foreground = false
        }
        super.onDestroy()
    }

    /**
     * 收尾请求（`ContextDownloadServiceController.requestStop` 存活实例直达
     * 与 ACTION_STOP 共用）：行快照仍有活跃（含排队中）则忽略——与新 worker
     * 的 ACTION_RUN intent 竞序，活跃下载中不被旧 STOP 误杀前台；归零帧走
     * 与 collect 同一 [onRows] 批次沿（完成通知 + stopSelf）。
     */
    internal fun requestStopIfIdle() {
        serviceScope.launch {
            if (downloads.downloadsLoaded.value) onRows(downloads.downloads.value)
        }
    }

    /**
     * 行帧统一处理（iOS `IosDownloadNotifier.onRows` 对拍）：批次沿判定 →
     * 闩回写 → 收尾沿有完成先发静态完成通知 → 再按活跃态收口/刷新进度。
     */
    private fun onRows(rows: List<DownloadEntity>) {
        val running = rows.count { it.state == DownloadState.RUNNING }
        val queued = rows.count { it.state == DownloadState.QUEUED }
        val active = running + queued
        // Room 流略滞后于新起 worker 时：活跃 worker 仍在飞，推迟空批收尾沿（防误发完成通知）
        if (active == 0 && downloads.hasActiveWorkers()) return
        // QUEUED 项被 wifiOnly/凭据/换服阻断且无活跃 worker（且无未落盘 RUNNING 滞后帧）：
        // 直接停 FGS 避免占用 Android 15 dataSync 6h 配额，且不发批次完成通知（解阻后由 register 重拉起）
        if (running == 0 && queued > 0 && !downloads.hasActiveWorkers() && downloads.isDispatchBlocked()) {
            stopSelf()
            return
        }
        val d = decideBatchEdge(rows, sawActive, batchStartMs, System.currentTimeMillis())
        sawActive = d.sawActive
        batchStartMs = d.batchStartMs
        if (d.notifyDone > 0) {
            notifier.notifyBatchCompleted(d.notifyDone)
        }
        if (active == 0) {
            stopSelf()
        } else {
            val now = System.currentTimeMillis()
            val done = rows.count {
                it.state == DownloadState.COMPLETED &&
                    (it.downloadedAt ?: Long.MIN_VALUE) >= batchStartMs
            }
            if (active != lastNotifiedActive ||
                done != lastNotifiedDone ||
                now - lastNotifyAtMs >= NOTIFY_MIN_INTERVAL_MS
            ) {
                lastNotifiedActive = active
                lastNotifiedDone = done
                lastNotifyAtMs = now
                notifier.notify(notifier.build(rows, batchStartMs))
            }
        }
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
        const val ACTION_RUN = "io.github.aimkiray.meowsync.download.RUN"
        private const val NOTIFY_MIN_INTERVAL_MS = 1_000L

        /**
         * 存活实例（N7：`requestStop` 直达口——`context.startService(ACTION_STOP)`
         * 会在服务未运行时反向拉起一次 FGS 占位帧）。服务与
         * `ContextDownloadServiceController` 同进程（manifest 未设 process），
         * onDestroy 后读 null——进程死/服务已停天然免拉起。
         */
        @Volatile
        private var instance: DownloadExecutorService? = null

        internal fun peekInstance(): DownloadExecutorService? = instance
    }
}
