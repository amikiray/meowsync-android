package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** §9.2 队列容量上限——超限抛 `QueueFullException`（UI toast「队列已满 5000」） */
class QueueFullException(message: String = "队列已满 ${QueueManager.MAX_QUEUE_SIZE}") : Exception(message)

/**
 * §9 队列系统（Finamp 语义移植）：`QueueManager` 是播放队列唯一事实源。
 *
 * - `items` 为**有效播放序**，与 ExoPlayer media item 列表一一对应（单一索引空间，
 *   `shuffleModeEnabled` 恒 false，乱序=整列重建，§9.2）。
 * - 可判逻辑全部委托 `QueueOps` 纯函数（§15 口径）；本类只做状态搬运、`QueuePlayer`
 *   调用与快照防抖持久化。
 * - 线程约定：`QueuePlayer` 调用须在播放器应用线程（主线程）——公开 API 不切换
 *   dispatcher，调用方（service/UI/controller 链路）保证主线程进入；
 *   快照防抖写跑在注入的 ApplicationScope（只碰 state/dao，不碰 player）。
 * - loopMode 真源 = `SettingsRepository` 用户偏好（F1）：`_queueState.loopMode`
 *   是其内存镜像——init `collect` 热同步（B2：外部写偏好即时生效）；
 *   `QueueSnapshot.loopMode` 退化为向后兼容载荷（仍写，恢复时被偏好覆盖）。
 *   `player.repeatMode` 是镜像的派生投影。
 */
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
    }

    private val mutex = Mutex()

    private var player: QueuePlayer? = null
    private var nextQueueId = 1L
    private var nextSeq = 1L
    private var persistJob: Job? = null
    private var consecutiveFailures = 0
    private var shouldBePlaying = false
    private var lastPositionMs = 0L

    /**
     * P2：未挂接期（service 未起/已亡）播放命令的拉起钩——`player==null` 时
     * play/pause/playAt/skip 除 `shouldBePlaying` 记账外回调本钩，由
     * `PlaybackController` 侧注入（android=MediaController `buildAsync` 触发
     * service onCreate→attachPlayer；iOS=host 幂等 attach）。attach 后
     * [attachPlayer] 按 `shouldBePlaying` 回放——命令不真空丢弃。
     * 同步非挂起签名，调用线程约定与本类非挂起 API 同（主线程）；实现须幂等。
     */
    var playerActivator: (() -> Unit)? = null

    private val _queueState = MutableStateFlow(QueueState.EMPTY)
    val queueState: StateFlow<QueueState> = _queueState.asStateFlow()

    private val _playback = MutableStateFlow(PlaybackUiState.IDLE)
    val playback: StateFlow<PlaybackUiState> = _playback.asStateFlow()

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
                    val mode = raw.toLoopModeOrNone()
                    // 锁内提交——mutex 仍互斥 suspend 写序；写本体改走 `update`
                    // CAS 读-改-写：主线程回调（onItemTransition/onRepeatMode-
                    // Changed）是无锁 CAS 写者，捕获式盲写旧 s 会在锁内窗口回退
                    // 其已提交增量并撞 revision；update 遇竞争自动重读重算
                    //（与 onItemTransition/updateTrack 同构惯例）。
                    var changed = false
                    mutex.withLock {
                        _queueState.update { s ->
                            if (s.loopMode == mode) {
                                s
                            } else {
                                changed = true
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
                                player?.repeatMode = repeatModeFor(mode)
                            }
                        }
                    }
                }
            }
        }
    }

    // ── 播放器挂接（由 MeowSyncPlaybackService 生命周期驱动）──

    private val playerListener = object : QueuePlayerListener {
        override fun onItemTransition(newIndex: Int) {
            // `_queueState` 的跨线程写对只有一对：本回调（主线程）与 `updateTrack`
            //（hydrator 在 Dispatchers.Default 调用）——两侧皆 CAS 才双向不丢写
            //（盲写 read-modify-write 会把对方已提交的增量回退掉，revision 亦撞值）
            _queueState.update { s ->
                val idx = if (s.items.isEmpty()) -1 else newIndex.coerceIn(0, s.items.size - 1)
                if (idx == s.currentIndex) {
                    s
                } else {
                    // §9.4 前进 transition 消费 NextUp：窗口随 currentIndex 前移收缩
                    s.copy(
                        currentIndex = idx,
                        nextUpIds = nextUpAfterAdvance(s, idx),
                        revision = s.revision + 1,
                    )
                }
            }
            refreshPlayback()
            schedulePersist()
        }

        override fun onStateChanged() {
            val p = player ?: return
            // §8.8 连续失败计数：成功进入 READY（媒体实际加载完成）才归零
            if (p.playbackState == QueuePlayer.STATE_READY) consecutiveFailures = 0
            // ENDED 检出即清播放意图——播完留 pWR=true 是平台事实而非意图，
            // 防 detach→attach 对播完队列回放陈旧意图。例外：失败派生 ENDED
            //（`QueuePlayer.endedIsFailure`——iOS `IosQueuePlayer` 由失败槽面
            // `slot.failed`/物化项 `status==Failed` 供值，与 ENDED 同派生源，
            // 无需先行登记的挂起位）不清——失败≠播完，`retryCurrent` 退避重试
            // 的意图门须放行。裁决本身走 `QueueOps.clearsPlayIntentOnEnded`
            // 单源——本类只持平台中立的「状态对账」，不嵌 iOS 专属语义。
            if (QueueOps.clearsPlayIntentOnEnded(p.playbackState, p.endedIsFailure)) {
                shouldBePlaying = false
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
            var changed = false
            _queueState.update { s ->
                if (s.loopMode == loopMode) {
                    s
                } else {
                    changed = true
                    s.copy(loopMode = loopMode, revision = s.revision + 1)
                }
            }
            if (!changed) return
            scope.launch { runCatching { settings.setLoopMode(loopMode.name) } }
            refreshPlayback()
            schedulePersist()
        }
    }

    /**
     * 注入播放器实体（service onCreate）。若队列在 detach/未挂接期间已被建立
     *（UI 先行 `playQueue`），挂接时把现有状态推给播放器并按原意续播/保持暂停。
     */
    fun attachPlayer(player: QueuePlayer) {
        this.player = player
        player.listener = playerListener
        player.repeatMode = repeatModeFor(_queueState.value.loopMode)
        val s = _queueState.value
        if (s.items.isNotEmpty() && s.currentIndex >= 0) {
            player.setQueue(s.items, s.currentIndex, lastPositionMs)
            if (shouldBePlaying) player.play() else player.pause()
        }
        refreshPlayback()
    }

    /** service onDestroy：解挂前采样一次位置（快照留住最后的 positionMs），再立即落盘 */
    fun detachPlayer() {
        lastPositionMs = player?.positionMs ?: lastPositionMs
        player?.listener = null
        player = null
        refreshPlayback()                    // 归零 playback 镜像（isPlaying/进度/倍速）
        persistJob?.cancel()
        scope.launch { runCatching { writeSnapshot() } }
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
        val s = _queueState.value
        // (size-1) 夹 0 防空表 coerceIn 空域抛 IAE；tracks.isNotEmpty() 在下方条件中
        // 先行短路，保证 tracks[tappedIdx] 不越界
        val tappedIdx = startIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
        val currentItem = s.items.getOrNull(s.currentIndex)
        if (tracks.isNotEmpty() && order == PlaybackOrder.LINEAR &&
            startPositionMs == 0L &&
            tracks[tappedIdx].id == currentItem?.track?.id &&
            source == s.source
        ) {
            if (!shouldBePlaying) {
                shouldBePlaying = true
                if (player == null) requestPlayer() else player?.let(::playOrRestartEnded)
                refreshPlayback()
            }
            return@withLock
        }
        if (tracks.size > MAX_QUEUE_SIZE) throw QueueFullException()
        val newItems = tracks.map { QueueItem(nextQueueId++, nextSeq++, it, source) }
        // startIndex 双侧夹取（§9.3 越界防御）——state 先行夹取保证与播放器侧一致
        val startIdx = if (newItems.isEmpty()) -1 else startIndex.coerceIn(0, newItems.size - 1)
        val (ordered, idx) = when {
            newItems.isEmpty() -> newItems to -1
            order == PlaybackOrder.SHUFFLED ->
                QueueOps.shuffledOrder(newItems, startIdx, nextUpIds = emptySet(), Random) to 0
            else -> newItems to startIdx
        }
        _queueState.value = _queueState.value.copy(
            items = ordered,
            currentIndex = idx,
            nextUpIds = emptySet(),
            order = order,
            source = source,
            revision = _queueState.value.revision + 1,
        )
        replaceRegistryTracks(ordered)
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
        ensureCapacity(tracks.size, replacingUpcoming = true)
        val s = _queueState.value
        val added = tracks.map { QueueItem(nextQueueId++, nextSeq++, it, source) }
        val keep = s.items.take(s.currentIndex + 1)
        player?.let { p ->
            val dropCount = s.items.size - keep.size
            if (dropCount > 0) p.removeItems(keep.size, dropCount)
            if (added.isNotEmpty()) p.insertItems(keep.size, added)
        }
        _queueState.value = s.copy(
            items = keep + added,
            // 空队列（currentIndex=-1）追加：首项提升为 current（不自动播），防 items 非空
            // 而 current==null 的不可恢复态（与 insertAtLocked 空队列规则一致）
            currentIndex = if (s.currentIndex < 0 && added.isNotEmpty()) 0 else s.currentIndex,
            nextUpIds = emptySet(),
            source = source,
            revision = s.revision + 1,
        )
        registry.putAll(tracks)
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
        ensureCapacity(tracks.size)
        insertAtLocked(tracks, insertAt = nextInsertIndex(), countsAsNextUp = true)
    }

    /** 插到 `currentIndex+1+|nextUpIds|`（NextUp 尾部——窗口末位紧随最后成员） */
    suspend fun appendToNextUp(tracks: List<Track>) = mutex.withLock {
        if (tracks.isEmpty()) return@withLock
        ensureCapacity(tracks.size)
        val s = _queueState.value
        insertAtLocked(tracks, insertAt = s.currentIndex + 1 + s.nextUpIds.size, countsAsNextUp = true)
    }

    /** 追加到末尾（Main queue 尾） */
    suspend fun addToQueue(tracks: List<Track>) = mutex.withLock {
        if (tracks.isEmpty()) return@withLock
        ensureCapacity(tracks.size)
        insertAtLocked(tracks, insertAt = _queueState.value.items.size, countsAsNextUp = false)
    }

    // ── 导航 ──

    suspend fun playAt(index: Int, positionMs: Long = 0) = mutex.withLock {
        require(index in _queueState.value.items.indices) { "playAt out of bounds: $index" }
        playAtLocked(index, positionMs)
    }

    /**
     * 按 `queueId` 跳播——落点在锁内按实时 `items` 解析（UI 捕获的下标可能因
     * 自动连播/外部编辑在操作间隙漂移）。queueId 不在队列 → no-op（§9.3 QueueScreen 用）。
     */
    suspend fun playAtQueueId(queueId: Long) = mutex.withLock {
        val idx = _queueState.value.items.indexOfFirst { it.queueId == queueId }
        if (idx >= 0) playAtLocked(idx, 0)
    }

    /** `playAt` 公共体（锁内）：未挂接期直接落定 state——意图不丢，`attachPlayer` 按此续播 */
    private fun playAtLocked(index: Int, positionMs: Long) {
        val s = _queueState.value
        if (player == null) {
            // 同 index 不增 revision——与 attached 路径 seekToIndex 同值无事件
            // 的口径对齐；意图记账（shouldBePlaying/requestPlayer）不受影响
            if (index != s.currentIndex) {
                _queueState.value = s.copy(
                    currentIndex = index,
                    nextUpIds = nextUpAfterAdvance(s, index),
                    revision = s.revision + 1,
                )
            }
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
    }

    /** §9.3 不走 player.seekToNext（loop ONE 下原生 next 语义漂移） */
    suspend fun skipToNext() = skipByOffset(1)

    suspend fun skipToPrevious() = skipByOffset(-1)

    /** §9.4 边界语义见 `QueueOps.skipTarget` */
    suspend fun skipByOffset(offset: Int) = mutex.withLock {
        skipByOffsetLocked(offset)
    }

    suspend fun seekTo(positionMs: Long) = mutex.withLock {
        lastPositionMs = positionMs
        player?.seekToPosition(positionMs)
        refreshPlayback()
        schedulePersist()
    }

    suspend fun setSpeed(speed: Float) = mutex.withLock {
        player?.setSpeed(speed)
        refreshPlayback()
    }

    // ── 结构编辑 ──

    /** §9.4 合法域 `from,to ∈ [currentIndex+1, size)`——previous/current 禁拖 */
    suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) = mutex.withLock {
        val s = _queueState.value
        require(QueueOps.moveInBounds(fromIndex, toIndex, s.currentIndex, s.items.size)) {
            "moveQueueItem out of bounds: $fromIndex -> $toIndex (current=${s.currentIndex}, size=${s.items.size})"
        }
        val items = s.items.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        // 拖出窗口=成员出集、拖入=成员入集（`nextUpIdsAfterMove` 集合语义）——
        // 边界判据仍取移动前窗口末位 `currentIndex+|ids|`
        val nextUp = QueueOps.nextUpIdsAfterMove(
            s.currentIndex, s.nextUpIds, fromIndex, toIndex,
            movedQueueId = s.items[fromIndex].queueId,
        )
        player?.moveItem(fromIndex, toIndex)
        _queueState.value = s.copy(items = items, nextUpIds = nextUp, revision = s.revision + 1)
        schedulePersist()
    }

    /** 允许移除非当前项；index==currentIndex 时 ExoPlayer 自动接下一项（§9.4） */
    suspend fun removeQueueItem(index: Int) = mutex.withLock {
        val s = _queueState.value
        require(index in s.items.indices) { "removeQueueItem out of bounds: $index" }
        val items = s.items.toMutableList().apply { removeAt(index) }
        if (items.isEmpty()) {
            player?.removeItems(index, 1)
            clearAllLocked()
            return@withLock
        }
        // 移除当前项时同下标后继被提升为 current——其 queueId 若是成员须出集
        //（=旧「NextUp 头提升 count−1」的集合表达；非成员的差集幂等 no-op）
        val promotedQueueId =
            if (index == s.currentIndex) items.getOrNull(index)?.queueId else null
        val (cur, nextUp) = QueueOps.afterRemove(
            index, s.currentIndex, s.nextUpIds,
            removedQueueId = s.items[index].queueId,
            promotedQueueId = promotedQueueId,
            newSize = items.size,
        )
        // state 先行（insertAtLocked/setQueue 同惯例）——removeItems 的同步
        // transition（iOS 直发）落到已提交终态：afterRemove 与播放器侧重算
        // 同口径 → 同值 no-op，消早一拍提交的中间帧与 revision 撞值
        _queueState.value = s.copy(
            items = items,
            currentIndex = cur,
            nextUpIds = nextUp,
            revision = s.revision + 1,
        )
        player?.removeItems(index, 1)
        registry.retainOnly(items.mapTo(HashSet()) { it.track.id })
        schedulePersist()
    }

    suspend fun clearNextUp() = mutex.withLock {
        val s = _queueState.value
        if (s.nextUpIds.isEmpty()) return@withLock
        val from = s.currentIndex + 1
        // 按身份集合删除——窗口不变式下恰为 [from, from+|ids|) 连续段
        //（与旧位窗 subList().clear() 逐位等价）
        val items = s.items.toMutableList().apply { removeAll { it.queueId in s.nextUpIds } }
        player?.removeItems(from, s.nextUpIds.size)
        _queueState.value = s.copy(items = items, nextUpIds = emptySet(), revision = s.revision + 1)
        registry.retainOnly(items.mapTo(HashSet()) { it.track.id })
        schedulePersist()
    }

    /** nextUp + main 全清（保留 previous+current） */
    suspend fun clearUpcoming() = mutex.withLock {
        val s = _queueState.value
        val from = s.currentIndex + 1
        if (from >= s.items.size) return@withLock
        val items = s.items.take(from)
        player?.removeItems(from, s.items.size - from)
        _queueState.value = s.copy(items = items, nextUpIds = emptySet(), revision = s.revision + 1)
        registry.retainOnly(items.mapTo(HashSet()) { it.track.id })
        schedulePersist()
    }

    // ── 模式 ──

    /** §9.4 乱序/还原均为整列重建（物理序=播放序），当前曲续点 positionMs */
    suspend fun setPlaybackOrder(order: PlaybackOrder) = mutex.withLock {
        val s = _queueState.value
        if (order == s.order) return@withLock
        if (s.items.isEmpty() || s.current == null) {
            _queueState.value = s.copy(order = order, revision = s.revision + 1)
            schedulePersist()
            return@withLock
        }
        val positionMs = player?.positionMs ?: lastPositionMs
        // NextUp 身份集合即状态字段本身（§9.4 一等公民）——重排后同一批曲必须
        // 仍紧随当前曲：成员身份不因重排改变，窗口不变式由两分支重建，
        // `nextUpIds` 原样沿用即成员保持。
        val nextUpIds = s.nextUpIds
        when (order) {
            PlaybackOrder.SHUFFLED -> {
                val newItems = QueueOps.shuffledOrder(
                    s.items, s.currentIndex, nextUpIds, Random,
                )
                _queueState.value = s.copy(
                    items = newItems,
                    currentIndex = 0,
                    nextUpIds = nextUpIds,
                    order = order,
                    revision = s.revision + 1,
                )
                player?.setQueue(newItems, 0, positionMs)
            }
            PlaybackOrder.LINEAR -> {
                val current = s.current ?: return@withLock
                // previous/main 按 seq 还原插入序；NextUp 身份集合同步重新锚定到
                // 当前曲之后（仅按 seq 排序会把后点播曲目推到队尾）。
                val newItems = QueueOps.anchorNextUp(
                    QueueOps.linearOrder(s.items), current.queueId, nextUpIds,
                )
                val newIndex = newItems.indexOfFirst { it.queueId == current.queueId }
                    .takeIf { it >= 0 } ?: s.currentIndex
                _queueState.value = s.copy(
                    items = newItems,
                    currentIndex = newIndex,
                    nextUpIds = nextUpIds,
                    order = order,
                    revision = s.revision + 1,
                )
                player?.setQueue(newItems, newIndex, positionMs)
            }
        }
        refreshPlayback()
        schedulePersist()
    }

    suspend fun togglePlaybackOrder() = setPlaybackOrder(
        if (_queueState.value.order == PlaybackOrder.LINEAR) PlaybackOrder.SHUFFLED else PlaybackOrder.LINEAR,
    )

    suspend fun setLoopMode(mode: LoopMode) = mutex.withLock {
        val s = _queueState.value
        if (s.loopMode == mode) return@withLock
        _queueState.value = s.copy(loopMode = mode, revision = s.revision + 1)
        player?.repeatMode = repeatModeFor(mode)
        // F1：写穿用户偏好真源（fire-and-forget）。载荷须捕获本次意图
        // `mode` 而非协程内读镜像末值——init collect 的消费序晚于本写
        // 时，其先到的陈旧发射（如初始 NONE）会先把镜像打回原值，惰性
        // 读到的就不是调用方意图（写丢）；捕获 `mode` 后写落定即回流
        // 发射，镜像经 collect 同值短路收敛回正（回声零成本）。
        scope.launch {
            runCatching { settings.setLoopMode(mode.name) }
        }
        schedulePersist()
    }

    /** §9.3 Finamp 次序：NONE→ALL→ONE→NONE */
    suspend fun toggleLoopMode() = setLoopMode(
        when (_queueState.value.loopMode) {
            LoopMode.NONE -> LoopMode.ALL
            LoopMode.ALL -> LoopMode.ONE
            LoopMode.ONE -> LoopMode.NONE
        },
    )

    // ── 播放态（非挂起——透传播放器 + 标志位，主线程调用）──
    //
    // ⚠ `shouldBePlaying`/`lastPositionMs` 的写与读不走 `mutex`（挂起 API 才进锁）：
    // 这三个入口与 `player` 属性访问约定为**仅主线程**（service 生命周期 +
    // PlaybackErrorHandler 经 `Dispatchers.Main.immediate` 落回），靠线程归属而非
    // 锁保证串行；新增调用点务必守同一约定，勿在后台 dispatcher 上调用。

    fun play() {
        val p = player
        // 幂等：意图已播且播放器认账——不重复下发/调度（缓冲期连点防抖）。
        // ENDED 不算播放中：ExoPlayer 播完仍留 pWR=true（media3
        // `shouldShowPlayButton` 同口径——ENDED/IDLE 按非播放态处理）
        if (p != null && p.playWhenReady &&
            p.playbackState != QueuePlayer.STATE_ENDED && shouldBePlaying
        ) {
            return
        }
        // 空队不记播放意图——无可播内容时意图无意义，防后续 addNext/insert
        // 撞陈旧 shouldBePlaying 在 attach 时自动开播（意图漂移）
        if (_queueState.value.items.isEmpty()) return
        shouldBePlaying = true
        if (p == null) requestPlayer() else playOrRestartEnded(p)
        refreshPlayback()
        schedulePersist()
    }

    /**
     * ENDED 复活前置：平台 `play()` 于 ENDED 是 no-op（media3
     * play≡setPlayWhenReady(true) 不动 ENDED；FakeQueuePlayer 同语义记
     * `play-ended-stuck`）——先 seek 回**队首**再播（B1 产品决策：
     * 队尾播完后按播放 = 整队从头重播，非 media3 默认的当前项/尾曲重播；
     * 单曲队列 index0=同曲语义不变）。回落点由 `QueueOps.endedReplayIndex`
     * 单源裁决——iOS `play()` 的 activateAndReport 支与
     * `ExoQueuePlayer.play()` 内部 ENDED 兜底（防直调漏网）同口径。
     */
    private fun playOrRestartEnded(p: QueuePlayer) {
        QueueOps.endedReplayIndex(
            replayAllowed = p.playbackState == QueuePlayer.STATE_ENDED,
            hasCurrent = p.currentIndex >= 0,
        )?.let { p.seekToIndex(it, 0) }
        p.play()
    }

    fun pause() {
        val p = player
        // 幂等同 play()：pWR 已 false 且记账已 false → 纯 no-op
        if (p != null && !p.playWhenReady && !shouldBePlaying) return
        shouldBePlaying = false
        // P2：detach 期 pause 同样拉起——挂接即把「已暂停」意图落定到播放器
        //（attachPlayer 回放口径），防拉起链半途带着过期播放意图落地
        if (p == null) requestPlayer() else p.pause()
        refreshPlayback()
        schedulePersist()
    }

    fun togglePlayPause() {
        val p = player
        // P1：按播放意图（playWhenReady）判定而非 isPlaying——缓冲期
        // isPlaying=false 不再把暂停意图误翻成 play（死窗消除）；ENDED 态
        // pWR 残留 true 但已是播完事实——与图标「显示▶点下必 play」闭环。
        // 未挂接期落回 shouldBePlaying 记账位（detach 态的意图语义同构）
        val playingIntent = p?.let {
            it.playWhenReady && it.playbackState != QueuePlayer.STATE_ENDED
        } ?: shouldBePlaying
        if (playingIntent) pause() else play()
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
        if (_queueState.value.items.isEmpty()) return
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
        val s = _queueState.value
        val cur = s.current ?: return@withLock false
        consecutiveFailures++
        val items = s.items.toMutableList()
        items[s.currentIndex] = cur.copy(failedReason = reason)
        _queueState.value = s.copy(items = items, revision = s.revision + 1)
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
     *（主线程）构成 `_queueState` 唯一跨线程写对——`update` CAS 在最新提交上
     * 重算（revision 免撞值）；本调用经 `mutex` 与其余 suspend 写串行。
     */
    suspend fun updateTrack(track: Track) = mutex.withLock {
        var matched = false
        _queueState.update { s ->
            if (s.items.none { it.track.id == track.id }) {
                s
            } else {
                matched = true
                var changed = false
                val items = s.items.map { item ->
                    if (item.track.id != track.id) return@map item
                    val merged = PlayingTrackCoverHydrator.mergeCover(item.track, track)
                        ?: return@map item
                    changed = true
                    item.copy(track = merged)
                }
                // 命中 id 但全部命中项 mergeCover 零增量 → 返回 s 不发射——
                // 零变更 revision 空转会白扰 UI 重组（mergeCover 同口径免扰注释）
                if (changed) s.copy(items = items, revision = s.revision + 1) else s
            }
        }
        if (!matched) return@withLock
        // registry 与队列同口径补缺：现存条目为基，陈旧供体不回退已富字段
        val cur = registry.get(track.id)
        registry.put(
            if (cur == null) track
            else PlayingTrackCoverHydrator.mergeCover(cur, track) ?: cur,
        )
    }

    /** 播放错误提示出口（snackbar 文案由 UI 消费后 `clearPlaybackError`） */
    fun reportPlaybackError(message: String) {
        _playback.value = _playback.value.copy(error = message)
    }

    fun clearPlaybackError() {
        if (_playback.value.error != null) _playback.value = _playback.value.copy(error = null)
    }

    // ── 快照 ──

    /** §9.6 防抖 500ms 汇聚为一次 `queue_snapshot` upsert */
    suspend fun persistSnapshot() {
        schedulePersist()
    }

    /**
     * 冷启恢复（attachPlayer 后由 service 调用）：恢复后不自动播（Finamp 行为），
     * UI 进 miniplayer「上次队列」态。队列非空返回 true。
     * 恢复失败（json 解析失败/版本不符）→ 删行返回 false。
     */
    suspend fun restoreSnapshot(): Boolean {
        // dao 读在锁外预取——Room 查询不再占 mutex 排他窗（活队列短路判仍在锁内，
        // 读行作废充其量是白读一行）
        val row = runCatching { snapshotDao.get() }.getOrNull()
        // F1：偏好读同位锁外预取——loopMode 真源=settings，快照内字段仅
        // 向后兼容载荷，恢复时被偏好覆盖；空行/空快照早返同样吃到本次校准
        //（attach 先于偏好落地的竞态在此收口：service 恒 attach 后即调本函数）
        val preferred = runCatching { settings.loopMode.first() }
            .getOrNull().toLoopModeOrNone()
        return mutex.withLock {
        // 锁内预读校准：init collect 可能未首发（冷启竞态窗口）——按偏好
        // 补一次镜像；collect 到案后同值短路。player.repeatMode 随落定
        // 镜像重断言
        if (_queueState.value.loopMode != preferred) {
            _queueState.value = _queueState.value.copy(
                loopMode = preferred,
                revision = _queueState.value.revision + 1,
            )
        }
        player?.repeatMode = repeatModeFor(_queueState.value.loopMode)
        if (_queueState.value.items.isNotEmpty()) return@withLock true   // 活队列优先于冷快照
        if (row == null) return@withLock false
        val snap = runCatching { json.decodeFromString<QueueSnapshot>(row.json) }.getOrNull()
        if (snap == null || snap.version != QueueSnapshot.VERSION) {
            runCatching { snapshotDao.clear() }
            return@withLock false
        }
        if (snap.items.isEmpty()) return@withLock false
        val items = snap.items.map { QueueItem(it.queueId, it.seq, it.track, it.source) }
        nextQueueId = maxOf(nextQueueId, items.maxOf { it.queueId } + 1)
        nextSeq = maxOf(nextSeq, items.maxOf { it.seq } + 1)
        val idx = snap.currentIndex.takeIf { it in items.indices } ?: 0
        _queueState.value = _queueState.value.copy(
            items = items,
            currentIndex = idx,
            // NextUp 上界 = current 之后的余量（currentIndex 本身占一格）——
            // 快照载荷仍是计数（VERSION=1 格式不变）；恢复时按夹取后窗口
            // 位次 [idx+1, idx+1+count) 把成员 queueId 映射回身份集合
            nextUpIds = items.subList(
                idx + 1,
                idx + 1 + snap.nextUpCount.coerceIn(0, (items.size - 1 - idx).coerceAtLeast(0)),
            ).mapTo(LinkedHashSet()) { it.queueId },
            order = snap.order,
            loopMode = _queueState.value.loopMode,   // F1：取填充后镜像——偏好
            source = snap.source,                    // 覆盖快照载荷（B2 collect/
            revision = _queueState.value.revision + 1, // 锁内预读已校准）
        )
        replaceRegistryTracks(items)
        lastPositionMs = snap.positionMs
        shouldBePlaying = false                        // 恢复后不自动播（§9.6）
        player?.let { p ->
            p.setQueue(items, idx, snap.positionMs)
            p.repeatMode = repeatModeFor(_queueState.value.loopMode)  // 随落定镜像
            p.pause()
        }
        refreshPlayback()
        true
        }
    }

    // ── 内部 ──

    private fun skipByOffsetLocked(offset: Int) {
        val s = _queueState.value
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
                    // 同 index 不增 revision——与 attached 路径 seekToIndex 同值
                    // 无事件的口径对齐（offset=0 / size=1 回卷原位的边界）
                    if (target.index != s.currentIndex) {
                        _queueState.value = s.copy(
                            currentIndex = target.index,
                            nextUpIds = nextUpAfterAdvance(s, target.index),
                            revision = s.revision + 1,
                        )
                    }
                    lastPositionMs = 0
                    // P2：播放意图仍活时跳曲须拉起——detach 态记账+拉起闭环
                    if (shouldBePlaying) requestPlayer()
                    refreshPlayback()
                    schedulePersist()
                } else {
                    player?.seekToIndex(target.index, 0)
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

    private fun nextInsertIndex(): Int =
        (_queueState.value.currentIndex + 1).coerceAtLeast(0)

    /**
     * 前进到 `newIndex` 后的 NextUp 成员集（delta==0 各调用点已先行短路）：
     * - `delta > 0` 消费窗口前 `min(|ids|, delta)` 个成员——窗口收缩防主队列项
     *   被吸入（集合语义 = 被消费成员 queueId 出集；窗口不变式下 `s.nextUp`
     *   即窗口连续段，`drop(delta)` 按播放序从头出列）；
     * - `delta < 0`（skipToPrevious/playAt 倒退/playAtQueueId/skipByOffset
     *   负回卷/REPEAT_ALL 队尾回卷——attached 经 transition 回调、unattached
     *   经 playAtLocked/skipByOffsetLocked 同函数）按**新窗口位次重建**：
     *   成员 = `items[newIndex+1 .. newIndex+|ids|)` 内条目的 queueId——
     *   回退越过、重新领先的 `items[newIndex+1 .. s.currentIndex]` 区段曲
     *   落入窗口头者补回集，仍在窗口余段的旧成员保留，滑出窗口的旧成员出集
     *  （=旧「窗口即计数切片」投影语义逐位恢复，F-01）。不清集合原样沿用会让
     *   滞留成员与新 currentIndex 之间隔入非成员，破「成员=紧随 currentIndex
     *   的连续前缀」不变式——`clearNextUp` 的 player 位段删除赖此对齐
     *  （否则 state 身份删 / player 位段删双轨错位 → 槽位永久 desync）。
     */
    private fun nextUpAfterAdvance(s: QueueState, newIndex: Int): Set<Long> {
        val delta = newIndex - s.currentIndex
        return if (delta > 0) {
            s.nextUp.drop(delta).mapTo(LinkedHashSet()) { it.queueId }
        } else {
            s.items.drop(newIndex + 1).take(s.nextUpIds.size)
                .mapTo(LinkedHashSet()) { it.queueId }
        }
    }

    /**
     * 统一插入实现。空队列（currentIndex=-1）时首项提升为 current（不自动播），
     * `countsAsNextUp` 语义下其余项留在 NextUp（成员集 = 首项之外 n-1 个
     * queueId——旧 `nextUpCount = n-1` 的集合表达）。
     */
    private fun insertAtLocked(tracks: List<Track>, insertAt: Int, countsAsNextUp: Boolean) {
        val s = _queueState.value
        val source = s.source ?: QueueSource(QueueItemSourceType.QUEUE, null, "队列")
        val newItems = tracks.map { QueueItem(nextQueueId++, nextSeq++, it, source) }
        val at = insertAt.coerceIn(0, s.items.size)
        val items = s.items.toMutableList().apply { addAll(at, newItems) }
        val emptyQueue = s.currentIndex < 0
        _queueState.value = s.copy(
            items = items,
            currentIndex = if (emptyQueue) 0 else s.currentIndex,
            nextUpIds = when {
                !countsAsNextUp -> s.nextUpIds
                emptyQueue -> newItems.drop(1).mapTo(LinkedHashSet()) { it.queueId }
                else -> {
                    // 集合 `+` = 旧 `+n`——并入序按物理落点保序：窗口头插入
                    //（addNext: at=cur+1）新块居前、尾追加居后；消费面皆按
                    // items 序过滤，序仅保持与物理段一致的直读性
                    val newIds = newItems.mapTo(LinkedHashSet()) { it.queueId }
                    if (at <= s.currentIndex + 1) newIds + s.nextUpIds else s.nextUpIds + newIds
                }
            },
            revision = s.revision + 1,
        )
        registry.putAll(tracks)
        player?.insertItems(at, newItems)
        refreshPlayback()
        schedulePersist()
    }

    private fun clearAllLocked() {
        _queueState.value = _queueState.value.copy(
            items = emptyList(),
            currentIndex = -1,
            nextUpIds = emptySet(),
            revision = _queueState.value.revision + 1,
        )
        shouldBePlaying = false
        lastPositionMs = 0
        consecutiveFailures = 0
        registry.clear()                               // §9.5 队列清空即全清
        player?.stop()
        player?.clear()
        refreshPlayback()
        schedulePersist()
    }

    private fun ensureCapacity(add: Int, replacingUpcoming: Boolean = false) {
        val base = if (replacingUpcoming) {
            val s = _queueState.value
            s.currentIndex + 1                            // replaceUpcoming 只保留 previous+current
        } else {
            _queueState.value.items.size
        }
        if (base + add > MAX_QUEUE_SIZE) throw QueueFullException()
    }

    private fun replaceRegistryTracks(items: List<QueueItem>) {
        registry.putAll(items.map { it.track })
        registry.retainOnly(items.mapTo(HashSet()) { it.track.id })
    }

    private fun repeatModeFor(mode: LoopMode): Int = when (mode) {
        LoopMode.NONE -> QueuePlayer.REPEAT_OFF
        LoopMode.ALL -> QueuePlayer.REPEAT_ALL
        LoopMode.ONE -> QueuePlayer.REPEAT_ONE
    }

    /** `player.repeatMode` → loopMode 镜像（B3 回写链逆映射；未知值兜底 NONE） */
    private fun loopModeFor(repeatMode: Int): LoopMode = when (repeatMode) {
        QueuePlayer.REPEAT_ALL -> LoopMode.ALL
        QueuePlayer.REPEAT_ONE -> LoopMode.ONE
        else -> LoopMode.NONE
    }

    /** `settings.loopMode` 串（`LoopMode.name`；repo 读口已白名单自愈）→ 枚举——脏值/null 兜底 NONE */
    private fun String?.toLoopModeOrNone(): LoopMode =
        LoopMode.entries.firstOrNull { it.name == this } ?: LoopMode.NONE

    private fun refreshPlayback() {
        val p = player
        if (p == null) {
            // 未挂接期归零播放器镜像（进度保留 lastPositionMs 供恢复）——
            // 防 detach 后 UI 残留陈旧 state/duration/speed。
            // pWR 镜像写 shouldBePlaying：意图存活显 ⏸，与 toggle 判据
            //（未挂接期落 shouldBePlaying 记账位）同口径——图标与意图不漂移
            _playback.value = _playback.value.copy(
                isPlaying = false,
                playWhenReady = shouldBePlaying,
                playbackState = QueuePlayer.STATE_IDLE,
                positionMs = lastPositionMs,
                durationMs = 0,
                bufferedMs = 0,
                speed = 1f,
            )
            return
        }
        // F1：repeatMode = queueState.loopMode 的派生投影——对账即重断言，
        // 吸收「attach 先于偏好落地」窗口残留漂移（同值写幂等零成本）
        val wantRepeat = repeatModeFor(_queueState.value.loopMode)
        if (p.repeatMode != wantRepeat) p.repeatMode = wantRepeat
        lastPositionMs = p.positionMs
        _playback.value = _playback.value.copy(
            isPlaying = p.isPlaying,
            playWhenReady = p.playWhenReady,
            playbackState = p.playbackState,
            positionMs = p.positionMs,
            durationMs = p.durationMs,
            bufferedMs = p.bufferedPositionMs,
            speed = p.speed,
        )
    }

    private fun schedulePersist() {
        // 位置采样须在调度时（主线程）——player getter 受应用 looper 约束，防抖任务跑在 Default
        lastPositionMs = player?.positionMs ?: lastPositionMs
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(SNAPSHOT_DEBOUNCE_MS)
            runCatching { writeSnapshot() }
        }
    }

    /** 立即写快照（防抖任务与 detach 路径共用；internal 供单测等待-free roundtrip） */
    internal suspend fun writeSnapshot() {
        val s = _queueState.value
        // kotlin.time.Clock：System.currentTimeMillis 的公共对等（墙钟毫秒戳）
        @OptIn(ExperimentalTime::class)
        val savedAt = Clock.System.now().toEpochMilliseconds()
        val snapshot = QueueSnapshot(
            savedAt = savedAt,
            items = s.items.map { QueueSnapshot.SnapshotItem(it.queueId, it.seq, it.track, it.source) },
            currentIndex = s.currentIndex,
            nextUpCount = s.nextUpIds.size,
            order = s.order,
            loopMode = s.loopMode,
            source = s.source,
            positionMs = lastPositionMs.coerceAtLeast(0),
        )
        snapshotDao.save(json.encodeToString(snapshot), snapshot.savedAt)
    }
}
