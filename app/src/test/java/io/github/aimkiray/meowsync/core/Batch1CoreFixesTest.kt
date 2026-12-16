package io.github.aimkiray.meowsync.core

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.model.AuthStatus
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.SyncItem
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.OkHttpPingRepository
import io.github.aimkiray.meowsync.core.network.OkHttpSessionCookieJar
import io.github.aimkiray.meowsync.core.network.PingResult
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.SessionCookie
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.httpOrigin
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.core.util.NullAsZeroLongSerializer
import io.github.aimkiray.meowsync.core.util.proxiedCoverUrl
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class Batch1CoreFixesTest {

    @Test
    fun `ping cancels promptly on hung server and bounds response body`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.path) {
                    "/ping" -> MockResponse().setHeadersDelay(10, TimeUnit.SECONDS).setBody("""{"ok":true}""")
                    else -> MockResponse().setResponseCode(404)
                }
        }
        server.start()
        try {
            val repo = OkHttpPingRepository(OkHttpClient(), JsonUtil.json)
            val t0 = System.nanoTime()
            val res = withTimeoutOrNull(250L) { repo.ping(server.url("/")) }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertNull(res)
            assertTrue("Expected prompt cancellation (<2000ms), got ${elapsedMs}ms", elapsedMs < 2_000L)
        } finally {
            server.shutdown()
        }

        val largeServer = MockWebServer()
        largeServer.enqueue(MockResponse().setResponseCode(200).setBody("x".repeat(32_768)))
        largeServer.start()
        try {
            val repo = OkHttpPingRepository(OkHttpClient(), JsonUtil.json)
            assertEquals(PingResult.Fail.BadResponse, repo.ping(largeServer.url("/")))
        } finally {
            largeServer.shutdown()
        }
    }

    @Test
    fun `session manager generation prevents slow logout from wiping fresh login and tolerates store IO failure`() = runTest {
        var throwOnSave = false
        var saved: String? = null
        val store = object : CookieStore {
            override fun load(): String? = saved
            override fun save(serialized: String?) {
                if (throwOnSave) throw IOException("disk full")
                saved = serialized
            }
        }
        val cookies = SessionCookies(store, { 1_000L })
        val jar = OkHttpSessionCookieJar(cookies)
        val manager = SessionManager(jar)
        val origin = "http://127.0.0.1:3101/".toHttpUrl().httpOrigin()!!
        cookies.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "tok1", Long.MAX_VALUE)))
        manager.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "alice"))

        val logoutGate = CompletableDeferred<Unit>()
        val api = object : io.github.aimkiray.meowsync.core.network.MeowSyncApi by FakeMeowSyncApi() {
            override suspend fun authLogout(): OkResponse {
                logoutGate.await()
                return OkResponse(code = 200)
            }
        }

        val job = launch { manager.logout(api) }
        advanceUntilIdle()
        // New login lands while old logout HTTP request is still in-flight
        cookies.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "tok2", Long.MAX_VALUE)))
        manager.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "bob"))
        logoutGate.complete(Unit)
        job.join()

        assertEquals(SessionManager.SessionState.LOGGED_IN, manager.state.value)
        assertEquals("bob", manager.username.value)
        assertEquals(1, cookies.cookiesForRequest(origin, "/").size)

        // Store IO failure during notifySessionExpired must still transition state to LOGGED_OUT
        throwOnSave = true
        manager.notifySessionExpired()
        assertEquals(SessionManager.SessionState.LOGGED_OUT, manager.state.value)
        assertNull(manager.username.value)
    }

    @Test
    fun `expired cookie cleanup tolerates store IO failure`() {
        var now = 1_000L
        var throwOnSave = false
        var saved: String? = null
        val store = object : CookieStore {
            override fun load(): String? = saved
            override fun save(serialized: String?) {
                if (throwOnSave) throw IOException("ENOSPC")
                saved = serialized
            }
        }
        val cookies = SessionCookies(store, { now })
        val origin = "http://127.0.0.1:3101/".toHttpUrl().httpOrigin()!!
        cookies.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "tok", 2_000L)))
        now = 3_000L
        throwOnSave = true
        assertTrue(cookies.cookiesForRequest(origin, "/").isEmpty())
    }

    @Test
    fun `sync applier trims remote tombstones to PL_TOMB_CAP`() = runTest {
        val store = FakeSyncStore()
        val applier = SyncApplier().apply { clock = { 10_000L } }
        repeat(SyncRepository.PL_TOMB_CAP + 5) { i ->
            applier.applyItem(
                store,
                SyncItem(key = "playlist:p$i", value = null, updatedAt = 1_000L + i, deleted = true, seq = i.toLong() + 1L),
            )
        }
        assertTrue(store.tombs.size <= SyncRepository.PL_TOMB_CAP)
    }

    @Test
    fun `proxiedCoverUrl rejects sibling path prefix and host suffix spoofing`() {
        val subpathBase = object : ServerUrlProvider {
            override fun currentHttpUrlString(): String = "https://example.com/meowsync"
        }
        assertNull(proxiedCoverUrl("https://example.com/meowsync-evil/a.jpg", subpathBase))
        assertEquals(
            "https://example.com/meowsync/downloads/songs/1/file",
            proxiedCoverUrl("https://example.com/meowsync/downloads/songs/1/file", subpathBase),
        )

        val bareHostBase = object : ServerUrlProvider {
            override fun currentHttpUrlString(): String = "https://example.com"
        }
        assertNull(proxiedCoverUrl("https://example.com.evil.com/a.jpg", bareHostBase))
    }

    @Serializable
    private data class SeqHolder(
        @Serializable(with = NullAsZeroLongSerializer::class)
        val seq: Long,
    )

    @Test
    fun `NullAsZeroLongSerializer rejects out-of-range finite doubles`() {
        assertThrows(SerializationException::class.java) {
            JsonUtil.json.decodeFromString(SeqHolder.serializer(), """{"seq":1e20}""")
        }
    }

    @Test
    fun `repairedStringPref emits default even when self-heal edit throws IOException`() = runTest {
        val failingDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> =
                flowOf(preferencesOf(SettingsRepository.KEY_UI_CHROME to "corrupt_value"))
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                throw IOException("read-only")
            }
        }
        val repo = SettingsRepository(failingDataStore, KeyValueStore(MapSharedPreferences()))
        assertEquals(SettingsRepository.DEFAULT_UI_CHROME, repo.uiChrome.first())
    }

    @Test
    fun `ServerReachability ignores noteContact from old server host`() = runTest {
        val current: HttpUrl = "http://server-b.local:3101/".toHttpUrl()
        val store = object : ServerUrlStore {
            override fun currentHttpUrl(): HttpUrl = current
        }
        val reach = ServerReachability(
            serverUrlProvider = store,
            connectivity = FakeConnectivityObserver(),
            pingRepository = { error("not called") },
            scope = backgroundScope,
        )
        val field = ServerReachability::class.java.getDeclaredField("_reachable")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (field.get(reach) as MutableStateFlow<Boolean>).value = false
        reach.noteContact("server-a.local", 3101)
        assertEquals(false, reach.reachable.value)
        reach.noteContact("server-b.local", 3101)
        assertEquals(true, reach.reachable.value)
    }
}
