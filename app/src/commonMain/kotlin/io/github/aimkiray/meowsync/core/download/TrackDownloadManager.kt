package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import io.github.aimkiray.meowsync.core.util.FILE_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okio.IOException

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

    /**
     * 锁内前置守卫未满足或批量入队被并发 `cancelAll` / 换服清域中止：
     * - `redownload(requireStates=)` 行缺席或已被并发转移到守卫集外；
     * - `enqueueAll` / `enqueueAllBatch` 世代变更（`bulkEnqueueEpoch`）后提前中止。
     */
    SKIPPED,

    /** 入队路径异常（详情已落日志）——调用方报通用失败文案 */
    FAILED,
}

/**
 * §11 `TrackDownloadManager`：Room 状态机驱动的下载调度器 + `LocalFileLocator` 实现。
 *
 * - 调度：单 pump 协程常驻 `applicationScope`，`Channel(CONFLATED)` 唤醒；
 *   `slots.size < 2` 为并发门（§11.2「并发度 2」），worker 跑 [workerDispatcher]。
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
 *
 * P2 协作者拆分（同包 internal，公开面/时序逐位不变）：失败词表与重试门
 * 归 `DownloadFailureVocab.kt` 顶层函数；per-id 条纹锁归 [DownloadOpLocks]；
 * worker 槽位/FGS/wakelock 簿记归 [DownloadWorkerSlots]；进度落库节流归
 * [DownloadProgressLedger]；孤儿工件清扫归 [DownloadArtifactSweeper]；
 * 副工件拉取归 [DownloadSidecarFetcher]；worker 执行编排归
 * [DownloadTaskRunner]。本类保留调度器本质：pump 生命周期、公开 op 的
 * 条纹锁事务与事件发射序、`trackRefs`/`wake` 事实源持有。
 */
