package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import io.github.aimkiray.meowsync.core.data.QueueSnapshotEntity
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.download.PlatformFile
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateBody
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.model.AiStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthMeResponse
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthUserResponse
import io.github.aimkiray.meowsync.core.model.CredentialsBody
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.ImportPlaylistBody
import io.github.aimkiray.meowsync.core.model.LyricCandidatesResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.LyricManualPickBody
import io.github.aimkiray.meowsync.core.model.MatchStateResponse
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.QqStatusResponse
import io.github.aimkiray.meowsync.core.model.RetryMatchBody
import io.github.aimkiray.meowsync.core.model.RetryMatchResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistsResponse
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongMetaBody
import io.github.aimkiray.meowsync.core.model.SongMetaResponse
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.SyncPushRequest
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.model.UnlockCandidatesResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualHitResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualPickBody
import io.github.aimkiray.meowsync.core.model.UnlockResolveMediaResponse
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject

/** `QueuePlayer` fake——记录调用序列 + 镜像 items/currentIndex 供断言 */
class FakeQueuePlayer : QueuePlayer {
    val ops = mutableListOf<String>()
    var items: List<QueueItem> = emptyList()

    /**
     * 调用线程归属探针（common 无线程/闩表达，expect/actual 收口——
     * androidUnitTest=JUC 原实现，iosTest=NSLock 等价面）。
     */
    private val threadProbe = ThreadProbe()

    /** 调用线程记录（`<op>@<线程名>` 快照）——QueuePlayer 应用-looper 违归回归断言用 */
    val opThreads: List<String> get() = threadProbe.opThreads

    /**
     * 与 [opThreads] 等长对齐的调用线程引用——线程名不可用于归属断言：协程调试
     * 探针（`kotlinx-coroutines-debug`，全量跑时由 runTest 链路装入）会把执行中
     * 线程名改写成 `fake-main @coroutine#N`，归属只能比 `Thread` 引用同一性。
     */
    val opThreadRefs: List<Any> get() = threadProbe.opThreadRefs

    /** 断言辅助：等指定前缀的 player 调用出现（跨线程事件通道，await 须带超时防挂死） */
    fun expect(opPrefix: String): OpLatch = threadProbe.expect(opPrefix)

    private fun rec(op: String) = threadProbe.record(op)

    override var listener: QueuePlayerListener? = null
    override val currentQueueId: Long? get() = items.getOrNull(currentIndex)?.queueId
    override var currentIndex: Int = -1
    override var positionMs: Long = 0
    override var durationMs: Long = 180_000
    override var bufferedPositionMs: Long = 0
    override var playbackState: Int = QueuePlayer.STATE_IDLE
        set(value) {
            field = value
            // ENDED 出场即失败面消解（setQueue/seekTo*/stop 的 ENDED→非ENDED
            // 转写同口径清——对齐 IosQueuePlayer `activate` 复位 `slot.failed`）
            if (value != QueuePlayer.STATE_ENDED) endedIsFailure = false
        }
    /**
     * 失败派生 ENDED 等价物（`IosQueuePlayer` 的 `slot.failed` 位等价面）——
     * 测试直写 true + `playbackState = STATE_ENDED` 即复刻 iOS「失败槽派生
     * ENDED」序，钉 `QueueManager` 意图对账的 `clearsPlayIntentOnEnded` 分支。
     */
    override var endedIsFailure: Boolean = false
    override var isPlaying: Boolean = false
    override var playWhenReady: Boolean = false
    private var _speed: Float = 1f
    override val speed: Float get() = _speed

    // Fake 的出厂音量取持久化默认值；同值写与 Exo 一样无边沿，也不污染操作序列
    private var _volume: Float = PIXEL_PLAYBACK_VOLUME_DEFAULT
    /**
     * ExoPlayer 同语义：赋值写生效值（钳 [0,1]）并仅边沿上抛 `onVolumeChanged`——
     * 测试直写即模拟外部控制器；QM 命令路径的同值回声由镜像守卫吸收。
     */
    override var volume: Float
        get() = _volume
        set(value) {
            val clamped = clampPlaybackVolume(value)
            if (_volume == clamped) return
            ops += "setVolume($clamped)"
            rec("setVolume")
            _volume = clamped
            listener?.onVolumeChanged(clamped)
        }

