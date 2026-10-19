@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.network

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
 * `sameOrigin` + `withoutSessionCredentials`（iosMain 共享件，
 * `ServerCredentialHeaders.kt`）重定向凭据闸矩阵——两处消费方同钉：
 * 下载传输 `willPerformHTTPRedirection` 逐跳闸、Ktor Darwin
 * `configureRequest` 出站闸（M1/should-fix 判据=scheme+host+port 三元组，
 * 原仅 host——https→http 降级与同 host 异 port 同属凭据不可携域）。
 *
 * - 同源（scheme+host+生效 port 全等）→ 放行携带；
 * - 异 host / 异 scheme（含 https→http 降级）/ 异 port / 成员缺失 → 剥
 *   `SESSION_CREDENTIAL_HEADERS` 全表（Cookie/x-download-token/
 *   Authorization），Range/User-Agent 等非凭据头原样保留；
 * - 隐式默认 port ≡ 显式（`http://h` ≡ `http://h:80`、`https://h` ≡
 *   `https://h:443`），`https://h` vs `http://h:443` 仍属异 scheme=跨源。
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
}
