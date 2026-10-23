package io.github.aimkiray.meowsync.core.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer

/**
 * `QueuePlayer`（commonMain 纯接口）的 ExoPlayer 实现——MediaItem 转换委托 `MediaItemMapper`。
 * 自 QueuePlayer.kt 拆出：接口上 common，实现留 androidMain。
 */
class ExoQueuePlayer(
    private val player: ExoPlayer,
    private val mapper: MediaItemMapper,
) : QueuePlayer {

    @Volatile
    override var listener: QueuePlayerListener? = null

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            listener?.onItemTransition(player.currentMediaItemIndex)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            listener?.onStateChanged()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            listener?.onStateChanged()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            listener?.onStateChanged()
        }

        // 外部控制（通知栏暂停/音频焦点丢失/蓝牙断开）经 session 改 playWhenReady
        // → 上抛 QueueManager 回写 shouldBePlaying（意图漂移修复）；命令路径
        // play()/pause() 同样过本事件但回写同值，幂等
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            listener?.onPlayWhenReadyChanged(playWhenReady)
            listener?.onStateChanged()
        }

        // B3 回写链：外部控制器（含循环钮/Automotive/Wear 直调 setRepeatMode）
        // 改 repeatMode → 上抛 QueueManager 回写 loopMode 镜像+偏好写穿；
        // QM 命令路径（setLoopMode/attach/refreshPlayback 重断言）写出的
        // 同值变更经镜像同值守卫幂等吸收——零成本无环
        override fun onRepeatModeChanged(repeatMode: Int) {
            listener?.onRepeatModeChanged(repeatMode)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            listener?.onStateChanged()
        }
    }

    init {
        player.addListener(playerListener)
    }

    override val currentIndex: Int get() = player.currentMediaItemIndex
    override val positionMs: Long get() = player.currentPosition.coerceAtLeast(0L)
    override val durationMs: Long get() = player.duration.takeIf { it > 0 } ?: 0L
    override val bufferedPositionMs: Long get() = player.bufferedPosition.coerceAtLeast(0L)
    override val playbackState: Int get() = player.playbackState
    override val isPlaying: Boolean get() = player.isPlaying
    override val playWhenReady: Boolean get() = player.playWhenReady
    override val speed: Float get() = player.playbackParameters.speed
    override var repeatMode: Int
        get() = player.repeatMode
        set(value) {
            player.repeatMode = value
        }

    override fun setQueue(items: List<QueueItem>, startIndex: Int, startPositionMs: Long) {
        // startIndex 双侧夹取（QueueManager 侧已先行夹取，此为播放器兜底）——
        // 越界上界会抛 IllegalSeekPositionException；空列须传 INDEX_UNSET
        val index = if (items.isEmpty()) C.INDEX_UNSET else startIndex.coerceIn(0, items.size - 1)
        player.setMediaItems(
            items.map { mapper.toMediaItem(it.track) },
            index,
            startPositionMs,
        )
        // 换队列即加载：prepare 不含播放语义；空列跳过（空 timeline 会置 ENDED），非 IDLE 为 no-op
        if (items.isNotEmpty()) player.prepare()
    }

    override fun insertItems(index: Int, items: List<QueueItem>) {
        player.addMediaItems(index, items.map { mapper.toMediaItem(it.track) })
    }

    override fun removeItems(fromIndex: Int, count: Int) {
        if (count <= 0) return
        player.removeMediaItems(fromIndex, fromIndex + count)
    }

    override fun moveItem(fromIndex: Int, toIndex: Int) {
        player.moveMediaItem(fromIndex, toIndex)
    }

    override fun seekToIndex(index: Int, positionMs: Long) {
        player.seekTo(index, positionMs)
    }

    override fun seekToPosition(positionMs: Long) {
        player.seekTo(positionMs)
    }

    /**
     * 换源重物化（§5.2）：同 `meowsync://resolve/<id>` MediaItem 入替当前槽——
     * 物化产物换的是底层 MediaSource 而非 MediaItem：新 MediaSource 重建即重走
     * `ResolvingDataSource.open`→`resolver.resolve`（正缓存已被调用方逐出，
     * 重打吃新绑定）。replace 对 current 项位置归默认位——`seekTo` 归位 +
     * `playWhenReady` 先掐灭后还原（晋位间隙不发声、意图序列尾复原）。
     * 非 current 项 no-op（F-01 免疫面）：槽内无已物化终链可清——MediaItem
     * 只携带 `meowsync://resolve/<id>` 懒解析占位 URI，每次 activate/open
     * 都重走 `ResolvingDataSource.open` 自解析，天然吃新绑（与 iOS 槽缓存
     * 滞留 `AVPlayerItem` 的模型不同——那边须显式清物化账）。
     */
    override fun refreshItem(index: Int) {
        if (index != player.currentMediaItemIndex || index !in 0 until player.mediaItemCount) return
        val mediaItem = player.getMediaItemAt(index)
        val pos = player.currentPosition.coerceAtLeast(0L)
        val pwr = player.playWhenReady
        player.playWhenReady = false
        player.replaceMediaItem(index, mediaItem)
        player.seekTo(index, pos)
        player.playWhenReady = pwr
    }

    override fun seekCurrentToEnd() {
        // §9.4 Finamp 同款 hack；曲长未知时 seek 到窗口末（ExoPlayer 侧夹取/判负兜底）
        runCatching {
            val duration = player.duration
            if (duration > 0 && duration != C.TIME_UNSET) {
                player.seekTo(duration)
            } else {
                player.seekTo(player.currentMediaItemIndex, Long.MAX_VALUE)
            }
        }
    }

    override fun clear() {
        player.clearMediaItems()
    }

    override fun setSpeed(speed: Float) {
        player.setPlaybackSpeed(speed)
    }

    override fun play() {
        // IDLE 兜备：items 经 insertItems 进未备播放器（清后追加/挂接期插队）时补备，已备则短路
        if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
        // ENDED 复活：media3 `play()` ≡ setPlayWhenReady(true)，ENDED 态不出——
        // B1 产品决策=回队首重播（非 media3 默认的当前项重播）——回落点由
        // common `QueueOps.endedReplayIndex` 单源裁决（iOS `activate(0,0)` 与
        // QueueManager 命令路径的 seekToIndex 前置同口径）；本支防直调漏网
        QueueOps.endedReplayIndex(
            replayAllowed = player.playbackState == Player.STATE_ENDED,
            hasCurrent = player.mediaItemCount > 0,
        )?.let { player.seekTo(it, 0) }
        player.play()
    }
    override fun pause() = player.pause()
    override fun stop() = player.stop()
}