    private var _repeatMode: Int = QueuePlayer.REPEAT_OFF
    /**
     * ExoPlayer 同语义：仅边沿上抛 `onRepeatModeChanged`（同值写空转）——
     * 测试直写 `player.repeatMode` 即模拟通知循环钮/SystemUI 等外部控制器
     * 径路，驱动 `QueueManager` B3 回写链（镜像+偏好写穿）可被钉测断言。
     */
    override var repeatMode: Int
        get() = _repeatMode
        set(value) {
            if (_repeatMode == value) return
            _repeatMode = value
            listener?.onRepeatModeChanged(value)
        }

    override fun setQueue(items: List<QueueItem>, startIndex: Int, startPositionMs: Long) {
        ops += "setQueue(${items.size},$startIndex,$startPositionMs)"
        rec("setQueue")
        // ExoPlayer 同口径：setMediaItems 换 timeline 即出 ENDED（新队列新生命周期）
        if (playbackState == QueuePlayer.STATE_ENDED) playbackState = QueuePlayer.STATE_IDLE
        this.items = items
        val old = currentIndex
        currentIndex = if (items.isEmpty()) -1 else startIndex.coerceIn(0, items.size - 1)
        positionMs = startPositionMs
        if (currentIndex != old && currentIndex >= 0) listener?.onItemTransition(currentIndex)
        listener?.onStateChanged()
    }

    override fun insertItems(index: Int, items: List<QueueItem>) {
        ops += "insertItems($index,${items.size})"
        rec("insertItems")
        this.items = this.items.toMutableList().apply { addAll(index, items) }
        if (currentIndex < 0 && this.items.isNotEmpty()) {
            currentIndex = 0
            listener?.onItemTransition(0)
        }
    }

    override fun removeItems(fromIndex: Int, count: Int) {
        ops += "removeItems($fromIndex,$count)"
        rec("removeItems")
        val old = currentIndex
        val removedCurrent = currentIndex in fromIndex until (fromIndex + count)
        items = items.toMutableList().apply {
            repeat(count) { if (fromIndex < size) removeAt(fromIndex) }
        }
        currentIndex = when {
            items.isEmpty() -> -1
            removedCurrent -> old.coerceAtMost(items.size - 1)
            fromIndex + count <= old -> old - count
            else -> old
        }
        // ExoPlayer 契约（IosQueuePlayer 同口径）：被删当前即队尾、无同下标
        // 后继 → ENDED 经事件通道上报（QueueManager ENDED 检出清意图）。
        // 结构性 ENDED = iOS `ended` 位等价物——恒非失败派生，清
        // endedIsFailure（F-02：滞留失败面不得把结构性 ENDED 误判成失败派生）
        if (removedCurrent && items.isNotEmpty() && old >= items.size) {
            playbackState = QueuePlayer.STATE_ENDED
            endedIsFailure = false
            listener?.onStateChanged()
        }
        if (removedCurrent || currentIndex != old) listener?.onItemTransition(currentIndex)
    }

    override fun moveItem(fromIndex: Int, toIndex: Int) {
        ops += "moveItem($fromIndex,$toIndex)"
        rec("moveItem")
        items = items.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
    }

    override fun seekToIndex(index: Int, positionMs: Long) {
        ops += "seekToIndex($index,$positionMs)"
        rec("seekToIndex")
        // ExoPlayer 同口径：ENDED 态下 seek 使播放态出 ENDED 回落 READY——
        // 「先 seek 复位再播」的前置半拍（见 play() 的 ended-stuck 注）
        if (playbackState == QueuePlayer.STATE_ENDED) playbackState = QueuePlayer.STATE_READY
        val old = currentIndex
        currentIndex = index
        this.positionMs = positionMs
        if (index != old) listener?.onItemTransition(index)
    }

    override fun seekToPosition(positionMs: Long) {
        ops += "seekToPosition($positionMs)"
        rec("seekToPosition")
        if (playbackState == QueuePlayer.STATE_ENDED) playbackState = QueuePlayer.STATE_READY
        this.positionMs = positionMs
    }

    /**
     * 换源重物化（§5.2）——记录面照常记账（ops+rec 先于闸：F-01 起 QM 对
     * 非 current 同 id 项也调本口走「清物化支」，ops 序即该调用面的可测缝）；
     * fake 无物化槽模型，非 current 项行为 no-op（契约闸）。
     * [refreshItemInterceptor] 是物化序列间隙的平台事件注入缝——测试挂
     * `flipPlayWhenReady`/ENDED 检出沿模拟「间隙改写 QM 记账意图」，钉
     * `QueueManager.refreshCurrentStream` 的序列尾重断言；也可 throw 模拟
     * 平台层异常（F-04 runCatching 护栏钉）。
     */
    var refreshItemInterceptor: ((Int) -> Unit)? = null

