package io.github.aimkiray.meowsync.core.playback

/**
 * §9.1 播放 UI 状态。`playbackState` 取 `Player.STATE_*` 整值
 *（`QueuePlayer.STATE_*` 常量同值，JVM 侧可用后者断言）。
 */
data class PlaybackUiState(
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val playbackState: Int = QueuePlayer.STATE_IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    val speed: Float = 1f,
    /** 归一化 player-media 音量镜像（[0,1]，非硬件 stream volume） */
    val volume: Float = PLAYBACK_VOLUME_DEFAULT,
    val error: String? = null,
    /**
     * R3-01 投影基准戳——`positionMs`/`bufferedMs` 投影所见的
     * `queueState.current` 条目身份（`combine` 投影期盖印，`QueueItem.queueId`
     * 实例语义）。UI 从两条独立流取 item（`queueState`）与进度（`playback`），
     * 投影值异步更新 → 渲染「item+进度」配对的消费端末道比对
     * `progressOwnerQueueId == item.queueId`：不符即 queueState 已翻而本帧
     * playback 仍滞留旧投影（(B, A旧位) 混配窗）→ 进度显 0。IDLE 默认 null。
     */
    val progressOwnerQueueId: Long? = null,
    /**
     * 本拍 `playbackState == STATE_ENDED` 是否属失败派生（`QueuePlayer.endedIsFailure`
     * 透传镜像——android 恒 false；iOS 失败槽面供值）。UI 侧「自然播完」判定
     * （如 Cover Flow 嵌入播放的播完回退）据此区分失败≠播完，
     * 与 `QueueOps.clearsPlayIntentOnEnded` 同口径。
     */
    val endedIsFailure: Boolean = false,
) {
    companion object { val IDLE = PlaybackUiState() }
}

/**
 * P1 播放意图口径（图标「⏸=点下必 pause / ▶=点下必 play」与
 * `QueueManager.togglePlayPause` 同判据）：`playWhenReady` 为意图位——
 * 缓冲期 `isPlaying=false` 不再误判为暂停（死窗消除）；ENDED 态播放器
 * 残留 `pWR=true` 但已是播完事实，按非播放处理（media3
 * `shouldShowPlayButton` 同口径）。
 */
val PlaybackUiState.playingIntent: Boolean
    get() = playWhenReady && playbackState != QueuePlayer.STATE_ENDED

/** P3 缓冲期加载反馈位——`playbackState == STATE_BUFFERING` 时 UI 挂加载指示 */
val PlaybackUiState.buffering: Boolean
    get() = playbackState == QueuePlayer.STATE_BUFFERING
