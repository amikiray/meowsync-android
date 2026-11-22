@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.di.iosNetworkModule
import io.ktor.http.Url
import okio.FileSystem
import okio.Path.Companion.toPath
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `serverCredentialHeaders`（iosMain 共享件——`IosQueuePlayer` `AVURLAsset` 头
 * 注入与 `IosUrlSessionDownloadTransport` NSURLSession 请求共用）门控矩阵测试。
 * S5 烟测逮过「`/img-proxy` 尾段缺席门表→封面侧车裸访 401」的漏路径缺陷，
 * 本件把门表逐条钉死（判定口径与实现 KDoc 同源）：
 *
 * - `/img-proxy` **尾段**命中（host 匹配即注，含服务端前缀路径 `…/api/img-proxy`）；
 *   `/foo-img-proxy`/`/img-proxyx`/`/img-proxy/stats` 均不命中——按 `endsWith` 判
 *   且无下级子段（`RequestPolicies.isMediaPath` 的 `contains("/img-proxy/")`
 *   口径不适用本函数，如实对齐实现）；
 * - host 闸先行：外部图床同形路径恒 `emptyMap()`（host 比较 ignoreCase）；
 * - `/downloads/`、`*​/stream`、`needsToken` GET（qq/bilibili stream）既有门
 *   不回归；非受护段/非 http(s)/base 缺失 → 空表；
 * - **`/audio-proxy/` 不注入**（M2：vault 终链 `/audio-proxy/t/<token>` 是
 *   路径鉴权公开读——注入头在 AVURLAsset/NSURLSession 上按资产携带、跨源
 *   302 跟跳原样外泄；同 host vault 亦空表）；
 * - 凭据粒度：cookie/token 各自独立缺省（可得什么注什么，gated 也允许空表）。
 *
 * 本函数只服务 GET 终链注入（两条裸传输皆 GET）——method 非入参，
 * `needsToken` 恒以 "GET" 判，非 GET 段不在契约面。
 */
class ServerCredentialHeadersTest {

    /** 内存 CookieStore——SessionCookies 持久层 fake（生产件为平台存储包装） */
    private class MemCookieStore(var data: String? = null) : CookieStore {
        override fun load(): String? = data
        override fun save(serialized: String?) { data = serialized }
    }

    private class Harness(
        val cookies: SessionCookies,
        var token: String? = "dl-token-1",
        var base: String? = "http://srv.local/",
    ) {
        private val provider = object : ServerUrlProvider {
            override fun currentHttpUrlString(): String? = base
        }

        fun headers(uri: String): Map<String, String> =
            serverCredentialHeaders(provider, cookies, { token }, uri)
    }

    private fun newHarness(withSession: Boolean = true): Harness {
        val h = Harness(cookies = SessionCookies(MemCookieStore(), nowMs = { 1_000L }))
        if (withSession) {
            h.cookies.saveResponseCookies(
                checkNotNull(Url(h.base!!).httpOrigin()),
                listOf(SessionCookie("ms_session", "sess-1", expiresAtMs = Long.MAX_VALUE)),
            )
        }
        return h
    }

    private val fullHeaders = mapOf(
        "Cookie" to "ms_session=sess-1",
        "x-download-token" to "dl-token-1",
    )

