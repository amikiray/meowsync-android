package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * `_poll` 心跳样本载体（R2 终案——**属主标签投影期判定**）：样本原值
 * + 采样时读源自供的属主标签（`ownerQueueId` = `QueueItem.queueId`——
 * 投影时归属判定的证据，非「采样时归属」承诺）同存，**写时不判**——归属判定推迟到 `playback`
 * 三路合流投影期对 `queueState.current` 逐帧裁决，消「写时闸+边沿
 * watcher」的异步窗（R2-01 旧样本挂新曲名下）与竞争写（R2-02 延迟复位
 * 擦新属主首样本）。
 *
 * `internal`：反射注位缝（androidUnitTest 直写 `_poll` 的 `pumpPoll`）
 * 须构造本类——private 不可见；`QueueItem.queueId` 实例语义先例同
 * `pollSampleOwned`。
 */
internal data class PollSample(
    val positionMs: Long = 0,
    val bufferedMs: Long = 0,
    val ownerQueueId: Long? = null,
)

/**
 * §8.3 UI 侧门面的**公共骨架**——两端 `PlaybackController` actual 的
 * 命令门面/状态合流部分（P1 上提，原 android/ios 两端各一份同构实现
 * 合并为单源，`PrefetcherCore` 同范式）。
 *
 * 本核单源化内容（原两端逐字/同构段）：
 * - `_poll` 500ms 轮询心跳（[PollSample] 载样本原值+属主标签）+ [playback]
 *   三路合流（意图/状态/错误取 `queueManager.playback` 事件镜像即沿；
 *   `positionMs`/`bufferedMs` 取轮询心跳经 `queueState` 属主投影——QM
 *   事件流无位置心跳，纯事件源会把进度条钉死在最近事件位）；
 * - [queueState] 透传 `queueManager.queueState`（§9.1 唯一事实源）；
 * - 14 命令门面：统一「线程收口 [onPlayerThread] → 拉起 [ensureServiceUp] →
 *   委派 `QueueManager`」骨架，QM 调用逐字一致；
 * - `queueManager.playerActivator` 拉起钩接线（P2：QueueManager 未挂接期
 *   命令的点火口）。
 *
 * 平台缝（壳覆写，行为逐字保真——差异处不并轨只收口）：
 * - [ensureServiceUp]：android=`ensureController`（`MediaController.buildAsync`
 *   拉起 service，内部按需跳主线程）；iOS=`ensurePlayerAttached`
 *   （`host.attachPlayer` 幂等）；
 * - [onPlayerThread]：suspend 命令的线程收口——android 默认直调
 *  （ensureController 内部已按需落主线程）；iOS 覆写 `withContext(Main)`；
 * - [runOnPlayerThread]：非挂起面（[clearError]）的线程收口——android 默认
 *   直调；iOS 覆写 `NSThread.isMainThread` 判定+异线 `scope.launch(Main)` 派回；
 * - [onPlayerActivator]：拉起钩实现——android=ensureServiceUp 直调（其内部
 *   线程收口）；iOS=`scope.launch(Main){ensurePlayerAttached()}`（attach 须主
 *   线程而拉起钩同步触发于命令线程）；
 * - [beforePlayQueue]/[afterPlayQueueEnqueued]：`playQueue` 前后差分——
 *   android 前奏 no-op（拉起走 QM 内部 `requestPlayer→playerActivator`，先
 *   行 buildAsync 会打乱命令记账/连接计数序）+ 尾步 `awaitController` 超时
 *   抛显式异常；iOS 前奏 `ensurePlayerAttached` + 尾步 `prefetcher.start()`。
 *
 * 平台壳全留的执行体（不上提）：android `MediaController` future 缓存/
 * `awaitController` 切片超时/断连同一性作废/退避重连环（≈210 行无 iOS
 * 对应物）；iOS `host.attachPlayer`/`IosQueuePlayer` 轮询源。
 */
