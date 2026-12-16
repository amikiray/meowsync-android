@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.CleartextPolicyException
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import platform.AVFoundation.AVPlayer
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.NSURLErrorUserAuthenticationRequired
import platform.Foundation.NSUserDefaults
import platform.Foundation.timeIntervalSince1970

/**
 * `classifyIosPlaybackError` 的 I4 判据钉测——iOS 无 `x-ms-auth` 响应头面
 * （AVPlayerItemErrorLog 事件不携带 headers，DI 恒 null），媒体链 401 的
 * SESSION_EXPIRED 收口改由「httpStatus==401 且失败终链 host:port ==
 * serverUrl host:port」兜底：
 * - NSError 链 `-1013`（NSURLErrorUserAuthenticationRequired）→ httpStatus
 *   401（`httpStatusFromUrlErrorCode` 映射，s2 探针实测值）；
 * - 终链落本服务端 → SESSION_EXPIRED；终链为外部 provider / 无终链 /
 *   serverUrl 未配置 → 不误伤（落 LOG_ONLY）。
 *
 * 退避链用例（`onItemFailedToPlay` 端到端，对照 android
 * `PlaybackErrorHandlerTest` 同型钉测）：PAUSE_NETWORK 类瞬时错 →
 * `transientRetryDelayMs` 退避 → `queueManager.retryCurrent()`；耗尽收口
 * `noteFailureAndSkip`；换项在途退避作废（android
 * `onMediaItemTransition→retryJob.cancel()` 对等——queueId 边沿检出）。
 *
 * 线程/时钟模型同 `IosQueuePlayerTest`：K/N test 二进制无主 RunLoop 常驻
 * 泵，`Dispatchers.Main.immediate` 协程与 `delay` 计时全落主 dispatch
 * 队列——实时钟 1s/2s/4s 退避用 [pump]/[await] 手动驱 CFRunLoop 推进
 * （无虚拟钟可用面，`Dispatchers.setMain` 非本测试集风格）。
 */
class IosPlaybackErrorMapperTest {

    /** -1013 → 401 的 NSURLError（s2-probe-ios.log 裸链拒鉴实测值） */
    private fun authRejectedError(): NSError = NSError(
        domain = NSURLErrorDomain,
        code = NSURLErrorUserAuthenticationRequired,
        userInfo = null,
    )

    /** -1001 超时——`NSURLErrorDomain` 可恢复族 → PAUSE_NETWORK（transientIo + ioNetworkTimeout 双标记） */
    private fun transientNetError(): NSError = NSError(
        domain = NSURLErrorDomain,
        code = NSURLErrorTimedOut,
        userInfo = null,
    )

    // ── I4 classify 判据钉测（纯函数面）──

