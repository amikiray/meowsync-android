package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Debounces immutable queue/position samples and serializes writes in request order. */
@OptIn(ExperimentalAtomicApi::class)
internal class QueueSnapshotter(
    private val dao: QueueSnapshotDao,
    private val json: Json,
    private val scope: CoroutineScope,
    private val debounceMs: Long,
) {
    private var persistJob: Job? = null
    private val latest = AtomicLong(0L)
    private val writeMutex = Mutex()

    fun schedule(state: QueueState, positionMs: Long, immediate: Boolean = false) {
        val version = latest.incrementAndFetch()
        persistJob?.cancel()
        persistJob = scope.launch {
            if (!immediate) delay(debounceMs)
            runCatching { save(state, positionMs, version) }
        }
    }

    suspend fun write(state: QueueState, positionMs: Long) =
        save(state, positionMs, latest.incrementAndFetch())

    private suspend fun save(state: QueueState, positionMs: Long, version: Long) = writeMutex.withLock {
        if (version != latest.load()) return@withLock
        @OptIn(ExperimentalTime::class)
        val savedAt = Clock.System.now().toEpochMilliseconds()
        val snapshot = state.toSnapshotPayload(positionMs.coerceAtLeast(0), savedAt)
        // Cancel a pending debounce, not an upsert that has already taken the write lock.
        withContext(NonCancellable) {
            dao.save(json.encodeToString(snapshot), snapshot.savedAt)
        }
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
