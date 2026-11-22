package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.SyncItem
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §12.1 白名单 doc 推送面测试：
 * - `pushPendingLocked` 含 dirty 白名单 doc + value 是 `JsonPrimitive` 串（非数组）；
 *   推送 updatedAt = 行存戳（写时刻），非发送时刻（离线延迟推送不冒新戳）；
 * - `applied` 回包对 doc key 统一清脏；非白名单脏行不推且不致空转；
 * - `SyncApplier.applyKvItem` 本地赢：白名单 doc 重标 dirty、非白名单不标；
 * - `updatePushableDoc` 锁内读改写 + 同值 transform 不 upsert + 白名单外 require 硬拒。
 */
class SyncDocPushTest {

    private val json = JsonUtil.json
    private lateinit var store: FakeSyncStore
    private lateinit var api: FakeSyncApi
    private lateinit var applier: SyncApplier
    private lateinit var repo: SyncRepository
    private lateinit var scope: TestScope
    private var now = 1_700_000_000_000L
    private val logs = mutableListOf<String>()

    private val docPlay = PlaylistCacheRepository.PUSHABLE_DOC_KEYS.first()
    private val docPlist = PlaylistCacheRepository.PUSHABLE_DOC_KEYS.last()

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

    @Test
    fun `dirty 白名单 doc 推送：value 是 JsonPrimitive 串（非数组）+ applied 清脏`() = runTest {
        val raw = "[{\"id\":\"1\",\"name\":\"A\"}]"
        store.upsertKv(SyncedKvEntity(docPlay, raw, 100, deleted = false, localDirty = true))
        store.upsertKv(
            SyncedKvEntity("lib:index", "{\"order\":[]}", 100, deleted = false, localDirty = true),
        )

        repo.pushPending()

        val sent = api.pushedBodies.flatMap { it.changes }
        val docChange = sent.single { it.key == docPlay }
        // wire 形 = JSON 字符串原语：包一层串，不是解析后的 JsonArray
        val v = docChange.value as? JsonPrimitive
        assertTrue(v != null && v.isString)
        assertEquals(raw, v!!.content)
        assertFalse(docChange.deleted)
        // 推送戳=行存写时刻（种入 100），非发送时刻 now
        assertEquals(100, docChange.updatedAt)
        // lib:index 仍是对象值，推送戳同样取行存戳
        val libChange = sent.single { it.key == "lib:index" }
        assertTrue(libChange.value is kotlinx.serialization.json.JsonObject)
        assertEquals(100, libChange.updatedAt)
        // applied 回包对两键统一清脏
        assertFalse(store.kvs[docPlay]!!.localDirty)
        assertFalse(store.kvs["lib:index"]!!.localDirty)
    }

    @Test
    fun `白名单外 doc 脏行不推不清脏、不致 requestPush 空转`() = runTest {
        store.upsertKv(
            SyncedKvEntity("doc:meowsync-theme", "\"dark\"", 100, deleted = false, localDirty = true),
        )
        repo.pushPending()
        scope.testScheduler.advanceUntilIdle()
        assertTrue(api.pushedBodies.flatMap { it.changes }.none { it.key == "doc:meowsync-theme" })
        assertTrue(store.kvs["doc:meowsync-theme"]!!.localDirty)   // 非白名单行不推不清脏
        assertTrue(logs.any { it.contains("doc:meowsync-theme") }) // 剔出留痕
        // 收尾复查不误判 pending——非白名单脏行不算可推项（不会自激重推）
        assertTrue(api.pushedBodies.isEmpty())
    }

    @Test
    fun `白名单 doc 墓碑行可推`() = runTest {
        store.upsertKv(SyncedKvEntity(docPlay, null, 100, deleted = true, localDirty = true))
        repo.pushPending()
        val ch = api.pushedBodies.flatMap { it.changes }.single { it.key == docPlay }
        assertTrue(ch.deleted)
        assertNull(ch.value)
        assertFalse(store.kvs[docPlay]!!.localDirty)
    }

