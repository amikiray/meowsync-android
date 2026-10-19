package io.github.aimkiray.meowsync.feature.onboarding

import io.github.aimkiray.meowsync.core.data.serverSwitchKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §13.1 server URL 归一化（OnboardingViewModel 内纯函数） */
class OnboardingUrlNormalizationTest {

    @Test
    fun `blank input yields no url and no error`() {
        val n = normalizeServerUrl("   ")
        assertNull(n.url)
        assertNull(n.error)
        assertFalse(n.cleartext)
    }

    @Test
    fun `bare host gets http scheme prepended`() {
        val n = normalizeServerUrl("192.168.1.5:3101")
        assertEquals("http://192.168.1.5:3101/", n.url)
        assertTrue(n.cleartext)
        assertNull(n.error)
    }

    @Test
    fun `https input stays https`() {
        val n = normalizeServerUrl("https://nas.lan:8443")
        assertEquals("https://nas.lan:8443/", n.url)
        assertFalse(n.cleartext)
    }

    @Test
    fun `base path prefix is preserved`() {
        val n = normalizeServerUrl("http://nas.lan:3101/meowsync")
        // HttpUrl.toString() 不补尾斜杠；BaseUrlInterceptor 拼接时 removeSuffix("/") 兼容
        assertEquals("http://nas.lan:3101/meowsync", n.url)
    }

    @Test
    fun `whitespace is trimmed`() {
        val n = normalizeServerUrl("  http://a.lan:3101  ")
        assertEquals("http://a.lan:3101/", n.url)
    }

    @Test
    fun `non http scheme is rejected`() {
        val n = normalizeServerUrl("ftp://192.168.1.5")
        assertNull(n.url)
        assertNotNull(n.error)
    }

    @Test
    fun `garbage input is rejected`() {
        val n = normalizeServerUrl("http://")
        assertNull(n.url)
        assertNotNull(n.error)
    }

    @Test
    fun `uppercase scheme is normalized to http cleartext`() {
        val n = normalizeServerUrl("HTTP://NAS.LAN:3101")
        assertEquals("http://nas.lan:3101/", n.url)
        assertTrue(n.cleartext)
    }

    // ── S1 换服判等键（与请求 URL 同口径） ─────────────────────

    @Test
    fun `switch key folds scheme host default port and trailing slash`() {
        // 需求 2：三种写法不得判为换服（http://h:8080 / http://h:8080/ / HTTP://H:8080）
        assertEquals(serverSwitchKey("http://h:8080"), serverSwitchKey("http://h:8080/"))
        assertEquals(serverSwitchKey("http://h:8080/"), serverSwitchKey("HTTP://H:8080"))
        // 默认端口折叠：http:80 / https:443 显式与省略等价
        assertEquals(serverSwitchKey("http://h"), serverSwitchKey("http://h:80/"))
        assertEquals(serverSwitchKey("https://h/"), serverSwitchKey("https://h:443"))
    }

    @Test
    fun `switch key keeps base path prefix semantics`() {
        // 请求拼接 removeSuffix("/")：单尾斜杠等价
        assertEquals(serverSwitchKey("http://h/meowsync/"), serverSwitchKey("http://h/meowsync"))
        // path 前缀保留：不同 path / path 大小写 = 不同服务端
        assertNotEquals(serverSwitchKey("http://h/meowsync"), serverSwitchKey("http://h"))
        assertNotEquals(serverSwitchKey("http://h/MeowSync"), serverSwitchKey("http://h/meowsync"))
        assertNotEquals(serverSwitchKey("http://h:8080"), serverSwitchKey("http://h:8081"))
    }

    @Test
    fun `switch key rejects unusable urls`() {
        assertNull(serverSwitchKey(null))
        assertNull(serverSwitchKey("   "))
        assertNull(serverSwitchKey("not a url"))
        assertNull(serverSwitchKey("ftp://h:21/"))
    }
}