    override fun refreshItem(index: Int) {
        ops += "refreshItem($index)"
        rec("refreshItem")
        if (index != currentIndex) return
        // ENDED → READY 转写（重物化=新生命周期——setQueue/seekTo* 的 ENDED 出清同口径）
        if (playbackState == QueuePlayer.STATE_ENDED) playbackState = QueuePlayer.STATE_READY
        refreshItemInterceptor?.invoke(index)
        listener?.onStateChanged()
    }

    override fun seekCurrentToEnd() {
        ops += "seekToEnd"
        rec("seekToEnd")
        positionMs = durationMs
        // loop NONE 越界 hack = 自然播完等价物——ExoPlayer seek 至曲尾经
        // DidPlayToEnd 落 ENDED；fake 同口径置位并经事件通道上报（钉
        // QueueManager「ENDED 检出清 shouldBePlaying」回归）。自然 ENDED
        // 非失败派生——清 endedIsFailure（F-02 `ended` 位口径）
        playbackState = QueuePlayer.STATE_ENDED
        endedIsFailure = false
        listener?.onStateChanged()
    }

    /**
     * 自然播完模拟（平台 item-ended 等价物——ExoPlayer auto-advance /
     * AVPlayer DidPlayToEnd 同通道）：
     * - REPEAT_ONE → 同曲 seek0 重播（ExoPlayer 发 REASON_REPEAT
     *   transition——同下标上报，QueueManager 侧天然 no-op）
     * - 有后继 → transition(next)（两 repeat 模式同推进）
     * - 无后继 → REPEAT_ALL 回卷 transition(0)；否则落
     *   ENDED+onStateChanged（pWR 残留对齐 ExoPlayer——ENDED 检出
     *   清 shouldBePlaying 回归锚）
     */
    fun simulateNaturalEnd() {
        when (repeatMode) {
            QueuePlayer.REPEAT_ONE -> {
                positionMs = 0
                listener?.onItemTransition(currentIndex)
            }
            else -> {
                val next = currentIndex + 1
                when {
                    next < items.size -> {
                        currentIndex = next
                        positionMs = 0
                        listener?.onItemTransition(next)
                    }
                    repeatMode == QueuePlayer.REPEAT_ALL && items.isNotEmpty() -> {
                        currentIndex = 0
                        positionMs = 0
                        listener?.onItemTransition(0)
                    }
                    else -> {
                        // REPEAT_OFF 队尾自然播完——`ended` 位等价物，
                        // 非失败派生（F-02 口径：endedIsFailure 随位清）
                        playbackState = QueuePlayer.STATE_ENDED
                        endedIsFailure = false
                        listener?.onStateChanged()
                    }
                }
            }
        }
    }

    override fun clear() {
        ops += "clear"
        rec("clear")
        items = emptyList()
        currentIndex = -1
    }

    override fun setSpeed(speed: Float) {
        ops += "setSpeed($speed)"
        rec("setSpeed")
        _speed = speed
    }

    /**
     * pWR 边沿上报（对齐 ExoQueuePlayer.onPlayWhenReadyChanged /
     * IosQueuePlayer.setPlayWhenReady——同值写不上抛）；测试可用本钩模拟
     * 外部控制改意图（通知栏暂停/音频焦点）驱动 QueueManager 记账回写。
     */
    fun flipPlayWhenReady(value: Boolean) {
        if (playWhenReady == value) return
        playWhenReady = value
        listener?.onPlayWhenReadyChanged(value)
    }

    override fun play() {
        // 平台 no-op 语义模拟（media3 play()≡setPlayWhenReady(true)，ENDED
        // 态不出）：ENDED 且无前置 seek 出 ENDED → 记 `play-ended-stuck`
        // 并留 ENDED——钉测据此验「先 seek 复位再播」，假绿无处遁形；
        // pWR 仍置位（setPlayWhenReady 生效是真，事件边沿照常上报）
        if (playbackState == QueuePlayer.STATE_ENDED) {
            ops += "play-ended-stuck"
            rec("play-ended-stuck")
            flipPlayWhenReady(true)
            return
        }
        ops += "play"
        rec("play")
        flipPlayWhenReady(true)
        isPlaying = true
    }

    override fun pause() {
        ops += "pause"
        rec("pause")
        flipPlayWhenReady(false)
        isPlaying = false
    }

