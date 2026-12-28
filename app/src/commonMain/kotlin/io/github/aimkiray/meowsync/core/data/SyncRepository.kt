package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.SyncChange
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.SyncPushRequest
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.feature.playlist.LOCAL_PL_PREFIX
import io.github.aimkiray.meowsync.feature.playlist.PlaylistAppendResult
import io.github.aimkiray.meowsync.feature.playlist.PlaylistDoc
import io.github.aimkiray.meowsync.feature.playlist.PlaylistDocEdit
import io.github.aimkiray.meowsync.feature.playlist.PlaylistEditInput
import io.github.aimkiray.meowsync.feature.playlist.PlaylistUpdateError
import io.github.aimkiray.meowsync.feature.playlist.TrackMetaPatch
import io.github.aimkiray.meowsync.feature.playlist.isEphemeralPlaylistId
import io.github.aimkiray.meowsync.feature.playlist.resolveUniquePlaylistName
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.math.min
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * §12 `SyncRepository`：seq 分页拉取 + 最小集推送（`playlist:<id>` 墓碑 +
 * `lib:index` + 白名单 `doc:*`——§12.1 收窄为「两历史 doc 可推」，
 * 见 `PlaylistCacheRepository.PUSHABLE_DOC_KEYS`）。
 *
 * 拉取（§12.2）：`since` 持久水位线（服务端 seq 域，只进不出）；`hasMore`
 * 以页内最大 seq 续拉；`reset=true`（水位越顶自愈）清同步表后按全量应用——
 * 清表与本页应用同一事务收口，墓碑表/localDirty 行跨 reset 留存；
 * 零进展页断连防空转；`serverTime` 不回喂。
 * 推送（§12.3）：未推墓碑 + dirty playlist 行（put）+ dirty kv 行（`lib:index` 对象值 / 白名单 `doc:*`
 * 原文串——doc wire 形是 JSON 字符串原语，打包走 `JsonPrimitive(valueJson)`；
 * 推送戳=行存 `updatedAt` 写时刻，非发送时刻），
 * 按 ≤450/批切块（服务端 MAX_CHANGES=500 硬顶）；`conflicts` 采纳服务端现值
 * （外层 key 权威）；`applied` 标墓碑已推/清 kv 脏；`rejected` 记日志不静默重试。
 * 触发（§12.3）：`start()` 由 connectivity 首值驱动首拉 + 网络恢复补拉；
 * `onForeground()` >60s 补拉（`MeowSyncApp` started 计数 0→1 调用）；
 * `deleteSyncedPlaylist`/`updatePushableDoc`/`appendTrackToPlaylist` 后防抖
 * 1.5s 汇聚；失败指数退避 2s→60s。
 *
 * 推送面 playlist 段（本单元起 `playlist:<id>` put 回推通道）：dirty 歌单行
 * → put（ephemeral id——single_song_/saved_queue_——跳过不发；坏 rawJson/超
 * 256KB 按 blocked 留痕保脏）；`applied` 同 key 墓碑/put 两态各自收口
 *（markTombstonePushed + setPlaylistDirty 双 UPDATE，缺位方空操作幂等）；
 * `conflicts` 采纳服务端现值由 applier 落行且清脏——收敛无回环。
 */

/** [SyncRepository.appendTrackToPlaylist] 回执：append 结果 + 目标歌单名（notice 文案用） */
data class PlaylistAppendOutcome(
    val result: PlaylistAppendResult,
    val playlistName: String,
)

data class PlaylistCreateOutcome(
    val ok: Boolean,
    val playlistId: String? = null,
    val name: String = "",
    val autoNumbered: Boolean = false,
)

data class PlaylistCreateAndAppendOutcome(
    val ok: Boolean,
    val playlistId: String? = null,
    val playlistName: String = "",
    val autoNumbered: Boolean = false,
    val appendResult: PlaylistAppendResult = PlaylistAppendResult.INVALID,
)

data class PlaylistUpdateOutcome(
    val ok: Boolean,
    val changed: Boolean = false,
    val name: String = "",
    val error: PlaylistUpdateError? = null,
)

data class PlaylistTrackRemoveOutcome(
    val removed: Boolean,
    val playlistName: String = "",
)

data class PlaylistTrackEditOutcome(
    val hit: Boolean,
    val changed: Boolean,
)

