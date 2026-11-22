package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §3.1 补 `StreamUrlResolver` 正缓存：`resolve(trackId)` 成功结果 60s TTL 复用，
 * 失败/file:// 不入缓存，键 `trackId|br|service` 随音质档/服务实例变化。
 * fake `nowMs` 时钟驱动 TTL。
 */
class StreamUrlResolverCacheTest {

    private val base = "http://test.local/base/".toHttpUrl()

    private lateinit var api: FakeMeowSyncApi
    private lateinit var music: MusicRepository
    private lateinit var downloads: FakeLocalFileLocator
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var registry: TrackRegistry
    private lateinit var urlStore: FakeServerUrlStore
    private lateinit var settings: SettingsRepository
    private lateinit var resolver: StreamUrlResolver

    /** 假时钟——TTL 过期测试推进用 */
    private val fakeNow = AtomicLong(1_000_000L)

    @Before
    fun setUp() {
        api = FakeMeowSyncApi()
        music = MusicRepository(api, JsonUtil.json)
        downloads = FakeLocalFileLocator()
        connectivity = FakeConnectivityObserver(online = true)
        registry = TrackRegistry()
        urlStore = FakeServerUrlStore(base)
        settings = testSettingsRepository(
            preferencesOf(SettingsRepository.KEY_AUDIO_QUALITY to SettingsRepository.QUALITY_HIGH),
        )
        resolver = StreamUrlResolver(
            music = music,
            downloads = downloads,
            settings = settings,
            connectivity = connectivity,
            registry = registry,
            baseUrlStore = urlStore,
            prober = testArtifactProber(api, urlStore),
        ).also { it.nowMs = { fakeNow.get() } }
        api.neteaseHandler = { _, params ->
            songUrlBody(songItem(params["id"] ?: "0", url = "https://cdn.x/${params["id"]}.mp3"))
        }
    }

    private fun songUrlBody(vararg items: SongUrlItem): JsonObject =
        JsonUtil.json.parseToJsonElement(
            JsonUtil.json.encodeToString(SongUrlResponse(200, items.toList())),
        ).jsonObject

    private fun songItem(id: String, url: String? = null) = SongUrlItem(id = id, url = url)

    private fun songUrlCalls() = api.calls.filter { it.startsWith("neteaseApi(song_url") }