    override fun stop() {
        ops += "stop"
        rec("stop")
        flipPlayWhenReady(false)
        isPlaying = false
        playbackState = QueuePlayer.STATE_IDLE
    }
}

/** `QueueSnapshotDao` fake——`save()` 走接口默认实现（经 `upsert` 收口） */
class FakeQueueSnapshotDao : QueueSnapshotDao {
    var stored: QueueSnapshotEntity? = null
    var saveCount = 0
    var beforeUpsert: (suspend (QueueSnapshotEntity) -> Unit)? = null

    override suspend fun upsert(entity: QueueSnapshotEntity) {
        beforeUpsert?.invoke(entity)
        stored = entity
        saveCount++
    }

    override suspend fun get(): QueueSnapshotEntity? = stored
    override suspend fun clear() {
        stored = null
    }
}

/** `LocalFileLocator` fake——audio/cover/lyrics 工件表驱动（`PlatformFile` 于 Android=java.io.File） */
class FakeLocalFileLocator : LocalFileLocator {
    val audioFiles = mutableMapOf<String, PlatformFile>()
    val coverFiles = mutableMapOf<String, PlatformFile>()
    val lyricFiles = mutableMapOf<String, PlatformFile>()

    override suspend fun audioFile(trackId: String): PlatformFile? = audioFiles[trackId]
    override suspend fun coverFile(trackId: String): PlatformFile? = coverFiles[trackId]
    override suspend fun lyricsFile(trackId: String): PlatformFile? = lyricFiles[trackId]
    override suspend fun entry(trackId: String): DownloadEntity? = null
    override fun observeDownloads(): Flow<List<DownloadEntity>> = flowOf(emptyList())
    override suspend fun markComplete(trackId: String) {}
}

/** `ServerUrlProvider` fake——commonMain 内存版（`absoluteUrl`/`StreamUrlResolver` 底口） */
class FakeServerUrlProvider(var url: String? = null) : ServerUrlProvider {
    override fun currentHttpUrlString(): String? = url
}

/**
 * 工件探测闸测试装配——真实 [ServerArtifactProber] 配窄 fake：
 * `songDownloadStatus`/`headSongArtifact` 走 api handler 编程面；绑定判决
 * 默认 `NotBound`（换 Bound/Failed 钉分腿场景）；时钟注入供 TTL/未来戳钉测。
 * [settings] 为 br-gate `audioQuality` 快照源——默认内存空偏好
 * （`DEFAULT_AUDIO_QUALITY` 高档）；切档钉测传入自备实例后
 * `setAudioQuality` 改写。
 */
fun testArtifactProber(
    api: MeowSyncApi,
    urlProvider: ServerUrlProvider,
    bindings: ManualBindingProbe = ManualBindingProbe { ManualProbe.NotBound },
    clock: () -> Long = { 0L },
    logger: DownloadLogger = DownloadLogger.NOOP,
    settings: SettingsRepository = testSettingsRepository(),
): ServerArtifactProber =
    ServerArtifactProber(api, bindings, urlProvider, settings, clock, logger)

/** `ConnectivityObserver` fake——`isOnlineNow` 为唯一被测面 */
class FakeConnectivityObserver(var online: Boolean = true) : ConnectivityObserver {
    override val isOnline: Flow<Boolean> get() = MutableStateFlow(online)
    override fun isOnlineNow(): Boolean = online
    override fun isUnmeteredNow(): Boolean = true
}

/** 内存 `DataStore<Preferences>`——真 `SettingsRepository` 的读口载体 */
class FakePrefsDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        val next = transform(state.value)
        state.value = next
        return next
    }
}

/**
 * 内存载体 `SettingsRepository`——`KeyValueStore` expect 类构造面仅平台
 * 可见，双端 actual 收口（androidUnitTest=`MapSharedPreferences`，
 * iosTest=随机 NSUserDefaults suite）。QueueManager 等偏好链钉测用；
 * 默认参数只在 expect 面声明。
 */
expect fun testSettingsRepository(
    initial: Preferences = emptyPreferences(),
    ioDispatcher: CoroutineDispatcher = platformIoDispatcher,
): SettingsRepository

/**
 * 内存 `SessionManager`——`SessionCookieJar` 为 expect 类（构造面仅平台可见），
 * 双端 actual 收口（androidUnitTest=SharedPrefs 内存 store，iosTest=内存
 * `CookieStore`）。`PlaybackErrorCore` SESSION_EXPIRED 臂钉测用。
 */
