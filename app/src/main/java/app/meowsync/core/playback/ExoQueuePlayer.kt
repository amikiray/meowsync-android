package app.meowsync.core.playback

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
        player.play()
    }
    override fun pause() = player.pause()
    override fun stop() = player.stop()
}
