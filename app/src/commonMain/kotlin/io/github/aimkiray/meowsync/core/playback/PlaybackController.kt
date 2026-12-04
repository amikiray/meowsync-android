package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.coroutines.flow.StateFlow

/**
 * §8.3 UI 侧门面（T6c KMP 化）：`MediaController` 异步接入（进程内直连
 * `MeowSyncPlaybackService`）+ `QueueManager` 透传。命令统一走 QueueManager
 *（唯一事实源）；P3 后 `playback` 为双源合流——意图/状态/错误来自
 * `QueueManager.playback` 事件镜像（即沿），position/buffered 来自
 * controller 500ms 轮询心跳（进度条/歌词行高亮数据源）。
 *
 * expect class 只声明 commonMain（feature 各 ViewModel / AppScaffold）用到的
 * 成员；两端 `actual class` 各继承 commonMain `PlaybackControllerCore`（P1 上提
 * 单源——命令门面/`playback` 合流/`queueState` 透传/`playerActivator` 接线），
 * expect 成员经继承的 fake-override 落地（`playQueue` 因带默认参数须显式
 * `actual override` 委托回 core）；android 壳另留 MediaController future/
 * 重连轮询执行体，iOS 壳留 attach/轮询执行体——平台缝见 core 类头。
 */
expect class PlaybackController {
    /** 播放态合一流（§8.3）：事件镜像意图/状态 + 轮询位置心跳——见类头 P3 注 */
    val playback: StateFlow<PlaybackUiState>

    /** 队列唯一事实源（§9.1，透传 QueueManager.queueState） */
    val queueState: StateFlow<QueueState>

    /**
     * suspend 声明评审（S-附属）：`togglePlayPause`/`next`/`previous`/`seekTo`/
     * `toggleLoop`/`toggleShuffle`/`play`/`pause` 的 suspend 保留——
     * android actual 实为同步直调（ensureController 非挂起 + QueueManager
     * 非挂起面），但 iOS actual 须经 `withContext(Dispatchers.Main)` 落
     * 播放器线程（IosQueuePlayer 无内建线程编排），去掉 suspend 会让
     * iOS 侧失去换线程收口。expect/actual 签名面保持一致，android 侧
     * suspend 为同构冗余（零开销），不再下钻非挂起化。
     */

    /** 队列命令前先保证服务已拉起（MediaController 连接 → service onCreate → attachPlayer） */
    suspend fun playQueue(
        items: List<Track>,
        startIndex: Int = 0,
        source: QueueSource,
        order: PlaybackOrder = PlaybackOrder.LINEAR,
    )

    suspend fun togglePlayPause()
    suspend fun next()
    suspend fun previous()
    /**
     * 条内 seek（R5-02：expectedQueueId = 手势发起条目身份，锁内变异点校验；
     * 默认值只在 expect 侧——两端 `actual override` 委托行签名不带默认值，
     * `playQueue` 同先例）
     */
    suspend fun seekTo(positionMs: Long, expectedQueueId: Long? = null)
    suspend fun toggleLoop()
    suspend fun toggleShuffle()

    /** 换源绑定变更→正播同曲保位保态重物化（非正播同曲/未挂接 no-op，§5 重解析链门面） */
    suspend fun refreshStreamFor(trackId: String)

    /** §8.2 倍速：生效于当前播放器 + 持久化 DataStore */
    suspend fun setSpeed(speed: Float)

    /** 归一化 player-media volume（0–1）：生效于当前/下次挂接播放器 + 持久化 DataStore */
    suspend fun setVolume(volume: Float)

    /** §8.8 清错误出口（AppScaffold 全局 snackbar 消费后双清源） */
    fun clearError()
}
