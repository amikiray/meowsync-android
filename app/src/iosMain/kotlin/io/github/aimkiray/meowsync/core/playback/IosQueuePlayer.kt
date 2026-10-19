@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.download.redactUrlForLog
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.mergeTerminalHeaders
import io.github.aimkiray.meowsync.core.network.serverCredentialHeaders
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
import platform.AVFoundation.AVPlayerItemErrorLogEvent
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
import platform.AVFoundation.asset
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
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.NSValue
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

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
 * **凭据注入（S2 定案③ + M2 收口，`docs/spikes/S2-report.md` §3.4）**：终链
 * host==本仓服务端（`ServerUrlProvider.currentHttpUrlString()` 的 host，与
 * `DownloadTokenInterceptor` 同 host-only 口径）且路径门控（`/downloads/`、
 * `*​/img-proxy`（S5 烟测逮缺——路径即 `/img-proxy` 尾段、无下级子段，按
 * `endsWith` 判）、`*​/stream`、`RequestPolicies.needsToken` GET 段——门表与
 * 共享件 `serverCredentialHeaders` KDoc 同源）→ `AVURLAssetHTTPHeaderFieldsKey`
 * 注 `Cookie: ms_session=...`（`SessionCookies` 同步读）+ `x-download-token`
 * （`downloadToken` 读口——iOS 即 `KeyValueStore.getString("download_token")`，
 * 与 `DownloadTokenStore` 同键载体）。外部 provider 终链（CDN 直链/vault 归一链
 * 不匹配 host）不注入；**`/audio-proxy/` vault 终链同 host 也不注入**（M2：
 * 路径鉴权公开读，注入纯冗余且 AVURLAsset 头按资产非按目标 host——注入后
 * 302 跟跳原样携带即泄）。`file://` 终链直通。
 * **残余面记档**：gated 源路径（`*​/stream`、`/downloads/`、img-proxy）的
 * 注入头在 AVPlayer 自动跟跳时随请求携带——若服务端对这些路径回跨源 302
 * 凭据会落外域。现状由「vault 公开读、302 目标同 host」兜住；根除需
 * AVAssetResourceLoader 逐跳可控接管（成本=全部 byte-range 拉取自管，
 * S2 spike 已验证可行备选）。
 *
 * **P6 终链过期自愈**（spec §6 P6 / §8 R-15）：vault 终链滑动 2h/绝对 24h、
 * 进程重启全表作废——`AVPlayerItem` 烤死 URL 无重解析点（「暂停隔夜→恢复
 * 即跳曲」缺口）。本类实现三件套：①失败路径（`FailedToPlayToEnd` 通知 /
 * `status` 轮询→Failed / `DidPlayToEnd` 携死信）检出 HTTP 401·403·404（errorLog
 * 末条 `errorStatusCode`；errorLog 缺失时沿 NSError underlying 链查
 * `NSURLErrorDomain` 映射码——复用 `PlaybackErrorPolicy.ios.kt` helper）判
 * 「终链过期」→ `resolve(trackId, forceRefresh=true)` 逐出正缓存重解析、经
 * 同一 `buildPlayerItem`（含 `serverCredentialHeaders` 链）重建 item，恢复失败时刻
 * 位置续播——单链仅自愈一次（`Slot.linkHealed`），再失败落既有失败面
 * （ENDED+`lastPlaybackError`）防环；②`play()` 恢复路径对签发龄超线
 * （`STALE_LINK_REFRESH_MS`≈vault 滑动 TTL 75%）的槽后台重物化新链 stage
 * 备用——不阻塞 play、在播 item 不动，旧链若死由①直接换装 staged item；
 * ③解析命中正缓存近 TTL（≥80%·`TTL_MS`）时后台 forceRefresh 预热回写。
 * 进程重启语义天然满足：正缓存 `LinkedHashMap` 与槽位均为内存级，冷启即无
 * 陈旧终链——无需持久层参与。
 *
 * **线程**：与接口注释同约定——公开方法在播放器应用线程（主线程）调用。AVFoundation
 * 通知回调（`queue=null` 随投递线程）可能落在后台线程，统一 `dispatch_async`
 * 落主线程再对账；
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
     * `failed` 标解析失败（物化 item 的 Failed 状态经 `status` 轮询/通知另判）。
     * P6 字段：`terminalUri`/`linkIssuedAtMs` 记当前终链串与签发时点（正缓存
     * 命中按命中项 atMs 回填）；`linkHealed`=本链已是自愈产物（再失败不再自愈，
     * 防重试环）；`healInFlight`=自愈解析/换装在途（旧项失败回声重入门）。
     */
    private class Slot(val queueItem: QueueItem) {
        var playerItem: AVPlayerItem? = null
        var resolveJob: Job? = null
        var failed: Boolean = false
        var terminalUri: String? = null
        var linkIssuedAtMs: Long = 0L
        var linkHealed: Boolean = false
        var healInFlight: Boolean = false
    }

    private val slots = mutableListOf<Slot>()

    /** 逻辑当前下标——与 QueueManager 单一索引空间对齐；物化项可滞后（解析在途） */
    private var logicalIndex = -1

    /** 物化进 `player.currentItem` 的 AVPlayerItem（与通知观测 token 同生命周期） */
    private var loadedItem: AVPlayerItem? = null

    /**
     * [loadedItem] 所属槽——P6② 预刷新会让 `slot.playerItem` 先于换装更新成
     * staged 新链 item，通知/轮询反查槽不能再按 `playerItem` 同一性匹配。
     */
    private var loadedSlot: Slot? = null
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
     * 失败面上报钩——参数位 `(error, errorLog, resolveError, failedUri)` 逐位
     * 对齐 `IosPlaybackErrorMapper.onItemFailedToPlay` 的对应参位
     * （responseHeaders/unplayableReason 由 mapper 侧从 NSError/Throwable
     * 链自行提取）。`failedUri` = 失败物化项的 `AVURLAsset` 终链 URL——
     * 媒体链 401 归因的 host 证据面（iOS errorLog 不携带响应头，无法复刻
     * android `x-ms-auth` 头检测；改由「401 + 终链 host==serverUrl host」
     * 判据收口 SESSION_EXPIRED，见 mapper KDoc）。DI 层接线
     * （`iosPlaybackModule`），每次激活至多触发一次（同一 item 的
     * status=Failed 轮询检出与 FailedToPlayToEndTime 通知可能双火）。
     */
    var failureReporter: ((NSError?, AVPlayerItemErrorLog?, Throwable?, String?) -> Unit)? = null

    /** 本激活世代内失败面已报——`activate`/`stop`/`clear` 重置 */
    private var failureReported = false

    override var listener: QueuePlayerListener? = null

    /** 最近一次已上报的派生态——reconcile 只在边沿发 onStateChanged */
    private var lastEmitted: Triple<Int, Boolean, Long> =
        Triple(QueuePlayer.STATE_IDLE, false, 0L)

    // ── 通知/轮询汇聚：统一落主线程对账（边沿节流，不冲 QueueManager 快照防抖）──

    /**
     * 状态轮询链（KVO 替代）。K/N 侧 ObjC category 方法暴露为扩展函数——
     * `observeValueForKeyPath` 不可 override，匿名 `NSObject` 同名成员也不
     * 绑定 selector（W3 iosTest 实证：addObserver 链路消息抵达即抛
     * `NSInternalInconsistencyException ... not handled`）；block-KVO 的
     * `NSKeyValueObservation`/`observe:options:changeHandler:` 未进本 K/N
     * Foundation platform lib。正解：100ms 自续 `dispatch_after` 主队列轮询
     * 调 [reconcileAndEmit]——同一对账入口，timeControlStatus/item.status
     * Failed 边沿检测粒度 ≤100ms（500ms 周期观测继续作兜底）。
     */
    private var statusPollActive = false

    /**
     * 轮询链世代令牌——`dispatch_after` 已在途的块无法被 [release] 撤销，
     * 捕获本世代的旧块到期时校验失配即不再续链（<100ms 窗内
     * release→revive 不致叠出第二条永久轮询链）。
     */
    private var statusPollGen = 0

    private var timeObserverToken: Any? = null

    /**
     * `release()` 已摘观测链标记——`IosPlaybackHost.detachPlayer→release`
     * 后宿主再 `attachPlayer` 同一实例时经 [reviveAfterRelease] 复活
     * （detach 语义并非全量销毁——QueueManager 侧还可能在 attach 回放
     * 记账意图，观测链缺席即死 player）。
     */
    private var released = false

    private fun scheduleStatusPoll() {
        val gen = statusPollGen
        dispatch_after(
            dispatch_time(DISPATCH_TIME_NOW, STATUS_POLL_NS),
            dispatch_get_main_queue(),
        ) {
            if (statusPollActive && gen == statusPollGen) {
                reconcileAndEmit()
                scheduleStatusPoll()
            }
        }
    }

    /**
     * 观测链起步（100ms status 轮询 + 500ms 周期观测兜底）——init 与
     * [reviveAfterRelease] 共用；幂等（已活的链不重复挂接）。
     * 两条链都只到对账入口（`reconcileAndEmit` 边沿节流），不直发事件。
     */
    private fun ensureObserversRunning() {
        if (!statusPollActive) {
            statusPollActive = true
            scheduleStatusPoll()
        }
        if (timeObserverToken == null) {
            timeObserverToken = player.addPeriodicTimeObserverForInterval(
                interval = CMTimeMakeWithSeconds(PERIODIC_OBSERVER_SEC, PERIODIC_TIMESCALE),
                queue = dispatch_get_main_queue(),
                usingBlock = { reconcileAndEmit() },
            )
        }
    }

    init {
        // 100ms 状态轮询链 ＋ 500ms 周期观测兜底——都对账不直发
        //（edge 节流护住快照防抖语义）
        ensureObserversRunning()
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

    /**
     * ENDED 的失败派生面——与 [playbackState] 的失败 ENDED 分支同源供值：
     * `slot.failed`（解析/物化失败槽）或当前物化项 `status==Failed`。
     * `ended` 位 ENDED（自然播完/队尾截断/`removeItems` 删队尾当前项的
     * 结构性夹位）**恒不算失败派生**——`!ended` 前置排除：夹位可落在滞留
     * `slot.failed` 的旧失败槽上（结构编辑不复位槽面，仅 `activate`/
     * `startTerminalLinkHeal` 复位），不设防则结构性 ENDED 被滞留失败面
     * 误报失败派生 → QM 误留 `shouldBePlaying`（detach→attach 陈旧意图
     * 回放/`retryCurrent` 门误放行，F-02）。滞留 `slot.failed` 本身保留
     * ——再激活该槽仍走 [activate] 重解析支（死 item 不重载）。
     * 即原 `markEndedFromFailure` 挂起登记的收口：失败面自身即事实源，
     * 无需同帧先行置位的独立记账。
     */
    override val endedIsFailure: Boolean
        get() = !ended && (
            slots.getOrNull(logicalIndex)?.failed == true ||
                player.currentItem?.status == AVPlayerItemStatusFailed
            )

    override val isPlaying: Boolean
        get() = player.timeControlStatus == AVPlayerTimeControlStatusPlaying

    override val playWhenReady: Boolean get() = playWhenReadyFlag
    override val speed: Float get() = speedValue

    /**
     * ExoPlayer/FakeQueuePlayer 同口径：`repeatMode` 仅边沿上抛
     * `onRepeatModeChanged`（B3 回写链入口）——同值写由守卫吸收，QM 事件沿
     * 重断言（`refreshPlayback`/`attachPlayer`）幂等零成本、不成环。
     */
    override var repeatMode: Int
        get() = repeatModeFlag
        set(value) {
            if (repeatModeFlag == value) return
            repeatModeFlag = value
            listener?.onRepeatModeChanged(value)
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
                // ExoPlayer 契约：被删当前项有同下标后继（原下一项滑入）→
                // 顶替续播（位置归零）；原即队尾（移除后无同下标后继）→
                // 不顶替，落 ENDED——对齐 DidPlayToEnd REPEAT_OFF 队尾分支
                //（ended 位 + unload + onStateChanged，pWR 意图保留交
                // QueueManager ENDED 检出清理）。在途解析世代作废。
                activationGen++
                pendingResolve = false
                unloadCurrentItem()
                if (old >= slots.size) {
                    // logicalIndex 夹到新末位——与 QueueManager.afterRemove
                    //（min(currentIndex, newSize-1)）同口径
                    logicalIndex = slots.size - 1
                    pendingSeekMs = 0
                    ended = true
                } else {
                    activate(old, 0)
                }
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
        if (player.currentItem != null && !pendingResolve) {
            // ENDED 态真 seek 转 READY（ExoPlayer 同口径）——否则 play() 走 ended
            // 分支 activate(0, 0) 把位置吞回 0
            ended = false
            player.seekToTime(msToCm(ms), zeroCm(), zeroCm())
        } else {
            // 解析在途——物化落地时随 pendingSeekMs 应用。P6 自愈重解析期间旧
            // item 仍在占位（currentItem 非空但已死）——用户 seek 意图优先于
            // 自愈捕获的失败时刻位，落 pendingSeekMs 由落地统一应用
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
        setPlayWhenReady(true)
        // ENDED 恢复：B1 产品决策=回队首重播（整队从头，非重播尾曲）——回落点
        // 由 common `QueueOps.endedReplayIndex` 单源裁决（QueueManager
        // playOrRestartEnded 的 seekToIndex 与 ExoQueuePlayer.play() ENDED 兜底
        // 同口径；单曲队列 index0=同曲语义不变）。
        val replayIndex = QueueOps.endedReplayIndex(
            replayAllowed = ended,
            hasCurrent = logicalIndex in slots.indices,
        )
        when {
            // 走 `activateAndReport`——index≠0 时上抛 onItemTransition，QM
            // currentIndex 回写 + queueId 边沿（退避作废等）依此触发，
            // 与 onItemDidEnd REPEAT_ALL 回卷支同口径（旧 activate 静默漏报）
            replayIndex != null -> activateAndReport(replayIndex, 0)
            // 失败槽恢复：物化项 Failed/解析失败（`slot.failed` → 派生 ENDED，
            // `ended` 位未置、currentItem 仍占位但已死）——若直走
            // `player.currentItem != null` 支，`applyPlayWhenReady` 是对死
            // item `playImmediatelyAtRate` 静默不动（死链假恢复缺陷）；
            // 经 `activate` 重解析重建（失败支清 playerItem→resolveSlot）——
            // 对齐 android ExoPlayer IDLE+prepare 的重试语义
            logicalIndex in slots.indices && slots[logicalIndex].failed ->
                activate(logicalIndex, 0)
            player.currentItem != null -> {
                applyPlayWhenReady()
                // P6② play() 恢复路径超龄终链刷新：签发龄过线的槽后台重解析
                // +重建 item stage 备用——不阻塞本次 play、不顶替在播项；旧链
                // 若已死由失败自愈直接换装 staged item（恢复失败时刻位置）
                loadedSlot?.let(::maybeRefreshStaleLink)
            }
            // 解析在途——物化落地时 applyPlayWhenReady
            pendingResolve -> Unit
            // items 经 insertItems 进未备播放器（空队列首插）——补激活
            logicalIndex in slots.indices -> activate(logicalIndex, pendingSeekMs)
        }
        emitStateChanged()
    }

    override fun pause() {
        setPlayWhenReady(false)
        player.pause()
        emitStateChanged()
    }

    override fun stop() {
        activationGen++
        setPlayWhenReady(false)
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
     * 由宿主释放。幂等；**非单向不可逆**——detach→release 后宿主再
     * `attachPlayer` 同一实例时经 [reviveAfterRelease] 复活观测链
     * （IosPlaybackHost.attachPlayer 起始步调用）。
     */
    fun release() {
        if (released) return
        released = true
        activationGen++
        cancelAllResolves()
        timeObserverToken?.let { player.removeTimeObserver(it) }
        timeObserverToken = null
        statusPollActive = false
        statusPollGen++   // 在途 dispatch_after 旧块到期校验失配→不续链
        unloadCurrentItem()
        listener = null
    }

    /**
     * release 复活口——归 `IosPlaybackHost.attachPlayer` 起始步调用：release
     * 摘掉的两条后台观测链（status 轮询/periodic observer）复位重挂；
     * 未 release 时幂等零成本。不复活 item 通知观测（per-item 随下次
     * `loadSlot` 重建）与 listener（`QueueManager.attachPlayer` 内自重挂）。
     */
    internal fun reviveAfterRelease() {
        if (!released) return
        released = false
        ensureObserversRunning()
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
        slot.healInFlight = false  // P6：新激活意图取代在途/挂起的自愈期，失败重入门复位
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
     *
     * P6①：`forceRefresh=true` 为终链自愈口——先逐出正缓存项再重打（刚失败
     * 的死链不得经 60s TTL 原样喂回），成功落地即把槽标 `linkHealed`（自愈
     * 产物链再失败不再二次自愈）。
     * P6③：非自愈解析命中正缓存且条目龄 ≥ `CACHE_PREWARM_AGE_MS` → 后台
     * forceRefresh 静默回写新链预热——下次激活/自愈不再吃快到期条目
     * （预热失败静默，失败面由①兜底）。
     */
    private fun resolveSlot(slot: Slot, gen: Long, forceRefresh: Boolean = false) {
        slot.resolveJob?.cancel()
        slot.resolveJob = scope.launch {
            val result = runCatching {
                resolver.resolve(slot.queueItem.track.id, forceRefresh = forceRefresh)
            }
            if (result.exceptionOrNull() is kotlin.coroutines.cancellation.CancellationException) {
                return@launch
            }
            // P6③：正缓存命中项缓存龄（只读探视，不动 LRU 序）——新写条目
            // 龄≈0、file:// 不入缓存为 null；兼作终链「签发时点」换算基准
            val hitAgeMs = if (result.isSuccess) {
                resolver.cacheEntryAgeMs(slot.queueItem.track.id)
            } else {
                null
            }
            if (hitAgeMs != null && hitAgeMs >= CACHE_PREWARM_AGE_MS) {
                // 命中条目近 TTL——后台刷新回写正缓存（不阻塞本次物化/播放）
                scope.launch {
                    runCatching {
                        resolver.resolve(slot.queueItem.track.id, forceRefresh = true)
                    }
                }
            }
            // 物化段钉主线程——scope 装配面若给错 dispatcher 也不越约
            withContext(Dispatchers.Main) {
                if (slots.none { it === slot }) return@withContext   // 槽已移除——丢弃
                slot.healInFlight = false
                result.fold(
                    onSuccess = { stream ->
                        val buildResult = runCatching { buildPlayerItem(stream) }
                        slot.playerItem = buildResult.getOrNull()
                        if (slot.playerItem == null) {
                            slot.failed = true
                        } else {
                            // P6：记终链与签发时点（命中项按 atMs 回填真实签发
                            // 时点）；自愈产物链标 linkHealed——再失败即失败面
                            slot.terminalUri = stream.uri
                            slot.linkIssuedAtMs = resolver.nowMs() - (hitAgeMs ?: 0)
                            slot.linkHealed = forceRefresh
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

    /**
     * P6②：`play()` 恢复路径对「超龄终链」后台刷新——vault 滑动 TTL 2h，
     * 客户端只见观察签发时点（resolve/预热捕获时），取 ≈75%（90min）为
     * 「接近滑动 TTL」触发线。只 stage 不换装：旧 item 在播不动它
     * （`不阻塞 play`）；旧链若已死，失败自愈直接换装 staged item 免解析。
     * file:// 直链无过期不刷；解析/刷新在途、自愈在途、槽已败均不叠加。
     */
    private fun maybeRefreshStaleLink(slot: Slot) {
        if (slot.failed || slot.healInFlight) return
        if (slot.resolveJob?.isActive == true) return
        val uri = slot.terminalUri ?: return
        if (!uri.startsWith("http://") && !uri.startsWith("https://")) return
        if (resolver.nowMs() - slot.linkIssuedAtMs < STALE_LINK_REFRESH_MS) return
        val oldItem = slot.playerItem ?: return
        slot.resolveJob = scope.launch {
            // resolveSlot/再激活会 cancel 本 job——挂起点传播取消即自然落空
            val stream = runCatching {
                resolver.resolve(slot.queueItem.track.id, forceRefresh = true)
            }.getOrNull() ?: return@launch
            val staged = runCatching { buildPlayerItem(stream) }.getOrNull()
                ?: return@launch
            withContext(Dispatchers.Main) {
                // 槽移除/链接面已被更新（自愈落地/再激活）→ 弃 stage 防回盖
                if (slots.none { it === slot } || slot.playerItem != oldItem) {
                    return@withContext
                }
                slot.playerItem = staged
                slot.terminalUri = stream.uri
                slot.linkIssuedAtMs = resolver.nowMs()
                slot.linkHealed = false          // 新链新预算——非自愈产物
            }
        }
    }

    /** 物化项装载：换项+观测挂载+起始位置+播放意图（幂等——同 item 不重复换） */
    private fun loadSlot(slot: Slot) {
        val item = slot.playerItem ?: return
        // ObjC 同例判定用 `!=`（isEqual→指针相等）而非 `!==`——K/N 每次取
        // `player.currentItem` 均产新 Kotlin 包装（W3 iosTest 实证
        // `selfIdentity=false`），`!==` 恒真使同项短路形同虚设
        if (player.currentItem != item) {
            unloadCurrentItem()
            player.replaceCurrentItemWithPlayerItem(item)
            attachItemObservers(item)
            loadedItem = item
        }
        loadedSlot = slot
        // AVPlayerItem.currentTime 跨 replaceCurrentItemWithPlayerItem 持久保留——
        // 无条件归位（0 位对新 item 无副作用），否则滞留位续播触发瞬时
        // DidPlayToEnd 连跳 / REPEAT_ALL 空转 / ENDED 恢复播空
        player.seekToTime(msToCm(pendingSeekMs), zeroCm(), zeroCm())
        pendingSeekMs = 0
        applyPlayWhenReady()
        reconcileAndEmit()
    }

    /**
     * playWhenReady 边沿写口——只在翻转时上报 `onPlayWhenReadyChanged`（iOS 外部
     * 控制：锁屏/音频中断皆经 QueueManager→player.pause()，边沿由此回写
     * shouldBePlaying 消漂移；同值写幂等不上报）。须先于 emitStateChanged
     * 调用，让对账读到已落定的意图位。
     */
    private fun setPlayWhenReady(value: Boolean) {
        if (playWhenReadyFlag == value) return
        playWhenReadyFlag = value
        listener?.onPlayWhenReadyChanged(value)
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
        detachItemObservers()
        loadedItem = null
        loadedSlot = null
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
        // item `status` 变化无通知等价物——由 [scheduleStatusPoll] 100ms 轮询
        // `item.status == AVPlayerItemStatusFailed` 经 [reconcileAndEmit] 捕获。
    }

    private fun detachItemObservers() {
        val center = NSNotificationCenter.defaultCenter
        itemObserverTokens.forEach { center.removeObserver(it) }
        itemObserverTokens = emptyList()
    }

    /** DidPlayToEnd → 推进/循环/结束；只对仍居 current 的物化项响应（防陈旧通知） */
    private fun onItemDidEnd(item: AVPlayerItem) {
        val slot = loadedSlot
        // 通知 `object` 经 K/N 包装亦为新实例——同例判定须 `!=`（isEqual），
        // `!==` 会误拒仍在 current 的真物化项致 DidPlayToEnd 静默吞没
        if (item != loadedItem || slot == null) return
        val idx = slots.indexOfFirst { it === slot }
        if (idx < 0 || idx != logicalIndex) return
        // P6① 补：播完路径携终链死信（errorLog 末条 401/403/404——服务端截断
        // 或尾段请求撞过期）→ 同走一次自愈（续位=失败时刻位，落地后自然再触
        // DidPlayToEnd 推进——有界不成环）。自愈门与 handleLoadedItemFailure
        // 同口径（含 `!failed`——已败槽若放行自愈，resolve 成功续播后 failed
        // 残留会把 playbackState 钉死 ENDED）；保持内联不走统一入口——非嫌疑
        // 分支语义不同：此处落正常推进/循环/结束，统一入口落失败面
        if (!slot.failed && !slot.linkHealed && !slot.healInFlight &&
            isTerminalLinkSuspect(item, item.error)) {
            startTerminalLinkHeal(slot, item)
            reconcileAndEmit()
            return
        }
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

    /** FailedToPlayToEndTime——终链死信先自愈，否则记错误面+归因上报+状态对账 */
    private fun onItemFailed(item: AVPlayerItem, notification: NSNotification?) {
        val err = notification?.userInfo
            ?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey) as? NSError
            ?: item.error
        handleLoadedItemFailure(item, err)
    }

    /**
     * 物化项失败统一入口（`FailedToPlayToEndTime` 通知 + `status` 轮询→Failed
     * 边沿经 [reconcileAndEmit] 汇入）。P6①：携终链死信（errorLog 末条
     * 401/403/404 或 underlying 链 NSURLErrorDomain 映射码）且本链未自愈过 →
     * [startTerminalLinkHeal] 自愈一次（归因序贯约定：自愈先跑，再失败才经
     * [reportItemFailure] 进归因面）；否则记 `slot.failed` + `lastPlaybackError`
     * 走既有失败面（ENDED——防永久 BUFFERING 转圈）+ 归因上报。幂等：`failed`/
     * `healInFlight` 门防「通知+status 轮询双到」「周期观测」重入。
     */
    private fun handleLoadedItemFailure(item: AVPlayerItem, error: NSError?) {
        if (item != loadedItem) return   // ObjC 同例用 isEqual——见 loadSlot 注
        val slot = loadedSlot ?: return
        if (slot.failed || slot.healInFlight) return
        if (!slot.linkHealed && isTerminalLinkSuspect(item, error)) {
            startTerminalLinkHeal(slot, item)
        } else {
            slot.failed = true
            lastPlaybackError = error?.localizedDescription
                ?: "playback failed"
            reportItemFailure(error = error, item = item)
        }
        reconcileAndEmit()
    }

    /**
     * P6 终链过期嫌疑判定：errorLog 末条有效 HTTP 事件（`errorStatusCode>0`；
     * ≤0=非 HTTP 层错误）∈{401,403,404}——与 `IosPlaybackErrorMapper` 同源
     * 口径；errorLog 缺失（自定义 ResourceLoader 路径可为 nil）→ 沿 NSError
     * underlying 链查 `NSURLErrorDomain` 映射（s2 实测 -1100=404 vault 过期、
     * -1012/-1013=401 鉴权拒）。401 计入：x-download-token 轮换后旧 item 注的
     * 是旧凭据，重建即重读 `downloadToken()`——单次自愈有界，真会话失效仍
     * 由失败面收口。
     */
    private fun isTerminalLinkSuspect(item: AVPlayerItem, error: NSError?): Boolean {
        val logStatus = item.errorLog()?.events
            ?.filterIsInstance<AVPlayerItemErrorLogEvent>()
            ?.lastOrNull { it.errorStatusCode > 0 }
            ?.errorStatusCode?.toInt()
        if (logStatus == 401 || logStatus == 403 || logStatus == 404) return true
        val mapped = error?.underlyingChain()
            ?.mapNotNull { it.httpStatusFromUrlErrorCode() }
            ?.firstOrNull()
        return mapped == 401 || mapped == 403 || mapped == 404
    }

    /**
     * P6 自愈：失败时刻位置落 `pendingSeekMs`（落地由 `loadSlot` 续位）；槽内
     * 已有 stage 的新链 item（`maybeRefreshStaleLink` 备用件）→ 免解析直接换装，
     * 消费即标 `linkHealed`；否则 `pendingResolve`（对账面 BUFFERING）+
     * forceRefresh 重解析。世代不 bump——本激活内自愈，新激活自然作废在途落地。
     */
    private fun startTerminalLinkHeal(slot: Slot, item: AVPlayerItem) {
        pendingSeekMs = cmToMs(item.currentTime()).coerceAtLeast(0)
        // 自愈启动即取代槽位既有失败裁决——activate 解析支的同款复位口径
        // （staged 换装/forceRefresh 落地两条成功链共用此复位；两道自愈门
        // 已保 failed==false，本写为防御——自愈解析失败由 onFailure 重记）
        slot.failed = false
        val staged = slot.playerItem
        if (staged != null && staged != item) {   // staged==失败 item 同例则不可换装
            slot.linkHealed = true
            loadSlot(slot)
            return
        }
        slot.healInFlight = true
        pendingResolve = true
        resolveSlot(slot, activationGen, forceRefresh = true)
    }

    // ── 终链→AVPlayerItem（S2 定案③凭据注入）──

    /**
     * `ResolvedStream.uri` → `AVURLAsset` → `AVPlayerItem`。http(s) 终链且
     * 命中门控 → `AVURLAssetHTTPHeaderFieldsKey` 注 Cookie/x-download-token
     * （外加 `ResolvedStream.headers` 预留位；`mergeTerminalHeaders` 会过滤
     * 预留位里的会话凭据头——非 gated 终链不经 AVPlayer 外带上游 Cookie/
     * token，AVPlayer 不经过 Ktor 出站闸）；file:// 与外部 provider 终链裸建。
     */
    private fun buildPlayerItem(stream: ResolvedStream): AVPlayerItem {
        val url = NSURL.URLWithString(stream.uri)
            ?: throw IllegalArgumentException("malformed stream uri: ${redactUrlForLog(stream.uri)}")
        // S2③+M2 注入门控：`serverCredentialHeaders` 共享件（`core/network/`——
        // 终链 host==本仓服务端且路径命中媒体/受护段才注 Cookie/x-download-token；
        // /audio-proxy/ vault 路径鉴权公开读不注入，消注入头随跟跳外泄面）。
        // `mergeTerminalHeaders` 统一剔除预留位中的门控头（上游 Cookie/token/
        // Authorization 不得借 AVURLAsset 绕过「vault 不注入」的保证）。
        val headers = mergeTerminalHeaders(
            stream.headers,
            serverCredentialHeaders(serverUrlProvider, sessionCookies, downloadToken, stream.uri),
        )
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

    // ── 上报/对账 ──

    private fun emitStateChanged() {
        lastEmitted = Triple(playbackState, isPlaying, durationMs)
        listener?.onStateChanged()
    }

    /** 边沿节流对账——异步源（status 轮询/通知/周期观测）只在派生态变化时上报 */
    private fun reconcileAndEmit() {
        // P6：item `status`→Failed 边沿（scheduleStatusPoll 轮询检出）与
        // FailedToPlayToEndTime 通知同判——status 先变而通知未到（或装载即失败
        // 无通知）时这里兜底切失败处理；
        // 内部 failed/healInFlight 门幂等防「通知+轮询双到」与周期轮询重入；
        // 落面分支经 handleLoadedItemFailure -> reportItemFailure 归因上报
        loadedItem?.takeIf { it.status == AVPlayerItemStatusFailed }
            ?.let { handleLoadedItemFailure(it, it.error) }
        val snap = Triple(playbackState, isPlaying, durationMs)
        if (snap != lastEmitted) {
            lastEmitted = snap
            listener?.onStateChanged()
        }
    }

    /**
     * 失败面统一出口——每次激活至多上报一次（`activate`/`stop`/`clear` 重置）。
     * [item] 非空时携其 `errorLog()`（httpStatus 提取面）与 `AVURLAsset` 终链
     * URL（媒体链 401 的 host 证据面——取证钉失败 item 本体而非
     * `slot.terminalUri`：P6 staged 换装会让 terminalUri 先行漂移指到新链，
     * 失败链的 host 证物必须取自死 item；resolveError 路径未产终链 → null）。
     * 调用点均在主线程（resolve 物化段/轮询对账/通知 onMain），reporter 内部
     * 自行 `Dispatchers.Main.immediate` 分发，线程语义双保险。
     */
    private fun reportItemFailure(
        error: NSError?,
        item: AVPlayerItem?,
        resolveError: Throwable? = null,
    ) {
        if (failureReported) return
        failureReported = true
        val failedUri = (item?.asset as? AVURLAsset)?.URL?.absoluteString
        failureReporter?.invoke(error, item?.errorLog(), resolveError, failedUri)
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
        /** 状态轮询间隔——100ms，reconcile 只在边沿上报故廉价 */
        private const val STATUS_POLL_NS = 100L * 1000 * 1000

        /**
         * P6③ 正缓存近 TTL 预热线——`TTL_MS` 的 80%（48s）：resolve 命中条目
         * 龄过线即后台 forceRefresh 回写，下次激活/自愈不再吃快到期条目。
         */
        private const val CACHE_PREWARM_AGE_MS = StreamUrlResolver.TTL_MS * 4 / 5

        /**
         * P6② `play()` 恢复路径「超龄终链」触发线——spec「age 接近滑动 TTL」：
         * vault 滑动 TTL 2h 的 ~75%（90min）。客户端只见观察签发时点（resolve/
         * 预热捕获时刻），服务端滑动余量不可知——过线即后台重物化备用，
         * 漏判方向由失败自愈兜底（R-15）。
         * 时钟域已知取舍：`nowMs`（`platformMonotonicMillis`）iOS 侧基
         * `systemUptime`——深睡停走，「暂停隔夜→恢复」实测签发龄偏小、
         * 预刷新漏触发——属保守方向，该漏判同样由①失败自愈兜底。
         */
        private const val STALE_LINK_REFRESH_MS = 90L * 60 * 1000
        /**
         * `AVURLAssetHTTPHeaderFieldsKey` 字面量——该 iOS13+ extern 常量未被
         * K/N platform lib 导出；options dict 的 key 本就是这个字符串值。
         */
        private const val HTTP_HEADER_FIELDS_KEY = "AVURLAssetHTTPHeaderFieldsKey"
        /** 曲长未知时 seekCurrentToEnd 的兜底目标——远超任何时长即触发自然结束 */
        private val SEEK_END_FALLBACK_CM = CMTimeMakeWithSeconds(1.0e12, 1)
    }
}
