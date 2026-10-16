package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.di.buildOkHttpClient
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * ServerReachability：toReachable 映射 + 看门狗裁决（死 host→false、poke→即刻重探、
 * 连通性边沿→poke、noteContact 证活）+ ServerContactInterceptor host:port
 * 记账口径 + /ping 豁免防忙等环。看门狗跑真实 scope + 真实 MockWebServer——
 * await 全带 10s 真超时兜底防挂。
 */
class ServerReachabilityTest {

    private lateinit var server: MockWebServer
    private lateinit var deadUrl: HttpUrl
    private lateinit var store: FakeServerUrlStore
    private lateinit var scope: CoroutineScope
    private val repo = PingRepository(OkHttpClient(), JsonUtil.json)

    @Before
    fun setUp() {
        server = MockWebServer()
        // 探活与业务请求同 dispatcher——恒 500（Http 仍判可达；多次探测不限量）
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500).setBody("server error")
        }
        server.start()
        val dead = MockWebServer()
        dead.start()
        deadUrl = dead.url("/")
        dead.shutdown()   // 端口释放 → connect refused（Unreachable）
        store = FakeServerUrlStore()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun reachability(
        connectivity: FakeConnectivityObserver = FakeConnectivityObserver(),
    ) = ServerReachability({ repo }, store, connectivity, scope)

    @Test
    fun `toReachable - Ok 与 Http 判可达，其余判不可达`() {
        assertTrue(PingResult.Ok.toReachable())
        assertTrue(PingResult.Fail.Http(404).toReachable())
        assertTrue(PingResult.Fail.Http(500).toReachable())
        assertFalse(PingResult.Fail.Timeout.toReachable())
        assertFalse(PingResult.Fail.Tls.toReachable())
        assertFalse(PingResult.Fail.Unreachable.toReachable())
        assertFalse(PingResult.Fail.InvalidUrl.toReachable())
        assertFalse(PingResult.Fail.BadResponse.toReachable())
    }

    @Test
    fun `看门狗 - 死 host 探测翻不可达`() {
        runBlocking {
            store.url = deadUrl
            val reach = reachability()
            withTimeout(10_000) { reach.reachable.first { !it } }
        }
    }

    @Test
    fun `看门狗 - 未配置 serverUrl 不探测，reachable 保持`() {
        runBlocking {
            store.url = null
            val reach = reachability()
            delay(300)   // 看门狗已起步；未配置 → 保持乐观初值
            assertTrue(reach.reachable.value)
        }
    }

    @Test
    fun `看门狗 - noteFailure poke 即刻重探恢复`() {
        runBlocking {
            store.url = deadUrl
            val reach = reachability()
            withTimeout(10_000) { reach.reachable.first { !it } }

            store.url = server.url("/")   // 复活：/ping → 500 → Http → 可达
            reach.noteFailure()           // 作废新鲜度 + poke 看门狗即刻重探
            withTimeout(10_000) { reach.reachable.first { it } }
        }
    }

    @Test
    fun `看门狗 - 连通性边沿 poke 即刻重探（双向）`() {
        runBlocking {
            val connectivity = FakeConnectivityObserver(initial = true)
            store.url = server.url("/")
            val reach = reachability(connectivity)
            delay(300)   // 首探完成 → 可达（10s ≪ 45s，下方 await 成立即边沿戳醒生效）
            assertTrue(reach.reachable.value)

            // 离线沿：server 侧失联 + isOnline 翻 false → poke 即刻重探坐实
            store.url = deadUrl
            connectivity.onlineFlow.value = false
            withTimeout(10_000) { reach.reachable.first { !it } }

            // 在线沿：server 复活 + isOnline 翻 true → poke 即刻重探恢复
            store.url = server.url("/")
            connectivity.onlineFlow.value = true
            withTimeout(10_000) { reach.reachable.first { it } }
        }
    }

    @Test
    fun `noteContact - 服务器有响应即置可达`() {
        runBlocking {
            store.url = deadUrl
            val reach = reachability()
            withTimeout(10_000) { reach.reachable.first { !it } }
            reach.noteContact(deadUrl.host, deadUrl.port)
            assertTrue(reach.reachable.value)
        }
    }

    @Test
    fun `ServerContactInterceptor - server host 记账，异 host 放行不记账`() {
        runBlocking {
        store.url = deadUrl
        val reach = reachability()
        withTimeout(10_000) { reach.reachable.first { !it } }

        val client = buildOkHttpClient(
            cookieJar = SessionCookieJar(InMemoryCookieStore()),
            serverUrlStore = store,
            tokenProvider = { null },
            onSessionExpired = {},
            userAgent = "MeowSync-Android/0.1.0-test (Android 35)",
            reachability = reach,
        )
        fun get(url: HttpUrl) =
            client.newCall(Request.Builder().url(url).get().build()).execute()

        // 异 host（同死端口、127.0.0.1≠localhost）IO 失败：不匹配 server host →
        // 不记账不 poke；若误 noteContact 会翻回 true——保持 false 即未误记
        val otherDeadUrl = deadUrl.newBuilder()
            .host(if (deadUrl.host == "localhost") "127.0.0.1" else "localhost")
            .build()
        try {
            get(otherDeadUrl).close()
            fail("expected IOException")
        } catch (e: IOException) { /* expected */ }
        delay(200)
        assertFalse(reach.reachable.value)

        // server host 拿到 500（非 2xx 也算活——服务器有响应）→ noteContact 置 true
        store.url = server.url("/")
        get(server.url("/boom")).use { assertEquals(500, it.code) }
        assertTrue(reach.reachable.value)

        // server host IOException → noteFailure poke → 看门狗探死 host → false
        store.url = deadUrl
        try {
            get(deadUrl.newBuilder().encodedPath("/x").build()).close()
            fail("expected IOException")
        } catch (e: IOException) { /* expected */ }
        withTimeout(10_000) { reach.reachable.first { !it } }
        }
    }

    @Test
    fun `ServerContactInterceptor - ping 豁免，死 host 上探测速率有界（不成忙等环）`() {
        runBlocking {
        store.url = deadUrl
        // 探测 repo 走带 ServerContactInterceptor 的完整链——/ping 豁免是防
        // 「/ping 失败→noteFailure→poke→立即重探」忙等环的承重件。Lazy 槽
        // 先于 client 装配：看门狗首拍可能早于下方赋值，回落裸 repo 仍探死
        // host 无碍；装配完成后探测即全程过拦截链
        var probeRepo: PingRepository? = null
        val reach = ServerReachability(
            { probeRepo ?: repo },
            store, FakeConnectivityObserver(), scope,
        )
        val calls = AtomicInteger()
        val probeClient = buildOkHttpClient(
            cookieJar = SessionCookieJar(InMemoryCookieStore()),
            serverUrlStore = store,
            tokenProvider = { null },
            onSessionExpired = {},
            userAgent = "MeowSync-Android/0.1.0-test (Android 35)",
            reachability = reach,
        ).newBuilder()
            .addInterceptor { chain ->   // 链尾计数：所有真实出网调用（含 /ping）
                calls.incrementAndGet()
                chain.proceed(chain.request())
            }
            .build()
        probeRepo = PingRepository(probeClient, JsonUtil.json)

        // 死 host：探测恒 IOException。豁免成立 → 收敛在 6s 不可达 cadence 上；
        // 豁免破 → 每跳失败探测自唤醒，2.5s 窗口内出网调用会滚雪球增长
        withTimeout(10_000) { reach.reachable.first { !it } }
        calls.set(0)
        delay(2_500)   // cadence 6s：窗口内至多 1 拍，留边界余量断 ≤2
        assertTrue(
            "/ping exemption broken: probe calls grew unbounded (${calls.get()} in 2.5s)",
            calls.get() <= 2,
        )
        assertFalse(reach.reachable.value)
        }
    }
}
