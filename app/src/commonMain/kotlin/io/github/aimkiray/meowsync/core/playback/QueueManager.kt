package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** §9.2 队列容量上限——超限抛 `QueueFullException`（UI toast「队列已满 5000」） */
class QueueFullException(message: String = "队列已满 ${QueueManager.MAX_QUEUE_SIZE}") : Exception(message)

/**
 * §9 队列系统（Finamp 语义移植）：`QueueManager` 是播放队列唯一事实源。
 *
 * - `items` 为**有效播放序**，与 ExoPlayer media item 列表一一对应（单一索引空间，
 *   `shuffleModeEnabled` 恒 false，乱序=整列重建，§9.2）。
 * - 可判逻辑全部委托 `QueueOps` 纯函数（§15 口径）；本类只做状态搬运、`QueuePlayer`
 *   调用与快照防抖持久化（后者由 `QueueSnapshotter` 承接）。
 * - 内部协作者（同包 `internal`，字段级委托、无第二事实源）：
 *   `QueueStateStore`（`_queueState` 持有壳——锁内直写/锁外 CAS 双通道）、
 *   `PlaybackProjection`（`_playback` 镜像投影）、`QueueSnapshotter`（`persistJob`
 *   防抖泵 + 快照编解码）、`QueueBookkeeping`（ID 水位/NextUp 窗口/loopMode 映射/
 *   意图判定等簿记面）。
 * - 线程约定：`QueuePlayer` 调用须在播放器应用线程（主线程）——公开 API 不切换
 *   dispatcher，调用方（service/UI/controller 链路）保证主线程进入；
 *   快照防抖写跑在注入的 ApplicationScope（只碰 state/dao，不碰 player）。
 * - loopMode 真源 = `SettingsRepository` 用户偏好（F1）：`store.state.loopMode`
 *   是其内存镜像——init `collect` 热同步（B2：外部写偏好即时生效）；
 *   `QueueSnapshot.loopMode` 退化为向后兼容载荷（仍写，恢复时被偏好覆盖）。
 *   `player.repeatMode` 是镜像的派生投影。
 */