    @Test
    fun `classify - 媒体 401 且终链落 serverUrl host 判 SESSION_EXPIRED`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = "http://srv.local:8080/audio-proxy/t/tok123",
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.SESSION_EXPIRED, c.action)
        assertEquals("HTTP_401", c.reason)
    }

    @Test
    fun `classify - 媒体 401 但终链为外部 host 不误伤（LOG_ONLY）`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = "https://cdn.external.example/x.mp3",
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.LOG_ONLY, c.action)
    }

    @Test
    fun `classify - 媒体 401 同 host 异 port 不误伤（LOG_ONLY）`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = "http://srv.local:9999/audio-proxy/t/tok123",
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.LOG_ONLY, c.action)
    }

    @Test
    fun `classify - 媒体 401 无终链证物回落 LOG_ONLY（headers 面恒空）`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = null,
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.LOG_ONLY, c.action)
    }

    @Test
    fun `classify - CleartextPolicyException 归 LOG_ONLY 不误判网络中断`() {
        val c = classifyIosPlaybackError(
            error = null,
            errorLog = null,
            resolveError = CleartextPolicyException(),
            responseHeaders = null,
            unplayableReason = null,
            failedUri = "http://public.example/a.mp3",
            serverBase = "https://srv.example/",
        )
        assertEquals(PlaybackErrorAction.LOG_ONLY, c.action)
        assertTrue(c.cleartextBlocked)
    }

    // ── §8.8 瞬时错误退避链（onItemFailedToPlay 端到端；实时钟泵驱）──

    private class MapperRig(
        val mapper: IosPlaybackErrorMapper,
        val qm: QueueManager,
        val player: FakeQueuePlayer,
    )

    /** 装配面与 DI 同构：QM+FakeQueuePlayer+主线程亲和 scope（生产为 ApplicationScope+Main.immediate 分发） */
    private fun newMapperRig(): MapperRig {
        val player = FakeQueuePlayer()
        val qm = QueueManager(
            FakeQueueSnapshotDao(),
            JsonUtil.json,
            TrackRegistry(),
            testSettingsRepository(),
            CoroutineScope(Dispatchers.Main),
        )
        qm.attachPlayer(player)
        val mapper = IosPlaybackErrorMapper(
            queueManager = qm,
            sessionManager = SessionManager(
                SessionCookieJar(
                    SessionCookies(
                        store = object : CookieStore {
                            override fun load(): String? = null
                            override fun save(serialized: String?) {}
                        },
                        nowMs = { 0L },
                    ),
                ),
            ),
            scope = CoroutineScope(Dispatchers.Main),
            serverUrlProvider = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String = "http://localhost/"
            },
        )
        return MapperRig(mapper, qm, player)
    }

    private fun pump(seconds: Double) {
        CFRunLoopRunInMode(kCFRunLoopDefaultMode, seconds, false)
    }

    private fun await(timeoutSec: Double = 10.0, condition: () -> Boolean): Boolean {
        val deadline = NSDate().timeIntervalSince1970 + timeoutSec
        while (NSDate().timeIntervalSince1970 < deadline) {
            pump(0.05)
            if (condition()) return true
        }
        return condition()
    }

    /**
     * PAUSE_NETWORK 退避链端到端（android `onPlayerError - 429 瞬时错误按
     * 1s-2s-4s 退避重试当前项不跳格` + `重试耗尽收口失败跳曲链` +
     * `换项后新错误从头算退避` 三用例合流）：
     * 1. 退避在途换项 → 陈旧 retryJob 作废（queueId 边沿检出，不触
     *    `retryCurrent`）；新项预算键控复位——后续错误回 attempt1 序列；
     * 2. 1s/2s/4s 退避经 `retryCurrent`→`play()` 重激活当前项，不跳格
     *    不标 failedReason；
     * 3. 第 4 次错误超 `TRANSIENT_RETRY_MAX_ATTEMPTS` → `noteFailureAndSkip`
     *    收口：当前项标 `NETWORK` failedReason + seekToIndex 跳下一首。
     */
    @Test
    fun `onItemFailedToPlay - 瞬时错误退避重试当前项耗尽收口跳曲`() {
        val rig = newMapperRig()
        runBlocking {
            rig.qm.playQueue(
                tracks = listOf(Track(id = "n1"), Track(id = "n2"), Track(id = "n3")),
                startIndex = 0,
                source = QueueSource(QueueItemSourceType.QUEUE, null, "q"),
            )
        }
        var baseOps = rig.player.ops.size
        val err = transientNetError()
        fun playCount() = rig.player.ops.drop(baseOps).count { it == "play" }

        // ── 换项作废在途退避（F-2：android onMediaItemTransition 对等）──
        rig.mapper.onItemFailedToPlay(error = err)               // item0 attempt1 → 1s 在途
        assertEquals("网络中断，稍后自动重试", rig.qm.playback.value.error)
        runBlocking { rig.qm.skipToNext() }                       // 换项 → queueId 边沿
        assertEquals(1, rig.qm.queueState.value.currentIndex)
        // B4：显式跳曲补播 play×1——重锚 ops 基线，仅退避链 play 入计数
        baseOps = rig.player.ops.size
        pump(1.3)                                                 // 越过原 1s 到点
        assertEquals(0, playCount(), "换项后陈旧退避仍触发 retryCurrent")

        // ── 新项从头算：attempt1 → 1s ──
        rig.mapper.onItemFailedToPlay(error = err)
        pump(0.7)
        assertEquals(0, playCount(), "退避窗内不得动播放器")
        assertTrue(await(5.0) { playCount() == 1 }, "attempt1 退避未落地 retryCurrent")

        // ── attempt2 → 2s ──
        rig.mapper.onItemFailedToPlay(error = err)
        pump(1.5)
        assertEquals(1, playCount(), "attempt2 未到点提前触发")
        assertTrue(await(5.0) { playCount() == 2 }, "attempt2 退避未落地")

        // ── attempt3 → 4s ──
        rig.mapper.onItemFailedToPlay(error = err)
        assertTrue(await(6.0) { playCount() == 3 }, "attempt3 退避未落地")

        // 退避不跳格：仍在换后项、无 failedReason、重试不占 seekToIndex
        assertEquals(1, rig.qm.queueState.value.currentIndex)
        assertTrue(rig.qm.queueState.value.items[1].failedReason == null)

        // ── attempt4 > MAX(3) → 耗尽收口 noteFailureAndSkip 跳曲 ──
        rig.mapper.onItemFailedToPlay(error = err)
        assertTrue(
            await(5.0) { rig.qm.queueState.value.currentIndex == 2 },
            "重试耗尽未收口跳曲: ${rig.qm.queueState.value}",
        )
        assertEquals("NETWORK", rig.qm.queueState.value.items[1].failedReason)
        assertTrue(rig.player.ops.any { it == "seekToIndex(2,0)" })
    }

    // ── endedIsFailure 单元钉（Fake 级——不依赖真链时钟）──

    /**
     * iOS 失败面（`slot.failed` 等价物 `endedIsFailure`）派生的 ENDED
     * 对账不清 `shouldBePlaying`——失败≠播完：
     * 1. `retryCurrent` 意图门放行（钉住 MUST 的 QM 侧门径）；
     * 2. detach/attach 回放按存活意图落定（attach 走 `player.play()`）；
     * 3. 无失败面的第二拍 ENDED（自然播完等价物）照常清意图——派生位
     *    随态供值不滞留，不污染自然播完的意图清理（原 `markEndedFromFailure`
     *    挂起登记的收口：`endedIsFailure` 即失败面事实源，状态驱动非单次消费）。
     * android 对照面无失败派生面（错误落 IDLE 不产 ENDED 派生）——
     * 本用例亦为 Android 零差分的反向钉：无失败位的 ENDED 行为不变。
     */
    @Test
    fun `endedIsFailure - 失败派生ENDED保留意图自然ENDED照常清`() {
        val rig = newMapperRig()
        runBlocking {
            rig.qm.playQueue(
                tracks = listOf(Track(id = "n1"), Track(id = "n2")),
                startIndex = 0,
                source = QueueSource(QueueItemSourceType.QUEUE, null, "q"),
            )
        }
        assertTrue(rig.player.playWhenReady)

        // iOS 失败面同帧序：slot.failed 派生位 → ENDED 对账
        rig.player.endedIsFailure = true
        rig.player.playbackState = QueuePlayer.STATE_ENDED
        rig.player.listener?.onStateChanged()

        // 意图存活证据①：retryCurrent 过门落到播放器（fake 的 ENDED
        // play 记 play-ended-stuck——仍是 play* 调用序列到达证据）
        val opsBefore = rig.player.ops.size
        rig.qm.retryCurrent()
        assertTrue(
            rig.player.ops.drop(opsBefore).any { it.startsWith("play") },
            "失败派生 ENDED 后 retryCurrent 仍被意图门拦",
        )

        // 意图存活证据②：detach→attach 按 shouldBePlaying 回放成播放
        rig.qm.detachPlayer()
        val late = FakeQueuePlayer()
        rig.qm.attachPlayer(late)
        assertTrue(late.playWhenReady, "失败派生 ENDED 意图被清——attach 回放成暂停")

        // 无失败面的 ENDED（自然播完等价物——late 默认 endedIsFailure=false）
        // 照常清意图
        late.playbackState = QueuePlayer.STATE_ENDED
        late.listener?.onStateChanged()
        rig.qm.detachPlayer()
        val late2 = FakeQueuePlayer()
        rig.qm.attachPlayer(late2)
        assertFalse(late2.playWhenReady, "派生位滞留——自然 ENDED 未能清意图")
    }

    // ── 真链端到端（真 IosQueuePlayer + failureReporter→mapper 真接线）──

    private class RealChainRig(
        val api: FakeMeowSyncApi,
        val mapper: IosPlaybackErrorMapper,
        val qm: QueueManager,
        val player: IosQueuePlayer,
    )

    /**
     * 与生产 DI 同构的真链装配（`IosModules.kt` failureReporter 接线同款：
     * `(error, errorLog, resolveError, failedUri)` → `onItemFailedToPlay`）。
     * 数值 trackId → `NETEASE_ID_RE` → `resolveNetease` → `song_url`——
     * `neteaseHandler` 编程抛 `ApiException(429)`，resolve 层瞬时错误
     * 确定性产线（429 → `isTransientIoCause` → PAUSE_NETWORK +
     * rateLimited），不依赖本环境「item 恒 Failed」的素材失败面。
     */
    private fun newRealChainRig(): RealChainRig {
        val api = FakeMeowSyncApi()
        api.neteaseHandler = { name, _ ->
            if (name == "song_url") {
                throw ApiException(429, "rate limited", httpStatus = 429)
            } else {
                error("unexpected neteaseApi call: $name")
            }
        }
        val defaults = checkNotNull(NSUserDefaults(suiteName = "IosErrorMapperRealChain")) {
            "NSUserDefaults suite 不可用"
        }
        val registry = TrackRegistry()                     // resolver/QM 共享（DI 单体同构）
        val resolver = StreamUrlResolver(
            music = MusicRepository(api, JsonUtil.json),
            downloads = FakeLocalFileLocator(),            // 无本地件 → 走网解析
            settings = SettingsRepository(FakePrefsDataStore(), KeyValueStore(defaults)),
            connectivity = FakeConnectivityObserver(online = true),
            registry = registry,
            baseUrlStore = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String = "http://localhost/"
            },
            prober = testArtifactProber(api, FakeServerUrlProvider("http://localhost/")),
        )
        val cookies = SessionCookies(
            store = object : CookieStore {
                override fun load(): String? = null
                override fun save(serialized: String?) {}
            },
            nowMs = { 0L },
        )
        val player = IosQueuePlayer(
            resolver = resolver,
            serverUrlProvider = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String = "http://localhost/"
            },
            sessionCookies = cookies,
            downloadToken = { null },
            scope = CoroutineScope(Dispatchers.Main),
        )
        val qm = QueueManager(
            FakeQueueSnapshotDao(),
            JsonUtil.json,
            registry,
            testSettingsRepository(),
            CoroutineScope(Dispatchers.Main),
        )
        qm.attachPlayer(player)
        val mapper = IosPlaybackErrorMapper(
            queueManager = qm,
            sessionManager = SessionManager(
                SessionCookieJar(
                    SessionCookies(
                        store = object : CookieStore {
                            override fun load(): String? = null
                            override fun save(serialized: String?) {}
                        },
                        nowMs = { 0L },
                    ),
                ),
            ),
            scope = CoroutineScope(Dispatchers.Main),
            serverUrlProvider = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String = "http://localhost/"
            },
        )
        player.failureReporter = { error, errorLog, resolveError, failedUri ->
            mapper.onItemFailedToPlay(
                error = error,
                errorLog = errorLog,
                resolveError = resolveError,
                failedUri = failedUri,
            )
        }
        return RealChainRig(api, mapper, qm, player)
    }

    /**
     * MUST 回归钉（生产真链）：`IosQueuePlayer` resolve 失败→`slot.failed`→
     * 派生 ENDED 经真 `onStateChanged` 上行 QM。修复前该发射把
     * `shouldBePlaying` 清零，mapper 退避 `delay` 到点后 `retryCurrent`
     * 意图门（`!shouldBePlaying→return`）恒拦——退避永不落地、耗尽收口
     * 永不触发。修复后失败派生 ENDED 经 `IosQueuePlayer.endedIsFailure`
     *（失败槽面同源供值）保留意图。
     *
     * 断言链（`song_url` 调用数=重解析次数，退避落地即新 resolve）：
     * 1. 首激活解析失败 → 派生 ENDED + 「请求太频繁」提示 + 第 1 次调用；
     * 2. ~1s 退避到点 → `retryCurrent` 过门 → `play()`→失败槽 activate→
     *    第 2 次调用（旧码永不到 2——门恒拦）；
     * 3. 退避窗内 `qm.pause()` → 第 3 次调用不来（意图门对陈旧重试
     *    照常拦——pWR/记账双清）；
     * 4. `qm.play()` 恢复 → 失败续计 attempt3/attempt4 → 耗尽收口
     *    `noteFailureAndSkip`：item0 标 HTTP_429 + currentIndex→1。
     */
    @Test
    fun `onItemFailedToPlay - 真链失败派生ENDED退避落地pause可拦耗尽收口`() {
        val rig = newRealChainRig()
        try {
            runBlocking {
                rig.qm.playQueue(
                    tracks = listOf(Track(id = "11"), Track(id = "22")),
                    startIndex = 0,
                    source = QueueSource(QueueItemSourceType.QUEUE, null, "q"),
                )
            }
            fun songUrlCalls() =
                rig.api.calls.count { it.startsWith("neteaseApi(song_url") }

            // 首激活解析发起→失败→failureReporter→mapper→退避在途；
            // 同帧末尾 ENDED 对账（修复前此处清 shouldBePlaying）
            assertTrue(await(5.0) { songUrlCalls() >= 1 }, "首激活 song_url 未发起")
            assertTrue(
                await { rig.player.playbackState == QueuePlayer.STATE_ENDED },
                "失败派生 ENDED 未就位",
            )
            assertEquals("请求太频繁，稍后自动重试", rig.qm.playback.value.error)
            assertEquals(0, rig.qm.queueState.value.currentIndex)

            // attempt1 退避 ~1s 到点 → retryCurrent 真过门 → 失败槽重解析
            assertTrue(
                await(6.0) { songUrlCalls() >= 2 },
                "退避未落地（retryCurrent 仍被意图门拦）calls=${rig.api.calls}",
            )

            // 失败#2 落定 attempt2（2s 在途）——退避窗内 pause 须拦陈旧重试
            pump(0.2)
            rig.qm.pause()
            pump(2.6)                                    // 越过 attempt2 的 2s 到点
            assertEquals(2, songUrlCalls(), "pause 后陈旧退避仍触发重试")

            // 恢复：play()→失败槽 activate→失败#3 → attempt3（4s）→
            // retry 落地失败#4 → attempt4 超 MAX → 耗尽收口 noteFailureAndSkip
            rig.qm.play()
            assertTrue(await(6.0) { songUrlCalls() >= 3 }, "恢复后重解析未发起")
            assertTrue(
                await(15.0) { rig.qm.queueState.value.currentIndex == 1 },
                "重试耗尽未收口跳曲: ${rig.qm.queueState.value}",
            )
            assertEquals("HTTP_429", rig.qm.queueState.value.items[0].failedReason)
        } finally {
            rig.player.release()
        }
    }
}