open class PlaybackControllerCore(
    protected val queueManager: QueueManager,
    private val settings: SettingsRepository,
    protected val scope: CoroutineScope,
    protected val isForeground: StateFlow<Boolean> = MutableStateFlow(true),
) {

    /**
     * 500ms 轮询心跳——只喂位置/缓冲样本（事件源无位置心跳），其余字段由
     * 事件镜像供。**private + [emitPoll] 唯一写口**：属主闸把第二写路径
     *（android 内环原直写绕过共享心跳——切歌窗闪旧曲位置病灶）结构性收编，
     * 未来写路径被编译期强制走 `emitPoll`。
     */
    private val _poll = MutableStateFlow(PollSample())

    @OptIn(ExperimentalAtomicApi::class)
    private val volumeWriteSeq = AtomicLong(0L)
    private val volumePersistMutex = Mutex()

    @OptIn(ExperimentalAtomicApi::class)
    private val speedWriteSeq = AtomicLong(0L)
    private val speedPersistMutex = Mutex()

    /**
     * P3 三路合一：意图/状态/错误取 `queueManager.playback` 事件镜像（即沿——
     * 播放键图标与缓冲态零轮询延迟）；`positionMs`/`bufferedMs` 取 [_poll]
     * 500ms 心跳样本经 `queueState` 属主投影（QM 事件流无位置心跳，纯事件
     * 源会把进度条钉死在最近事件位）。durationMs 走事件源（timeline 变更
     * 即刷新，比轮询更即时）。
     *
     * 属主判定在**投影期**（`pollSampleOwned` 单件证复用）：样本自带
     * `ownerQueueId` 与本投影所见最新 `queueState` 快照的
     * `qs.current.queueId` 逐帧比对——owned 透传、misowned 投影 (0,0)。
     * 投影时翻转即收口：`queueState` 新快照送达本投影时陈旧样本即判
     * misowned（无 watcher/异步窗，R2-01）；无第二写者，
     * 新属主首个有效样本不被擦（R2-02）。`queueState` 每次发射都重投影
     *（items/元数据变更触发 combine）——零增量 `copy` 由 StateFlow 等值
     * 抑制兜底，成本同原双源形。
     *
     * 原子性边界（R3-01）：合流保证**本帧内**位置/缓冲与基准戳
     * `progressOwnerQueueId`（投影所见的 `qs.current.queueId`）同源一致；
     * 但 item（`queueState.current`）与进度（`playback`）仍分属两条独立
     * 发布的流——`queueState` 先翻 B 而 `playback` 尚滞留 A 投影值的
     * (B, A旧位) 混配窗在**渲染期**闭环：渲染 item+进度配对的每个消费点
     * 末道比对 `progressOwnerQueueId == item.queueId`，不符显 0
     *（MiniPlayer/PlayerScreen/LyricsScreen/LyricsViewModel 统一形）。
     */
    val playback: StateFlow<PlaybackUiState> =
        combine(queueManager.playback, queueManager.queueState, _poll) { e, qs, p ->
            val ownerQid = qs.current?.queueId
            if (pollSampleOwned(qs, p.ownerQueueId)) {
                e.copy(
                    positionMs = p.positionMs,
                    bufferedMs = p.bufferedMs,
                    progressOwnerQueueId = ownerQid,
                )
            } else {
                e.copy(
                    positionMs = 0,
                    bufferedMs = 0,
                    progressOwnerQueueId = ownerQid,
                )
            }
        }.stateIn(scope, SharingStarted.Eagerly, PlaybackUiState.IDLE)

    /** 队列唯一事实源（§9.1，透传 QueueManager.queueState） */
    val queueState: StateFlow<QueueState> = queueManager.queueState

    init {
        // P2：QueueManager 未挂接期命令的拉起钩——两端同形收口 [onPlayerActivator]
        //（幂等；命令记账已落 QueueManager，平台侧拉起容错各自内置不抛出）
        queueManager.playerActivator = { onPlayerActivator() }
    }

    // ── 平台缝 ──

    /**
     * 命令路径先行的「播放器/服务已拉起」保证（幂等、容错内置不抛出）。
     * android=ensureController（buildAsync 触发 service onCreate→attachPlayer
     * 回放记账意图）；iOS=ensurePlayerAttached（`host.attachPlayer` 幂等短路）。
     */
    protected open fun ensureServiceUp() {}

    /**
     * suspend 命令体的线程收口。android 默认直调（`ensureController` 内部按需
     * 跳主线程，`QueueManager` 非挂起面约定主线程由调用点/服务线程满足）；
     * iOS 覆写 `withContext(Dispatchers.Main)`（AVPlayer/IosQueuePlayer 无内建
     * 线程编排——suspend 委托统一显式落主线程，对任意调用方 dispatcher 安全）。
     */
    protected open suspend fun <T> onPlayerThread(block: suspend () -> T): T = block()

    /**
     * 非挂起面（[clearError]）的线程收口。android 默认直调；iOS 覆写
     * `NSThread.isMainThread` 判定——主线程直调、异线 `scope.launch(Main)` 派回
     *（非挂起函数无法挂起换线程）。
     */
    protected open fun runOnPlayerThread(block: () -> Unit) {
        block()
    }

    /**
     * `queueManager.playerActivator` 拉起钩实现——默认 `ensureServiceUp` 直调
     *（android：ensureController 内部已按需跳主线程）；iOS 覆写
     * `scope.launch(Dispatchers.Main){ensurePlayerAttached()}`（attach 须主线程，
     * 拉起钩同步回打命令线程须派回）。
     */
    protected open fun onPlayerActivator() = ensureServiceUp()

    /**
     * `playQueue` 前奏钩——iOS=ensurePlayerAttached（attach 先于记账等价 android
     * 「连接→service onCreate→attachPlayer」）；android 保持 no-op：拉起走
     * `QueueManager.playQueue` 内部 `requestPlayer→playerActivator` 链，先行
     * `ensureController` 会把 buildAsync 提前到记账之前（命令序/连接计数漂移）。
     */
    protected open fun beforePlayQueue() {}

    /**
     * `playQueue` 尾步钩——android=`awaitController()` 超时/失败抛显式异常
     *（意图已落定，runCatching 调用点可 notice；服务后至亦能回放）；iOS=
     * `prefetcher.start()`（幂等——队列新立后邻曲预热立即就位）。
     */
    protected open suspend fun afterPlayQueueEnqueued() {}

    /**
     * `_poll` 唯一写口：样本**原值+属主标签直写**——`ownerQueueId` 为读源
     * 自供的条目实例身份（`player.currentQueueId`——投影时归属判定所凭，
     * 非「采样时归属」承诺），负值钳零口径
     * 即沿；归属判定不在此——陈旧样本随 `queueState.current` 翻转由
     * [playback] 投影判据（`pollSampleOwned`）即时判 misowned 落 (0,0)，
     * 新曲真起播位即 0，闸即清值即正确占位（`QueueManager.snapshotPosition`
     * misowned → 0L 先例）；冻结/lastPositionMs 是旧曲位置残留新曲名下，
     * 即病灶本身。`bufferedMs` 与 `positionMs` 同一陈旧样本归属，同闸零成本。
     */
    protected fun emitPoll(positionMs: Long, bufferedMs: Long, ownerQueueId: Long?) {
        _poll.value = PollSample(
            positionMs.coerceAtLeast(0),
            bufferedMs.coerceAtLeast(0),
            ownerQueueId,
        )
    }

    protected fun isPositionPollingNeeded(): Boolean =
        isForeground.value &&
            (queueManager.playback.value.isPlaying || queueManager.playback.value.playingIntent)

    protected suspend fun awaitPositionPollingNeeded() {
        var sawBackground = !isForeground.value
        val pausedPosition = queueManager.playback.value.positionMs
        combine(isForeground, queueManager.playback) { fg, p ->
            if (!fg) sawBackground = true
            val active = p.isPlaying || p.playingIntent
            (fg && active) ||
                (fg && sawBackground) ||
                (fg && !active && p.positionMs != pausedPosition)
        }.first { it }
    }

    /**
     * 位置/缓冲心跳轮询主体——平台壳 init 轮询环调用：每 tick 读平台 player
     * 当前位置/缓冲 + 属主证据（[ownerQueueId] 由壳供给——android
     * `pollSampler` 经 `pollSampleOf` 采 `queueManager.player`，iOS 直供
     * `{ player.currentQueueId }`）经 [emitPoll] 喂 `_poll`，
     * 仅在前台且处于播放/起播态时按 [POSITION_POLL_MS] 轮询，暂停或退后台即挂起零唤醒。
     */
    protected suspend fun pollPositionHeartbeat(
        ownerQueueId: () -> Long?,
        readPosition: () -> Pair<Long, Long>,
    ) {
        while (currentCoroutineContext().isActive) {
            val (positionMs, bufferedMs) = readPosition()
            emitPoll(positionMs, bufferedMs, ownerQueueId())
            queueManager.onPositionHeartbeat()
            if (isPositionPollingNeeded()) {
                delay(POSITION_POLL_MS)
                if (isPositionPollingNeeded()) continue
            }
            awaitPositionPollingNeeded()
        }
    }

    // ── 命令门面（两端逐字同构段——线程收口→拉起→委派 QueueManager）──

    /**
     * 队列命令前先保证服务已拉起（android=连接→service onCreate→attachPlayer；
     * iOS=attach 幂等）。`open`：expect 面 `PlaybackController.playQueue` 带
     * `startIndex`/`order` 默认值——fake-override 落地不允许默认参数，两端壳
     * 各有一行 `actual override` 委托回本实现（默认值仍在 expect 声明处生效）。
     */
    open suspend fun playQueue(
        items: List<Track>,
        startIndex: Int,
        source: QueueSource,
        order: PlaybackOrder,
    ) {
        onPlayerThread {
            beforePlayQueue()
            queueManager.playQueue(tracks = items, startIndex = startIndex, source = source, order = order)
        }
        afterPlayQueueEnqueued()
    }

    suspend fun play() = onPlayerThread {
        ensureServiceUp()
        queueManager.play()
    }

    suspend fun pause() = onPlayerThread {
        ensureServiceUp()
        queueManager.pause()
    }

    suspend fun togglePlayPause() = onPlayerThread {
        ensureServiceUp()
        queueManager.togglePlayPause()
    }

    /**
     * R5-02 命令属主透传：[expectedQueueId] 为手势发起条目身份，随命令送抵
     * `QueueManager` 锁内变异点校验（条目已换即丢弃）；null = 无约束。
     * `open` + 本成员不挂默认值：expect 面 `seekTo` 带 `expectedQueueId = null`
     * 默认参数，actual 经显式 override 落地（`playQueue` 同先例）——actual
     * 函数（含其覆盖的基成员）一律不得携默认值，故默认值只存在 expect 声明。
     */
    open suspend fun seekTo(positionMs: Long, expectedQueueId: Long?) = onPlayerThread {
        ensureServiceUp()
        queueManager.seekTo(positionMs, expectedQueueId)
        val curQid = queueManager.queueState.value.current?.queueId
        if (curQid != null && (expectedQueueId == null || expectedQueueId == curQid)) {
            val prevPoll = _poll.value
            val buffered = if (prevPoll.ownerQueueId == curQid) prevPoll.bufferedMs else 0L
            emitPoll(positionMs.coerceAtLeast(0L), buffered, curQid)
        }
    }

    suspend fun seekToPosition(index: Int) = onPlayerThread {
        ensureServiceUp()
        queueManager.playAt(index)
    }

    /** 按 `queueId` 跳播（§9.3 QueueScreen 行点击）：落点在 QueueManager 锁内解析，防下标漂移 */
    suspend fun playAtQueueId(queueId: Long) = onPlayerThread {
        ensureServiceUp()
        queueManager.playAtQueueId(queueId)
    }

    suspend fun next() = onPlayerThread {
        ensureServiceUp()
        queueManager.skipToNext()
    }

    suspend fun previous() = onPlayerThread {
        ensureServiceUp()
        queueManager.skipToPrevious()
    }

    suspend fun skipByOffset(offset: Int) = onPlayerThread {
        ensureServiceUp()
        queueManager.skipByOffset(offset)
    }

    suspend fun toggleLoop() = onPlayerThread {
        ensureServiceUp()
        queueManager.toggleLoopMode()
    }

    suspend fun toggleShuffle() = onPlayerThread {
        ensureServiceUp()
        queueManager.togglePlaybackOrder()
    }

    /** 换源绑定变更→正播同曲重物化（门面收口：线程收口→委派 QueueManager）。
     *  无 ensureServiceUp——未拉起=无物化产物，attach 回放自会走新链；
     *  不为一次可能的 no-op 白拉起 service。 */
    suspend fun refreshStreamFor(trackId: String) = onPlayerThread {
        queueManager.refreshCurrentStream(trackId)
    }

    /** §8.2 倍速：生效于当前播放器 + 持久化（SettingsRepository 为 common 实现，双端同语义） */
    @OptIn(ExperimentalAtomicApi::class)
    suspend fun setSpeed(speed: Float) {
        val clamped = clampPlaybackSpeed(speed)
        val seq = speedWriteSeq.addAndFetch(1L)
        queueManager.beginSpeedWrite()
        try {
            onPlayerThread {
                if (speedWriteSeq.load() == seq) {
                    queueManager.setSpeed(clamped)
                }
            }
            speedPersistMutex.withLock {
                if (speedWriteSeq.load() == seq) {
                    withContext(NonCancellable) {
                        if (speedWriteSeq.load() == seq) {
                            settings.setPlaybackSpeed(clamped)
                        }
                    }
                }
            }
        } finally {
            queueManager.endSpeedWrite()
        }
    }

    /**
     * 归一化 player-media volume：先写 QueueManager 标量/挂接播放器，再串行/合并
     * 落盘到偏好（快速滚轮突发跳过已被覆盖的中间值，且在途期间通过
     * `beginVolumeWrite`/`endVolumeWrite` 屏蔽旧中间值回流导致实时音量回跳）。
     * 不 `ensureServiceUp`——detach 期音量是偏好/标量，下一次 attach 重放；
     * 不为一次音量调整单独拉起媒体服务。
     */
    @OptIn(ExperimentalAtomicApi::class)
    suspend fun setVolume(volume: Float) {
        val clamped = clampPlaybackVolume(volume)
        val seq = volumeWriteSeq.addAndFetch(1L)
        queueManager.beginVolumeWrite()
        try {
            onPlayerThread {
                if (volumeWriteSeq.load() == seq) {
                    queueManager.setVolume(clamped)
                }
            }
            volumePersistMutex.withLock {
                if (volumeWriteSeq.load() == seq) {
                    // 持久化落盘不因外层 UI 协程取消而半途中断（否则前序调用跳过写盘，
                    // observeSettingsVolume 会把已生效的音量回跳成旧偏好值）
                    withContext(NonCancellable) {
                        if (volumeWriteSeq.load() == seq) {
                            settings.setPlaybackVolume(clamped)
                        }
                    }
                }
            }
        } finally {
            queueManager.endVolumeWrite()
        }
    }

    /** 清错误出口：QueueManager 源（合一流的 error 字段由其镜像供——单清源即够） */
    fun clearError() {
        runOnPlayerThread { queueManager.clearPlaybackError() }
    }

    companion object {
        const val POSITION_POLL_MS = 500L
    }
}
