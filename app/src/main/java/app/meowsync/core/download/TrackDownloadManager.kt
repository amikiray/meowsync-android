package app.meowsync.core.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.annotation.VisibleForTesting
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.DownloadStates
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.LyricResponse
import app.meowsync.core.model.QqLyricResponse
import app.meowsync.core.model.Track
import app.meowsync.core.model.isPlayable
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.network.absoluteUrl
import app.meowsync.core.util.BV_TRACK_ID_RE
import app.meowsync.core.util.FILE_TRACK_ID_RE
import app.meowsync.core.util.NETEASE_ID_RE
import app.meowsync.core.util.QQ_TRACK_ID_RE
import app.meowsync.core.util.YT_TRACK_ID_RE
import app.meowsync.core.util.proxiedCoverUrl
import app.meowsync.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** 存储不足终败标记（§11.4 error=INSUFFICIENT_STORAGE） */
private class InsufficientStorageException : IOException("insufficient storage")

/**
 * §11 `TrackDownloadManager`：Room 状态机驱动的下载调度器 + `LocalFileLocator` 实现。
 *
 * - 调度：单 pump 协程常驻 `applicationScope`，`Channel(CONFLATED)` 唤醒；
 *   `activeJobs.size < 2` 为并发门（§11.2「并发度 2」），worker 跑 [workerDispatcher]。
 * - Wi-Fi only（§11.2）：`wifiOnly && !isUnmeteredNow` 时 QUEUED 原地等待；
 *   唤醒源 = `isOnline` 翻转 + `NetworkChangeSignal`（metered↔unmetered 同网
 *   切换不改 online 值，NetworkCallback.onCapabilitiesChanged 兜底）+ 队写操作。
 * - 状态机（§11.4）：QUEUED→RUNNING→COMPLETED；暂停/断网→PAUSED；
 *   失败→FAILED(error)；取消→删行+删文件（工件与 .part 同清）。
 *   进程死亡残留 RUNNING 由冷启动 `recoverStaleRunning` 回 QUEUED。
 *   迁移一律走 DAO 条件 UPDATE（WHERE 钉死前置状态，返回影响行数）——
 *   在飞 worker 尾段不复活已被 pause/cancel 转移的行；公开 op 另加
 *   per-id 条纹锁互斥，杜绝「cancel 先于 enqueue 落库」式乱序。
 * - 原子落位：音频写 `.tmp/<id>.part` → 完成 rename 至 `<id>.<ext>`；
 *   封面/歌词副工件同路径形态，失败仅记 error 备注、不置 FAILED。
 * - 网络断开导致的失败按 PAUSED("NETWORK") 记账，在线恢复时自动回 QUEUED
 *   （§11.4 「PAUSED → QUEUED（resume/网络恢复）」）；用户手动 PAUSED 不自动复活。
 *
 * 双构造：`internal` 全参数构造供 JVM 单测注入 dispatcher/时钟；
 * `@Inject` 副构造为 Hilt 生产入口。
 */
