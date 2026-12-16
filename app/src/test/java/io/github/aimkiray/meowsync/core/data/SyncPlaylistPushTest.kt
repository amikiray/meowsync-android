package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.PushConflict
import io.github.aimkiray.meowsync.core.model.SyncItem
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.playlist.PlaylistAppendResult
import io.github.aimkiray.meowsync.feature.playlist.PlaylistCoverMode
import io.github.aimkiray.meowsync.feature.playlist.PlaylistEditInput
import io.github.aimkiray.meowsync.feature.playlist.PlaylistUpdateError
import io.github.aimkiray.meowsync.feature.playlist.TrackMetaPatch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §C4/C5 playlist 写路径 + put 回推面测试（`SyncDocPushTest` 装配同形）：
 * - `appendTrackToPlaylist`：锁内 RMW——行 `localDirty/updatedAt=clock`/doc 成形、
 *   `dropTombstone` 防双发、`rebuildLibIndexLocked` 随批推送；EXISTS/INVALID 不落盘；
 * - `sendableChanges` playlist 段：`playlist:<id>` put 形状（行存戳、deleted=false）、
 *   ephemeral id 跳发、坏 rawJson 按 blocked 留痕保脏、超 256KB TOO_LARGE；
 * - `applied` 同 key 墓碑/put 两态收口（markTombstonePushed + setPlaylistDirty）；
 *   `conflicts` 采纳服务端现值落行清脏。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SyncPlaylistPushTest {

    private val json = JsonUtil.json
    private lateinit var store: FakeSyncStore
    private lateinit var api: FakeSyncApi
    private lateinit var applier: SyncApplier
    private lateinit var repo: SyncRepository
    private lateinit var scope: TestScope
    private var now = 1_700_000_000_000L
    private val logs = mutableListOf<String>()

    @Before
    fun setUp() {
        store = FakeSyncStore()
        api = FakeSyncApi()
        applier = SyncApplier().apply { clock = { now } }
        scope = TestScope()
        repo = SyncRepository(
            api = api,
            store = store,
            applier = applier,
            json = json,
            connectivity = FakeConnectivityObserver(),
            appScope = scope,
            initiallyReady = true,
        )
        repo.clock = { now }
        repo.log = { logs += it }
    }

    private fun seedRow(
        id: String,
        rawJson: String,
        updatedAt: Long = 100,
        trackCount: Int = 0,
        name: String = "P$id",
        dirty: Boolean = false,
    ) = SyncedPlaylistEntity(id, name, null, trackCount, updatedAt, false, rawJson, dirty)

    private fun docTrackIds(doc: JsonObject, key: String): List<String> =
        (doc[key] as? JsonArray).orEmpty().map {
            ((it as JsonObject)["id"] as JsonPrimitive).content
        }

    @Test
    fun `append 本地单：行标脏 + doc 成形 + tombstone 摘除 + lib-index 重建标脏`() = runTest {
        store.upsertPlaylist(
            seedRow(
                "local_pl_1",
                """{"id":"local_pl_1","name":"本地单","tracks":[],"trackCount":0,"updatedAt":100}""",
                name = "本地单",   // 行名与 doc 名一致（apply/创建路径同口径）
            ),
        )
        // 行存即删知作废——同批 tombstone+put 双发防御（web seen→dropPlTomb 同口径）
        store.putTombstone(PlaylistTombstoneEntity("local_pl_1", deletedAt = 50, pushed = false))
        store.upsertKv(
            SyncedKvEntity(
                "lib:index",
                """{"order":["local_pl_1"],"removedDefaultPlaylists":["d1"],"customField":42}""",
                100,
                deleted = false,
            ),
        )

        val outcome = repo.appendTrackToPlaylist("local_pl_1", Track(id = "t1", name = "曲一"))
        assertEquals(PlaylistAppendResult.ADDED, outcome.result)
        assertEquals("本地单", outcome.playlistName)

        val row = store.playlists["local_pl_1"]!!
        assertTrue(row.localDirty)
        assertEquals(now, row.updatedAt)
        assertEquals(1, row.trackCount)
        val doc = json.parseToJsonElement(row.rawJson) as JsonObject
        assertEquals(listOf("t1"), docTrackIds(doc, "tracks"))
        assertEquals(now, (doc["updatedAt"] as JsonPrimitive).longOrNull)
        assertNull(store.tombs["local_pl_1"])                  // dropTombstone

        // lib:index 同行标脏重建：order 保留、trackCount 进 briefs、未知字段透传
        val lib = store.kvs["lib:index"]!!
        assertTrue(lib.localDirty)
        val libObj = json.parseToJsonElement(lib.valueJson!!) as JsonObject
        assertEquals("""["local_pl_1"]""", libObj["order"].toString())
        assertEquals("42", libObj["customField"].toString())
        assertTrue(libObj["playlists"].toString().contains("\"trackCount\":1"))
    }

    @Test
    fun `append 远端单落 addedTracks；锁外 requestPush 发 playlist put + applied 清脏`() =
        runTest {
            store.upsertPlaylist(
                seedRow(
                    "123456",
                    """{"id":"123456","name":"远端单","addedTracks":[],"trackCount":5}""",
                    trackCount = 5,
                ),
            )

            val outcome = repo.appendTrackToPlaylist("123456", Track(id = "t2", name = "曲二"))
            assertEquals(PlaylistAppendResult.ADDED, outcome.result)
            scope.testScheduler.advanceUntilIdle()             // 防抖汇聚后的自动 push

            val sent = api.pushedBodies.flatMap { it.changes }
            val ch = sent.single { it.key == "playlist:123456" }
            // 与 web `{key:"playlist:"+id, value:p, updatedAt:ts, deleted:false}` 同形状
            assertFalse(ch.deleted)
            val value = ch.value as? JsonObject
            assertNotNull(value)
            assertEquals(now, ch.updatedAt)                    // 行存戳=写时刻
            assertEquals(listOf("t2"), docTrackIds(value!!, "addedTracks"))
            assertFalse("tracks" in value)                     // 远端单不产 tracks 键
            // applied 回包清 playlist 脏
            assertFalse(store.playlists["123456"]!!.localDirty)
            // lib:index 随歌单写同批出行
            val libChange = sent.single { it.key == "lib:index" }
            assertFalse(libChange.deleted)
            assertFalse(store.kvs["lib:index"]!!.localDirty)
        }

    @Test
    fun `RESTORED：removedTrackIds∩lastRemoteIds 走写路径标脏不进 addedTracks`() = runTest {
        store.upsertPlaylist(
            seedRow(
                "9",
                """{"id":"9","name":"远端","removedTrackIds":["t1"],"lastRemoteIds":["t1"],"trackCount":3}""",
                trackCount = 3,
            ),
        )
        val outcome = repo.appendTrackToPlaylist("9", Track(id = "t1", name = "曲一"))
        assertEquals(PlaylistAppendResult.RESTORED, outcome.result)
        val row = store.playlists["9"]!!
        assertTrue(row.localDirty)
        val doc = json.parseToJsonElement(row.rawJson) as JsonObject
        assertEquals("[]", doc["removedTrackIds"].toString())
        assertFalse("addedTracks" in doc)
        assertEquals(4L, (doc["trackCount"] as JsonPrimitive).longOrNull)
    }

    @Test
    fun `EXISTS：不落盘不标脏不推送`() = runTest {
        store.upsertPlaylist(
            seedRow(
                "local_pl_1",
                """{"id":"local_pl_1","tracks":[{"id":"t1"}],"trackCount":1}""",
                trackCount = 1,
            ),
        )
        val outcome = repo.appendTrackToPlaylist("local_pl_1", Track(id = "t1"))
        assertEquals(PlaylistAppendResult.EXISTS, outcome.result)
        val row = store.playlists["local_pl_1"]!!
        assertFalse(row.localDirty)
        assertEquals(100L, row.updatedAt)                      // 行未被覆写
        assertNull(store.kvs["lib:index"])                     // 无重建
        scope.testScheduler.advanceUntilIdle()
        assertTrue(api.pushedBodies.isEmpty())
    }

    @Test
    fun `行缺失或墓碑行 → NOT_FOUND；坏 rawJson → INVALID`() = runTest {
        assertEquals(
            PlaylistAppendResult.NOT_FOUND,
            repo.appendTrackToPlaylist("gone", Track(id = "t1")).result,
        )
        store.upsertPlaylist(
            seedRow("bad", "{broken", name = "坏单"),
        )
        val outcome = repo.appendTrackToPlaylist("bad", Track(id = "t1"))
        assertEquals(PlaylistAppendResult.INVALID, outcome.result)
        assertEquals("坏单", outcome.playlistName)
        assertFalse(store.playlists["bad"]!!.localDirty)
    }

    @Test
    fun `ephemeral id 不发：single_song_与saved_queue_ 脏行跳过、脏位留存`() = runTest {
        store.upsertPlaylist(seedRow("single_song_x", """{"id":"single_song_x"}""", dirty = true))
        store.upsertPlaylist(seedRow("saved_queue_y", """{"id":"saved_queue_y"}""", dirty = true))
        store.upsertPlaylist(seedRow("local_pl_z", """{"id":"local_pl_z"}""", dirty = true))

        repo.pushPending()

        val sent = api.pushedBodies.flatMap { it.changes }
        assertTrue(sent.none { it.key == "playlist:single_song_x" })
        assertTrue(sent.none { it.key == "playlist:saved_queue_y" })
        assertNotNull(sent.singleOrNull { it.key == "playlist:local_pl_z" })
        // ephemeral 脏位留存无害（合法不可推形）；正常行 applied 清脏
        assertTrue(store.playlists["single_song_x"]!!.localDirty)
        assertTrue(store.playlists["saved_queue_y"]!!.localDirty)
        assertFalse(store.playlists["local_pl_z"]!!.localDirty)
    }

    @Test
    fun `坏 rawJson 脏行 blocked 留痕保脏不推`() = runTest {
        store.upsertPlaylist(seedRow("bad", "{broken", dirty = true))
        repo.pushPending()
        assertTrue(api.pushedBodies.isEmpty())                 // 无 sendable 不发请求
        assertTrue(store.playlists["bad"]!!.localDirty)        // 保脏下趟再判
        assertTrue(logs.any { it.contains("playlist:bad") })
        assertEquals(
            SyncRepository.LocalPushBlock.INVALID_VALUE_OR_KEY,
            repo.localPushBlocks.value["playlist:bad"],
        )
    }

    @Test
    fun `超 256KB rawJson blocked TOO_LARGE 保脏`() = runTest {
        val big = """{"id":"big","pad":"${"a".repeat(SyncRepository.MAX_VALUE_BYTES)}""" + "\"}"
        store.upsertPlaylist(seedRow("big", big, dirty = true))
        repo.pushPending()
        assertTrue(api.pushedBodies.isEmpty())
        assertTrue(store.playlists["big"]!!.localDirty)
        assertEquals(
            SyncRepository.LocalPushBlock.TOO_LARGE,
            repo.localPushBlocks.value["playlist:big"],
        )
    }

    @Test
    fun `applied 同批收口：playlist put 清脏 + 墓碑 markPushed`() = runTest {
        store.upsertPlaylist(seedRow("p1", """{"id":"p1","name":"P"}""", dirty = true))
        store.putTombstone(PlaylistTombstoneEntity("x", deletedAt = 100, pushed = false))

        repo.pushPending()

        val sent = api.pushedBodies.flatMap { it.changes }
        assertNotNull(sent.singleOrNull { it.key == "playlist:p1" && !it.deleted })
        val tombChange = sent.single { it.key == "playlist:x" }
        assertTrue(tombChange.deleted)
        assertNull(tombChange.value)
        assertFalse(store.playlists["p1"]!!.localDirty)
        assertTrue(store.tombs["x"]!!.pushed)
    }

    @Test
    fun `推送戳=行存戳：离线延迟推送仍带写时刻`() = runTest {
        store.upsertPlaylist(
            seedRow("p1", """{"id":"p1","name":"P"}""", updatedAt = 100, dirty = true),
        )
        now += 60_000                                           // 发送时钟前进
        repo.pushPending()
        val ch = api.pushedBodies.flatMap { it.changes }.single { it.key == "playlist:p1" }
        assertEquals(100L, ch.updatedAt)
    }

    @Test
    fun `conflicts 采纳服务端现值落行且清脏`() = runTest {
        store.upsertPlaylist(
            seedRow("c1", """{"id":"c1","name":"本地名"}""", updatedAt = 100, dirty = true),
        )
        api.pushResponder = {
            SyncPushResponse(
                code = 200,
                applied = emptyList(),
                conflicts = listOf(
                    PushConflict(
                        key = "playlist:c1",
                        item = SyncItem(
                            key = "playlist:c1",
                            value = buildJsonObject {
                                put("id", "c1")
                                put("name", "远端名")
                            },
                            updatedAt = 300,
                            deleted = false,
                            seq = 9,
                        ),
                    ),
                ),
            )
        }
        repo.pushPending()
        val row = store.playlists["c1"]!!
        assertEquals("远端名", row.name)
        assertEquals(300L, row.updatedAt)
        assertFalse(row.localDirty)                            // 采纳远端现值清脏收敛
    }

    @Test
    fun `createLocalPlaylist 置顶 lib-index order 并自动处理重名与推送`() = runTest {
        store.upsertPlaylist(seedRow("p_old", """{"id":"p_old","name":"旧单","tracks":[]}""", name = "旧单"))
        store.upsertKv(SyncedKvEntity("lib:index", """{"order":["p_old"],"custom":1}""", 100, deleted = false))

        val c1 = repo.createLocalPlaylist("深夜循环")
        assertTrue(c1.ok)
        assertFalse(c1.autoNumbered)
        assertEquals("深夜循环", c1.name)
        val id1 = c1.playlistId!!
        assertTrue(id1.startsWith("local_pl_"))

        val c2 = repo.createLocalPlaylist("深夜循环")
        assertTrue(c2.ok && c2.autoNumbered)
        assertEquals("深夜循环(2)", c2.name)
        val id2 = c2.playlistId!!

        val libObj = json.parseToJsonElement(store.kvs["lib:index"]!!.valueJson!!) as JsonObject
        val order = (libObj["order"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(listOf(id2, id1, "p_old"), order)
        assertEquals("1", libObj["custom"].toString())

        scope.testScheduler.advanceUntilIdle()
        val sentKeys = api.pushedBodies.flatMap { it.changes }.map { it.key }.toSet()
        assertTrue("playlist:$id1" in sentKeys)
        assertTrue("playlist:$id2" in sentKeys)
        assertTrue("lib:index" in sentKeys)
        assertFalse(store.playlists[id1]!!.localDirty)
        assertFalse(store.playlists[id2]!!.localDirty)
    }

    @Test
    fun `createLocalPlaylistAndAppend 单事务建单加歌并自动派生首曲封面`() = runTest {
        val cover = "https://p1.music.126.net/track1.jpg"
        val out = repo.createLocalPlaylistAndAppend(
            "随手收藏",
            Track(id = "s1", name = "歌一", picUrl = cover),
        )
        assertTrue(out.ok)
        assertEquals(PlaylistAppendResult.ADDED, out.appendResult)
        val row = store.playlists[out.playlistId!!]!!
        assertEquals(1, row.trackCount)
        assertEquals(cover, row.coverImgUrl)
        assertTrue(row.localDirty)
    }

    @Test
    fun `updateSyncedPlaylist 与 reorderLibraryPlaylists 正确更新实体、lib-index 并拦截重名`() = runTest {
        val c1 = repo.createLocalPlaylist("甲")
        val c2 = repo.createLocalPlaylist("乙")
        val id1 = c1.playlistId!!
        val id2 = c2.playlistId!!

        val dup = repo.updateSyncedPlaylist(id1, PlaylistEditInput("乙"))
        assertFalse(dup.ok)
        assertEquals(PlaylistUpdateError.DUPLICATE_NAME, dup.error)

        val customCover = "https://p2.music.126.net/mycover.jpg"
        val updated = repo.updateSyncedPlaylist(id1, PlaylistEditInput("甲改", PlaylistCoverMode.URL, customCover))
        assertTrue(updated.ok && updated.changed)
        assertEquals("甲改", store.playlists[id1]!!.name)
        assertEquals(customCover, store.playlists[id1]!!.coverImgUrl)

        val moved = repo.reorderLibraryPlaylists(listOf(id1, id2))
        assertTrue(moved)
        val libObj = json.parseToJsonElement(store.kvs["lib:index"]!!.valueJson!!) as JsonObject
        val order = (libObj["order"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(listOf(id1, id2), order)

        // 同序重排不产生脏写
        repo.pushPending()
        api.pushedBodies.clear()
        val same = repo.reorderLibraryPlaylists(listOf(id1, id2))
        assertFalse(same)
    }

    @Test
    fun `歌单内曲目编辑、重排、移除联动更新 rawJson、trackCount 与空白单自动封面`() = runTest {
        val c1 = "https://p1.music.126.net/c1.jpg"
        val c2 = "https://p1.music.126.net/c2.jpg"
        val created = repo.createLocalPlaylist("我的单")
        val id = created.playlistId!!
        repo.appendTrackToPlaylist(id, Track(id = "t1", name = "歌1", ar = listOf(Artist(name = "A")), picUrl = c1))
        repo.appendTrackToPlaylist(id, Track(id = "t2", name = "歌2", ar = listOf(Artist(name = "B")), picUrl = c2))
        assertEquals(c1, store.playlists[id]!!.coverImgUrl)

        val edited = repo.editTrackInPlaylist(id, "t1", TrackMetaPatch("歌1改", "A改", "专1", 123_000L))
        assertTrue(edited.hit && edited.changed)

        val reordered = repo.reorderTracksInPlaylist(id, listOf("t2", "t1"))
        assertTrue(reordered)
        assertEquals(c2, store.playlists[id]!!.coverImgUrl)

        val removed = repo.removeTrackFromPlaylist(id, "t2", currentVisibleCount = 2)
        assertTrue(removed.removed)
        assertEquals(1, store.playlists[id]!!.trackCount)
        assertEquals(c1, store.playlists[id]!!.coverImgUrl)

        scope.testScheduler.advanceUntilIdle()
        assertFalse(store.playlists[id]!!.localDirty)
    }
}