    @Test
    fun `applyKvItem 本地赢：白名单 doc 重标 dirty，非白名单不标`() = runTest {
        store.upsertKv(SyncedKvEntity(docPlay, "[new]", 500, deleted = false))
        store.upsertKv(SyncedKvEntity(docPlist, "[new]", 500, deleted = false))
        store.upsertKv(SyncedKvEntity("doc:meowsync-theme", "\"new\"", 500, deleted = false))
        store.upsertKv(SyncedKvEntity("lib:index", "{\"order\":[]}", 500, deleted = false))

        // 远端旧值回推（updatedAt 小 → 本地赢）
        applier.applyItem(store, SyncItem(docPlay, JsonPrimitive("[old]"), updatedAt = 100, seq = 1))
        applier.applyItem(store, SyncItem(docPlist, JsonPrimitive("[old]"), updatedAt = 100, seq = 2))
        applier.applyItem(store, SyncItem("doc:meowsync-theme", JsonPrimitive("\"old\""), updatedAt = 100, seq = 3))
        applier.applyItem(
            store,
            SyncItem("lib:index", kotlinx.serialization.json.buildJsonObject { }, updatedAt = 100, seq = 4),
        )

        assertTrue(store.kvs[docPlay]!!.localDirty)      // 白名单 → 回推收敛
        assertTrue(store.kvs[docPlist]!!.localDirty)
        assertTrue(store.kvs["lib:index"]!!.localDirty)  // 既有语义
        assertFalse(store.kvs["doc:meowsync-theme"]!!.localDirty) // 非白名单仅留存
        // 本地值未被远端旧值覆盖
        assertEquals("[new]", store.kvs[docPlay]!!.valueJson)
    }

    @Test
    fun `applyKvItem 远端赢：整文档采纳 + 清脏（含本地已脏行）`() = runTest {
        store.upsertKv(SyncedKvEntity(docPlay, "[local]", 100, deleted = false, localDirty = true))
        applier.applyItem(store, SyncItem(docPlay, JsonPrimitive("[remote]"), updatedAt = 500, seq = 9))
        assertEquals("[remote]", store.kvs[docPlay]!!.valueJson)  // 字符串原语解包存原文
        assertFalse(store.kvs[docPlay]!!.localDirty)
    }

    @Test
    fun `updatePushableDoc：锁内读改写落 dirty 行并触发推送`() = runTest {
        store.upsertKv(SyncedKvEntity(docPlay, "[{\"id\":\"1\"}]", 50, deleted = false))
        repo.updatePushableDoc(docPlay) { cur ->
            assertEquals("[{\"id\":\"1\"}]", cur)
            "[{\"id\":\"2\"},{\"id\":\"1\"}]"
        }
        val kv = store.kvs[docPlay]!!
        assertTrue(kv.localDirty && !kv.deleted)
        assertEquals("[{\"id\":\"2\"},{\"id\":\"1\"}]", kv.valueJson)
        assertEquals(now, kv.updatedAt)

        scope.testScheduler.advanceUntilIdle()   // 1.5s 防抖后 push
        val sent = api.pushedBodies.flatMap { it.changes }
        val ch = sent.single { it.key == docPlay }
        val chValue = ch.value as? JsonPrimitive
        assertTrue(chValue != null && chValue.isString)
        assertFalse(store.kvs[docPlay]!!.localDirty)
    }

    @Test
    fun `updatePushableDoc：白名单外键 require 硬拒`() = runTest {
        var threw = false
        try {
            repo.updatePushableDoc("doc:meowsync-theme") { "x" }
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertNull(store.kvs["doc:meowsync-theme"])
        assertTrue(api.pushedBodies.isEmpty())
    }

    @Test
    fun `推送戳=行存戳：离线延迟推送时发送时钟已前进仍带旧写戳`() = runTest {
        val writtenAt = 100L
        store.upsertKv(
            SyncedKvEntity(docPlay, "[{\"id\":\"1\"}]", writtenAt, deleted = false, localDirty = true),
        )
        // 发送时刻前进（离线/退避后补推）——wire 上应是写时刻存戳而非 now
        now += 60_000
        repo.pushPending()
        val ch = api.pushedBodies.flatMap { it.changes }.single { it.key == docPlay }
        assertEquals(writtenAt, ch.updatedAt)
    }

    @Test
    fun `updatePushableDoc 同值 transform：不 upsert 不标脏不 requestPush`() = runTest {
        store.upsertKv(
            SyncedKvEntity(docPlay, "[{\"id\":\"1\"}]", 50, deleted = false, localDirty = false),
        )
        repo.updatePushableDoc(docPlay) { cur -> cur!! }   // 原样返回=同值覆写
        val kv = store.kvs[docPlay]!!
        assertFalse(kv.localDirty)                        // 不标脏
        assertEquals(50, kv.updatedAt)                    // 行未被覆写
        scope.testScheduler.advanceUntilIdle()
        assertTrue(api.pushedBodies.isEmpty())            // 不触发推送
    }

    @Test
    fun `deleted 行读改写：墓碑底按 null 原文交 transform`() = runTest {
        store.upsertKv(SyncedKvEntity(docPlay, null, 100, deleted = true))
        repo.updatePushableDoc(docPlay) { cur ->
            assertNull(cur)
            "[]"
        }
        assertNotNull(store.kvs[docPlay]!!.valueJson)
        assertFalse(store.kvs[docPlay]!!.deleted)
    }
}
