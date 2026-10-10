package app.meowsync.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** §6.4 超时矩阵抽查（末段匹配，含 base-path 前缀情形） */
class TimeoutInterceptorTest {

    private fun t(path: String) = TimeoutOverrideInterceptor.timeoutForPath(path)

    @Test
    fun `网易代理长链路 - playlist_detail 与 playlist_track_all 120s`() {
        assertEquals(120_000, t("/playlist_detail"))
        assertEquals(120_000, t("/playlist_track_all"))
        assertEquals(120_000, t("/meowsync/playlist_detail"))     // 带 base-path 前缀
    }

    @Test
    fun `song_detail 60s，song_url 系 90s`() {
        assertEquals(60_000, t("/song_detail"))
        assertEquals(90_000, t("/song_url"))
        assertEquals(90_000, t("/song_url_v1"))
    }

    @Test
    fun `lyric external 80s`() {
        assertEquals(80_000, t("/lyric/external"))
        assertEquals(80_000, t("/meowsync/lyric/external"))
    }

    @Test
    fun `ai lyric-translate 240s - 服务端翻译 deadline ~150s`() {
        assertEquals(240_000, t("/ai/lyric-translate"))
        assertEquals(240_000, t("/meowsync/ai/lyric-translate"))
        assertNull(t("/ai/status"))                        // status 探针走默认 30s
    }

    @Test
    fun `import 与 refresh 600s`() {
        assertEquals(600_000, t("/playlists/import"))
        assertEquals(600_000, t("/playlists/12/refresh"))
        assertEquals(600_000, t("/meowsync/playlists/12/refresh"))
    }

    @Test
    fun `ping 10s 与 sync 60s`() {
        assertEquals(10_000, t("/ping"))
        assertEquals(60_000, t("/sync/pull"))
        assertEquals(60_000, t("/sync/push"))
    }

    @Test
    fun `默认路径返回 null 走客户端 30s`() {
        assertNull(t("/auth/status"))
        assertNull(t("/playlists"))
        assertNull(t("/playlists/3"))
        assertNull(t("/"))
        assertNull(t(""))
    }
}
