package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §5.1 Track 归一字段 + §4.7 VIP 谓词 + §5.4 slimTrack */
class TrackTest {
    private val json = JsonUtil.json

    @Test
    fun `al 对象形 decode 为 Album`() {
        val t = json.decodeFromString(
            Track.serializer(),
            """{"id":"1","al":{"id":9,"name":"AlbumA","picUrl":"http://p/a.jpg"}}""",
        )
        assertEquals("AlbumA", t.albumOrNull?.name)
        assertEquals("AlbumA", t.albumName)
        assertEquals("9", t.albumOrNull?.id)
    }

    @Test
    fun `al 字符串形归 albumName，album 字段兜底`() {
        val t = json.decodeFromString(Track.serializer(), """{"id":"1","al":"老专辑"}""")
        assertNull(t.albumOrNull)
        assertEquals("老专辑", t.albumName)

        val t2 = json.decodeFromString(Track.serializer(), """{"id":"1","album":{"name":"B"}}""")
        assertEquals("B", t2.albumName)
        assertEquals("B", t2.albumOrNull?.name)
    }

    @Test
    fun `neteaseId - 数字与字符串 wire 形态均解为 String`() {
        val num = json.decodeFromString(
            Track.serializer(),
            """{"id":"x","neteaseId":390558}""",
        )
        assertEquals("390558", num.neteaseId)
        val str = json.decodeFromString(
            Track.serializer(),
            """{"id":"x","neteaseId":"390558"}""",
        )
        assertEquals("390558", str.neteaseId)
        val absent = json.decodeFromString(Track.serializer(), """{"id":"x"}""")
        assertNull(absent.neteaseId)
    }

    @Test
    fun `Album pic_str - 数字形兼容（外源曲 pic_str 是数字）`() {
        val t = json.decodeFromString(
            Track.serializer(),
            """{"id":"x","al":{"pic_str":390558}}""",
        )
        assertEquals("390558", t.albumOrNull?.pic_str)
        val str = json.decodeFromString(Album.serializer(), """{"pic_str":"390558"}""")
        assertEquals("390558", str.pic_str)
    }

    @Test
    fun `durationMs - dt 优先，duration 秒数转 ms`() {
        assertEquals(240_000L, Track(id = "1", dt = 240_000, duration = 5).durationMs)
        assertEquals(240_000L, Track(id = "1", duration = 240).durationMs)      // <100000 视为秒
        assertEquals(240_000L, Track(id = "1", duration = 240_000).durationMs)  // >=100000 已是 ms
        assertEquals(0L, Track(id = "1").durationMs)
    }

    @Test
    fun `artistsText 空表兜底未知艺术家`() {
        assertEquals("未知艺术家", Track(id = "1").artistsText)
    }

    @Test
    fun `isVip 全分支`() {
        assertTrue(Track(id = "1", fee = 1).isVip)
        assertTrue(Track(id = "1", privilege = TrackPrivilege(fee = 1)).isVip)
        assertTrue(Track(id = "1", qq = QqMeta(payPlay = true)).isVip)
        assertTrue(Track(id = "1", qq = QqMeta(vipOnly = true)).isVip)
        assertFalse(Track(id = "1", fee = 0).isVip)
        assertFalse(Track(id = "1").isVip)
    }

    @Test
    fun `isUnplayable - qq 凭据登录豁免`() {
        val qqVip = Track(id = "qq_m1", qq = QqMeta(mid = "m1", vipOnly = true))
        assertTrue(qqVip.isUnplayable(qqLoggedIn = false))
        assertFalse(qqVip.isUnplayable(qqLoggedIn = true))
        val neteaseVip = Track(id = "1", fee = 1)
        assertTrue(neteaseVip.isUnplayable(qqLoggedIn = true))   // 非 qq 曲不豁免
    }

    @Test
    fun `slimTrack - 白名单字段外丢弃且内容保真`() {
        val raw = """{"id":"bv_BV1_p2","name":"n","ar":[{"name":"a"}],"unknown":"x","bilibili":{"bvid":"BV1","page":2}}"""
        val slim = TrackMapper.slimTrack(json, json.parseToJsonElement(raw))
        assertEquals("bv_BV1_p2", slim.id)
        assertEquals("BV1", slim.bilibili?.bvid)
        assertEquals(2, slim.bilibili?.page)
        // 回写 snapshot：白名单外字段不出现
        val out = json.encodeToString(Track.serializer(), slim)
        assertFalse(out.contains("unknown"))
    }

    @Test
    fun `custom 字段透传`() {
        val custom = buildJsonObject { put("k", "v") }
        val t = Track(id = "1", custom = custom)
        assertEquals(custom, t.custom)
    }
}
