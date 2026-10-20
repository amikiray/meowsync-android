package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.FILE_TRACK_ID_RE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okio.IOException

/** 存储不足终败标记（§11.4 error=INSUFFICIENT_STORAGE） */
private class InsufficientStorageException : IOException("insufficient storage")

/**
 * §11.2 单曲幂等入队结果（F2）——判定与写入在同一 per-id 条纹锁事务内
 * 完成并回传，调用方（单曲入口 VM）据枚举报提示文案；判读不再依赖
 * 入队前的旧状态快照（幽灵 COMPLETED 行不再被「已下载」早退挡住自愈）。
 */
enum class EnqueueResult {
    /** 无行 / FAILED / 幽灵 COMPLETED（行在件亡）→（重）排 QUEUED */
    ENQUEUED,

    /** COMPLETED 且音频工件仍在案——幂等（可附 playlistId 条件补登） */
    ALREADY_DOWNLOADED,

    /** QUEUED/RUNNING 活跃行幂等（可附 playlistId 条件补登） */
    ALREADY_QUEUED,

    /** PAUSED 行幂等（仍停暂停态，等用户 resume） */
    PAUSED,

    /** 入队路径异常（详情已落日志）——调用方报通用失败文案 */
    FAILED,
}

/**
 * FAILED 行重试可行性——`Throwable.isRetryableDownloadFailure`（F-03 类型位）
 * 在持久化 `error` 词表上的消费侧重判（DB schema/词表零改动：
 * `DownloadStateMachineTest` 对落库字面量 `"AUTH"`/`"HTTP_401"`/`"HTTP_503"`/
 * `"IO:disk gone"`/`"UNPLAYABLE:UNLOCK_FAILED"`/`"INSUFFICIENT_STORAGE"`/
 * `"NETWORK"` 的等值断言钉死词表，扩位即破；而词表与失败类型一一对应，
 * 按同口径重判即还原类型位）：
 * - `AUTH`/`UNPLAYABLE:*` → false（会话失效须重登 / 内容侧确定性不可播——
 *   重试必再败）
 * - `HTTP_n` → `n !in 400..499`（同 `DownloadHttpException.retryable` 的
 *   code 派生；非数字后缀 → true——未知码不藏重试口）
 * - `IO:<brief>` → true，截流类型位 IOException 桶的两款已知例外：
 *   `Content-Range start` 前缀 = `DownloadRangeMismatchException` 二次错位
 *   （「清档无 Range 重试一次」预算已在传输层烧掉）、brief 含
 *   "Canceled"/"cancelled" = 取消诱导表面化（`call.cancel()` 收尾回流形）。
 *   `SocketTimeout`/`InterruptedIOException` 本形与编程错误的 brief 同可重试
 *   IO 不可分（brief 仅留 64 字符消息头、类型信息不随词表持久化）——放行：
 *   真实超时重试常可成，残余误放行代价不高于原「统一重试」现状
 * - `INSUFFICIENT_STORAGE`/`NETWORK`/`ERR:*`/未知词 → true（清出空间即可
 *   重试；NETWORK 仅挂 PAUSED 行不经本判；未识别词保守放行——FAILED 行
 *   历史上全量带重试口）
 *
 * F-01 收敛：本谓词自 feature/downloads/DownloadsViewModel.kt 上提本文件，
 * 与词表产出侧 `errorReason` 共址——行级 `DownloadRowUi.retryable` 闸与
 * 批量 `retryFailed()` 过滤共用同一函数源（同一过滤结果机械保证）；
 * 词表增改只须同步本函数一处。
 */
internal fun downloadErrorRetryable(error: String?): Boolean = when {
    error.isNullOrBlank() -> true
    error == "AUTH" -> false
    error.startsWith("UNPLAYABLE:") -> false
    error.startsWith("HTTP_") ->
        error.removePrefix("HTTP_").toIntOrNull()?.let { it !in 400..499 } ?: true
    error.startsWith("IO:") -> ioBriefRetryable(error.removePrefix("IO:"))
    else -> true
}

