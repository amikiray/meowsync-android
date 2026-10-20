package io.github.aimkiray.meowsync.core.download

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * per-id 操作条纹锁簿记（自 `TrackDownloadManager` 平移）：同 trackId 的
 * enqueue/pause/resume/cancel/自动回队 互不插队（cancel 先于 enqueue 落库
 * 的乱序收口）；条纹数固定防无界增长。
 *
 * 语义与原内联实现逐位同构：同 id 恒落同一条纹
 * （`(hashCode and MAX_VALUE) % 条纹数`——`DownloadStateMachineTest` 按
 * 同公式选 id 构造跨条纹/同条纹序列）；全条纹锁获取段取消按 `acquired`
 * 计数逆序放还（非 `isLocked` 判定——条纹锁与他协程共享，isLocked 不代表
 * 持有权归本段）。
 */
internal class DownloadOpLocks(stripes: Int) {

    private val locks = Array(stripes) { Mutex() }

    /** trackId → 条纹锁（同 id 恒同一条纹） */
    fun mutex(trackId: String): Mutex =
        locks[(trackId.hashCode() and Int.MAX_VALUE) % locks.size]

    /**
     * 全条纹锁：cancelAll/purge 期间任何 per-id op 不插队清表动作。
     * 获取环整段包在 try 内——`Mutex.lock()` 的挂起点可吃
     * `CancellationException`：若在第 k 把上被取消，前 k-1 把按 acquired
     * 计数逆序归还（旧实现获取环在 try 外，中断即永久持有——下次
     * `purgeForServerSwitch`/`cancelAll` 死在获取段=下载域死锁）。
     * `acquired` 计数而非 `isLocked` 判定——条纹锁与他协程共享，
     * `isLocked==true` 不代表持有权归本段。
     */
    suspend fun <T> withAllLocked(block: suspend () -> T): T {
        var acquired = 0
        try {
            while (acquired < locks.size) {
                locks[acquired].lock()
                acquired++
            }
            return block()
        } finally {
            for (i in acquired - 1 downTo 0) {
                locks[i].unlock()
            }
        }
    }
}
