package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * S8 本地封面索引：已下载曲 `.cover` 工件的 `trackId → file:// URI` 进程内表。
 *
 * `LocalFileLocator.coverFile` 是挂起口、`downloads` 行流是 Flow，而消费侧
 * 全是同步读——`MediaItemMapper.toMediaItem`（artworkUri 烘焙）、
 * `trackCoverUrl(s)` CompositionLocal actual、`PlayerViewModel.coverUrl(s)`、
 * `PlayingTrackCoverHydrator` 水合闸——故在 appScope 常驻 collector 把
 * 「COMPLETED + coverPath 在案 + 文件存在」的行物化成同步可查表，桥接两端
 *（`PlayingTrackCoverHydrator`/`PlayHistoryWriter` 同款 `start()` 挂接模式，
 * 双端 DI 图注册后各自由 App 入口驱动）。
 *
 * 热度控制：行流在下载进度写入期高频发射，磁盘探测按 `(trackId, coverPath)`
 * 记账——同一工件只 stat 一次；行摘除/离 COMPLETED/coverPath 清零时探记与
 * URI 同摘，重下/rename 换路径自动复探。索引之后文件被外删的陈旧 URI 由
 * 下游候选链兜底（CoverImage onError 顺链降档），不在读路径补 stat。
 */
@OptIn(ExperimentalAtomicApi::class)
class DownloadedCoverIndex(
    private val locator: LocalFileLocator,
    private val rows: Flow<List<DownloadEntity>>,
    private val appScope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)

    /** 同步读表：trackId → `file://` URI（CHM——UI/mapper 线程任意读） */
    private val uris = PlatformConcurrentMap<String, String>()

    /** collect 协程私账：trackId → 已探 (coverPath, downloadedAt)（重下即使同扩展名也会复探） */
    private val probed = HashMap<String, Pair<String, Long?>>()
    private var lastWanted: Map<String, Pair<String, Long?>> = emptyMap()
    private var hasPendingRetry = false

    /** 已下载曲的本地封面 `file://` URI；无工件/未下载/未探到 → null */
    fun coverUri(trackId: String): String? = uris[trackId]

    fun start() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch { rows.collect(::refreshRows) }
    }

    private suspend fun refreshRows(rows: List<DownloadEntity>) {
        val wanted = HashMap<String, Pair<String, Long?>>()
        for (r in rows) {
            r.coverPath?.takeIf { r.state == DownloadState.COMPLETED }
                ?.let { wanted[r.trackId] = it to r.downloadedAt }
        }
        // 稳态进度刷新（300ms）且无待重试异常时直接跳过，避免重复集合拷贝与扫表
        if (!hasPendingRetry && wanted == lastWanted) return
        lastWanted = wanted
        probed.entries.removeAll { it.key !in wanted }
        for (id in uris.keys.toSet()) {
            if (id !in wanted) uris.remove(id)
        }
        var failed = false
        for ((id, token) in wanted) {
            if (probed[id] == token) continue
            val file = try {
                locator.coverFile(id)
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Throwable) {
                // 探测异常不算终态——不记账，下次发射重探
                failed = true
                continue
            }
            probed[id] = token  // null 命中（文件缺席）与文件在案同为终态，逐对只探一次
            if (file != null) uris[id] = platformFileUri(file) else uris.remove(id)
        }
        hasPendingRetry = failed
    }
}
