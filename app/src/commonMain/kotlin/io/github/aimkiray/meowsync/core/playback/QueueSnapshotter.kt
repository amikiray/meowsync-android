package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * §9.6 快照持久化泵——防抖 `queue_snapshot` upsert + 载荷编解码。
 *
 * `QueueManager` 持有的有状态协作者：自身只拥 `persistJob` 防抖句柄；
 * 队列态/播放位经 `state`/`positionMs` 读口回采（不引入第二事实源——
 * 真值仍在 QM）。防抖协程跑在注入的 ApplicationScope（只碰 state/dao，
 * 不碰 player——位置采样须在调度方主线程完成，见 `QueueManager`
 * 调度点注释）。
 *
 * 语义与原内联实现逐位同构：
 * - `schedule` = cancel 在途任务 + `delay(debounceMs)` + `runCatching{write()}`；
 * - `writeDeferred` = detach 路径的即时异步落盘（无防抖，异常静默）；
 * - `write` = 当前态 → `QueueSnapshot` → `dao.save`。
 */
internal class QueueSnapshotter(
    private val dao: QueueSnapshotDao,
    private val json: Json,
    private val scope: CoroutineScope,
    private val debounceMs: Long,
    private val state: () -> QueueState,
    private val positionMs: () -> Long,
) {
    private var persistJob: Job? = null

    /** §9.6 防抖汇聚：新调度取消在途旧任务，debounceMs 后落一次 `queue_snapshot` upsert */
    fun schedule() {
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(debounceMs)
            runCatching { write() }
        }
    }

    /** 取消在途防抖任务（detach 先停泵再立即写——见 `QueueManager.detachPlayer`） */
    fun cancelScheduled() {
        persistJob?.cancel()
    }

    /** 即时异步落盘（detach 路径——无防抖窗口，异常静默吞） */
    fun writeDeferred() {
        scope.launch { runCatching { write() } }
    }

    /** 立即写快照（防抖任务与 detach/测试直写路径共用落点） */
    suspend fun write() {
        val s = state()
        // kotlin.time.Clock：System.currentTimeMillis 的公共对等（墙钟毫秒戳）
        @OptIn(ExperimentalTime::class)
        val savedAt = Clock.System.now().toEpochMilliseconds()
        val snapshot = s.toSnapshotPayload(
            positionMs = positionMs().coerceAtLeast(0),
            savedAt = savedAt,
        )
        dao.save(json.encodeToString(snapshot), snapshot.savedAt)
    }
}

/** `QueueState` → 快照载荷（`nextUpIds` 身份集合归一为计数——VERSION=1 格式不变） */
private fun QueueState.toSnapshotPayload(positionMs: Long, savedAt: Long): QueueSnapshot =
    QueueSnapshot(
        savedAt = savedAt,
        items = items.map { QueueSnapshot.SnapshotItem(it.queueId, it.seq, it.track, it.source) },
        currentIndex = currentIndex,
        nextUpCount = nextUpIds.size,
        order = order,
        loopMode = loopMode,
        source = source,
        positionMs = positionMs,
    )

/** 快照载荷 → 队列条目（恢复路径——queueId/seq/source 原样回填） */
internal fun QueueSnapshot.toQueueItems(): List<QueueItem> =
    items.map { QueueItem(it.queueId, it.seq, it.track, it.source) }

/**
 * 恢复路径的 NextUp 身份重建（`nextUpCount` 计数 → 窗口位次映射回身份集合）：
 * 上界 = current 之后的余量（currentIndex 本身占一格）——成员 =
 * `items[currentIndex+1 .. currentIndex+1+count)` 内条目的 queueId。
 * 持久化即归一（F-05）——窗口不变式下的连续段映射。
 */
internal fun restoredNextUpIds(
    items: List<QueueItem>,
    currentIndex: Int,
    nextUpCount: Int,
): Set<Long> = items.subList(
    currentIndex + 1,
    currentIndex + 1 + nextUpCount.coerceIn(0, (items.size - 1 - currentIndex).coerceAtLeast(0)),
).mapTo(LinkedHashSet()) { it.queueId }