@OptIn(ExperimentalAtomicApi::class)
class QueueManager(
    private val snapshotDao: QueueSnapshotDao,
    private val json: Json,
    private val registry: TrackRegistry,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    companion object {
        const val MAX_QUEUE_SIZE = 5000
        const val MAX_CONSECUTIVE_FAILURES = 3
        const val SNAPSHOT_DEBOUNCE_MS = 500L
        internal const val POSITION_SNAPSHOT_MS = 60_000L
    }

    private val mutex = Mutex()

    /**
     * 挂接中的平台播放器（internal 读口——`pollSampler`/测试钉测采样用）；
     * `private set`：attach/detach 是唯一写径（R2-04——裸写绕过 listener
     * 挂接/队列回放/detach 快照的生命周期编排）。
     */
    @Volatile
    internal var player: QueuePlayer? = null
        private set
    private var consecutiveFailures = 0
    private var lastReadyQueueId: Long? = null
    private var shouldBePlaying = false
    private var lastPositionMs = 0L
    private var activePositionPollMs = 0L

    /**
     * 队列结构变更单调世代——每次队列写操作在 mutex 内递增；`restoreSnapshot()` 在锁外
     * 读 DB 前捕获该值，锁内落库前校验未变，防并发 `clearAll()` / `ServerSwitchJanitor`
     * 后被在途快照复活旧队列。
     */
    private val queueMutationEpoch = AtomicLong(0L)

    /**
     * 音量/倍速标量镜像：detach 期间仍记账并在下次 attach 重放；持久化走
     * `SettingsRepository.playbackVolume` / `playbackSpeed`（不写队列快照）。
     */
    @Volatile
    private var playbackVolume: Float = PIXEL_PLAYBACK_VOLUME_DEFAULT
    @Volatile
    private var playbackSpeed: Float = SettingsRepository.DEFAULT_SPEED
    @Volatile
    private var volumeSetLocally = false
    @Volatile
    private var speedSetLocally = false

    /** 在途本地音量持久化计数——> 0 时屏蔽旧中间值回流，待全部写落定后再对账最新快照 */
    private val pendingVolumeWrites = MutableStateFlow(0)

    /** 在途本地倍速持久化计数——同 pendingVolumeWrites，避免快速切速回流旧中间值 */
    private val pendingSpeedWrites = MutableStateFlow(0)

    /** 本地标量写世代——DataStore `.first()` 挂起读期间若发生并发本地写，锁内作废陈旧读结果 */
    private val volumeWriteEpoch = AtomicLong(0L)
    private val speedWriteEpoch = AtomicLong(0L)

    internal fun beginVolumeWrite() {
        volumeWriteEpoch.incrementAndFetch()
        pendingVolumeWrites.update { it + 1 }
    }

    internal fun endVolumeWrite() {
        pendingVolumeWrites.update { (it - 1).coerceAtLeast(0) }
    }

    internal fun beginSpeedWrite() {
        speedWriteEpoch.incrementAndFetch()
        pendingSpeedWrites.update { it + 1 }
    }

    internal fun endSpeedWrite() {
        pendingSpeedWrites.update { (it - 1).coerceAtLeast(0) }
    }

    // ── 内部协作者（字段级委托——锁序/临界区与迁移前逐位一致）──

    /** `_queueState` 持有壳：锁内 `store.state` 直写、锁外 `store.update`/`mutate` CAS */
    private val store = QueueStateStore()

    /** `_playback` 持有壳：PlaybackUiState 投影发射器 */
    private val projection = PlaybackProjection()

    /** `queueId`/`seq` 水位簿记（分配点全在 mutex 内） */
    private val ids = QueueIdAllocator()

    private val snapshotter = QueueSnapshotter(snapshotDao, json, scope, SNAPSHOT_DEBOUNCE_MS)

    /**
     * P2：未挂接期（service 未起/已亡）播放命令的拉起钩——`player==null` 时
     * play/pause/playAt/skip 除 `shouldBePlaying` 记账外回调本钩，由
     * `PlaybackController` 侧注入（android=MediaController `buildAsync` 触发
     * service onCreate→attachPlayer；iOS=host 幂等 attach）。attach 后
     * [attachPlayer] 按 `shouldBePlaying` 回放——命令不真空丢弃。
     * 同步非挂起签名，调用线程约定与本类非挂起 API 同（主线程）；实现须幂等。
     */
    var playerActivator: (() -> Unit)? = null

    val queueState: StateFlow<QueueState> = store.flow

    val playback: StateFlow<PlaybackUiState> = projection.flow

    init {
        // F1/B2：loopMode 真源 = settings 偏好——`collect` 热同步进 state
        // 镜像（非单次 fill）：设置页等外部写口直改偏好即镜像即生效；
        // `setLoopMode` 自身写穿偏好的回声经 `s.loopMode != mode` 同值
        // 短路幂等吸收（写落定后回流发射恒把镜像收敛回意图值，
        // loopModeSeeded 哨兵由此退役）。
        // scope=ApplicationScope（Default 线程）——镜像更走 mutex 锁内提交
        //（mutex 内各算子是捕获式盲写，锁外 CAS 会被旧 s 覆盖丢更），
        // player.repeatMode 经 Main.immediate 落主线程重断言（Main 缺失的
        // 纯 JVM 宿主静默降级为 refreshPlayback 事件沿校准）。
        // distinctUntilChanged 双保险（repo 读口已同构）。
        scope.launch {
            runCatching {
                settings.loopMode.distinctUntilChanged().collect { raw ->
                    val mode = raw.toLoopModeOrDefault()
                    // 锁内提交——mutex 仍互斥 suspend 写序；写本体改走 `mutate`
                    // CAS 读-改-写：主线程回调（onItemTransition/onRepeatMode-
                    // Changed）是无锁 CAS 写者，捕获式盲写旧 s 会在锁内窗口回退
                    // 其已提交增量并撞 revision；CAS 遇竞争自动重读重算
                    //（与 onItemTransition/updateTrack 同构惯例）。
                    val changed = mutex.withLock {
                        store.mutate { s ->
                            if (s.loopMode == mode) {
                                null
                            } else {
                                s.copy(loopMode = mode, revision = s.revision + 1)
                            }
                        }
                    }
                    // 外部写（设置页）也即时生效到 player——等下一事件沿太晚，
                    // 队尾曲可能在断言前走完 ENDED。player 只在主线程读写；
                    // repeatMode 变化沿 onRepeatModeChanged → setLoopMode
                    // 同值早返，无环。Main 缺失的宿主（纯 JVM 测试）静默降级
                    // 为 refreshPlayback 事件沿校准。
                    if (changed) {
                        runCatching {
                            withContext(Dispatchers.Main.immediate) {
                                player?.repeatMode = repeatModeFor(store.state.loopMode)
                            }
                        }
                    }
                }
            }
        }
        // 冷启前预热并持续观察 playbackVolume / playbackSpeed（与 loopMode 同构），
        // 避免首次 attachPlayer() 先以默认 1.0f 音量 / 1.0x 倍速开播再被异步偏好覆盖。
        scope.launch { syncVolumePreferences(applyOnMain = true) }
        scope.launch { syncSpeedPreferences(applyOnMain = true) }
    }

    // ── 播放器挂接（由 MeowSyncPlaybackService 生命周期驱动）──

    private val playerListener = object : QueuePlayerListener {
        override fun onItemTransition(newIndex: Int) {
            // `store` 的跨线程写对只有一对：本回调（主线程）与 `updateTrack`
            //（hydrator 在 Dispatchers.Default 调用）——两侧皆 CAS 才双向不丢写
            //（盲写 read-modify-write 会把对方已提交的增量回退掉，revision 亦撞值）
            store.update { it.afterAdvanceTo(newIndex) }
            if (lastReadyQueueId != store.state.current?.queueId) lastReadyQueueId = null
            refreshPlayback()
            schedulePersist()
        }

        override fun onStateChanged() {
            val p = player ?: return
            // §8.8 连续失败计数：成功进入 READY（媒体实际加载完成）才归零
            val readyId = p.currentQueueId.takeIf { p.playbackState == QueuePlayer.STATE_READY }
            if (readyId == null) lastReadyQueueId = null
            if (readyId != null && readyId != lastReadyQueueId && readyId == store.state.current?.queueId) {
                lastReadyQueueId = readyId
                consecutiveFailures = 0
                store.update { s ->
                    val current = s.current ?: return@update s
                    if (current.queueId != readyId || current.failedReason == null) return@update s
                    val items = s.items.toMutableList()
                    items[s.currentIndex] = current.copy(failedReason = null)
                    s.copy(items = items, revision = s.revision + 1)
                }
            }
            // ENDED 检出即清播放意图——播完留 pWR=true 是平台事实而非意图，
            // 防 detach→attach 对播完队列回放陈旧意图。例外：失败派生 ENDED
            //（`QueuePlayer.endedIsFailure`——iOS `IosQueuePlayer` 由失败槽面
            // `slot.failed`/物化项 `status==Failed` 供值，与 ENDED 同派生源，
            // 无需先行登记的挂起位）不清——失败≠播完，`retryCurrent` 退避重试
            // 的意图门须放行。裁决本身走 `QueueOps.clearsPlayIntentOnEnded`
            // 单源——本类只持平台中立的「状态对账」，不嵌 iOS 专属语义。
            if (QueueOps.clearsPlayIntentOnEnded(p.playbackState, p.endedIsFailure)) {
                shouldBePlaying = false
                if (p.playWhenReady) p.pause()
            }
            refreshPlayback()
            schedulePersist()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
            // S-附属：外部控制（通知栏暂停/音频焦点丢失/蓝牙断开）经播放器改
            // pWR → 回写意图记账，消 shouldBePlaying 与播放器真实意图的漂移
            //（detach→attach 回放按 shouldBePlaying 裁定，漂移会被回放出旧态）。
            // 命令路径 play()/pause() 先落记账再触发本事件——回写同值，幂等无害。
            shouldBePlaying = playWhenReady
            refreshPlayback()
            schedulePersist()
        }

        /**
         * B3 回写链：通知循环钮/外部控制器直改 `player.repeatMode`（不经
         * `setLoopMode`）——此回调把变更回写进 loopMode 镜像 + 偏好写穿，
         * 让 queueState/UI/设置页与播放器保持一致。QM 自身命令路径
         *（setLoopMode/attach/refreshPlayback 重断言）触发的同值事件经
         * `s.loopMode == loopMode` 短路零成本吸收——不成环。
         * 不走 setLoopMode：本回调是播放器线程同步调用，suspend/mutex
         * 不可用；且 `player.repeatMode` 已由事件发起方落定，镜像同值守卫
         * 天然防回声。镜像异值时走既有事件沿（ui/playback 重算+防抖持久化）。
         */
        override fun onRepeatModeChanged(mode: Int) {
            val loopMode = loopModeFor(mode)
            val changed = store.mutate { s ->
                if (s.loopMode == loopMode) {
                    null
                } else {
                    s.copy(loopMode = loopMode, revision = s.revision + 1)
                }
            }
            if (!changed) return
            scope.launch { runCatching { settings.setLoopMode(loopMode.name) } }
            refreshPlayback()
            schedulePersist()
        }

        /**
         * 外部控制器直写 player-media volume 的回写链。命令路径在写播放器前已
         * 先更新 [playbackVolume]，同值事件在此短路吸收；异值才持久化——不调度
         * 队列快照（音量不是 queue snapshot 载荷），也不重断言播放器以保外部写。
         */
        override fun onVolumeChanged(volume: Float) {
            val clamped = clampPlaybackVolume(volume)
            if (playbackVolume == clamped) return
            beginVolumeWrite()
            volumeSetLocally = true
            playbackVolume = clamped
            scope.launch {
                try {
                    runCatching { settings.setPlaybackVolume(clamped) }
                } finally {
                    endVolumeWrite()
                }
            }
            refreshPlayback()
        }
    }

    /**
     * 注入播放器实体（service onCreate）。若队列在 detach/未挂接期间已被建立
     *（UI 先行 `playQueue`），挂接时把现有状态推给播放器并按原意续播/保持暂停。
     */
    fun attachPlayer(player: QueuePlayer) {
        this.player?.listener = null
        this.player = player
        lastReadyQueueId = null
        player.listener = playerListener
        player.repeatMode = repeatModeFor(store.state.loopMode)
        player.volume = playbackVolume
        if (player.speed != playbackSpeed) {
            player.setSpeed(playbackSpeed)
        }
        val s = store.state
        if (s.items.isNotEmpty() && s.currentIndex >= 0) {
            player.setQueue(s.items, s.currentIndex, lastPositionMs)
            if (shouldBePlaying) player.play() else player.pause()
        }
        refreshPlayback()
    }

    /** service onDestroy：解挂前采样一次位置（快照留住最后的 positionMs），再立即落盘 */
    fun detachPlayer() {
        val s = store.state
        lastPositionMs = snapshotPosition(s)
        activePositionPollMs = 0
        player?.listener = null
        player = null
        refreshPlayback()                    // 归零 playback 镜像（isPlaying/进度/倍速）
        snapshotter.schedule(s, lastPositionMs, immediate = true)
    }

    // ── 队列建立/替换 ──

    suspend fun playQueue(
        tracks: List<Track>,
        startIndex: Int = 0,
        source: QueueSource,
        order: PlaybackOrder = PlaybackOrder.LINEAR,
        startPositionMs: Long = 0,
        playWhenReady: Boolean = true,
    ) = mutex.withLock {
        // 同队同曲再点 = 重选当前——不重建队列、不重置播放位；暂停态续播（播放中纯 no-op）。
        // 守卫条件缺一不可：LINEAR（乱序重建是显式不同意图，不可吞）、同 source
        //（QueueSource data class 按 type+id+name 判等——同 id 曲在另一歌单被点仍走
        // 正常重建=切队意图）、startPositionMs==0（带显式续播位的调用按位起播不吃守卫）。
        // s.source 可空：为 null 时等式不命中，自然走正常路径。
        val s = store.state
        // (size-1) 夹 0 防空表 coerceIn 空域抛 IAE；tracks.isNotEmpty() 在下方条件中
        // 先行短路，保证 tracks[tappedIdx] 不越界
        val tappedIdx = startIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
        val currentItem = s.items.getOrNull(s.currentIndex)
        val stuckIdle = shouldBePlaying &&
            player?.playbackState == QueuePlayer.STATE_IDLE &&
            player?.isPlaying == false
        if (tracks.isNotEmpty() && order == PlaybackOrder.LINEAR &&
            s.order == PlaybackOrder.LINEAR &&
            startPositionMs == 0L &&
            tracks[tappedIdx].id == currentItem?.track?.id &&
            source == s.source &&
            currentItem.failedReason == null &&
            player?.playbackState != QueuePlayer.STATE_ENDED &&
            !stuckIdle
        ) {
            if (playWhenReady && !shouldBePlaying) {
                shouldBePlaying = true
                if (player == null) requestPlayer() else player?.playOrRestartEnded()
                refreshPlayback()
            }
            return@withLock
        }
        if (tracks.size > MAX_QUEUE_SIZE) throw QueueFullException()
        queueMutationEpoch.incrementAndFetch()
        val newItems = ids.mint(tracks, source)
        // startIndex 双侧夹取（§9.3 越界防御）——state 先行夹取保证与播放器侧一致
        val startIdx = if (newItems.isEmpty()) -1 else startIndex.coerceIn(0, newItems.size - 1)
        val (ordered, idx) = when {
            newItems.isEmpty() -> newItems to -1
            order == PlaybackOrder.SHUFFLED ->
                QueueOps.shuffledOrder(newItems, startIdx, nextUpIds = emptySet(), Random) to 0
            else -> newItems to startIdx
        }
        store.update { s ->
            s.copy(
                items = ordered,
                currentIndex = idx,
                nextUpIds = emptySet(),
                order = order,
                source = source,
                revision = s.revision + 1,
            )
        }
        registry.resetWith(ordered)
        consecutiveFailures = 0                        // 新队列清零连失败计数（§8.8）
        lastPositionMs = startPositionMs
        shouldBePlaying = playWhenReady && idx >= 0
        player?.let { p ->
            p.setQueue(ordered, idx, startPositionMs)
            if (shouldBePlaying) p.play() else p.pause()
        }
        // P2：未挂接期建队+播放意图——拉起 service，attachPlayer 时回放
        if (player == null && shouldBePlaying) requestPlayer()
        refreshPlayback()
        schedulePersist()
    }

    /** §9.3 保留 previous+current，清掉 nextUp+main，追加新曲目（乱序亦尾随播放序尾） */
    suspend fun replaceUpcoming(tracks: List<Track>, source: QueueSource) = mutex.withLock {
        ensureQueueCapacity(store.state, tracks.size, replacingUpcoming = true)
        queueMutationEpoch.incrementAndFetch()
        val added = ids.mint(tracks, source)
        var keepSize = 0
        var dropCount = 0
        var wasEmpty = false
        var finalItems: List<QueueItem> = emptyList()
        store.update { s ->
            val keep = s.items.take(s.currentIndex + 1)
            keepSize = keep.size
            dropCount = s.items.size - keep.size
            wasEmpty = s.currentIndex < 0 && added.isNotEmpty()
            finalItems = keep + added
            s.copy(
                items = finalItems,
                // 空队列（currentIndex=-1）追加：首项提升为 current（不自动播），防 items 非空
                // 而 current==null 的不可恢复态（与 insertAtLocked 空队列规则一致）
                currentIndex = if (wasEmpty) 0 else s.currentIndex,
                nextUpIds = emptySet(),
                source = source,
                revision = s.revision + 1,
            )
        }
        player?.let { p ->
            if (dropCount > 0) p.removeItems(keepSize, dropCount)
            if (added.isNotEmpty()) p.insertItems(keepSize, added)
        }
        registry.putAll(tracks)
        registry.retainOnly(finalItems.mapTo(HashSet()) { it.track.id })
        if (wasEmpty) refreshPlayback()
        schedulePersist()
    }

    suspend fun clearAll() = mutex.withLock {
        clearAllLocked()
    }

    // ── 追加/插入 ──

    suspend fun addNext(track: Track) = addNext(listOf(track))

    /** 插到 `currentIndex+1`（成为 NextUp 头部；乱序下同为播放序紧跟位） */
    suspend fun addNext(tracks: List<Track>) = mutex.withLock {
        if (tracks.isEmpty()) return@withLock
        ensureQueueCapacity(store.state, tracks.size)
        insertAtLocked(tracks, insertAt = nextInsertIndex(store.state.currentIndex), countsAsNextUp = true)
    }

    /** 插到 `currentIndex+1+|nextUpIds|`（NextUp 尾部——窗口末位紧随最后成员） */
    suspend fun appendToNextUp(tracks: List<Track>) = mutex.withLock {
        if (tracks.isEmpty()) return@withLock
        ensureQueueCapacity(store.state, tracks.size)
        val s = store.state
        insertAtLocked(tracks, insertAt = s.currentIndex + 1 + s.nextUpIds.size, countsAsNextUp = true)
    }

    /** 追加到末尾（Main queue 尾） */
    suspend fun addToQueue(tracks: List<Track>) = mutex.withLock {
        if (tracks.isEmpty()) return@withLock
        ensureQueueCapacity(store.state, tracks.size)
        insertAtLocked(tracks, insertAt = store.state.items.size, countsAsNextUp = false)
    }

    /**
     * 点歌 op（点曲即播、不替换队列）：同 `track.id` 在队——命中任何位
     *（含 current=从头重播）一律去重跳播既有条目、不产副本；未命中则插到
     * `currentIndex+1`（NextUp 头——与 `addNext` 同落点，`countsAsNextUp`
     * 窗头并入后跳播前进 delta=1 随即消费出集，窗口不变式保持）并立即跳播。
     *
     * 插入+跳播收进**单锁临界区**——VM 侧编排 `addNext`+`playAtQueueId`
     * 需两趟锁，中间窗口新条目可被并发 `removeQueueItem` 删空（跳播空放）
     * 或被并发 `addNext` 挤位；与 `playQueue`/`replaceUpcoming`「锁内组合
     * 私有算子」惯例同构。条目级 `QueueItem.source` 取传入值；队列级
     * `state.source` 不篡夺（插入不改写队列创建归属）。空队列首项经
     * `insertAtLocked` 提升为 current 后照常跳播（未挂接期记账+拉起闭环）。
     */
    suspend fun insertNextAndPlay(track: Track, source: QueueSource) = mutex.withLock {
        val s = store.state
        val existing = s.items.indexOfFirst { it.track.id == track.id }
        if (existing >= 0) {
            playAtLocked(existing, 0)
            return@withLock
        }
        ensureQueueCapacity(s, 1)
        insertAtLocked(
            listOf(track),
            insertAt = nextInsertIndex(s.currentIndex),
            countsAsNextUp = true,
            source = source,
        )
        playAtLocked(if (s.currentIndex < 0) 0 else s.currentIndex + 1, 0)
    }

    // ── 导航 ──

    suspend fun playAt(index: Int, positionMs: Long = 0) = mutex.withLock {
        require(index in store.state.items.indices) { "playAt out of bounds: $index" }
        playAtLocked(index, positionMs)
    }

    /**
     * 按 `queueId` 跳播——落点在锁内按实时 `items` 解析（UI 捕获的下标可能因
     * 自动连播/外部编辑在操作间隙漂移）。queueId 不在队列 → no-op（§9.3 QueueScreen 用）。
     */
    suspend fun playAtQueueId(queueId: Long) = mutex.withLock {
        val idx = store.state.items.indexOfFirst { it.queueId == queueId }
        if (idx >= 0) playAtLocked(idx, 0)
    }

    /** `playAt` 公共体（锁内）：未挂接期直接落定 state——意图不丢，`attachPlayer` 按此续播 */
    private fun playAtLocked(index: Int, positionMs: Long) {
        val s = store.state
        if (player == null) {
            // 同 index 不增 revision——`afterAdvanceTo` 返回原实例不发射，
            // 与 attached 路径 seekToIndex 同值无事件的口径对齐；
            // 意图记账（shouldBePlaying/requestPlayer）不受影响
            store.update { it.afterAdvanceTo(index) }
            lastPositionMs = positionMs
            shouldBePlaying = true
            requestPlayer()        // P2：点歌意图随拉起闭环
            refreshPlayback()
            schedulePersist()
            return
        }
        player?.seekToIndex(index, positionMs)
        shouldBePlaying = true
        player?.play()
        refreshPlayback()
        schedulePersist()
    }

    /** §9.3 不走 player.seekToNext（loop ONE 下原生 next 语义漂移） */
    suspend fun skipToNext() = skipByOffset(1)

    suspend fun skipToPrevious() = skipByOffset(-1)

    /**
     * §9.4 边界语义见 `QueueOps.skipTarget`。
     * B4 用户显式跳曲语义：**换项后恢复播放**（主流播放器口径——暂停态
     * next/prev 不空换）——公开入口统一 `resumePlayback=true`；内部收口
     *（`noteFailureAndSkip` 自动跳曲）走 `resumePlayback=false` 原语义，
     * 换项不动播放意图（pause 态不被内部路径反夺）。
     */
    suspend fun skipByOffset(offset: Int) = mutex.withLock {
        skipByOffsetLocked(offset, resumePlayback = true)
    }

    /**
     * 条内 seek。R5-02 手势-命令属主链：UI 手势携发起条目身份 [expectedQueueId]
     *（SeekBar/MiniPlayer/歌词行点击的键帧条目）——mutex 内首行校验，
     * 发起条目已非 `current` 即整条丢弃（切歌窗内的残拖/旧组合帧回调/
     * 在途命令不误动新条目位置）；不传（null，iOS 遥控/既有调用点）= 无约束
     * 原行为。校验在变异点锁内完成——「读 current → 落 seek」间无插缝。
     */
    suspend fun seekTo(positionMs: Long, expectedQueueId: Long? = null) = mutex.withLock {
        if (expectedQueueId != null && store.state.current?.queueId != expectedQueueId) {
            return@withLock
        }
        val targetMs = positionMs.coerceAtLeast(0L)
        player?.seekToPosition(targetMs)
        schedulePersist(targetMs)
        refreshPlayback()
    }

    /**
     * 换源绑定变更后的原位重物化/清物化：**items 内所有 `track.id == trackId`
     * 的下标逐个 `refreshItem`**——current 项走 player 层保位保态重物化支；
     * 非 current 项（含同曲双份入队的滞留副本）走 player 层清物化支
     *（F-01：iOS 槽缓存跨切歌滞留旧终链，清账后下次激活自然重解吃新绑——
     * web onUnlockManualChange 同口径）。trackId 不在队/未挂接一律 no-op。
     * 意图记账（shouldBePlaying）在物化序列间隙可能被事件沿改写——序列尾重断言。
     */
    suspend fun refreshCurrentStream(trackId: String) = mutex.withLock {
        val s = store.state
        val indices = s.items.mapIndexedNotNull { i, item ->
            if (item.track.id == trackId) i else null
        }
        if (indices.isEmpty()) return@withLock
        val p = player ?: return@withLock      // 未挂接——无物化产物可清，attach 回放自会走新链
        val onCurrent = s.currentIndex in indices
        val wantPlay = shouldBePlaying
        if (onCurrent) {
            lastPositionMs = p.positionMs      // 与 seekTo 记账惯例同——重物化前把实时位入簿
        }
        indices.forEach { i ->
            // F-04：平台层异常（非 looper 调用/released player/IllegalSeek）
            // 逐条吞——单槽异常不阻其余槽清账，意图重断言/refreshPlayback/
            // schedulePersist 尾步也不再被跳过
            runCatching { p.refreshItem(i) }
        }
        if (onCurrent) {
            shouldBePlaying = wantPlay         // pWR 边沿/ENDED 检出在间隙可能已改写——重断言意图
        }
        refreshPlayback()
        schedulePersist()
    }

    suspend fun setSpeed(speed: Float) = mutex.withLock {
        val clamped = clampPlaybackSpeed(speed)
        speedWriteEpoch.incrementAndFetch()
        speedSetLocally = true
        if (playbackSpeed == clamped && (player == null || player?.speed == clamped)) {
            return@withLock
        }
        playbackSpeed = clamped
        player?.setSpeed(clamped)
        refreshPlayback()
    }

    /**
     * 归一化 player-media volume 命令：mutex 串行（与 setSpeed 同口径）；detach
     * 期只更新标量镜像并在下次 attach 重放。音量不是队列快照载荷——本路径绝不
     * `schedulePersist()`，持久化由 `PlaybackControllerCore` 写 SettingsRepository。
     */
    suspend fun setVolume(volume: Float) = mutex.withLock {
        val clamped = clampPlaybackVolume(volume)
        volumeWriteEpoch.incrementAndFetch()
        volumeSetLocally = true
        if (playbackVolume == clamped && (player == null || player?.volume == clamped)) {
            return@withLock
        }
        playbackVolume = clamped
        player?.volume = playbackVolume
        refreshPlayback()
    }

    /**
     * 持续镜像 `settings.playbackVolume`（含未写键时随 chrome 派生的 1.0/0.5 默认值）
     * 到当前挂接播放器与 [playback] 投影，绝不反向持久化默认音量，也不置位
     * `volumeSetLocally`。期间若有本地写音量尚未落盘（[pendingVolumeWrites] > 0）或
     * 在读取间隙发生并发本地写（[volumeWriteEpoch] 变化），丢弃陈旧读并在收敛后
     * 对账最新快照。由 [init] 与单元测试共用同一核心同步路径。
     */
    suspend fun observeSettingsVolume(onError: (Throwable) -> Unit = {}) {
        syncVolumePreferences(applyOnMain = false, onError = onError)
    }

    private suspend fun syncVolumePreferences(
        applyOnMain: Boolean,
        onError: (Throwable) -> Unit = {},
    ) {
        var firstEmission = true
        combine(
            settings.playbackVolume.distinctUntilChanged(),
            pendingVolumeWrites,
        ) { _, pending -> pending }
            .conflate()
            .onEach { pending ->
                if (pending != 0) return@onEach
                val writeEpochBeforeRead = volumeWriteEpoch.load()
                val isInitial = firstEmission
                firstEmission = false
                try {
                    val pref = settings.playbackVolume.first()
                    val clamped = clampPlaybackVolume(pref)
                    val shouldApply = mutex.withLock {
                        if (pendingVolumeWrites.value != 0 ||
                            volumeWriteEpoch.load() != writeEpochBeforeRead
                        ) {
                            return@withLock false
                        }
                        if (isInitial && volumeSetLocally) return@withLock false
                        val changed = playbackVolume != clamped
                        if (changed) {
                            playbackVolume = clamped
                            if (player == null) {
                                projection.updateDetachedVolume(clamped)
                            }
                        }
                        changed || (!applyOnMain && player != null)
                    }
                    if (!shouldApply) return@onEach
                    val applyPlayer: suspend () -> Unit = {
                        mutex.withLock {
                            if (pendingVolumeWrites.value == 0) {
                                val target = playbackVolume
                                player?.let { p ->
                                    if (p.volume != target) p.volume = target
                                }
                                refreshPlayback()
                            }
                        }
                    }
                    if (applyOnMain) {
                        withContext(Dispatchers.Main.immediate) { applyPlayer() }
                    } else {
                        applyPlayer()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onError(e)
                }
            }
            .catch { error ->
                if (error is CancellationException) throw error
                onError(error)
            }
            .collect()
    }

    private suspend fun syncSpeedPreferences(
        applyOnMain: Boolean,
        onError: (Throwable) -> Unit = {},
    ) {
        var firstEmission = true
        combine(
            settings.playbackSpeed.distinctUntilChanged(),
            pendingSpeedWrites,
        ) { _, pending -> pending }
            .conflate()
            .onEach { pending ->
                if (pending != 0) return@onEach
                val writeEpochBeforeRead = speedWriteEpoch.load()
                val isInitial = firstEmission
                firstEmission = false
                try {
                    val pref = settings.playbackSpeed.first()
                    val clamped = clampPlaybackSpeed(pref)
                    val shouldApply = mutex.withLock {
                        if (pendingSpeedWrites.value != 0 ||
                            speedWriteEpoch.load() != writeEpochBeforeRead
                        ) {
                            return@withLock false
                        }
                        if (isInitial && speedSetLocally) return@withLock false
                        val changed = playbackSpeed != clamped
                        if (changed) {
                            playbackSpeed = clamped
                            if (player == null) {
                                projection.updateDetachedSpeed(clamped)
                            }
                        }
                        changed || (!applyOnMain && player != null)
                    }
                    if (!shouldApply) return@onEach
                    val applyPlayer: suspend () -> Unit = {
                        mutex.withLock {
                            if (pendingSpeedWrites.value == 0) {
                                val target = playbackSpeed
                                player?.let { p ->
                                    if (p.speed != target) p.setSpeed(target)
                                }
                                refreshPlayback()
                            }
                        }
                    }
                    if (applyOnMain) {
                        withContext(Dispatchers.Main.immediate) { applyPlayer() }
                    } else {
                        applyPlayer()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onError(e)
                }
            }
            .catch { error ->
                if (error is CancellationException) throw error
                onError(error)
            }
            .collect()
    }

    // ── 结构编辑 ──

    /** §9.4 合法域 `from,to ∈ [currentIndex+1, size)`——previous/current 禁拖 */
    suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        mutex.withLock { moveQueueItemLocked(fromIndex, toIndex) }
    }

    /** 锁内按 queueId 移动——消 UI 侧先读下标再进锁的 TOCTOU 错移竞态 */
    suspend fun moveByQueueId(queueId: Long, delta: Int): Boolean = mutex.withLock {
        val s = store.state
        val idx = s.items.indexOfFirst { it.queueId == queueId }
        val min = s.currentIndex + 1
        val max = s.items.size - 1
        if (idx < min || min > max) return@withLock false
        val to = (idx + delta).coerceIn(min, max)
        if (to == idx) return@withLock false
        moveQueueItemLocked(idx, to)
    }

    private fun moveQueueItemLocked(fromIndex: Int, toIndex: Int): Boolean {
        val snap = store.state
        require(QueueOps.moveInBounds(fromIndex, toIndex, snap.currentIndex, snap.items.size)) {
            "moveQueueItem out of bounds: $fromIndex -> $toIndex (current=${snap.currentIndex}, size=${snap.items.size})"
        }
        val changed = store.mutate { s ->
            if (!QueueOps.moveInBounds(fromIndex, toIndex, s.currentIndex, s.items.size)) return@mutate null
            val items = s.items.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
            val nextUp = QueueOps.nextUpIdsAfterMove(
                s.currentIndex, s.nextUpIds, fromIndex, toIndex,
                movedQueueId = s.items[fromIndex].queueId,
            )
            s.copy(items = items, nextUpIds = nextUp, revision = s.revision + 1)
        }
        if (!changed) return false
        player?.moveItem(fromIndex, toIndex)
        schedulePersist()
        return true
    }

    /** 允许移除非当前项；index==currentIndex 时 ExoPlayer 自动接下一项（§9.4） */
    suspend fun removeQueueItem(index: Int) {
        mutex.withLock { removeQueueItemLocked(index) }
    }

    /** 锁内按 queueId 删除——消 UI 侧先读下标再进锁的 TOCTOU 误删竞态 */
    suspend fun removeByQueueId(queueId: Long): Boolean = mutex.withLock {
        val idx = store.state.items.indexOfFirst { it.queueId == queueId }
        if (idx < 0) return@withLock false
        removeQueueItemLocked(idx)
    }

    private fun removeQueueItemLocked(index: Int): Boolean {
        val snap = store.state
        require(index in snap.items.indices) { "removeQueueItem out of bounds: $index" }
        if (snap.items.size == 1) {
            clearAllLocked()
            return true
        }
        var removedCurrent = false
        var remaining: List<QueueItem> = emptyList()
        val changed = store.mutate { s ->
            if (index !in s.items.indices) return@mutate null
            val items = s.items.toMutableList().apply { removeAt(index) }
            removedCurrent = index == s.currentIndex
            remaining = items
            val promotedQueueId =
                if (removedCurrent) items.getOrNull(index)?.queueId else null
            val (cur, nextUp) = QueueOps.afterRemove(
                index, s.currentIndex, s.nextUpIds,
                removedQueueId = s.items[index].queueId,
                promotedQueueId = promotedQueueId,
                newSize = items.size,
            )
            s.copy(
                items = items,
                currentIndex = cur,
                nextUpIds = nextUp,
                revision = s.revision + 1,
            )
        }
        if (!changed) return false
        if (removedCurrent) lastPositionMs = 0L
        player?.removeItems(index, 1)
        registry.retainOnly(remaining.mapTo(HashSet()) { it.track.id })
        if (player == null && removedCurrent) refreshPlayback()
        schedulePersist()
        return true
    }

    suspend fun clearNextUp() = mutex.withLock {
        var from = 0
        var removeCount = 0
        var remaining: List<QueueItem> = emptyList()
        val changed = store.mutate { s ->
            if (s.nextUpIds.isEmpty()) return@mutate null
            from = s.currentIndex + 1
            removeCount = s.nextUpIds.size
            val items = s.items.toMutableList().apply { removeAll { it.queueId in s.nextUpIds } }
            remaining = items
            s.copy(items = items, nextUpIds = emptySet(), revision = s.revision + 1)
        }
        if (!changed) return@withLock
        player?.removeItems(from, removeCount)
        registry.retainOnly(remaining.mapTo(HashSet()) { it.track.id })
        schedulePersist()
    }

    /** nextUp + main 全清（保留 previous+current） */
    suspend fun clearUpcoming() = mutex.withLock {
        var from = 0
        var removeCount = 0
        var remaining: List<QueueItem> = emptyList()
        val changed = store.mutate { s ->
            val f = s.currentIndex + 1
            if (f >= s.items.size) return@mutate null
            from = f
            removeCount = s.items.size - f
            val items = s.items.take(f)
            remaining = items
            s.copy(items = items, nextUpIds = emptySet(), revision = s.revision + 1)
        }
        if (!changed) return@withLock
        player?.removeItems(from, removeCount)
        registry.retainOnly(remaining.mapTo(HashSet()) { it.track.id })
        schedulePersist()
    }

    // ── 模式 ──

    /** §9.4 乱序/还原均为整列重建（物理序=播放序），当前曲续点 positionMs */
    suspend fun setPlaybackOrder(order: PlaybackOrder) = mutex.withLock {
        setPlaybackOrderLocked(order)
    }

    private fun setPlaybackOrderLocked(order: PlaybackOrder) {
        val snap = store.state
        if (order == snap.order) return
        if (snap.items.isEmpty() || snap.current == null) {
            store.update { s ->
                if (s.order == order) s else s.copy(order = order, revision = s.revision + 1)
            }
            schedulePersist()
            return
        }
        val positionMs = player?.positionMs ?: lastPositionMs
        var committedItems: List<QueueItem> = emptyList()
        var committedIndex = 0
        val changed = store.mutate { s ->
            if (s.order == order || s.items.isEmpty() || s.current == null) return@mutate null
            val nextUpIds = s.nextUpIds
            when (order) {
                PlaybackOrder.SHUFFLED -> {
                    val newItems = QueueOps.shuffledOrder(s.items, s.currentIndex, nextUpIds, Random)
                    committedItems = newItems
                    committedIndex = 0
                    s.copy(
                        items = newItems,
                        currentIndex = 0,
                        nextUpIds = nextUpIds,
                        order = order,
                        revision = s.revision + 1,
                    )
                }
                PlaybackOrder.LINEAR -> {
                    val current = s.current ?: return@mutate null
                    val newItems = QueueOps.anchorNextUp(
                        QueueOps.linearOrder(s.items), current.queueId, nextUpIds,
                    )
                    val newIndex = newItems.indexOfFirst { it.queueId == current.queueId }
                        .takeIf { it >= 0 } ?: s.currentIndex
                    committedItems = newItems
                    committedIndex = newIndex
                    s.copy(
                        items = newItems,
                        currentIndex = newIndex,
                        nextUpIds = nextUpIds,
                        order = order,
                        revision = s.revision + 1,
                    )
                }
            }
        }
        if (!changed) return
        player?.setQueue(committedItems, committedIndex, positionMs)
        refreshPlayback()
        schedulePersist()
    }

    suspend fun togglePlaybackOrder() = mutex.withLock {
        setPlaybackOrderLocked(
            if (store.state.order == PlaybackOrder.LINEAR) PlaybackOrder.SHUFFLED else PlaybackOrder.LINEAR,
        )
    }

    suspend fun setLoopMode(mode: LoopMode) = mutex.withLock {
        setLoopModeLocked(mode)
    }

    private fun setLoopModeLocked(mode: LoopMode) {
        val changed = store.mutate { s ->
            if (s.loopMode == mode) null else s.copy(loopMode = mode, revision = s.revision + 1)
        }
        if (!changed) return
        player?.repeatMode = repeatModeFor(mode)
        scope.launch {
            runCatching { settings.setLoopMode(mode.name) }
        }
        schedulePersist()
    }

    /** §9.3 Finamp 次序：NONE→ALL→ONE→NONE */
    suspend fun toggleLoopMode() = mutex.withLock {
        setLoopModeLocked(
            when (store.state.loopMode) {
                LoopMode.NONE -> LoopMode.ALL
                LoopMode.ALL -> LoopMode.ONE
                LoopMode.ONE -> LoopMode.NONE
            },
        )
    }

    // ── 播放态（非挂起——透传播放器 + 标志位，主线程调用）──
    //
    // ⚠ `shouldBePlaying`/`lastPositionMs` 的写与读不走 `mutex`（挂起 API 才进锁）：
    // 这三个入口与 `player` 属性访问约定为**仅主线程**（service 生命周期 +
    // PlaybackErrorHandler 经 `Dispatchers.Main.immediate` 落回），靠线程归属而非
    // 锁保证串行；新增调用点务必守同一约定，勿在后台 dispatcher 上调用。

    fun play() {
        val p = player
        // 幂等闸（`playAlreadyEffective`）：意图已播且播放器认账——不重复下发/
        // 调度（缓冲期连点防抖；ENDED 不算播放中）
        if (playAlreadyEffective(p, shouldBePlaying)) return
        // 空队不记播放意图——无可播内容时意图无意义，防后续 addNext/insert
        // 撞陈旧 shouldBePlaying 在 attach 时自动开播（意图漂移）
        if (store.state.items.isEmpty()) return
        shouldBePlaying = true
        if (p == null) requestPlayer() else p.playOrRestartEnded()
        refreshPlayback()
        schedulePersist()
    }

    fun pause() {
        val p = player
        // 幂等闸同 play()（`pauseAlreadyEffective`）：pWR 已 false 且记账已 false → 纯 no-op
        if (pauseAlreadyEffective(p, shouldBePlaying)) return
        shouldBePlaying = false
        // P2：detach 期 pause 同样拉起——挂接即把「已暂停」意图落定到播放器
        //（attachPlayer 回放口径），防拉起链半途带着过期播放意图落地
        if (p == null) requestPlayer() else p.pause()
        refreshPlayback()
        schedulePersist()
    }

    fun togglePlayPause() {
        val p = player
        // P1 意图判据走 `effectivePlayingIntent`（pWR 口径而非 isPlaying——
        // 缓冲期死窗消除；ENDED 残留 pWR 按播完处理；未挂接期落记账位）
        if (effectivePlayingIntent(p, shouldBePlaying)) pause() else play()
    }

    /**
     * §8.8 瞬时错误退避重试的当前项重激活——`PlaybackErrorHandler`/
     * `IosPlaybackErrorMapper` 退避落点（`TransientRetryTracker` 簿记节奏）。
     * 错误后播放器滞留「ERROR 壳」（ExoPlayer IDLE + pWR 残留 true / iOS
     * 失败槽派生 ENDED）：两平台「重试当前项」统一收口在 `QueuePlayer.play()`——
     * `ExoQueuePlayer.play()` IDLE 补 `prepare()` 重走 open→resolve；
     * `IosQueuePlayer.play()` 失败槽 `activate` 重解析物化。不跳格、不计
     * `consecutiveFailures`（耗尽收口由调用方走 `noteFailureAndSkip`，
     * 与本方法互斥不同时，无重复跳两格）。
     *
     * 用户意图门：退避窗内用户已 pause/意图改写（`shouldBePlaying` 落假）
     * → 不反夺——陈旧重试空放。未挂接期走 P2 拉起钩（attach 按意图回放，
     * 即等价重试）。与 play()/pause() 同约定：非挂起、主线程调用。
     *
     * iOS 失败槽派生的 ENDED 不再清记账位（`QueuePlayer.endedIsFailure`
     * 由失败槽面同源供值）——否则本门恒拦、退避永不落地；自然播完 ENDED
     * 照常清。
     */
    fun retryCurrent() {
        if (store.state.items.isEmpty()) return
        // pWR 残留是平台事实而非意图——只看记账位；退避窗内 pause 即作废
        if (!shouldBePlaying) return
        val p = player
        if (p == null) {
            requestPlayer()                    // P2：拉起后 attachPlayer 按意图回放
            return
        }
        p.play()
        refreshPlayback()
        schedulePersist()
    }

    // ── 播放错误面（PlaybackErrorHandler 调用，§8.8）──

    /**
     * 标记当前项失败并按策略跳下一首。
     * @return true=已跳下一首；false=连续失败达上限，已停播（调用方负责提示）
     */
    suspend fun noteFailureAndSkip(reason: String): Boolean = mutex.withLock {
        val s = store.state
        val cur = s.current ?: return@withLock false
        consecutiveFailures++
        // An unrelated player event carrying the old READY level is not a successful retry.
        val p = player
        if (p != null && p.currentQueueId == cur.queueId && p.playbackState == QueuePlayer.STATE_READY) {
            lastReadyQueueId = cur.queueId
        }
        store.update { latest ->
            val targetIdx = latest.items.indexOfFirst { it.queueId == cur.queueId }
            if (targetIdx < 0) latest else {
                val items = latest.items.toMutableList()
                items[targetIdx] = latest.items[targetIdx].copy(failedReason = reason)
                latest.copy(items = items, revision = latest.revision + 1)
            }
        }
        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            shouldBePlaying = false
            player?.pause()
            refreshPlayback()
            schedulePersist()
            false
        } else {
            skipByOffsetLocked(1)
            true
        }
    }

    /**
     * 曲目封面元数据就地修订（`PlayingTrackCoverHydrator` 封面/专辑回填消费面）：
     * **fill-missing**——入参按「封面增量供体」理解，对每个同 `track.id` 条目以
     * **当前存储实例**为基 `PlayingTrackCoverHydrator.mergeCover` 补缺
     *（al/album/picUrl 只补不覆盖，非封面字段从不回灌）：水合在途期间队列若被
     * `playQueue` 富实例重建，陈旧供体的空字段不会回退已富字段。registry 同口径
     * 补缺同步。
     *
     * 纯元数据修订——**不下发 `setQueue` 不动 player 槽位**：player 侧凭据/
     * 封面读取按 track.id 经 `StreamUrlResolver`→registry 重查即时吃新值；
     * revision 递推驱动 UI 重组（Player/MiniPlayer/锁屏），下次自然防抖
     * persist 带上新值。不在队曲目 id → no-op（不扰 revision、不写 registry）。
     *
     * 线程安全：hydrator collect 跑 `Dispatchers.Default`，与 `playerListener`
     *（主线程）构成 `store` 唯一跨线程写对——`update` CAS 在最新提交上
     * 重算（revision 免撞值）；本调用经 `mutex` 与其余 suspend 写串行。
     */
    suspend fun updateTrack(track: Track) = mutex.withLock {
        var matched = false
        store.update { s ->
            matched = false
            if (s.items.none { it.track.id == track.id }) {
                s
            } else {
                matched = true
                // 命中 id 但全部命中项 mergeCover 零增量 → 返回 s 不发射——
                // 零变更 revision 空转会白扰 UI 重组（mergeCover 同口径免扰注释）
                s.mergedWithCovers(track) ?: s
            }
        }
        if (!matched) return@withLock
        // registry 与队列同口径补缺：现存条目为基，陈旧供体不回退已富字段
        registry.mergeCoverInto(track)
    }

    /** 播放错误提示出口（snackbar 文案由 UI 消费后 `clearPlaybackError`） */
    fun reportPlaybackError(message: String) {
        projection.reportError(message)
    }

    fun clearPlaybackError() {
        projection.clearError()
    }

    // ── 快照 ──

    /** The controller heartbeat runs on the player thread; only active playback needs checkpoints. */
    internal fun onPositionHeartbeat() {
        val p = player
        val current = store.state.current
        if (p == null || !p.isPlaying || current == null || current.queueId != p.currentQueueId) {
            activePositionPollMs = 0
            return
        }
        activePositionPollMs += PlaybackControllerCore.POSITION_POLL_MS
        if (activePositionPollMs >= POSITION_SNAPSHOT_MS) {
            if (p.positionMs != lastPositionMs) schedulePersist()
            activePositionPollMs = 0
        }
    }

    /** §9.6 防抖 500ms 汇聚为一次 `queue_snapshot` upsert */
    suspend fun persistSnapshot() {
        schedulePersist()
    }

    /**
     * 冷启恢复（attachPlayer 后由 service 调用）：恢复后不自动播（Finamp 行为），
     * UI 进 miniplayer「上次队列」态。队列非空返回 true。
     * 恢复失败（json 解析失败/版本不符）→ 删行返回 false。
     * `queueId` 是进程内条目实例身份——快照载荷不沿用磁盘 id，
     * 恢复条目经 `QueueIdAllocator.remint` 整列重铸（R6-03）。
     */
    suspend fun restoreSnapshot(): Boolean {
        val mutationEpochBeforeRead = queueMutationEpoch.load()
        // dao 读在锁外预取——Room 查询不再占 mutex 排他窗（活队列短路判与世代闸仍在锁内，
        // 读行作废充其量是白读一行）
        val row = runCatching { snapshotDao.get() }.getOrNull()
        // F1：偏好读同位锁外预取——loopMode 真源=settings，快照内字段仅
        // 向后兼容载荷，恢复时被偏好覆盖；空行/空快照早返同样吃到本次校准
        //（attach 先于偏好落地的竞态在此收口：service 恒 attach 后即调本函数）
        val revBeforeRead = store.state.revision
        val volEpochBeforeRead = volumeWriteEpoch.load()
        val speedEpochBeforeRead = speedWriteEpoch.load()
        val preferred = runCatching { settings.loopMode.first() }
            .getOrNull().toLoopModeOrDefault()
        val preferredVolume = runCatching { settings.playbackVolume.first() }
            .getOrNull()?.let(::clampPlaybackVolume)
        val preferredSpeed = runCatching { settings.playbackSpeed.first() }
            .getOrNull()?.let(::clampPlaybackSpeed)
        return mutex.withLock {
        // 锁内预读校准：仅当读偏好期间无并发用户写入时按偏好补齐镜像，避免旧读覆盖新 setLoopMode
        store.update { s ->
            if (s.revision == revBeforeRead && s.loopMode != preferred) {
                s.copy(loopMode = preferred, revision = s.revision + 1)
            } else {
                s
            }
        }
        player?.repeatMode = repeatModeFor(store.state.loopMode)
        var scalarUpdated = false
        if (!volumeSetLocally &&
            pendingVolumeWrites.value == 0 &&
            volumeWriteEpoch.load() == volEpochBeforeRead &&
            preferredVolume != null
        ) {
            val needMirror = playbackVolume != preferredVolume
            val needPlayer = player != null && player?.volume != preferredVolume
            if (needMirror || needPlayer) {
                playbackVolume = preferredVolume
                if (needPlayer) player?.volume = preferredVolume
                scalarUpdated = true
            }
        }
        if (!speedSetLocally &&
            pendingSpeedWrites.value == 0 &&
            speedWriteEpoch.load() == speedEpochBeforeRead &&
            preferredSpeed != null
        ) {
            val needMirror = playbackSpeed != preferredSpeed
            val needPlayer = player != null && player?.speed != preferredSpeed
            if (needMirror || needPlayer) {
                playbackSpeed = preferredSpeed
                if (needPlayer) player?.setSpeed(preferredSpeed)
                scalarUpdated = true
            }
        }
        if (scalarUpdated) refreshPlayback()
        if (store.state.items.isNotEmpty()) return@withLock true   // 活队列优先于冷快照
        if (queueMutationEpoch.load() != mutationEpochBeforeRead) return@withLock false
        if (row == null) return@withLock false
        val snap = runCatching { json.decodeFromString<QueueSnapshot>(row.json) }.getOrNull()
        if (snap == null || snap.version != QueueSnapshot.VERSION) {
            runCatching { snapshotDao.clear() }
            return@withLock false
        }
        if (snap.items.isEmpty()) return@withLock false
        queueMutationEpoch.incrementAndFetch()
        // R6-03：恢复载荷整列重铸——`queueId` 是进程内条目实例身份，
        // 快照只表达「曲目+序位+来源」，磁盘 id 不沿用（与本进程已铸
        // 水位同域相撞：play(B)→clearAll→restore 装回原 id=1 会让迟到
        // 的 B 命令 expectedQueueId=1 等值过校验误寻恢复条目）。
        // `restoredNextUpIds` 照旧在重铸后实例上按位次映射
        val items = snap.toQueueItems().let { ids.remint(it) }
        val idx = snap.currentIndex.takeIf { it in items.indices } ?: 0
        store.update { s ->
            s.copy(
                items = items,
                currentIndex = idx,
                // NextUp 上界 = current 之后的余量（currentIndex 本身占一格）——
                // 快照载荷仍是计数（VERSION=1 格式不变）；恢复时按夹取后窗口
                // 位次 [idx+1, idx+1+count) 把成员 queueId 映射回身份集合
                nextUpIds = restoredNextUpIds(items, idx, snap.nextUpCount),
                order = snap.order,
                loopMode = s.loopMode,                // F1：取填充后镜像——偏好
                source = snap.source,                 // 覆盖快照载荷（B2 collect/
                revision = s.revision + 1,            // 锁内预读已校准）
            )
        }
        registry.resetWith(items)
        lastPositionMs = snap.positionMs
        shouldBePlaying = false                        // 恢复后不自动播（§9.6）
        player?.let { p ->
            p.setQueue(items, idx, snap.positionMs)
            p.repeatMode = repeatModeFor(store.state.loopMode)  // 随落定镜像
            p.pause()
        }
        refreshPlayback()
        true
        }
    }

    // ── 内部 ──

    /**
     * @param resumePlayback B4：用户显式跳曲（skipToNext/skipToPrevious/
     *   `skipByOffset` 公开入口）——`Index` 落点后恢复播放；内部收口路径
     *   （`noteFailureAndSkip` 失败跳曲）传 false 保持「不动播放意图」原语义。
     *   `ToEnd`/null（REPEAT_OFF 越界=自然播完 / 空队或 currentIndex 越界）
     *   两分支对所有调用方同口径——显式跳曲越过队尾不救回（自然 ENDED
     *   即终态），不误起播。
     */
    private fun skipByOffsetLocked(offset: Int, resumePlayback: Boolean = false) {
        val s = store.state
        when (val target = QueueOps.skipTarget(s.currentIndex, offset, s.items.size, s.loopMode)) {
            null -> Unit
            QueueOps.SkipTarget.ToEnd -> {
                if (player == null) {
                    // 未挂接期越过队尾 = 播完即止：落定意图快照可恢复
                    shouldBePlaying = false
                    refreshPlayback()
                    schedulePersist()
                } else {
                    player?.seekCurrentToEnd()
                }
            }
            is QueueOps.SkipTarget.Index -> {
                if (player == null) {
                    // 未挂接期直接落定 state（意图不丢），attachPlayer 按此续播；
                    // 同 index 不增 revision——`afterAdvanceTo` 返回原实例不发射，
                    // 与 attached 路径 seekToIndex 同值无事件的口径对齐
                    //（offset=0 / size=1 回卷原位的边界）
                    store.update { it.afterAdvanceTo(target.index) }
                    lastPositionMs = 0
                    // B4：用户显式跳曲 → 恢复播放意图（attachPlayer 按此回放起播）；
                    // 内部收口路径不动记账
                    if (resumePlayback) shouldBePlaying = true
                    // P2：播放意图仍活时跳曲须拉起——detach 态记账+拉起闭环
                    if (shouldBePlaying) requestPlayer()
                    refreshPlayback()
                    schedulePersist()
                } else {
                    player?.seekToIndex(target.index, 0)
                    // B4：用户显式跳曲 → 换项后起播——与 `playAtLocked` 同序
                    //（先 seek 落项/出 ENDED，再记账+补播；`play()` 触发 pWR
                    // 事件沿回写同值记账，幂等无害）。内部收口路径不动意图。
                    if (resumePlayback) {
                        shouldBePlaying = true
                        player?.play()
                    }
                }
            }
        }
    }

    /**
     * P2：未挂接期命令的拉起动作——回调 `playerActivator`（PlaybackController
     * 注入；未注入=无宿主可拉，静默落记账语义）。runCatching 兜底防拉起侧
     * 异常反噬命令路径（记账仍成立，attach 后照常回放）。
     */
    private fun requestPlayer() {
        runCatching { playerActivator?.invoke() }
    }

    /**
     * 统一插入实现。空队列（currentIndex=-1）时首项提升为 current（不自动播），
     * `countsAsNextUp` 语义下其余项留在 NextUp（成员集 = 首项之外 n-1 个
     * queueId——旧 `nextUpCount = n-1` 的集合表达）。
     * @param source 条目级来源显式覆盖（点歌 op 传入）；缺省沿用队列级
     *   `s.source`，仍空则兜底 `QueueSource(QUEUE,"队列")`——既有调用点零行为差。
     */
    private fun insertAtLocked(
        tracks: List<Track>,
        insertAt: Int,
        countsAsNextUp: Boolean,
        source: QueueSource? = null,
    ) {
        queueMutationEpoch.incrementAndFetch()
        var at = 0
        var newItems: List<QueueItem> = emptyList()
        store.update { s ->
            val itemSource = source ?: s.source ?: QueueSource(QueueItemSourceType.QUEUE, null, "队列")
            if (newItems.isEmpty()) newItems = ids.mint(tracks, itemSource)
            at = insertAt.coerceIn(0, s.items.size)
            val items = s.items.toMutableList().apply { addAll(at, newItems) }
            val emptyQueue = s.currentIndex < 0
            s.copy(
                items = items,
                currentIndex = if (emptyQueue) 0 else s.currentIndex,
                nextUpIds = nextUpIdsAfterInsert(s.currentIndex, s.nextUpIds, at, newItems, countsAsNextUp),
                revision = s.revision + 1,
            )
        }
        registry.putAll(tracks)
        player?.insertItems(at, newItems)
        refreshPlayback()
        schedulePersist()
    }

    private fun clearAllLocked() {
        queueMutationEpoch.incrementAndFetch()
        store.update { s ->
            s.copy(
                items = emptyList(),
                currentIndex = -1,
                nextUpIds = emptySet(),
                order = PlaybackOrder.LINEAR,
                source = null,
                revision = s.revision + 1,
            )
        }
        shouldBePlaying = false
        lastPositionMs = 0
        consecutiveFailures = 0
        registry.clear()                               // §9.5 队列清空即全清
        player?.stop()
        player?.clear()
        refreshPlayback()
        schedulePersist()
    }

    private fun refreshPlayback() {
        val p = player
        if (p == null) {
            // 未挂接期归零播放器镜像（进度保留 lastPositionMs 供恢复）——
            // 防 detach 后 UI 残留陈旧 state/duration/speed。
            // pWR 镜像写 shouldBePlaying：意图存活显 ⏸，与 toggle 判据
            //（未挂接期落 shouldBePlaying 记账位）同口径——图标与意图不漂移
            projection.refreshDetached(shouldBePlaying, lastPositionMs, playbackVolume, playbackSpeed)
            return
        }
        // F1：repeatMode = queueState.loopMode 的派生投影——对账即重断言，
        // 吸收「attach 先于偏好落地」窗口残留漂移（同值写幂等零成本）
        val wantRepeat = repeatModeFor(store.state.loopMode)
        if (p.repeatMode != wantRepeat) p.repeatMode = wantRepeat
        projection.refreshAttached(p)
    }

    private fun snapshotPosition(s: QueueState): Long {
        val id = s.current?.queueId ?: return 0L
        val p = player ?: return lastPositionMs
        return if (p.currentQueueId == id) p.positionMs else 0L
    }

    private fun schedulePersist(seekPositionMs: Long? = null) {
        // Capture the item and its position together on the player thread, before the debounce.
        val s = store.state
        lastPositionMs = if (s.current == null) 0L else seekPositionMs ?: snapshotPosition(s)
        activePositionPollMs = 0
        snapshotter.schedule(s, lastPositionMs)
    }

    /** 立即写快照（internal 供单测等待-free roundtrip） */
    internal suspend fun writeSnapshot() {
        val s = store.state
        snapshotter.write(s, snapshotPosition(s))
    }
}
