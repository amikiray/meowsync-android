package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.PushConflict
import io.github.aimkiray.meowsync.core.model.RejectedItem
import io.github.aimkiray.meowsync.core.model.SyncItem
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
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
 * §15 SyncRepositoryTest（§12 验收）：
 * ① since 水位续拉 hasMore 翻页；② LWW 小不盖大；③ pull 墓碑删行+记 tombstone；
 * ④ 本地删单 → push 仅 playlist: 墓碑 + lib:index（非白名单/非脏 doc 不推）；
 * ⑤ conflicts 回包采纳（实线 {key,item} 嵌套形）；⑥ reset=true 清表全量；
 * ⑦ 持久墓碑拒收滞后复活 + 复活写。
 * 排程回归：启动不重复拉 / pull 退避链自摘续排 / push 在途窗续排 / 450 切块。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SyncRepositoryTest {

    private val json = JsonUtil.json
    private lateinit var store: FakeSyncStore
    private lateinit var api: FakeSyncApi
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var repo: SyncRepository
    private lateinit var scope: TestScope
    private var now = 1_700_000_000_000L
    private val logs = mutableListOf<String>()

    @Before
    fun setUp() {
        store = FakeSyncStore()
        api = FakeSyncApi()
        connectivity = FakeConnectivityObserver()
        val applier = SyncApplier()
        applier.clock = { now }
        scope = TestScope()
        repo = SyncRepository(
            api = api,
            store = store,
            applier = applier,
            json = json,
            connectivity = connectivity,
            appScope = scope,
            initiallyReady = true,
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
        api.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", 10, seq = 1), playlistItem("b", 20, seq = 2)),
            hasMore = true,
        )
        api.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("c", 30, seq = 3)),
        )
        repo.pullAll()
        assertEquals(listOf(0L, 2L), api.pullSinceLog)
        assertEquals(3L, store.since())
        assertEquals(setOf("a", "b", "c"), store.playlists.keys)
        assertNotNull(store.metas[SyncMetaDao.KEY_LAST_PULL_AT])
    }

    @Test
    fun `拉取零进展页断连防空转`() = runTest {
        // 页内项 seq 不推进且 hasMore=true → 契约违背防原地重发
        repeat(3) {
            api.pullPages += SyncPullResponse(
                code = 200,
                items = listOf(
                    SyncItem(
                        key = "doc:x",
                        value = kotlinx.serialization.json.JsonPrimitive("v"),
                        updatedAt = 1,
                        seq = 0,
                    ),
                ),
                hasMore = true,
            )
        }
        repo.pullAll()
        assertEquals(1, api.pullSinceLog.size)   // 只拉了一页即断
        assertEquals(0L, store.since())
    }

    @Test
    fun `② LWW：pull 项 updatedAt 小于本地不覆盖`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("a", "本地新", null, 1, updatedAt = 500, deleted = false, rawJson = "{}"),
        )
        api.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 100, seq = 1, name = "远端旧")),
        )
        repo.pullAll()
        assertEquals("本地新", store.playlists["a"]!!.name)
    }

    @Test
    fun `③ pull deleted 行 → 删本地行 + 记 tombstone（pushed=true）`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("a", "x", null, 1, updatedAt = 100, deleted = false, rawJson = "{}"),
        )
        api.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 200, seq = 5, deleted = true)),
        )
        repo.pullAll()
        assertNull(store.playlists["a"])
        assertTrue(store.tombs["a"]!!.pushed)
        assertEquals(200L, store.tombs["a"]!!.deletedAt)
    }

    @Test
    fun `④ 本地删单 → push 只含 playlist 墓碑与 lib-index（白名单外 doc 不推）`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("a", "A", null, 1, updatedAt = 100, deleted = false, rawJson = "{}"),
        )
        store.upsertPlaylist(
            SyncedPlaylistEntity("b", "B", null, 2, updatedAt = 200, deleted = false, rawJson = "{}"),
        )
        store.upsertKv(
            SyncedKvEntity("lib:index", "{\"order\":[\"a\",\"b\"]}", 100, deleted = false),
        )
        // 探测键用白名单外 doc（非脏）：doc: 键面收窄后此断言专指「非白名单不推」
        store.upsertKv(
            SyncedKvEntity("doc:meowsync-theme", "\"dark\"", 100, deleted = false),
        )

        repo.deleteSyncedPlaylist("a")
        scope.testScheduler.advanceUntilIdle()   // 防抖汇聚后的自动 push
        // pushPending 可能被 requestPush 触发了一次；显式再推一次必须为空（已清干净）
        repo.pushPending()

        val sent = api.pushedBodies.flatMap { it.changes }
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
        // 白名单外/非脏 doc 不推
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
        api.pushResponder = {
            SyncPushResponse(
                code = 200,
                applied = emptyList(),
                conflicts = listOf(
                    PushConflict(
                        key = "playlist:a",
                        item = SyncItem(
                            key = "playlist:a",
                            value = buildJsonObject { put("id", "a"); put("name", "远端新") },
                            updatedAt = 300,
                            deleted = false,
                            seq = 9,
                        ),
                    ),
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
        api.pushResponder = {
            SyncPushResponse(code = 200, applied = listOf("playlist:a"))
        }
        repo.pushPending()
        assertTrue(store.tombs["a"]!!.pushed)
    }

    @Test
    fun `⑤c rejected 记日志不留静默重试`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        api.pushResponder = {
            SyncPushResponse(
                code = 200,
                rejected = listOf(RejectedItem(key = "playlist:a", reason = "future-timestamp")),
            )
        }
        repo.pushPending()
        assertTrue(logs.any { it.contains("playlist:a") })
        assertFalse(store.tombs["a"]!!.pushed)   // 未 applied → 仍是未推态（后续正常 flush 带上）
    }

    @Test
    fun `⑤d SyncPushResponse 实线 JSON decode（applied 串数组+conflicts 嵌套+rejected）`() {
        val resp = json.decodeFromString(
            SyncPushResponse.serializer(),
            """
            {"code":200,
             "applied":["playlist:a","lib:index"],
             "conflicts":[{"key":"playlist:b","item":{"key":"playlist:b",
                 "value":{"id":"b","name":"srv"},"updatedAt":5,"deleted":false,"seq":7}}],
             "rejected":[{"key":"doc:x","reason":"bad-key"}]}
            """.trimIndent(),
        )
        assertEquals(listOf("playlist:a", "lib:index"), resp.applied)
        assertEquals("playlist:b", resp.conflicts[0].key)
        assertEquals("playlist:b", resp.conflicts[0].item.key)
        assertEquals(7L, resp.conflicts[0].item.seq)
        assertEquals("doc:x", resp.rejected[0].key)
    }

    @Test
    fun `⑥ reset=true 清表后按全量应用`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("stale", "旧", null, 1, updatedAt = 1, deleted = false, rawJson = "{}"),
        )
        store.upsertKv(SyncedKvEntity("doc:old", "\"x\"", 1, deleted = false))
        store.putSince(999_999)   // 越顶水位（服务端 seq 重启场景）
        api.pullPages += SyncPullResponse(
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
    fun `⑥b reset 保留 playlist_tombstone 与 localDirty 行（未推变更不丢）`() = runTest {
        // 本端已删未推的墓碑 + 标脏 lib:index——Web plTomb 跨 reset 留存同口径：
        // 全量页里服务端仍下发「已删」歌单时，墓碑防复活 + 续推收口
        store.putTombstone(PlaylistTombstoneEntity("gone", deletedAt = 50, pushed = false))
        store.upsertKv(
            SyncedKvEntity("lib:index", "{\"order\":[]}", 100, deleted = false, localDirty = true),
        )
        store.upsertKv(SyncedKvEntity("doc:old", "\"x\"", 1, deleted = false, localDirty = false))
        api.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(
                playlistItem("gone", updatedAt = 40, seq = 1),   // 滞后于墓碑戳 → 应被拒收
                playlistItem("fresh", updatedAt = 10, seq = 2),
            ),
            reset = true,
        )
        repo.pullAll()
        assertNull(store.playlists["gone"])          // 墓碑防复活
        assertFalse(store.tombs["gone"]!!.pushed)    // 留存且续标回推
        assertTrue(store.kvs["lib:index"]!!.localDirty)  // 待推行未丢
        assertNull(store.kvs["doc:old"])             // 干净行被清
        assertEquals(setOf("fresh"), store.playlists.keys)
        assertEquals(2L, store.since())
        // 留存墓碑 + 脏 lib:index → pull 尾自动排 push（已在 pullAll 内触发）
    }

    @Test
    fun `⑥c reset 保留 localDirty playlist 行、clean 行清除`() = runTest {
        // clearSyncTables→clearPristine 语义变更点：未推 playlist 变更跨 reset 留存，
        // 否则水位越顶自愈会把本地 put 知识清掉（kv/墓碑跨 reset 留存同口径）
        store.upsertPlaylist(
            SyncedPlaylistEntity(
                "dirty", "脏", null, 1,
                updatedAt = 10, deleted = false, rawJson = "{}", localDirty = true,
            ),
        )
        store.upsertPlaylist(
            SyncedPlaylistEntity("clean", "净", null, 1, updatedAt = 10, deleted = false, rawJson = "{}"),
        )
        api.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("fresh", 10, seq = 1)),
            reset = true,
        )
        repo.pullAll()
        assertEquals(setOf("dirty", "fresh"), store.playlists.keys)
        assertTrue(store.playlists["dirty"]!!.localDirty)   // 待推行未丢
        assertNull(store.playlists["clean"])                // 干净行被清
    }

    @Test
    fun `⑦ 墓碑拒收滞后复活：远端旧值不进库且墓碑重标回推`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 200, pushed = true))
        api.pullPages += SyncPullResponse(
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
        api.pullPages += SyncPullResponse(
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
        api.pullPages += SyncPullResponse(
            code = 200,
            items = listOf(playlistItem("a", updatedAt = 100, seq = 3)),
        )
        repo.pullAll()
        scope.testScheduler.advanceUntilIdle()
        assertTrue(api.pushedBodies.isNotEmpty())
        assertTrue(store.tombs["a"]!!.pushed)
    }

    @Test
    fun `非法 since 存量防呆（负数归零）`() = runTest {
        store.putMeta(SyncMetaDao.KEY_SINCE, "-5")
        api.pullPages += SyncPullResponse(code = 200)
        repo.pullAll()
        assertEquals(listOf(0L), api.pullSinceLog)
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

    // ── 排程回归 ────────────────────────────────────────────────

    @Test
    fun `start() 首拉由 connectivity 初值驱动——不重复拉取`() = runTest {
        api.pullPages += SyncPullResponse(code = 200)
        repo.start()
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf(0L), api.pullSinceLog)   // 恰好一次（旧实现显式 launch+流初值=2 次）
    }

    @Test
    fun `start() 离线初值不拉；回网沿补拉`() = runTest {
        connectivity.onlineFlow.value = false
        repo.start()
        scope.testScheduler.advanceUntilIdle()
        assertTrue(api.pullSinceLog.isEmpty())       // 离线不空打
        connectivity.onlineFlow.value = true
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf(0L), api.pullSinceLog)
    }

    @Test
    fun `pull 退避链自摘：连败续排直到成功（不自抑制）`() = runTest {
        repo.pullRetryMs = 1_000
        repeat(2) { api.pullPages += SyncPullResponse(code = 500) }
        api.pullPages += SyncPullResponse(code = 200, items = listOf(playlistItem("a", 10, seq = 1)))
        repo.start()
        scope.testScheduler.runCurrent()             // 首拉 500 → 排 1s 退避（未到点不拉）
        assertEquals(1, api.pullSinceLog.size)
        scope.testScheduler.advanceTimeBy(1_000)     // 第 2 拉仍 500 → 退避 job 自身须能再排
        scope.testScheduler.runCurrent()
        assertEquals(2, api.pullSinceLog.size)
        scope.testScheduler.advanceTimeBy(1_000)     // 第 3 拉成功——链条未断
        scope.testScheduler.runCurrent()
        assertEquals(3, api.pullSinceLog.size)
        assertEquals(1L, store.since())
    }

    @Test
    fun `oversized UTF-8 value stays dirty without spinning and recovers after edits`() = runTest {
        val keys = PlaylistCacheRepository.PUSHABLE_DOC_KEYS.toList()
        val large = keys[0]
        val valid = keys[1]
        val atLimit = "界".repeat((SyncRepository.MAX_VALUE_BYTES - 2) / 3) +
            "a".repeat((SyncRepository.MAX_VALUE_BYTES - 2) % 3)
        repo.pushBatchSize = 1
        repo.updatePushableDoc(large) { atLimit + "a" }
        scope.testScheduler.advanceTimeBy(SyncRepository.DEBOUNCE_MS * 10)
        scope.testScheduler.runCurrent()
        assertTrue(api.pushedBodies.isEmpty())
        assertTrue(store.kv(large)!!.localDirty)
        assertNull(store.metas[SyncMetaDao.KEY_LAST_PUSH_AT])
        assertEquals(SyncRepository.LocalPushBlock.TOO_LARGE, repo.localPushBlocks.value[large])
        assertEquals(1, logs.count { it.contains(large) })

        repo.updatePushableDoc(valid) { atLimit }
        scope.testScheduler.advanceTimeBy(SyncRepository.DEBOUNCE_MS * 10)
        scope.testScheduler.runCurrent()
        assertEquals(listOf(valid), api.pushedBodies.flatMap { it.changes.map { change -> change.key } })
        assertTrue(store.kv(large)!!.localDirty)
        assertFalse(store.kv(valid)!!.localDirty)
        assertEquals(1, logs.count { it.contains(large) })

        repo.updatePushableDoc(large) { "[]" }
        scope.testScheduler.advanceTimeBy(SyncRepository.DEBOUNCE_MS * 10)
        scope.testScheduler.runCurrent()
        assertEquals(large, api.pushedBodies.last().changes.single().key)
        assertFalse(store.kv(large)!!.localDirty)
        assertTrue(repo.localPushBlocks.value.isEmpty())
    }

    @Test
    fun `startup gate suppresses automatic work until recovery opens it`() = runTest {
        val gated = SyncRepository(api, store, SyncApplier(), json, connectivity, scope)
        gated.start()
        gated.updatePushableDoc(PlaylistCacheRepository.PUSHABLE_DOC_KEYS.first()) { "[]" }
        scope.testScheduler.advanceTimeBy(SyncRepository.DEBOUNCE_MS * 10)
        scope.testScheduler.runCurrent()
        assertTrue(api.pullSinceLog.isEmpty())
        assertTrue(api.pushedBodies.isEmpty())
        gated.withSyncLock { gated.setServerReadyLocked(true) }
        scope.testScheduler.runCurrent()
        assertEquals(listOf(0L), api.pullSinceLog)
        assertEquals(1, api.pushedBodies.size)
    }

    @Test
    fun `history sampled on the previous deployment cannot be persisted after cutover`() = runTest {
        val previous = repo.localWriteDeployment
        repo.withSyncLock {
            repo.setServerReadyLocked(false)
            repo.setServerReadyLocked(true)
        }
        val key = PlaylistCacheRepository.PUSHABLE_DOC_KEYS.first()
        try {
            repo.updatePushableDoc(key, previous) { "[]" }
            org.junit.Assert.fail("expected stale deployment write to be rejected")
        } catch (_: IOException) {
            assertNull(store.kv(key))
        }
    }

    @Test
    fun `background rejected tombstone stays pending without immediate resends`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        api.pushResponder = { SyncPushResponse(code = 200, rejected = listOf(RejectedItem("playlist:a", "future"))) }
        repo.requestPush()
        scope.testScheduler.advanceTimeBy(SyncRepository.DEBOUNCE_MS * 10)
        scope.testScheduler.runCurrent()
        assertEquals(1, api.pushedBodies.size)
        assertFalse(store.tombs.getValue("a").pushed)
    }

    @Test
    fun `push job 在途窗内新写的 pending 收尾续排（不漏推）`() = runTest {
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        var calls = 0
        api.pushResponder = { req ->
            calls++
            if (calls == 1) {
                // 第一趟 push 在途期间本地又删了一单——模拟 job 执行窗口写入
                store.putTombstone(PlaylistTombstoneEntity("b", deletedAt = 200, pushed = false))
            }
            SyncPushResponse(code = 200, applied = req.changes.map { it.key })
        }
        repo.requestPush()
        scope.testScheduler.advanceUntilIdle()
        assertEquals(2, calls)                        // 收尾复查补推了 b
        assertEquals("playlist:a", api.pushedBodies[0].changes[0].key)
        assertEquals("playlist:b", api.pushedBodies[1].changes[0].key)
        assertTrue(store.tombs["b"]!!.pushed)
    }

    @Test
    fun `push 按批切块：墓碑洪峰不撞 MAX_CHANGES 永败`() = runTest {
        repo.pushBatchSize = 3
        repeat(7) { i ->
            store.putTombstone(PlaylistTombstoneEntity("p$i", deletedAt = 100L + i, pushed = false))
        }
        repo.pushPending()
        assertEquals(listOf(3, 3, 1), api.pushedBodies.map { it.changes.size })
        assertTrue(api.pushedBodies.size == 3)
        assertTrue(store.unpushedTombstones().isEmpty())
        assertEquals(7, store.tombs.values.count { it.pushed })
    }

    @Test
    fun `push 中途失败：已应用批收口、未走到的块留下趟`() = runTest {
        repo.pushBatchSize = 2
        repeat(5) { i ->
            store.putTombstone(PlaylistTombstoneEntity("p$i", deletedAt = 100L + i, pushed = false))
        }
        var calls = 0
        api.pushResponder = { req ->
            calls++
            if (calls == 2) throw RuntimeException("boom")   // 第二批挂掉
            SyncPushResponse(code = 200, applied = req.changes.map { it.key })
        }
        try {
            repo.pushPending()
        } catch (_: RuntimeException) {
        }
        assertEquals(2, api.pushedBodies.size)            // 只发出 2 批
        assertEquals(2, store.tombs.values.count { it.pushed })   // 批1 已收口
        assertEquals(3, store.unpushedTombstones().size)  // 批2/3 未应用：留待续推
    }

    @Test
    fun `pull 分页循环总时限：挂起页按 pullAllTimeoutMs 收敛并释锁`() = runTest {
        repo.pullAllTimeoutMs = 1_000
        api.pullHook = { delay(60_000) }             // 页请求挂 60s——超总时限 1s
        try {
            repo.pullAll()
            org.junit.Assert.fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("timed out"))
        }
        // 总时限翻译为业务 IOException——非 CE 吞帧；锁已释放可再进
        api.pullHook = {}
        api.pullPages += SyncPullResponse(code = 200, items = listOf(playlistItem("a", 10, seq = 1)))
        repo.pullAll()
        assertEquals(1L, store.since())
        assertEquals(setOf("a"), store.playlists.keys)
    }

    @Test
    fun `syncSafely 内 pull 超时按失败计——退避补拉链不断`() = runTest {
        repo.pullAllTimeoutMs = 1_000
        repo.pullRetryMs = 2_000
        var calls = 0
        api.pullHook = {
            calls++
            if (calls == 1) delay(60_000)            // 仅首趟挂——超时后排退避
        }
        api.pullPages += SyncPullResponse(code = 200, items = listOf(playlistItem("a", 10, seq = 1)))
        repo.start()
        scope.testScheduler.runCurrent()             // 首拉发起即挂起
        scope.testScheduler.advanceTimeBy(1_500)     // 超总时限 → 按失败排 2s 退避
        scope.testScheduler.runCurrent()
        scope.testScheduler.advanceTimeBy(2_000)     // 退避到点 → 重拉成功
        scope.testScheduler.runCurrent()
        assertEquals(2, calls)
        assertEquals(1L, store.since())
    }

    @Test
    fun `回网边沿不被在途 sync 吞掉——collect 内 launch 子协程等锁`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        api.pullHook = {
            calls++
            if (calls == 1) gate.await()             // 首趟挂死持锁
        }
        api.pullPages += SyncPullResponse(code = 200, items = listOf(playlistItem("a", 10, seq = 1)))
        connectivity.onlineFlow.value = true
        repo.start()
        scope.testScheduler.runCurrent()             // 首趟 syncSafely 持锁挂起
        connectivity.onlineFlow.value = false
        scope.testScheduler.runCurrent()
        connectivity.onlineFlow.value = true         // 恢复沿：collect 若仍堵在
        scope.testScheduler.runCurrent()             // syncSafely 直跑上，本帧与
        // distinct 上帧(true)同值被 distinct 滤掉→恢复沿丢；launch 后逐帧入队
        gate.complete(Unit)
        scope.testScheduler.advanceUntilIdle()
        assertTrue("恢复沿应再起一趟 sync", calls >= 2)
        assertEquals(1L, store.since())
    }

    @Test
    fun `syncSafely 内 push 失败转退避链（与 pull 对称）`() = runTest {
        repo.pushDebounceMs = 500
        repo.retryBaseMs = 100
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        var calls = 0
        api.pushResponder = { req ->
            calls++
            if (calls == 1) throw RuntimeException("push boom")
            SyncPushResponse(code = 200, applied = req.changes.map { it.key })
        }
        api.pullPages += SyncPullResponse(code = 200)    // pull 成功
        repo.start()
        scope.testScheduler.runCurrent()                 // syncSafely: pull ok, push 抛 → 排退避
        assertEquals(1, calls)
        scope.testScheduler.advanceUntilIdle()           // 防抖+退避窗内重推成功
        assertTrue(calls >= 2)
        assertTrue(store.tombs["a"]!!.pushed)
    }

    @Test
    fun `换服显式关闸后拒绝一切本地写库`() = runTest {
        val gatedRepo = SyncRepository(
            api = api,
            store = store,
            applier = SyncApplier(),
            json = JsonUtil.json,
            connectivity = connectivity,
            appScope = scope,
            initiallyReady = false,
        )
        gatedRepo.withSyncLock { gatedRepo.setServerReadyLocked(false) }
        val deleteErr = runCatching { gatedRepo.deleteSyncedPlaylist("p1") }.exceptionOrNull()
        assertTrue("deleteSyncedPlaylist 应拒绝关闸态写", deleteErr is IOException)
        val docErr = runCatching {
            gatedRepo.updatePushableDoc(PlaylistCacheRepository.PUSHABLE_DOC_KEYS.first()) { "[]" }
        }.exceptionOrNull()
        assertTrue("updatePushableDoc 应拒绝关闸态写", docErr is IOException)
        assertTrue(store.tombs.isEmpty())
        assertTrue(store.kvs.isEmpty())
    }

    @Test
    fun `withSyncLock 主动取消挂起中的后台同步不阻塞换服`() = scope.runTest {
        val started = CompletableDeferred<Unit>()
        api.pullHook = {
            started.complete(Unit)
            delay(60_000)
        }
        repo.onForeground()
        runCurrent()
        started.await()
        var entered = false
        val startTime = testScheduler.currentTime
        repo.withSyncLock(cancelBackground = true) { entered = true }
        assertTrue(entered)
        assertEquals(startTime, testScheduler.currentTime)
    }

    @Test
    fun `withSyncLock 默认不取消在途防抖 pushJob`() = scope.runTest {
        repo.pushDebounceMs = 500L
        store.upsertPlaylist(playlistItem("p1", 100L, 0L).let {
            SyncedPlaylistEntity("p1", "P1", null, 0, 100L, false, """{"id":"p1","name":"P1"}""", localDirty = true)
        })
        repo.requestPush()
        runCurrent()
        // 模拟 setSyncReady(true) 默认不取消后台排程
        repo.withSyncLock { }
        testScheduler.advanceTimeBy(600L)
        testScheduler.runCurrent()
        assertEquals(1, api.pushedBodies.size)
    }
}
