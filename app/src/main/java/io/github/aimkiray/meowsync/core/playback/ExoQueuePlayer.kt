package io.github.aimkiray.meowsync.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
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

    /** customCacheKey 轮换序号：单调递增 → 与槽内既有键恒异（含上次轮换产物），
     *  防第二次刷新因键相等回落 canUpdate 快路 */
    private var refreshSerial = 0

    /** 刷新窗内事件闸（>0 生效）：refreshItem 物化序列自产事件（transition/位置跳变/
     *  pwr 边沿）不属外部事实——窗内吞掉，防对 QueueManager 漏异下标 transition
     * （REPEAT_ONE 掩蔽特例）与 pwr 双回写（F-03）；事件同线程同步域，
     *  try/finally 保证异常路径亦复位 */
    private var refreshDepth = 0

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            if (refreshDepth > 0) return
            listener?.onItemTransition(player.currentMediaItemIndex)
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (refreshDepth == 0 && events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) &&
                player.playbackState == Player.STATE_READY
            ) listener?.onStateChanged()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (refreshDepth > 0) return
            listener?.onStateChanged()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (refreshDepth > 0) return
            listener?.onStateChanged()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (refreshDepth > 0) return
            listener?.onStateChanged()
        }

        // 外部控制（通知栏暂停/音频焦点丢失/蓝牙断开）经 session 改 playWhenReady
        // → 上抛 QueueManager 回写 shouldBePlaying（意图漂移修复）；命令路径
        // play()/pause() 同样过本事件但回写同值，幂等
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (refreshDepth > 0) return
            listener?.onPlayWhenReadyChanged(playWhenReady)
            listener?.onStateChanged()
        }

        // B3 回写链：外部控制器（含循环钮/Automotive/Wear 直调 setRepeatMode）
        // 改 repeatMode → 上抛 QueueManager 回写 loopMode 镜像+偏好写穿；
        // QM 命令路径（setLoopMode/attach/refreshPlayback 重断言）写出的
        // 同值变更经镜像同值守卫幂等吸收——零成本无环
        override fun onRepeatModeChanged(repeatMode: Int) {
            if (refreshDepth > 0) return
            listener?.onRepeatModeChanged(repeatMode)
        }

        // player-media volume 边沿上抛 QM 镜像回写；命令路径同值事件由 QM 吸收
        override fun onVolumeChanged(volume: Float) {
            if (refreshDepth > 0) return
            listener?.onVolumeChanged(volume)
        }

        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
            if (refreshDepth > 0) return
            syncAudioOffloadForSpeed(playbackParameters.speed)
            listener?.onStateChanged()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (refreshDepth > 0) return
            listener?.onStateChanged()
        }
    }

    init {
        syncAudioOffloadForSpeed(player.playbackParameters.speed)
        player.addListener(playerListener)
    }

    override val currentQueueId: Long? get() = player.currentMediaItem?.localConfiguration?.tag as? Long
    override val currentIndex: Int get() = player.currentMediaItemIndex
    override val positionMs: Long get() = player.currentPosition.coerceAtLeast(0L)
    override val durationMs: Long get() = player.duration.takeIf { it > 0 } ?: 0L
    override val bufferedPositionMs: Long get() = player.bufferedPosition.coerceAtLeast(0L)
    override val playbackState: Int get() = player.playbackState
    override val isPlaying: Boolean get() = player.isPlaying
    override val playWhenReady: Boolean get() = player.playWhenReady
    override val speed: Float get() = player.playbackParameters.speed
    override var volume: Float
        get() = player.volume
        set(value) {
            player.volume = value.coerceIn(PLAYBACK_VOLUME_MIN, PLAYBACK_VOLUME_MAX)
        }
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
            items.map { mapper.toMediaItem(it.track, it.queueId) },
            index,
            startPositionMs,
        )
        // 换队列即加载：prepare 不含播放语义；空列跳过（空 timeline 会置 ENDED），非 IDLE 为 no-op
        if (items.isNotEmpty()) player.prepare()
    }

    override fun insertItems(index: Int, items: List<QueueItem>) {
        player.addMediaItems(index, items.map { mapper.toMediaItem(it.track, it.queueId) })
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
        // Error recovery (e.g. noteFailureAndSkip) leaves ExoPlayer in STATE_IDLE with
        // playWhenReady=true; seekTo alone never exits STATE_IDLE, so prepare() is required.
        if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
            player.prepare()
        }
    }

    override fun seekToPosition(positionMs: Long) {
        player.seekTo(positionMs)
    }

    /**
     * 换源重物化（§5.2）：同 `meowsync://resolve/<id>` MediaItem 入替当前槽——
     * 物化产物换的是底层 MediaSource 而非 MediaItem：source 重建即重走
     * `ResolvingDataSource.open`→`resolver.resolve`（正缓存已被调用方逐出，
     * 重打吃新绑定）。
     *
     * media3 1.8.0 实测（F-01 根因）：`replaceMediaItem` 先逐槽跑
     * `MediaSource.canUpdateMediaItem`——ProgressiveMediaSource 仅比 uri/
     * imageDurationMs/customCacheKey 三项，同 instance 恒真 → 落「原位字段写」
     * 快路（updateMediaItem 只赋 mediaItem 字段，MediaSource/MediaPeriod 不重建、
     * resolve 不重打——旧实现空转正缘于此）。故每刷轮换 customCacheKey（三比对项
     * 唯一可控字段）判 false，落慢路原子重建：内部先 add(endIndex) 再
     * remove(start,end) 单次 updatePlaybackInfo 出结果——对外零队列位移、
     * 其余槽物化不动，新 MediaSourceHolder/uid/MediaPeriod 换出旧流。
     * customCacheKey 仅落 `DataSpec.key`——本仓数据源链（Resolving→Default→
     * OkHttp）无 CacheDataSource，key 为死字段零副作用；URI 原样仍以
     * meowsync://resolve/<id> 入 resolver。引入缓存层时需联动评估（见风险节）。
     *
     * 位置/意图还原：掩蔽位即队列位——OFF/ALL 经 resolveSubsequentPeriod 落回
     * 刚插入的替身（REPEAT_ONE 同窗自环无解特例掩蔽至窗首、seekTo 归位顺带拉回
     * current）；物化前现位直送 seekTo 归位；playWhenReady 先掐灭后还原防重建
     * 间隙发声（同值早退零事件，仅边沿发——pwr 双回写与全部自产事件已由
     * refreshDepth 闸窗内吞净，QueueManager 仅见 tail 重断言后的稳态；
     * 「不得对异下标发 transition」在 REPEAT_ONE 掩蔽特例下亦恒立）。
     * 非 current 项 no-op（F-01 免疫面）：占位 meowsync:// URI 下次切到该位才
     * 落数据流、新 resolve 天然入队（切位当步 cache evict 已逐出缓存项）——
     * 任何物化操作皆多打一次 resolve 纯浪费，故仅 current 槽处理。
     */
    @OptIn(UnstableApi::class)  // setCustomCacheKey 属 media3 unstable 面
    override fun refreshItem(index: Int) {
        if (index != player.currentMediaItemIndex || index !in 0 until player.mediaItemCount) return
        // customCacheKey 轮换——「同 URI 不同 item」：三比对项中唯一可控字段；
        // 单调序号对槽内既有键恒异 → canUpdateMediaItem 判 false → 慢路原子重建
        val mediaItem = player.getMediaItemAt(index).buildUpon()
            .setCustomCacheKey("meowsync-refresh-${++refreshSerial}")
            .build()
        val pos = player.currentPosition.coerceAtLeast(0L)
        val pwr = player.playWhenReady
        refreshDepth++
        try {
            player.playWhenReady = false
            player.replaceMediaItem(index, mediaItem)
            // REPEAT_ONE 特例：掩蔽曾瞬落窗首（内部线程或对窗首项白打一次
            // resolve，有界单次）——seekTo 归位顺带拉回 current
            player.seekTo(index, pos)
            if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            player.playWhenReady = pwr
        } finally {
            refreshDepth--
        }
    }

    override fun seekCurrentToEnd() {
        // §9.4 Finamp 同款 hack；若播放器已因错误处于 STATE_IDLE，seekTo 不会进入 STATE_ENDED，
        // 直接清 playWhenReady 触发意图收口避免 UI 卡在播放态。
        if (player.playbackState == Player.STATE_IDLE) {
            player.playWhenReady = false
            return
        }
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
        // Media3 1.8.0 Audio Offload with isSpeedChangeSupportRequired=false does not inspect
        // playbackParameters.speed during track selection or renderer bypass, so DefaultAudioSink
        // resets playbackParameters to 1.0x in OUTPUT_MODE_OFFLOAD. Disable offload whenever
        // speed != 1.0f so software SonicAudioProcessor applies the requested speed.
        syncAudioOffloadForSpeed(speed)
        player.setPlaybackSpeed(speed)
    }

    @OptIn(UnstableApi::class)
    private fun syncAudioOffloadForSpeed(speed: Float) {
        val desiredMode = if (speed == 1.0f) {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        } else {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        }
        val current = player.trackSelectionParameters.audioOffloadPreferences
        if (current.audioOffloadMode == desiredMode &&
            !current.isGaplessSupportRequired &&
            !current.isSpeedChangeSupportRequired
        ) {
            return
        }
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setAudioOffloadPreferences(
                TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(desiredMode)
                    .setIsGaplessSupportRequired(false)
                    .setIsSpeedChangeSupportRequired(false)
                    .build(),
            )
            .build()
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