    @Test
    fun `production iOS binding gates persisted credentials before Compose recovery`() {
        val uri = "https://srv.local/qq/stream"
        val origin = checkNotNull(Url(uri).httpOrigin())
        val suite = "cold-cookie-${NSUUID().UUIDString}"
        val defaults = checkNotNull(NSUserDefaults(suiteName = suite))
        val file = NSTemporaryDirectory().toPath() / "$suite.json"
        val kv = KeyValueStore(defaults, file)
        kv.setString("server_url", "https://srv.local/")
        kv.verifyServerCredentials()
        val store = KeyValueCookieStore(kv)
        SessionCookies(store) { 0L }.saveResponseCookies(
            origin, listOf(SessionCookie("ms_session", "sess-1", Long.MAX_VALUE, secure = true)),
        )
        val persisted = checkNotNull(store.load())
        val app = koinApplication { modules(iosNetworkModule, module { single { kv } }) }
        try {
            val jar = app.koin.get<SessionCookieJar>()
            val sessions = app.koin.get<SessionCookies>()
            val h = Harness(sessions, base = "https://srv.local/")
            assertTrue(h.headers(uri).isEmpty())
            sessions.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "early", Long.MAX_VALUE)))
            assertEquals(persisted, store.load())

            jar.finishServerSwitch()
            assertEquals(fullHeaders, h.headers(uri))
        } finally {
            app.close()
            FileSystem.SYSTEM.delete(file)
        }
    }

    // ── img-proxy 尾段门（S5 逮缺回归钉）──

    @Test
    fun `img-proxy - 尾段命中注全量凭据`() {
        val h = newHarness()
        assertEquals(
            fullHeaders,
            h.headers("http://srv.local/img-proxy?url=https%3A%2F%2Fimg.cdn%2Fx.jpg"),
        )
        // 服务端前缀路径同判（endsWith 口径，encodedPath 含 base-path 前缀）
        assertEquals(fullHeaders, h.headers("http://srv.local/api/img-proxy"))
    }

    @Test
    fun `img-proxy - 前缀粘连与后缀延伸与子路径均不命中`() {
        val h = newHarness()
        assertEquals(emptyMap(), h.headers("http://srv.local/foo-img-proxy"))
        assertEquals(emptyMap(), h.headers("http://srv.local/img-proxyx"))
        assertEquals(emptyMap(), h.headers("http://srv.local/img-proxy/stats"))
    }

    // ── host 闸 ──

    // ── M2：/audio-proxy/ vault 终链不注入（路径鉴权公开读——注入头随
    // AVURLAsset/NSURLSession 302 跟跳原样外泄，vault 免注即从源消面）──

    @Test
    fun `M2 - audio-proxy vault 同 host 也不注入`() {
        val h = newHarness()
        assertEquals(
            emptyMap(),
            h.headers("http://srv.local/audio-proxy/t/0123456789abcdef0123456789abcdef"),
        )
        // 带前缀/带查询形态同判——命中即空表
        assertEquals(emptyMap(), h.headers("http://srv.local/api/audio-proxy/t/x?r=1"))
    }

    @Test
    fun `host 不匹配 - 外部图床同形路径不注入`() {
        val h = newHarness()
        assertEquals(emptyMap(), h.headers("https://img.cdn.example/img-proxy"))
        assertEquals(emptyMap(), h.headers("https://evil.example/audio-proxy/t/x"))
        // host 比较 ignoreCase——同 host 大小写异写仍命中（至少 token 注入；
        // cookie 分桶键是否归一交给 ktor Url.host 实现，不额外钉死）
        assertTrue(h.headers("http://SRV.LOCAL/img-proxy").isNotEmpty())
    }

    @Test
    fun `有效端口等价但异端口异协议不注入`() {
        val h = newHarness()
        assertEquals(fullHeaders, h.headers("http://srv.local:80/img-proxy"))
        assertEquals(emptyMap(), h.headers("http://srv.local:8080/img-proxy"))
        assertEquals(emptyMap(), h.headers("https://srv.local:80/img-proxy"))
    }

    // ── 既有门不回归 ──

    @Test
    fun `既有门 - downloads-stream-needsToken 全量注入`() {
        val h = newHarness()
        assertEquals(fullHeaders, h.headers("http://srv.local/downloads/songs/file_ab/file"))
        assertEquals(fullHeaders, h.headers("http://srv.local/youtube/stream?v=x"))
        // needsToken("GET") 段：qq/bilibili stream（endsWith("/stream") 并集内同判）
        assertEquals(fullHeaders, h.headers("http://srv.local/qq/stream?mid=1"))
        assertEquals(fullHeaders, h.headers("http://srv.local/bilibili/stream?bvid=BV1"))
    }

    // ── 未命中门 / 非 http(s) / base 缺失 ──

    @Test
    fun `未命中门与非http及base缺失 - 空表`() {
        val h = newHarness()
        assertEquals(emptyMap(), h.headers("http://srv.local/api/playlists"))
        assertEquals(emptyMap(), h.headers("http://srv.local/"))
        assertEquals(emptyMap(), h.headers("file:///downloads/songs/file_ab/file"))
        assertEquals(emptyMap(), h.headers("meowsync://resolve/1"))
        h.base = null
        assertEquals(emptyMap(), h.headers("http://srv.local/img-proxy"))
    }

    // ── 凭据粒度（gated 下按可得件注入）──

    @Test
    fun `凭据缺失 - 各自独立缺省与空白 token 不注`() {
        val noCookie = newHarness(withSession = false)
        assertEquals(
            mapOf("x-download-token" to "dl-token-1"),
            noCookie.headers("http://srv.local/img-proxy"),
        )
        noCookie.token = null
        assertEquals(emptyMap(), noCookie.headers("http://srv.local/img-proxy"))
        noCookie.token = "   "
        assertEquals(emptyMap(), noCookie.headers("http://srv.local/img-proxy"))

        val noToken = newHarness()
        noToken.token = null
        assertEquals(
            mapOf("Cookie" to "ms_session=sess-1"),
            noToken.headers("http://srv.local/img-proxy"),
        )
    }
}
