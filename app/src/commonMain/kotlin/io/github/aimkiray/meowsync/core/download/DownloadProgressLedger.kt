package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadDao

/**
 * §11.3 进度落库节流簿记（自 `TrackDownloadManager` 平移）——
 * `lastPersistAt`/`lastPersistBytes` 水位表的唯一持有壳：
 * 每 ~256KB / 300ms 落一次 `updateProgressIfRunning` 条件写，
 * 完成帧（bytes==total）强制写；worker 槽位移除时按 [evict] 联动清表。
 *
 * 节流常量归 `TrackDownloadManager` companion 单源（公开面不动），
 * 本类按引用消费。
 */
internal class DownloadProgressLedger(
    private val dao: DownloadDao,
    private val clock: () -> Long,
) {

    private val lastPersistAt = PlatformConcurrentMap<String, Long>()
    private val lastPersistBytes = PlatformConcurrentMap<String, Long>()

    /** §11.3 每 ~256KB / 300ms 落库节流；完成帧（bytes==total）强制写 */
    suspend fun persist(trackId: String, bytes: Long, total: Long?) {
        val now = clock()
        val done = total != null && bytes >= total
        val prevAt = lastPersistAt[trackId]
        val prevBytes = lastPersistBytes[trackId]
        if (!done &&
            prevAt != null &&
            prevBytes != null &&
            now - prevAt < TrackDownloadManager.PROGRESS_PERSIST_MS &&
            kotlin.math.abs(bytes - prevBytes) < TrackDownloadManager.PROGRESS_STEP_BYTES
        ) {
            return
        }
        // 条件写：行已 PAUSED/删除 → 0，在飞进度帧不复活 RUNNING；
        // N-e：total<=0 记 0f——除零得 +Inf→coerce 假满或 0/0=NaN
        dao.updateProgressIfRunning(
            trackId,
            total?.takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) } ?: 0f,
            bytes,
            total,
        )
        lastPersistAt[trackId] = now
        lastPersistBytes[trackId] = bytes
    }

    /**
     * worker 槽位移除的联动清（`DownloadWorkerSlots.unregister` 锁内回调
     * 调用——与原 `invokeOnCompletion` 内 `lastPersist*.remove` 位序逐位同构）。
     */
    fun evict(trackId: String) {
        lastPersistAt.remove(trackId)
        lastPersistBytes.remove(trackId)
    }
}