expect fun testSessionManager(): SessionManager

/**
 * `MeowSyncApi` fake——`neteaseApi`/`externalLyric`/`fileSongArtifact`/`songMeta`/
 * `matchState`/`retryMatch`/`qqStatus`/手选词源四口 可编程；其余方法
 * error("unused") 防误用。
 */
class FakeMeowSyncApi : MeowSyncApi {
    val calls = mutableListOf<String>()

    // suspend 类型以便测例模拟在途 resolve 挂起（invalidate→在途回写世代闸钉测
    // 需让 song_url 调用挂住）；非挂起 lambda 照旧可赋
    var neteaseHandler: suspend (String, Map<String, String>) -> JsonObject = { name, _ ->
        error("unexpected neteaseApi call: $name")
    }
    var externalLyricHandler: (String, String, String, Long) -> ExternalLyricResponse =
        { _, _, _, _ -> error("unexpected externalLyric call") }
    var fileArtifactHandler: (String, String, String) -> String =
        { id, _, _ -> error("unexpected fileSongArtifact call: $id") }
    var songMetaHandler: (String) -> SongMetaResponse = { SongMetaResponse(200, it, 0) }
    var putSongMetaHandler: suspend (String, SongMetaBody) -> SongMetaResponse =
        { id, body -> SongMetaResponse(200, id, body.offsetMs) }
    var qqStatusHandler: () -> QqStatusResponse = { QqStatusResponse(200, false) }
    var aiStatusHandler: () -> AiStatusResponse = { AiStatusResponse(200, enabled = false) }
    var aiLyricTranslateHandler: (AiLyricTranslateBody) -> AiLyricTranslateResponse =
        { error("unexpected aiLyricTranslate call") }
    // suspend 类型以便测例模拟在途请求挂起（CE 取消释槽路径）；非挂起 lambda 照旧可赋
    var matchStateHandler: suspend (String) -> MatchStateResponse = { MatchStateResponse(200) }
    var retryMatchHandler: suspend (RetryMatchBody) -> RetryMatchResponse =
        { error("unexpected retryMatch call") }
    // 手选词源四口：manualLyric 默认 error——覆盖层闸吞非 CE 异常归「无绑」落
    // 自动链，未显式编程的测例走默认安全态；calls 仍记账供断言
    var lyricCandidatesHandler: (String, String, String, Long?) -> LyricCandidatesResponse =
        { _, _, _, _ -> error("unexpected lyricCandidates call") }
    var manualLyricHandler: suspend (String) -> LyricManualHitResponse =
        { error("unexpected manualLyric call") }
    var bindManualLyricHandler: (LyricManualPickBody) -> LyricManualHitResponse =
        { error("unexpected bindManualLyric call") }
    var unbindManualLyricHandler: (String) -> OkResponse =
        { error("unexpected unbindManualLyric call") }
    // 手选媒体源四口：manualUnlock 默认 error——绑定读口闸吞非 CE 异常归「未绑」
    // 常态，与 manualLyric 默认安全态同口径；suspend 类型留挂起模拟面
    var unlockCandidatesHandler: suspend (String, String?) -> UnlockCandidatesResponse =
        { _, _ -> error("unexpected unlockCandidates call") }
    var manualUnlockHandler: suspend (String) -> UnlockManualHitResponse =
        { error("unexpected manualUnlock call") }
    var bindManualUnlockHandler: suspend (UnlockManualPickBody) -> UnlockManualHitResponse =
        { error("unexpected bindManualUnlock call") }
    var unbindManualUnlockHandler: suspend (String) -> OkResponse =
        { error("unexpected unbindManualUnlock call") }
    // 直绑远端解析读口（D7）：默认 error——未显式编程时远端支调用即炸，
    // 防「本地 miss 静默打远端」漏钉；suspend 类型留挂起/异常模拟面
    var unlockResolveMediaHandler: suspend (String) -> UnlockResolveMediaResponse =
        { error("unexpected unlockResolveMedia call") }
    // 服务端工件探测两口（local-file-shortcut）：status 默认 error——探测闸吞非 CE
    // 归「无工件」落原链，未编程测例走默认安全态；head 默认 null 同口径（无 ETag
    // 元数据 → Absent）。suspend 类型留挂起模拟面（CE 传播钉测）
    var songDownloadStatusHandler: suspend (String) -> SongDownloadStatusResponse =
        { error("unexpected songDownloadStatus call") }
    var headSongArtifactHandler: suspend (String, String, String) -> String? =
        { _, _, _ -> null }

