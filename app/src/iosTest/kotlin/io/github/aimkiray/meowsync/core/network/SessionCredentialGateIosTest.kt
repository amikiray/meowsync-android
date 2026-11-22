package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.download.buildDownloadRequest
import io.github.aimkiray.meowsync.core.download.cleanDownloadRedirect
import io.ktor.client.engine.darwin.DarwinClientEngineConfig
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.setValue
import platform.Foundation.valueForHTTPHeaderField

/**
 * iOS 凭据闸测试——覆盖面（与实现同源，**不再自称「两处消费方同钉」**）：
 *
 * 1. `sameOrigin` / `withoutSessionCredentials`（iosMain 共享件
 *    `ServerCredentialHeaders.kt`）纯函数矩阵：scheme+host+生效 port 三元组
 *    同源放行；异 host / 异 scheme（含 https→http 降级与 **http→https
 *    升级**）/ 异 port / 成员缺失 → 剥 [SESSION_CREDENTIAL_HEADERS] 全表，
 *    Range/User-Agent 等非凭据头保留；隐式默认 port ≡ 显式。
 * 2. `mergeTerminalHeaders` 终链合并过滤（F6）：非 gated 终链剔除上游
 *    Cookie/x-download-token/Authorization；gated 终链保留本次注入头并
 *    覆盖上游同名凭据，非凭据头透传。
 * 3. **接线断言（F2）**：构造 `iosMeowSyncHttpClient(...)` 后经
 *    `client.engineConfig as DarwinClientEngineConfig` 取生产装配的
 *    `requestConfig`，按跨源/同源请求驱动，断言闸确实装上并生效——
 *    删掉 `IosMeowSyncNetwork.kt` 的 `configureRequest` 块该用例即红。
 *
 * **未覆盖**：下载传输 `willPerformHTTPRedirection` delegate 分支、Darwin
 * 引擎逐跳 302 的运行时行为（需 macOS/真机起异源 302 mock 观察对端收包）。
 * Windows 宿主 `iosSimulatorArm64Test` SKIP-env，本文件在 Windows 上只做
 * 编译校验（`:app:compileTestKotlinIosSimulatorArm64`）。
 */
class SessionCredentialGateIosTest {

    private fun req(url: String): NSMutableURLRequest =
        NSMutableURLRequest.requestWithURL(NSURL.URLWithString(url)!!)

    // ── sameOrigin 矩阵 ──

    @Test
    fun `sameOrigin - 三元组全等放行含大小写与隐式port`() {
        assertTrue(
            sameOrigin(
                NSURL.URLWithString("http://srv.local/a"),
                NSURL.URLWithString("http://srv.local/b"),
            ),
        )
        assertTrue(
            sameOrigin(
                NSURL.URLWithString("http://SRV.LOCAL:80/a"),
                NSURL.URLWithString("http://srv.local/b"),
            ),
        )
        assertTrue(
            sameOrigin(
                NSURL.URLWithString("https://srv.local/a"),
                NSURL.URLWithString("https://srv.local:443/b"),
            ),
        )
        assertTrue(
            sameOrigin(
                NSURL.URLWithString("http://srv.local:8090/a"),
                NSURL.URLWithString("http://srv.local:8090/b"),
            ),
        )
    }

    @Test
    fun `sameOrigin - 异host异port异scheme降级均跨源`() {
        assertFalse(
            sameOrigin(
                NSURL.URLWithString("http://srv.local/a"),
                NSURL.URLWithString("http://cdn.evil/x"),
            ),
        )
        // 同 host 异 port → 跨源（原 host-only 判据漏网面）
        assertFalse(
            sameOrigin(
                NSURL.URLWithString("http://srv.local:8090/a"),
                NSURL.URLWithString("http://srv.local:9090/b"),
            ),
        )
        // https→http 同 host 降级 → 跨源（凭据不过明文信道）
        assertFalse(
            sameOrigin(
                NSURL.URLWithString("https://srv.local/a"),
                NSURL.URLWithString("http://srv.local/b"),
            ),
        )
        // 隐式 443 vs http:443——scheme 不同仍跨源
        assertFalse(
            sameOrigin(
                NSURL.URLWithString("https://srv.local/a"),
                NSURL.URLWithString("http://srv.local:443/b"),
            ),
        )
        // 成员缺失 → 跨源（保守收口）
        assertFalse(sameOrigin(null, NSURL.URLWithString("http://srv.local/b")))
        assertFalse(sameOrigin(NSURL.URLWithString("http://srv.local/a"), null))
    }