/**
 * `IO:<brief>` 细节串的不可重试形截流——对应 `isRetryableDownloadFailure`
 * IOException 桶的例外枝（取消诱导消息词表 / RangeMismatch 二次错位——
 * "Content-Range start" 前缀与 `DownloadRangeMismatchException` 消息头
 * 字面耦合，格式改动须同步）。
 */
private fun ioBriefRetryable(brief: String): Boolean = when {
    brief.startsWith("Content-Range start") -> false
    brief.contains("Canceled", ignoreCase = true) -> false
    brief.contains("cancelled", ignoreCase = true) -> false
    else -> true
}

/**
 * §11 `TrackDownloadManager`：Room 状态机驱动的下载调度器 + `LocalFileLocator` 实现。
 *
 * - 调度：单 pump 协程常驻 `applicationScope`，`Channel(CONFLATED)` 唤醒；
 *   `activeJobs.size < 2` 为并发门（§11.2「并发度 2」），worker 跑 [workerDispatcher]。
 * - Wi-Fi only（§11.2）：`wifiOnly && !isUnmeteredNow` 时 QUEUED 原地等待；
 *   唤醒源 = `isOnline` 翻转 + `NetworkChangeSignal`（metered↔unmetered 同网
 *   切换不改 online 值，NetworkCallback.onCapabilitiesChanged 兜底）+ 队写操作。
 * - 状态机（§11.4）：QUEUED→RUNNING→COMPLETED；暂停/断网→PAUSED；
 *   失败→FAILED(error)；取消→删行+删文件（工件与 .part 同清，无 CANCELLED
 *   行态）。活迁移表钉在 `DownloadState.LIVE_TRANSITIONS`（10 条实测——
 *   含 D9 自愈/冷恢复等 SPEC 旧图未列边）。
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

    /**
     * §11.2 下载管理 UI 数据源（F4——单份共享上游）：`dao.observeAll()` 在
     * 本对象内 stateIn(Eagerly) 收敛一份订阅，各 VM `downloadStates`/
     * `DownloadedCoverIndex`/首页/下载页/平台 notifier 全部消费本流——
     * 下载期 ~300ms 一次的进度落库不再触发 N 份全表重查。
     */
    val downloads: StateFlow<List<DownloadEntity>> =
        dao.observeAll().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** 活跃 worker（含 dispatcher 排队中的） */
    private val activeJobs = PlatformConcurrentMap<String, Job>()

    /**
     * worker 槽位「put+0→1 判定+FGS/acquire」与「remove+末位判定+stop/release」
     * 的互斥锁（F1）——两段都是非挂起 check-then-act：若分置交错，旧 worker
     * 的 release/requestStop 会把新 worker 的非引用计数 wakelock 剥脱。
     */
    private val jobsLock = PlatformLock()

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
            val stale = dao.byState(listOf(DownloadState.RUNNING)).size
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

    /**
     * §11.4 孤儿 .part 清理：仍被非终态/可重试行引用的残件跳过；返回清理数。
     * 保护集 = QUEUED/RUNNING/PAUSED + FAILED（D7：FAILED 行 .part 是
     * retry 续传凭据——`enqueueInternal` 的 hasPart 逻辑明示续传语义，
     * 收割后重试会从 0 重下）。
     */
    private suspend fun reapOrphanPartsGuarded(): Int {
        val protected = dao.byState(
            listOf(
                DownloadState.QUEUED, DownloadState.RUNNING,
                DownloadState.PAUSED, DownloadState.FAILED,
            ),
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
            dao.byState(listOf(DownloadState.PAUSED))
                .filter { it.error == ERR_NETWORK }
                .forEach { row ->
                    opLock(row.trackId).withLock {
                        dao.byTrackId(row.trackId)
                            ?.takeIf { it.state == DownloadState.PAUSED && it.error == ERR_NETWORK }
                            ?.let {
                                dao.upsert(it.copy(
                                    state = DownloadState.QUEUED,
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
        val next = dao.byState(listOf(DownloadState.QUEUED))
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

    /**
     * 幂等入队（suspend——F2：判定与写入在同一 per-id 条纹锁事务内完成
     * 并回传结果）：RUNNING/QUEUED/PAUSED/COMPLETED（且工件仍在）已有行
     * 幂等返回对应枚举；FAILED/无行/COMPLETED 工件缺失（D9 自愈）
     * → QUEUED 返回 [EnqueueResult.ENQUEUED]。单曲入口据结果映射提示
     * 文案——幽灵行不再被入队前 notice 早退挡住自愈路径。
     */
    suspend fun enqueue(track: Track, playlistId: String?): EnqueueResult =
        try {
            enqueueInternal(track, playlistId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logWarn("enqueue(${track.id}) 失败", e)
            EnqueueResult.FAILED
        } finally {
            wake.trySend(Unit)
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

    private suspend fun enqueueInternal(track: Track, playlistId: String?): EnqueueResult =
        opLock(track.id).withLock {
            val existing = dao.byTrackId(track.id)
            // D9：COMPLETED 行音频工件已被外删（或 filePath 本就空）——
            // 幂等早退会留下「行在件亡」幽灵行；按重排队分支自愈，
            // filePath/coverPath/lyricsPath 随新行清零、progress/bytes 归零
            val completedArtifactGone =
                existing?.state == DownloadState.COMPLETED &&
                    existing.filePath?.let { layout.resolve(it).exists() } != true
            val keepable = when (existing?.state) {
                DownloadState.RUNNING, DownloadState.QUEUED,
                DownloadState.PAUSED,
                -> true
                DownloadState.COMPLETED -> !completedArtifactGone
                else -> false
            }
            if (existing != null && keepable) {
                // 幂等返回；playlistId 补登（S19：歌单批量下载先行入队的单曲
                // 也须登记，「已下载 x」徽标才不漏计）——
                // - PAUSED/COMPLETED 稳定态行：整行 REPLACE（worker 条件写
                //   不碰这些行，无竞）
                // - QUEUED/RUNNING 活跃行：条件 UPDATE 仅填空位——整行
                //   REPLACE 会与 markRunningIfQueued/completeIfRunning 竞写
                //   回拨状态；SQL 内不 bump updatedAt（QUEUED FIFO 序按
                //   updatedAt ASC 排，bump 会把已排队行挤到队尾）
                if (playlistId != null && existing.playlistId == null) {
                    when (existing.state) {
                        DownloadState.PAUSED, DownloadState.COMPLETED ->
                            dao.upsert(
                                existing.copy(playlistId = playlistId, updatedAt = clock()),
                            )
                        else ->
                            dao.backfillPlaylistIdIfActive(track.id, playlistId)
                    }
                }
                // F2：结果分级在判后同事务产出——调用方提示与引擎判定零窗
                return@withLock when (existing.state) {
                    DownloadState.COMPLETED -> EnqueueResult.ALREADY_DOWNLOADED
                    DownloadState.PAUSED -> EnqueueResult.PAUSED
                    else -> EnqueueResult.ALREADY_QUEUED
                }
            } else {
                // FAILED/无行/COMPLETED 工件缺失（D9）→ （重）排队；
                // .part 残件保留续传语义
                // N6：Track 凭据仅随重排队驻留——COMPLETED/在飞幂等早退
                // 不写（行不归本路径所有，凭据留着也是死重）
                trackRefs[track.id] = track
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
                        state = DownloadState.QUEUED,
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
                EnqueueResult.ENQUEUED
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
                    // D5：worker 的断网 PAUSED(NETWORK) 可能先于本 pause
                    // 落库（pauseIfActive 返回 0 的那条路径）——error=NETWORK
                    // 残留会让 onOnline 把用户明确要停的行当断网暂停复活；
                    // PAUSED 行 error 域只产 null/NETWORK，条件清零无损，
                    // 故无论 pauseIfActive 命中与否都补一刀
                    dao.clearNetworkErrorIfPaused(trackId)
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
                            it.state == DownloadState.PAUSED || it.state == DownloadState.FAILED
                        }
                        ?.let {
                            dao.upsert(it.copy(
                                state = DownloadState.QUEUED,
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

    /** 删行 + 删三件工件与 .part（§11.4 取消语义=物理删除，无 CANCELLED 行态） */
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

    /**
     * 全条纹锁：cancelAll/purge 期间任何 per-id op 不插队清表动作。
     * 获取环整段包在 try 内——`Mutex.lock()` 的挂起点可吃
     * `CancellationException`：若在第 k 把上被取消，前 k-1 把按 acquired
     * 计数逆序归还（旧实现获取环在 try 外，中断即永久持有——下次
     * `purgeForServerSwitch`/`cancelAll` 死在获取段=下载域死锁）。
     * `acquired` 计数而非 `isLocked` 判定——条纹锁与他协程共享，
     * `isLocked==true` 不代表持有权归本段。
     */
    private suspend fun <T> withAllOpsLocked(block: suspend () -> T): T {
        var acquired = 0
        try {
            while (acquired < opLocks.size) {
                opLocks[acquired].lock()
                acquired++
            }
            return block()
        } finally {
            for (i in acquired - 1 downTo 0) {
                opLocks[i].unlock()
            }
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
                    if (row.state != DownloadState.COMPLETED ||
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

    /**
     * 批量「重试失败」：FAILED → QUEUED 重排。
     * F-01：按 [downloadErrorRetryable] 词表同口径过滤——AUTH/UNPLAYABLE/4xx
     * 等确定性败行不复活（保持 FAILED 原态、不删不清，重排必再败=死入口）；
     * 与行级 Refresh 闸（`DownloadRowUi.retryable`）同一谓词源，批量/行级
     * 过滤结果一致。逃生口不截：行级 `resume` 与删除不动——用户修复根因
     * （重登/服务端恢复）后仍可经行操作重来。过滤判在 per-id 锁内重读行
     * 上做——byState 快照与判定时刻之间 error 列变化不吃旧值。
     */
    suspend fun retryFailed() {
        var queued = 0
        dao.byState(listOf(DownloadState.FAILED)).forEach { row ->
            opLock(row.trackId).withLock {
                dao.byTrackId(row.trackId)
                    ?.takeIf {
                        it.state == DownloadState.FAILED &&
                            downloadErrorRetryable(it.error)
                    }
                    ?.let {
                        dao.upsert(it.copy(
                            state = DownloadState.QUEUED,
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

    // F4：复用共享 StateFlow——契约面 Flow 不变，订阅方不再各拉一份 DAO 上游
    override fun observeDownloads(): Flow<List<DownloadEntity>> = downloads

    /**
     * §7.3 `markComplete`：当前无生产调用方（迁移归 `DownloadState`
     * .CONTRACT_ONLY_TRANSITIONS 契约保留面；worker 收口走 `completeIfRunning`
     * 条件写并落 filePath）；仅保留接口契约实现——不回拨 QUEUED/RUNNING
     * 活跃行，亦无法补 filePath（勿用于真实下载完成登记）。
     * N5 防御：filePath 为 null 的行（PAUSED/FAILED 等无工件态）拒绝回拨——
     * 置 COMPLETED 而无工件即成幽灵行（`audioFile` 永不命中、enqueue 靠
     * D9 文件存在校验才能自愈）。
     */
    override suspend fun markComplete(trackId: String) {
        opLock(trackId).withLock {
            dao.byTrackId(trackId)
                ?.takeIf {
                    it.state != DownloadState.QUEUED &&
                        it.state != DownloadState.RUNNING &&
                        it.filePath != null
                }
                ?.let {
                    dao.upsert(it.copy(
                        state = DownloadState.COMPLETED,
                        progress = 1f,
                        downloadedAt = clock(),
                        updatedAt = clock(),
                        // N-c：PAUSED("NETWORK")→COMPLETED 的 error 一并清零——
                        // 否则完成行 noteText 残留「NETWORK」侧记文案
                        error = null,
                    ))
                }
        }
    }

    // ── worker ─────────────────────────────────────────────────

    private fun startWorker(trackId: String) {
        // D2/D3 时序收口：LAZY 起跑——先落槽位登记与 completion 回调，
        // 再 start，消掉两个原破口：
        // - wasIdle 预采样 TOCTOU：put 前采样，在飞 worker 的 completion
        //   （清空表→release）可夹进采样与 put 之间 → 新 worker 无 FGS/
        //   wakelock 裸跑。判据改为 put 之后 `activeJobs.size == 1`：
        //   0→1 转换的拥有者必负责拉起 FGS/锁，且 acquire/release 在任意
        //   交错下保持配对（先 release 再 put → size==1 新 acquire；
        //   先 put 再 remove → 表非空不 release，覆盖无缝）。
        // - invokeOnCompletion 曾注册在 ensureForeground/acquire（不可信
        //   端口可抛）之后——抛异常则回调未挂、槽位泄漏、FGS 永不释放。
        //   现回调紧贴 launch 注册、ports 调用 runCatching 隔离。
        val job = scope.launch(workerDispatcher, start = CoroutineStart.LAZY) {
            runTask(trackId)
        }
        job.invokeOnCompletion {
            jobsLock.withLock {
                // 条件移除：同 id 新 job 已入位时不动（cancel 收敛窗超时后的
                // 复起场景）；另注：worker 全部 DB 写皆条件式，陈旧 worker 天然
                // 写不动新行——无需额外 epoch/attempt 标记
                activeJobs.remove(trackId, job)
                lastPersistAt.remove(trackId)
                lastPersistBytes.remove(trackId)
                if (activeJobs.isEmpty()) {
                    // 末位 worker 退出收尾——remove+判定+stop/release 整体在
                    // jobsLock 内（F1：判与做若可交错，sandwich 时序下本段会
                    // 把新 worker 的 FGS/非引用计数 wakelock 剥脱）；
                    // 不可信端口包 runCatching：抛异常不阻断槽位清理与 wake
                    runCatching { serviceController.requestStop() }
                        .onFailure { logWarn("requestStop 失败", it) }
                    runCatching { wakeLock.release() }
                        .onFailure { logWarn("wakeLock.release 失败", it) }
                }
            }
            wake.trySend(Unit)
        }
        jobsLock.withLock {
            activeJobs[trackId] = job
            if (activeJobs.size == 1) {
                // 活跃下载期持 PARTIAL_WAKE_LOCK——灭屏不暂停；
                // 末位 worker 退出时 release（上方 completion 分支）；
                // put+判定+拉起同锁内，与 completion 收尾段互斥（F1）
                runCatching { serviceController.ensureForeground() }
                    .onFailure { logWarn("ensureForeground 失败", it) }
                runCatching { wakeLock.acquire() }
                    .onFailure { logWarn("wakeLock.acquire 失败", it) }
            }
        }
        job.start()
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
                onStart = { total, remaining ->
                    // §11.4 存储门：enqueue 时 Content-Length 未知，响应头
                    // 到达后校验。D4：判「还需写入的字节」——206 续传时
                    // total 含盘上 prefix（资源全长），按全长判会把大文件
                    // 续传误毙 INSUFFICIENT_STORAGE 永远撞墙；remaining
                    // = Content-Length 余量。实现层未拆余量时桥回
                    // remaining=total（旧语义兜底）；DB totalBytes 落库
                    // 语义不变（仍记资源全长，供进度分母）
                    if (!layout.hasSpaceFor(remaining ?: row?.totalBytes)) {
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
                if (cur?.state == DownloadState.COMPLETED) {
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
            // 稳定态上补登。D6：条件 UPDATE（WHERE state='COMPLETED'）替代
            // 旧「读-改-写」upsert——读与写之间 delete 可插队复活整行，
            // 条件写命中即写、行不在则 0，无复活窗
            if (notes.isNotEmpty()) {
                dao.noteErrorIfCompleted(trackId, notes.joinToString(";"))
            }
            trackRefs.remove(trackId)       // 终态清凭据，防只增不减
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // pause()/cancel() 竞态：failIfActive 的 WHERE 只钉 RUNNING——
            // PAUSED/已删行写不动（返回 0），替代旧「读-改-写」复检路径
            val offline = !connectivity.isOnlineNow()
            val storage = e.isStorageFull()
            val newState = when {
                storage -> DownloadState.FAILED
                offline -> DownloadState.PAUSED       // §11.4 网络断开 → PAUSED
                else -> DownloadState.FAILED
            }
            val reason = errorReason(e, offline)
            val transitioned =
                dao.failIfActive(trackId, newState, reason, clock()) > 0
            if (transitioned) {
                // PAUSED(NETWORK) 与 FAILED 同记——断网暂停与真失败都该留痕
                logWarn("下载中断 id=$trackId → $newState error=$reason", e)
            }
            if (transitioned && newState == DownloadState.FAILED) {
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
        // 条件写：行已 PAUSED/删除 → 0，在飞进度帧不复活 RUNNING；
        // N-e：total<=0 记 0f——除零得 +Inf→coerce 假满或 0/0=NaN
        dao.updateProgressIfRunning(
            trackId,
            total?.takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) } ?: 0f,
            bytes,
            total,
            now,
        )
        lastPersistAt[trackId] = now
        lastPersistBytes[trackId] = bytes
    }

    /** §11.3 封面副工件：失败仅记备注（含 resolver 解析异常——N10，不升级整任务 FAILED） */
    private suspend fun fetchCover(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = try {
            planResolver.coverArtifact(track)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "cover:resolve:${e.brief()}"
            return null
        } ?: return null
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

    /** §11.3/§10.3 歌词副工件（主 LRC 原文或纯文本）；失败仅记备注（含 resolver 解析异常——N10） */
    private suspend fun fetchLyrics(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = try {
            planResolver.lyricsArtifact(trackId, track)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "lrc:resolve:${e.brief()}"
            return null
        } ?: return null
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

    /**
     * §11.4 失败归因 → `error` 列词表。落库字面量被 `DownloadStateMachineTest`
     * 等值断言钉死（"AUTH"/"HTTP_n"/"UNPLAYABLE:*"/"IO:*"/"INSUFFICIENT_STORAGE"/
     * "NETWORK"）——词表扩位即破测试，故 F-03 retryable 位不改列扩位：
     * 本词表与失败类型一一对应，即 `isRetryableDownloadFailure` 的持久化投影面，
     * 消费侧重判谓词 [downloadErrorRetryable] 同文件共址（F-01 上提收敛——
     * 行级 `DownloadRowUi.retryable` 闸与批量 `retryFailed()` 同一函数源）
     * ——词表增改须同步对侧映射。
     */
    private fun errorReason(e: Throwable, offline: Boolean): String = when {
        e.isStorageFull() -> "INSUFFICIENT_STORAGE"
        offline -> ERR_NETWORK
        e is DownloadHttpException ->
            // D8：SPEC §6.6——仅 401 + x-ms-auth: required 判会话失效；
            // 裸 401（登录密码错、provider 直链鉴权等）记 HTTP_401 不误归 AUTH
            if (e.code == HTTP_UNAUTHORIZED && e.authMarked) "AUTH" else "HTTP_${e.code}"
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
        internal const val OP_LOCK_STRIPES = 64         // per-id 条纹锁数（测试同源）
        private const val CANCEL_JOIN_TIMEOUT_MS = 3_000L   // cancel 收敛窗兜底
        private const val PUMP_RETRY_MS = 1_000L        // pump 异常退避
        private const val WATCH_RETRY_MS = 1_000L       // watcher 重订阅退避
    }
}
