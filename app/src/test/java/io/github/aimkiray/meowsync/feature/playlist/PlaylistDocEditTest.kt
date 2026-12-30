package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.BilibiliMeta
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.TrackPrivilege
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun `墓碑无 lastRemoteIds 基线命中 → 落常规 ADDED 并同步摘除墓碑防隐身`() {
        val d = doc("""{"id":"9","removedTrackIds":["t1","t2"],"trackCount":1}""")
        val r = PlaylistDocEdit.appendTrackToDoc(d, "9", entry("t1"), now, json)
        assertEquals(PlaylistAppendResult.ADDED, r.result)
        assertEquals(listOf("t1"), trackIds(r.doc, "addedTracks"))
        // 绝不允许同 id 共存于 addedTracks 与 removedTrackIds（否则 parse 合并时隐身）
        assertEquals(
            listOf("t2"),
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

    @Test
    fun `可编辑与空白本地单谓词与 Web 对齐`() {
        assertTrue(isBlankLocalPlaylistId("local_pl_1700000000000"))
        assertFalse(isBlankLocalPlaylistId("local_pl_qq_123"))
        assertFalse(isBlankLocalPlaylistId("123456"))

        assertTrue(isEditablePlaylistId("local_pl_1700000000000"))
        assertTrue(isEditablePlaylistId("local_pl_qq_abc-1"))
        assertTrue(isEditablePlaylistId("local_pl_bili_BV1xx"))
        assertTrue(isEditablePlaylistId("local_pl_yt_PL123"))
        assertTrue(isEditablePlaylistId("local_pl_mix_ab12"))
        assertTrue(isEditablePlaylistId("123456"))

        assertFalse(isEditablePlaylistId("single_song_1"))
        assertFalse(isEditablePlaylistId("saved_queue_1"))
        assertFalse(isEditablePlaylistId("local_uploads"))
        assertFalse(isEditablePlaylistId("0000"))
        assertFalse(isEditablePlaylistId(null))
    }

    @Test
    fun `歌单名按码点截断 40 不切裂 emoji 并支持重名自动编号`() {
        val emoji45 = "🎵".repeat(45)
        val normalized = normalizePlaylistName("  $emoji45  ")!!
        assertEquals("🎵".repeat(40), normalized)
        assertNull(normalizePlaylistName("   "))

        val first = resolveUniquePlaylistName("我的歌单", listOf("别的歌单"))!!
        assertEquals("我的歌单", first.name)
        assertFalse(first.autoNumbered)

        val second = resolveUniquePlaylistName("我的歌单", listOf("我的歌单", "我的歌单(2)"))!!
        assertEquals("我的歌单(3)", second.name)
        assertTrue(second.autoNumbered)

        val max40 = "a".repeat(40)
        val clamped = resolveUniquePlaylistName(max40, listOf(max40))!!
        assertEquals("a".repeat(37) + "(2)", clamped.name)
        assertTrue(clamped.autoNumbered)
    }

    @Test
    fun `acceptCoverUrl 仅放行白名单图床与本服封面工件`() {
        assertEquals(
            "https://p1.music.126.net/abc/cover.jpg",
            acceptCoverUrl("HTTPS://P1.MUSIC.126.NET/abc/cover.jpg"),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            acceptCoverUrl("https://i.ytimg.com/vi/abc/hqdefault.jpg"),
        )
        assertEquals(
            "/downloads/songs/file_abcdef1234/file?kind=cover&playlistId=local_uploads",
            acceptCoverUrl("/downloads/songs/file_abcdef1234/file?kind=cover&playlistId=local_uploads"),
        )
        assertNull(acceptCoverUrl("https://evil.example.com/a.jpg"))
        assertNull(acceptCoverUrl("https://p1.music.126.net:8443/a.jpg"))
        assertNull(acceptCoverUrl("https://user:pass@p1.music.126.net/a.jpg"))
        assertNull(acceptCoverUrl("//p1.music.126.net/a.jpg"))
        assertNull(acceptCoverUrl("https://p1.music.126.net/a b.jpg"))
        assertNull(acceptCoverUrl("/downloads/songs/file_abcdef1234/file?kind=audio&playlistId=local_uploads"))
        assertNull(acceptCoverUrl("https://p1.music.126.net/" + "a".repeat(500)))
    }

    @Test
    fun `parseDurationMsInput 解析分秒、时分秒与纯秒并拒非法值`() {
        assertEquals(0L, parseDurationMsInput(""))
        assertEquals(185_000L, parseDurationMsInput("185"))
        assertEquals(225_000L, parseDurationMsInput("3:45"))
        assertEquals(3_723_000L, parseDurationMsInput("1:02:03"))
        assertNull(parseDurationMsInput("3:60"))
        assertNull(parseDurationMsInput("-5"))
        assertNull(parseDurationMsInput("abc"))
        assertNull(parseDurationMsInput("1:2:3:4"))
    }

    @Test
    fun `groupTracksByArtist 拉丁优先且组内稳定无名沉尾`() {
        val tracks = listOf(
            Track(id = "1", name = "A", ar = listOf(Artist(name = "周杰伦"))),
            Track(id = "2", name = "B", ar = emptyList()),
            Track(id = "3", name = "C", ar = listOf(Artist(name = "YOASOBI"))),
            Track(id = "4", name = "D", ar = listOf(Artist(name = "周杰伦"))),
            Track(id = "5", name = "E", ar = listOf(Artist(name = "Aimer"))),
        )
        val grouped = groupTracksByArtist(tracks)
        assertEquals(listOf("5", "3", "1", "4", "2"), grouped.map { it.id })
    }

    @Test
    fun `updatePlaylistDoc 空白单改名、自定义封面与清除回归首曲封面`() {
        val d = doc(
            """{"id":"local_pl_1","name":"旧名","coverImgUrl":"","tracks":[
                {"id":"t1","picUrl":"https://p1.music.126.net/first.jpg"}
            ],"trackCount":1,"isLocal":true,"updatedAt":10}""",
        )
        val customUrl = "https://p2.music.126.net/custom.jpg"
        val r1 = PlaylistDocEdit.updatePlaylistDoc(
            doc = d,
            playlistId = "local_pl_1",
            input = PlaylistEditInput("新名", PlaylistCoverMode.URL, customUrl),
            otherPlaylistNames = listOf("别的歌单"),
            now = now,
        )
        assertTrue(r1.ok && r1.changed)
        assertEquals("新名", r1.name)
        assertEquals(customUrl, r1.displayCoverImgUrl)
        assertEquals(true, (r1.doc["coverCustom"] as JsonPrimitive).booleanOrNull)

        val r2 = PlaylistDocEdit.updatePlaylistDoc(
            doc = r1.doc,
            playlistId = "local_pl_1",
            input = PlaylistEditInput("新名", PlaylistCoverMode.CLEAR),
            otherPlaylistNames = emptyList(),
            now = now + 1,
        )
        assertTrue(r2.ok && r2.changed)
        assertFalse("coverCustom" in r2.doc)
        assertEquals("", (r2.doc["coverImgUrl"] as JsonPrimitive).contentOrNull)
        assertEquals("https://p1.music.126.net/first.jpg", r2.displayCoverImgUrl)
    }

    @Test
    fun `updatePlaylistDoc 远端单记录 originName 与 originCoverImgUrl 并支持恢复`() {
        val d = doc(
            """{"id":"12345","name":"远端原名","coverImgUrl":"https://p1.music.126.net/orig.jpg","trackCount":5}""",
        )
        val r1 = PlaylistDocEdit.updatePlaylistDoc(
            doc = d,
            playlistId = "12345",
            input = PlaylistEditInput("我改的名字", PlaylistCoverMode.URL, "https://p2.music.126.net/new.jpg"),
            otherPlaylistNames = emptyList(),
            now = now,
        )
        assertTrue(r1.ok && r1.changed)
        assertEquals(true, (r1.doc["nameCustom"] as JsonPrimitive).booleanOrNull)
        assertEquals("远端原名", (r1.doc["originName"] as JsonPrimitive).contentOrNull)
        assertEquals(true, (r1.doc["coverCustom"] as JsonPrimitive).booleanOrNull)
        assertEquals("https://p1.music.126.net/orig.jpg", (r1.doc["originCoverImgUrl"] as JsonPrimitive).contentOrNull)

        // 改回原名 + 恢复默认封面 → 清除 custom/origin 标记
        val r2 = PlaylistDocEdit.updatePlaylistDoc(
            doc = r1.doc,
            playlistId = "12345",
            input = PlaylistEditInput("远端原名", PlaylistCoverMode.CLEAR),
            otherPlaylistNames = emptyList(),
            now = now + 1,
        )
        assertTrue(r2.ok && r2.changed)
        assertFalse("nameCustom" in r2.doc)
        assertFalse("originName" in r2.doc)
        assertFalse("coverCustom" in r2.doc)
        assertFalse("originCoverImgUrl" in r2.doc)
        assertEquals("https://p1.music.126.net/orig.jpg", r2.displayCoverImgUrl)

        // 错误分支：重名 / 不可编辑 / 坏封面
        val dup = PlaylistDocEdit.updatePlaylistDoc(
            doc = d,
            playlistId = "12345",
            input = PlaylistEditInput("冲突名"),
            otherPlaylistNames = listOf("冲突名"),
            now = now,
        )
        assertFalse(dup.ok)
        assertEquals(PlaylistUpdateError.DUPLICATE_NAME, dup.error)

        val badCover = PlaylistDocEdit.updatePlaylistDoc(
            doc = d,
            playlistId = "12345",
            input = PlaylistEditInput("远端原名", PlaylistCoverMode.URL, "https://evil.example/x.jpg"),
            otherPlaylistNames = emptyList(),
            now = now,
        )
        assertFalse(badCover.ok)
        assertEquals(PlaylistUpdateError.BAD_COVER, badCover.error)

        val notEditable = PlaylistDocEdit.updatePlaylistDoc(
            doc = d,
            playlistId = "saved_queue_1",
            input = PlaylistEditInput("改名"),
            otherPlaylistNames = emptyList(),
            now = now,
        )
        assertFalse(notEditable.ok)
        assertEquals(PlaylistUpdateError.NOT_EDITABLE, notEditable.error)
    }

    @Test
    fun `removeTrackFromDoc 本地单删 tracks 并更新自动封面，远端单删 addedTracks 或落 removedTrackIds`() {
        val local = doc(
            """{"id":"local_pl_1","name":"本地","coverImgUrl":"","tracks":[
                {"id":"t1","picUrl":"https://p1.music.126.net/1.jpg"},
                {"id":"t2","picUrl":"https://p1.music.126.net/2.jpg"}
            ],"trackCount":2,"isLocal":true}""",
        )
        val rl = PlaylistDocEdit.removeTrackFromDoc(local, "local_pl_1", "t1", 2, now)
        assertTrue(rl.removed)
        assertEquals(listOf("t2"), trackIds(rl.doc, "tracks"))
        assertEquals(1, rl.trackCount)
        assertEquals("https://p1.music.126.net/2.jpg", rl.displayCoverImgUrl)

        val remote = doc(
            """{"id":"99","name":"远端","addedTracks":[{"id":"a1"}],"lastRemoteIds":["r1","r2"],
                "trackOrder":["a1","r1","r2"],"trackCount":3}""",
        )
        val rr1 = PlaylistDocEdit.removeTrackFromDoc(remote, "99", "a1", 3, now)
        assertTrue(rr1.removed)
        assertTrue((rr1.doc["addedTracks"] as JsonArray).isEmpty())
        assertEquals(2, rr1.trackCount)
        assertFalse("removedTrackIds" in rr1.doc)

        val rr2 = PlaylistDocEdit.removeTrackFromDoc(rr1.doc, "99", "r1", 2, now + 1)
        assertTrue(rr2.removed)
        assertEquals(
            listOf("r1"),
            (rr2.doc["removedTrackIds"] as JsonArray).map { (it as JsonPrimitive).content },
        )
        assertEquals(1, rr2.trackCount)
    }

    @Test
    fun `editTrackInDoc 覆盖本地 tracks、远端 addedTracks 与远端原曲 trackOverrides 三分支`() {
        val local = doc(
            """{"id":"local_pl_1","tracks":[{"id":"t1","name":"原名","ar":[{"name":"A"}],"al":{"name":"专"},"dt":1000}]}""",
        )
        val noop = PlaylistDocEdit.editTrackInDoc(
            local,
            "local_pl_1",
            "t1",
            TrackMetaPatch("原名", "A", "专", 1000L),
            now = now,
        )
        assertTrue(noop.hit && !noop.changed)

        val editedLocal = PlaylistDocEdit.editTrackInDoc(
            local,
            "local_pl_1",
            "t1",
            TrackMetaPatch("新歌名", "歌手B", "新专", 180_000L),
            now = now,
        )
        assertTrue(editedLocal.hit && editedLocal.changed)
        val tObj = (editedLocal.doc["tracks"] as JsonArray).single() as JsonObject
        assertEquals("新歌名", (tObj["name"] as JsonPrimitive).content)
        assertEquals(true, (tObj["custom"] as JsonPrimitive).booleanOrNull)
        // 回归钉测：custom=true 经 PlaylistDoc.parse 回读不得丢曲（Web 编辑曲同形）
        val reparsed = PlaylistDoc.parse(editedLocal.doc, json)
        assertEquals(1, reparsed.tracks.size)
        assertEquals("新歌名", reparsed.tracks.single().name)
        assertEquals("歌手B", reparsed.tracks.single().artistsText)
        assertEquals("新专", reparsed.tracks.single().albumName)
        assertEquals(180_000L, reparsed.tracks.single().durationMs)

        // 远端原曲写 trackOverrides 并命中无变更早退
        val remote = doc("""{"id":"99","lastRemoteIds":["r1"],"trackCount":1}""")
        val remoteTrack = Track(id = "r1", name = "远端歌", ar = listOf(Artist(name = "老歌手")), dt = 200_000L)
        val rNoop = PlaylistDocEdit.editTrackInDoc(
            remote,
            "99",
            "r1",
            TrackMetaPatch("远端歌", "老歌手", "", 200_000L),
            remoteTrack = remoteTrack,
            now = now,
        )
        assertTrue(rNoop.hit && !rNoop.changed)

        val rEdit = PlaylistDocEdit.editTrackInDoc(
            remote,
            "99",
            "r1",
            TrackMetaPatch("覆盖歌名", "新歌手", "新专", 240_000L),
            remoteTrack = remoteTrack,
            now = now,
        )
        assertTrue(rEdit.hit && rEdit.changed)
        val ov = (rEdit.doc["trackOverrides"] as JsonObject)["r1"] as JsonObject
        assertEquals("覆盖歌名", (ov["name"] as JsonPrimitive).content)
        assertEquals(240_000L, (ov["durationMs"] as JsonPrimitive).longOrNull)
    }

    @Test
    fun `reorderTracksInDoc 本地单重排 tracks 刷新封面，远端单写 trackOrder`() {
        val local = doc(
            """{"id":"local_pl_1","coverImgUrl":"","tracks":[
                {"id":"t1","picUrl":"https://p1.music.126.net/1.jpg"},
                {"id":"t2","picUrl":"https://p1.music.126.net/2.jpg"}
            ]}""",
        )
        val rl = PlaylistDocEdit.reorderTracksInDoc(local, "local_pl_1", listOf("t2", "t1"), now)
        assertTrue(rl.changed)
        assertEquals(listOf("t2", "t1"), trackIds(rl.doc, "tracks"))
        assertEquals("https://p1.music.126.net/2.jpg", rl.displayCoverImgUrl)

        val rlSame = PlaylistDocEdit.reorderTracksInDoc(rl.doc, "local_pl_1", listOf("t2", "t1"), now + 1)
        assertFalse(rlSame.changed)

        val remote = doc("""{"id":"99","lastRemoteIds":["r1","r2"]}""")
        val rr = PlaylistDocEdit.reorderTracksInDoc(remote, "99", listOf("r2", "r1"), now)
        assertTrue(rr.changed)
        assertEquals(
            listOf("r2", "r1"),
            (rr.doc["trackOrder"] as JsonArray).map { (it as JsonPrimitive).content },
        )
        val rrSame = PlaylistDocEdit.reorderTracksInDoc(rr.doc, "99", listOf("r2", "r1"), now + 1)
        assertFalse(rrSame.changed)
    }

    @Test
    fun `回归：远端曲缺 lastRemoteIds 时移除再加回走 RESTORED 不隐身`() {
        val fetched = listOf(Track(id = "r1", name = "远端曲一"), Track(id = "r2", name = "远端曲二"))
        val d = doc("""{"id":"99","name":"远端单","trackCount":0}""")

        // knownRemoteTrack=true 补录 lastRemoteIds 并按可见数扣减 trackCount
        val removed = PlaylistDocEdit.removeTrackFromDoc(
            doc = d,
            playlistId = "99",
            songId = "r1",
            currentVisibleCount = 2,
            now = now,
            knownRemoteTrack = true,
        )
        assertTrue(removed.removed)
        assertEquals(1, removed.trackCount)
        assertEquals(listOf("r2"), PlaylistDoc.parse(removed.doc, json, fetchedTracks = fetched, playlistId = "99").tracks.map { it.id })

        // 再加入同一首 r1 命中 RESTORED（摘墓碑），parse 后完整重新显现
        val restored = PlaylistDocEdit.appendTrackToDoc(removed.doc, "99", entry("r1"), now + 1, json)
        assertEquals(PlaylistAppendResult.RESTORED, restored.result)
        assertEquals(listOf("r1", "r2"), PlaylistDoc.parse(restored.doc, json, fetchedTracks = fetched, playlistId = "99").tracks.map { it.id })
    }

    @Test
    fun `回归：编辑 album 字段或 duration 秒数曲目保留封面且正确判无变更`() {
        val cover = "https://p1.music.126.net/keep.jpg"
        val d = doc(
            """{"id":"local_pl_1","tracks":[
                {"id":"f1","name":"上传曲","ar":[],"album":{"name":"旧专","picUrl":"$cover"},"duration":180}
            ]}""",
        )
        // 无变更不落脏（空歌手对应「未知艺术家」、duration 180s 对应 180_000ms）
        val noop = PlaylistDocEdit.editTrackInDoc(
            d,
            "local_pl_1",
            "f1",
            TrackMetaPatch("上传曲", "", "旧专", 180_000L),
            now = now,
        )
        assertTrue(noop.hit && !noop.changed)

        // 改专辑名保留原 album.picUrl 不丢封面
        val edited = PlaylistDocEdit.editTrackInDoc(
            d,
            "local_pl_1",
            "f1",
            TrackMetaPatch("上传曲", "", "新专", 180_000L),
            now = now,
        )
        assertTrue(edited.hit && edited.changed)
        val parsed = PlaylistDoc.parse(edited.doc, json, playlistId = "local_pl_1")
        assertEquals("新专", parsed.tracks.single().albumName)
        assertEquals(cover, parsed.tracks.single().albumOrNull?.picUrl)
        assertEquals(cover, parsed.coverImgUrl)
    }
}