    @Test
    fun `正缓存命中 - 二次 resolve 不重打 song_url`() = runTest {
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals(1, songUrlCalls().size)
        // TTL 内再调仍命中
        fakeNow.addAndGet(StreamUrlResolver.TTL_MS - 1)
        resolver.resolve("42")
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `TTL 过期 - 重新走 song_url`() = runTest {
        resolver.resolve("42")
        fakeNow.addAndGet(StreamUrlResolver.TTL_MS + 1)
        resolver.resolve("42")
        assertEquals(2, songUrlCalls().size)
    }

    @Test
    fun `失败结果不缓存 - 重试仍走网络`() = runTest {
        api.neteaseHandler = { _, _ -> songUrlBody() }   // 回包无该 id → NOT_FOUND
        assertTrue(runCatching { resolver.resolve("42") }.isFailure)
        api.neteaseHandler = { _, params ->
            songUrlBody(songItem(params["id"] ?: "0", url = "https://cdn.x/ok.mp3"))
        }
        assertEquals("https://cdn.x/ok.mp3", resolver.resolve("42").uri)
        assertEquals(2, songUrlCalls().size)
        // 成功结果入缓存——第三次不再打网络
        resolver.resolve("42")
        assertEquals(2, songUrlCalls().size)
    }

    @Test
    fun `本地命中 file 链不入缓存 - 本地移除后走网络`() = runTest {
        downloads.audioFiles["123"] = File("/tmp/x.mp3")
        assertTrue(resolver.resolve("123").uri.startsWith("file:"))
        // 本地命中若被写入缓存，这里会返回钉死的 file:// 而非走网络
        downloads.audioFiles.remove("123")
        assertEquals("https://cdn.x/123.mp3", resolver.resolve("123").uri)
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `本地命中 file 链零网络 - 重复 resolve 不碰 song_url`() = runTest {
        downloads.audioFiles["123"] = File("/tmp/x.mp3")
        api.neteaseHandler = { name, _ -> error("unexpected $name call") }
        resolver.resolve("123")
        resolver.resolve("123")
        assertEquals(0, songUrlCalls().size)
    }

    @Test
    fun `解析中途翻档 - 请求与写入键都用发起时 br`() = runTest {
        // S3-1：MutableStateFlow 载体的 settings，初始 320000；把切档挂在
        // currentHttpUrl() 首次调用上——旧实现该调用恰在顶层 cacheKey 读 br 与
        // resolveNetease 内二次读 br 之间，可稳定复现「键=320000、请求=192000」。
        val prefs = MutableStateFlow(
            preferencesOf(SettingsRepository.KEY_AUDIO_QUALITY to SettingsRepository.QUALITY_HIGH),
        )
        val flipSettings = SettingsRepository(object : DataStore<Preferences> {
            override val data: Flow<Preferences> = prefs
            override suspend fun updateData(
                transform: suspend (Preferences) -> Preferences,
            ): Preferences = transform(prefs.value).also { prefs.value = it }
        }, MapSharedPreferences())
        val flipStore = object : ServerUrlStore {
            private var flipped = false
            override fun currentHttpUrl(): HttpUrl? {
                if (!flipped) {
                    flipped = true
                    prefs.value = preferencesOf(
                        SettingsRepository.KEY_AUDIO_QUALITY to SettingsRepository.QUALITY_STANDARD,
                    )
                }
                return base
            }
        }
        api.neteaseHandler = { _, params ->
            val id = params["id"] ?: "0"
            songUrlBody(songItem(id, url = "https://cdn.x/$id-${params["br"]}.mp3"))
        }
        val racing = StreamUrlResolver(
            music = music,
            downloads = downloads,
            settings = flipSettings,
            connectivity = connectivity,
            registry = registry,
            baseUrlStore = flipStore,
            prober = testArtifactProber(api, flipStore),
        ).also { it.nowMs = { fakeNow.get() } }

        // 发起时 br=320000 须贯穿请求与写入键；旧实现二次读档会拿 192000 发请求
        assertEquals("https://cdn.x/42-320000.mp3", racing.resolve("42").uri)
        assertTrue(songUrlCalls().single().contains("br=320000"))
        // 此刻档已真切到 192000——新键 miss 属正常重打，按新档取流
        assertEquals("https://cdn.x/42-192000.mp3", racing.resolve("42").uri)
        assertTrue(songUrlCalls()[1].contains("br=192000"))
        // 192000 键命中——若首次把低档结果写进 320000 键，这里会串档/多打
        assertEquals("https://cdn.x/42-192000.mp3", racing.resolve("42").uri)
        assertEquals(2, songUrlCalls().size)
    }

    @Test
    fun `音质档切档 - 键随 br 变化旧条目失效`() = runTest {
        resolver.resolve("42")
        settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        resolver.resolve("42")
        assertEquals(2, songUrlCalls().size)
        assertTrue(songUrlCalls()[0].contains("br=320000"))
        assertTrue(songUrlCalls()[1].contains("br=192000"))
    }

    @Test
    fun `resolveStream 纯路径不挂缓存 - 每次都直出`() = runTest {
        val track = io.github.aimkiray.meowsync.core.model.Track(id = "42")
        resolver.resolveStream(track)
        resolver.resolveStream(track)
        // resolveStream 每次独立走 song_url（U4 下载器口径，不读不写缓存）
        assertEquals(2, songUrlCalls().size)
    }

    @Test
    fun `cache key distinguishes scheme effective port and deployment path`() = runTest {
        resolver.resolve("42")
        urlStore.url = "http://TEST.local:80/base/".toHttpUrl()
        resolver.resolve("42")
        assertEquals(1, songUrlCalls().size)

        listOf("http://test.local:8080/base/", "https://test.local:80/base/", "http://test.local/other/")
            .forEachIndexed { index, url ->
                urlStore.url = url.toHttpUrl()
                resolver.resolve("42")
                resolver.resolve("42")
                assertEquals(index + 2, songUrlCalls().size)
            }
    }

    // ── §3.2 notePrefetchedStream（302 终链捕获回写口）──

    @Test
    fun `notePrefetchedStream 写缓存 - resolve 命中终链零上游`() = runTest {
        resolver.notePrefetchedStream(
            "42",
            "http://test.local/base/audio-proxy/t/xyz",
            resolver.resolveEpochSnapshot("42"),
        )
        assertEquals(
            "http://test.local/base/audio-proxy/t/xyz",
            resolver.resolve("42").uri,
        )
        assertEquals(0, songUrlCalls().size)
    }

    @Test
    fun `notePrefetchedStream 非 http 形态拒绝 - file content 相对路径不入`() = runTest {
        resolver.notePrefetchedStream("42", "file:///data/x.mp3", resolver.resolveEpochSnapshot("42"))
        resolver.notePrefetchedStream("42", "content://media/y", resolver.resolveEpochSnapshot("42"))
        resolver.notePrefetchedStream("42", "relative/path", resolver.resolveEpochSnapshot("42"))
        // 全部被拒——resolve 照常走 song_url
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `notePrefetchedStream 键与 resolve 同口径 - 切档后旧终链不串档`() = runTest {
        // 320000 档捕获的终链写入 "42|320000|host"
        resolver.notePrefetchedStream(
            "42",
            "http://test.local/base/audio-proxy/t/xyz",
            resolver.resolveEpochSnapshot("42"),
        )
        settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        // 切到 192000 档 → 键变 miss → 按新档走上游；不命中旧档终链
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `notePrefetchedStream 覆盖既有缓存 - resolve 返回终链`() = runTest {
        // 先走正常解析入缓存，预热捕获的终链覆盖之（同键写后读应见新值）
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        resolver.notePrefetchedStream(
            "42",
            "https://cdn.prefetch/final.mp3",
            resolver.resolveEpochSnapshot("42"),
        )
        assertEquals("https://cdn.prefetch/final.mp3", resolver.resolve("42").uri)
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `notePrefetchedStream 世代闸 - invalidate 后旧快照回写被拒 不落旧链`() = runTest {
        // F-02 第二写点同闸：快照在 invalidate 前取——GET 在途期绑定变更，
        // 迟到的旧绑定 302 终链不得落正缓存（照 :341 钉法直驱时序）
        val epoch = resolver.resolveEpochSnapshot("42")
        resolver.invalidate("42")
        resolver.notePrefetchedStream("42", "http://test.local/base/audio-proxy/t/old", epoch)
        // 若旧终链落缓存这里会零上游命中它；闸拒写 → resolve 照常走上游
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `notePrefetchedStream 世代闸 - invalidate 后新快照回写照常落地`() = runTest {
        // 闸非全拒——invalidate 后新绑定语境（新快照）产出的终链仍写
        resolver.invalidate("42")
        val epoch = resolver.resolveEpochSnapshot("42")
        resolver.notePrefetchedStream("42", "http://test.local/base/audio-proxy/t/new", epoch)
        assertEquals(
            "http://test.local/base/audio-proxy/t/new",
            resolver.resolve("42").uri,
        )
        assertEquals(0, songUrlCalls().size)
    }

    // ── P6 forceRefresh / cacheEntryAgeMs（iOS 终链自愈口）──

    @Test
    fun `forceRefresh 绕过正缓存 - TTL 内重打上游并覆写`() = runTest {
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        api.neteaseHandler = { _, params ->
            songUrlBody(songItem(params["id"] ?: "0", url = "https://cdn.x/fresh.mp3"))
        }
        // TTL 内 forceRefresh——不读正缓存直打上游（自愈不得再喂死链）
        assertEquals(
            "https://cdn.x/fresh.mp3",
            resolver.resolve("42", forceRefresh = true).uri,
        )
        assertEquals(2, songUrlCalls().size)
        // 覆写后普通 resolve 命中新链——无第三次上游
        assertEquals("https://cdn.x/fresh.mp3", resolver.resolve("42").uri)
        assertEquals(2, songUrlCalls().size)
    }

    @Test
    fun `forceRefresh 失败 - 旧缓存项已逐出不留死链`() = runTest {
        resolver.resolve("42")
        api.neteaseHandler = { _, _ -> songUrlBody() }   // 回包无该 id → NOT_FOUND
        assertTrue(runCatching { resolver.resolve("42", forceRefresh = true) }.isFailure)
        // 若旧项仍留，这里会命中旧链零网络；逐出后须重打上游
        api.neteaseHandler = { _, params ->
            songUrlBody(songItem(params["id"] ?: "0", url = "https://cdn.x/back.mp3"))
        }
        assertEquals("https://cdn.x/back.mp3", resolver.resolve("42").uri)
        assertEquals(3, songUrlCalls().size)
    }

    @Test
    fun `cacheEntryAgeMs - 命中项缓存龄与缺项 null`() = runTest {
        assertTrue(resolver.cacheEntryAgeMs("42") == null)
        resolver.resolve("42")
        assertEquals(0L, resolver.cacheEntryAgeMs("42"))
        fakeNow.addAndGet(30_000)
        assertEquals(30_000L, resolver.cacheEntryAgeMs("42"))
        // 探视不动 LRU/不删过期项——超 TTL 仍报真实龄（调用方判预热）
        fakeNow.addAndGet(StreamUrlResolver.TTL_MS)
        assertEquals(30_000L + StreamUrlResolver.TTL_MS, resolver.cacheEntryAgeMs("42"))
    }

    // ── §5.1 invalidate(trackId)（换源绑定变更——trackId|br|host 全键逐出）──

    @Test
    fun `invalidate - 同 trackId 多 br 与 host 键全逐出 他曲键不受影响`() = runTest {
        resolver.resolve("42")                                      // 42|320000|test.local
        settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        resolver.resolve("42")                                      // 42|192000|test.local
        resolver.resolve("99")                                      // 他曲键
        urlStore.url = "http://other.local/base/".toHttpUrl()       // 切 host
        resolver.resolve("42")                                      // 42|192000|other.local
        assertEquals(4, songUrlCalls().size)

        resolver.invalidate("42")
        // 当前 host 直接 miss 重打——缓中条失效后照走上游
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals(5, songUrlCalls().size)
        // 切回原 host——旧 host 的两档键同样已逐出（非只逐当前 host 键）
        urlStore.url = base
        resolver.resolve("42")
        assertEquals(6, songUrlCalls().size)
        // 他曲键不受 trackId 前缀逐出波及——99 在原 host/原档键仍命中零上游
        //（断言须落在其键写入的 host 语境下——切服后新 host 键 miss 属键域语义本身）
        assertEquals("https://cdn.x/99.mp3", resolver.resolve("99").uri)
        assertEquals(6, songUrlCalls().size)
        settings.setAudioQuality(SettingsRepository.QUALITY_HIGH)
        resolver.resolve("42")                                      // 42|320000|test.local 也 miss
        assertEquals(7, songUrlCalls().size)
    }

    @Test
    fun `invalidate - notePrefetchedStream 写入条同逐出`() = runTest {
        // 预热 302 终链回写条与 resolve 同键域——换源后不得再喂旧链
        resolver.notePrefetchedStream(
            "42",
            "http://test.local/base/audio-proxy/t/xyz",
            resolver.resolveEpochSnapshot("42"),
        )
        resolver.invalidate("42")
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `invalidate - 空缓存与无该曲键幂等`() = runTest {
        resolver.invalidate("42")                                   // 空缓存逐出 no-op
        resolver.resolve("42")
        assertEquals(1, songUrlCalls().size)
        resolver.invalidate("43")                                   // 异曲键不存在逐出 no-op
        assertEquals("https://cdn.x/42.mp3", resolver.resolve("42").uri)
        assertEquals(1, songUrlCalls().size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `invalidate - 在途 resolve 回写被世代闸拒 不落旧链`() = runTest {
        // F-02：绑定前发起的在途 resolve（旧 MediaSource open/重试/邻曲预热面）
        // 于 invalidate 后完成——世代快照已变，旧解析产物弃写不进正缓存
        val gate = CompletableDeferred<Unit>()
        api.neteaseHandler = { _, params ->
            gate.await()                                            // 挂住=在途
            songUrlBody(songItem(params["id"] ?: "0", url = "https://cdn.x/stale.mp3"))
        }
        val inFlight = async { resolver.resolve("42") }
        runCurrent()                                                // 推进到 song_url 挂起点
        resolver.invalidate("42")                                   // 绑定变更——bump 世代
        gate.complete(Unit)
        // 在途返回值照常给调用方（本次 open 的播放不受扰），只是回写被拒
        assertEquals("https://cdn.x/stale.mp3", inFlight.await().uri)

        api.neteaseHandler = { _, params ->
            songUrlBody(songItem(params["id"] ?: "0", url = "https://cdn.x/fresh.mp3"))
        }
        // 若陈旧产物落进正缓存，这里会命中 stale 零上游；世代闸拒写 → 重打取新链
        assertEquals("https://cdn.x/fresh.mp3", resolver.resolve("42").uri)
        assertEquals(2, songUrlCalls().size)
    }
}