    /** `neteaseApi(exemptUiRequestTimeout)` 置位记账——与 [calls] 逐次对位，钉下载侧豁免透传 */
    val neteaseExemptFlags = mutableListOf<Boolean>()

    override suspend fun neteaseApi(
        apiName: String,
        params: Map<String, String>,
        exemptUiRequestTimeout: Boolean,
    ): JsonObject {
        calls += "neteaseApi($apiName, $params)"
        neteaseExemptFlags += exemptUiRequestTimeout
        return neteaseHandler(apiName, params)
    }

    override suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse {
        calls += "externalLyric($id)"
        return externalLyricHandler(id, title, artist, durationSec)
    }

    override suspend fun fileSongArtifact(
        id: String,
        playlistId: String,
        kind: String,
    ): String {
        calls += "fileSongArtifact($id)"
        return fileArtifactHandler(id, playlistId, kind)
    }

    override suspend fun songDownloadStatus(id: String): SongDownloadStatusResponse {
        calls += "songDownloadStatus($id)"
        return songDownloadStatusHandler(id)
    }

    override suspend fun headSongArtifact(id: String, playlistId: String, kind: String): String? {
        calls += "headSongArtifact($id,$playlistId,$kind)"
        return headSongArtifactHandler(id, playlistId, kind)
    }

    override suspend fun matchState(trackId: String): MatchStateResponse {
        calls += "matchState($trackId)"
        return matchStateHandler(trackId)
    }

    override suspend fun lyricCandidates(
        id: String,
        title: String,
        artist: String,
        durationSec: Long?,
    ): LyricCandidatesResponse {
        calls += "lyricCandidates($id)"
        return lyricCandidatesHandler(id, title, artist, durationSec)
    }

    override suspend fun manualLyric(id: String): LyricManualHitResponse {
        calls += "manualLyric($id)"
        return manualLyricHandler(id)
    }

    override suspend fun bindManualLyric(body: LyricManualPickBody): LyricManualHitResponse {
        calls += "bindManualLyric(${body.id},${body.extId})"
        return bindManualLyricHandler(body)
    }

    override suspend fun unbindManualLyric(id: String): OkResponse {
        calls += "unbindManualLyric($id)"
        return unbindManualLyricHandler(id)
    }

    override suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse {
        calls += "unlockCandidates($id,$keyword)"
        return unlockCandidatesHandler(id, keyword)
    }

    override suspend fun manualUnlock(id: String): UnlockManualHitResponse {
        calls += "manualUnlock($id)"
        return manualUnlockHandler(id)
    }

    override suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse {
        calls += "bindManualUnlock(${body.id},${body.source},${body.mediaId})"
        return bindManualUnlockHandler(body)
    }

    override suspend fun unbindManualUnlock(id: String): OkResponse {
        calls += "unbindManualUnlock($id)"
        return unbindManualUnlockHandler(id)
    }

    override suspend fun unlockResolveMedia(input: String): UnlockResolveMediaResponse {
        calls += "unlockResolveMedia($input)"
        return unlockResolveMediaHandler(input)
    }

    override suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse {
        calls += "retryMatch(${body.trackId})"
        return retryMatchHandler(body)
    }

    override suspend fun songMeta(songId: String): SongMetaResponse = songMetaHandler(songId)

    override suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse =
        putSongMetaHandler(songId, body)

    override suspend fun qqStatus(): QqStatusResponse = qqStatusHandler()

    override suspend fun aiStatus(): AiStatusResponse {
        calls += "aiStatus()"
        return aiStatusHandler()
    }

    override suspend fun aiLyricTranslate(body: AiLyricTranslateBody): AiLyricTranslateResponse {
        calls += "aiLyricTranslate(${body.id})"
        return aiLyricTranslateHandler(body)
    }

    override suspend fun authStatus(): AuthStatusResponse = error("unused")
    override suspend fun authMe(): AuthMeResponse = error("unused")
    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogout(): OkResponse = error("unused")
    override suspend fun serverPlaylists(): ServerPlaylistsResponse = error("unused")
    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse =
        error("unused")
    override suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun deletePlaylist(id: Long): OkResponse = error("unused")
    override suspend fun removeLocalMirror(localId: String): OkResponse = error("unused")
    override suspend fun syncPull(since: Long): SyncPullResponse = error("unused")
    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse = error("unused")
}
