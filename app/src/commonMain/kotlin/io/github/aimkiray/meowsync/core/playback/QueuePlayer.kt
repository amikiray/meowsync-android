package io.github.aimkiray.meowsync.core.playback

/**
 * §15/§9.3 `QueuePlayer`——平台播放器薄封装可替身接口（纯 Kotlin，commonMain）。
 * `QueueManager` 的可测逻辑只依赖此口，单测用 `FakeQueuePlayer`；
 * Android 生产实现 `ExoQueuePlayer`（androidMain）把 `QueueItem` 经 `MediaItemMapper`
 * 转 `MediaItem`；iOS 侧由 AVPlayer actual 实现同一接口。
 *
 * 线程约定：所有方法须在播放器应用线程（主线程）调用——ExoPlayer 校验应用 looper。
 */
interface QueuePlayer {
    var listener: QueuePlayerListener?

    val currentQueueId: Long?      // position/state belong to this queue instance, not just this index
    val currentIndex: Int          // == QueueState.currentIndex（单一索引空间 §9.2）
    val positionMs: Long           // 当前播放位置（负值/未知归一为 0）
    val durationMs: Long           // 当前曲长（TIME_UNSET 归一为 0）
    val bufferedPositionMs: Long
    val playbackState: Int         // Player.STATE_*
    /**
     * 本拍 `playbackState == STATE_ENDED` 是否属**失败派生**（失败≠播完——
     * `QueueManager` ENDED 检出据此保留 `shouldBePlaying` 意图供 §8.8 退避
     * 重试/attach 回放裁定；实现侧的 ENDED 派生源与本位须同源，无独立记账）。
     * 默认 false——android media3 错误落 IDLE 不产 ENDED 派生；
     * iOS `IosQueuePlayer` 由 `slot.failed`/物化项 `status==Failed` 供值，
     * 但 `ended` 位结构性 ENDED（自然播完/队尾截断/`removeItems` 队尾夹位）
     * 恒排除失败派生（F-02）。
     */
    val endedIsFailure: Boolean get() = false
    val isPlaying: Boolean
    val playWhenReady: Boolean
    val speed: Float

    /**
     * 归一化 player-media 音量（非硬件 stream volume）——有效域 [0,1]；
     * 实现侧可钳制越界输入。持久化归 `SettingsRepository`/控制器命令链，
     * 播放器实现自身不落盘。
     */
    var volume: Float
    var repeatMode: Int            // Player.REPEAT_MODE_*

    fun setQueue(items: List<QueueItem>, startIndex: Int, startPositionMs: Long)
    fun insertItems(index: Int, items: List<QueueItem>)
    fun removeItems(fromIndex: Int, count: Int)
    fun moveItem(fromIndex: Int, toIndex: Int)
    fun seekToIndex(index: Int, positionMs: Long)
    fun seekToPosition(positionMs: Long)

    /**
     * 重物化 index 项的终链（换源绑定变更触发——懒解析重走 open/resolve 吃新绑定）。
     * 契约（按分支）：
     * - index==currentIndex：保位保态重物化——恢复原位 + 原 playWhenReady；
     *   不得改队列内容、不得对异下标发 transition。
     * - index!=currentIndex：**若该槽已物化，须清物化账**（iOS 槽缓存的
     *   `playerItem`/`terminalUri`/`linkHealed` 等）——不 activate、零播放扰动，
     *   下次激活自然重解吃新绑（F-01：槽位缓存跨切歌滞留旧终链，清账防
     *   「曾激活→切走→绑定→切回」整会话回放旧链）；实现无物化产物可清时
     *   可纯 no-op（ExoPlayer `meowsync://` URI 每次 open 自解析，无滞留面）。
     * 同步非挂起（平台物化序列，解析仍在既有异步边界内）。
     */
    fun refreshItem(index: Int)

    /** loop NONE 越界 hack：seek 到当前曲尾让播放器自然结束（§9.4 skipByOffset） */
    fun seekCurrentToEnd()

    fun clear()
    fun setSpeed(speed: Float)
    fun play()
    fun pause()
    fun stop()

    companion object {
        // 与 Player.STATE_* / Player.REPEAT_MODE_* 同值（编译期常量，JVM 可测）
        const val STATE_IDLE = 1
        const val STATE_BUFFERING = 2
        const val STATE_READY = 3
        const val STATE_ENDED = 4
        const val REPEAT_OFF = 0
        const val REPEAT_ONE = 1
        const val REPEAT_ALL = 2
    }
}

/**
 * 播放器→`QueueManager` 事件口：
 * - `onItemTransition`：currentMediaItemIndex 回写（外部拖动/自动连播都走此通道，§9.4）
 * - `onStateChanged`：timeline/playstate/isPlaying/seek 后——驱动 playback 流与快照防抖
 * - `onPlayWhenReadyChanged`：播放意图边沿（含外部控制改 pWR——通知栏暂停/
 *   音频焦点丢失/蓝牙断开）——`QueueManager` 据此回写 `shouldBePlaying` 记账，
 *   消「detach 后 attach 按陈旧意图回放」漂移；实现侧仅边沿触发（默认 no-op
 *   供无此事件的测试 listener 免改）。
 * - `onRepeatModeChanged`：repeatMode 边沿（B3 回写链——通知循环钮/其他
 *   控制器直写 `player.repeatMode` 不经 QM 镜像）——`QueueManager` 据此回写
 *   `queueState.loopMode` 镜像 + 偏好写穿；QM 命令路径写出的同值变更经
 *   镜像同值守卫幂等吸收。实现侧仅边沿触发（默认 no-op 免破旧 listener）。
 * - `onVolumeChanged`：player-media volume 边沿——外部控制器直写时回写
 *   `QueueManager` 音量镜像；QM 命令路径写出的同值变更由同值守卫吸收。
 */
interface QueuePlayerListener {
    fun onItemTransition(newIndex: Int)
    fun onStateChanged()
    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {}
    fun onRepeatModeChanged(mode: Int) {}
    fun onVolumeChanged(volume: Float) {}
}
