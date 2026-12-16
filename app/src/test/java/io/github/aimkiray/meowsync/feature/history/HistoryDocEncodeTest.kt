package io.github.aimkiray.meowsync.feature.history

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `doc:meowsync-play-*` 写侧编码测试——`slimTrack` 与 Web `song.js:274` 逐字段
 * 对齐 + `prependDedupCap` 合并口径（prepend/id 去重/20 封顶）+ PlaylistEntry 编码。
 */
class HistoryDocEncodeTest {

    private val json = JsonUtil.json

    private fun track(raw: String): Track = json.decodeFromString(raw)

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    @Test
    fun `slimTrack encode → tracks decode roundtrip（全字段曲）`() {
        val t = track(
            """{"id":"33894312","name":"Song",
               "ar":[{"name":"A","id":1},{"name":"B"}],
               "al":{"id":777,"name":"Alb","picUrl":"http://p/a.jpg","pic_str":"777","extra":"x"},
               "picUrl":"http://p/t.jpg","dt":123456,"duration":999,"fee":1,
               "privilege":{"fee":1,"chargeInfoList":[{"x":1}]},
               "neteaseId":555,"bilibili":{"bvid":"BV1xx","cid":9},
               "youtube":{"videoId":"abc"},"qq":{"mid":"m1","payPlay":true},
               "file":{"hasCover":true,"ext":"flac"},"custom":{"k":"v"}}""",
        )
        val slim = HistoryDocCodec.slimTrack(t, json)
        // privilege 只留 fee——嵌套套餐明细剔除
        assertEquals(setOf("fee"), (slim["privilege"] as JsonObject).keys)
        // 模型归一字段：数字 neteaseId 回写为字符串形
        assertEquals("555", slim.str("neteaseId"))
        // al 瘦身四键——extra 死字段剔除
        assertEquals(
            setOf("id", "name", "picUrl", "pic_str"),
            (slim["al"] as JsonObject).keys,
        )

        val back = HistoryDocCodec.tracks(JsonArray(listOf(slim)).toString(), json).single()
        assertEquals("33894312", back.id)
        assertEquals("Song", back.name)
        assertEquals("A, B", back.artistsText)
        assertEquals("Alb", back.albumOrNull?.name)
        assertEquals("http://p/a.jpg", back.albumOrNull?.picUrl)
        assertEquals("http://p/t.jpg", back.picUrl)
        assertEquals(123456L, back.dt)
        assertEquals(999L, back.duration)
        assertEquals(1, back.fee)
        assertEquals(1, back.privilege?.fee)
        assertEquals("BV1xx", back.bilibili?.bvid)
        assertEquals("abc", back.youtube?.videoId)
        assertEquals("m1", back.qq?.mid)
        assertEquals(true, back.qq?.payPlay)
        assertEquals("flac", back.file?.ext)
        assertEquals("v", ((back.custom as? kotlinx.serialization.json.JsonObject)?.get("k") as? JsonPrimitive)?.contentOrNull)
    }

    @Test
    fun `slimTrack：al 与 album 双形归一——主形缺 picUrl 回捞次形`() {
        // al 对象缺 picUrl、album 对象有 → 回捞 album 的（al 仍是主形 id/name）
        val t1 = track(
            """{"id":"1","al":{"id":1,"name":"A"},
               "album":{"id":2,"name":"B","picUrl":"http://p/b.jpg"}}""",
        )
        val al1 = HistoryDocCodec.slimTrack(t1, json)["al"] as JsonObject
        assertEquals("http://p/b.jpg", al1.str("picUrl"))
        assertEquals("A", al1.str("name"))
        assertEquals("1", al1.str("id"))
        assertNull(al1["pic_str"])

        // al 对象自带 picUrl → 不回落
        val t2 = track(
            """{"id":"1","al":{"name":"A","picUrl":"http://p/a.jpg"},
               "album":{"picUrl":"http://p/b.jpg"}}""",
        )
        assertEquals("http://p/a.jpg", (HistoryDocCodec.slimTrack(t2, json)["al"] as JsonObject).str("picUrl"))

        // al 字符串形（老数据）→ 原样透传不丢专辑名
        val t3 = track("""{"id":"1","al":"专辑名"}""")
        assertEquals("专辑名", (HistoryDocCodec.slimTrack(t3, json)["al"] as JsonPrimitive).content)

        // al 缺席 + album 对象 → 取 album 瘦身
        val t4 = track(
            """{"id":"1","album":{"id":9,"name":"C","picUrl":"http://p/c.jpg","pic_str":"s"}}""",
        )
        val al4 = HistoryDocCodec.slimTrack(t4, json)["al"] as JsonObject
        assertEquals("9", al4.str("id"))
        assertEquals("C", al4.str("name"))
        assertEquals("s", al4.str("pic_str"))

        // al 对象 + album 字符串形 → 取 al 瘦身，album 串弃（Web alSrc 取先同口径）
        val t5 = track("""{"id":"1","al":{"name":"A"},"album":"弃"}""")
        assertEquals("A", (HistoryDocCodec.slimTrack(t5, json)["al"] as JsonObject).str("name"))
    }

