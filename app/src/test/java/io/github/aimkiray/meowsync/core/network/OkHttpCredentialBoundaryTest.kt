package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.download.OkHttpDownloader
import io.github.aimkiray.meowsync.di.buildOkHttpClient
import java.net.InetAddress
import java.net.Proxy
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OkHttpCredentialBoundaryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `production download client scopes the wire through HTTPS redirects and rejects cleartext return`() = runTest {
        // Public synthetic fixture, trusted only by this test client. No external connections.
        val password = "fixture-only".toCharArray()
        val keys = KeyStore.getInstance("PKCS12").apply {
            checkNotNull(javaClassResource()).use { load(it, password) }
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }
        val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val tls = SSLContext.getInstance("TLS").apply { init(keyManagers.keyManagers, trustManagers.trustManagers, null) }
        val trust = trustManagers.trustManagers.single() as X509TrustManager
        val ip = checkNotNull(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        MockWebServer().use { origin ->
            MockWebServer().use { peer ->
                MockWebServer().use { clear ->
                    origin.useHttps(tls.socketFactory, false)
                    peer.useHttps(tls.socketFactory, false)
                    origin.start(ip, 0)
                    peer.start(ip, 0)
                    clear.start(ip, 0)
                    val initial = origin.url("/media/qq/stream").newBuilder().host("localhost").build()
                    val same = initial.newBuilder().encodedPath("/media/same/qq/stream").build()
                    val otherPort = peer.url("/media/qq/stream").newBuilder().host("localhost").build()
                    val otherHost = otherPort.newBuilder().host("127.0.0.1").build()
                    val back = initial.newBuilder().encodedPath("/outside/qq/stream").build()
                    val cookieJar = SessionCookieJar(InMemoryCookieStore())
                    cookieJar.saveFromResponse(initial, listOf(Cookie.parse(initial, "ms_session=session-fixture; Secure; Path=/media")!!))
                    val client = buildOkHttpClient(cookieJar, FakeServerUrlStore(initial), { "token-fixture" }, {}, "test")
                        .newBuilder().sslSocketFactory(tls.socketFactory, trust).proxy(Proxy.NO_PROXY)
                        .callTimeout(5, TimeUnit.SECONDS).build()
                    val downloader = OkHttpDownloader(client)
                    origin.enqueue(redirect(same.toString()))
                    origin.enqueue(redirect(otherPort.toString()))
                    peer.enqueue(redirect(otherHost.toString()).addHeader("Set-Cookie", "ms_session=foreign-fixture; Secure; Path=/"))
                    peer.enqueue(redirect(back.toString()))
                    origin.enqueue(MockResponse().setBody("fixture"))
                    val part = temp.newFile("download.part")
                    downloader.download(initial.toString(), part)
                    assertEquals("fixture", part.readText())
                    repeat(2) {
                        val sameOrigin = checkNotNull(origin.takeRequest(1, TimeUnit.SECONDS))
                        assertEquals("ms_session=session-fixture", sameOrigin.getHeader("Cookie"))
                        assertEquals("token-fixture", sameOrigin.getHeader(DOWNLOAD_TOKEN_HEADER))
                    }
                    repeat(2) {
                        val other = checkNotNull(peer.takeRequest(1, TimeUnit.SECONDS))
                        SESSION_CREDENTIAL_HEADERS.forEach { assertNull(other.getHeader(it)) }
                    }
                    val returned = checkNotNull(origin.takeRequest(1, TimeUnit.SECONDS))
                    assertNull(returned.getHeader("Cookie"))
                    assertEquals("token-fixture", returned.getHeader(DOWNLOAD_TOKEN_HEADER))
                    assertTrue(cookieJar.loadForRequest(otherPort).isEmpty())

                    peer.enqueue(MockResponse().setBody("direct"))
                    val direct = Request.Builder().url(otherPort).apply {
                        SESSION_CREDENTIAL_HEADERS.forEach { header(it, "explicit-fixture") }
                    }.build()
                    client.newCall(direct).execute().close()
                    val directWire = checkNotNull(peer.takeRequest(1, TimeUnit.SECONDS))
                    SESSION_CREDENTIAL_HEADERS.forEach { assertNull(directWire.getHeader(it)) }

                    val local = clear.url("/local").newBuilder().host(ip.hostAddress).build()
                    clear.enqueue(redirect("/same-origin"))
                    clear.enqueue(MockResponse().setBody("local"))
                    assertEquals(200, client.newCall(Request.Builder().url(local).build()).execute().use { it.code })
                    assertEquals("/local", checkNotNull(clear.takeRequest(1, TimeUnit.SECONDS)).path)
                    assertEquals("/same-origin", checkNotNull(clear.takeRequest(1, TimeUnit.SECONDS)).path)
                    origin.enqueue(redirect(local.toString()))
                    val blocked = runCatching { downloader.download(initial.toString(), part) }.exceptionOrNull()
                    assertTrue(blocked is CleartextPolicyException)
                    assertEquals(2, clear.requestCount)
                    val public = Request.Builder().url("http://public.test/not-sent").build()
                    assertTrue(runCatching { client.newCall(public).execute().close() }.exceptionOrNull() is CleartextPolicyException)
                }
            }
        }
    }

    private fun javaClassResource() = javaClass.getResourceAsStream("/credential-boundary/loopback-test-only.pkcs12.fixture")

    private fun redirect(target: String) = MockResponse().setResponseCode(302).addHeader("Location", target)
}
