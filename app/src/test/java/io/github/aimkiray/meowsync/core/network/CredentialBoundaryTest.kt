package io.github.aimkiray.meowsync.core.network

import android.content.SharedPreferences
import io.github.aimkiray.meowsync.di.networkModule
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.dsl.koinApplication
import org.koin.dsl.module

class CredentialBoundaryTest {
    @Test
    fun `Ktor authorizes each hop including explicit port, third party, and return to origin`() = runTest {
        val base = "https://server.test"
        val seen = mutableListOf<List<String?>>()
        val jar = SessionCookiesStorage(SessionCookies(InMemoryCookieStore()) { 1000L })
        val cfg = MeowSyncClientConfig({ base }, "test", jar, { "token-fixture" }, { 1000L })
        val locations = listOf(
            "https://server.test:443/same/qq/stream", "https://server.test:8443/qq/stream",
            "https://cdn.test/qq/stream", "$base/back/qq/stream",
        )
        meowSyncHttpClient(MockEngine, cfg) {
            engine {
                addHandler { req ->
                    val index = seen.size
                    seen += SESSION_CREDENTIAL_HEADERS.map { req.headers[it] }
                    if (index < locations.size) {
                        val heads = listOf(HttpHeaders.Location to listOf(locations[index])) + when (index) {
                            0 -> listOf(HttpHeaders.SetCookie to listOf("ms_session=cookie-fixture; Secure; Path=/"))
                            2 -> listOf(HttpHeaders.SetCookie to listOf("ms_session=foreign-fixture; Path=/"))
                            else -> emptyList()
                        }
                        respond("", HttpStatusCode.Found, headersOf(*heads.toTypedArray()))
                    } else respond("OK")
                }
            }
        }.use { client ->
            client.get("$base/qq/stream") {
                headers {
                    append(HttpHeaders.Authorization, "Bearer fixture")
                    append(DOWNLOAD_TOKEN_HEADER, "explicit-fixture")
                }
            }
            client.get(locations[2]) {
                headers {
                    SESSION_CREDENTIAL_HEADERS.forEach { append(it, "direct-fixture") }
                }
            }
        }
        val empty = listOf(null, null, null)
        assertEquals(listOf(
            listOf(null, "explicit-fixture", "Bearer fixture"),
            listOf("ms_session=cookie-fixture", "explicit-fixture", "Bearer fixture"),
            empty, empty,
            listOf("ms_session=cookie-fixture", "token-fixture", null),
            empty,
        ), seen)
    }

    @Test
    fun `production Android binding gates cold process credentials before any Activity`() = runTest {
        val base = "https://server.test"
        val url = Url("$base/qq/stream")
        val prefs = MapSharedPreferences()
        val store = SharedPrefsCookieStore(prefs)
        val origin = checkNotNull(url.httpOrigin())
        SessionCookies(store) { 0L }.saveResponseCookies(
            origin, listOf(SessionCookie("ms_session", "persisted", Long.MAX_VALUE, secure = true)),
        )
        val persisted = checkNotNull(store.load())
        val app = koinApplication {
            modules(networkModule, module { single<SharedPreferences> { prefs } })
        }
        try {
            // Same bindings used by Application.onCreate and Ktor, with no Activity or resumer.
            val jar = app.koin.get<SessionCookieJar>()
            val storage = SessionCookiesStorage(app.koin.get<SessionCookies>())
            assertNull(jar.generation())
            val seen = mutableListOf<List<String?>>()
            val config = MeowSyncClientConfig({ base }, "test", storage, { "token" }, { 0L })
            meowSyncHttpClient(MockEngine, config) {
                engine {
                    addHandler { request ->
                        seen += SESSION_CREDENTIAL_HEADERS.map { request.headers[it] }
                        respond("OK", headers = headersOf(HttpHeaders.SetCookie, "ms_session=reply; Secure; Path=/"))
                    }
                }
            }.use { client ->
                client.get(url.toString()) { headers { append(HttpHeaders.Authorization, "fixture") } }
                assertEquals(listOf(listOf(null, null, null)), seen)
                assertTrue(storage.get(url).isEmpty())
                assertEquals(persisted, store.load())

                jar.finishServerSwitch()
                client.get(url.toString())
                assertEquals(listOf("ms_session=persisted", "token", null), seen.last())
                assertEquals("reply", storage.get(url).single().value)
            }
        } finally {
            app.close()
        }
    }

