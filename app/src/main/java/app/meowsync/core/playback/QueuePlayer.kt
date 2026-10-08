package app.meowsync.core.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer

/**
 * §15/§9.3 `QueuePlayer`——ExoPlayer 薄封装可替身接口。
 * `QueueManager` 的可测逻辑只依赖此口（纯 Kotlin），单测用 `FakeQueuePlayer`；
 * 生产实现 `ExoQueuePlayer` 把 `QueueItem` 经 `MediaItemMapper` 转 `MediaItem`。
 *
 * 线程约定：所有方法须在播放器应用线程（主线程）调用——ExoPlayer 校验应用 looper。
 */
interface QueuePlayer {
    var listener: QueuePlayerListener?

    val currentIndex: Int          // == QueueState.currentIndex（单一索引空间 §9.2）
    val positionMs: Long           // 当前播放位置（负值/未知归一为 0）
    val durationMs: Long           // 当前曲长（TIME_UNSET 归一为 0）
    val bufferedPositionMs: Long
    val playbackState: Int         // Player.STATE_*
    val isPlaying: Boolean
    val playWhenReady: Boolean
    val speed: Float
    var repeatMode: Int            // Player.REPEAT_MODE_*

    fun setQueue(items: List<QueueItem>, startIndex: Int, startPositionMs: Long)
    fun insertItems(index: Int, items: List<QueueItem>)
    fun removeItems(fromIndex: Int, count: Int)
    fun moveItem(fromIndex: Int, toIndex: Int)
    fun seekToIndex(index: Int, positionMs: Long)
    fun seekToPosition(positionMs: Long)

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
        const val REPEAT_ALL = 1
        const val REPEAT_ONE = 2
    }
}

/**
 * 播放器→`QueueManager` 事件口：
 * - `onItemTransition`：currentMediaItemIndex 回写（外部拖动/自动连播都走此通道，§9.4）
 * - `onStateChanged`：timeline/playstate/isPlaying/seek 后——驱动 playback 流与快照防抖
 */
interface QueuePlayerListener {
    fun onItemTransition(newIndex: Int)
    fun onStateChanged()
}

/** `QueuePlayer` 的 ExoPlayer 实现——MediaItem 转换委托 `MediaItemMapper`。 */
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
