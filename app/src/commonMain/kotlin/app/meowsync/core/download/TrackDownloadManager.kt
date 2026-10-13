package app.meowsync.core.download

import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.DownloadStates
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.Track
import app.meowsync.core.util.FILE_TRACK_ID_RE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okio.IOException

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
 * T4 平移 commonMain：宿主依赖全端口化（`DownloadTransport`/`DownloadNetworkPort`/
 * `DownloadServiceController`/`NetworkChangeSignal`/`DownloadWakeLock`/`DownloadLogger`），
 * android 实现侧驻 `DownloadAdapters.kt`（同包）。
 *
 * `internal` 全参数构造供 JVM 单测注入 dispatcher/时钟/fake 口；生产装配走
 * `di/DownloadModule` @Provides（workerDispatcher=Dispatchers.IO、
 * clock=System::currentTimeMillis、logger=LogDownloadLogger）。
 */
class TrackDownloadManager internal constructor(
    private val dao: DownloadDao,
    private val transport: DownloadTransport,
    private val planResolver: DownloadPlanResolver,
    private val layout: DownloadLayout,
    private val settings: SettingsRepository,
    private val connectivity: DownloadNetworkPort,
    private val serviceController: DownloadServiceController,
    private val networkSignal: NetworkChangeSignal,
    private val scope: CoroutineScope,
    private val workerDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val wakeLock: DownloadWakeLock = DownloadWakeLock.NOOP,
    private val logger: DownloadLogger = DownloadLogger.NOOP,
) : LocalFileLocator {

    /** §11.2 下载管理 UI 数据源（DAO Flow 直通） */
    val downloads: Flow<List<DownloadEntity>> get() = dao.observeAll()

    /** 活跃 worker（含 dispatcher 排队中的） */
    private val activeJobs = PlatformConcurrentMap<String, Job>()

    /** enqueue 带入的 Track 凭据（进程内）；恢复场景缺失时仅 id 前缀解析 */
    private val trackRefs = PlatformConcurrentMap<String, Track>()

    /**
     * per-id 操作条纹锁：同 trackId 的 enqueue/pause/resume/cancel/自动回队
     * 互不插队（cancel 先于 enqueue 落库的乱序收口）；条纹数固定防无界增长。
     */
    private val opLocks = Array(OP_LOCK_STRIPES) { Mutex() }

    private fun opLock(trackId: String): Mutex =
        opLocks[(trackId.hashCode() and Int.MAX_VALUE) % OP_LOCK_STRIPES]

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lastPersistAt = PlatformConcurrentMap<String, Long>()
    private val lastPersistBytes = PlatformConcurrentMap<String, Long>()

    init {
        scope.launch { bootstrap() }
    }

    // ── 启动/恢复 ────────────────────────────────────────────────

    private suspend fun bootstrap() {
        // 各步独立兜底：单步异常只记日志，不拖垮整个调度器启动
        runCatching { layout.ensureDirs() }
            .onFailure { logWarn("ensureDirs 失败", it) }
        runCatching {
            // 遗留量先读后清（UPDATE 不返行数）——续传取证/排障的关键信号：
            // 杀进程残留 RUNNING 全部回 QUEUED 由 pump 摘头续跑
            val stale = dao.byState(listOf(DownloadStates.RUNNING)).size
            dao.recoverStaleRunning(clock())        // §11.4 冷启动 RUNNING→QUEUED
            if (stale > 0) logInfo("冷启动恢复：$stale 行 RUNNING→QUEUED")
        }.onFailure { logWarn("recoverStaleRunning 失败", it) }
        runCatching { reapOrphanPartsGuarded() }
            .onSuccess { if (it > 0) logInfo("孤儿 .part 清理 $it 件") }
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

    /** §11.4 孤儿 .part 清理：仍被非终态行（QUEUED/RUNNING/PAUSED）引用的残件跳过；返回清理数 */
    private suspend fun reapOrphanPartsGuarded(): Int {
        val protected = dao.byState(
            listOf(DownloadStates.QUEUED, DownloadStates.RUNNING, DownloadStates.PAUSED),
        ).flatMap {
            listOf(
                layout.partFile(it.trackId).getName(),
                layout.coverPartFile(it.trackId).getName(),
                layout.lyricsPartFile(it.trackId).getName(),
                // iOS downloadTask resumeData 件（含 cover/lrc 同名件）——
                // 非终态行的续传凭据同位保护（android 无此件，仅名单扩位）
                layout.resumePartFile(it.trackId).getName(),
                layout.coverResumePartFile(it.trackId).getName(),
                layout.lyricsResumePartFile(it.trackId).getName(),
            )
        }.toSet()
        return layout.reapOrphanParts(clock(), protected)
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

    override suspend fun audioFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.filePath?.let(::existingArtifact)

    override suspend fun coverFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.coverPath?.let(::existingArtifact)

    override suspend fun lyricsFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.lyricsPath?.let(::existingArtifact)

    private fun existingArtifact(rel: String): PlatformFile? =
        layout.resolve(rel).takeIf { it.exists() }

    override suspend fun entry(trackId: String): DownloadEntity? = dao.byTrackId(trackId)

    override fun observeDownloads(): Flow<List<DownloadEntity>> = dao.observeAll()

    /**
     * §7.3 `markComplete`：当前无生产调用方（worker 收口走 `completeIfRunning`
     * 条件写并落 filePath）；仅保留接口契约实现——不回拨 QUEUED/RUNNING
     * 活跃行，亦无法补 filePath（勿用于真实下载完成登记）。
     */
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
            logInfo("下载开始 id=$trackId url=${redactUrlForLog(url)}")
            val part = layout.partFile(trackId)
            val result = transport.download(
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
            target.getParentFile()?.mkdirs()
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                throw IOException("rename failed: ${part.getName()} -> ${target.getName()}")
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
            logInfo("下载完成 id=$trackId bytes=${result.bytes} file=${layout.relative(target)}")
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
            val reason = errorReason(e, offline)
            val transitioned =
                dao.failIfActive(trackId, newState, reason, clock()) > 0
            if (transitioned) {
                // PAUSED(NETWORK) 与 FAILED 同记——断网暂停与真失败都该留痕
                logWarn("下载中断 id=$trackId → $newState error=$reason", e)
            }
            if (transitioned && newState == DownloadStates.FAILED) {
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
            transport.download(artifact.url, tmp)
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
                is RemoteArtifact.Url -> transport.download(artifact.url, tmp)
                is RemoteArtifact.Text -> {
                    tmp.getParentFile()?.mkdirs()
                    platformWriteText(tmp, artifact.content)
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

    private fun placePart(part: PlatformFile, target: PlatformFile): String? {
        target.getParentFile()?.mkdirs()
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
        // iOS downloadTask resumeData 件同清（android 无此件——缺件 delete no-op）；
        // 异步 resumeData 回调晚于本删的竞窗残件归 reapOrphanParts 超龄清扫兜底
        layout.resumePartFile(trackId).delete()
        layout.coverResumePartFile(trackId).delete()
        layout.lyricsResumePartFile(trackId).delete()
    }

    private fun errorReason(e: Throwable, offline: Boolean): String = when {
        e.isStorageFull() -> "INSUFFICIENT_STORAGE"
        offline -> ERR_NETWORK
        e is DownloadHttpException ->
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
        (message ?: this::class.simpleName ?: "Throwable").take(64)

    private fun logWarn(msg: String, e: Throwable?) = logger.warn(msg, e)

    private fun logInfo(msg: String) = logger.info(msg)

    companion object {
        const val MAX_PARALLEL = 2                      // §11.2 并发度 2
        const val PROGRESS_PERSIST_MS = 300L            // §11.3 落库节流
        const val PROGRESS_STEP_BYTES = 256L * 1024     // §11.3 ~256KB 粒度
        const val ERR_NETWORK = "NETWORK"
        private const val HTTP_UNAUTHORIZED = 401
        private const val OP_LOCK_STRIPES = 64          // per-id 条纹锁数
        private const val CANCEL_JOIN_TIMEOUT_MS = 3_000L   // cancel 收敛窗兜底
        private const val PUMP_RETRY_MS = 1_000L        // pump 异常退避
        private const val WATCH_RETRY_MS = 1_000L       // watcher 重订阅退避
    }
}
