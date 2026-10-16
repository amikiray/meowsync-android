package io.github.aimkiray.meowsync.feature.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
