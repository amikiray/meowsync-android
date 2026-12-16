package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.isUnlockManualTrackId
import io.github.aimkiray.meowsync.core.util.sqliteUtcMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val SCAN_INTERVAL_MS = 2_500L        // ≈24/min 自占——unlock-manual 30/min 桶与 picker/换源面板读口共享留余量
private const val RATE_LIMIT_BACKOFF_MS = 15_000L  // 429 无 Retry-After 时的默认退避
private const val RATE_LIMIT_BACKOFF_CAP_MS = 60_000L  // CTO裁注#3：retryAfterMs 封顶 60s
internal const val FUTURE_SKEW_MS = 5L * 60 * 1000     // 未来戳防御窗（服务端钟疯快不批量误报）

/**
 * 歌单级「检查音源更新」执行体（download-refresh 批次新增，DI appScope 单例）：
 * 对候选集逐曲 `GET /unlock/manual`（经 [probe] 窄口），`hit.updatedAt >`
 * `downloadedAt` 判旧音源 → `TrackDownloadManager.redownload` 原子删行+重排。
 *
 * - **全局单飞**：限流桶是全局资源——两屏并发扫必互踩 429，`start` 在飞返回
 *   false；扫的是分钟级长任务，挂 [scope]（applicationScope）离页续跑。
 * - **串行节奏**：每发起间隔 ≥ [intervalMs]，天然自限流；
 *   429 按 `retryAfterMs`（封顶 60s）退避一次后跳过该曲计 failed 桶（CTO裁注#3——
 *   不重发第二发，退避后该曲由下轮扫描兜底）。
 * - **快照语义**：候选集在起跑时一次算定（扫中完成的下载不补进本轮）；
 *   重下前双层复检（CTO裁注#2——扫描期间被用户删/转移的曲不得复活入队）：
 *   锁外 `downloads.downloads.value` 现值快路径 + `redownload(requireStates=
 *   {COMPLETED})` 条纹锁内前置守卫（复检到落锁间的跨锁窗由守卫收口）。
 * - **进度上报**：[state] StateFlow——Running.checked 每曲 +1（含失败）；
 *   Done 驻留至下次 start（后打开的屏仍能读到刚结束的终态，ownerKey 过滤）。
 */
class DownloadRefreshScanner(
    private val probe: ManualBindingProbe,        // 窄口——UnlockRepository 实现；批量端点平替缝
    private val downloads: TrackDownloadManager,
    private val scope: CoroutineScope,            // applicationScope——离页扫描续跑
    private val clock: () -> Long,
    private val intervalMs: Long = SCAN_INTERVAL_MS,   // 测试可注 0
    private val logger: DownloadLogger = DownloadLogger.NOOP,
) {

    /** 扫描进度（StateFlow；null=空闲）。ownerKey=发起方路由 id——屏侧据此过滤「本屏发起的扫描才挂横幅」。 */
    sealed interface ScanState {
        data class Running(
            val ownerKey: String?,
            val total: Int,          // 候选曲数（过滤后）
            val checked: Int,        // 已完成探测数（含失败）
            val requeued: Int,       // 已重下数
            val failed: Int,         // 探测失败数（含 429/解析失败）
        ) : ScanState

        data class Done(
            val ownerKey: String?,
            val total: Int,
            val requeued: Int,
            val failed: Int,
            val cancelled: Boolean,
        ) : ScanState
    }

    private val _state = MutableStateFlow<ScanState?>(null)
    val state: StateFlow<ScanState?> = _state.asStateFlow()

    private val jobLock = PlatformLock()
    private var job: Job? = null
    private var activeScanId: Long = 0L

    private fun updateStateIfCurrent(scanId: Long, next: ScanState) {
        jobLock.withLock {
            if (activeScanId == scanId) _state.value = next
        }
    }

    /** Clear a resident Done state once its owner has announced it (prevents stale snackbar replay on re-entry). */
    fun consumeDone(ownerKey: String?) {
        jobLock.withLock {
            val cur = _state.value
            if (cur is ScanState.Done && cur.ownerKey == ownerKey) {
                _state.value = null
            }
        }
    }

    /**
     * 发起扫描。返回 false = 已有扫描在飞（全局单飞）；调用方报「已有检查任务进行中」。
     */
    fun start(ownerKey: String?, tracks: List<Track>, playlistId: String?): Boolean {
        val launched = jobLock.withLock {
            if (job?.isActive == true) {
                null
            } else {
                val myId = ++activeScanId
                scope.launch(start = CoroutineStart.LAZY) { scan(myId, ownerKey, tracks, playlistId) }
                    .also { job = it }
            }
        } ?: return false
        launched.start()
        return true
    }

    /**
     * 取消在飞扫描：job.cancel——在途 GET/退避 abort（CE 沿链路传播）；
     * 已重排队的下载保留在队列（用户意图已发生，不回滚）。
     */
    fun cancel() {
        jobLock.withLock { job?.cancel() }
    }

    private suspend fun scan(scanId: Long, ownerKey: String?, tracks: List<Track>, playlistId: String?) {
        val rows = downloads.downloads.value.associateBy { it.trackId }
        val candidates = scanCandidates(tracks, rows)
        var requeued = 0
        var failed = 0
        try {
            updateStateIfCurrent(scanId, ScanState.Running(ownerKey, candidates.size, 0, 0, 0))
            candidates.forEachIndexed { i, track ->
                currentCoroutineContext().ensureActive()
                val t0 = clock()
                when (val p = probeWithRateLimitBackoff(track.id)) {
                    is ManualProbe.Bound -> {
                        val liveRow = downloads.downloads.value
                            .firstOrNull { it.trackId == track.id }
                        if (liveRow != null &&
                            liveRow.state == DownloadState.COMPLETED &&
                            isStaleBinding(p.hit, liveRow, clock())
                        ) {
                            val r = downloads.redownload(
                                track,
                                playlistId,
                                requireStates = setOf(DownloadState.COMPLETED),
                            )
                            when (r) {
                                EnqueueResult.ENQUEUED -> requeued++
                                EnqueueResult.FAILED -> failed++
                                else -> Unit
                            }
                        }
                    }
                    is ManualProbe.Failed -> failed++
                    ManualProbe.NotBound -> {}
                }
                updateStateIfCurrent(scanId, ScanState.Running(ownerKey, candidates.size, i + 1, requeued, failed))
                delay(maxOf(0L, intervalMs - (clock() - t0)))
            }
            updateStateIfCurrent(scanId, ScanState.Done(ownerKey, candidates.size, requeued, failed, cancelled = false))
        } catch (e: CancellationException) {
            updateStateIfCurrent(scanId, ScanState.Done(ownerKey, candidates.size, requeued, failed, cancelled = true))
            throw e
        } catch (_: Throwable) {
            updateStateIfCurrent(scanId, ScanState.Done(ownerKey, candidates.size, requeued, failed + 1, cancelled = false))
            logger.warn("扫描循环异常终止")
        }
    }

    /**
     * 429 单退避（CTO裁注#3）：限流首发 → 按 `retryAfterMs`（封顶 60s，
     * 缺席取 [RATE_LIMIT_BACKOFF_MS]）退避一次后原样返回——该曲落 failed
     * 桶继续下一曲，不重发第二发。退避期间 `checked` 不前进（进度行如实停住）；
     * delay 照常吃 CE——取消不吃退避。
     */
    private suspend fun probeWithRateLimitBackoff(trackId: String): ManualProbe {
        val first = probe.probe(trackId)
        if (first is ManualProbe.Failed && first.rateLimited) {
            delay((first.retryAfterMs ?: RATE_LIMIT_BACKOFF_MS).coerceIn(0L, RATE_LIMIT_BACKOFF_CAP_MS))
        }
        return first
    }
}

