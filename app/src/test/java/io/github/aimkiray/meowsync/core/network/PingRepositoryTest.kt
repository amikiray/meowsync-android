package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** §4.3 PingRepository：PingResult 失败归因（Ok/Http/BadResponse/Tls/Timeout/Unreachable/InvalidUrl） */
class PingRepositoryTest {

    private lateinit var server: MockWebServer
    private val repo = PingRepository(OkHttpClient(), JsonUtil.json)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `2xx 且 ok=true - Ok；根级 ping 剥离 base-path`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        assertEquals(PingResult.Ok, repo.ping(server.url("/user/prefix/").toString()))
        assertEquals("/ping", server.takeRequest().path)
    }

    @Test
    fun `2xx 但 body 断言失败 - BadResponse`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":false}"""))
        assertEquals(PingResult.Fail.BadResponse, repo.ping(server.url("/").toString()))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>nginx landing</html>"))
        assertEquals(PingResult.Fail.BadResponse, repo.ping(server.url("/").toString()))
    }

    @Test
    fun `非 2xx - Http 携带状态码`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(PingResult.Fail.Http(404), repo.ping(server.url("/").toString()))
    }

    @Test
    fun `非法 URL - InvalidUrl`() = runTest {
        assertEquals(PingResult.Fail.InvalidUrl, repo.ping("not a url :::"))
        assertEquals(PingResult.Fail.InvalidUrl, repo.ping("ftp://x"))
    }

    @Test
    fun `https 打到明文端口 - 归为 Fail 而非 Ok（TLS 层失败的具体子型由 classifyPingFailure 定）`() =
        runTest {
            val https = server.url("/").newBuilder().scheme("https").build()
            assertTrue(repo.ping(https) is PingResult.Fail)
        }

    @Test
    fun `classifyPingFailure - SSLException 族归 Tls`() {
        assertEquals(
            PingResult.Fail.Tls,
            classifyPingFailure(SSLHandshakeException("Remote host terminated the handshake")),
        )
        assertEquals(PingResult.Fail.Tls, classifyPingFailure(SSLPeerUnverifiedException("hostname")))
        assertEquals(PingResult.Fail.Tls, classifyPingFailure(SSLException("cert")))
    }

    @Test
    fun `classifyPingFailure - 超时与其余 IO 归因`() {
        assertEquals(PingResult.Fail.Timeout, classifyPingFailure(SocketTimeoutException("timed out")))
        assertEquals(PingResult.Fail.Unreachable, classifyPingFailure(ConnectException("refused")))
        assertEquals(PingResult.Fail.Unreachable, classifyPingFailure(UnknownHostException("dns")))
    }

    @Test
    fun `读超时 - Timeout`() = runTest {
        val slowRepo = PingRepository(
            OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build(),
            JsonUtil.json,
        )
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeadersDelay(2, TimeUnit.SECONDS)
                .setBody("""{"ok":true}"""),
        )
        assertEquals(PingResult.Fail.Timeout, slowRepo.ping(server.url("/").toString()))
    }

    @Test
    fun `连接被拒 - Unreachable`() = runTest {
        val dead = MockWebServer()
        dead.start()
        val deadUrl = dead.url("/")
        dead.shutdown()   // 端口释放 → connect refused
        assertTrue(repo.ping(deadUrl) is PingResult.Fail.Unreachable)
    }
}
