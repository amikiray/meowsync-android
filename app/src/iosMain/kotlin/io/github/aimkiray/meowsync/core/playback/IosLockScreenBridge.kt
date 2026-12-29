@file:OptIn(ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.util.coverUrl
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.*
import platform.MediaPlayer.*
import platform.UIKit.*

/**
 * §7.4 `IosLockScreenBridge`——锁屏/控制中心媒体面，对照 Android 由 media3
 * `MediaSession` 托管的 nowPlaying 元数据 + transport 控制（iOS 拆两件手工驱动）：
 *
 * - `MPNowPlayingInfoCenter`：title/artist/album/duration/elapsed/rate/artwork
 *   经 `QueueManager.queueState` + `playback` 两流推送；播放中另有 1s ticker
 *   续写 elapsed/rate（锁屏按 rate 本地插值，tick 仅纠漂——节拍对齐 Android
 *   `playback` 500ms 流渐进刷新语义，`POSITION_POLL_MS` 同源思想）。
 * - `MPRemoteCommandCenter`：play/pause/toggle/next/prev/changePlaybackPosition/
 *   changeRepeatMode(B3)/skipForward(30s)/skipBackward(10s)——前进/回退秒数对齐
 *   Android `PlaybackModule.setSeekBackIncrementMs(10_000)/setSeekForwardIncrementMs(30_000)`。
 * - `enabled` 按 `QueueState` 实时刷新（§7.4「按 QueuePlayer 状态刷新」落点）。
 *
 * 命令路由层选择：**直调 `QueueManager`**（唯一事实源）。Android
 * `PlaybackController` 的全部命令本就委派 `queueManager.*`（PlaybackController.kt
 * androidMain:102-119）；iOS actual 已是真实现（PlaybackController.ios.kt），
 * 其命令同样只委派 `queueManager.*`——桥直调即省一跳达同一事实源；而直控
 * `QueuePlayer` 会绕过 `QueueOps.skipTarget` 边界语义
 * （NONE 越界→seekCurrentToEnd、loop wrap）、`shouldBePlaying` 意图位与
 * 快照防抖持久化——三者都锁在 QueueManager 内。
 *
 * 线程约定：MPRemoteCommandCenter handler 由系统投递主 run loop，满足
 * QueueManager「非挂起 API 仅主线程」契约；suspend 命令（skipToNext/seekTo 等）
 * 统一 `scope.launch(Dispatchers.Main)`。
 *
 * 封面：F3 起本地 `.cover` 工件 `file://` URI 优先（`DownloadedCoverIndex`
 * 同步读表——对齐 android `MediaItemMapper` 本地居首链），缺席落回
 * `coverUrl(track, serverUrlProvider, px)`（commonMain 纯函数）远端 URL；
 * `artworkLoader` 由宿主注入——`file:` 在 loader 内直读（Ktor 无该协议面），
 * `/img-proxy` 与 `file_` `kind=cover` 是受门控 GET（spec §5.3 ImageLoader
 * 行），须走带凭据客户端；裸 loader 时公共 CDN 封面照常、门控封面优雅落空。
 */
class IosLockScreenBridge(
    private val queueManager: QueueManager,
    private val serverUrlProvider: ServerUrlProvider?,
    private val artworkLoader: suspend (url: String) -> ByteArray?,
    private val localCovers: DownloadedCoverIndex?,
    private val scope: CoroutineScope,
) {
    /** 已挂接的播放器——elapsed 轮询与 skip 夹取读实时位置/时长（应用线程语义） */
    private var player: QueuePlayer? = null

    private val collectJobs = mutableListOf<Job>()
    private var tickerJob: Job? = null
    private var artworkJob: Job? = null

    /** (command, opaqueTarget) 台账——release 时 removeTarget 反注册 */
    private val commandTargets = mutableListOf<Pair<MPRemoteCommand, Any>>()

    /**
     * 换曲/封面到案键 = (track.id, artworkUrl)。裸 id 键控会吞掉同 id 元数据
     * 跃迁：`PlayingTrackCoverHydrator` 回填封面走 `updateTrack` 就地修订
     *（id 不变），裸曲起播时 artworkJob 未起 → 愈后整曲无图；键含 URL 则
     * 封面到案（null→值/换源）在同曲播放期内即触发重载自愈。
     */
    private var lastArtworkKey: Pair<String, String?>? = null
    private var currentArtwork: MPMediaItemArtwork? = null

    /**
     * 最近一次 `pushNowPlaying` 推送元数据的属主条目（R4-04 存量缝隙收编：
     * 元数据由 queueState 收集器重建、elapsed 由 1s ticker 独立续写——ticker
     * 已在队列的节拍若抢在元数据重建前跑，会把 B elapsed 写进 A 元数据；
     * elapsed 写口一律先与 `player.currentQueueId` 配对本戳再落笔
     *（判据件 `QueueBookkeeping.lockScreenOwnerMatched`/`lockScreenElapsedSeconds`，
     * commonTest 已钉），`release()` 清 null）
     */
    private var lastPushedQueueId: Long? = null

    /** 接管控件 + 起信息流（幂等：内部先 release）。由宿主在播放器就位后调用。 */
    fun attach(player: QueuePlayer) {
        release()
        this.player = player
        registerCommands()
        UIApplication.sharedApplication.beginReceivingRemoteControlEvents()
        collectJobs += scope.launch(Dispatchers.Main) {
            queueManager.queueState.collect { s ->
                refreshCommandEnablement(s)
                val track = s.current?.track
                val artworkKey = track?.let {
                    // F3：本地封面 URI 居首（file:// 直读链），远端 URL 兜底——
                    // 对齐 android MediaItemMapper 的同序链
                    it.id to (localCovers?.coverUri(it.id)
                        ?: coverUrl(it, serverUrlProvider, ARTWORK_SIZE_PX))
                }
                if (artworkKey != lastArtworkKey) onTrackChanged(track, artworkKey?.second)
                pushNowPlaying(s.current, queueManager.playback.value)
            }
        }
        collectJobs += scope.launch(Dispatchers.Main) {
            queueManager.playback.collect { p ->
                // durationMs 0→非零仅经 playback 流到达（queueState 不重放）——
                // seekable 依赖它，须在此同刷 enabled，否则 seek/skip± 全程禁用
                refreshCommandEnablement(queueManager.queueState.value)
                pushNowPlaying(queueManager.queueState.value.current, p)
                syncElapsedTicker(p)
            }
        }
    }

    /** 卸管控件、停信息流、清 nowPlayingInfo（宿主 teardown / 换播放器前） */
    fun release() {
        collectJobs.forEach { it.cancel() }
        collectJobs.clear()
        tickerJob?.cancel()
        tickerJob = null
        artworkJob?.cancel()
        artworkJob = null
        commandTargets.forEach { (command, target) -> command.removeTarget(target) }
        commandTargets.clear()
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
        if (player != null) {
            UIApplication.sharedApplication.endReceivingRemoteControlEvents()
        }
        player = null
        lastArtworkKey = null
        currentArtwork = null
        lastPushedQueueId = null
    }

    // ── MPNowPlayingInfoCenter ──

    private fun pushNowPlaying(item: QueueItem?, p: PlaybackUiState) {
        val center = MPNowPlayingInfoCenter.defaultCenter()
        // R4-04/R5-04：元数据与属主戳同一条目——所捕 item 的 queueId 记为
        // 本帧属主，elapsed 全量写与 ticker 增量写均与 player.currentQueueId
        // 配对（item==null 支记 null，清空态后续 elapsed 写口全挡）
        lastPushedQueueId = item?.queueId
        val track = item?.track
        if (track == null) {
            center.nowPlayingInfo = null
            return
        }
        val durationMs = p.durationMs.takeIf { it > 0 } ?: track.durationMs
        val info = mutableMapOf<Any?, Any>(
            MPMediaItemPropertyTitle to track.name,
            MPMediaItemPropertyArtist to track.artistsText,
            // R5-04 elapsed 取活 player 同 Main 回合读——镜像 p.positionMs 是
            // 事件沿旧位（同条目在播中亦可回卷）；属主不符（换项瞬窗）→ 0
            MPNowPlayingInfoPropertyElapsedPlaybackTime to
                lockScreenElapsedSeconds(
                    pushedQueueId = item.queueId,
                    playerQueueId = player?.currentQueueId,
                    playerPositionMs = player?.positionMs ?: 0,
                ),
            // iOS 约定：暂停态 rate=0（锁屏进度停住），播放中=实际倍速
            MPNowPlayingInfoPropertyPlaybackRate to
                (if (p.isPlaying) p.speed else 0f),
            MPNowPlayingInfoPropertyDefaultPlaybackRate to p.speed,
            MPNowPlayingInfoPropertyIsLiveStream to false,
            MPNowPlayingInfoPropertyMediaType to MPNowPlayingInfoMediaTypeAudio,
        )
        if (durationMs > 0) {
            info[MPMediaItemPropertyPlaybackDuration] = durationMs / 1000.0
        }
        track.albumName?.let { info[MPMediaItemPropertyAlbumTitle] = it }
        currentArtwork?.let { info[MPMediaItemPropertyArtwork] = it }
        center.nowPlayingInfo = info
    }

    /**
     * 换曲/封面 URL 变更面：清旧封面 + 异步拉新（完成时若已换曲则丢弃，防陈旧
     * artwork 错贴）。[url] 与触发键同一次 `coverUrl` 计算产出（null=当前曲无
     * 可用封面——清 artwork 不起拉取）。
     */
    private fun onTrackChanged(track: Track?, url: String?) {
        lastArtworkKey = track?.let { it.id to url }
        currentArtwork = null
        artworkJob?.cancel()
        artworkJob = null
        if (url == null) return
        artworkJob = scope.launch(Dispatchers.Main) {
            val image = try {
                withContext(Dispatchers.Default) {
                    val bytes = artworkLoader(url)?.takeIf { it.isNotEmpty() } ?: return@withContext null
                    bytes.toUIImage()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            } ?: return@launch
            if (player == null || lastArtworkKey != (track?.id to url)) return@launch
            if (queueManager.queueState.value.current?.track?.id != track?.id) return@launch
            // boundsSize 用图像自身尺寸——不构造 CGSize（K/N 无 CGSizeMake 便捷出口）
            currentArtwork = MPMediaItemArtwork(boundsSize = image.size) { image }
            pushNowPlaying(
                queueManager.queueState.value.current,
                queueManager.playback.value,
            )
        }
    }

    /**
     * 播放中 1s 续写 elapsed/rate：锁屏进度条系统侧按 rate 插值，本 ticker 只做
     * 漂移纠偏与倍速变更吸收（与 Android 侧 playback 流渐进刷新对拍）。
     */
    private fun syncElapsedTicker(p: PlaybackUiState) {
        val shouldTick = p.isPlaying && player != null
        if (shouldTick && tickerJob == null) {
            tickerJob = scope.launch(Dispatchers.Main) {
                while (isActive) {
                    delay(ELAPSED_TICK_MS)
                    writeElapsed()
                }
            }
        } else if (!shouldTick) {
            tickerJob?.cancel()
            tickerJob = null
        }
    }

    /** 只改 elapsed/rate 两键——不重推整表（artwork 不重复上屏） */
    private fun writeElapsed() {
        // R4-04 存量缝隙收编：player 现属主 != 上次推送元数据属主 → 跳过
        //（B elapsed 不写进 A 元数据；元数据重建由 queueState 收集器负责）。
        // 判据与全量推同源（lockScreenOwnerMatched 纯等值配对——双 null
        // 透传由下方 `player ?: return` 兜底收掉，与旧 `!=` 内联闸同义）
        if (!lockScreenOwnerMatched(lastPushedQueueId, player?.currentQueueId)) return
        val center = MPNowPlayingInfoCenter.defaultCenter()
        val info = center.nowPlayingInfo?.toMutableMap() ?: return
        val p = player ?: return
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] =
            p.positionMs.coerceAtLeast(0) / 1000.0
        info[MPNowPlayingInfoPropertyPlaybackRate] = if (p.isPlaying) p.speed else 0f
        center.nowPlayingInfo = info
    }

    // ── MPRemoteCommandCenter ──

    private fun registerCommands() {
        val cc = MPRemoteCommandCenter.sharedCommandCenter()
        bind(cc.playCommand) {
            if (hasCurrent()) {
                runSync("play") { queueManager.play() }
            } else {
                MPRemoteCommandHandlerStatusNoSuchContent
            }
        }
        bind(cc.pauseCommand) {
            runSync("pause") { queueManager.pause() }
        }
        bind(cc.togglePlayPauseCommand) {
            runSync("togglePlayPause") { queueManager.togglePlayPause() }
        }
        bind(cc.nextTrackCommand) {
            launch("next") { queueManager.skipToNext() }
            MPRemoteCommandHandlerStatusSuccess
        }
        bind(cc.previousTrackCommand) {
            launch("prev") { queueManager.skipToPrevious() }
            MPRemoteCommandHandlerStatusSuccess
        }
        cc.skipForwardCommand.preferredIntervals =
            listOf(NSNumber.numberWithDouble(SKIP_FORWARD_SEC))
        cc.skipBackwardCommand.preferredIntervals =
            listOf(NSNumber.numberWithDouble(SKIP_BACKWARD_SEC))
        bind(cc.skipForwardCommand) { event -> skipByInterval(event, +1) }
        bind(cc.skipBackwardCommand) { event -> skipByInterval(event, -1) }
        bind(cc.changePlaybackPositionCommand) { event -> seekToEvent(event) }
        // B3 锁屏循环钮——产品决策=无条件轮转（NONE→ALL→ONE，Finamp 次序，
        // 与 UI/通知循环钮同口径），忽略事件自带的 repeatType 直定值；
        // 命令仍走 QueueManager 唯一事实源（镜像+偏好写穿+repeatMode 重断言）
        bind(cc.changeRepeatModeCommand) {
            launch("toggleLoopMode") { queueManager.toggleLoopMode() }
            MPRemoteCommandHandlerStatusSuccess
        }
    }

    private fun bind(
        command: MPRemoteCommand,
        handler: (MPRemoteCommandEvent?) -> MPRemoteCommandHandlerStatus,
    ) {
        val target = command.addTargetWithHandler(handler)
        commandTargets += command to target
    }

    /**
     * suspend 命令统一回主线程执行（QueueManager 锁内 API + 主线程契约双满足）。
     * 结果异步落地，handler 侧只能先报 Success——失败经 platformLogWarn 留痕。
     */
    private fun launch(name: String, block: suspend () -> Unit) {
        scope.launch(Dispatchers.Main) {
            runCatching { block() }
                .onFailure { platformLogWarn(TAG, "锁屏命令 $name 执行失败", it) }
        }
    }

    /** 非挂起命令（play/pause/toggle）同步执行：抛错记日志并如实回 CommandFailed */
    private fun runSync(
        name: String,
        block: () -> Unit,
    ): MPRemoteCommandHandlerStatus = runCatching { block() }
        .fold(
            onSuccess = { MPRemoteCommandHandlerStatusSuccess },
            onFailure = {
                platformLogWarn(TAG, "锁屏命令 $name 执行失败", it)
                MPRemoteCommandHandlerStatusCommandFailed
            },
        )

    private fun hasCurrent(): Boolean =
        queueManager.queueState.value.current != null

    private fun skipByInterval(
        event: MPRemoteCommandEvent?,
        direction: Int,
    ): MPRemoteCommandHandlerStatus {
        val p = player ?: return MPRemoteCommandHandlerStatusNoSuchContent
        val qid = p.currentQueueId ?: return MPRemoteCommandHandlerStatusNoSuchContent
        val intervalSec = (event as? MPSkipIntervalCommandEvent)?.interval
            ?: if (direction > 0) SKIP_FORWARD_SEC else SKIP_BACKWARD_SEC
        val durationMs = p.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        val targetMs = (p.positionMs + intervalSec * 1000.0 * direction).toLong()
            .coerceIn(0L, durationMs)
        launch("skipByInterval") { queueManager.seekTo(targetMs, expectedQueueId = qid) }
        return MPRemoteCommandHandlerStatusSuccess
    }

    private fun seekToEvent(event: MPRemoteCommandEvent?): MPRemoteCommandHandlerStatus {
        val e = event as? MPChangePlaybackPositionCommandEvent
            ?: return MPRemoteCommandHandlerStatusCommandFailed
        val qid = player?.currentQueueId ?: return MPRemoteCommandHandlerStatusNoSuchContent
        val targetMs = (e.positionTime * 1000.0).toLong().coerceAtLeast(0L)
        launch("seekTo") { queueManager.seekTo(targetMs, expectedQueueId = qid) }
        return MPRemoteCommandHandlerStatusSuccess
    }

    /**
     * 按队列态刷新 `enabled`（§7.4）：
     * - next：loop!=NONE 可越界 wrap（`QueueOps.skipTarget` 模回卷）；NONE 到尾禁用
     *   （已知边界：此形态下少了「越尾即播完」入口——产品向取舍，对齐禁用态即终态）
     * - previous：§9.4 队首 prev=clamp 回曲首，非空即有意义
     * - seek/skip±：duration 未知（流未 READY）时禁用
     */
    private fun refreshCommandEnablement(s: QueueState) {
        val cc = MPRemoteCommandCenter.sharedCommandCenter()
        val hasCurrent = s.current != null
        val hasNext = s.currentIndex in 0 until s.items.size - 1
        val seekable = hasCurrent && queueManager.playback.value.durationMs > 0
        cc.playCommand.enabled = hasCurrent
        cc.pauseCommand.enabled = hasCurrent
        cc.togglePlayPauseCommand.enabled = hasCurrent
        // 「队尾之后回哪首」——loop!=NONE 即允许越界 wrap 回队首（`skipTarget`
        // 模回卷同决策源）：有回落点则 next 可点。`hasCurrent` 恒 true——
        // enablement 不查队列非空，空队 loop!=NONE 仍亮钮（按下经 skipToNext →
        // skipTarget null no-op），旧语义逐字保留
        cc.nextTrackCommand.enabled = hasNext ||
            QueueOps.endedReplayIndex(
                replayAllowed = s.loopMode != LoopMode.NONE,
                hasCurrent = true,
            ) != null
        cc.previousTrackCommand.enabled = hasCurrent
        cc.skipForwardCommand.enabled = seekable
        cc.skipBackwardCommand.enabled = seekable
        cc.changePlaybackPositionCommand.enabled = seekable
        // B3 循环钮：队列非空即可切换（偏好级语义不依赖曲项 READY）；
        // currentRepeatType 回映 loopMode 镜像让锁屏图标与实际状态同步
        cc.changeRepeatModeCommand.enabled = s.items.isNotEmpty()
        cc.changeRepeatModeCommand.currentRepeatType = when (s.loopMode) {
            LoopMode.NONE -> MPRepeatType.MPRepeatTypeOff
            LoopMode.ALL -> MPRepeatType.MPRepeatTypeAll
            LoopMode.ONE -> MPRepeatType.MPRepeatTypeOne
        }
    }

    // ── 内部 ──

    private fun ByteArray.toUIImage(): UIImage? {
        if (isEmpty()) return null
        val data = usePinned { pinned ->
            NSData.dataWithBytes(bytes = pinned.addressOf(0), length = size.toULong())
        }
        return UIImage.imageWithData(data)
    }

    companion object {
        private const val TAG = "IosLockScreenBridge"

        /** 播放中 elapsed 续写节拍（Android playback 流 500ms 轮询的降频等价） */
        const val ELAPSED_TICK_MS = 1000L

        /** 锁屏封面取 512 边长 CDN 缩略（CoverThumbs 改写链） */
        const val ARTWORK_SIZE_PX = 512

        /** 对齐 PlaybackModule.kt setSeekBackIncrementMs(10_000) */
        const val SKIP_BACKWARD_SEC = 10.0

        /** 对齐 PlaybackModule.kt setSeekForwardIncrementMs(30_000) */
        const val SKIP_FORWARD_SEC = 30.0
    }
}