/**
 * 起跑快照候选集（纯函数）：同曲多入列只扫一次；id 闸同 `SourcePicker`
 * 出场口径走 [isUnlockManualTrackId]——服务端换源收单集（数值 +
 * `qq_`/`bv_`/`yt_`，三类前缀绑定经 manualStreamOverride 真消费，
 * 自有源败亡顶替——陈旧工件同该重下）；`file_`/`mix_`/`ext_` 服务端
 * 同拒（file_ 自有源无绑定概念）。仅本地 COMPLETED
 * 下载行（QUEUED/PAUSED/FAILED/无行都非「已下载旧音源」）。
 */
internal fun scanCandidates(
    tracks: List<Track>,
    rows: Map<String, DownloadEntity>,
): List<Track> = tracks
    .distinctBy { it.id }
    .filter { isUnlockManualTrackId(it.id) }
    .filter { rows[it.id]?.state == DownloadState.COMPLETED }

/**
 * 过期判定（纯函数）：绑定更新晚于下载完成 = 旧音源。
 * - `downloadedAt` null → 按 0 比（COMPLETED 行该列恒非空，null 即异常行，
 *   有绑定即重下自愈）；
 * - `updatedAt` 解析失败 → 不算过期（误报重下代价比漏报大，漏报留由下轮兜底）；
 * - 秒精度截断假阴性（spec §8.2 声明）：`updatedAt` 秒级 vs `downloadedAt`
 *   ms 级——同秒「先绑后下」`boundAt floor < downloadedAt` 漏检（窗口 ≤1s；
 *   不做 +1s 上界补偿——会把「绑完即下」常态误报成 stale）；
 * - 未来戳防御：服务端钟疯快会让全曲假过期——超 `nowMs + FUTURE_SKEW_MS`
 *   的戳按不可判定跳过；
 * - 不比对 mediaId：行上没记下载时用的哪条绑定，无从比（同 mediaId 重绑
 *   是幂等无害假阳性）。
 */
internal fun isStaleBinding(hit: UnlockManualHit, row: DownloadEntity, nowMs: Long): Boolean {
    val boundAtMs = sqliteUtcMs(hit.updatedAt) ?: return false
    if (boundAtMs > nowMs + FUTURE_SKEW_MS) return false
    return boundAtMs > (row.downloadedAt ?: 0L)
}
