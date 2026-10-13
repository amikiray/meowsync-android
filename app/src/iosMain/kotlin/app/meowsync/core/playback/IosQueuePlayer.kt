@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.meowsync.core.playback

import app.meowsync.core.network.RequestPolicies
import app.meowsync.core.network.ServerUrlProvider
import app.meowsync.core.network.SessionCookies
import io.ktor.http.Url
import io.ktor.http.isSecure
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemErrorLog
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeErrorKey
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerTimeControlStatusPaused
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.CMTimeRangeValue
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.defaultRate
import platform.AVFoundation.duration
import platform.AVFoundation.errorLog
import platform.AVFoundation.loadedTimeRanges
import platform.AVFoundation.pause
import platform.AVFoundation.playImmediatelyAtRate
import platform.AVFoundation.rate
import platform.AVFoundation.removeTimeObserver
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.timeControlStatus
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.Foundation.NSError
import platform.Foundation.NSKeyValueObservingOptionNew
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.NSValue
import platform.Foundation.addObserver
import platform.Foundation.removeObserver
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * `QueuePlayer`（commonMain 纯接口）的 iOS/AVPlayer 实现——单 `AVPlayer` +
 * `List<AVPlayerItem>` 权威表（spec Phase-2 P1：`AVQueuePlayer` 的 advance-即弹出
 * 模型与按索引 seek/move 不兼容，不自用其队列；队列权威本就在 QueueManager）。
 *
 * **终链解析边界**：Android 侧 `meowsync://resolve/<id>` 在 `ResolvingDataSource.open`
 * 惰性解析；本实现无 DataSource 接缝，改为**槽位激活边界**解析——槽（slot）只在成为
 * current（setQueue 起点/seekToIndex/自然推进/当前项移除后顶替）时才经
 * `StreamUrlResolver.resolve(trackId)` 物化 `AVPlayerItem`，物化结果缓存在槽内复用。
 * 邻曲热度由 `StreamPrefetcher`（已复用同一 resolver 60s 正缓存 + 首字节 GET）承担，
 * 不在本类内重复预热——解析时机与 Android「open 时解析」等价懒惰，且 netease
 * `song_url` 30/min 限流决定了入队批量预解析不可取（500 首队列即打爆限流）。
 *
 * **凭据注入（S2 定案③，`docs/spikes/S2-report.md` §3.4）**：终链 host==本仓服务端
 * （`ServerUrlProvider.currentHttpUrlString()` 的 host，与 `DownloadTokenInterceptor`
 * 同 host-only 口径）且路径门控（`/downloads/`、`/audio-proxy/`、`*​/stream`、
 * `RequestPolicies.needsToken` GET 段）→ `AVURLAssetHTTPHeaderFieldsKey` 注
 * `Cookie: ms_session=...`（`SessionCookies` 同步读）+ `x-download-token`
 * （`downloadToken` 读口——iOS 即 `KeyValueStore.getString("download_token")`，
 * 与 `DownloadTokenStore` 同键载体）。外部 provider 终链（CDN 直链/vault 归一链
 * 不匹配 host）不注入。`file://` 终链直通。
 *
 * **线程**：与接口注释同约定——公开方法在播放器应用线程（主线程）调用。AVFoundation
 * KVO/通知回调可能落在后台线程，统一 `dispatch_async` 落主线程再对账；
 * `resolve` 协程在注入 [scope]（约定主线程亲和），物化段再 `withContext(Dispatchers.Main)`
 * 钉主线程——双保险防装配期给错 scope。
 *
 * **状态映射**：`playbackState` 派生——ENDED（自然播完队尾/当前项失败）/
 * BUFFERING（解析在途/item 未 ready/timeControlStatus==waiting）/READY/IDLE。
 * `QueuePlayer` 接口面无 onError 通道：解析失败/item Failed 记
 * `lastPlaybackError` 并落 ENDED（防永久 BUFFERING 转圈），同时经
 * [failureReporter] 钩上报（W2a DI 接 `IosPlaybackErrorMapper.onItemFailedToPlay`
 * ——归因→`QueueManager.noteFailureAndSkip`/`reportPlaybackError` 分发）；
 * P6 终链重解析自愈归后续分片，不在本钩职责内。
 */
