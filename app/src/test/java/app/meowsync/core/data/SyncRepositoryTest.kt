package app.meowsync.core.data

import app.meowsync.core.model.SyncItem
import app.meowsync.core.util.JsonUtil
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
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
import app.meowsync.core.model.SyncPullResponse

/**
 * §15 SyncRepositoryTest（§12 验收）：
 * ① since 水位续拉 hasMore 翻页；② LWW 小不盖大；③ pull 墓碑删行+记 tombstone；
 * ④ 本地删单 → push 仅 playlist: 墓碑 + lib:index（断言无 doc:）；
 * ⑤ conflicts 回包采纳（实线 {key,item} 嵌套形）；⑥ reset=true 清表全量；
 * ⑦ 持久墓碑拒收滞后复活 + 复活写。
 */
class SyncRepositoryTest {

    private val json = JsonUtil.json
    private lateinit var store: FakeSyncStore
    private lateinit var wire: FakeSyncWireApi
    private lateinit var repo: SyncRepository
    private lateinit var scope: TestScope
    private var now = 1_700_000_000_000L
    private val logs = mutableListOf<String>()

    @Before
    fun setUp() {
        store = FakeSyncStore()
        wire = FakeSyncWireApi()
        val applier = SyncApplier()
        applier.clock = { now }
        scope = TestScope()
        repo = SyncRepository(
            wire = wire,
            store = store,
            applier = applier,
            json = json,
            connectivity = FakeConnectivityObserver(),
            appScope = scope,
        )
        repo.clock = { now }
        repo.log = { logs += it }
    }

    private fun playlistItem(
        id: String,
        updatedAt: Long,
        seq: Long,
        deleted: Boolean = false,
        name: String = "P$id",
    ) = SyncItem(
        key = "playlist:$id",
        value = if (deleted) null else buildJsonObject { put("id", id); put("name", name) },
        updatedAt = updatedAt,
        deleted = deleted,
        seq = seq,
    )

