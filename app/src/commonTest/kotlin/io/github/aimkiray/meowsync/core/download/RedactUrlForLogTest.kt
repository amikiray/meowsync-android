package io.github.aimkiray.meowsync.core.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `redactUrlForLog` 脱敏口径钉死（G4 评审收口）：
 * - 命中 `/audio-proxy/` 的 vault URL 永不带 `/audio-proxy/` 之后的完整字节——
 *   32 字符 token 只留 `t/`+前 6 定位前缀 + `…`；
 * - 未命中按 `LOG_URL_TAIL` 截尾（防超长链接刷爆日志）。
 */
class RedactUrlForLogTest {

    @Test
    fun `audio-proxy URL 只留 t-与 token 前6加省略号`() {
        // host:port 需保真穿过脱敏——用 RFC 5737 TEST-NET-3 示例段
        //（203.0.113.0/24，文档保留不路由）替代真实 LAN IP，断言仍锁输出原文
        val token = "IchFvBiOfNrCG8aKfbTjQvvkcRpwv7CN"
        val out = redactUrlForLog("http://203.0.113.95:32105/audio-proxy/t/$token")
        assertEquals("http://203.0.113.95:32105/audio-proxy/t/IchFvB…", out)
        assertFalse(out.contains(token))
    }

    @Test
    fun `audio-proxy 短尾不越界仍带省略号`() {
        val out = redactUrlForLog("http://h/audio-proxy/t/ab")
        assertEquals("http://h/audio-proxy/t/ab…", out)
    }

    @Test
    fun `非 audio-proxy URL 按 LOG_URL_TAIL 截尾`() {
        val url = "http://h/" + "x".repeat(200)
        assertEquals(url.takeLast(LOG_URL_TAIL), redactUrlForLog(url))
    }

    @Test
    fun `短非代理 URL 原样`() {
        assertEquals("http://h/a.mp3", redactUrlForLog("http://h/a.mp3"))
    }

    @Test
    fun `audio-proxy 段后查询串不泄`() {
        val out = redactUrlForLog("https://h/audio-proxy/t/abcdefghijklmnop?x=1")
        assertTrue(out.startsWith("https://h/audio-proxy/t/abcdef"))
        assertFalse(out.contains("?x=1"))
    }
}
