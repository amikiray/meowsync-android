package io.github.aimkiray.meowsync.core.download

import kotlinx.coroutines.Job

/**
 * worker 槽位簿记（自 `TrackDownloadManager` 平移）——`activeJobs` 表
 * （含 dispatcher 排队中的 worker）与「put+0→1 判定+FGS/acquire」、
 * 「remove+末位判定+stop/release」两段的 [PlatformLock] 互斥（F1——
 * 两段都是非挂起 check-then-act：若分置交错，旧 worker 的
 * release/requestStop 会把新 worker 的非引用计数 wakelock 剥脱）。
 *
 * 时序不变式与原内联实现逐位同构：
 * - `register`：put 之后 `size == 1` 判定——0→1 转换的拥有者必负责拉起
 *   FGS/锁，acquire/release 在任意交错下保持配对；
 * - `unregister`：条件移除（同 id 新 job 已入位时不动）→ `onEvicted`
 *   槽位联动清理 → 末位判定 stop/release，整段在 [jobsLock] 内；
 *   不可信端口（FGS/wakelock）包 runCatching——抛异常不阻断槽位清理。
 */
internal class DownloadWorkerSlots(
    private val serviceController: DownloadServiceController,
    private val wakeLock: DownloadWakeLock,
    private val logger: DownloadLogger,
) {

    /** 活跃 worker（含 dispatcher 排队中的） */
    private val activeJobs = PlatformConcurrentMap<String, Job>()

    /**
     * worker 槽位「put+0→1 判定+FGS/acquire」与「remove+末位判定+stop/release」
     * 的互斥锁（F1）——两段都是非挂起 check-then-act：若分置交错，旧 worker
     * 的 release/requestStop 会把新 worker 的非引用计数 wakelock 剥脱。
     */
    private val jobsLock = PlatformLock()

    val size: Int get() = activeJobs.size

    fun contains(trackId: String): Boolean = activeJobs.containsKey(trackId)

    fun job(trackId: String): Job? = activeJobs[trackId]

    fun snapshot(): List<Job> = activeJobs.values.toList()

    /**
     * 槽位登记：put+0→1 判定+FGS/acquire 同锁内（与 `unregister` 收尾段
     * 互斥）。调用序：`launch(LAZY)` → 挂 completion 回调 → 本方法 →
     * `job.start()`（D2/D3 收口——先落槽位登记再 start）。
     */
    fun register(trackId: String, job: Job) {
        jobsLock.withLock {
            if (job.isCompleted) return
            activeJobs[trackId] = job
            if (activeJobs.size == 1) {
                // 活跃下载期持 PARTIAL_WAKE_LOCK——灭屏不暂停；
                // 末位 worker 退出时 release（下方 completion 分支）；
                // put+判定+拉起同锁内，与 completion 收尾段互斥（F1）
                runCatching { serviceController.ensureForeground() }
                    .onFailure { logger.warn("ensureForeground 失败") }
                runCatching { wakeLock.acquire() }
                    .onFailure { logger.warn("wakeLock.acquire 失败") }
            }
        }
    }

    /**
     * 槽位收尾（worker completion 回调内）：条件移除 → `onEvicted`（槽位
     * 联动清理，锁内同步执行）→ 末位判定 stop/release，整体在 [jobsLock] 内
     * （F1：判与做若可交错，sandwich 时序下本段会把新 worker 的 FGS/
     * 非引用计数 wakelock 剥脱）；不可信端口包 runCatching。
     */
    fun unregister(trackId: String, job: Job, onEvicted: () -> Unit) {
        jobsLock.withLock {
            // 条件移除：同 id 新 job 已入位时不动（cancel 收敛窗超时后的
            // 复起场景）；另注：worker 全部 DB 写皆条件式，陈旧 worker 天然
            // 写不动新行——无需额外 epoch/attempt 标记
            if (activeJobs.remove(trackId, job)) {
                onEvicted()
            }
            if (activeJobs.isEmpty()) {
                runCatching { serviceController.requestStop() }
                    .onFailure { logger.warn("requestStop 失败") }
                runCatching { wakeLock.release() }
                    .onFailure { logger.warn("wakeLock.release 失败") }
            }
        }
    }
}
