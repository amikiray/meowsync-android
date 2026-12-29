package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSThread

/**
 * §8.3 UI 侧门面（iOS actual，W2a 真实现）——Android 对照物是
 * `MediaController` 异步接入 `MeowSyncPlaybackService`；iOS 无 IPC/服务边界，
 * 「拉起服务」语义退化为 `IosPlaybackHost.attachPlayer(IosQueuePlayer)`
 * 幂等调用（激活 AVAudioSession + 锁屏桥 + 快照恢复）。
 *
 * 命令统一走 `QueueManager`（唯一事实源）；`playback` 双源合流与
 * `queueState` 透传已入 commonMain `PlaybackControllerCore` 单源（P1 上提，
 * 与 android actual 逐字同构）；本壳只留 iOS 执行体——`IosQueuePlayer`
 * 500ms 轮询心跳源（进度条/歌词行高亮数据源）与四个平台缝实现。
 *
 * 线程约定：`QueuePlayer` 属性读与 `host.attachPlayer` 须主线程——轮询/
 * attach/命令体均显式 `Dispatchers.Main` 收口（注入 [scope] 为 app 级
 * Default，与 android 同口径）。
 */
actual class PlaybackController(
    queueManager: QueueManager,
    settings: SettingsRepository,
    private val prefetcher: StreamPrefetcher,
    scope: CoroutineScope,
    private val player: IosQueuePlayer,
    private val host: IosPlaybackHost,
    isForeground: StateFlow<Boolean> = MutableStateFlow(true),
) : PlaybackControllerCore(queueManager, settings, scope, isForeground) {

    init {
        // 独立于 prefetcher.start() 在后台 scope 启动 resolver 配置变更观察（幂等）
        prefetcher.ensureObservingConfiguration()
        // 前台→后台切入时落盘一次当前播放位置（对拍 Android MeowSyncApp.onActivityStopped；
        // pollPositionHeartbeat 在后台静默挂起，不再做 60s 定期位点检查点）
        scope.launch(Dispatchers.Main.immediate) {
            var wasForeground = isForeground.value
            isForeground.collect { fg ->
                if (wasForeground && !fg) {
                    if (queueManager.queueState.value.current != null &&
                        (queueManager.playback.value.isPlaying || queueManager.playback.value.playingIntent)
                    ) {
                        runCatching { queueManager.persistSnapshot() }
                    }
                }
                wasForeground = fg
            }
        }
        // 等价 android `awaitController()` 的 service 拉起语义：attach（幂等）
        // → 邻曲首字节预热（幂等）→ 500ms 轮询喂 playback 流
        scope.launch(Dispatchers.Main) {
            ensurePlayerAttached()
            prefetcher.start(player.mediaResolution)
            // 属主证据：iOS 原生口径即 queueId（无索引换形必要）——样本
            // 携 `player.currentQueueId` 原样上行，归属判定在 playback
            // 投影期对 queueState.current 逐帧裁决（positionMs getter 已
            // 含归属口径——pendingSeek 供给期 queueId 已翻 → owned →
            // 值透传；loadedSeek 于 unloadCurrentItem 清）
            pollPositionHeartbeat(
                ownerQueueId = { player.currentQueueId },
            ) { player.positionMs to player.bufferedPositionMs }
        }
    }

    /**
     * expect 面默认参数挂接——`PlaybackControllerCore.playQueue` 的
     * fake-override 不能携带默认值（默认值在 expect 声明处生效），
     * 这里 `actual override` 一行委托回 core 实现。
     */
    actual override suspend fun playQueue(
        items: List<Track>,
        startIndex: Int,
        source: QueueSource,
        order: PlaybackOrder,
    ) = super.playQueue(items, startIndex, source, order)

    /**
     * 同 `playQueue`——expect 面默认参数挂接（fake-override 不能携带默认值，
     * `expectedQueueId` 的默认 null 在 expect 声明处生效），一行委托回 core。
     */
    actual override suspend fun seekTo(positionMs: Long, expectedQueueId: Long?) =
        super.seekTo(positionMs, expectedQueueId)

    /**
     * `awaitController` 的 iOS 等价——`ensureServiceUp` 缝实现：`host.attachPlayer`
     * 幂等拉起（重复 attach 由 `host.player` 同例判定短路——QueueManager.attachPlayer
     * 重放队列会打断在播，不可裸重入；host 生命周期钩子另有 teardown 场景时再 attach）。
     *
     * 容错口径对齐 android `ensureController`（buildAsync 失败 Log.w 后照常
     * 返回——命令记账已落 QueueManager，服务后至回放）：attach 挂接链任一
     * 步抛错只留日志，`host.player` 保持 null，下条命令自然重试——不穿出
     * 打断调用方的命令语义，也不留半装登记面（attachPlayer 内部收尾才登记）。
     */
    private fun ensurePlayerAttached() {
        if (host.player === player) return
        runCatching { host.attachPlayer(player) }
            .onFailure { platformLogWarn(TAG, "attachPlayer 拉起失败", it) }
    }

    override fun ensureServiceUp() = ensurePlayerAttached()

    /**
     * `QueuePlayer`/QueueManager 非挂起面与 `host.attachPlayer` 皆要求主线程
     * （QueuePlayer.kt:13；android 侧靠 ViewModel 主线程调用点隐式满足，
     * ExoPlayer 内部再做 looper 校验）。iOS `AVPlayer`/`IosQueuePlayer` 不
     * 自带线程编排——suspend 委托统一显式落 `Dispatchers.Main`，使本类对
     * 任意调用方 dispatcher（含 applicationScope 后台链）都安全。
     */
    override suspend fun <T> onPlayerThread(block: suspend () -> T): T =
        withContext(Dispatchers.Main) { block() }

    /**
     * 非挂起面（`clearError`）的线程收口：主线程直调；非挂起函数无法挂起
     * 换线程——后台调用点派回主线程执行。
     */
    override fun runOnPlayerThread(block: () -> Unit) {
        if (NSThread.isMainThread) {
            block()
        } else {
            scope.launch(Dispatchers.Main) { block() }
        }
    }

    /**
     * 拉起钩实现：attach 须主线程而拉起钩同步触发于命令线程，派主线程执行
     *（幂等；命令记账已落，attach 后回放；容错由 ensurePlayerAttached 内部
     * runCatching 收口，QM 调用点另有 runCatching 兜底）。
     */
    override fun onPlayerActivator() {
        scope.launch(Dispatchers.Main) { ensurePlayerAttached() }
    }

    /** 队列命令前先保证宿主已 attach（等价 android「连接→service onCreate→attachPlayer」） */
    override fun beforePlayQueue() = ensurePlayerAttached()

    /** 队列新立后邻曲预热立即就位（幂等） */
    override suspend fun afterPlayQueueEnqueued() {
        prefetcher.start(player.mediaResolution)
    }

    companion object {
        const val POSITION_POLL_MS = PlaybackControllerCore.POSITION_POLL_MS
        private const val TAG = "IosPlaybackController"
    }
}