@OptIn(ExperimentalAtomicApi::class)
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
    // Null until startup recovery succeeds (and while switching servers).
    private val readyCredentialGeneration: StateFlow<Long?>,
    private val wakeLock: DownloadWakeLock = DownloadWakeLock.NOOP,
    private val logger: DownloadLogger = DownloadLogger.NOOP,
    /**
     * F-01/R1：`downloads.trackJson` 的 Track 凭据序列化器——默认即 DI 登记的
     * 全局 `JsonUtil.json`（两端 `single<Json>` 同实例），调用点零改动；
     * 测试可注入异构实例。Track 全字段经同一序列化面 round-trip（与
     * QueueSnapshot 持久化整 Track 同口径）。
     */
    private val json: Json = JsonUtil.json,
    /**
     * local-file-shortcut 工件探测闸——runner 的 `/file` 404 自愈重 plan
     * 前调 `forget` 逐判决余温；默认 null 保测试装配旧口径（缺席时跳过
     * forget 仍重 plan）。
     */
    private val artifactProber: ServerArtifactProber? = null,
    /**
     * source-switch §3.2：手选绑定/解绑写事件流（`UnlockRepository.bindingEvents`
     * 窄口直传）——事件联动 COMPLETED/RUNNING 行 `redownload` 换源重下；
     * 默认 null 保测试装配旧口径（同 `artifactProber` 先例，缺席不挂 watcher）。
     */
    private val bindingEvents: SharedFlow<String>? = null,
    private val ioDispatcher: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
) : LocalFileLocator {

    /**
     * §11.2 下载管理 UI 数据源（F4——单份共享上游）：`dao.observeAll()` 在
     * 本对象内 stateIn(Eagerly) 收敛一份订阅，各 VM `downloadStates`/
     * `DownloadedCoverIndex`/首页/下载页/平台 notifier 全部消费本流——
     * 下载期 ~300ms 一次的进度落库不再触发 N 份全表重查。
     */
    private val _downloadsLoaded = MutableStateFlow(false)

    /** 标识 Room 是否已完成至少一次真实发射（StateFlow 供 Android FGS 挂起等待，避免空表同值 conflate 永不回调） */
    internal val downloadsLoaded: StateFlow<Boolean> = _downloadsLoaded.asStateFlow()

    val downloads: StateFlow<List<DownloadEntity>> =
        dao.observeAll()
            .onEach { _downloadsLoaded.value = true }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** 在途批量 enqueueAll 协程集——换服清理 / cancelAll 时主动取消防旧服残写 */
    private val enqueueAllJobs = PlatformConcurrentMap<Job, Boolean>()

    /** 在途 bindingEvents 换源重下协程集——换服清理时主动取消防销毁保留 COMPLETED 行 */
    private val bindingEventJobs = PlatformConcurrentMap<Job, Boolean>()

    /** 批量入队代际（cancelAll / purgeForServerSwitch 递增，中断在途 enqueueAll / enqueueAllBatch） */
    private val bulkEnqueueEpoch = AtomicLong(0L)

    /** 换服清扫代际（与 readyCredentialGeneration 共同围栏跨服滞留的 bindingEvents） */
    private val serverSwitchEpoch = AtomicLong(0L)

    /** pumpOnce 处于 wifiBlocked 等待态——watcher 据此精确唤醒，免受 Room StateFlow 滞后丢信号 */
    private val waitingForWifi = AtomicBoolean(false)

    internal val isWaitingForWifiForTest: Boolean get() = waitingForWifi.load()

    /** 同步缓存 wifiOnly / pendingServerSwitch，供 FGS 无阻塞判读 dispatchBlocked */
    private val wifiOnlyEnabled = AtomicBoolean(true)
    private val serverSwitchPending = AtomicBoolean(false)
    private val _dispatchBlocked = MutableStateFlow(false)
    internal val dispatchBlocked: StateFlow<Boolean> = _dispatchBlocked.asStateFlow()

    /** 可选换服清理前钩子（如取消在途 DownloadRefreshScanner） */
    internal var onServerSwitchPurge: (() -> Unit)? = null

    /**
     * enqueue 带入的 Track 凭据（进程内）；缺席时 worker 摘头先经
     * `downloads.trackJson` 回填（[hydrateTrackRef]），仍缺席才按
     * id 前缀解析兜底。
     */
    private val trackRefs = PlatformConcurrentMap<String, Track>()

    /**
     * CTO-1「源迁中」标记集（会话级，`PlatformConcurrentMap` 充 concurrent
     * set——`PrefetcherCore.inflight` 同型惯用）：`bindingEvents` collect
     * 体每事件 `putIfAbsent` 即时置位（R4-SF-1——置位在 collect 非处理
     * 协程内，前事件条纹锁等待不滞留后事件标记），各派工协程 finally
     * 全出路径清位；`StreamUrlResolver` 本地件短路经
     * `LocalFileLocator.isSourceTransitioning` 判负让位，封「绑定写→
     * notifyManualChange 重物化先于 TDM 删件落地」窗的旧源喂回。
     */
    private val sourceTransitioningLock = PlatformLock()
    private val sourceTransitioningCounts = HashMap<String, Int>()

    private fun beginSourceTransition(trackId: String) {
        sourceTransitioningLock.withLock {
            sourceTransitioningCounts[trackId] = (sourceTransitioningCounts[trackId] ?: 0) + 1
        }
    }

    private fun endSourceTransition(trackId: String) {
        sourceTransitioningLock.withLock {
            val next = (sourceTransitioningCounts[trackId] ?: 0) - 1
            if (next <= 0) sourceTransitioningCounts.remove(trackId)
            else sourceTransitioningCounts[trackId] = next
        }
    }

    /**
     * per-id 操作条纹锁簿记（语义与原内联同——见 `DownloadOpLocks`）：
     * 同 trackId 的 enqueue/pause/resume/cancel/自动回队 互不插队。
     */
    private val opLocks = DownloadOpLocks(OP_LOCK_STRIPES)

    /** worker 槽位簿记（activeJobs/jobsLock/FGS+wakelock 0↔1 仪式） */
    private val slots = DownloadWorkerSlots(serviceController, wakeLock, logger)

    // Admission and the purge snapshot must be mutually exclusive, even across suspending DAO reads.
    private val workerStartGate = Mutex()

    /** §11.3 进度落库节流簿记（lastPersistAt/lastPersistBytes 持有壳） */
    private val progress = DownloadProgressLedger(dao, clock)

    /** §11.4 孤儿 .part 收割 + 删行连带工件清扫 */
    private val sweeper = DownloadArtifactSweeper(dao, layout, clock)

    /** worker 任务执行编排（trackRefs 共持同一 map 实例——凭据单源） */
    private val taskRunner = DownloadTaskRunner(
        dao, transport, planResolver, layout, connectivity,
        trackRefs, progress, clock, logger, artifactProber,
    )

    private val wake = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch { bootstrap() }
    }

    // ── 启动/恢复 ────────────────────────────────────────────────

    private suspend fun bootstrap() {
        // 各步独立兜底：单步异常只记日志，不拖垮整个调度器启动；CancellationException 始终向上传播
        runCatching { withContext(ioDispatcher) { layout.ensureDirs() } }
            .onFailure { if (it is CancellationException) throw it; logWarn("ensureDirs 失败") }
        runCatching {
            val stale = dao.byState(listOf(DownloadState.RUNNING)).size
            dao.recoverStaleRunning(clock())        // §11.4 冷启动 RUNNING→QUEUED
            if (stale > 0) logInfo("冷启动恢复：$stale 行 RUNNING→QUEUED")
        }.onFailure { if (it is CancellationException) throw it; logWarn("recoverStaleRunning 失败") }
        runCatching { withContext(ioDispatcher) { sweeper.reapOrphanParts() } }
            .onSuccess { if (it > 0) logInfo("孤儿 .part 清理 $it 件") }
            .onFailure { if (it is CancellationException) throw it; logWarn("reapOrphanParts 失败") }
        runCatching { wifiOnlyEnabled.store(settings.wifiOnly.first()) }
            .onFailure { if (it is CancellationException) throw it }
        runCatching { serverSwitchPending.store(settings.pendingServerSwitch.first() != null) }
            .onFailure { if (it is CancellationException) throw it }
        refreshDispatchBlocked()
        watchContinuously("isOnline") {
            connectivity.isOnline.collect { online ->
                refreshDispatchBlocked()
                onOnline(online)
            }
        }
        // 网络能力变化（unmetered↔metered 等）→ 仅当 pump 真正停在 wifiBlocked 等待态时唤醒，
        // 既避免空下载队列下无意义唤醒，又消除 Room StateFlow 滞后丢唤醒竞态。
        watchContinuously("networkSignal") {
            networkSignal.changes.collect {
                refreshDispatchBlocked()
                if (waitingForWifi.load()) {
                    wake.trySend(Unit)
                }
            }
        }
        // wifiOnly 开关翻转：同步刷新缓存供 FGS 判读；关开关且 pump 正在等 Wi-Fi 时唤醒。
        watchContinuously("wifiOnly") {
            settings.wifiOnly.distinctUntilChanged().collect { enabled ->
                wifiOnlyEnabled.store(enabled)
                refreshDispatchBlocked()
                if (!enabled && waitingForWifi.load()) {
                    wake.trySend(Unit)
                }
            }
        }
        // This flow only wakes the pump; the actual admission check reads the marker under the gate.
        watchContinuously("pendingServerSwitch") {
            settings.pendingServerSwitch.distinctUntilChanged().collect { pending ->
                serverSwitchPending.store(pending != null)
                refreshDispatchBlocked()
                wake.trySend(Unit)
            }
        }
        watchContinuously("readyCredentialGeneration") {
            readyCredentialGeneration.collect { gen ->
                refreshDispatchBlocked()
                if (gen != null) wake.trySend(Unit)
            }
        }
        // source-switch §3.2/U4：手选绑定写事件 → 旧源工件联动重下。
        // Bound 与 Cleared 同发射（UnlockRepository 双写口）——解绑后
        // 绑定期产物同样该回归自动链，消费集合同一不分流。
        // extraBuffer=16 非 sticky：collector 在 watcher 序列内早挂上，
        // 事件与写同在会话内，无冷启丢失语义（§8-4）。
        bindingEvents?.let { events ->
            watchContinuously("bindingEvents") {
                // R4-SF-1：collect 体只「即时置位 + 派工」、本身不挂起——
                // 串行 collect 形态下 onBindingChanged 在飞（条纹锁等待/
                // join≤3s）会滞留后续事件，标记不置位（多 picker VM 并发
                // 写可达）；每事件独立 LAZY 协程登记进 bindingEventJobs，
                // 清位挂在 invokeOnCompletion 确保起跑前被换服取消也不漏计数。
                events.collect { trackId ->
                    val generation = readyCredentialGeneration.value ?: return@collect
                    val switchEpoch = serverSwitchEpoch.load()
                    beginSourceTransition(trackId)
                    val job = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            onBindingChanged(
                                trackId = trackId,
                                expectedGeneration = generation,
                                expectedSwitchEpoch = switchEpoch,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            logWarn("onBindingChanged($trackId) 失败")
                        }
                    }
                    bindingEventJobs[job] = true
                    job.invokeOnCompletion {
                        bindingEventJobs.remove(job)
                        endSourceTransition(trackId)
                    }
                    job.start()
                }
            }
        }
        pump()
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
                } catch (_: Throwable) {
                    logWarn("$tag watcher 异常，${WATCH_RETRY_MS}ms 后重订阅")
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
                    opLocks.mutex(row.trackId).withLock {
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
            } catch (_: Throwable) {
                // DAO/其他异常不拖死 pump——记日志退避重试，否则全队列卡 QUEUED
                logWarn("pump 迭代异常")
                delay(PUMP_RETRY_MS)
            }
        }
    }

    private suspend fun pumpOnce() {
        if (wifiBlocked()) {
            // 计量子网上 QUEUED 原地等待；先置位再复检 wifiBlocked 封住与 watcher 的 Dekker 竞窗，
            // 复检与 receive 共置 try/finally，防瞬时 DataStore IO 异常把 waitingForWifi 泄漏为 true
            waitingForWifi.store(true)
            try {
                if (wifiBlocked()) {
                    wake.receive()
                    return
                }
            } finally {
                waitingForWifi.store(false)
            }
        }
        val started = workerStartGate.withLock {
            val generation = readyCredentialGeneration.value ?: return@withLock false
            val pendingSwitch = settings.pendingServerSwitch.first() != null
            serverSwitchPending.store(pendingSwitch)
            refreshDispatchBlocked()
            if (slots.size >= MAX_PARALLEL || pendingSwitch) {
                return@withLock false
            }
            val next = dao.byState(listOf(DownloadState.QUEUED))
                .firstOrNull { !slots.contains(it.trackId) } ?: return@withLock false
            if (readyCredentialGeneration.value != generation) return@withLock false
            hydrateTrackRef(next)
            startWorker(next.trackId, generation)
            true
        }
        if (!started) wake.receive()
    }

    private suspend fun wifiBlocked(): Boolean {
        val wifiOnly = settings.wifiOnly.first()
        wifiOnlyEnabled.store(wifiOnly)
        return (wifiOnly && !connectivity.isUnmeteredNow()).also {
            refreshDispatchBlocked()
        }
    }

    internal fun isDispatchBlocked(): Boolean =
        computeDispatchBlocked().also { _dispatchBlocked.value = it }

    private fun refreshDispatchBlocked() {
        _dispatchBlocked.value = computeDispatchBlocked()
    }

    private fun computeDispatchBlocked(): Boolean =
        (wifiOnlyEnabled.load() && !connectivity.isUnmeteredNow()) ||
            readyCredentialGeneration.value == null ||
            serverSwitchPending.load()

    /**
     * F-01/R1 凭据持久化恢复面：`downloads.trackJson`（重排队写落库的整
     * Track 序列化快照）→ 进程内 [trackRefs] 缺席回填。
     *
     * 回填点钉在 pump 摘头→worker 起跑的唯一通道（`startWorker` 仅由
     * [pumpOnce] 调用）——覆盖两类凭据缺席形态：
     * - 冷启恢复：`recoverStaleRunning` 回队的 RUNNING 残留与跨进程留存的
     *   QUEUED/PAUSED→resume 行——重启即丢的 trackRefs 由此补回，恢复续跑
     *   `track!=null` 走完整解析（qq 腿闸/mmid/provider 回退链），与试听侧
     *   队列快照恢复完整 Track 同口径（R1-F-01 要求的全场景「下载音源==
     *   试听音源」）；
     * - FAILED 终态清凭据后的重试：`trackRefs.remove` 于 FAILED 收口，但
     *   行内 trackJson 保留——resume/retryFailed 回队后同一门补回（纯
     *   bootstrap 回填盖不住此形态，故选摘头懒回填而非启动批量回填）。
     *
     * 仅缺席回填（`putIfAbsent` 原子）：进程内 enqueue 时刻快照恒为最新值，
     * 不被同值旧解码顶替；坏载荷/`trackId` 错位行跳过 = id 前缀解析兜底
     * （与凭据本就缺席的旧行为逐位一致，无回退风险）。
     */
    private fun hydrateTrackRef(row: DownloadEntity) {
        // 在场凭据恒为最新值（enqueue 写点）——每行每进程至多摘头一次，
        // 仍先挡掉这一次无效解码；锁语义不变（putIfAbsent 原子兜底竞争）
        if (trackRefs.containsKey(row.trackId)) return
        row.trackJson
            ?.let { payload ->
                runCatching { json.decodeFromString(Track.serializer(), payload) }.getOrNull()
            }
            ?.takeIf { it.id == row.trackId }
            ?.let { trackRefs.putIfAbsent(row.trackId, it) }
    }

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
        } catch (_: Throwable) {
            logWarn("enqueue 失败")
            EnqueueResult.FAILED
        } finally {
            wake.trySend(Unit)
        }

    fun enqueueAll(tracks: List<Track>, playlistId: String?) {
        val epoch = bulkEnqueueEpoch.load()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                for (track in tracks) {
                    if (bulkEnqueueEpoch.load() != epoch) break
                    if (enqueueInternal(track, playlistId, expectedBulkEpoch = epoch) == EnqueueResult.SKIPPED) {
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                logWarn("enqueueAll(${tracks.size}) 中途失败")
            } finally {
                // 中途异常也要唤醒 pump——已落库的行不饿死
                wake.trySend(Unit)
            }
        }
        enqueueAllJobs[job] = true
        job.invokeOnCompletion { enqueueAllJobs.remove(job) }
        job.start()
    }

    /** 批量入队（suspend，返回每首实际入队结果——让歌单批量下载能触发 D9 幽灵行自愈） */
    suspend fun enqueueAllBatch(tracks: List<Track>, playlistId: String?): List<EnqueueResult> {
        val epoch = bulkEnqueueEpoch.load()
        val results = ArrayList<EnqueueResult>(tracks.size)
        return try {
            for (track in tracks) {
                if (bulkEnqueueEpoch.load() != epoch) {
                    results.add(EnqueueResult.SKIPPED)
                    break
                }
                val result = enqueueInternal(track, playlistId, expectedBulkEpoch = epoch)
                results.add(result)
                if (result == EnqueueResult.SKIPPED) break
            }
            results
        } finally {
            wake.trySend(Unit)
        }
    }

    private suspend fun enqueueInternal(
        track: Track,
        playlistId: String?,
        expectedBulkEpoch: Long? = null,
    ): EnqueueResult =
        opLocks.mutex(track.id).withLock {
            if (expectedBulkEpoch != null && bulkEnqueueEpoch.load() != expectedBulkEpoch) {
                return@withLock EnqueueResult.SKIPPED
            }
            if (settings.pendingServerSwitch.first() != null) {
                return@withLock EnqueueResult.FAILED
            }
            val existing = dao.byTrackId(track.id)
            // D9：COMPLETED 行音频工件已被外删（或 filePath 本就空）——
            // 幂等早退会留下「行在件亡」幽灵行；按重排队分支自愈，
            // filePath/coverPath/lyricsPath 随新行清零、progress/bytes 归零
            val completedArtifactGone =
                existing?.state == DownloadState.COMPLETED &&
                    existing.filePath?.let { rel ->
                        withContext(ioDispatcher) { layout.resolve(rel)?.exists() }
                    } != true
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
                // FAILED/无行/COMPLETED 工件缺失（D9）→ （重）排队
                queueFreshLocked(track, playlistId, existing)
            }
        }

    /**
     * 锁内重排队段（须已在 `opLocks.mutex(track.id)` 内调用）——
     * `enqueueInternal` else 支与 `redownload` 共用：Track 凭据重写 +
     * .part 残件续传判定 + 全新 QUEUED 行 upsert。
     * N6：Track 凭据仅随重排队驻留——COMPLETED/在飞幂等早退不写
     * （行不归本路径所有，凭据留着也是死重）。
     * [existing]：本锁内读到的前行（`redownload` 传被删行——
     * playlistId/totalBytes/.part 进度承旧）。
     */
    private suspend fun queueFreshLocked(
        track: Track,
        playlistId: String?,
        existing: DownloadEntity?,
    ): EnqueueResult {
        trackRefs[track.id] = track
        val hasPart = withContext(ioDispatcher) {
            runCatching { layout.partFile(track.id).exists() }.getOrDefault(false)
        }
        dao.upsert(
            DownloadEntity(
                trackId = track.id,
                playlistId = playlistId ?: existing?.playlistId,
                title = track.name,
                artist = track.artistsText.ifEmpty { existing?.artist.orEmpty() },
                // v3 曲长快照：与 title/artist 同款入队写点——冷启后
                // playDownloaded 桩补水 dt 用（DEF-02/05）
                durationMs = if (track.durationMs > 0L) track.durationMs else (existing?.durationMs ?: 0L),
                // v4 凭据快照（F-01/R1）：整 Track 序列化随重排队落库，
                // 与 trackRefs 写同事务——恢复续跑经 hydrateTrackRef
                // 回填；序列化失败不阻入队（null → id 前缀解析兜底）
                trackJson = runCatching {
                    json.encodeToString(Track.serializer(), track)
                }.getOrNull(),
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
        return EnqueueResult.ENQUEUED
    }

    fun pause(trackId: String) {
        scope.launch {
            try {
                opLocks.mutex(trackId).withLock {
                    // 条件 UPDATE：仅活跃行（QUEUED/RUNNING）→PAUSED；
                    // COMPLETED/FAILED/已删行不被动回拨
                    if (dao.pauseIfActive(trackId, clock()) > 0) {
                        slots.job(trackId)?.cancel()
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
            } catch (_: Throwable) {
                logWarn("pause 失败")
            }
        }
    }

    /** PAUSED/FAILED → QUEUED */
    fun resume(trackId: String) {
        scope.launch {
            val queued = try {
                opLocks.mutex(trackId).withLock {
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
            } catch (_: Throwable) {
                logWarn("resume 失败")
                false
            }
            if (queued) wake.trySend(Unit)
        }
    }

    /** 删行 + 删三件工件与 .part（§11.4 取消语义=物理删除，无 CANCELLED 行态） */
    fun cancel(trackId: String) {
        scope.launch {
            try {
                opLocks.mutex(trackId).withLock {
                    deleteLocked(trackId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                logWarn("cancel 失败")
            } finally {
                wake.trySend(Unit)
            }
        }
    }

    /**
     * 换源重下（歌单「检查音源更新」唯一正确路径）：同一 per-id 条纹锁事务内
     * 「删行删件 → 全新 QUEUED 行」——无窗期：不存在 `cancel()`（fire-and-forget）
     * 与 `enqueue()` 乱序下「enqueue 幂等早退后文件被删」的静默丢重下竞态，
     * 也不存在在飞 worker 尾段写复活已删行（join 先于删行，与 cancel 同口径）。
     * trackJson/凭据随新行重写；playlistId 缺省承被删行；.part 已删 →
     * progress/bytes 归零重下（totalBytes 承旧行作预期提示）。
     *
     * [requireStates] 在场时启用锁内前置态守卫：落锁后先复检 `dao.byTrackId`
     * 行存在且 `state ∈ requireStates`，不满足返回 [EnqueueResult.SKIPPED]
     * ——调用方的锁外现值复检（`downloads.downloads.value`）与本次落锁之间
     * 留有跨锁窗，并发删除方（removeDownloads/cancel/cancelAll/
     * purgeForServerSwitch）先赢锁删行后，守卫挡下「已删曲复活重排」。
     * 守卫取「可动集」语义而非单值相等（R4-SF-2）：`onBindingChanged`
     * 传 {COMPLETED,RUNNING}——快照 RUNNING 后锁等待期内 worker 正常
     * 收口翻 COMPLETED 属同集放行（单值相等会误判 SKIPPED，旧源工件
     * 永久喂回且 `isSourceTransitioning` 已清位无从补救）；删除方产物
     * （行缺席/QUEUED/PAUSED/FAILED）仍恒 SKIPPED。
     * 缺省 null 不设防——既有裸调契约「无行→纯入队」不变。
     */
    suspend fun redownload(
        track: Track,
        playlistId: String?,
        requireStates: Set<DownloadState>? = null,
    ): EnqueueResult = redownloadInternal(track, playlistId, requireStates)

    private suspend fun redownloadInternal(
        track: Track,
        playlistId: String?,
        requireStates: Set<DownloadState>?,
        expectedGeneration: Long? = null,
        expectedSwitchEpoch: Long? = null,
    ): EnqueueResult =
        try {
            opLocks.mutex(track.id).withLock {
                if (settings.pendingServerSwitch.first() != null) {
                    return@withLock EnqueueResult.FAILED
                }
                if (expectedSwitchEpoch != null && serverSwitchEpoch.load() != expectedSwitchEpoch) {
                    return@withLock EnqueueResult.SKIPPED
                }
                if (expectedGeneration != null && readyCredentialGeneration.value != expectedGeneration) {
                    return@withLock EnqueueResult.SKIPPED
                }
                // 行缺席（null）∉ 任何守卫集 → SKIPPED（已删曲不复活，与原契约同）
                val current = dao.byTrackId(track.id)?.state
                if (requireStates != null && (current == null || current !in requireStates)) {
                    return@withLock EnqueueResult.SKIPPED
                }
                val prior = deleteLocked(track.id)
                queueFreshLocked(track, playlistId, prior)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            logWarn("redownload 失败")
            EnqueueResult.FAILED
        } finally {
            wake.trySend(Unit)
        }

    /**
     * source-switch §3.2（B 裁决选项 c）：`bindingEvents` 消费点——手选
     * 绑定/解绑写成功 → 旧源工件即时作废、按新绑定语境重下。
     *
     * 只动 COMPLETED/RUNNING 行：QUEUED 行 plan 在 worker 摘头时懒解析
     * 天然吃新绑定；PAUSED/FAILED 行 `.part` 血缘（`lineageKey` 含 URL）
     * 在 resume 时自动失配清件重下——皆不动。行缺席（无下载过）同不动。
     *
     * Track 取得：`trackRefs` → `hydrateTrackRef(row)`（trackJson v4 快照）
     * 回填后重取 → 仍缺 → 桩 `Track(id, name=row.title)`（v4 前列可缺；
     * 数值 id 走 song_url、前缀 id 走内嵌凭据，plan 均可解）。
     *
     * `requireStates={COMPLETED,RUNNING}` 守跨锁窗（R4-SF-2 可动集语义）：
     * 快照至落锁之间并发删除方（removeDownloads/cancel/cancelAll/
     * purgeForServerSwitch）先赢锁删行、或行被移到集外 → SKIPPED 不复活；
     * 锁等待期内 worker 正常收口 RUNNING→COMPLETED 属同集放行——
     * 旧单值相等守卫会把该正常转移误判 SKIPPED，旧源工件永久喂回。
     * `playlistId=null` 承被删行。
     *
     * CTO-1 时序收口：`sourceTransitioning` 置位/清位在 collect 派工
     * 两端（R4-SF-1——collect 体不挂起即时置位，本函数收口后由派工
     * 协程 finally 清位）——`StreamUrlResolver` 本地件短路经
     * `LocalFileLocator.isSourceTransitioning` 判负让位；redownload
     * 收口（ENQUEUED/SKIPPED/FAILED）与行缺席等全出路径 finally 清位，
     * 标记绝无滞留（滞留只会让短路永久让位——净损不增益）。
     */
    private suspend fun onBindingChanged(
        trackId: String,
        expectedGeneration: Long,
        expectedSwitchEpoch: Long,
    ) {
        if (readyCredentialGeneration.value != expectedGeneration ||
            serverSwitchEpoch.load() != expectedSwitchEpoch
        ) return
        val row = dao.byTrackId(trackId) ?: return
        if (row.state != DownloadState.COMPLETED && row.state != DownloadState.RUNNING) return
        hydrateTrackRef(row)
        val track = trackRefs[trackId] ?: Track(id = trackId, name = row.title)
        redownloadInternal(
            track,
            playlistId = null /* 承前行 */,
            requireStates = setOf(DownloadState.COMPLETED, DownloadState.RUNNING),
            expectedGeneration = expectedGeneration,
            expectedSwitchEpoch = expectedSwitchEpoch,
        )
    }

    /**
     * 批量删除（歌单「删除已下载」）：逐 id 条纹锁内删行删件（与 cancel
     * 同口径——在飞 worker 先 cancel+join，.part/.resume 残件同清）。
     * 返回实际删除行数（调用方 notice 实报）；行缺席跳过（并发他删幂等）。
     * 挂起 API——调用方 await 后提示，Room 流同步驱动列表行消失。
     * 串行 join 上限：在飞 worker ≤ MAX_PARALLEL 个、各 ≤ CANCEL_JOIN_TIMEOUT_MS。
     */
    suspend fun removeDownloads(trackIds: Collection<String>): Int {
        var deleted = 0
        try {
            trackIds.forEach { id ->
                opLocks.mutex(id).withLock {
                    if (dao.byTrackId(id) != null) {   // 行在才计——并发他删幂等
                        deleteLocked(id)
                        deleted++
                    }
                }
            }
        } finally {
            wake.trySend(Unit)
        }
        return deleted
    }

    /**
     * 锁内删除段（须已在 `opLocks.mutex(trackId)` 内调用）——`cancel` 原
     * 删除体平移，cancel/redownload/removeDownloads 三路径共用：
     * 在飞 worker cancel+join → 删三件+.part/.resume → 删行 → 摘凭据；
     * 返回被删行（`redownload` 用它承 playlistId/totalBytes）。
     */
    private suspend fun deleteLocked(trackId: String): DownloadEntity? {
        val row = dao.byTrackId(trackId)
        // 先把 QUEUED/RUNNING 降级为 PAUSED，阻止 pumpOnce 在磁盘清扫期间摘起本曲
        //（不反向抢 workerStartGate，严守 workerStartGate -> opLocks 锁序防死锁）
        if (row != null && (row.state == DownloadState.QUEUED || row.state == DownloadState.RUNNING)) {
            dao.pauseIfActive(trackId, clock())
        }
        slots.job(trackId)?.let { job ->
            job.cancel()
            if (withTimeoutOrNull(CANCEL_JOIN_TIMEOUT_MS) { job.join() } == null) {
                throw IOException("download worker did not stop")
            }
        }
        // worker 停稳后重读最新行，防止在 pauseIfActive 之前刚完成的 worker 留下的新文件路径/totalBytes 丢失
        val latestRow = dao.byTrackId(trackId) ?: row
        // Sweep disk BEFORE deleting the DB row so an invalid/undeletable owned artifact
        // surfaces IOException while keeping the DB row retryable.
        withContext(ioDispatcher) { sweeper.deleteFor(trackId, latestRow) }
        // If pumpOnce raced a QUEUED row into a worker right before pauseIfActive committed,
        // stop it BEFORE deleting the DB row so timeout leaves DB consistent and retryable.
        val racedJob = slots.job(trackId)
        if (racedJob != null) {
            racedJob.cancel()
            if (withTimeoutOrNull(CANCEL_JOIN_TIMEOUT_MS) { racedJob.join() } == null) {
                throw IOException("raced download worker did not stop")
            }
            withContext(ioDispatcher) { sweeper.deleteFor(trackId, dao.byTrackId(trackId)) }
        }
        dao.deleteById(trackId)
        trackRefs.remove(trackId)
        return latestRow
    }

    fun cancelAll() {
        bulkEnqueueEpoch.incrementAndFetch()
        scope.launch {
            try {
                // 先取消在途批量 enqueueAll，避免释放锁后继续向队列灌入旧项
                enqueueAllJobs.keys.toList().forEach { it.cancel() }
                // 锁序与 withServerSwitchBarrier 一致（workerStartGate → opLocks），
                // 阻止 cancel 尾段唤醒的 pumpOnce 对 QUEUED 行续起新 worker
                workerStartGate.withLock {
                    opLocks.withAllLocked {
                        bulkEnqueueEpoch.incrementAndFetch()
                        enqueueAllJobs.keys.toList().forEach { it.cancel() }
                        val jobs = slots.snapshot()
                        jobs.forEach { it.cancel() }
                        if (withTimeoutOrNull(CANCEL_JOIN_TIMEOUT_MS) { jobs.forEach { it.join() } } == null) {
                            throw IOException("download workers did not stop for cancelAll")
                        }
                        val rows = dao.all()
                        rows.forEach { row ->
                            withContext(ioDispatcher) { sweeper.deleteFor(row.trackId, row) }
                            dao.deleteById(row.trackId)
                            trackRefs.remove(row.trackId)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                logWarn("cancelAll 失败")
            } finally {
                wake.trySend(Unit)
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
    suspend fun purgeForServerSwitch() = withServerSwitchBarrier { purge -> purge() }

    /** Close admission before publishing the marker, until the janitor completes or fails. */
    internal suspend fun withServerSwitchBarrier(migrate: suspend (purge: suspend () -> Unit) -> Unit) {
        try {
            workerStartGate.withLock { migrate(::purgeForServerSwitchLocked) }
        } finally {
            wake.trySend(Unit)
        }
    }

    private suspend fun purgeForServerSwitchLocked() = try {
        bulkEnqueueEpoch.incrementAndFetch()
        serverSwitchEpoch.incrementAndFetch()
        enqueueAllJobs.keys.toList().forEach { it.cancel() }
        bindingEventJobs.keys.toList().forEach { it.cancel() }
        runCatching { onServerSwitchPurge?.invoke() }
        opLocks.withAllLocked {
            bulkEnqueueEpoch.incrementAndFetch()
            serverSwitchEpoch.incrementAndFetch()
            enqueueAllJobs.keys.toList().forEach { it.cancel() }
            bindingEventJobs.keys.toList().forEach { it.cancel() }
            val jobs = slots.snapshot()
            jobs.forEach { it.cancel() }
            if (withTimeoutOrNull(CANCEL_JOIN_TIMEOUT_MS) { jobs.forEach { it.join() } } == null) {
                throw IOException("download workers did not stop before server switch")
            }
            dao.all().forEach { row ->
                if (row.state != DownloadState.COMPLETED ||
                    FILE_TRACK_ID_RE.matches(row.trackId)
                ) {
                    withContext(ioDispatcher) { sweeper.deleteFor(row.trackId, row) }
                    dao.deleteById(row.trackId)
                    trackRefs.remove(row.trackId)
                }
            }
            // 余下即 provider-id COMPLETED 行——批量置空 playlistId；
            // 计数落日志（换服迁移可观测：多少保留行被摘掉旧服歌单编码）
            val cleared = dao.clearCompletedPlaylistIds()
            logInfo("downloads playlistId cleared=$cleared")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logWarn("server-switch migrate step failed: downloads.purge")
        throw e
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
            opLocks.mutex(row.trackId).withLock {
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
        dao.completed(trackId)?.filePath?.let { existingArtifact(it) }

    override suspend fun coverFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.coverPath?.let { existingArtifact(it) }

    override suspend fun lyricsFile(trackId: String): PlatformFile? =
        dao.completed(trackId)?.lyricsPath?.let { existingArtifact(it) }

    private suspend fun existingArtifact(rel: String): PlatformFile? =
        withContext(ioDispatcher) { layout.resolve(rel)?.takeIf { it.exists() } }

    internal fun hasActiveWorkers(): Boolean = slots.size > 0

    override suspend fun entry(trackId: String): DownloadEntity? = dao.byTrackId(trackId)

    // F4：复用共享 StateFlow——契约面 Flow 不变，订阅方不再各拉一份 DAO 上游
    override fun observeDownloads(): Flow<List<DownloadEntity>> = downloads

    /**
     * CTO-1 源迁中查询面：`bindingEvents` 联动重下收敛期间为 true——
     * `StreamUrlResolver` 本地件短路判负让位（旧源工件不喂回「换了但
     * 没换」竞态窗）。会话级标记：进程死随会话消失，只挡瞬态窗不损
     * 正确性；缺席实现默认 false 见 `LocalFileLocator` 契约注。
     */
    override fun isSourceTransitioning(trackId: String): Boolean =
        sourceTransitioningLock.withLock { (sourceTransitioningCounts[trackId] ?: 0) > 0 }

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
        opLocks.mutex(trackId).withLock {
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

    private fun startWorker(trackId: String, generation: Long) {
        // D2/D3 时序收口：LAZY 起跑——先落槽位登记与 completion 回调，
        // 再 start，消掉两个原破口：
        // - wasIdle 预采样 TOCTOU：put 前采样，在飞 worker 的 completion
        //   （清空表→release）可夹进采样与 put 之间 → 新 worker 无 FGS/
        //   wakelock 裸跑。判据改为 put 之后 `slots.size == 1`：
        //   0→1 转换的拥有者必负责拉起 FGS/锁，且 acquire/release 在任意
        //   交错下保持配对（先 release 再 put → size==1 新 acquire；
        //   先 put 再 remove → 表非空不 release，覆盖无缝）。
        // - invokeOnCompletion 曾注册在 ensureForeground/acquire（不可信
        //   端口可抛）之后——抛异常则回调未挂、槽位泄漏、FGS 永不释放。
        //   现回调紧贴 launch 注册、ports 调用 runCatching 隔离
        //   （槽位簿记与 FGS/wakelock 仪式归 `DownloadWorkerSlots`）。
        val job = scope.launch(workerDispatcher, start = CoroutineStart.LAZY) {
            if (readyCredentialGeneration.value == generation) taskRunner.run(trackId)
        }
        job.invokeOnCompletion {
            slots.unregister(trackId, job) {
                progress.evict(trackId)
            }
            wake.trySend(Unit)
        }
        slots.register(trackId, job)
        job.start()
    }

    private fun logWarn(msg: String) = logger.warn(msg)

    private fun logInfo(msg: String) = logger.info(msg)

    companion object {
        const val MAX_PARALLEL = 2                      // §11.2 并发度 2
        const val PROGRESS_PERSIST_MS = 300L            // §11.3 落库节流
        const val PROGRESS_STEP_BYTES = 256L * 1024     // §11.3 ~256KB 粒度
        const val ERR_NETWORK = "NETWORK"
        internal const val OP_LOCK_STRIPES = 64         // per-id 条纹锁数（测试同源）
        private const val CANCEL_JOIN_TIMEOUT_MS = 3_000L   // cancel 收敛窗兜底
        private const val PUMP_RETRY_MS = 1_000L        // pump 异常退避
        private const val WATCH_RETRY_MS = 1_000L       // watcher 重订阅退避
    }
}
