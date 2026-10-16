package io.github.aimkiray.meowsync.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §6.3 isMediaPath 段边界抽查（对齐服务端 api-path.js `=== px || startsWith(px + '/')`） */
class AntiCacheInterceptorTest {

    private fun m(path: String) = AntiCacheInterceptor.isMediaPath(path)

    @Test
    fun `img-proxy 裸路径与带参子路径豁免`() {
        assertTrue(m("/img-proxy"))
        assertTrue(m("/img-proxy/abc123"))
        assertTrue(m("/img-proxy/https%3A%2F%2Fi.ytimg.com%2Fmaxres.jpg"))
    }

    @Test
    fun `img-proxy base-path 前缀形豁免`() {
        assertTrue(m("/meowsync/img-proxy"))
        assertTrue(m("/meowsync/img-proxy/abc123"))
        assertTrue(m("/api/img-proxy/abc123"))
    }

    @Test
    fun `img-proxy 兄弟前缀与段内嵌不豁免`() {
        assertFalse(m("/img-proxyx"))
        assertFalse(m("/img-proxy-stats"))
        assertFalse(m("/api/img-proxyx/cover"))
        assertFalse(m("/img-proxyS/abc"))                    // 大小写敏感
    }

    @Test
    fun `其余媒体路径不受影响`() {
        assertTrue(m("/audio-proxy/vault/1"))
        assertTrue(m("/downloads/songs/f1.mp3"))
        assertTrue(m("/bilibili/stream"))
        assertTrue(m("/meowsync/qq/stream"))
        assertFalse(m("/playlist_detail"))
        assertFalse(m("/api/song_url"))
    }
}