    @Test
    fun `① since 水位续拉：hasMore 翻页以页末 seq 续拉`() = runTest {
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", 10, seq = 1), playlistItem("b", 20, seq = 2)),
            hasMore = true,
        )
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("c", 30, seq = 3)),
        )
        repo.pullAll()
        assertEquals(listOf(0L, 2L), wire.pullSinceLog)
        assertEquals(3L, store.since())
        assertEquals(setOf("a", "b", "c"), store.playlists.keys)
        assertNotNull(store.metas[SyncMetaDao.KEY_LAST_PULL_AT])
    }

    @Test
    fun `拉取零进展页断连防空转`() = runTest {
        // 页内项 seq 不推进且 hasMore=true → 契约违背防原地重发
        repeat(3) {
            wire.pullPages += SyncPullResponse(
                code = 200,
                items = listOf(SyncItem(key = "doc:x", value = JsonPrimitive("v"), updatedAt = 1, seq = 0)),
                hasMore = true,
            )
        }
        repo.pullAll()
        assertEquals(1, wire.pullSinceLog.size)   // 只拉了一页即断
        assertEquals(0L, store.since())
    }

    @Test
    fun `② LWW：pull 项 updatedAt 小于本地不覆盖`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("a", "本地新", null, 1, updatedAt = 500, deleted = false, rawJson = "{}"),
        )
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 100, seq = 1, name = "远端旧")),
        )
        repo.pullAll()
        assertEquals("本地新", store.playlists["a"]!!.name)
    }

    @Test
    fun `③ pull deleted 行 → 删本地行 + 记 tombstone(pushed=true)`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("a", "x", null, 1, updatedAt = 100, deleted = false, rawJson = "{}"),
        )
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 200, seq = 5, deleted = true)),
        )
        repo.pullAll()
        assertNull(store.playlists["a"])
        assertTrue(store.tombs["a"]!!.pushed)
        assertEquals(200L, store.tombs["a"]!!.deletedAt)
    }

    @Test
    fun `④ 本地删单 → push 只含 playlist 墓碑与 lib-index（无 doc 键）`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("a", "A", null, 1, updatedAt = 100, deleted = false, rawJson = "{}"),
        )
        store.upsertPlaylist(
            SyncedPlaylistEntity("b", "B", null, 2, updatedAt = 200, deleted = false, rawJson = "{}"),
        )
        store.upsertKv(
            SyncedKvEntity("lib:index", "{\"order\":[\"a\",\"b\"]}", 100, deleted = false),
        )
        store.upsertKv(
            SyncedKvEntity("doc:meowsync-play-history", "\"[]\"", 100, deleted = false),
        )

        repo.deleteSyncedPlaylist("a")
        scope.testScheduler.advanceUntilIdle()   // 防抖汇聚后的自动 push
        // pushPending 可能被 requestPush 触发了一次；显式再推一次必须为空（已清干净）
        repo.pushPending()

        val sent = wire.pushedBodies.flatMap { it.changes }
        assertTrue(sent.isNotEmpty())
        // 推送最小集：只允许 playlist: 墓碑 + lib:index
        for (ch in sent) {
            assertTrue(
                "push 集外键: ${ch.key}",
                ch.key == "lib:index" || ch.key.startsWith("playlist:"),
            )
        }
        val tombChange = sent.first { it.key == "playlist:a" }
        assertTrue(tombChange.deleted)
        assertNull(tombChange.value)
        assertEquals(now, tombChange.updatedAt)
        val libChange = sent.firstOrNull { it.key == "lib:index" }
        assertNotNull(libChange)
        assertFalse(libChange!!.deleted)
        assertTrue(store.tombs["a"]!!.pushed)
        // lib:index 已清脏
        assertFalse(store.kvs["lib:index"]!!.localDirty)
        // doc: 从未被推送
        assertTrue(sent.none { it.key.startsWith("doc:") })
        // lib:index 重排掉了被删 id
        val pushed = libChange.value as JsonObject
        val order = pushed["order"]!!.toString()
        assertFalse(order.contains("\"a\""))
        assertTrue(order.contains("\"b\""))
    }

    @Test
    fun `⑤ push conflicts 回包采纳服务端现值（实线嵌套形）`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        wire.pushResponder = {
            SyncPushWireResponse(
                code = 200,
                applied = emptyList(),
                conflicts = listOf(
                    buildJsonObject {
                        put("key", "playlist:a")
                        put(
                            "item",
                            buildJsonObject {
                                put("key", "playlist:a")
                                put("value", buildJsonObject { put("id", "a"); put("name", "远端新") })
                                put("updatedAt", 300)
                                put("deleted", false)
                                put("seq", 9)
                            },
                        )
                    },
                ),
                rejected = emptyList(),
            )
        }
        repo.pushPending()
        // 冲突项=服务端活值（updatedAt=300 盖过墓碑 100）→ 复活采纳
        assertEquals("远端新", store.playlists["a"]!!.name)
        assertEquals(300L, store.playlists["a"]!!.updatedAt)
        assertNull(store.tombs["a"])
    }

    @Test
    fun `⑤b applied 实线串数组形态解析`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        wire.pushResponder = {
            SyncPushWireResponse(
                code = 200,
                applied = listOf(JsonPrimitive("playlist:a")),
            )
        }
        repo.pushPending()
        assertTrue(store.tombs["a"]!!.pushed)
    }

    @Test
    fun `⑤c rejected 记日志不留静默重试`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        wire.pushResponder = {
            SyncPushWireResponse(
                code = 200,
                rejected = listOf(app.meowsync.core.model.RejectedItem(key = "playlist:a", reason = "future-timestamp")),
            )
        }
        repo.pushPending()
        assertTrue(logs.any { it.contains("playlist:a") })
        assertFalse(store.tombs["a"]!!.pushed)   // 未 applied → 仍是未推态（后续正常 flush 带上）
    }

    @Test
    fun `⑥ reset=true 清表后按全量应用`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("stale", "旧", null, 1, updatedAt = 1, deleted = false, rawJson = "{}"),
        )
        store.upsertKv(SyncedKvEntity("doc:old", "\"x\"", 1, deleted = false))
        store.putSince(999_999)   // 越顶水位（服务端 seq 重启场景）
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("fresh", 10, seq = 1)),
            reset = true,
        )
        repo.pullAll()
        assertNull(store.playlists["stale"])
        assertNull(store.kvs["doc:old"])
        assertEquals(setOf("fresh"), store.playlists.keys)
        assertEquals(1L, store.since())
    }

    @Test
    fun `⑦ 墓碑拒收滞后复活：远端旧值不进库且墓碑重标回推`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 200, pushed = true))
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 100, seq = 3)),
        )
        repo.pullAll()
        assertNull(store.playlists["a"])
        assertFalse(store.tombs["a"]!!.pushed)   // 拒收 + 标回推
        assertEquals(200L, store.tombs["a"]!!.deletedAt)
    }

    @Test
    fun `⑦b 远端戳盖过墓碑 → 复活合法`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 200, pushed = true))
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 300, seq = 3, name = "复活")),
        )
        repo.pullAll()
        assertEquals("复活", store.playlists["a"]!!.name)
        assertNull(store.tombs["a"])
    }

    @Test
    fun `pull 后存在待推项自动排程 push`() = runTest {
        // 远端滞后旧值触发墓碑回推标记 → pull 结束应排 push
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 200, pushed = true))
        wire.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 100, seq = 3)),
        )
        wire.pushResponder = {
            SyncPushWireResponse(code = 200, applied = it.changes.map { c -> JsonPrimitive(c.key) })
        }
        repo.pullAll()
        scope.testScheduler.advanceUntilIdle()
        assertTrue(wire.pushedBodies.isNotEmpty())
        assertTrue(store.tombs["a"]!!.pushed)
    }

    @Test
    fun `非法 since 存量防呆（负数归零）`() = runTest {
        store.putMeta(SyncMetaDao.KEY_SINCE, "-5")
        wire.pullPages += SyncPullResponse(code = 200)
        repo.pullAll()
        assertEquals(listOf(0L), wire.pullSinceLog)
    }

    @Test
    fun `lib-index 读改写保留未知字段`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("a", "A", null, 1, updatedAt = 100, deleted = false, rawJson = "{}"),
        )
        store.upsertKv(
            SyncedKvEntity(
                "lib:index",
                "{\"order\":[\"a\",\"gone\"],\"removedDefaultPlaylists\":[\"d1\"],\"customField\":42}",
                100,
                deleted = false,
            ),
        )
        repo.deleteSyncedPlaylist("gone")
        val lib = store.kvs["lib:index"]!!
        assertTrue(lib.localDirty)
        val obj = json.parseToJsonElement(lib.valueJson!!) as JsonObject
        assertEquals("[\"a\"]", obj["order"].toString())
        assertTrue(obj["playlists"].toString().contains("\"a\""))
        assertEquals("42", obj["customField"].toString())   // 未知字段透传
        assertEquals("[\"d1\"]", obj["removedDefaultPlaylists"].toString())
    }
}