@Singleton
class TrackDownloadManager internal constructor(
    private val dao: DownloadDao,
    private val downloader: OkHttpDownloader,
    private val planResolver: DownloadPlanResolver,
    private val layout: DownloadLayout,
    private val settings: SettingsRepository,
    private val connectivity: ConnectivityObserver,
    private val serviceController: DownloadServiceController,
    private val networkSignal: NetworkChangeSignal,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val workerDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val wakeLock: DownloadWakeLock = DownloadWakeLock.NOOP,
) : LocalFileLocator {

    @Inject
    constructor(
        dao: DownloadDao,
        downloader: OkHttpDownloader,
        planResolver: DownloadPlanResolver,
        layout: DownloadLayout,
        settings: SettingsRepository,
        connectivity: ConnectivityObserver,
        serviceController: DownloadServiceController,
        networkSignal: NetworkChangeSignal,
        wakeLock: DownloadWakeLock,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        dao, downloader, planResolver, layout, settings, connectivity,
        serviceController, networkSignal, scope,
        Dispatchers.IO,
        System::currentTimeMillis,
        wakeLock,
    )

    /** §11.2 下载管理 UI 数据源（DAO Flow 直通） */
    val downloads: Flow<List<DownloadEntity>> get() = dao.observeAll()

    /** 活跃 worker（含 dispatcher 排队中的） */
    private val activeJobs = ConcurrentHashMap<String, Job>()

    /** enqueue 带入的 Track 凭据（进程内）；恢复场景缺失时仅 id 前缀解析 */
    private val trackRefs = ConcurrentHashMap<String, Track>()

    /**
     * per-id 操作条纹锁：同 trackId 的 enqueue/pause/resume/cancel/自动回队
     * 互不插队（cancel 先于 enqueue 落库的乱序收口）；条纹数固定防无界增长。
     */
    private val opLocks = Array(OP_LOCK_STRIPES) { Mutex() }

    private fun opLock(trackId: String): Mutex =
        opLocks[(trackId.hashCode() and Int.MAX_VALUE) % OP_LOCK_STRIPES]

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lastPersistAt = ConcurrentHashMap<String, Long>()
    private val lastPersistBytes = ConcurrentHashMap<String, Long>()

    init {
        scope.launch { bootstrap() }
    }

    // ── 启动/恢复 ────────────────────────────────────────────────

    private suspend fun bootstrap() {
        // 各步独立兜底：单步异常只记日志，不拖垮整个调度器启动
        runCatching { layout.ensureDirs() }
            .onFailure { logWarn("ensureDirs 失败", it) }
        runCatching { dao.recoverStaleRunning(clock()) }        // §11.4 冷启动 RUNNING→QUEUED
            .onFailure { logWarn("recoverStaleRunning 失败", it) }
        runCatching { reapOrphanPartsGuarded() }
            .onFailure { logWarn("reapOrphanParts 失败", it) }
        watchContinuously("isOnline") { connectivity.isOnline.collect { onOnline(it) } }
        // 网络能力变化（unmetered↔metered 等）→ 唤醒 pump 重估 wifi 门；
        // isOnline 流只覆盖 online 翻转，同网计量性变化要靠这个信号
        watchContinuously("networkSignal") {
            networkSignal.changes.collect { wake.trySend(Unit) }
        }
        // wifiOnly 开关翻转：on+计量子网下 pump 睡在 wake.receive()，
        // 用户关开关只写 DataStore——必须有人发 wake，否则死等到下个网络事件
        watchContinuously("wifiOnly") {
            settings.wifiOnly.drop(1).collect { wake.trySend(Unit) }
        }
        pump()
    }

    /** §11.4 孤儿 .part 清理：仍被非终态行（QUEUED/RUNNING/PAUSED）引用的残件跳过 */
    private suspend fun reapOrphanPartsGuarded() {
        val protected = dao.byState(
            listOf(DownloadStates.QUEUED, DownloadStates.RUNNING, DownloadStates.PAUSED),
        ).flatMap {
            listOf(
                layout.partFile(it.trackId).name,
                layout.coverPartFile(it.trackId).name,
                layout.lyricsPartFile(it.trackId).name,
            )
        }.toSet()
        layout.reapOrphanParts(clock(), protected)
    }

    /** 常驻 watcher：Flow 异常记日志退避重订阅（单次 IO 抖动不永久失聪） */
    private fun watchContinuously(tag: String, block: suspend () -> Unit) {
        scope.launch {
            while (currentCoroutineContext().isActive) {
                try {
                    block()
                    break                   // Flow 正常完成即退出
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logWarn("$tag watcher 异常，${WATCH_RETRY_MS}ms 后重订阅", e)
                    delay(WATCH_RETRY_MS)
                }
            }
        }
    }

    private suspend fun onOnline(online: Boolean) {
        if (online) {
            // 网络恢复：仅「断网自动暂停」的回 QUEUED（用户手动暂停不动）；
            // per-id 锁 + 落库前复检——与并发 cancel 不互踩（复活已删行）
            dao.byState(listOf(DownloadStates.PAUSED))
                .filter { it.error == ERR_NETWORK }
                .forEach { row ->
                    opLock(row.trackId).withLock {
                        dao.byTrackId(row.trackId)
                            ?.takeIf { it.state == DownloadStates.PAUSED && it.error == ERR_NETWORK }
                            ?.let {
                                dao.upsert(it.copy(
                                    state = DownloadStates.QUEUED,
                                    error = null,
                                    updatedAt = clock(),
                                ))
                            }
                    }
                }
        }
        wake.trySend(Unit)
    }

    private suspend fun pump() {
        while (currentCoroutineContext().isActive) {
            try {
                pumpOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // DAO/其他异常不拖死 pump——记日志退避重试，否则全队列卡 QUEUED
                logWarn("pump 迭代异常", e)
                delay(PUMP_RETRY_MS)
            }
        }
    }

    private suspend fun pumpOnce() {
        if (wifiBlocked()) {
            // 计量子网上 QUEUED 原地等待；唤醒源：isOnline/networkSignal/
            // wifiOnly collect、enqueue/resume/cancel、worker 完成
            wake.receive()
            return
        }
        if (activeJobs.size >= MAX_PARALLEL) {
            wake.receive()          // 等 worker 完成信号
            return
        }
        val next = dao.byState(listOf(DownloadStates.QUEUED))
            .firstOrNull { !activeJobs.containsKey(it.trackId) }
        if (next == null) {
            wake.receive()          // 队列空——睡到下个事件
            return
        }
        startWorker(next.trackId)
    }

    private suspend fun wifiBlocked(): Boolean =
        settings.wifiOnly.first() && !connectivity.isUnmeteredNow()

    // ── 公开 API（§11.2 签名） ──────────────────────────────────

    /** 幂等入队：COMPLETED/RUNNING/QUEUED/PAUSED 已有行直接返回；FAILED/CANCELLED/无行 → QUEUED */
    fun enqueue(track: Track, playlistId: String?) {
        scope.launch {
            try {
                enqueueInternal(track, playlistId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logWarn("enqueue(${track.id}) 失败", e)
            } finally {
                wake.trySend(Unit)
            }
        }
    }

    fun enqueueAll(tracks: List<Track>, playlistId: String?) {
        scope.launch {
            try {
                tracks.forEach { enqueueInternal(it, playlistId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logWarn("enqueueAll(${tracks.size}) 中途失败", e)
            } finally {
                // 中途异常也要唤醒 pump——已落库的行不饿死
                wake.trySend(Unit)
            }
        }
    }

    private suspend fun enqueueInternal(track: Track, playlistId: String?) {
        opLock(track.id).withLock {
            trackRefs[track.id] = track
            val existing = dao.byTrackId(track.id)
            when (existing?.state) {
                DownloadStates.COMPLETED, DownloadStates.RUNNING,
                DownloadStates.QUEUED, DownloadStates.PAUSED,
                -> {
                    // 幂等返回；playlistId 补登仅落稳定态行（PAUSED/COMPLETED）——
                    // QUEUED/RUNNING 行归 worker 条件写所有，REPLACE 会与
                    // markRunningIfQueued/completeIfRunning 竞写回拨状态
                    if (playlistId != null && existing.playlistId == null &&
                        (existing.state == DownloadStates.PAUSED ||
                            existing.state == DownloadStates.COMPLETED)
                    ) {
                        dao.upsert(existing.copy(playlistId = playlistId, updatedAt = clock()))
                    }
                }
                else -> {
                    // FAILED/CANCELLED/无行 → （重）排队；.part 残件保留续传语义
                    val hasPart = layout.partFile(track.id).exists()
                    dao.upsert(
                        DownloadEntity(
                            trackId = track.id,
                            playlistId = playlistId ?: existing?.playlistId,
                            title = track.name,
                            artist = track.artistsText,
                            // v3 曲长快照：与 title/artist 同款入队写点——冷启后
                            // playDownloaded 桩补水 dt 用（DEF-02/05）
                            durationMs = track.durationMs,
                            state = DownloadStates.QUEUED,
                            progress = if (hasPart) existing?.progress ?: 0f else 0f,
                            filePath = null,
                            bytes = if (hasPart) existing?.bytes ?: 0L else 0L,
                            totalBytes = existing?.totalBytes,
                            coverPath = null,
                            lyricsPath = null,
                            downloadedAt = null,
                            error = null,
                            updatedAt = clock(),
                        ),
                    )
                }
            }
        }
    }

    fun pause(trackId: String) {
        scope.launch {
            try {
                opLock(trackId).withLock {
                    // 条件 UPDATE：仅活跃行（QUEUED/RUNNING）→PAUSED；
                    // COMPLETED/FAILED/已删行不被动回拨
                    if (dao.pauseIfActive(trackId, clock()) > 0) {
                        activeJobs[trackId]?.cancel()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logWarn("pause($trackId) 失败", e)
            }
        }
    }

    /** PAUSED/FAILED → QUEUED */
    fun resume(trackId: String) {
        scope.launch {
            val queued = try {
                opLock(trackId).withLock {
                    dao.byTrackId(trackId)
                        ?.takeIf {
                            it.state == DownloadStates.PAUSED || it.state == DownloadStates.FAILED
                        }
                        ?.let {
                            dao.upsert(it.copy(
                                state = DownloadStates.QUEUED,
                                error = null,
                                updatedAt = clock(),
                            ))
                            true
                        } ?: false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logWarn("resume($trackId) 失败", e)
                false
            }
            if (queued) wake.trySend(Unit)
        }
    }

    /** 删行 + 删三件工件与 .part（§11.4 CANCELLED 语义落为物理删除） */
    fun cancel(trackId: String) {
        scope.launch {
            try {
                opLock(trackId).withLock {
                    // 收敛窗：cancel 后先 join 等 worker 尾段（rename→sidecar→
                    // 条件写）落定再删——否则在飞 worker 可复活已删行/工件，
                    // cancel→立即 re-enqueue 双写 .part 损坏数据
                    activeJobs[trackId]?.let { job ->
                        job.cancel()
                        withTimeoutOrNull(CANCEL_JOIN_TIMEOUT_MS) { job.join() }
                    }
                    val row = dao.byTrackId(trackId)
                    dao.deleteById(trackId)
                    deleteArtifacts(trackId, row)
                    trackRefs.remove(trackId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logWarn("cancel($trackId) 失败", e)
            } finally {
                wake.trySend(Unit)
            }
        }
    }

    fun cancelAll() {
        scope.launch {
            try {
                withAllOpsLocked {
                    val jobs = activeJobs.values.toList()
                    jobs.forEach { it.cancel() }
                    withTimeoutOrNull(CANCEL_JOIN_TIMEOUT_MS) { jobs.forEach { it.join() } }
                    val rows = dao.all()
                    dao.clear()
                    rows.forEach { deleteArtifacts(it.trackId, it) }
                    trackRefs.clear()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logWarn("cancelAll 失败", e)
            } finally {
                wake.trySend(Unit)
            }
        }
    }

    /** 全条纹锁：cancelAll 期间任何 per-id op 不插队清表动作 */
    private suspend fun <T> withAllOpsLocked(block: suspend () -> T): T {
        opLocks.forEach { it.lock() }
        try {
            return block()
        } finally {
            opLocks.reversed().forEach { it.unlock() }
        }
    }

    /**
     * S2-3 换服迁移收口（`ServerSwitchJanitor.migrate` 调用；suspend——
     * 调用方等待全量收敛后才继续后续迁移步与导航）：
     * - 非终态行（QUEUED/RUNNING/PAUSED/FAILED 等一切非 COMPLETED 态）连工件删——
     *   防换址后对 B 服自动续跑
     * - `file_` 前缀行（**任意状态**）连工件删——`file_` id 属旧服本地库域，
     *   新服同 id 指不同内容，行与工件都不可留
     * - provider-id COMPLETED 行保留（内容寻址，离线可播）但 `playlistId`
     *   置空——srv_/lib_ 歌单编码属旧服域，错接新服歌单
     * 删行+删三件+.part 与 `cancel`/`cancelAll` 同口径；全条纹锁内先取消并
     * join 在飞 worker，尾段条件写不复活已删行。
     */
    suspend fun purgeForServerSwitch() {
        try {
            withAllOpsLocked {
                val jobs = activeJobs.values.toList()
                jobs.forEach { it.cancel() }
                withTimeoutOrNull(CANCEL_JOIN_TIMEOUT_MS) { jobs.forEach { it.join() } }
                dao.all().forEach { row ->
                    if (row.state != DownloadStates.COMPLETED ||
                        FILE_TRACK_ID_RE.matches(row.trackId)
                    ) {
                        dao.deleteById(row.trackId)
                        deleteArtifacts(row.trackId, row)
                        trackRefs.remove(row.trackId)
                    }
                }
                // 余下即 provider-id COMPLETED 行——批量置空 playlistId；
                // 计数落日志（换服迁移可观测：多少保留行被摘掉旧服歌单编码）
                val cleared = dao.clearCompletedPlaylistIds()
                logInfo("downloads playlistId cleared=$cleared")
            }
        } finally {
            wake.trySend(Unit)
        }
    }

    suspend fun retryFailed() {
        var queued = 0
        dao.byState(listOf(DownloadStates.FAILED)).forEach { row ->
            opLock(row.trackId).withLock {
                dao.byTrackId(row.trackId)
                    ?.takeIf { it.state == DownloadStates.FAILED }
                    ?.let {
                        dao.upsert(it.copy(
                            state = DownloadStates.QUEUED,
                            error = null,
                            updatedAt = clock(),
                        ))
                        queued++
                    }
            }
        }
        if (queued > 0) wake.trySend(Unit)
    }

    // ── LocalFileLocator（§7.3 命中口径：COMPLETED 行 + 文件存在） ──

    override suspend fun audioFile(trackId: String): File? =
        dao.completed(trackId)?.filePath?.let(::existingArtifact)

    override suspend fun coverFile(trackId: String): File? =
        dao.completed(trackId)?.coverPath?.let(::existingArtifact)

    override suspend fun lyricsFile(trackId: String): File? =
        dao.completed(trackId)?.lyricsPath?.let(::existingArtifact)

    private fun existingArtifact(rel: String): File? =
        layout.resolve(rel).takeIf { it.exists() }

    override suspend fun entry(trackId: String): DownloadEntity? = dao.byTrackId(trackId)

    override fun observeDownloads(): Flow<List<DownloadEntity>> = dao.observeAll()

    /**
     * §7.3 `markComplete`：当前无生产调用方（worker 收口走 `completeIfRunning`
     * 条件写并落 filePath）；仅保留接口契约实现——不回拨 QUEUED/RUNNING
     * 活跃行，亦无法补 filePath（勿用于真实下载完成登记）。
     */
    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    override suspend fun markComplete(trackId: String) {
        opLock(trackId).withLock {
            dao.byTrackId(trackId)
                ?.takeIf {
                    it.state != DownloadStates.QUEUED && it.state != DownloadStates.RUNNING
                }
                ?.let {
                    dao.upsert(it.copy(
                        state = DownloadStates.COMPLETED,
                        progress = 1f,
                        downloadedAt = clock(),
                        updatedAt = clock(),
                    ))
                }
        }
    }

    // ── worker ─────────────────────────────────────────────────

    private fun startWorker(trackId: String) {
        val job = scope.launch(workerDispatcher) { runTask(trackId) }
        val wasIdle = activeJobs.isEmpty()
        activeJobs[trackId] = job
        if (wasIdle) {
            serviceController.ensureForeground()
            // 活跃下载期持 PARTIAL_WAKE_LOCK——灭屏不暂停；
            // 末位 worker 退出时 release（下方 completion 分支）
            wakeLock.acquire()
        }
        job.invokeOnCompletion {
            // 条件移除：同 id 新 job 已入位时不动（cancel 收敛窗超时后的
            // 复起场景）；另注：worker 全部 DB 写皆条件式，陈旧 worker 天然
            // 写不动新行——无需额外 epoch/attempt 标记
            activeJobs.remove(trackId, job)
            lastPersistAt.remove(trackId)
            lastPersistBytes.remove(trackId)
            if (activeJobs.isEmpty()) {
                serviceController.requestStop()
                wakeLock.release()
            }
            wake.trySend(Unit)
        }
    }

    private suspend fun runTask(trackId: String) {
        // QUEUED→RUNNING 条件夺行：pump 摘头与 worker 起跑间的 pause/cancel
        // 已把行转走 → 0，直接退出（不读-改-写，绝无复活窗）
        if (dao.markRunningIfQueued(trackId, clock()) == 0) return
        val row = dao.byTrackId(trackId)
        try {
            val track = trackRefs[trackId]
            val url = planResolver.audioUrl(trackId, track)
            val part = layout.partFile(trackId)
            val result = downloader.download(
                url = url,
                partFile = part,
                onStart = { total ->
                    // §11.4 存储门：enqueue 时 Content-Length 未知，响应头到达后校验
                    if (!layout.hasSpaceFor(total ?: row?.totalBytes)) {
                        throw InsufficientStorageException()
                    }
                    // 条件写 totalBytes：pause 落库后在飞帧不复活 RUNNING
                    dao.byTrackId(trackId)?.let {
                        dao.updateProgressIfRunning(
                            trackId, it.progress, it.bytes, total, clock(),
                        )
                    }
                },
                onProgress = { bytes, total -> persistProgress(trackId, bytes, total) },
            )
            val ext = layout.audioExt(
                result.contentType,
                result.contentDisposition,
                result.url,
            )
            val target = layout.audioFile(trackId, ext)
            target.parentFile?.mkdirs()
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                throw IOException("rename failed: ${part.name} -> ${target.name}")
            }
            val notes = mutableListOf<String>()
            val coverPath = fetchCover(trackId, track, ext, notes)
            val lyricsPath = fetchLyrics(trackId, track, ext, notes)
            val completed = dao.completeIfRunning(
                trackId = trackId,
                filePath = layout.relative(target),
                coverPath = coverPath,
                lyricsPath = lyricsPath,
                bytes = result.bytes,
                totalBytes = result.totalBytes,
                now = clock(),
            )
            if (completed == 0) {
                // 收尾窗行被外部转移：
                // - PAUSED/QUEUED（pause→resume 连击）：音频回退 .part 保续传
                //   语义、已落位副工件清除防 DB 无引用孤儿
                // - COMPLETED（pause→resume 后另一路径已收口）：文件归属
                //   有效保留；仅命名脱钩的残件删除
                val cur = dao.byTrackId(trackId)
                if (cur?.state == DownloadStates.COMPLETED) {
                    if (cur.filePath != layout.relative(target)) {
                        runCatching { target.delete() }
                    }
                } else {
                    runCatching { if (!target.renameTo(part)) target.delete() }
                    listOfNotNull(coverPath, lyricsPath)
                        .forEach { runCatching { layout.resolve(it).delete() } }
                }
                return
            }
            // 副工件失败备注：completeIfRunning 不写 error 列——COMPLETED
            // 稳定态上补登（REPLACE 仅触稳定行，与 worker 写无竞）
            if (notes.isNotEmpty()) {
                dao.byTrackId(trackId)
                    ?.takeIf { it.state == DownloadStates.COMPLETED }
                    ?.let { dao.upsert(it.copy(error = notes.joinToString(";"))) }
            }
            trackRefs.remove(trackId)       // 终态清凭据，防只增不减
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // pause()/cancel() 竞态：failIfActive 仅覆盖活跃行——PAUSED/已删
            // 行写不动（返回 0），替代旧「读-改-写」复检路径
            val offline = !connectivity.isOnlineNow()
            val storage = e.isStorageFull()
            val newState = when {
                storage -> DownloadStates.FAILED
                offline -> DownloadStates.PAUSED       // §11.4 网络断开 → PAUSED
                else -> DownloadStates.FAILED
            }
            if (dao.failIfActive(trackId, newState, errorReason(e, offline), clock()) > 0 &&
                newState == DownloadStates.FAILED
            ) {
                trackRefs.remove(trackId)   // FAILED 终态清凭据
            }
        }
    }

    /** §11.3 每 ~256KB / 300ms 落库节流；完成帧（bytes==total）强制写 */
    private suspend fun persistProgress(trackId: String, bytes: Long, total: Long?) {
        val now = clock()
        val done = total != null && bytes >= total
        if (!done &&
            now - (lastPersistAt[trackId] ?: Long.MIN_VALUE) < PROGRESS_PERSIST_MS &&
            kotlin.math.abs(bytes - (lastPersistBytes[trackId] ?: Long.MIN_VALUE)) < PROGRESS_STEP_BYTES
        ) {
            return
        }
        // 条件写：行已 PAUSED/删除 → 0，在飞进度帧不复活 RUNNING
        dao.updateProgressIfRunning(
            trackId,
            total?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) } ?: 0f,
            bytes,
            total,
            now,
        )
        lastPersistAt[trackId] = now
        lastPersistBytes[trackId] = bytes
    }

    /** §11.3 封面副工件：失败仅记备注 */
    private suspend fun fetchCover(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = planResolver.coverArtifact(track) ?: return null
        if (artifact !is RemoteArtifact.Url) return null
        val tmp = layout.coverPartFile(trackId)
        return try {
            downloader.download(artifact.url, tmp)
            placePart(tmp, layout.coverFile(trackId, ext))
                ?: run { notes += "cover:rename"; null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "cover:${e.brief()}"
            null
        }
    }

    /** §11.3/§10.3 歌词副工件（主 LRC 原文或纯文本）；失败仅记备注 */
    private suspend fun fetchLyrics(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = planResolver.lyricsArtifact(trackId, track) ?: return null
        val tmp = layout.lyricsPartFile(trackId)
        return try {
            when (artifact) {
                is RemoteArtifact.Url -> downloader.download(artifact.url, tmp)
                is RemoteArtifact.Text -> {
                    tmp.parentFile?.mkdirs()
                    tmp.writeText(artifact.content)
                }
            }
            placePart(tmp, layout.lyricsFile(trackId, ext))
                ?: run { notes += "lrc:rename"; null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "lrc:${e.brief()}"
            null
        }
    }

    private fun placePart(part: File, target: File): String? {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        return if (part.renameTo(target)) layout.relative(target) else null
    }

    private fun deleteArtifacts(trackId: String, row: DownloadEntity?) {
        listOfNotNull(row?.filePath, row?.coverPath, row?.lyricsPath)
            .forEach { layout.resolve(it).delete() }
        // 兜底清扫：safeName 前缀匹配已落位工件——cover/lyrics 落位后行
        // 尚未写路径（worker 收尾窗）/历史孤儿一并覆盖
        layout.artifactFiles(trackId).forEach { it.delete() }
        layout.partFile(trackId).delete()
        layout.coverPartFile(trackId).delete()
        layout.lyricsPartFile(trackId).delete()
    }

    private fun errorReason(e: Throwable, offline: Boolean): String = when {
        e.isStorageFull() -> "INSUFFICIENT_STORAGE"
        offline -> ERR_NETWORK
        e is OkHttpDownloader.HttpFailure ->
            if (e.code == HTTP_UNAUTHORIZED) "AUTH" else "HTTP_${e.code}"
        e is DownloadUnplayableException -> "UNPLAYABLE:${e.reason}"
        else -> "IO:${e.brief()}"
    }

    /** ENOSPC 归因：因链任一 IOException 消息含 "ENOSPC"/"No space left" → 存储不足 */
    private fun Throwable.isStorageFull(): Boolean =
        generateSequence(this) { it.cause }.any {
            it is InsufficientStorageException ||
                (it is IOException && it.message?.let { m ->
                    m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)
                } == true)
        }

    private fun Throwable.brief(): String =
        (message ?: javaClass.simpleName).take(64)

    /** JVM 单测未 mock android.util.Log——runCatching 静默，prod 正常落 logcat */
    private fun logWarn(msg: String, e: Throwable?) {
        runCatching { Log.w(TAG, msg, e) }
    }

    /** 信息级日志同 logWarn 口径：JVM 单测 runCatching 静默 */
    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    companion object {
        const val MAX_PARALLEL = 2                      // §11.2 并发度 2
        const val PROGRESS_PERSIST_MS = 300L            // §11.3 落库节流
        const val PROGRESS_STEP_BYTES = 256L * 1024     // §11.3 ~256KB 粒度
        const val ERR_NETWORK = "NETWORK"
        private const val HTTP_UNAUTHORIZED = 401
        private const val TAG = "TrackDownloadManager"
        private const val OP_LOCK_STRIPES = 64          // per-id 条纹锁数
        private const val CANCEL_JOIN_TIMEOUT_MS = 3_000L   // cancel 收敛窗兜底
        private const val PUMP_RETRY_MS = 1_000L        // pump 异常退避
        private const val WATCH_RETRY_MS = 1_000L       // watcher 重订阅退避
    }
}

/**
 * 默认网络能力变化信号（metered↔unmetered 切换等 **不改变** `isOnline` 的事件）。
 * Wi-Fi only 门（§11.2）的唤醒源之一：prod 实现注册 ConnectivityManager
 * 默认网络回调；JVM 单测以 fake 手动发射。
 */
interface NetworkChangeSignal {
    /** onAvailable/onCapabilitiesChanged/onLost 任一触发发 Unit */
    val changes: Flow<Unit>
}

/** ConnectivityManager 默认网络回调包装（§11.2 wifi_only 调度用） */
class ConnectivityManagerChangeSignal @Inject constructor(
    @ApplicationContext context: Context,
) : NetworkChangeSignal {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override val changes: Flow<Unit> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(Unit)
            }
            override fun onLost(network: Network) { trySend(Unit) }
        }
        cm?.registerDefaultNetworkCallback(callback)
        awaitClose {
            if (cm != null) runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }.conflate()
}

/** §11.3 副工件远端来源：直链下载 / 文本内容 */
sealed interface RemoteArtifact {
    data class Url(val url: String) : RemoteArtifact
    data class Text(val content: String) : RemoteArtifact
}

/** 下载侧不可播终败（≈U3 `UnplayableException`，单元内自持避免跨域依赖） */
class DownloadUnplayableException(val reason: String, trackId: String) :
    IOException("unplayable($reason): $trackId")

/**
 * §11.3 流程 2「纯 URL 解析」口——等价 §8.6 `StreamUrlResolver` 去掉本地自检
 * 的部分。U3 resolver 并行开发中，本单元内置等价实现（`ApiDownloadPlanResolver`）；
 * 收敛时可由 U3 resolver 包一层替换本接口（仅 DI 绑定替换，无调用点改动）。
 */
interface DownloadPlanResolver {
    /** 音频终链（http/https；provider 302 端点直接给端点 URL，OkHttp 自动跟随） */
    suspend fun audioUrl(trackId: String, track: Track?): String

    /** 封面副工件（原图 / `file_` 的 kind=cover 端点）；无封面 → null */
    suspend fun coverArtifact(track: Track?): RemoteArtifact?

    /** 歌词副工件（§10.3 主 LRC 原文 / `file_` 的 kind=lyrics）；无词 → null */
    suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact?
}

/**
 * [DownloadPlanResolver] 生产实现：§8.6 各 provider 分支直调 `MeowSyncApi`/
 * `MusicRepository` + `ServerUrlStore`（纯 URL 路径，不含本地自检）。
 *
 * 取舍备注：
 * - Track 凭据内存化（manager `trackRefs`），进程恢复后缺失时仅凭 id 前缀解析——
 *   `bv_`/`yt_`/`qq_`/`file_` id 自带最小凭据；缺 `page`/`mmid` 用缺省值（§8.6 同口径）。
 * - 网易数字 id 走 `song_url` 单曲懒请求（服务端 30/min 限流，禁批量），
 *   `isPlayable` 判定链与 §4.5/§8.6 一致：试听/解锁失败 → 同曲 provider 回退 →
 *   降档 192000 重试一次 → 抛 `DownloadUnplayableException`。
 * - `file_` 歌词走 `kind=lyrics` 工件端点；`qq_` 走 `{base}/qq/lyric`（不在
 *   `MeowSyncApi` 面——U3 LyricsRepository 才声明它，下载侧裸 OkHttp 直调，
 *   响应仍复用 `QqLyricResponse` 模型）；网易系 `lyric → lyric_new → external` 级联；
 *   `bv_/yt_` 仅 external 链（track 缺失则跳过）。
 */
@Singleton
class ApiDownloadPlanResolver @Inject constructor(
    private val api: MeowSyncApi,
    private val music: MusicRepository,
    private val serverUrlStore: ServerUrlStore,
    private val settings: SettingsRepository,
    private val okHttp: OkHttpClient,
    private val json: Json,
) : DownloadPlanResolver {

    private fun base(): HttpUrl =
        serverUrlStore.currentHttpUrl()
            ?: throw DownloadUnplayableException("NO_SERVER_URL", "")

    override suspend fun audioUrl(trackId: String, track: Track?): String = when {
        FILE_TRACK_ID_RE.matches(trackId) -> base().newBuilder()
            .addPathSegments("downloads/songs")
            .addPathSegment(trackId)
            .addPathSegment("file")
            .addQueryParameter("playlistId", "local_uploads")
            .addQueryParameter("kind", "audio")
            .build().toString()

        BV_TRACK_ID_RE.matches(trackId) -> {
            val m = BV_TRACK_ID_RE.find(trackId)!!
            val bvid = track?.bilibili?.bvid ?: m.groupValues[1]
            val p = track?.bilibili?.page ?: m.groupValues[2].toIntOrNull() ?: 1
            base().newBuilder().addPathSegments("bilibili/stream")
                .addQueryParameter("bvid", bvid)
                .addQueryParameter("p", p.toString())
                .addQueryParameter("kind", "audio")
                .build().toString()
        }

        YT_TRACK_ID_RE.matches(trackId) -> {
            val vid = track?.youtube?.videoId
                ?: YT_TRACK_ID_RE.find(trackId)!!.groupValues[1]
            base().newBuilder().addPathSegments("youtube/stream")
                .addQueryParameter("v", vid)
                .addQueryParameter("kind", "audio")
                .build().toString()
        }

        QQ_TRACK_ID_RE.matches(trackId) -> qqStreamUrl(trackId, track)

        NETEASE_ID_RE.matches(trackId) -> resolveNetease(trackId, track)

        else -> throw DownloadUnplayableException("UNSUPPORTED_ID", trackId)
    }

    private suspend fun qqStreamUrl(trackId: String, track: Track?): String {
        val mid = track?.qq?.mid ?: QQ_TRACK_ID_RE.find(trackId)!!.groupValues[1]
        val builder = base().newBuilder().addPathSegments("qq/stream")
            .addQueryParameter("mid", mid)
        track?.qq?.mediaMid?.let { builder.addQueryParameter("mmid", it) }
        // §8.6 prefer=best 映射高音质档
        if (settings.audioQuality.first() == SettingsRepository.QUALITY_HIGH) {
            builder.addQueryParameter("prefer", "best")
        }
        return builder.build().toString()
    }

    private suspend fun resolveNetease(trackId: String, track: Track?): String {
        val br = settings.audioQuality.first()
        val item = music.songUrl(listOf(trackId), br).firstOrNull { it.id == trackId }
            ?: throw DownloadUnplayableException("NOT_FOUND", trackId)
        if (item.isPlayable()) return absolutize(item.url!!, trackId)
        // §8.6 回退：同曲其他 provider 凭据
        providerFallbackUrl(track)?.let { return it }
        // §8.6 回退：降档 192000 再试一次
        if (br != SettingsRepository.QUALITY_STANDARD) {
            val retry = music.songUrl(listOf(trackId), SettingsRepository.QUALITY_STANDARD)
                .firstOrNull { it.id == trackId }
            if (retry?.isPlayable() == true) return absolutize(retry.url!!, trackId)
        }
        throw DownloadUnplayableException(
            if (item.freeTrialInfo != null) "TRIAL_ONLY" else "UNLOCK_FAILED",
            trackId,
        )
    }

    private fun absolutize(url: String, trackId: String): String =
        serverUrlStore.absoluteUrl(url)
            ?: throw DownloadUnplayableException("BAD_URL", trackId)

    /** 同曲 provider 凭据回退链（§8.6 track.bilibili/youtube/qq → 对应 stream 端点） */
    private suspend fun providerFallbackUrl(track: Track?): String? = when {
        track?.bilibili?.bvid != null -> base().newBuilder()
            .addPathSegments("bilibili/stream")
            .addQueryParameter("bvid", track.bilibili.bvid)
            .addQueryParameter("p", (track.bilibili.page ?: 1).toString())
            .addQueryParameter("kind", "audio")
            .build().toString()

        track?.youtube?.videoId != null -> base().newBuilder()
            .addPathSegments("youtube/stream")
            .addQueryParameter("v", track.youtube.videoId)
            .addQueryParameter("kind", "audio")
            .build().toString()

        track?.qq?.mid != null -> qqStreamUrl(track.id, track)

        else -> null
    }

    override suspend fun coverArtifact(track: Track?): RemoteArtifact? {
        track ?: return null
        if (track.file != null || FILE_TRACK_ID_RE.matches(track.id)) {
            if (track.file?.hasCover != true) return null
            val base = serverUrlStore.currentHttpUrl() ?: return null
            return RemoteArtifact.Url(
                base.newBuilder()
                    .addPathSegments("downloads/songs")
                    .addPathSegment(track.id)
                    .addPathSegment("file")
                    .addQueryParameter("playlistId", "local_uploads")
                    .addQueryParameter("kind", "cover")
                    .apply {
                        track.file?.coverV?.let { addQueryParameter("v", it.toString()) }
                    }
                    .build().toString(),
            )
        }
        // 下载取原图（非 §8.7 缩略档）；http→https 混合内容规避同口径。
        // 远程封面经 img-proxy 代取——ytimg 等图床直连会裂图，与 coverUrl 默认
        // proxied 同口径/同白名单；白名单外 host 归 null=跳过封面侧车（有 base
        // 时不放设备直连源站），无 base 原样透传维持旧直连行为
        val raw = track.picUrl ?: track.albumOrNull?.picUrl ?: return null
        val direct = if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
        return proxiedCoverUrl(direct, serverUrlStore.currentHttpUrl())
            ?.let { RemoteArtifact.Url(it) }
    }

    override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? =
        when {
            FILE_TRACK_ID_RE.matches(trackId) -> {
                serverUrlStore.currentHttpUrl()?.let { base ->
                    RemoteArtifact.Url(
                        base.newBuilder()
                            .addPathSegments("downloads/songs")
                            .addPathSegment(trackId)
                            .addPathSegment("file")
                            .addQueryParameter("playlistId", "local_uploads")
                            .addQueryParameter("kind", "lyrics")
                            .build().toString(),
                    )
                }
            }

            QQ_TRACK_ID_RE.matches(trackId) -> qqLyrics(trackId, track)

            NETEASE_ID_RE.matches(trackId) -> neteaseLyrics(trackId, track)

            else -> externalLyrics(trackId, track)    // bv_/yt_ 等仅 external 链
        }

    /** `{base}/qq/lyric?mid=`——不在 MeowSyncApi 面（U3 词仓才声明），裸 OkHttp 直调 */
    private suspend fun qqLyrics(trackId: String, track: Track?): RemoteArtifact? {
        val mid = track?.qq?.mid
            ?: QQ_TRACK_ID_RE.find(trackId)?.groupValues?.get(1)
            ?: return null
        val url = base().newBuilder()
            .addPathSegments("qq/lyric")
            .addQueryParameter("mid", mid)
            .build()
        val text = withContext(Dispatchers.IO) {
            runCatching {
                okHttp.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                        ?.let { json.decodeFromString(QqLyricResponse.serializer(), it) }
                        ?.let { it.lyric?.ifBlank { null } ?: it.trans?.ifBlank { null } }
                }
            }.getOrNull()
        }
        return text?.let(RemoteArtifact::Text)
    }

    /** §10.3 级联：`/lyric` → `/lyric_new` → `/lyric/external`（主 LRC 原文） */
    private suspend fun neteaseLyrics(trackId: String, track: Track?): RemoteArtifact? {
        val primary = runCatching { music.lyric(trackId).lrc?.lyric }.getOrNull()
        if (!primary.isNullOrBlank()) return RemoteArtifact.Text(primary)
        val alt = runCatching {
            json.decodeFromJsonElement<LyricResponse>(
                music.call("lyric_new", mapOf("id" to trackId)),
            ).lrc?.lyric
        }.getOrNull()
        if (!alt.isNullOrBlank()) return RemoteArtifact.Text(alt)
        return externalLyrics(trackId, track)
    }

    /** `/lyric/external`：需要 track 元信息（title/artist/duration）；404/异常 → null */
    private suspend fun externalLyrics(trackId: String, track: Track?): RemoteArtifact? {
        track ?: return null
        if (track.name.isBlank()) return null
        val resp = runCatching {
            api.externalLyric(
                id = trackId,
                title = track.name,
                artist = track.artistsText,
                durationSec = track.durationMs / 1000,
            )
        }.getOrNull() ?: return null
        val text = resp.lrc?.takeIf { it.isNotBlank() }
            ?: resp.plain?.takeIf { it.isNotBlank() }
        return text?.let(RemoteArtifact::Text)
    }
}