    @Test
    fun `sameOrigin - http升级https同判跨源与https隐式443同源`() {
        // F1 已知行为：scheme 必须相等——http→https 升级也判跨源、凭据被剥
        //（Ktor HttpRedirect 自身只拦 https→http 降级、放行升级跟跳）。
        assertFalse(
            sameOrigin(
                NSURL.URLWithString("http://srv.local/a"),
                NSURL.URLWithString("https://srv.local/b"),
            ),
        )
        // https 隐式 443 ≡ 显式 :443——升级侧的同源基线不受影响。
        assertTrue(
            sameOrigin(
                NSURL.URLWithString("https://srv.local:443/a"),
                NSURL.URLWithString("https://srv.local/b"),
            ),
        )
    }

    @Test
    fun `sameOrigin - ktor基址版对齐同矩阵`() {
        val base = Url("http://srv.local:8090/")
        assertTrue(sameOrigin(NSURL.URLWithString("http://srv.local:8090/a"), base))
        assertFalse(sameOrigin(NSURL.URLWithString("http://cdn.evil/a"), base))
        assertFalse(sameOrigin(NSURL.URLWithString("http://srv.local:9090/a"), base))
        assertFalse(sameOrigin(NSURL.URLWithString("https://srv.local:8090/a"), base))
        assertFalse(sameOrigin(null, base))
        // 隐式默认 port 基址
        val base443 = Url("https://srv.local/")
        assertTrue(sameOrigin(NSURL.URLWithString("https://srv.local:443/a"), base443))
        assertFalse(sameOrigin(NSURL.URLWithString("http://srv.local/a"), base443))
    }

    // ── 接线断言（F2）：生产工厂是否真的把闸装进引擎配置 ──

    @Test
    fun `接线 - iosMeowSyncHttpClient 引擎配置已安装出站凭据闸`() {
        val client = iosMeowSyncHttpClient(
            MeowSyncClientConfig(
                baseUrl = { "https://srv.local/" },
                userAgent = "credential-gate-test",
                cookieStorage = AcceptAllCookiesStorage(),
                nowMs = { 0L },
            ),
        )
        try {
            val engineConfig = client.engineConfig as DarwinClientEngineConfig
            // 对照基线：未装配的 requestConfig 是空 lambda，原样放行。
            val pristine = NSMutableURLRequest.requestWithURL(
                NSURL.URLWithString("https://cdn.evil/x")!!,
            )
            pristine.setValue("ms_session=abc", forHTTPHeaderField = "Cookie")
            DarwinClientEngineConfig().requestConfig(pristine)
            assertEquals("ms_session=abc", pristine.valueForHTTPHeaderField("Cookie"))
            // 生产工厂装配的 requestConfig：跨源请求必须剥凭据头（闸已接上）。
            val cross = NSMutableURLRequest.requestWithURL(
                NSURL.URLWithString("https://cdn.evil/x")!!,
            )
            cross.setValue("ms_session=abc", forHTTPHeaderField = "Cookie")
            cross.setValue("tok", forHTTPHeaderField = "x-download-token")
            cross.setValue("Bearer x", forHTTPHeaderField = "Authorization")
            cross.setValue("bytes=0-", forHTTPHeaderField = "Range")
            engineConfig.requestConfig(cross)
            assertNull(cross.valueForHTTPHeaderField("Cookie"))
            assertNull(cross.valueForHTTPHeaderField("x-download-token"))
            assertNull(cross.valueForHTTPHeaderField("Authorization"))
            assertEquals("bytes=0-", cross.valueForHTTPHeaderField("Range"))
            // 同源请求原样放行——证明 base 读口也接在同一闭包里。
            val same = NSMutableURLRequest.requestWithURL(
                NSURL.URLWithString("https://srv.local/v1/downloads/a")!!,
            )
            same.setValue("ms_session=abc", forHTTPHeaderField = "Cookie")
            engineConfig.requestConfig(same)
            assertEquals("ms_session=abc", same.valueForHTTPHeaderField("Cookie"))
        } finally {
            client.close()
        }
    }

