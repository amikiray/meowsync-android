package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §3.2 `StreamPrefetcher`：`prefetchTargets` 纯函数边界 + collect→resolve→warm
 * 链路（真 `QueueManager`/`StreamUrlResolver` + fake api/locator，`warmFirstByte`
 * 注入计数/挂起 fake 断言 GET 面——比 MockWebServer 更便于断言调用次数与在途）。
 * 302 终链捕获段用 MockWebServer 直调默认 `warmFirstByte` lambda 走真实 OkHttp。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamPrefetcherTest {

    private val base = "http://test.local/base/".toHttpUrl()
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

    @Before
    fun setUp() {
        api = FakeMeowSyncApi()
        downloads = FakeLocalFileLocator()
        connectivity = FakeConnectivityObserver(online = true)
        registry = TrackRegistry()
        dao = FakeQueueSnapshotDao()
        warmed.clear()
        songUrlIds.clear()
        resolver = newResolver(testSettingsRepository(
            preferencesOf(SettingsRepository.KEY_AUDIO_QUALITY to SettingsRepository.QUALITY_HIGH),
        ))
        api.neteaseHandler = { _, params ->
            val id = params["id"] ?: "0"
            songUrlIds += id
            songUrlBody(SongUrlItem(id = id, url = "https://cdn.x/$id.mp3"))
        }
    }

    private fun newResolver(settings: SettingsRepository) = StreamUrlResolver(
        music = MusicRepository(api, JsonUtil.json),
        downloads = downloads,
        settings = settings,
        connectivity = connectivity,
        registry = registry,
        baseUrlStore = FakeServerUrlStore(base),
        prober = testArtifactProber(api, FakeServerUrlStore(base)),
    )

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
        StreamPrefetcher(qm, resolver, OkHttpClient(), FakeServerUrlStore(base), backgroundScope)

    // ── prefetchTargets 纯函数 ──

    @Test
    fun `prefetchTargets - 中位 next 优先 prev 兜底`() {
        val items = queueItems(5)
        val t = StreamPrefetcher.prefetchTargets(items, 2, LoopMode.NONE)
        assertEquals(listOf("4", "2"), t.map { it.track.id })
    }

    @Test
    fun `prefetchTargets - 队首只有 next`() {
        val items = queueItems(3)
        assertEquals(
            listOf("2"),
            StreamPrefetcher.prefetchTargets(items, 0, LoopMode.NONE).map { it.track.id },
        )
    }

    @Test
    fun `prefetchTargets - 队尾只有 prev`() {
        val items = queueItems(3)
        assertEquals(
            listOf("2"),
            StreamPrefetcher.prefetchTargets(items, 2, LoopMode.NONE).map { it.track.id },
        )
    }

    @Test
    fun `prefetchTargets - 单曲与空队列无目标`() {
        assertTrue(StreamPrefetcher.prefetchTargets(queueItems(1), 0, LoopMode.NONE).isEmpty())
        assertTrue(StreamPrefetcher.prefetchTargets(emptyList(), -1, LoopMode.NONE).isEmpty())
        assertTrue(StreamPrefetcher.prefetchTargets(emptyList(), 0, LoopMode.NONE).isEmpty())
    }

    @Test
    fun `prefetchTargets - ALL 队尾回卷到队首`() {
        val items = queueItems(3)
        // 队尾 next 回卷下标 0→队首"1"；prev 正常取"2"
        assertEquals(
            listOf("1", "2"),
            StreamPrefetcher.prefetchTargets(items, 2, LoopMode.ALL).map { it.track.id },
        )
    }

    @Test
    fun `prefetchTargets - ALL 队首回卷到队尾`() {
        val items = queueItems(3)
        assertEquals(
            listOf("2", "3"),
            StreamPrefetcher.prefetchTargets(items, 0, LoopMode.ALL).map { it.track.id },
        )
    }

    @Test
    fun `prefetchTargets - ONE 同回卷 NONE 不回卷`() {
        val items = queueItems(3)
        // ONE 与 ALL 同按回卷处理（!= NONE 即回卷，预热邻曲无害）
        assertEquals(
            listOf("1", "2"),
            StreamPrefetcher.prefetchTargets(items, 2, LoopMode.ONE).map { it.track.id },
        )
        assertEquals(
            listOf("2"),
            StreamPrefetcher.prefetchTargets(items, 2, LoopMode.NONE).map { it.track.id },
        )
    }

    @Test
    fun `prefetchTargets - 单曲回卷自排除为空`() {
        val items = queueItems(1)
        // size=1 回卷后 next==prev==currentIndex——目标是当前曲自身，排除
        assertTrue(StreamPrefetcher.prefetchTargets(items, 0, LoopMode.ALL).isEmpty())
        assertTrue(StreamPrefetcher.prefetchTargets(items, 0, LoopMode.ONE).isEmpty())
    }

    @Test
    fun `prefetchTargets - 双曲回卷 next prev 同格去重`() {
        val items = queueItems(2)
        // currentIndex=0：next=1、prev 回卷=1——同一格只留一次
        assertEquals(
            listOf("2"),
            StreamPrefetcher.prefetchTargets(items, 0, LoopMode.ALL).map { it.track.id },
        )
        assertEquals(
            listOf("1"),
            StreamPrefetcher.prefetchTargets(items, 1, LoopMode.ALL).map { it.track.id },
        )
    }

    // ── collect → resolve → warm 链路 ──

    @Test
    fun `start 后预热 next+prev - 当前曲不预热`() = runTest {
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
    fun qualityReadFailuresDoNotEscapePrefetchOrKeepTrackInFlight() = runTest {
        var readsUntilFailure = 0
        val prefs = FakePrefsDataStore()
        val store = object : DataStore<Preferences> by prefs {
            override val data = flow {
                if (readsUntilFailure > 0 && --readsUntilFailure == 0) throw IOException("read failed")
                emitAll(prefs.data)
            }
        }
        resolver = newResolver(SettingsRepository(store, KeyValueStore(MapSharedPreferences())))
        resolver.resolve("2") // Cache hit keeps the recheck as the second quality read.
        val qm = newManager()
        val pf = newPrefetcher(qm)
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        pf.start()
        runCurrent()

        readsUntilFailure = 1 // Snapshot read.
        qm.playQueue(tracks(3), startIndex = 0, source = src)
        runCurrent()
        assertTrue(warmed.isEmpty())
        assertEquals(0, readsUntilFailure)

        readsUntilFailure = 2 // Pre-GET freshness read.
        qm.playAt(2)
        runCurrent()
        assertTrue(warmed.isEmpty())
        assertEquals(0, readsUntilFailure)

        qm.playAt(0)
        runCurrent()
        assertEquals(listOf("https://cdn.x/2.mp3"), warmed)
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
    fun `file_ 本地工件目标跳过 GET`() = runTest {
        val qm = newManager()
        val pf = newPrefetcher(qm)
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        downloads.audioFiles["400"] = File("/tmp/a.mp3")
        pf.start()
        qm.playQueue(
            listOf(track("400"), track("500"), track("600")),
            startIndex = 1,
            source = src,
        )
        runCurrent()
        // prev "400" 本地命中走 file:// → 不发 GET 不打网；next "600" 正常预热
        assertEquals(listOf("https://cdn.x/600.mp3"), warmed)
        assertEquals(listOf("600"), songUrlIds)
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
    fun `loopMode 切 ALL - 队尾回卷补热队首`() = runTest {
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

    // ── 302 终链捕获：默认 warmFirstByte 真链路（MockWebServer）──

    @Test
    fun `302 终链捕获 - Location 归一写缓存 二次 resolve 直返终链零上游`() = runTest {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(
                MockResponse().setResponseCode(302)
                    .addHeader("Location", "/audio-proxy/t/tok-xyz"),
            )
            val pf = newPrefetcher(newManager())
            // 不 start——直调默认 lambda 走真实 OkHttp GET（Range 头 + 禁跳转）
            pf.warmFirstByte(
                "42",
                server.url("/youtube/stream?v=x").toString(),
                resolver.resolveEpochSnapshot("42"),
            )

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("bytes=0-0", recorded.getHeader("Range"))
            assertEquals(1, server.requestCount)   // followRedirects(false)：无第二跳

            // 相对 Location 经 absoluteUrl 拼 base 前缀回写 → resolve 命中终链零上游
            assertEquals(
                "http://test.local/base/audio-proxy/t/tok-xyz",
                resolver.resolve("42").uri,
            )
            assertTrue(songUrlIds.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `302 绝对 Location 原样入缓存 - 不拼 base`() = runTest {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(
                MockResponse().setResponseCode(302)
                    .addHeader("Location", "https://cdn.abs/final.mp3"),
            )
            val pf = newPrefetcher(newManager())
            pf.warmFirstByte("42", server.url("/s").toString(), resolver.resolveEpochSnapshot("42"))

            // absoluteUrl 对 http(s) 绝对链原样放行
            assertEquals("https://cdn.abs/final.mp3", resolver.resolve("42").uri)
            assertTrue(songUrlIds.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `302 无 Location 头 - 不写缓存 resolve 照常上游`() = runTest {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(MockResponse().setResponseCode(302))
            val pf = newPrefetcher(newManager())
            pf.warmFirstByte("42", server.url("/s").toString(), resolver.resolveEpochSnapshot("42"))

            assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
            assertEquals(listOf("42"), songUrlIds)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `2xx 直返 - 读尽 body 不写缓存 resolve 照常上游`() = runTest {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(MockResponse().setResponseCode(200).setBody("x"))
            val pf = newPrefetcher(newManager())
            pf.warmFirstByte("42", server.url("/s").toString(), resolver.resolveEpochSnapshot("42"))

            // 直返无终链可捕获——resolve 仍走 song_url
            assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
            assertEquals(listOf("42"), songUrlIds)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `200 全量响应 - 截断消费不整曲入内存 不写缓存`() = runTest {
        val server = MockWebServer()
        try {
            server.start()
            // 服务端不理 Range 回 200 全量（5MB——远大于 8KB 截断 cap）
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(okio.Buffer().write(ByteArray(5 * 1024 * 1024))),
            )
            val pf = newPrefetcher(newManager())
            pf.warmFirstByte("42", server.url("/s").toString(), resolver.resolveEpochSnapshot("42"))

            assertEquals(1, server.requestCount)
            // 无终链可捕获——resolve 仍走 song_url
            assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
            assertEquals(listOf("42"), songUrlIds)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `302 终链捕获 - GET 在途 invalidate 后世代被逐出仍拒写旧终链`() = runTest {
        val server = MockWebServer()
        val hitLatch = CountDownLatch(1)
        val releaseLatch = CountDownLatch(1)
        try {
            server.start()
            // Dispatcher 收到请求后挂住——GET 在途期间由测试线程 invalidate，
            // 再放行 302 终链：旧快照回写须被 F-02 世代闸拒
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    hitLatch.countDown()
                    releaseLatch.await(5, TimeUnit.SECONDS)
                    return MockResponse().setResponseCode(302)
                        .addHeader("Location", "/audio-proxy/t/stale")
                }
            }
            val pf = newPrefetcher(newManager())
            // 不 start——直调默认 lambda 走真实 OkHttp GET（真线程在途窗口）
            val epoch = resolver.resolveEpochSnapshot("42")
            val job = async(Dispatchers.IO) {
                pf.warmFirstByte("42", server.url("/youtube/stream?v=x").toString(), epoch)
            }
            assertTrue(hitLatch.await(5, TimeUnit.SECONDS))   // GET 已进服务端在途
            resolver.invalidate("42")
            repeat(StreamUrlResolver.CACHE_MAX) { resolver.invalidate("other-$it") }
            releaseLatch.countDown()                           // 放行 302 终链
            job.await()

            // 世代闸拒写——resolve 不命中迟到的旧终链，照常走 song_url
            assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
            assertEquals(listOf("42"), songUrlIds)
        } finally {
            releaseLatch.countDown()                           // 断言失败也放行防悬挂
            server.shutdown()
        }
    }

    // ── drainBodyCapped 截断界（S3-4 记档）──

    private fun countedBody(size: Int, declaredLength: Long = size.toLong()) =
        object : okhttp3.ResponseBody() {
            val backing = okio.Buffer().write(ByteArray(size))
            override fun contentType(): okhttp3.MediaType? = null
            override fun contentLength(): Long = declaredLength
            override fun source(): okio.BufferedSource = backing
        }

    @Test
    fun `drainBodyCapped - Content-Length 超 cap 只抽前缀不读尽`() {
        val body = countedBody(1_000_000)
        StreamPrefetcher.drainBodyCapped(body)
        // 只抽了 ~cap(+缓冲预取余量)——远未读尽，剩余仍在 source 里
        val consumed = 1_000_000L - body.backing.size
        assertTrue("应截断消费而非读尽: consumed=$consumed", body.backing.size > 0)
        assertTrue(
            "消费应不超 cap+预取段余量: consumed=$consumed",
            consumed <= StreamPrefetcher.WARM_DRAIN_CAP_BYTES + 64 * 1024,
        )
    }

    @Test
    fun `drainBodyCapped - 小响应读尽（短 body 保连接回池）`() {
        val body = countedBody(1)
        StreamPrefetcher.drainBodyCapped(body)
        assertEquals(0L, body.backing.size)
    }

    @Test
    fun `drainBodyCapped - 未知长度（chunked）按 cap 截断`() {
        val body = countedBody(1_000_000, declaredLength = -1L)
        StreamPrefetcher.drainBodyCapped(body)
        assertTrue(body.backing.size > 0)
    }
}
