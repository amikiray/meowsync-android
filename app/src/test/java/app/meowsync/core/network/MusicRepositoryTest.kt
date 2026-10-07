package app.meowsync.core.network

import app.meowsync.core.model.isPlayable
import app.meowsync.core.util.JsonUtil
import app.meowsync.di.buildOkHttpClient
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/** §6.5 MusicRepository 类型化解包 + 请求参数透传 */
class MusicRepositoryTest {

    private class InMemoryCookieStore : CookieStore {
        var raw: String? = null
        override fun load(): String? = raw
        override fun save(serialized: String?) { raw = serialized }
    }

    private class FakeServerUrlStore(var url: HttpUrl? = null) : ServerUrlStore {
        override fun currentHttpUrl(): HttpUrl? = url
    }

    private val json = JsonUtil.json
    private lateinit var server: MockWebServer
    private lateinit var urlStore: FakeServerUrlStore
    private lateinit var api: MeowSyncApi
    private lateinit var music: MusicRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        urlStore = FakeServerUrlStore(server.url("/"))
        val client: OkHttpClient = buildOkHttpClient(
            cookieJar = SessionCookieJar(InMemoryCookieStore()),
            serverUrlStore = urlStore,
            tokenProvider = { null },
            onSessionExpired = {},
            userAgent = "MeowSync-Android/0.1.0-test (Android 35)",
        )
        api = Retrofit.Builder()
            .baseUrl("http://${BaseUrlInterceptor.PLACEHOLDER_HOST}/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MeowSyncApi::class.java)
        music = MusicRepository(api, json)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun enqueueJson(body: String) = server.enqueue(
        MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(body),
    )

    @Test
    fun `cloudSearch - 参数透传且 result 解包`() = runTest {
        enqueueJson("""{"code":200,"result":{"songs":[{"id":33894312,"name":"S"}],"songCount":1}}""")
        val result = music.cloudSearch("kw", limit = 30, offset = 60)
        assertEquals(1, result.songCount)
        assertEquals("33894312", result.songs[0].id)
        val url = server.takeRequest().requestUrl!!
        assertEquals("/cloudsearch", url.encodedPath)
        assertEquals("kw", url.queryParameter("keywords"))
        assertEquals("1", url.queryParameter("type"))
        assertEquals("30", url.queryParameter("limit"))
        assertEquals("60", url.queryParameter("offset"))
    }

    @Test
    fun `songUrl - 固定 purpose=playback 与 br 透传`() = runTest {
        enqueueJson("""{"code":200,"data":[{"id":"1","url":"https://m701.music.126.net/a.mp3","br":320000}]}""")
        val items = music.songUrl(listOf("1"), 320000)
        assertEquals(1, items.size)
        assertTrue(items[0].isPlayable())
        val url = server.takeRequest().requestUrl!!
        assertEquals("playback", url.queryParameter("purpose"))
        assertEquals("320000", url.queryParameter("br"))
        assertEquals("1", url.queryParameter("id"))
    }

    @Test
    fun `playlistDetail - playlist null 归一为 null`() = runTest {
        enqueueJson("""{"code":200,"playlist":null}""")
        assertNull(music.playlistDetail("998877"))
    }

    @Test
    fun `playlistTrackAll - songs 解包`() = runTest {
        enqueueJson("""{"code":200,"songs":[{"id":"bv_BV1_p2","bilibili":{"bvid":"BV1","page":2}}]}""")
        val tracks = music.playlistTrackAll("5", limit = 100)
        assertEquals("bv_BV1_p2", tracks[0].id)
        assertEquals("BV1", tracks[0].bilibili?.bvid)
    }

    @Test
    fun `lyric - lrc tlyric romalrc 三块可缺省`() = runTest {
        enqueueJson("""{"code":200,"lrc":{"lyric":"[00:01.00]hi"}}""")
        val resp = music.lyric("1")
        assertEquals("[00:01.00]hi", resp.lrc?.lyric)
        assertNull(resp.tlyric)
    }
}