    @Test
    fun `slimTrack：裸字符串 ar 成员编码为 ｛name｝`() {
        val t = track("""{"id":"1","ar":["x","y"]}""")
        val slim = HistoryDocCodec.slimTrack(t, json)
        assertEquals("""[{"name":"x"},{"name":"y"}]""", slim["ar"].toString())
        // 回解码仍出艺人名
        assertEquals("x, y", HistoryDocCodec.tracks(JsonArray(listOf(slim)).toString(), json).single().artistsText)
    }

    @Test
    fun `slimTrack：file_ 曲 file 元信息与 duration 保留`() {
        val t = track(
            """{"id":"file_abcd1234","name":"本地上传","duration":183,
               "file":{"hasCover":true,"coverV":7,"hasVideo":false,"ext":"mp3"}}""",
        )
        val slim = HistoryDocCodec.slimTrack(t, json)
        assertEquals(183L, (slim["duration"] as JsonPrimitive).long)
        val file = slim["file"] as JsonObject
        assertTrue((file["hasCover"] as JsonPrimitive).boolean)
        assertEquals("mp3", file.str("ext"))
        val back = HistoryDocCodec.tracks(JsonArray(listOf(slim)).toString(), json).single()
        assertEquals(183L, back.duration)
        assertEquals("mp3", back.file?.ext)
    }

    @Test
    fun `slimTrack：缺省字段不写键`() {
        val slim = HistoryDocCodec.slimTrack(track("""{"id":"1"}"""), json)
        assertEquals(setOf("id", "name", "ar"), slim.keys)
        // ar 空表照写（Web arSrc=[] 同口径）
        assertEquals("[]", slim["ar"].toString())
    }

    @Test
    fun `prependDedupCap：prepend + id 去重（数字与字符串按 content 判等）+ 20 条封顶`() {
        val existing = (1..25).map { i -> buildJsonObject { put("id", i) } }
        val newEntry = buildJsonObject { put("id", "7") }   // 字符串 id，旧表有数字 7
        val merged = HistoryDocCodec.prependDedupCap(existing, newEntry)
        assertEquals(HistoryDocCodec.HISTORY_CAP, merged.size)
        assertEquals("7", (merged[0] as JsonObject).str("id"))   // 新条置顶
        assertEquals(1, merged.count { (it as JsonObject).str("id") == "7" })
        assertEquals("1", (merged[1] as JsonObject).str("id"))   // 余者保原序
        assertEquals("20", (merged[19] as JsonObject).str("id"))
    }

    @Test
    fun `playlistEntryJson → playlists decode roundtrip；stub 不写空键`() {
        val entry = HistoryDocCodec.playlistEntryJson(
            HistoryDocCodec.PlaylistEntry("local_pl_1", "收藏", "http://c/1.jpg", 9),
        )
        val back = HistoryDocCodec
            .playlists(JsonArray(listOf(entry)).toString(), json)
            .single()
        assertEquals(
            HistoryDocCodec.PlaylistEntry("local_pl_1", "收藏", "http://c/1.jpg", 9),
            back,
        )

        val stub = HistoryDocCodec.playlistEntryJson(
            HistoryDocCodec.PlaylistEntry("999", "n", null, null),
        )
        assertFalse(stub.containsKey("coverImgUrl"))
        assertFalse(stub.containsKey("trackCount"))
        assertEquals("999", HistoryDocCodec.playlists(stub.toString().let { "[$it]" }, json).single().id)
    }
}
