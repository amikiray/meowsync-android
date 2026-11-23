package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive

/**
 * §8.3 UI 侧门面的**公共骨架**——两端 `PlaybackController` actual 的
 * 命令门面/状态合流部分（P1 上提，原 android/ios 两端各一份同构实现
 * 合并为单源，`PrefetcherCore` 同范式）。
 *
 * 本核单源化内容（原两端逐字/同构段）：
 * - `_poll` 500ms 轮询心跳 + [playback] 双源合流（意图/状态/错误取
 *   `queueManager.playback` 事件镜像即沿；`positionMs`/`bufferedMs` 取轮询
 *   心跳——QM 事件流无位置心跳，纯事件源会把进度条钉死在最近事件位）；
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
) {

    /**
     * 500ms 轮询心跳——只喂位置/缓冲位（事件源无位置心跳），其余字段由事件
     * 镜像供。**private + [emitPoll] 唯一写口**：属主闸把第二写路径（android
     * 内环原直写绕过共享心跳——切歌窗闪旧曲位置病灶）结构性收编，未来写
     * 路径被编译期强制走 `emitPoll`。
     */
    private val _poll = MutableStateFlow(PlaybackUiState.IDLE)

    /**
     * P3 双源合一：意图/状态/错误取 `queueManager.playback` 事件镜像（即沿——
     * 播放键图标与缓冲态零轮询延迟）；`positionMs`/`bufferedMs` 取 [_poll]
     * 500ms 心跳（QM 事件流无位置心跳，纯事件源会把进度条钉死在最近事件位）。
     * durationMs 走事件源（timeline 变更即刷新，比轮询更即时）。
     */
    val playback: StateFlow<PlaybackUiState> =
        combine(queueManager.playback, _poll) { e, p ->
            e.copy(positionMs = p.positionMs, bufferedMs = p.bufferedMs)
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
     * `_poll` 唯一写口 + 属主闸：`owned` → 读值钳 0（原负值钳零语义）；
     * `misowned` → (0,0)——切歌窗内镜像滞后读出的旧曲位置/缓冲不得盖到
     * 新曲名下（misowned 恒指向「样本陈旧」——反向窗结构性缺席：android
     * attached 只经 `onItemTransition` 推进 current，镜像严格滞后不领先；
     * iOS `activate` 先翻 logicalIndex 再同步 transition，主线程无插缝）。
     * 取值口径先例：`QueueManager.snapshotPosition` misowned → 0L——新曲
     * 真起播位即 0，闸即清值即正确占位；冻结/lastPositionMs 是旧曲位置
     * 残留新曲名下，即病灶本身。`bufferedMs` 与 `positionMs` 同一陈旧样本
     * 归属，同闸零成本。
     */
    protected fun emitPoll(positionMs: Long, bufferedMs: Long, owned: Boolean) {
        _poll.value = _poll.value.copy(
            positionMs = if (owned) positionMs.coerceAtLeast(0) else 0,
            bufferedMs = if (owned) bufferedMs.coerceAtLeast(0) else 0,
        )
    }

    /**
     * 位置/缓冲心跳轮询主体——平台壳 init 轮询环调用：每 tick 读平台 player
     * 当前位置/缓冲经 [emitPoll] 喂 `_poll`（属主判定 [isOwned] 由壳供给——
     * android 走索引+mediaId 双件证 `pollSampleOwned`，iOS 直证
     * `player.currentQueueId == queueState.current.queueId`），
     * [POSITION_POLL_MS] 节拍；协作取消经 `delay`（调用协程 isActive 门）。
     */
    protected suspend fun pollPositionHeartbeat(
        isOwned: () -> Boolean,
        readPosition: () -> Pair<Long, Long>,
    ) {
        while (currentCoroutineContext().isActive) {
            val (positionMs, bufferedMs) = readPosition()
            emitPoll(positionMs, bufferedMs, isOwned())
            queueManager.onPositionHeartbeat()
            delay(POSITION_POLL_MS)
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

    suspend fun seekTo(positionMs: Long) = onPlayerThread {
        ensureServiceUp()
        queueManager.seekTo(positionMs)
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
    suspend fun setSpeed(speed: Float) {
        onPlayerThread { queueManager.setSpeed(speed) }
        settings.setPlaybackSpeed(speed)
    }

    /** 清错误出口：QueueManager 源（合一流的 error 字段由其镜像供——单清源即够） */
    fun clearError() {
        runOnPlayerThread { queueManager.clearPlaybackError() }
    }

    companion object {
        const val POSITION_POLL_MS = 500L
    }
}
