package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.exhausted
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.jsonObject

/**
 * `StreamPrefetcher.drainBodyCapped`（iosMain 侧 `ByteReadChannel` 版）截断界
 * 钉测——对照 androidUnitTest `StreamPrefetcherTest` 同名三件：
 * Content-Length ≤cap 读尽（task 正常完成释槽）、超 cap/未知长度只消费前缀
 * 即 cancel（放弃该次连接复用，换「服务端不理 Range 回 200」整曲不入内存）。
 *
 * `ByteReadChannel(ByteArray)` 把整段内容预置进 `SourceByteReadChannel` 的
 * source（等价"已到达"段）：小响应断言 `exhausted`+无 cause（干净 EOF）；
 * 截断支断言 `closedCause` 非空 + 续读 `awaitContent` 抛（`cancel()` 扩展
 * 以 `IOException("Channel was cancelled")` 落 cause=早断流标记）。
 * 注意 `SourceByteReadChannel.isClosedForRead` 只反映 `source.exhausted()`
 * （残留缓冲未读尽时恒 false，不随 cancel 翻转）——不能当取消观测量，
 * 首轮实现误断言它导致两例恒挂。
 *
 * 注：K/N 测试函数须 Unit 返回——`runBlocking { }` 块体包裹（`assertNotNull`
 * 返回值非 Unit，不能挂 `= runBlocking` 表达式体）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamPrefetcherIosTest {

    @Test
    fun lateRedirectCannotOverwriteOriginalQualityAfterRoundTrip() = runTest {
        val fixture = Fixture()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = object : HttpClientEngineBase("offline-redirect") {
            override val config = HttpClientEngineConfig()
            override val dispatcher = testDispatcher
            override val supportedCapabilities = setOf(HttpTimeoutCapability)

            @OptIn(InternalAPI::class)
            override suspend fun execute(data: HttpRequestData): HttpResponseData {
                assertEquals("https://media.example.test/2.mp3", data.url.toString())
                entered.complete(Unit)
                release.await()
                return HttpResponseData(
                    HttpStatusCode.Found, GMTDate(), headersOf(HttpHeaders.Location, "https://media.example.test/stale.mp3"),
                    HttpProtocolVersion.HTTP_1_1, ByteReadChannel(ByteArray(0)), callContext(),
                )
            }
        }
        var received = false
        val client = HttpClient(engine) {
            followRedirects = false
            HttpResponseValidator { validateResponse { received = it.status == HttpStatusCode.Found } }
        }
        val manager = QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, fixture.registry, fixture.settings, backgroundScope)
        Dispatchers.setMain(testDispatcher)
        try {
            StreamPrefetcher(manager, fixture.resolver, client, fixture.server, backgroundScope).start(fixture.resolution)
            manager.playQueue(
                listOf(Track(id = "1", name = "current"), Track(id = "2", name = "neighbor")),
                source = QueueSource(QueueItemSourceType.PLAYLIST, "test", "test"),
            )
            runCurrent()
            assertTrue(entered.isCompleted, "the production iOS prefetch must enter the fake engine")
            fixture.settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
            runCurrent()
            fixture.settings.setAudioQuality(SettingsRepository.QUALITY_HIGH)
            runCurrent()
            release.complete(Unit)
            runCurrent()
            assertTrue(received, "the delayed 302 must reach the client")
            assertEquals("https://media.example.test/2.mp3", fixture.resolver.resolve("2").uri)
            assertEquals(1, fixture.songUrlCalls)
        } finally {
            backgroundScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
            client.close()
            engine.close()
        }
    }

    @Test
    fun touchingMoreTracksThanTheEpochLimitDoesNotDiscardAnInFlightReadyArtifact() = runTest {
        val fixture = Fixture()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.api.songDownloadStatusHandler = { id ->
            assertEquals("11", id)
            entered.complete(Unit)
            release.await()
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 7L))
        }
        val context = fixture.resolution.capture()
        repeat(StreamUrlResolver.CACHE_MAX - 1) { fixture.resolution.snapshot((100 + it).toString(), context) }
        val pending = async { fixture.resolution.resolve("11", context) }
        runCurrent()
        assertTrue(entered.isCompleted)
        fixture.resolution.snapshot("22", context)
        release.complete(Unit)
        assertEquals("https://media.example.test/downloads/songs/11/file?playlistId=7&kind=audio", pending.await().uri)
        assertEquals(0, fixture.songUrlCalls)
    }

    @Test
    fun generationChangeClearsAllCachedLinksAndFencesOldRedirects() = runTest {
        val fixture = Fixture()
        val resolution = fixture.resolution
        val old = resolution.capture()
        val oldNeighbor = resolution.snapshot("22", old)
        resolution.resolve("11", old)
        fixture.resolver.resolve(oldNeighbor)
        assertEquals(2, fixture.songUrlCalls)

        fixture.cookies.beginServerSwitch()
        fixture.cookies.finishServerSwitch()
        val current = resolution.capture()
        assertEquals("https://media.example.test/11.mp3", resolution.resolve("11", current).uri)
        fixture.resolver.notePrefetchedStream("22", "/stale.mp3", oldNeighbor)
        assertEquals("https://media.example.test/22.mp3", resolution.resolve("22", current).uri)
        assertEquals("https://media.example.test/11.mp3", resolution.resolve("11", current).uri)
        assertEquals(4, fixture.songUrlCalls)
    }

    private class Fixture {
        val server = FakeServerUrlProvider("https://media.example.test/")
        val settings = testSettingsRepository(preferencesOf(SettingsRepository.KEY_AUDIO_QUALITY to SettingsRepository.QUALITY_HIGH))
        val registry = TrackRegistry()
        var songUrlCalls = 0
        val api = FakeMeowSyncApi().apply {
            neteaseHandler = { _, params ->
                songUrlCalls++
                val id = params.getValue("id")
                val response = SongUrlResponse(200, listOf(SongUrlItem(id = id, url = "https://media.example.test/$id.mp3")))
                JsonUtil.json.parseToJsonElement(JsonUtil.json.encodeToString(SongUrlResponse.serializer(), response)).jsonObject
            }
        }
        val resolver = StreamUrlResolver(
            MusicRepository(api, JsonUtil.json), FakeLocalFileLocator(), settings, FakeConnectivityObserver(), registry,
            server, testArtifactProber(api, server, settings = settings),
        ).also { it.nowMs = { 0L } }
        val cookies = SessionCookies(object : CookieStore {
            override fun load(): String? = null
            override fun save(serialized: String?) = Unit
        }, nowMs = { 0L })
        val resolution = IosMediaResolution(resolver, server, cookies)
    }

    private val bigSize = (StreamPrefetcher.WARM_DRAIN_CAP_BYTES * 4).toInt()

    @Test
    fun `drainBodyCapped - Content-Length 超 cap 只抽前缀即 cancel`() {
        runBlocking {
            val channel = ByteReadChannel(ByteArray(bigSize))
            StreamPrefetcher.drainBodyCapped(channel, bigSize.toLong())
            // cancel 观测量 = closedCause 落因 + 续读抛（isClosedForRead 对
            // SourceByteReadChannel 只反映 source 耗尽，残留缓冲下恒 false）
            assertNotNull(channel.closedCause, "超 cap 放弃复用——cancel 应带 cause")
            assertTrue(
                runCatching { channel.awaitContent(1) }.isFailure,
                "cancel 后续读应抛 closedCause",
            )
        }
    }

    @Test
    fun `drainBodyCapped - 小响应读尽（206 单字节语义，干净 EOF）`() {
        runBlocking {
            val channel = ByteReadChannel(ByteArray(1))
            StreamPrefetcher.drainBodyCapped(channel, 1L)
            assertNull(channel.closedCause, "读尽关闭不应带 cancel cause")
            assertTrue(channel.exhausted(), "小响应应读到 EOF")
        }
    }

    @Test
    fun `drainBodyCapped - 未知长度（chunked）按 cap 截断 cancel`() {
        runBlocking {
            val channel = ByteReadChannel(ByteArray(bigSize))
            StreamPrefetcher.drainBodyCapped(channel, null)
            assertNotNull(channel.closedCause)
            assertTrue(runCatching { channel.awaitContent(1) }.isFailure)
        }
    }
}
