package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.resume
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * `PrefetcherCore` 调度核 commonTest 钉测——P0 上提后单源钉死（对照
 * androidUnitTest `StreamPrefetcherTest` 同口径链路用例）：
 * `prefetchTargets` 纯函数边界 + collect→resolve→warm 链路（真
 * `QueueManager`/`StreamUrlResolver` + common fake api/locator/provider，
 * `warmFirstByte` 注入计数/挂起 fake 断言 GET 面——注入 lambda 三参形
 * `(trackId, url, snapshot)`，第三参为 resolve 发起快照）。
 *
 * 覆盖：幂等 start、next+prev 目标/当前曲排除、并发上限（≤2 双目标并发）、
 * 同曲在途去重、世代切换取消、三键 distinct 门（loopMode 变化触发）、
 * inflight 完成移除允许重热、resolve 失败静默吞。`file:` 短路分支由
 * androidUnitTest 用例保留覆盖（commonTest 无法构造 `PlatformFile`）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PrefetcherCoreTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-1", "测试歌单")

    private lateinit var api: FakeMeowSyncApi
    private lateinit var downloads: FakeLocalFileLocator
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var registry: TrackRegistry
    private lateinit var dao: FakeQueueSnapshotDao
    private lateinit var resolver: StreamUrlResolver

    /** 首字节 GET 记录（url 序）；`songUrlIds` 记录 resolve 实际打网顺序 */
    private val warmed = mutableListOf<String>()
    private val songUrlIds = mutableListOf<String>()

    @BeforeTest
    fun setUp() {
        api = FakeMeowSyncApi()
        downloads = FakeLocalFileLocator()
        connectivity = FakeConnectivityObserver(online = true)
        registry = TrackRegistry()
        dao = FakeQueueSnapshotDao()
        warmed.clear()
        songUrlIds.clear()
        resolver = StreamUrlResolver(
            music = MusicRepository(api, JsonUtil.json),
            downloads = downloads,
            settings = testSettingsRepository(
                preferencesOf(
                    SettingsRepository.KEY_AUDIO_QUALITY to SettingsRepository.QUALITY_HIGH,
                ),
            ),
            connectivity = connectivity,
            registry = registry,
            baseUrlStore = FakeServerUrlProvider("http://test.local/base/"),
            prober = testArtifactProber(api, FakeServerUrlProvider("http://test.local/base/")),
        )
        api.neteaseHandler = { _, params ->
            val id = params["id"] ?: "0"
            songUrlIds += id
            songUrlBody(SongUrlItem(id = id, url = "https://cdn.x/$id.mp3"))
        }
    }

    @Test
    fun `delayed redirect cannot populate a switched key or the original key after ABA`() = runTest {
        val original = "http://test.local/base/"
        val other = "http://test.local:8080/other/"
        val high = SettingsRepository.QUALITY_HIGH
        val standard = SettingsRepository.QUALITY_STANDARD
        val service = FakeServerUrlProvider(original)
        val settings = testSettingsRepository(
            initial = preferencesOf(
                SettingsRepository.KEY_AUDIO_QUALITY to high,
            ),
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        settings.setServerUrl(original)
        val r = StreamUrlResolver(
            MusicRepository(api, JsonUtil.json), downloads, settings, connectivity, registry, service,
            testArtifactProber(api, service),
        )
        val qm = newManager()
        val pf = PrefetcherCore(qm, r, backgroundScope)
        var started = CompletableDeferred<Unit>()
        var release = CompletableDeferred<Unit>()
        pf.warmFirstByte = { id, _, snapshot ->
            started.complete(Unit)
            release.await()
            r.notePrefetchedStream(id, "/audio-proxy/t/late", snapshot)
        }
        pf.start()
        runCurrent()

        for ((id, changeService, switchBack) in listOf(
            Triple("20", true, false), Triple("30", false, false),
            Triple("40", true, true), Triple("50", false, true),
        )) {
            service.url = original
            settings.setServerUrl(original)
            settings.setAudioQuality(high)
            runCurrent()
            started = CompletableDeferred()
            release = CompletableDeferred()
            // Re-selecting the same current track and source intentionally keeps the old queue.
            qm.playQueue(listOf(track("1$id"), track(id)), 0, src)
            runCurrent()
            assertTrue(started.isCompleted, "prefetch did not start for $id")
            if (changeService) {
                service.url = other
                settings.setServerUrl(other)
                runCurrent()
                if (switchBack) {
                    service.url = original
                    settings.setServerUrl(original)
                }
            } else {
                settings.setAudioQuality(standard)
                runCurrent()
                if (switchBack) settings.setAudioQuality(high)
            }
            runCurrent()
            release.complete(Unit)
            runCurrent()
            assertEquals("https://cdn.x/$id.mp3", r.resolve(id).uri)
        }
    }

    private fun track(id: String) = Track(id = id, name = "t$id")

    /** 数字 id 走 netease song_url——打网次数可经 `songUrlIds` 断言 */
    private fun tracks(n: Int) = (1..n).map { track("$it") }

    private fun queueItems(n: Int) =
        (1..n).map { QueueItem(it.toLong(), it.toLong(), track("$it"), src) }

    private fun songUrlBody(vararg items: SongUrlItem): JsonObject =
        JsonUtil.json.parseToJsonElement(
            JsonUtil.json.encodeToString(SongUrlResponse(200, items.toList())),
        ).jsonObject

    // 预热链路钉测按「不循环（NONE）」边界口径断言——显式播种偏好 NONE，
    // 不吃出厂默认 ALL（默认面钉测归 QueueManagerTest/SettingsRepositoryTest）
    private fun TestScope.newManager() =
        QueueManager(
            dao, JsonUtil.json, registry,
            testSettingsRepository(
                preferencesOf(SettingsRepository.KEY_LOOP_MODE to "NONE"),
            ),
            backgroundScope,
        )

    private fun TestScope.newPrefetcher(qm: QueueManager) =
        PrefetcherCore(qm, resolver, backgroundScope)

    // ── prefetchTargets 纯函数（common 实现直测——平台壳同名转发面由其侧钉测覆盖）──

    @Test
    fun `prefetchTargets - 中位 next 优先 prev 兜底`() {
        val items = queueItems(5)
        val t = PrefetcherCore.prefetchTargets(items, 2, LoopMode.NONE)
        assertEquals(listOf("4", "2"), t.map { it.track.id })
    }

    @Test
    fun `prefetchTargets - 队首尾边界与单曲回卷自排除`() {
        val items = queueItems(3)
        assertEquals(
            listOf("2"),
            PrefetcherCore.prefetchTargets(items, 0, LoopMode.NONE).map { it.track.id },
        )
        assertEquals(
            listOf("2"),
            PrefetcherCore.prefetchTargets(items, 2, LoopMode.NONE).map { it.track.id },
        )
        // size=1 回卷后 next==prev==currentIndex——目标是当前曲自身，排除
        assertTrue(PrefetcherCore.prefetchTargets(queueItems(1), 0, LoopMode.ALL).isEmpty())
        assertTrue(PrefetcherCore.prefetchTargets(emptyList(), 0, LoopMode.NONE).isEmpty())
    }

    @Test
    fun `prefetchTargets - ALL 回卷与双曲同格去重`() {
        val items = queueItems(3)
        // 队尾 next 回卷下标 0→队首"1"；prev 正常取"2"
        assertEquals(
            listOf("1", "2"),
            PrefetcherCore.prefetchTargets(items, 2, LoopMode.ALL).map { it.track.id },
        )
        // currentIndex=0：next=1、prev 回卷=1——同一格只留一次
        assertEquals(
            listOf("2"),
            PrefetcherCore.prefetchTargets(queueItems(2), 0, LoopMode.ALL).map { it.track.id },
        )
    }

    // ── collect → resolve → warm 链路 ──

    @Test
    fun `start 后预热 next、prev - 当前曲不预热`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        pf.start()
        qm.playQueue(tracks(3), startIndex = 1, source = src)
        runCurrent()
        // 目标 = next("3") + prev("1")；当前曲 "2" 不预热不打网
        assertEquals(listOf("https://cdn.x/3.mp3", "https://cdn.x/1.mp3"), warmed)
        assertEquals(listOf("3", "1"), songUrlIds)
    }

    @Test
    fun `start 幂等 - 重复调用不产生重复预热`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        pf.start()
        pf.start()
        pf.start()
        qm.playQueue(tracks(3), startIndex = 1, source = src)
        runCurrent()
        // 若 start 判重失效，多路 collect 会各自发批 → 同目标 GET 翻倍
        assertEquals(listOf("https://cdn.x/3.mp3", "https://cdn.x/1.mp3"), warmed)
    }

    @Test
    fun `并发上限 - 双目标并发 warm 峰值不超 2`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        val gate = CompletableDeferred<Unit>()
        var active = 0
        var maxActive = 0
        pf.warmFirstByte = { _, url, _ ->
            active++
            maxActive = maxOf(maxActive, active)
            warmed += url
            try {
                gate.await()
            } finally {
                active--
            }
        }
        pf.start()
        qm.playQueue(tracks(3), startIndex = 1, source = src)   // 目标 3,1——两并发上限
        runCurrent()
        // 两目标同时在 gate 上挂起 = supervisorScope 双并发；上限由 targets ≤2 封顶
        assertEquals(2, warmed.size)
        assertEquals(2, maxActive)
        gate.complete(Unit)
        runCurrent()
        assertEquals(0, active)
    }

    @Test
    fun `同曲在途去重 - next prev 同 trackId 只热一次`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        val gate = CompletableDeferred<Unit>()
        pf.warmFirstByte = { _, url, _ -> warmed += url; gate.await() }
        pf.start()
        // 同 trackId 两次入队（不同 queueId），中位时 next/prev 撞同曲
        qm.playQueue(
            listOf(track("500"), track("900"), track("500")),
            startIndex = 1,
            source = src,
        )
        runCurrent()
        assertEquals(1, warmed.size)
        assertEquals(listOf("500"), songUrlIds)
        gate.complete(Unit)
        runCurrent()
    }

    @Test
    fun `世代切换 - 旧批取消新批只热新目标`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        val gate = CompletableDeferred<Unit>()
        pf.warmFirstByte = { _, url, _ -> warmed += url; gate.await() }
        pf.start()
        qm.playQueue(tracks(3), startIndex = 1, source = src)   // 目标 3,1
        runCurrent()
        assertEquals(listOf("https://cdn.x/3.mp3", "https://cdn.x/1.mp3"), warmed)

        qm.playAt(0)                                            // 目标只剩 2
        runCurrent()
        // 旧批两协程已在 gate 上被取消；新批追加 "2" 的 resolve+GET
        assertEquals(
            listOf("https://cdn.x/3.mp3", "https://cdn.x/1.mp3", "https://cdn.x/2.mp3"),
            warmed,
        )
        assertEquals(listOf("3", "1", "2"), songUrlIds)
    }

    @Test
    fun `gen 校验 - resolve 在途换批 旧批迟到结果不发 GET`() = runTest {
        val qm = newManager()
        // 可控 delay 的 fake resolver：neteaseApi 挂起在手动续体门闩上——非可取消
        // 挂起（suspendCoroutineUninterceptedOrReturn 裸续体 + 延后 resume），模拟
        // 「批 Job 已取消但 resolve 仍正常迟到返回」的真实竞态。CompletableDeferred
        // 式可取消挂起会在批取消时以 CE 打死续体——resolve 无产出，测不到第二
        // gen 校验（`gen != generation.load()` → 结果弃用）支路。
        val parked = mutableListOf<Continuation<Unit>>()
        val gatedApi = object : MeowSyncApi by api {
            override suspend fun neteaseApi(
                apiName: String,
                params: Map<String, String>,
                exemptUiRequestTimeout: Boolean,
            ): JsonObject {
                suspendCoroutineUninterceptedOrReturn<Unit> { cont ->
                    parked += cont
                    COROUTINE_SUSPENDED
                }
                return api.neteaseApi(apiName, params, exemptUiRequestTimeout)
            }
        }
        val pf = PrefetcherCore(
            qm,
            StreamUrlResolver(
                music = MusicRepository(gatedApi, JsonUtil.json),
                downloads = downloads,
                settings = testSettingsRepository(
                    preferencesOf(
                        SettingsRepository.KEY_AUDIO_QUALITY to SettingsRepository.QUALITY_HIGH,
                    ),
                ),
                connectivity = connectivity,
                registry = registry,
                baseUrlStore = FakeServerUrlProvider("http://test.local/base/"),
                prober = testArtifactProber(gatedApi, FakeServerUrlProvider("http://test.local/base/")),
            ),
            backgroundScope,
        )
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        pf.start()
        qm.playQueue(tracks(3), startIndex = 1, source = src)   // 目标 3,1
        runCurrent()
        assertEquals(2, parked.size)                            // 旧批两 resolve 均在途挂起

        qm.playAt(0)                                            // 世代切换：gen++ + 旧批 Job 取消
        runCurrent()
        assertEquals(3, parked.size)                            // 新批 "2" 的 resolve 亦挂起

        // 放行——旧批续体带值回归（等价真实竞态的「resolve 已产出」）：打网记录
        // 见果，但旧 gen 迟到结果被第二 gen 校验丢弃、不发首字节 GET；新批 "2"
        // 正常 resolve+GET
        parked.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(listOf("3", "1", "2"), songUrlIds)
        assertEquals(listOf("https://cdn.x/2.mp3"), warmed)
    }

    @Test
    fun `inflight 移除后可再预热同曲 - 新批重打 GET`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        pf.start()
        qm.playQueue(tracks(3), startIndex = 0, source = src)   // 目标只有 next="2"
        runCurrent()
        qm.playAt(2)                                             // 队尾——目标只有 prev="2"同曲
        runCurrent()
        // finally 的 inflight.remove 若被删：第二批 "2" 会被判在途跳过 → 少一次 GET
        assertEquals(listOf("https://cdn.x/2.mp3", "https://cdn.x/2.mp3"), warmed)
        // 解析层 60s 正缓存兜住——resolve 不重打，重热的只是首字节 GET
        assertEquals(listOf("2"), songUrlIds)
    }

    @Test
    fun `三键 distinct 门 - loopMode 切 ALL 队尾回卷补热队首`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        pf.start()
        qm.playQueue(tracks(3), startIndex = 2, source = src)   // NONE：目标只有 prev="2"
        runCurrent()
        assertEquals(listOf("https://cdn.x/2.mp3"), warmed)
        qm.setLoopMode(LoopMode.ALL)                             // ALL：next 回卷→"1" + prev→"2"
        runCurrent()
        // distinct 不把 loopMode 纳入则 emission 被挡——"1" 永远不会被预热
        assertEquals(
            listOf("https://cdn.x/2.mp3", "https://cdn.x/1.mp3", "https://cdn.x/2.mp3"),
            warmed,
        )
        assertEquals(listOf("2", "1"), songUrlIds)
    }

    @Test
    fun `resolve 失败静默吞掉 - 离线不崩不 GET`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        connectivity.online = false
        pf.start()
        qm.playQueue(tracks(3), startIndex = 1, source = src)
        runCurrent()        // NO_NETWORK_LOCAL_ONLY 全部吞掉——不抛不 GET
        assertTrue(warmed.isEmpty())
        assertTrue(songUrlIds.isEmpty())
    }

    @Test
    fun `预热世代透传 - warmFirstByte 收到 resolve 前世代快照`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        val captured = mutableMapOf<String, StreamUrlResolver.ResolveSnapshot>()
        pf.warmFirstByte = { tid, url, epoch -> captured[tid] = epoch; warmed += url }
        resolver.invalidate("3")                                 // bump "3" 世代 → 1
        pf.start()
        qm.playQueue(tracks(3), startIndex = 1, source = src)   // 目标 next="3" prev="1"
        runCurrent()
        // 快照取在 resolver.resolve 紧邻前——"3" 拿到 invalidate 后的新世代
        //（=1，非缺省 0）；"1" 未 invalidate 过→缺省 0。透传链：快照→第三参
        assertEquals(1L, captured["3"]?.trackEpoch)
        assertEquals(resolver.resolveEpochSnapshot("3"), captured["3"])
        assertEquals(0L, captured["1"]?.trackEpoch)
        assertEquals(listOf("https://cdn.x/3.mp3", "https://cdn.x/1.mp3"), warmed)
    }

    @Test
    fun `mid-flight batch cancellation does not drop same track in newer batch`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        val firstGate = CompletableDeferred<Unit>()
        var attempts = 0
        pf.warmFirstByte = { _, url, _ ->
            attempts++
            if (attempts == 1) {
                firstGate.await()
            } else {
                warmed += url
            }
        }
        pf.start()
        qm.playQueue(tracks(2), startIndex = 0, source = src)   // NONE: target "2"
        runCurrent()
        assertEquals(1, attempts)

        // Flip loopMode while batch 1 is still suspended on "2": batch 2 must still warm "2".
        qm.setLoopMode(LoopMode.ALL)
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(listOf("https://cdn.x/2.mp3"), warmed)
    }
}