@OptIn(ExperimentalAtomicApi::class)
class SyncRepository(
    private val api: MeowSyncApi,
    private val store: SyncStore,
    private val applier: SyncApplier,
    private val json: Json,
    private val connectivity: ConnectivityObserver,
    private val appScope: CoroutineScope,
    initiallyReady: Boolean = false,
    private val isForeground: StateFlow<Boolean> = MutableStateFlow(true),
) {
    private val syncMutex = Mutex()
    private val readyDeployment = MutableStateFlow(if (initiallyReady) Any() else null)
    // 区分「冷启未开闸」（允许本地先落脏、待开闸后推）与「换服显式关闸」（严禁任何本地落库）
    private val writeGateClosed = AtomicBoolean(false)
    internal val localWriteDeployment: Any? get() = readyDeployment.value

    private fun requireSameDeployment(expected: Any?) {
        if (writeGateClosed.load() || expected !== localWriteDeployment) {
            throw IOException("server changed before local sync write")
        }
    }

    internal fun setServerReadyLocked(ready: Boolean) {
        if (!ready) {
            writeGateClosed.store(true)
            readyDeployment.value = null
            pullRetryFailures.store(0)
            deferredPullRetryOnForeground.store(false)
            pushJob.exchange(null)?.cancel()
            pullRetryJob.exchange(null)?.cancel()
            activeSyncJob.exchange(null)?.cancel()
        } else if (readyDeployment.value == null) {
            _localPushBlocks.value = emptyMap()
            pullRetryFailures.store(0)
            deferredPullRetryOnForeground.store(false)
            writeGateClosed.store(false)
            readyDeployment.value = Any()
        }
    }

    private fun requireServerReady() {
        if (readyDeployment.value == null) throw IOException("server switch recovery incomplete")
    }
    // kotlin.concurrent.atomics —— java.util.concurrent.AtomicBoolean/@Volatile
    // 的公共对等型（CAS/load/store 同语义；JVM 即同源实现）
    private val started = AtomicBoolean(false)
    // 排程 job 引用原子化（S10）：requestPush/schedulePullRetry 可由多协程
    // 并发触达（拉尾排推/写口防抖/退避链），`var job` 的 isActive 检查+
    // 赋值是 check-then-set——并发下两趟都看到「无在途」双发。
    // LAZY 起 job → CAS 占位 → start：未占到的取消不跑，天然单飞。
    private val pushJob = AtomicReference<Job?>(null)
    private val pullRetryJob = AtomicReference<Job?>(null)
    private val activeSyncJob = AtomicReference<Job?>(null)
    private val switchingLockCount = AtomicInt(0)
    private val pullRetryFailures = AtomicInt(0)
    private val deferredPullRetryOnForeground = AtomicBoolean(false)
    private val lastPullTry = AtomicLong(0L)

    internal enum class LocalPushBlock { TOO_LARGE, INVALID_VALUE_OR_KEY }
    private val _localPushBlocks = MutableStateFlow<Map<String, LocalPushBlock>>(emptyMap())
    internal val localPushBlocks = _localPushBlocks.asStateFlow()

    /** 测试钩子：时钟 / 防抖窗 / 退避底数可替换；日志收集可断言 */
    @OptIn(ExperimentalTime::class)
    internal var clock: () -> Long = { Clock.System.now().toEpochMilliseconds() }
    internal var pushDebounceMs: Long = DEBOUNCE_MS
    internal var retryBaseMs: Long = RETRY_BASE_MS
    internal var pullRetryMs: Long = PULL_RETRY_MS
    internal var foregroundPullMs: Long = FOREGROUND_PULL_MS
    internal var pushBatchSize: Int = PUSH_BATCH_SIZE
    internal var pullAllTimeoutMs: Long = PULL_ALL_TIMEOUT_MS
    internal var maxPushRetriesForeground: Int = MAX_PUSH_RETRIES_FOREGROUND
    internal var maxPushRetriesBackground: Int = MAX_PUSH_RETRIES_BACKGROUND
    internal var maxPullRetriesForeground: Int = MAX_PULL_RETRIES_FOREGROUND
    internal var log: (String) -> Unit = {}

    /**
     * §3.6 应用启动挂接（MeowSyncApp.onCreate 调用）：首拉由 connectivity
     * 流初值驱动（在线即拉，离线在网回时补）——不再显式 launch 一发，
     * 避免与流初值重复拉取；网络恢复（false→true 沿）续拉。
     * collect 体内**只 launch 不直跑**（S11）：直跑时 syncSafely 挂 syncMutex，
     * 整个 collect 随之冻结——在途 sync 期间到达的 online 发射被 conflate 成
     * 末值，且与 distinct 上帧比对后恢复沿被吞（true→false→true 收敛回 true
     * = 无沿）；起子协程后 collect 即时返回，边沿逐帧入队等锁不丢
     * （syncSafely 内部互斥防重入）。
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch {
            connectivity.isOnline.combine(readyDeployment) { online, deployment -> deployment.takeIf { online } }
                .distinctUntilChanged().collect { deployment ->
                    if (deployment != null) {
                        pullRetryFailures.store(0)
                        launch { syncSafely() }
                    }
                }
        }
    }

    /** §12.3 回前台补拉（距上次 pull 发起 >60s 或后台失败被抑制过才发——事件不刷请求）；未满间隔时若后台曾熔断遗留脏变更则补推 */
    fun onForeground() {
        pullRetryFailures.store(0)
        if (readyDeployment.value == null) return
        val deferred = deferredPullRetryOnForeground.exchange(false)
        if (deferred || clock() - lastPullTry.load() >= foregroundPullMs) {
            requestSync()
        } else if (connectivity.isOnlineNow()) {
            appScope.launch {
                val dirty = runCatching { syncMutex.withLock { hasPendingPush() } }.getOrDefault(false)
                if (dirty) requestPush()
            }
        }
    }

    /**
     * §12.3 本地删除歌单：删行 + 持久墓碑（pushed=false）+ lib:index 读改写标脏，
     * 防抖汇聚后推送。单事务收口。
     *
     * 锁纪律（S3）：写段进 `syncMutex`——锁外落笔可在换服 migrate 清表后留一条
     * 未推墓碑，下一趟 push 打上 B 服。调用链实测：生产唯一调用点
     * `PlaylistViewModel.deletePlaylist`（Scope.LIB 分支，`viewModelScope`
     * 锁外发起）；SyncRepository 内部与测试均无锁内调用点——包锁安全
     * （Mutex 非重入，若存在锁内调用方再套会死锁）。`requestPush` 留锁外：
     * 防抖 job 自取锁，不占临界区。
     */
    suspend fun deleteSyncedPlaylist(playlistId: String) {
        val deployment = localWriteDeployment
        syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                store.deletePlaylistRow(playlistId)
                store.putTombstone(PlaylistTombstoneEntity(playlistId, clock(), pushed = false))
                store.trimTombstones(PL_TOMB_CAP)
                rebuildLibIndexLocked()
            }
        }
        requestPush()
    }

    /**
     * 「添加到歌单」写口（§12.3 playlist put 回推面配套）：锁内 RMW——
     * `syncMutex` 内 `PlaylistDoc.rawObject` 读档 → `PlaylistDocEdit.appendTrackToDoc`
     * 纯变换 → 写分支（ADDED/RESTORED）单事务 upsert `localDirty=true` +
     * `dropTombstone`（行活即删知作废，防同批 tombstone+put 双发）+
     * `rebuildLibIndexLocked`（trackCount 进 briefs 随批推送）；EXISTS/INVALID
     * 不落盘（web `exists` 不 `savePlaylistsToStorage` 同口径）。锁外防抖推送。
     *
     * 锁纪律与 `deleteSyncedPlaylist`/`updatePushableDoc` 同一（S3）：读-改-写
     * 全在锁内，`requireSameDeployment` 防换服窗落笔。
     */
    suspend fun appendTrackToPlaylist(
        playlistId: String,
        track: Track,
    ): PlaylistAppendOutcome {
        val deployment = localWriteDeployment
        val outcome = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val row = store.playlist(playlistId)
                if (row == null || row.deleted) {
                    PlaylistAppendOutcome(PlaylistAppendResult.NOT_FOUND, "")
                } else {
                    val doc = PlaylistDoc.rawObject(row.rawJson, json)
                    if (doc == null) {
                        PlaylistAppendOutcome(PlaylistAppendResult.INVALID, row.name)
                    } else {
                        val now = clock()
                        val r = PlaylistDocEdit.appendTrackToDoc(
                            doc = doc,
                            playlistId = playlistId,
                            entry = PlaylistDocEdit.slimTrackJson(track, json),
                            now = now,
                            json = json,
                        )
                        when (r.result) {
                            PlaylistAppendResult.ADDED, PlaylistAppendResult.RESTORED -> {
                                // 空白本地单首曲入单时自动派生封面，同步写回 entity 与 lib:index
                                store.upsertPlaylist(
                                    row.copy(
                                        coverImgUrl = PlaylistDoc.displayCoverOf(r.doc, playlistId),
                                        rawJson = r.doc.toString(),
                                        trackCount = r.trackCount,
                                        updatedAt = now,
                                        localDirty = true,
                                    ),
                                )
                                store.dropTombstone(playlistId)
                                rebuildLibIndexLocked()
                            }
                            // EXISTS/INVALID 不落盘（web exists 不 save 同口径）
                            else -> Unit
                        }
                        PlaylistAppendOutcome(r.result, row.name)
                    }
                }
            }
        }
        if (outcome.result == PlaylistAppendResult.ADDED ||
            outcome.result == PlaylistAppendResult.RESTORED
        ) {
            requestPush()
        }
        return outcome
    }

    /** 新建空白本地歌单并置顶进 `lib:index.order`（对齐 Web `createLocalPlaylist`） */
    suspend fun createLocalPlaylist(name: String): PlaylistCreateOutcome {
        val deployment = localWriteDeployment
        val outcome = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val live = store.alivePlaylists()
                val resolved = resolveUniquePlaylistName(name, live.map { it.name })
                    ?: return@inTransaction PlaylistCreateOutcome(ok = false)
                val (id, now) = allocateLocalPlaylistIdLocked()
                val doc = PlaylistDocEdit.newBlankLocalPlaylistDoc(id, resolved.name, now)
                store.upsertPlaylist(
                    SyncedPlaylistEntity(
                        playlistId = id,
                        name = resolved.name,
                        coverImgUrl = null,
                        trackCount = 0,
                        rawJson = doc.toString(),
                        updatedAt = now,
                        deleted = false,
                        localDirty = true,
                    ),
                )
                store.dropTombstone(id)
                val existingOrder = currentLibIndexOrderLocked()
                rebuildLibIndexLocked(preferredOrder = listOf(id) + existingOrder)
                PlaylistCreateOutcome(
                    ok = true,
                    playlistId = id,
                    name = resolved.name,
                    autoNumbered = resolved.autoNumbered,
                )
            }
        }
        if (outcome.ok) requestPush()
        return outcome
    }

    /** 单事务新建本地歌单并立刻追加一首歌（「添加到歌单」内联建单） */
    suspend fun createLocalPlaylistAndAppend(
        name: String,
        track: Track,
    ): PlaylistCreateAndAppendOutcome {
        val deployment = localWriteDeployment
        val outcome = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val live = store.alivePlaylists()
                val resolved = resolveUniquePlaylistName(name, live.map { it.name })
                    ?: return@inTransaction PlaylistCreateAndAppendOutcome(ok = false)
                val (id, now) = allocateLocalPlaylistIdLocked()
                val blankDoc = PlaylistDocEdit.newBlankLocalPlaylistDoc(id, resolved.name, now)
                val appended = PlaylistDocEdit.appendTrackToDoc(
                    doc = blankDoc,
                    playlistId = id,
                    entry = PlaylistDocEdit.slimTrackJson(track, json),
                    now = now,
                    json = json,
                )
                val finalDoc = if (appended.result == PlaylistAppendResult.ADDED) appended.doc else blankDoc
                val finalCount = if (appended.result == PlaylistAppendResult.ADDED) appended.trackCount else 0
                store.upsertPlaylist(
                    SyncedPlaylistEntity(
                        playlistId = id,
                        name = resolved.name,
                        coverImgUrl = PlaylistDoc.displayCoverOf(finalDoc, id),
                        trackCount = finalCount,
                        rawJson = finalDoc.toString(),
                        updatedAt = now,
                        deleted = false,
                        localDirty = true,
                    ),
                )
                store.dropTombstone(id)
                val existingOrder = currentLibIndexOrderLocked()
                rebuildLibIndexLocked(preferredOrder = listOf(id) + existingOrder)
                PlaylistCreateAndAppendOutcome(
                    ok = true,
                    playlistId = id,
                    playlistName = resolved.name,
                    autoNumbered = resolved.autoNumbered,
                    appendResult = appended.result,
                )
            }
        }
        if (outcome.ok) requestPush()
        return outcome
    }

    /** 编辑已同步歌单名称与封面（对齐 Web `updateLocalPlaylist`） */
    suspend fun updateSyncedPlaylist(
        playlistId: String,
        input: PlaylistEditInput,
    ): PlaylistUpdateOutcome {
        val deployment = localWriteDeployment
        val outcome = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val row = store.playlist(playlistId)
                if (row == null || row.deleted) {
                    return@inTransaction PlaylistUpdateOutcome(false, error = PlaylistUpdateError.NOT_FOUND)
                }
                val doc = PlaylistDoc.rawObject(row.rawJson, json)
                    ?: return@inTransaction PlaylistUpdateOutcome(false, name = row.name, error = PlaylistUpdateError.INVALID)
                val otherNames = store.alivePlaylists()
                    .filter { it.playlistId != playlistId }
                    .map { it.name }
                val now = clock()
                val r = PlaylistDocEdit.updatePlaylistDoc(doc, playlistId, input, otherNames, now)
                if (!r.ok) {
                    return@inTransaction PlaylistUpdateOutcome(false, name = r.name, error = r.error)
                }
                if (r.changed) {
                    store.upsertPlaylist(
                        row.copy(
                            name = r.name,
                            coverImgUrl = r.displayCoverImgUrl,
                            rawJson = r.doc.toString(),
                            updatedAt = now,
                            localDirty = true,
                        ),
                    )
                    store.dropTombstone(playlistId)
                    rebuildLibIndexLocked()
                }
                PlaylistUpdateOutcome(ok = true, changed = r.changed, name = r.name)
            }
        }
        if (outcome.ok && outcome.changed) requestPush()
        return outcome
    }

    /** 调整曲库歌单顺序（只更新 `lib:index.order`，对齐 Web `reorderPlaylists`） */
    suspend fun reorderLibraryPlaylists(orderedIds: List<String>): Boolean {
        val deployment = localWriteDeployment
        val changed = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val liveIds = store.alivePlaylists().map { it.playlistId }.toSet()
                val current = currentLibIndexOrderLocked().filter { it in liveIds }
                val next = buildList {
                    val seen = HashSet<String>()
                    for (id in orderedIds) {
                        if (id in liveIds && seen.add(id)) add(id)
                    }
                    for (id in current) {
                        if (seen.add(id)) add(id)
                    }
                    for (id in liveIds) {
                        if (seen.add(id)) add(id)
                    }
                }
                if (next == current && store.kv(PlaylistCacheRepository.KEY_LIB_INDEX) != null) {
                    false
                } else {
                    rebuildLibIndexLocked(preferredOrder = next)
                    true
                }
            }
        }
        if (changed) requestPush()
        return changed
    }

    /** 从歌单移除单首曲目（本地单删 `tracks`；远端单删 `addedTracks` 或记 `removedTrackIds`） */
    suspend fun removeTrackFromPlaylist(
        playlistId: String,
        songId: String,
        currentVisibleCount: Int = 0,
        knownRemoteTrack: Boolean = false,
    ): PlaylistTrackRemoveOutcome {
        val deployment = localWriteDeployment
        val outcome = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val row = store.playlist(playlistId)
                if (row == null || row.deleted) {
                    return@inTransaction PlaylistTrackRemoveOutcome(false)
                }
                val doc = PlaylistDoc.rawObject(row.rawJson, json)
                    ?: return@inTransaction PlaylistTrackRemoveOutcome(false, row.name)
                val now = clock()
                val r = PlaylistDocEdit.removeTrackFromDoc(
                    doc = doc,
                    playlistId = playlistId,
                    songId = songId,
                    currentVisibleCount = currentVisibleCount,
                    now = now,
                    knownRemoteTrack = knownRemoteTrack,
                )
                if (r.removed) {
                    store.upsertPlaylist(
                        row.copy(
                            coverImgUrl = r.displayCoverImgUrl,
                            rawJson = r.doc.toString(),
                            trackCount = r.trackCount,
                            updatedAt = now,
                            localDirty = true,
                        ),
                    )
                    store.dropTombstone(playlistId)
                    rebuildLibIndexLocked()
                }
                PlaylistTrackRemoveOutcome(r.removed, row.name)
            }
        }
        if (outcome.removed) requestPush()
        return outcome
    }

    /** 编辑歌单内单首曲目元数据（歌名/歌手/专辑/时长） */
    suspend fun editTrackInPlaylist(
        playlistId: String,
        songId: String,
        patch: TrackMetaPatch,
        remoteTrack: Track? = null,
    ): PlaylistTrackEditOutcome {
        val deployment = localWriteDeployment
        val outcome = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val row = store.playlist(playlistId)
                if (row == null || row.deleted) {
                    return@inTransaction PlaylistTrackEditOutcome(false, false)
                }
                val doc = PlaylistDoc.rawObject(row.rawJson, json)
                    ?: return@inTransaction PlaylistTrackEditOutcome(false, false)
                val now = clock()
                val r = PlaylistDocEdit.editTrackInDoc(
                    doc = doc,
                    playlistId = playlistId,
                    songId = songId,
                    patch = patch,
                    remoteTrack = remoteTrack,
                    now = now,
                )
                if (r.hit && r.changed) {
                    store.upsertPlaylist(
                        row.copy(
                            rawJson = r.doc.toString(),
                            updatedAt = now,
                            localDirty = true,
                        ),
                    )
                    store.dropTombstone(playlistId)
                }
                PlaylistTrackEditOutcome(r.hit, r.changed)
            }
        }
        if (outcome.hit && outcome.changed) requestPush()
        return outcome
    }

    /** 调整歌单内曲序（本地单重排 `tracks`；远端单写 `trackOrder`） */
    suspend fun reorderTracksInPlaylist(
        playlistId: String,
        orderedIds: List<String>,
    ): Boolean {
        val deployment = localWriteDeployment
        val changed = syncMutex.withLock {
            requireSameDeployment(deployment)
            store.inTransaction {
                val row = store.playlist(playlistId)
                if (row == null || row.deleted) return@inTransaction false
                val doc = PlaylistDoc.rawObject(row.rawJson, json) ?: return@inTransaction false
                val now = clock()
                val r = PlaylistDocEdit.reorderTracksInDoc(doc, playlistId, orderedIds, now)
                if (r.changed) {
                    val coverChanged = r.displayCoverImgUrl != row.coverImgUrl
                    store.upsertPlaylist(
                        row.copy(
                            coverImgUrl = r.displayCoverImgUrl,
                            rawJson = r.doc.toString(),
                            updatedAt = now,
                            localDirty = true,
                        ),
                    )
                    store.dropTombstone(playlistId)
                    if (coverChanged) rebuildLibIndexLocked()
                }
                r.changed
            }
        }
        if (changed) requestPush()
        return changed
    }

    /** 手动同步口（下拉刷新等）：先拉后推，异常抛给调用方 */
    suspend fun syncNow() {
        syncMutex.withLock {
            requireServerReady()
            pullAllLocked()
            pushPendingLocked()
        }
    }

    /**
     * 换服迁移锁入口（`ServerSwitchJanitor.migrate`）：迁移全程与在途
     * pull/push 互斥——否则换址瞬间的 push 仍会把旧墓碑/lib:index 打上 B 服。
     */
    internal suspend fun <T> withSyncLock(
        cancelBackground: Boolean = false,
        block: suspend () -> T,
    ): T {
        if (!cancelBackground) return syncMutex.withLock { block() }
        // 换服迁移/关闸前先抬起 switchingLockCount 阻挡已排队的 syncSafely() 穿插，再取消后台 appScope
        // 排程与在途自动拉推，避免坏服占锁达 PULL_ALL_TIMEOUT_MS(5min) 拖死切服；
        // 调用方显式持有的 pullAll()/pushPending() 协程仍由 syncMutex 串行等待收尾，不中途插队翻址
        switchingLockCount.addAndFetch(1)
        return try {
            pushJob.exchange(null)?.cancel()
            pullRetryJob.exchange(null)?.cancel()
            activeSyncJob.exchange(null)?.cancel()
            syncMutex.withLock { block() }
        } finally {
            switchingLockCount.addAndFetch(-1)
        }
    }

    /**
     * §12.1 白名单 `doc:*` 整文档写口（`PlayHistoryWriter` 专用）：`syncMutex`
     * 内读改写 upsert `synced_kv(localDirty=true, updatedAt=clock)`，锁外防抖推送。
     * transform 在锁内跑——读旧值与落新值同一临界区（与 deleteSyncedPlaylist
     * 同一条锁纪律：锁外落笔可在换服 migrate 清表后留残行）。
     * 非白名单键硬拒（require）——白名单外的 doc 推送是契约违例。
     * transform 结果与现值相同 → 不 upsert/不标脏/不 requestPush
     *（Web `knownContent` 回声判据同口径：同值覆写不产生推送）。
     */
    internal suspend fun updatePushableDoc(
        key: String,
        deployment: Any? = localWriteDeployment,
        transform: (current: String?) -> String,
    ) {
        require(key in PlaylistCacheRepository.PUSHABLE_DOC_KEYS) {
            "doc 推送白名单外键: $key"
        }
        val changed = syncMutex.withLock {
            requireSameDeployment(deployment)
            val current = store.kv(key)?.takeUnless { it.deleted }?.valueJson
            val next = transform(current)
            if (next == current) {
                false
            } else {
                store.upsertKv(
                    SyncedKvEntity(
                        key = key,
                        valueJson = next,
                        updatedAt = clock(),
                        deleted = false,
                        localDirty = true,
                    ),
                )
                true
            }
        }
        if (changed) requestPush()
    }

    /** §12.2 拉取流程——seq 水位分页循环 */
    suspend fun pullAll() = syncMutex.withLock {
        requireServerReady()
        pullAllLocked()
    }

    /** §12.3 推送流程——最小集：playlist 墓碑 + playlist put + lib:index + 白名单 doc:* */
    suspend fun pushPending() {
        syncMutex.withLock {
            requireServerReady()
            pushPendingLocked()
        }
    }

    // ── 内部实现（锁内变体）──

    /**
     * §12.2 拉取流程——seq 水位分页循环。
     * 循环总体有总截止 [pullAllTimeoutMs]（S12）：每页请求已有 §6.4 socket 档
     * 60s，但 PAGE_GUARD=100 页的合法上界 ≈100min——期间 syncMutex 一直被
     * 占，syncNow 常转、updatePushableDoc/换服 migrate 全部排队；挂一页
     * （服务端半死不答、socket 读超时迟迟不触发）同样拖死全部同步路径。
     * TimeoutCancellationException 就地翻译成 IOException（业务超时而非
     * 协程取消——不污染 CE 语义，syncSafely 按失败排退避补拉、syncNow
     * 调用方按普通失败收口）；外层协程被取消仍是正常 CE 传播。
     */
    private suspend fun pullAllLocked() {
        lastPullTry.store(clock())
        var since = store.since().coerceAtLeast(0L)   // 非法 since 防呆
        var guard = 0
        val completed = withTimeoutOrNull(pullAllTimeoutMs) {
            while (true) {
                val page = checkedPull { api.syncPull(since) }
                // reset=true（水位越顶自愈）：清表 + 应用本页（即全量首页）同一事务
                // 收口——清表与落项不分离，两半间不留残态
                store.inTransaction {
                    if (page.reset == true) {
                        store.clearSyncTables()
                        since = 0
                    }
                    for (item in page.items) applier.applyItem(store, item)
                    // 只有「已应用」的 seq 许进水位线；缺 seq/零号项不推进
                    page.items.maxOfOrNull { it.seq }
                        ?.takeIf { it > since }
                        ?.let { store.putSince(it) }
                }
                val after = store.since()
                val progressed = after > since
                since = after
                if (page.hasMore != true || !progressed || ++guard >= PAGE_GUARD) break
            }
            true
        }
        if (completed == null) {
            throw IOException("sync pull timed out after ${pullAllTimeoutMs}ms (since=$since)")
        }
        pullRetryFailures.store(0)
        deferredPullRetryOnForeground.store(false)
        store.putMeta(SyncMetaDao.KEY_LAST_PULL_AT, clock().toString())
        // 远端应用可能带出本地赢回推（lib:index/白名单 doc 标脏、墓碑回推标记）——排一趟 push
        if (hasPendingPush()) requestPush()
    }

    private suspend fun sendableChanges(): List<SyncChange> {
        val changes = store.unpushedTombstones().mapTo(mutableListOf()) { t ->
            SyncChange(
                key = "${PlaylistCacheRepository.PLAYLIST_PREFIX}${t.playlistId}",
                value = null,
                updatedAt = t.deletedAt,
                deleted = true,
            )
        }
        val blocked = mutableMapOf<String, LocalPushBlock>()
        // dirty playlist → `playlist:<id>` put（次序声明：墓碑→put→kv——
        // 同批内 lib:index freshest 收尾）
        for (row in store.dirtyPlaylists()) {
            // 播放上下文产物（single_song_/saved_queue_）不推——
            // web `buildChanges` `isEphemeralPlaylistId→continue` 同口径；
            // 不算 blocked、脏位留存无害（合法不可推形）
            if (isEphemeralPlaylistId(row.playlistId)) continue
            val key = "${PlaylistCacheRepository.PLAYLIST_PREFIX}${row.playlistId}"
            val value = runCatching { json.parseToJsonElement(row.rawJson) }.getOrNull()
                as? JsonObject
            when {
                // 解析失败/非对象 → blocked 留痕保脏（kv 段同款）
                value == null -> blocked[key] = LocalPushBlock.INVALID_VALUE_OR_KEY
                value.toString().encodeToByteArray().size > MAX_VALUE_BYTES ->
                    blocked[key] = LocalPushBlock.TOO_LARGE
                // 推送戳=行存戳（写时刻）——kvPushChange 同纪律，离线长退避不冒新戳
                else -> changes += SyncChange(
                    key = key,
                    value = value,
                    updatedAt = row.updatedAt,
                    deleted = false,
                )
            }
        }
        for (kv in store.dirtyKvs()) {
            val change = kvPushChange(kv)
            when {
                change == null -> blocked[kv.key] = LocalPushBlock.INVALID_VALUE_OR_KEY
                (change.value?.toString() ?: "null").encodeToByteArray().size > MAX_VALUE_BYTES ->
                    blocked[kv.key] = LocalPushBlock.TOO_LARGE
                else -> changes += change
            }
        }
        for ((key, reason) in blocked) {
            if (_localPushBlocks.value[key] != reason) log("[sync] local change not sent: key=$key reason=$reason")
        }
        _localPushBlocks.value = blocked
        return changes
    }

    private suspend fun pushPendingLocked(): Set<SyncChange> {
        val sendable = sendableChanges()
        if (sendable.isEmpty()) return emptySet()
        // 服务端 MAX_CHANGES=500 整批硬顶：按 ≤450/批切块续推——墓碑洪峰
        // （如整库清歌单）不撞确定性 400 永败；批内 applied/conflicts 独立收口，
        // 中途失败时未走到的块留着下趟续推
        for (chunk in sendable.chunked(pushBatchSize)) {
            val resp = checkedPush { api.syncPush(SyncPushRequest(chunk)) }
            val sentByKey = chunk.associateBy { it.key }
            store.inTransaction {
                // conflicts 回包=服务端现值：采纳对齐（外层 key 权威铺平 item，
                // 同 pull 应用路径）
                for (c in resp.conflicts) {
                    applier.applyItem(store, c.item.copy(key = c.key))
                }
                for (key in resp.applied) {
                    if (key.startsWith(PlaylistCacheRepository.PLAYLIST_PREFIX)) {
                        val id = key.removePrefix(PlaylistCacheRepository.PLAYLIST_PREFIX)
                        if (sentByKey[key]?.deleted == false) {
                            // 活歌单 put 已落服务端：清除可能残余的旧远端墓碑并清脏
                            store.dropTombstone(id)
                            store.setPlaylistDirty(id, false)
                        } else {
                            // 同 key 墓碑/put 两态各自收口——缺位方的 UPDATE 空操作幂等
                            store.markTombstonePushed(id)
                            store.setPlaylistDirty(id, false)
                        }
                    } else {
                        // kv applied（lib:index / 白名单 doc:*）统一清脏——
                        // 未知键的 setKvDirty 是无害空 UPDATE
                        store.setKvDirty(key, false)
                    }
                }
                // rejected：invalid key/future-ts 是客户端 bug——记日志，不静默重试
                for (r in resp.rejected) {
                    log("[sync] 服务端拒绝变更: key=${r.key} reason=${r.reason}")
                }
            }
        }
        store.putMeta(SyncMetaDao.KEY_LAST_PUSH_AT, clock().toString())
        return sendable.toSet()
    }

    /**
     * dirty kv 行 → push 项；白名单外/坏行 → null（log 留痕不静默）。
     * `doc:*` wire 形是 **JSON 字符串原语**（整文档原文包一层串）——打包走
     * `JsonPrimitive(valueJson)`，禁 parse 成数组（SyncApplier.kvValueText 的
     * 解包对称面；`lib:index` 才是对象值）。
     * `updatedAt` 取**行存戳（写时刻）**——Web `sync.js` `metaTs(lsKey)` 同口径；
     * 打发送时刻会让离线/长退避后的脏行拿新戳冒充写戳，LWW 误赢且不产 conflict。
     */
    private fun kvPushChange(kv: SyncedKvEntity): SyncChange? = when {
        kv.key == PlaylistCacheRepository.KEY_LIB_INDEX -> {
            val value = if (kv.deleted) {
                null
            } else {
                kv.valueJson?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
            }
            if (!kv.deleted && value == null) {
                null
            } else {
                SyncChange(
                    key = kv.key,
                    value = value,
                    updatedAt = kv.updatedAt,
                    deleted = kv.deleted,
                )
            }
        }
        kv.key in PlaylistCacheRepository.PUSHABLE_DOC_KEYS -> {
            if (!kv.deleted && kv.valueJson == null) {
                null
            } else {
                SyncChange(
                    key = kv.key,
                    // 墓碑行 value 恒 null；活行 = JsonPrimitive(原文串)
                    value = if (kv.deleted) null else kv.valueJson?.let { JsonPrimitive(it) },
                    updatedAt = kv.updatedAt,
                    deleted = kv.deleted,
                )
            }
        }
        else -> null
    }

    private suspend fun hasPendingPush(): Boolean = sendableChanges().isNotEmpty()

    private suspend fun allocateLocalPlaylistIdLocked(): Pair<String, Long> {
        var ts = clock()
        var id = "$LOCAL_PL_PREFIX$ts"
        while (store.playlist(id) != null) {
            ts++
            id = "$LOCAL_PL_PREFIX$ts"
        }
        return id to ts
    }

    private suspend fun currentLibIndexOrderLocked(): List<String> {
        val existing = store.kv(PlaylistCacheRepository.KEY_LIB_INDEX)
        return LibIndexCodec.parse(existing?.takeIf { !it.deleted }?.valueJson, json).order
    }

    /** lib:index 读改写（§12.3）：保留未知字段，覆写 order/playlists/updatedAt，标脏待推 */
    private suspend fun rebuildLibIndexLocked(preferredOrder: List<String>? = null) {
        val live = store.alivePlaylists()
        val existing = store.kv(PlaylistCacheRepository.KEY_LIB_INDEX)
        val existingObj = existing?.valueJson
            ?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
            as? JsonObject
        val value = LibIndexCodec.rebuildValue(existingObj, live, clock(), preferredOrder)
        store.upsertKv(
            SyncedKvEntity(
                key = PlaylistCacheRepository.KEY_LIB_INDEX,
                valueJson = value.toString(),
                updatedAt = clock(),
                deleted = false,
                localDirty = true,
            ),
        )
    }

    private suspend fun checkedPull(block: suspend () -> SyncPullResponse): SyncPullResponse {
        val resp = block()
        if (resp.code != 200) throw ApiException(resp.code, "sync pull failed", 200)
        return resp
    }

    private suspend fun checkedPush(block: suspend () -> SyncPushResponse): SyncPushResponse {
        val resp = block()
        if (resp.code != 200) throw ApiException(resp.code, "sync push failed", 200)
        return resp
    }

    // ── 排程 ──

    private fun requestSync() {
        appScope.launch { syncSafely() }
    }

    private suspend fun syncSafely() {
        if (switchingLockCount.load() > 0 || readyDeployment.value == null) return
        syncMutex.withLock {
            if (switchingLockCount.load() > 0 || readyDeployment.value == null) return
            val currentJob = coroutineContext.job
            activeSyncJob.store(currentJob)
            try {
                try {
                    pullAllLocked()
                } catch (e: CancellationException) {
                    throw e        // 协作取消不吞——与 pushJob 同口径
                } catch (e: Throwable) {
                    schedulePullRetry()
                }
                // push 失败走同一退避链（requestPush 的防抖+重试 job），与 pull 对称
                try {
                    pushPendingLocked()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    requestPush()
                }
            } finally {
                activeSyncJob.compareAndSet(currentJob, null)
            }
        }
    }

    /** 推送防抖 1.5s 汇聚 + 失败指数退避 2s→60s（§12.3）；离线/后台超次熔断，待网络恢复或回前台再推 */
    internal fun requestPush() {
        // LAZY 起 + CAS 占位：并发 requestPush 只能一趟落地（check-then-set 原子化），
        // 未占到的 job 从未 start 直接 cancel——不产生双发 push
        val job = appScope.launch(start = CoroutineStart.LAZY) {
            try {
                delay(pushDebounceMs)
                var fails = 0
                while (true) {
                    if (!connectivity.isOnlineNow()) break
                    try {
                        val hasNewWork = syncMutex.withLock {
                            if (readyDeployment.value == null) return@withLock false
                            val attempted = pushPendingLocked()
                            // A successful request may reject a row. Leave it dirty without
                            // requeuing that same change; only newly sendable work needs a job.
                            sendableChanges().any { it !in attempted }.also {
                                pushJob.compareAndSet(coroutineContext.job, null)
                            }
                        }
                        if (hasNewWork) requestPush()
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        fails++
                        val maxRetries = if (isForeground.value) {
                            maxPushRetriesForeground
                        } else {
                            maxPushRetriesBackground
                        }
                        if (fails >= maxRetries || !connectivity.isOnlineNow()) break
                        delay(min(RETRY_MAX_MS, retryBaseMs shl min(fails - 1, 5)))
                    }
                }
            } finally {
                // Failure/cancellation must not hold the slot forever.
                pushJob.compareAndSet(coroutineContext.job, null)
            }
        }
        if (!pushJob.compareAndSet(null, job)) {
            job.cancel()
            return
        }
        job.start()
    }

    /** pull 失败的轻量补拉（仅前台且在线时有界重试；后台/离线直接停止，交由回前台或回网沿补拉） */
    private fun schedulePullRetry() {
        if (!isForeground.value) {
            deferredPullRetryOnForeground.store(true)
            return
        }
        if (!connectivity.isOnlineNow()) return
        val attempt = pullRetryFailures.addAndFetch(1)
        if (attempt > maxPullRetriesForeground) return
        val job = appScope.launch(start = CoroutineStart.LAZY) {
            try {
                delay(pullRetryMs)
            } finally {
                // 先自摘再跑（正常/取消路径同口径）：本趟 syncSafely 内 pull
                // 再失败时 schedulePullRetry 看到的还是自己 → 重试链断
                pullRetryJob.compareAndSet(coroutineContext.job, null)
            }
            if (isForeground.value && connectivity.isOnlineNow()) {
                syncSafely()
            }
        }
        if (!pullRetryJob.compareAndSet(null, job)) {
            job.cancel()
            return
        }
        job.start()
    }

    companion object {
        const val DEBOUNCE_MS = 1_500L
        const val RETRY_BASE_MS = 2_000L
        const val RETRY_MAX_MS = 60_000L
        const val PULL_RETRY_MS = 60_000L
        const val FOREGROUND_PULL_MS = 60_000L
        const val MAX_PUSH_RETRIES_FOREGROUND = 5
        const val MAX_PUSH_RETRIES_BACKGROUND = 2
        const val MAX_PULL_RETRIES_FOREGROUND = 3
        /** pull 分页循环总截止——PAGE_GUARD=100 页×60s socket 档的 ~100min 上界收紧到 5min */
        const val PULL_ALL_TIMEOUT_MS = 300_000L
        /** §12.4 持久墓碑表有界上限（与 Web PL_TOMB_CAP 同口径） */
        const val PL_TOMB_CAP = 512
        /** 服务端单条 value 硬顶 256KB（routes/sync.js MAX_VALUE_BYTES 同源） */
        const val MAX_VALUE_BYTES = 256 * 1024
        /** 服务端整批 MAX_CHANGES=500，留 50 余量切块（routes/sync.js 同源） */
        const val PUSH_BATCH_SIZE = 450
        private const val PAGE_GUARD = 100
    }
}
