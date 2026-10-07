package app.meowsync.core.data

import app.meowsync.core.model.SyncItem
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §12.2/§12.4 合并决策单测（纯内存 store）。
 * LWW=updatedAt 大者赢、平局远端胜；墓碑防复活与复活写；未来戳钳制。
 */
class SyncApplierTest {

    private lateinit var store: FakeSyncStore
    private lateinit var applier: SyncApplier
    private var now = 1_700_000_000_000L

    @Before
    fun setUp() {
        store = FakeSyncStore()
        applier = SyncApplier()
        applier.clock = { now }
    }

    private fun playlistItem(
        id: String,
        name: String = "P$id",
        updatedAt: Long,
        deleted: Boolean = false,
        seq: Long = 1,
        trackCount: Int? = null,
    ) = SyncItem(
        key = "playlist:$id",
        value = if (deleted) {
            null
        } else {
            buildJsonObject {
                put("id", id)
                put("name", name)
                trackCount?.let { put("trackCount", it) }
            }
        },
        updatedAt = updatedAt,
        deleted = deleted,
        seq = seq,
    )

    @Test
    fun `playlist 远端值落库：字段提取 + rawJson 原文`() = runTest {
        applier.applyItem(store, playlistItem("p1", name = "歌单", updatedAt = 100, trackCount = 7))
        val row = store.playlists["p1"]!!
        assertEquals("歌单", row.name)
        assertEquals(7, row.trackCount)
        assertEquals(100L, row.updatedAt)
        assertFalse(row.deleted)
        assertTrue(row.rawJson.contains("\"p1\""))
    }