    @Test
    fun `same-origin deployment switch discards cookies from before and during suspended flip`() = runTest {
        val old = "https://server.test/old"
        val next = "https://server.test/new"
        val base = AtomicReference(old)
        val store = InMemoryCookieStore()
        val sessions = SessionCookies(store) { 1000L }
        val storage = SessionCookiesStorage(sessions)
        val jar = SessionCookieJar(sessions)
        val cfg = MeowSyncClientConfig(base::get, "test", storage, { "token" }, { 1000L })
        storage.addCookie(Url(old), io.ktor.http.Cookie("ms_session", "old", path = "/"))
        val beforeOnWire = CompletableDeferred<Unit>()
        val duringOnWire = CompletableDeferred<Unit>()
        val releaseResponses = CompletableDeferred<Unit>()
        val waitingToFlip = CompletableDeferred<Unit>()
        val commitUrl = CompletableDeferred<Unit>()
        meowSyncHttpClient(MockEngine, cfg) {
            engine {
                addHandler { req ->
                    val headers = SESSION_CREDENTIAL_HEADERS.map { req.headers[it] }
                    when (req.url.encodedPath) {
                        "/old/before/qq/stream" -> {
                            assertEquals(listOf("ms_session=old", "token", null), headers)
                            beforeOnWire.complete(Unit)
                            releaseResponses.await()
                        }
                        "/old/late/qq/stream" -> {
                            assertEquals(listOf(null, null, null), headers)
                            duringOnWire.complete(Unit)
                            releaseResponses.await()
                        }
                        "/old/during/qq/stream" -> assertEquals(listOf(null, null, null), headers)
                        "/new/qq/stream" -> assertEquals(listOf(null, "token", null), headers)
                        else -> error("Unexpected path: ${req.url.encodedPath}")
                    }
                    respond("OK", headers = headersOf(HttpHeaders.SetCookie, "ms_session=reply; Secure; Path=/"))
                }
            }
        }.use { client ->
            val before = async { client.get("$old/before/qq/stream") }
            beforeOnWire.await()
            val switch = async {
                jar.beginServerSwitch()
                assertTrue(storage.get(Url(old)).isEmpty())
                jar.clear()
                waitingToFlip.complete(Unit)
                commitUrl.await()
                base.set(next)
                jar.finishServerSwitch()
            }
            waitingToFlip.await()
            client.get("$old/during/qq/stream") { headers { append(HttpHeaders.Authorization, "old") } }
            assertEquals(null, store.load())
            val late = async { client.get("$old/late/qq/stream") }
            duringOnWire.await()
            commitUrl.complete(Unit)
            switch.await()
            releaseResponses.complete(Unit)
            before.await()
            late.await()
            assertEquals(null, store.load())
            client.get("$next/qq/stream")
            assertEquals("reply", storage.get(Url(next)).single().value)
        }
    }

    @Test
    fun `Ktor rejects direct public HTTP and never sends a HTTPS downgrade`() = runTest {
        var requests = 0
        val cfg = MeowSyncClientConfig(
            { "https://server.test" }, "test", SessionCookiesStorage(SessionCookies(InMemoryCookieStore()) { 0L }),
            nowMs = { 0L },
        )
        meowSyncHttpClient(MockEngine, cfg) {
            engine {
                addHandler {
                    requests++
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1/qq/stream"))
                }
            }
        }.use { client ->
            assertTrue(runCatching { client.get("http://public.test/qq/stream") }.exceptionOrNull() is CleartextPolicyException)
            assertEquals(0, requests)
            runCatching { client.get("https://server.test/qq/stream") }
            assertEquals(1, requests)
        }
    }

    @Test
    fun `allowlist is literal and does not accept prefixes hostnames or public infrastructure`() {
        for (host in listOf("10.0.0.1", "172.31.99.2", "192.168.1.2", "127.0.0.1", "[::1]", "[fd00::1]")) {
            assertEquals(host, true, Url("http://$host/").httpOrigin()?.allowsCleartext())
        }
        for (host in listOf("10.0.0.1.test", "local.test", "localhost", "172.32.0.1", "169.254.169.254", "203.0.113.1", "[2001:db8::1]")) {
            assertEquals(host, false, Url("http://$host/").httpOrigin()?.allowsCleartext())
        }
    }
}
