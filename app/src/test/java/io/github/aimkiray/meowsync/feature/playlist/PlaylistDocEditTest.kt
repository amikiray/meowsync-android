package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.BilibiliMeta
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.TrackPrivilege
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PlaylistDocEdit`（PlaylistDoc 写侧）——Web `appendSongToLibraryPlaylist`
 *（`usePlaylistLibrary.js:665-723`）移植三分支 + `slimTrack` 白名单钉。
 */
class PlaylistDocEditTest {

    private val json = JsonUtil.json
    private val now = 999_000L

    private fun doc(text: String): JsonObject = json.parseToJsonElement(text) as JsonObject

    private fun entry(id: String) = buildJsonObject {
        put("id", id)
        put("name", "曲$id")
    }

    private fun trackIds(el: JsonObject, key: String): List<String> =
        (el[key] as? JsonArray).orEmpty().map {
            ((it as JsonObject)["id"] as JsonPrimitive).content
        }

    @Test
    fun `ADDED 本地单：tracks 追加 + trackCount 与 updatedAt 打点 + 未知字段保真`() {
        val d = doc(
            """{"id":"local_pl_1","name":"本地单","tracks":[{"id":"a"}],
               "trackCount":1,"updatedAt":100,"customField":{"k":1}}""",
        )
        val r = PlaylistDocEdit.appendTrackToDoc(d, "local_pl_1", entry("t9"), now, json)
        assertEquals(PlaylistAppendResult.ADDED, r.result)
        assertEquals(listOf("a", "t9"), trackIds(r.doc, "tracks"))
        assertEquals(2, r.trackCount)
        assertEquals(2, (r.doc["trackCount"] as JsonPrimitive).intOrNull)
        assertEquals(now, (r.doc["updatedAt"] as JsonPrimitive).longOrNull)
        assertEquals(d["customField"], r.doc["customField"])   // 未知字段保真
        assertEquals("本地单", (r.doc["name"] as JsonPrimitive).content)
        assertFalse("addedTracks" in r.doc)                    // 本地单不产覆盖层键
    }

    @Test
    fun `ADDED 远端单：addedTracks 追加 + trackOverrides 摘 sid + 不产 tracks 键`() {
        val d = doc(
            """{"id":"123456","name":"远端单",
               "addedTracks":[{"id":"o"}],
               "trackOverrides":{"t9":{"name":"旧override"},"x":{"name":"留"}},
               "trackCount":5}""",
        )
        val r = PlaylistDocEdit.appendTrackToDoc(d, "123456", entry("t9"), now, json)
        assertEquals(PlaylistAppendResult.ADDED, r.result)
        assertEquals(listOf("o", "t9"), trackIds(r.doc, "addedTracks"))
        assertFalse("tracks" in r.doc)   // 远端单持久化剥 tracks——不写回
        val overrides = r.doc["trackOverrides"] as JsonObject
        assertFalse("t9" in overrides)                       // 同 id 历史 override 摘除
        assertTrue("x" in overrides)
        assertEquals(6, (r.doc["trackCount"] as JsonPrimitive).intOrNull)
    }

    @Test
    fun `RESTORED：removedTrackIds∩lastRemoteIds 命中——摘墓碑不进 addedTracks`() {
        val d = doc(
            """{"id":"9","removedTrackIds":["t1","t2"],"lastRemoteIds":["t1","t3"],
               "trackCount":4,"updatedAt":50}""",
        )
        val r = PlaylistDocEdit.appendTrackToDoc(d, "9", entry("t1"), now, json)
        assertEquals(PlaylistAppendResult.RESTORED, r.result)
        assertEquals(
            listOf("t2"),
            (r.doc["removedTrackIds"] as JsonArray).map { (it as JsonPrimitive).content },
        )
        assertFalse("addedTracks" in r.doc)   // 墓碑恢复曲归远端所有
        assertEquals(5, r.trackCount)
        assertEquals(now, (r.doc["updatedAt"] as JsonPrimitive).longOrNull)
    }

    @Test
    fun `墓碑无 lastRemoteIds 基线命中 → 落常规 ADDED（陈旧墓碑留存不动）`() {
        val d = doc("""{"id":"9","removedTrackIds":["t1"],"trackCount":1}""")
        val r = PlaylistDocEdit.appendTrackToDoc(d, "9", entry("t1"), now, json)
        assertEquals(PlaylistAppendResult.ADDED, r.result)
        assertEquals(listOf("t1"), trackIds(r.doc, "addedTracks"))
        // 陈旧墓碑原样留存（web 同口径——不进 restore 分支就不动它）
        assertEquals(
            listOf("t1"),
            (r.doc["removedTrackIds"] as JsonArray).map { (it as JsonPrimitive).content },
        )
    }

    @Test
    fun `EXISTS：tracks、addedTracks、lastRemoteIds 三源命中返回未变 doc`() {
        val base = """{"id":"9","name":"p","trackCount":3"""
        listOf(
            "$base,\"tracks\":[{\"id\":\"t1\"}]}",
            "$base,\"addedTracks\":[{\"id\":\"t1\"}]}",
            "$base,\"lastRemoteIds\":[\"t1\"]}",
        ).forEach { text ->
            val d = doc(text)
            val r = PlaylistDocEdit.appendTrackToDoc(d, "9", entry("t1"), now, json)
            assertEquals("doc=$text", PlaylistAppendResult.EXISTS, r.result)
            assertEquals(d, r.doc)   // 未变原文——调用方不落盘
            assertEquals(3, r.trackCount)
        }
    }

    @Test
    fun `trackCount 缺席时按 tracks 数组长度兜底再 +1`() {
        val d = doc("""{"id":"local_pl_1","tracks":[{"id":"a"},{"id":"b"}]}""")
        val r = PlaylistDocEdit.appendTrackToDoc(d, "local_pl_1", entry("t9"), now, json)
        assertEquals(PlaylistAppendResult.ADDED, r.result)
        assertEquals(3, r.trackCount)
        assertEquals(3, (r.doc["trackCount"] as JsonPrimitive).intOrNull)
    }

    @Test
    fun `id 键缺席时补 playlistId（web merge val id null→skip 防御）`() {
        val d = doc("""{"name":"无id单","tracks":[],"trackCount":0}""")
        val r = PlaylistDocEdit.appendTrackToDoc(d, "local_pl_2", entry("t1"), now, json)
        assertEquals(PlaylistAppendResult.ADDED, r.result)
        assertEquals("local_pl_2", (r.doc["id"] as JsonPrimitive).content)
    }

    @Test
    fun `INVALID：entry 无 id`() {
        val d = doc("""{"id":"9","tracks":[]}""")
        val bad = buildJsonObject { put("name", "无id曲") }
        val r = PlaylistDocEdit.appendTrackToDoc(d, "9", bad, now, json)
        assertEquals(PlaylistAppendResult.INVALID, r.result)
        assertEquals(d, r.doc)
    }

    @Test
    fun `slimTrackJson 白名单：privilege 只留 fee、al 瘦键、null 键缺省`() {
        val track = Track(
            id = "1",
            name = "歌",
            ar = listOf(Artist(name = "某人", id = "7")),
            al = buildJsonObject {
                put("id", "9")
                put("name", "专辑")
                put("picUrl", "http://p/c.jpg")
                put("pic_str", "ps")
                put("extra", "drop")          // 白名单外字段
            },
            picUrl = "http://top.jpg",
            dt = 1000L,
            duration = 2000L,
            fee = 1,
            privilege = TrackPrivilege(fee = 1),
            neteaseId = "55",
            bilibili = BilibiliMeta(bvid = "BV1xx", cid = 3L),
            custom = buildJsonObject { put("k", "v") },
        )
        val o = PlaylistDocEdit.slimTrackJson(track, json)
        assertEquals(
            setOf(
                "id", "name", "ar", "al", "picUrl", "dt", "duration",
                "fee", "privilege", "neteaseId", "bilibili", "custom",
            ),
            o.keys,
        )
        // null 字段不落键（web undefined 同义）
        assertFalse("album" in o)
        assertFalse("youtube" in o)
        assertFalse("qq" in o)
        assertFalse("file" in o)
        // privilege 只留 {fee}
        assertEquals(setOf("fee"), (o["privilege"] as JsonObject).keys)
        // al 瘦成 {id,name,picUrl,pic_str}
        assertEquals(
            setOf("id", "name", "picUrl", "pic_str"),
            (o["al"] as JsonObject).keys,
        )
        // ar 成员瘦成 {name}（id 等键摘除）
        assertEquals(
            buildJsonObject { put("name", "某人") },
            (o["ar"] as JsonArray).single(),
        )
        assertEquals("1", (o["id"] as JsonPrimitive).content)
    }

    @Test
    fun `slimTrackJson al 非对象形透传、album 形回捞 picUrl`() {
        // 字符串形 al（老数据/上游简化）原样透传不丢专辑名
        val strAl = PlaylistDocEdit.slimTrackJson(
            Track(id = "1", al = JsonPrimitive("专辑名")),
            json,
        )
        assertEquals("专辑名", (strAl["al"] as JsonPrimitive).content)
        // al 缺席 album 补位（双形取先同口径）
        val fromAlbum = PlaylistDocEdit.slimTrackJson(
            Track(
                id = "1",
                album = buildJsonObject {
                    put("name", "专辑B")
                    put("picUrl", "http://p/b.jpg")
                    put("drop", 1)
                },
            ),
            json,
        )
        assertEquals(setOf("name", "picUrl"), (fromAlbum["al"] as JsonObject).keys)
    }

    @Test
    fun `前缀谓词与 web predicates 同口径`() {
        assertTrue(isLocalPlaylistId("local_pl_1"))
        assertTrue(isLocalPlaylistId("saved_queue_2"))
        assertTrue(isLocalPlaylistId("single_song_3"))
        assertFalse(isLocalPlaylistId("123456"))
        assertFalse(isLocalPlaylistId(null))
        assertTrue(isEphemeralPlaylistId("single_song_3"))
        assertTrue(isEphemeralPlaylistId("saved_queue_2"))
        assertFalse(isEphemeralPlaylistId("local_pl_1"))
        assertFalse(isEphemeralPlaylistId("123456"))
        // 前缀须串首命中——含于中段不算
        assertFalse(isEphemeralPlaylistId("x_single_song_3"))
    }
}