class IosQueuePlayer(
    private val resolver: StreamUrlResolver,
    private val serverUrlProvider: ServerUrlProvider,
    private val sessionCookies: SessionCookies,
    private val downloadToken: () -> String?,
    private val scope: CoroutineScope,
    private val player: AVPlayer = AVPlayer(),
) : QueuePlayer {

    /**
     * 槽位 = 队列项 + 物化产物。`playerItem` 首次激活时解析物化并留槽复用；
     * `failed` 标解析失败（物化 item 的 Failed 状态经 `status` KVO/通知另判）。
     */
    private class Slot(val queueItem: QueueItem) {
        var playerItem: AVPlayerItem? = null
        var resolveJob: Job? = null
        var failed: Boolean = false
    }

    private val slots = mutableListOf<Slot>()

    /** 逻辑当前下标——与 QueueManager 单一索引空间对齐；物化项可滞后（解析在途） */
    private var logicalIndex = -1

    /** 物化进 `player.currentItem` 的 AVPlayerItem（与 KVO/通知 token 同生命周期） */
    private var loadedItem: AVPlayerItem? = null
    private var itemObserverTokens: List<Any> = emptyList()

    /** 激活世代——每次 activate/clear/stop ++，作废在途解析的落地权 */
    private var activationGen = 0L
    private var pendingResolve = false
    private var pendingSeekMs = 0L
    private var ended = false
    private var playWhenReadyFlag = false
    private var repeatModeFlag = QueuePlayer.REPEAT_OFF
    private var speedValue = 1f

    /** `AVPlayer.defaultRate` 需 iOS16+（deployment 15.0——版本闸内才允许触碰） */
    private val supportsDefaultRate: Boolean =
        NSProcessInfo.processInfo.operatingSystemVersion.useContents { majorVersion >= 16 }

    /**
     * 播放/解析失败面（无 onError 接口通道——诊断串，结构化归因经
     * [failureReporter] 上报；Android 对照物是 `PlaybackErrorHandler`）。
     */
    var lastPlaybackError: String? = null
        private set

    /**
     * 失败面上报钩——参数位 `(error, errorLog, resolveError)` 逐位对齐
     * `IosPlaybackErrorMapper.onItemFailedToPlay` 前三参（responseHeaders/
     * unplayableReason 由 mapper 侧从 NSError/Throwable 链自行提取）。
     * DI 层接线（`iosPlaybackModule`），每次激活至多触发一次（同一 item 的
     * status=Failed KVO 与 FailedToPlayToEndTime 通知可能双火）。
     */
    var failureReporter: ((NSError?, AVPlayerItemErrorLog?, Throwable?) -> Unit)? = null

    /** 本激活世代内失败面已报——`activate`/`stop`/`clear` 重置 */
    private var failureReported = false

    override var listener: QueuePlayerListener? = null

    /** 最近一次已上报的派生态——reconcile 只在边沿发 onStateChanged */
    private var lastEmitted: Triple<Int, Boolean, Long> =
        Triple(QueuePlayer.STATE_IDLE, false, 0L)

    // ── KVO/通知汇聚：统一落主线程对账（边沿节流，不冲 QueueManager 快照防抖）──

    /**
     * KVO 回调对象。Kotlin 2.3 起 ObjC category 方法在 K/N 暴露为扩展函数——
     * `platform.Foundation.observeValueForKeyPath` 为 final 不可 override。
     * 改在匿名子类中声明同名同签名成员：K/N 按「方法名 + 第 2..n 形参名」导出
     * ObjC selector `observeValueForKeyPath:ofObject:change:context:`，与
     * KVO 运行时派发目标一致，回调照常抵达（成员遮蔽同包扩展，无冲突）。
     */
    private val kvoObserver = object : NSObject() {
        fun observeValueForKeyPath(
            keyPath: String?,
            ofObject: Any?,
            change: Map<Any?, *>?,
            context: COpaquePointer?,
        ) {
            onMain { reconcileAndEmit() }
        }
    }

    private var timeObserverToken: Any? = null

    init {
        // timeControlStatus 覆盖 isPlaying/BUFFERING（waiting）边沿；
        // 500ms 周期观测兜底——只对账不直发（edge 节流护住快照防抖语义）
        player.addObserver(
            kvoObserver,
            forKeyPath = "timeControlStatus",
            options = NSKeyValueObservingOptionNew,
            context = null,
        )
        timeObserverToken = player.addPeriodicTimeObserverForInterval(
            interval = CMTimeMakeWithSeconds(PERIODIC_OBSERVER_SEC, PERIODIC_TIMESCALE),
            queue = dispatch_get_main_queue(),
            usingBlock = { reconcileAndEmit() },
        )
    }

    // ── QueuePlayer 属性面 ──

    override val currentIndex: Int get() = logicalIndex

    override val positionMs: Long
        get() = when {
            pendingResolve || player.currentItem == null -> pendingSeekMs.coerceAtLeast(0)
            else -> cmToMs(player.currentTime()).coerceAtLeast(0)
        }

    override val durationMs: Long get() = itemDurationMs(player.currentItem)

    override val bufferedPositionMs: Long
        get() {
            val ranges = player.currentItem?.loadedTimeRanges ?: return 0L
            val last = ranges.lastOrNull() as? NSValue ?: return 0L
            val endSec = CMTimeGetSeconds(CMTimeRangeGetEnd(last.CMTimeRangeValue))
            return if (endSec.isNaN() || endSec.isInfinite()) 0L else (endSec * 1000).toLong()
        }

    override val playbackState: Int
        get() = when {
            ended -> QueuePlayer.STATE_ENDED
            slots.getOrNull(logicalIndex)?.failed == true -> QueuePlayer.STATE_ENDED
            logicalIndex !in slots.indices -> QueuePlayer.STATE_IDLE
            pendingResolve -> QueuePlayer.STATE_BUFFERING
            player.currentItem == null -> QueuePlayer.STATE_IDLE
            player.currentItem?.status == AVPlayerItemStatusFailed -> QueuePlayer.STATE_ENDED
            player.currentItem?.status != AVPlayerItemStatusReadyToPlay ->
                QueuePlayer.STATE_BUFFERING
            player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate ->
                QueuePlayer.STATE_BUFFERING
            else -> QueuePlayer.STATE_READY
        }

    override val isPlaying: Boolean
        get() = player.timeControlStatus == AVPlayerTimeControlStatusPlaying

    override val playWhenReady: Boolean get() = playWhenReadyFlag
    override val speed: Float get() = speedValue

    override var repeatMode: Int
        get() = repeatModeFlag
        set(value) {
            repeatModeFlag = value
        }

    // ── 队列建立/结构编辑 ──

    override fun setQueue(items: List<QueueItem>, startIndex: Int, startPositionMs: Long) {
        cancelAllResolves()
        slots.clear()
        slots.addAll(items.map(::Slot))
        ended = false
        lastPlaybackError = null
        failureReported = false          // 新队列=新失败面（空队列分支不经 activate 重置）
        val index = if (items.isEmpty()) -1 else startIndex.coerceIn(0, items.size - 1)
        if (index < 0) {
            activationGen++
            logicalIndex = -1
            pendingResolve = false
            pendingSeekMs = 0
            unloadCurrentItem()
            emitStateChanged()
            return
        }
        activateAndReport(index, startPositionMs)
        emitStateChanged()
    }

    override fun insertItems(index: Int, items: List<QueueItem>) {
        if (items.isEmpty()) return
        val at = index.coerceIn(0, slots.size)
        slots.addAll(at, items.map(::Slot))
        val old = logicalIndex
        when {
            // 空队列首插：首项提升为逻辑 current 但不加载（ExoPlayer 未 prepare 前 IDLE）
            old < 0 -> logicalIndex = 0
            at <= old -> logicalIndex = old + items.size
        }
        if (logicalIndex != old && logicalIndex >= 0) listener?.onItemTransition(logicalIndex)
        emitStateChanged()
    }

    override fun removeItems(fromIndex: Int, count: Int) {
        if (count <= 0) return
        val from = fromIndex.coerceIn(0, slots.size)
        val end = (fromIndex + count).coerceIn(0, slots.size)
        if (from >= end) return
        val old = logicalIndex
        val removedCurrent = old in from until end
        (from until end).forEach { slots[it].resolveJob?.cancel() }
        slots.subList(from, end).clear()
        when {
            slots.isEmpty() -> {
                activationGen++
                logicalIndex = -1
                pendingResolve = false
                pendingSeekMs = 0
                ended = false
                unloadCurrentItem()
            }
            removedCurrent -> {
                // ExoPlayer 语义：移除当前项自动接同一格的新项（原下一项滑入，
                // 位置归零续播；队尾移除则夹到末位）——在途解析世代作废重激活
                activationGen++
                pendingResolve = false
                unloadCurrentItem()
                activate(old.coerceAtMost(slots.size - 1), 0)
            }
            end <= old -> logicalIndex = old - (end - from)
        }
        // removedCurrent 时同下标也报（物化项已换）；纯簿记位移照旧上报
        if (removedCurrent || logicalIndex != old) listener?.onItemTransition(logicalIndex)
        emitStateChanged()
    }

    override fun moveItem(fromIndex: Int, toIndex: Int) {
        if (slots.isEmpty()) return
        val from = fromIndex.coerceIn(0, slots.size - 1)
        val to = toIndex.coerceIn(0, slots.size - 1)
        if (from == to) return
        val old = logicalIndex
        slots.add(to, slots.removeAt(from))
        // 当前项保护：move 波及 current 只动索引簿记——物化 item 在 AVPlayer 中不
        // 重载（比「保存 position 重建」更强：位置/缓冲零损；QueueManager 合法域
        // 本就把 current 禁拖，此为防御路径）
        logicalIndex = when {
            old == from -> to
            from < old && to >= old -> old - 1
            from > old && to <= old -> old + 1
            else -> old
        }
        if (logicalIndex != old) listener?.onItemTransition(logicalIndex)
        emitStateChanged()
    }

    // ── 导航 ──

    override fun seekToIndex(index: Int, positionMs: Long) {
        if (index !in slots.indices) return
        if (index == logicalIndex && player.currentItem != null) {
            seekToPosition(positionMs)
            return
        }
        activateAndReport(index, positionMs)
        emitStateChanged()
    }

    override fun seekToPosition(positionMs: Long) {
        val ms = positionMs.coerceAtLeast(0)
        if (player.currentItem != null) {
            // ENDED 态真 seek 转 READY（ExoPlayer 同口径）——否则 play() 走 ended
            // 分支 activate(logicalIndex, 0) 把位置吞回 0
            ended = false
            player.seekToTime(msToCm(ms), zeroCm(), zeroCm())
        } else {
            // 解析在途——物化落地时随 pendingSeekMs 应用
            pendingSeekMs = ms
        }
        emitStateChanged()
    }

    /** loop NONE 越界 hack：seek 至曲尾触发 DidPlayToEnd 自然推进/结束（§9.4） */
    override fun seekCurrentToEnd() {
        val item = player.currentItem ?: return
        val durMs = itemDurationMs(item)
        player.seekToTime(
            if (durMs > 0) msToCm(durMs) else SEEK_END_FALLBACK_CM,
            zeroCm(),
            zeroCm(),
        )
        emitStateChanged()
    }

    // ── 播放态 ──

    override fun play() {
        playWhenReadyFlag = true
        when {
            // ENDED 恢复：重激活当前（ExoPlayer play() 于 ENDED = 当前曲从头续播）
            ended && logicalIndex in slots.indices -> activate(logicalIndex, 0)
            player.currentItem != null -> applyPlayWhenReady()
            // 解析在途——物化落地时 applyPlayWhenReady
            pendingResolve -> Unit
            // items 经 insertItems 进未备播放器（空队列首插）——补激活
            logicalIndex in slots.indices -> activate(logicalIndex, pendingSeekMs)
        }
        emitStateChanged()
    }

    override fun pause() {
        playWhenReadyFlag = false
        player.pause()
        emitStateChanged()
    }

    override fun stop() {
        activationGen++
        playWhenReadyFlag = false
        pendingResolve = false
        pendingSeekMs = 0
        ended = false
        failureReported = false
        cancelAllResolves()
        player.pause()
        unloadCurrentItem()
        emitStateChanged()
    }

    override fun clear() {
        activationGen++
        cancelAllResolves()
        slots.clear()
        logicalIndex = -1
        pendingResolve = false
        pendingSeekMs = 0
        ended = false
        failureReported = false
        lastPlaybackError = null          // 与 setQueue 对称——清粘性错误面
        unloadCurrentItem()
        emitStateChanged()
    }

    override fun setSpeed(speed: Float) {
        speedValue = speed
        // AVPlayer rate 非零即请求播放——Paused 态写 rate 会意外起播，留待
        // applyPlayWhenReady 以 playImmediatelyAtRate 生效；WaitingToPlay 态
        // 写 rate 只更新指定期望速（卡顿恢复即按新速），不越态
        if (player.timeControlStatus != AVPlayerTimeControlStatusPaused) {
            player.rate = speed
        }
        // iOS16+ defaultRate=期望续播速——覆盖后续自动变速/恢复路径（iOS15 无此
        // API，其 waiting 态期望速已由上面的 rate 直写更新）
        if (supportsDefaultRate) player.defaultRate = speed
        emitStateChanged()
    }

    /**
     * host 生命周期钩子（service/宿主 onDestroy 等价点调用；接口面无 release，
     * 与 ExoPlayer.release 同位语义）——摘观测/计时器/在途解析，AVPlayer 本体
     * 由宿主释放。
     */
    fun release() {
        activationGen++
        cancelAllResolves()
        timeObserverToken?.let { player.removeTimeObserver(it) }
        timeObserverToken = null
        player.removeObserver(kvoObserver, forKeyPath = "timeControlStatus")
        unloadCurrentItem()
        listener = null
    }

    // ── 激活/解析 ──

    /** 激活 index 为逻辑 current：物化即装载+续位+按意图播放；未物化→BUFFERING+解析 */
    private fun activate(index: Int, positionMs: Long) {
        val gen = ++activationGen
        logicalIndex = index
        ended = false
        pendingSeekMs = positionMs.coerceAtLeast(0)
        val slot = slots.getOrNull(index)
        if (slot == null) {
            // 调用点全部夹取/判界——越界不可达，本支为纯防御兜底
            pendingResolve = false
            unloadCurrentItem()
            return
        }
        lastPlaybackError = null   // 新激活落地——清粘性错误面
        failureReported = false    // 新激活=新失败面（每次激活至多上报一次）
        val item = slot.playerItem
        if (item != null && !slot.failed) {
            pendingResolve = false
            loadSlot(slot)
        } else {
            // 未物化/上次解析失败——先卸载（防旧项续播），标 BUFFERING 再解析
            slot.playerItem = null
            slot.failed = false
            unloadCurrentItem()
            pendingResolve = true
            resolveSlot(slot, gen)
        }
    }

    private fun activateAndReport(index: Int, positionMs: Long) {
        val old = logicalIndex
        activate(index, positionMs)
        if (logicalIndex != old && logicalIndex >= 0) listener?.onItemTransition(logicalIndex)
    }

    /**
     * 槽位激活边界解析（终链解析唯一入口）：`resolver.resolve(trackId)` ——
     * 与 Android `ResolvingDataSource.open` 同懒惰口径；60s 正缓存吸收重激活/
     * 预热回写。失败记槽+错误面（ENDED，防转圈）；`CancellationException` 自然落空。
     */
    private fun resolveSlot(slot: Slot, gen: Long) {
        slot.resolveJob?.cancel()
        slot.resolveJob = scope.launch {
            val result = runCatching { resolver.resolve(slot.queueItem.track.id) }
            if (result.exceptionOrNull() is kotlin.coroutines.cancellation.CancellationException) {
                return@launch
            }
            // 物化段钉主线程——scope 装配面若给错 dispatcher 也不越约
            withContext(Dispatchers.Main) {
                if (slots.none { it === slot }) return@withContext   // 槽已移除——丢弃
                result.fold(
                    onSuccess = { stream ->
                        val buildResult = runCatching { buildPlayerItem(stream) }
                        slot.playerItem = buildResult.getOrNull()
                        if (slot.playerItem == null) {
                            slot.failed = true
                        }
                        // 落地守卫：世代 + 槽同一性——insert/remove/move 簿记只
                        // 平移 logicalIndex 不 bump gen，按下标比对会误作废
                        if (gen == activationGen && slots.getOrNull(logicalIndex) === slot) {
                            pendingResolve = false
                            if (slot.playerItem != null) {
                                loadSlot(slot)
                            } else {
                                lastPlaybackError = "malformed stream uri: ${stream.uri}"
                                reportItemFailure(
                                    error = null,
                                    item = null,
                                    resolveError = buildResult.exceptionOrNull()
                                        ?: IllegalArgumentException(
                                            "malformed stream uri: ${stream.uri}",
                                        ),
                                )
                            }
                        }
                    },
                    onFailure = { e ->
                        slot.failed = true
                        if (gen == activationGen && slots.getOrNull(logicalIndex) === slot) {
                            pendingResolve = false
                            lastPlaybackError = (e as? UnplayableException)
                                ?.let { "unplayable:${it.reason}" }
                                ?: (e.message ?: "resolve failed")
                            reportItemFailure(error = null, item = null, resolveError = e)
                        }
                    },
                )
                reconcileAndEmit()
            }
        }
    }

    /** 物化项装载：换项+观测挂载+起始位置+播放意图（幂等——同 item 不重复换） */
    private fun loadSlot(slot: Slot) {
        val item = slot.playerItem ?: return
        if (player.currentItem !== item) {
            unloadCurrentItem()
            player.replaceCurrentItemWithPlayerItem(item)
            attachItemObservers(item)
            loadedItem = item
        }
        // AVPlayerItem.currentTime 跨 replaceCurrentItemWithPlayerItem 持久保留——
        // 无条件归位（0 位对新 item 无副作用），否则滞留位续播触发瞬时
        // DidPlayToEnd 连跳 / REPEAT_ALL 空转 / ENDED 恢复播空
        player.seekToTime(msToCm(pendingSeekMs), zeroCm(), zeroCm())
        pendingSeekMs = 0
        applyPlayWhenReady()
        reconcileAndEmit()
    }

    private fun applyPlayWhenReady() {
        if (playWhenReadyFlag) {
            // playImmediatelyAtRate 等价 ExoPlayer play()+speed（rate=速度一步起播）
            player.playImmediatelyAtRate(speedValue)
        } else {
            player.pause()
        }
    }

    private fun unloadCurrentItem() {
        loadedItem?.let { detachItemObservers(it) }
        loadedItem = null
        player.replaceCurrentItemWithPlayerItem(null)
    }

    private fun cancelAllResolves() {
        slots.forEach {
            it.resolveJob?.cancel()
            it.resolveJob = null
        }
    }

    // ── AVPlayerItem 观测 ──

    private fun attachItemObservers(item: AVPlayerItem) {
        val center = NSNotificationCenter.defaultCenter
        itemObserverTokens = listOf(
            center.addObserverForName(
                AVPlayerItemDidPlayToEndTimeNotification,
                `object` = item,
                queue = null,
            ) { n ->
                (n?.`object` as? AVPlayerItem)?.let { ended ->
                    onMain { onItemDidEnd(ended) }
                }
            },
            center.addObserverForName(
                AVPlayerItemFailedToPlayToEndTimeNotification,
                `object` = item,
                queue = null,
            ) { n ->
                (n?.`object` as? AVPlayerItem)?.let { failed ->
                    onMain { onItemFailed(failed, n) }
                }
            },
            center.addObserverForName(
                AVPlayerItemPlaybackStalledNotification,
                `object` = item,
                queue = null,
            ) { onMain { reconcileAndEmit() } },
        )
        item.addObserver(
            kvoObserver,
            forKeyPath = "status",
            options = NSKeyValueObservingOptionNew,
            context = null,
        )
    }

    private fun detachItemObservers(item: AVPlayerItem) {
        val center = NSNotificationCenter.defaultCenter
        itemObserverTokens.forEach { center.removeObserver(it) }
        itemObserverTokens = emptyList()
        item.removeObserver(kvoObserver, forKeyPath = "status")
    }

    /** DidPlayToEnd → 推进/循环/结束；只对仍居 current 的物化项响应（防陈旧通知） */
    private fun onItemDidEnd(item: AVPlayerItem) {
        val idx = slots.indexOfFirst { it.playerItem === item }
        if (idx < 0 || idx != logicalIndex || item !== loadedItem) return
        when {
            repeatModeFlag == QueuePlayer.REPEAT_ONE -> {
                // 单曲循环：seek 0 重播，不报 transition（ExoPlayer 同语义）
                player.seekToTime(zeroCm(), zeroCm(), zeroCm())
                applyPlayWhenReady()
                emitStateChanged()
            }
            idx + 1 < slots.size -> activateAndReport(idx + 1, 0)
            repeatModeFlag == QueuePlayer.REPEAT_ALL && slots.isNotEmpty() ->
                activateAndReport(0, 0)
            else -> {
                // REPEAT_OFF 队尾自然结束：ENDED（playWhenReady 意图保留，对齐 ExoPlayer）
                ended = true
                emitStateChanged()
            }
        }
    }

    /** FailedToPlayToEndTime——错误面记账+状态对账+归因上报（双火由去重闸护住） */
    private fun onItemFailed(item: AVPlayerItem, notification: NSNotification?) {
        if (item !== loadedItem) return
        val err = notification?.userInfo
            ?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey)
        lastPlaybackError = (err as? NSError)?.localizedDescription
            ?: item.error?.localizedDescription
            ?: "playback failed"
        slots.indexOfFirst { it.playerItem === item }
            .takeIf { it >= 0 }
            ?.let { slots[it].failed = true }
        reportItemFailure(error = (err as? NSError) ?: item.error, item = item)
        reconcileAndEmit()
    }

    // ── 终链→AVPlayerItem（S2 定案③凭据注入）──

    /**
     * `ResolvedStream.uri` → `AVURLAsset` → `AVPlayerItem`。http(s) 终链且
     * 命中门控 → `AVURLAssetHTTPHeaderFieldsKey` 注 Cookie/x-download-token
     * （外加 `ResolvedStream.headers` 预留位）；file:// 与外部 provider 终链裸建。
     */
    private fun buildPlayerItem(stream: ResolvedStream): AVPlayerItem {
        val url = NSURL.URLWithString(stream.uri)
            ?: throw IllegalArgumentException("malformed stream uri: ${stream.uri}")
        val headers = stream.headers + credentialHeaders(stream.uri)
        val asset = AVURLAsset(
            uRL = url,
            options = if (headers.isEmpty()) {
                null
            } else {
                mapOf(HTTP_HEADER_FIELDS_KEY to headers)
            },
        )
        return AVPlayerItem.playerItemWithAsset(asset)
    }

    /**
     * S2③ 注入门控：终链 host==本仓服务端（host-only，同 `DownloadTokenInterceptor`）
     * 且路径命中媒体/受护段（`/downloads/`、`/audio-proxy/`、`*​/stream` 覆盖
     * `file_` 下载流+provider 门控 GET+vault 终链）→ `Cookie: ms_session=…`
     * （SessionCookies 同步读，secure/path 匹配口径不变）+ `x-download-token`。
     * host 不匹配（外部 provider 直链）或未命中门控 → 空表不注入。
     */
    private fun credentialHeaders(uri: String): Map<String, String> {
        if (!uri.startsWith("http://") && !uri.startsWith("https://")) return emptyMap()
        val base = serverUrlProvider.currentHttpUrlString()
            ?.let { runCatching { Url(it) }.getOrNull() }
            ?: return emptyMap()
        val url = runCatching { Url(uri) }.getOrNull() ?: return emptyMap()
        if (!url.host.equals(base.host, ignoreCase = true)) return emptyMap()
        val path = url.encodedPath
        val segments = path.split('/').filter { it.isNotEmpty() }
        val gated = path.contains("/downloads/") ||
            path.contains("/audio-proxy/") ||
            path.endsWith("/stream") ||
            RequestPolicies.needsToken("GET", segments)
        if (!gated) return emptyMap()
        val headers = LinkedHashMap<String, String>(2)
        val cookies = sessionCookies.cookiesForRequest(
            host = url.host,
            requestPath = path,
            secureScheme = url.protocol.isSecure(),
        )
        if (cookies.isNotEmpty()) {
            headers["Cookie"] = cookies.joinToString("; ") { "${it.name}=${it.value}" }
        }
        downloadToken()?.takeIf { it.isNotBlank() }?.let { headers["x-download-token"] = it }
        return headers
    }

    // ── 上报/对账 ──

    private fun emitStateChanged() {
        lastEmitted = Triple(playbackState, isPlaying, durationMs)
        listener?.onStateChanged()
    }

    /** 边沿节流对账——异步回调（KVO/通知/周期观测）只在派生态变化时上报 */
    private fun reconcileAndEmit() {
        // status=Failed 边沿：资源加载期失败（401/403/断网）不经
        // FailedToPlayToEndTime 通知——KVO 是主捕获面；同一失败与
        // onItemFailed 双火由 reportItemFailure 去重闸收口
        val item = player.currentItem
        if (item != null && item.status == AVPlayerItemStatusFailed) {
            slots.indexOfFirst { it.playerItem === item }
                .takeIf { it >= 0 }
                ?.let { slots[it].failed = true }
            if (lastPlaybackError == null) {
                lastPlaybackError = item.error?.localizedDescription ?: "playback failed"
            }
            reportItemFailure(error = item.error, item = item)
        }
        val snap = Triple(playbackState, isPlaying, durationMs)
        if (snap != lastEmitted) {
            lastEmitted = snap
            listener?.onStateChanged()
        }
    }

    /**
     * 失败面统一出口——每次激活至多上报一次（`activate`/`stop`/`clear` 重置）。
     * [item] 非空时携其 `errorLog()`（httpStatus 提取面）；调用点均在主线程
     *（resolve 物化段/KVO 对账/通知 onMain），reporter 内部自行
     * `Dispatchers.Main.immediate` 分发，线程语义双保险。
     */
    private fun reportItemFailure(
        error: NSError?,
        item: AVPlayerItem?,
        resolveError: Throwable? = null,
    ) {
        if (failureReported) return
        failureReported = true
        failureReporter?.invoke(error, item?.errorLog(), resolveError)
    }

    // ── 工具 ──

    private inline fun onMain(crossinline block: () -> Unit) {
        if (NSThread.isMainThread) {
            block()
        } else {
            dispatch_async(dispatch_get_main_queue()) { block() }
        }
    }

    private fun itemDurationMs(item: AVPlayerItem?): Long {
        val sec = CMTimeGetSeconds(item?.duration ?: return 0L)
        return if (sec.isNaN() || sec.isInfinite() || sec <= 0) 0L else (sec * 1000).toLong()
    }

    private fun msToCm(ms: Long) = CMTimeMakeWithSeconds(ms / 1000.0, CM_TIMESCALE)
    private fun zeroCm() = CMTimeMakeWithSeconds(0.0, CM_TIMESCALE)
    private fun cmToMs(t: CValue<CMTime>): Long {
        val sec = CMTimeGetSeconds(t)
        return if (sec.isNaN() || sec.isInfinite()) 0L else (sec * 1000).toLong()
    }

    companion object {
        private const val CM_TIMESCALE = 1000
        private const val PERIODIC_OBSERVER_SEC = 0.5
        private const val PERIODIC_TIMESCALE = 4
        /**
         * `AVURLAssetHTTPHeaderFieldsKey` 字面量——该 iOS13+ extern 常量未被
         * K/N platform lib 导出；options dict 的 key 本就是这个字符串值。
         */
        private const val HTTP_HEADER_FIELDS_KEY = "AVURLAssetHTTPHeaderFieldsKey"
        /** 曲长未知时 seekCurrentToEnd 的兜底目标——远超任何时长即触发自然结束 */
        private val SEEK_END_FALLBACK_CM = CMTimeMakeWithSeconds(1.0e12, 1)
    }
}
