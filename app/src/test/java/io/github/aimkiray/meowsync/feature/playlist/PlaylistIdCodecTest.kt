package io.github.aimkiray.meowsync.feature.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** §13.1 `playlist/{id}` 三前缀编解码的纯函数测试。 */
class PlaylistIdCodecTest {

    @Test
    fun `encode decode round trip for all scopes`() {
        val cases = listOf(
            PlaylistIdCodec.Scope.LIB to "local_pl_abc_123",
            PlaylistIdCodec.Scope.LIB to "33894312",
            PlaylistIdCodec.Scope.SRV to "42",
            PlaylistIdCodec.Scope.NC to "9889831",
        )
        for ((scope, raw) in cases) {
            val encoded = PlaylistIdCodec.encode(scope, raw)
            val ref = PlaylistIdCodec.decode(encoded)
            assertEquals(scope, ref?.scope)
            assertEquals(raw, ref?.raw)
            assertEquals(encoded, ref?.encoded)
        }
    }

    @Test
    fun `decode splits on first prefix only - raw may contain underscores`() {
        val ref = PlaylistIdCodec.decode("lib_local_pl_yt_x_y")
        assertEquals(PlaylistIdCodec.Scope.LIB, ref?.scope)
        assertEquals("local_pl_yt_x_y", ref?.raw)
    }

    @Test
    fun `decode rejects unknown prefix and empty raw`() {
        assertNull(PlaylistIdCodec.decode("home"))
        assertNull(PlaylistIdCodec.decode("lib_"))
        assertNull(PlaylistIdCodec.decode("srv_  "))
        assertNull(PlaylistIdCodec.decode(""))
        assertNull(PlaylistIdCodec.decode("x_1"))
    }

    @Test
    fun `decode lib prefix wins over nc lookalike suffix`() {
        // "nc_" 后缀不应被误判——decode 只看首前缀
        val ref = PlaylistIdCodec.decode("lib_nc_5")
        assertEquals(PlaylistIdCodec.Scope.LIB, ref?.scope)
        assertEquals("nc_5", ref?.raw)
    }

    @Test
    fun `typed encoders produce prefixed ids`() {
        assertEquals("lib_abc", PlaylistIdCodec.encodeLib("abc"))
        assertEquals("srv_7", PlaylistIdCodec.encodeSrv(7L))
        assertEquals("nc_55", PlaylistIdCodec.encodeNc("55"))
    }

    @Test
    fun `import input parser accepts bare id`() {
        assertEquals("12345678", PlaylistIdCodec.parseNeteasePlaylistIdInput("12345678"))
        assertEquals("12345678", PlaylistIdCodec.parseNeteasePlaylistIdInput("  12345678  "))
    }

    @Test
    fun `import input parser extracts id from share link`() {
        assertEquals(
            "2069109146",
            PlaylistIdCodec.parseNeteasePlaylistIdInput(
                "https://music.163.com/playlist?id=2069109146&userid=1",
            ),
        )
        assertEquals(
            "12345",
            PlaylistIdCodec.parseNeteasePlaylistIdInput("歌单 abc12345"),
        )
    }

    @Test
    fun `import input parser prefers anchored id param over stray digit runs`() {
        // 锚定 ?id=/&id=/#id= 优先于裸数字段兜底（防 userid 等杂散数字抢跑）
        assertEquals(
            "777",
            PlaylistIdCodec.parseNeteasePlaylistIdInput(
                "https://music.163.com/playlist?id=777&userid=88888",
            ),
        )
        assertEquals("123", PlaylistIdCodec.parseNeteasePlaylistIdInput("playlist?id=123&x=1"))
        assertEquals(
            "555",
            PlaylistIdCodec.parseNeteasePlaylistIdInput("share#id=555"),
        )
    }

    @Test
    fun `import input parser rejects garbage and bare digits pass through verbatim`() {
        assertNull(PlaylistIdCodec.parseNeteasePlaylistIdInput(""))
        assertNull(PlaylistIdCodec.parseNeteasePlaylistIdInput("abc"))
        // 裸数字串（任意长度）= 合法网易云 id，原样透传
        assertEquals("123", PlaylistIdCodec.parseNeteasePlaylistIdInput("123"))
        // ≥4 位数字段启发只用于无锚定参数的非裸输入（链接/文本内嵌提取）
        assertNull(PlaylistIdCodec.parseNeteasePlaylistIdInput("playlist?id=&x=1"))
        assertEquals("9999", PlaylistIdCodec.parseNeteasePlaylistIdInput("9999"))
    }
}