    @Test
    fun `playlist trackCount 缺省时按 tracks 数组长度兜底`() = runTest {
        val item = SyncItem(
            key = "playlist:p2",
            value = buildJsonObject {
                put("id", "p2")
                put("tracks", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject { put("id", "t1") })
                    add(buildJsonObject { put("id", "t2") })
                })
            },
            updatedAt = 50,
        )
        applier.applyItem(store, item)
        assertEquals(2, store.playlists["p2"]!!.trackCount)
    }

    @Test
    fun `LWW 远端戳小不盖本地大戳`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("p1", "新版", null, 3, updatedAt = 200, deleted = false, rawJson = "{}"),
        )
        applier.applyItem(store, playlistItem("p1", name = "旧版", updatedAt = 100))
        assertEquals("新版", store.playlists["p1"]!!.name)
        assertEquals(200L, store.playlists["p1"]!!.updatedAt)
    }

    @Test
    fun `LWW 平局远端胜（服务端已裁决）`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("p1", "本地", null, 3, updatedAt = 200, deleted = false, rawJson = "{}"),
        )
        applier.applyItem(store, playlistItem("p1", name = "远端", updatedAt = 200))
        assertEquals("远端", store.playlists["p1"]!!.name)
    }

    @Test
    fun `pull 墓碑：删行 + 记 playlist_tombstone(pushed=true)`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("p1", "x", null, 0, updatedAt = 100, deleted = false, rawJson = "{}"),
        )
        applier.applyItem(store, playlistItem("p1", updatedAt = 150, deleted = true))
        assertNull(store.playlists["p1"])
        val tomb = store.tombs["p1"]!!
        assertEquals(150L, tomb.deletedAt)
        assertTrue(tomb.pushed)
    }

    @Test
    fun `远端墓碑戳小于本地行戳：本地赢留存`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("p1", "新", null, 0, updatedAt = 300, deleted = false, rawJson = "{}"),
        )
        applier.applyItem(store, playlistItem("p1", updatedAt = 150, deleted = true))
        assertNotNull(store.playlists["p1"])
        assertTrue(store.tombs["p1"]!!.pushed)
    }

    @Test
    fun `墓碑防复活：本地删过且远端值滞后 → 拒收 + 标回推`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("p1", deletedAt = 200, pushed = true))
        applier.applyItem(store, playlistItem("p1", updatedAt = 100))
        assertNull(store.playlists["p1"])
        assertFalse(store.tombs["p1"]!!.pushed)   // 重标 pushed=false 回推墓碑
        assertEquals(200L, store.tombs["p1"]!!.deletedAt)
    }

    @Test
    fun `墓碑复活：远端戳盖过墓碑 → 复活合法表项作废`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("p1", deletedAt = 200, pushed = false))
        applier.applyItem(store, playlistItem("p1", name = "复活", updatedAt = 300))
        assertNotNull(store.playlists["p1"])
        assertEquals("复活", store.playlists["p1"]!!.name)
        assertNull(store.tombs["p1"])
    }

    @Test
    fun `墓碑在本地行仍在时撞车：墓碑作废走正常 LWW`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("p1", "重建", null, 0, updatedAt = 300, deleted = false, rawJson = "{}"),
        )
        store.putTombstone(PlaylistTombstoneEntity("p1", deletedAt = 250, pushed = true))
        applier.applyItem(store, playlistItem("p1", name = "远端旧", updatedAt = 100))
        assertEquals("重建", store.playlists["p1"]!!.name)   // 本地赢
        assertNull(store.tombs["p1"])
    }

    @Test
    fun `远端墓碑戳不落后本端墓碑 → 吞并本端记录`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("p1", "x", null, 0, updatedAt = 100, deleted = false, rawJson = "{}"),
        )
        store.putTombstone(PlaylistTombstoneEntity("p1", deletedAt = 150, pushed = false))
        applier.applyItem(store, playlistItem("p1", updatedAt = 400, deleted = true))
        assertNull(store.playlists["p1"])
        assertEquals(400L, store.tombs["p1"]!!.deletedAt)
        assertTrue(store.tombs["p1"]!!.pushed)
    }

    @Test
    fun `doc 键整文档落库；墓碑行保留（deleted=1 valueJson=null）`() = runTest {
        applier.applyItem(
            store,
            SyncItem(
                key = "doc:meowsync-play-history",
                value = JsonPrimitive("[\"t1\"]"),
                updatedAt = 100,
                seq = 3,
            ),
        )
        assertEquals("\"[\\\"t1\\\"]\"", store.kvs["doc:meowsync-play-history"]!!.valueJson)
        applier.applyItem(
            store,
            SyncItem(key = "doc:meowsync-play-history", value = null, updatedAt = 200, deleted = true, seq = 4),
        )
        val tomb = store.kvs["doc:meowsync-play-history"]!!
        assertTrue(tomb.deleted)
        assertNull(tomb.valueJson)
        assertEquals(200L, tomb.updatedAt)
    }

    @Test
    fun `lib-index 本地赢时标脏回推收敛`() = runTest {
        store.upsertKv(
            SyncedKvEntity("lib:index", "{\"order\":[]}", updatedAt = 300, deleted = false, localDirty = false),
        )
        applier.applyItem(
            store,
            SyncItem(key = "lib:index", value = buildJsonObject { put("order", JsonPrimitive("x")) }, updatedAt = 100),
        )
        assertTrue(store.kvs["lib:index"]!!.localDirty)   // 本地赢 → 标脏等推送
        assertEquals("{\"order\":[]}", store.kvs["lib:index"]!!.valueJson)
    }

    @Test
    fun `远端赢 lib-index 时清 localDirty`() = runTest {
        store.upsertKv(
            SyncedKvEntity("lib:index", "{}", updatedAt = 100, deleted = false, localDirty = true),
        )
        applier.applyItem(
            store,
            SyncItem(key = "lib:index", value = buildJsonObject { put("order", JsonPrimitive("x")) }, updatedAt = 200),
        )
        assertFalse(store.kvs["lib:index"]!!.localDirty)
    }

    @Test
    fun `远端未来戳超 5min 窗 → 簿记戳钳到当前刻但值照采纳`() = runTest {
        val futureTs = now + 10 * 60 * 1000L
        applier.applyItem(store, playlistItem("p1", updatedAt = futureTs))
        assertEquals(now, store.playlists["p1"]!!.updatedAt)   // 钳制
        // 钳后本地同刻写不劣于它（平局远端胜口径下仍 <=）
    }

    @Test
    fun `未知前缀键忽略不入库`() = runTest {
        applier.applyItem(
            store,
            SyncItem(key = "weird:x", value = JsonPrimitive("v"), updatedAt = 1),
        )
        assertTrue(store.kvs.isEmpty())
        assertTrue(store.playlists.isEmpty())
    }

    @Test
    fun `playlist 非对象载荷防御性跳过`() = runTest {
        applier.applyItem(
            store,
            SyncItem(key = "playlist:p9", value = JsonPrimitive("oops"), updatedAt = 1),
        )
        assertNull(store.playlists["p9"])
    }
}