    @Test
    fun `download redirects keep cookie path and follow HTTPS CDN with clean headers`() {
        val original = buildDownloadRequest(
            "https://server.test/media/a", 0,
            ScopedCookieHeaders("/media").apply { put("Cookie", "ms_session=fixture") },
            forDaemon = false, userAgent = "test",
        )
        fun proposed(url: String) = req(url).apply {
            SESSION_CREDENTIAL_HEADERS.forEach { setValue("copied-fixture", forHTTPHeaderField = it) }
            setValue("bytes=2-", forHTTPHeaderField = "Range")
        }
        val inPath = cleanDownloadRedirect(original, original.URL, proposed("https://server.test/media/b"), false)
        assertEquals("ms_session=fixture", inPath?.valueForHTTPHeaderField("Cookie"))
        val outOfPath = cleanDownloadRedirect(original, original.URL, proposed("https://server.test/other"), false)
        assertNull(outOfPath?.valueForHTTPHeaderField("Cookie"))
        val cdn = cleanDownloadRedirect(original, original.URL, proposed("https://cdn.test/media/a"), false)
        assertEquals("bytes=2-", cdn?.valueForHTTPHeaderField("Range"))
        SESSION_CREDENTIAL_HEADERS.forEach { assertNull(cdn?.valueForHTTPHeaderField(it)) }
        val returned = cleanDownloadRedirect(original, original.URL, proposed("https://server.test/media/b"), true)
        assertEquals("bytes=2-", returned?.valueForHTTPHeaderField("Range"))
        SESSION_CREDENTIAL_HEADERS.forEach { assertNull(returned?.valueForHTTPHeaderField(it)) }
        assertNull(cleanDownloadRedirect(original, original.URL, proposed("http://server.test/media/a"), false))
    }

    // ── withoutSessionCredentials 剥离面 ──

    @Test
    fun `withoutSessionCredentials - 全表剥除非凭据头保留`() {
        val r = req("http://cdn.evil/x")
        r.setValue("ms_session=abc", forHTTPHeaderField = "Cookie")
        r.setValue("tok", forHTTPHeaderField = "x-download-token")
        r.setValue("Bearer x", forHTTPHeaderField = "Authorization")
        r.setValue("bytes=5-", forHTTPHeaderField = "Range")
        r.setValue("ua", forHTTPHeaderField = "User-Agent")
        val out = r.withoutSessionCredentials()
        assertNull(out.valueForHTTPHeaderField("Cookie"))
        assertNull(out.valueForHTTPHeaderField("x-download-token"))
        assertNull(out.valueForHTTPHeaderField("Authorization"))
        assertEquals("bytes=5-", out.valueForHTTPHeaderField("Range"))
        assertEquals("ua", out.valueForHTTPHeaderField("User-Agent"))
    }

    // ── mergeTerminalHeaders 终链合并过滤面（F6，AVPlayer 不经 Ktor 闸）──

    @Test
    fun `mergeTerminalHeaders - 非gated终链剔除上游凭据头`() {
        val merged = mergeTerminalHeaders(
            upstream = mapOf(
                "Cookie" to "ms_session=leak",
                "x-download-token" to "leak-token",
                "Authorization" to "Bearer leak",
                "Range" to "bytes=0-",
                "User-Agent" to "ua",
            ),
            injected = emptyMap(),
        )
        assertNull(merged["Cookie"])
        assertNull(merged["x-download-token"])
        assertNull(merged["Authorization"])
        assertEquals("bytes=0-", merged["Range"])
        assertEquals("ua", merged["User-Agent"])
        assertTrue(mergeTerminalHeaders(emptyMap(), emptyMap()).isEmpty())
    }

    @Test
    fun `mergeTerminalHeaders - gated注入保留且覆盖上游同名凭据`() {
        val merged = mergeTerminalHeaders(
            upstream = mapOf(
                "Cookie" to "ms_session=leak",
                "Authorization" to "Bearer leak",
                "Range" to "bytes=0-",
            ),
            injected = mapOf(
                "Cookie" to "ms_session=good",
                "x-download-token" to "tok",
            ),
        )
        assertEquals("ms_session=good", merged["Cookie"])
        assertEquals("tok", merged["x-download-token"])
        // 上游未被本次注入的凭据头也不外带（gated 只认本次注入）。
        assertNull(merged["Authorization"])
        assertEquals("bytes=0-", merged["Range"])
    }
}
