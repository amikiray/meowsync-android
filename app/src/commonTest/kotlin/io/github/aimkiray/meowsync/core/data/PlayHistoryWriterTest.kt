package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.FakeQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.playback.testSettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.history.HistoryDocCodec
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `PlayHistoryWriter` 集成面测试（真实 QueueManager+SyncRepository + 内存 fake 持久层）：
 * - 起播（id 变化且 isPlaying）→ play-history slimTrack + playlist-history 落 dirty 行；
 * - pause/resume 同 id 不重记；换曲 prepend；
 * - 同曲换歌单源 → playlist-history 重记新歌单（独立闸），play-history doc 不动；
 * - `current==null` 沿（clearAll/换服清库）清两闸 → 同曲同源重播仍重记；
 * - synced_playlist 活行解析 cover/trackCount，未入库单记 stub，不可入库 id 跳过；
 * - doc 行防抖后回推（wire 形 = JsonPrimitive 串）。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayHistoryWriterTest {

    private val json = JsonUtil.json
    private lateinit var store: FakeSyncStore
    private lateinit var api: FakeSyncApi
    private lateinit var repo: SyncRepository
    private lateinit var scope: TestScope
    private lateinit var qm: QueueManager
    private lateinit var player: FakeQueuePlayer
    private lateinit var writer: PlayHistoryWriter
    private var now = 1_700_000_000_000L
    private val logs = mutableListOf<String>()

    private fun track(id: String) = Track(id = id, name = "song-$id")
    private fun plSource(id: String?, name: String = "测试歌单") =
        QueueSource(QueueItemSourceType.PLAYLIST, id, name)

    @BeforeTest
    fun setUp() {
        store = FakeSyncStore()
        api = FakeSyncApi()
        val applier = SyncApplier().apply { clock = { now } }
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
        qm = QueueManager(FakeQueueSnapshotDao(), json, TrackRegistry(), testSettingsRepository(), scope)
        player = FakeQueuePlayer()
        qm.attachPlayer(player)
        writer = PlayHistoryWriter(
            queueManager = qm,
            sync = repo,
            store = store,
            json = json,
            appScope = scope,
        )
        writer.log = { logs += it }
        writer.start()
    }

    @Test
    fun `起播写 play-history（slimTrack）与 playlist-history（活行解析）并回推`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("243816", "我喜欢的音乐", "http://c/1.jpg", 10, 1, false, "{}"),
        )
        qm.playQueue(
            listOf(track("1"), track("2")), startIndex = 0,
            source = plSource("lib_243816", "我喜欢的音乐"),
        )
        scope.testScheduler.advanceUntilIdle()

        // advanceUntilIdle 已跑完防抖 push——applied 清脏后 localDirty=false
        val kv = store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]
        assertNotNull(kv)
        assertFalse(kv!!.deleted)
        assertEquals(listOf("1"), HistoryDocCodec.tracks(kv.valueJson, json).map { it.id })

        val plKv = store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY]
        assertNotNull(plKv)
        assertEquals(
            listOf(HistoryDocCodec.PlaylistEntry("243816", "我喜欢的音乐", "http://c/1.jpg", 10)),
            HistoryDocCodec.playlists(plKv!!.valueJson, json),
        )

        // 防抖回推：doc value 是 JsonPrimitive 串，applied 清脏
        val sent = api.pushedBodies.flatMap { it.changes }
        val doc = sent.single { it.key == HistoryDocCodec.DOC_PLAY_HISTORY }
        val docValue = doc.value as? JsonPrimitive
        assertTrue(docValue != null && docValue.isString)
        assertFalse(store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.localDirty)
        assertFalse(store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY]!!.localDirty)
    }

    @Test
    fun `id 变化才记：pause-resume 同 id 不重记、playAt 新曲 prepend`() = runTest {
        qm.playQueue(listOf(track("1"), track("2")), 0, plSource("lib_100"))
        scope.testScheduler.advanceUntilIdle()
        val firstAt = store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.updatedAt

        // pause → resume 同曲：不重记（updatedAt 不动为重写探针）
        now += 10_000
        qm.pause()
        qm.play()
        scope.testScheduler.advanceUntilIdle()
        assertEquals(firstAt, store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.updatedAt)
        assertEquals(
            listOf("1"),
            HistoryDocCodec.tracks(store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.valueJson, json)
                .map { it.id },
        )

        // 换曲 → prepend 新条
        now += 10_000
        qm.playAt(1)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("2", "1"),
            HistoryDocCodec.tracks(store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.valueJson, json)
                .map { it.id },
        )
    }

    @Test
    fun `同曲换歌单源：playlist-history 记新源置顶，play-history doc 不动`() = runTest {
        store.upsertPlaylist(
            SyncedPlaylistEntity("100", "歌单A", "http://c/a.jpg", 3, 1, false, "{}"),
        )
        store.upsertPlaylist(
            SyncedPlaylistEntity("200", "歌单B", "http://c/b.jpg", 5, 1, false, "{}"),
        )
        qm.playQueue(listOf(track("1")), 0, plSource("lib_100", "歌单A"))
        scope.testScheduler.advanceUntilIdle()
        val playDocAt = store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.updatedAt
        assertEquals(
            listOf("100"),
            HistoryDocCodec.playlists(
                store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY]!!.valueJson, json,
            ).map { it.id },
        )

        // 换歌单源不换曲：曲 id 闸不动，playlist 闸捕到源变化 → 新歌单置顶
        now += 10_000
        qm.playQueue(listOf(track("1")), 0, plSource("lib_200", "歌单B"))
        scope.testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("200", "100"),
            HistoryDocCodec.playlists(
                store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY]!!.valueJson, json,
            ).map { it.id },
        )
        // play-history：同曲不重记（dedup 同值）→ doc 行未覆写
        assertEquals(playDocAt, store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.updatedAt)
        assertEquals(
            listOf("1"),
            HistoryDocCodec.tracks(
                store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.valueJson, json,
            ).map { it.id },
        )
    }

    @Test
    fun `current 为 null 沿清闸：换服清库后同曲同源重播仍重记`() = runTest {
        qm.playQueue(listOf(track("1")), 0, plSource("lib_100"))
        scope.testScheduler.advanceUntilIdle()
        assertNotNull(store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY])
        assertNotNull(store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY])

        // 换服对应面：清同步表（doc 行消失）+ 清队列（current==null 沿发）
        store.kvs.clear()
        qm.clearAll()
        scope.testScheduler.advanceUntilIdle()

        qm.playQueue(listOf(track("1")), 0, plSource("lib_100"))
        scope.testScheduler.advanceUntilIdle()
        // 两闸已清 → 同曲同源重播仍重记（旧实现曲 id 闸不重置会吞掉本次）
        assertEquals(
            listOf("1"),
            HistoryDocCodec.tracks(
                store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.valueJson, json,
            ).map { it.id },
        )
        assertEquals(
            listOf("100"),
            HistoryDocCodec.playlists(
                store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY]!!.valueJson, json,
            ).map { it.id },
        )
    }

    @Test
    // K/N 测试名禁 `",{}` 字符——stub 条目形态以全角括号转写（原 {id,name}）
    fun `未入库歌单记 stub（id，name）；不可入库 id 跳过`() = runTest {
        // nc_ 远端未入库单 → stub（Web「播即收藏」对应面）
        qm.playQueue(listOf(track("1")), 0, plSource("nc_999", "搜索单"))
        scope.testScheduler.advanceUntilIdle()
        assertEquals(
            listOf(HistoryDocCodec.PlaylistEntry("999", "搜索单", null, null)),
            HistoryDocCodec.playlists(
                store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY]!!.valueJson,
                json,
            ),
        )

        // single_song_ 分享壳 → 不记（play-history 照记新曲）
        store.kvs.remove(HistoryDocCodec.DOC_PLAYLIST_HISTORY)
        qm.playQueue(listOf(track("2")), 0, plSource("lib_single_song_9", "分享"))
        scope.testScheduler.advanceUntilIdle()
        assertNull(store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY])
        assertEquals(
            listOf("2", "1"),   // 新曲 prepend 到既有 doc
            HistoryDocCodec.tracks(store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.valueJson, json)
                .map { it.id },
        )
    }

    @Test
    fun `同 id 封面水合回填后重记 - 裸 slim 条目原位愈合`() = runTest {
        qm.playQueue(listOf(track("1")), 0, plSource("lib_100"))
        scope.testScheduler.advanceUntilIdle()
        // 首记为裸 slim 条（无封面字段——下载 stub/旧历史形态）
        assertNull(
            HistoryDocCodec.tracks(
                store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.valueJson, json,
            ).first().albumOrNull?.picUrl,
        )
        val firstAt = store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!.updatedAt

        // 水合同款操作面：QueueManager.updateTrack 同 id 就地回填封面元数据
        now += 10_000
        qm.updateTrack(
            track("1").copy(
                al = buildJsonObject { put("picUrl", "http://p.jpg") },
            ),
        )
        scope.testScheduler.advanceUntilIdle()

        // 封面闸捕到「无→有」跃迁 → 重记覆盖裸条
        val kv = store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY]!!
        assertTrue(kv.updatedAt > firstAt)
        assertEquals(
            "http://p.jpg",
            HistoryDocCodec.tracks(kv.valueJson, json).first().albumOrNull?.picUrl,
        )
    }

    @Test
    fun `非 PLAYLIST 来源不记歌单历史`() = runTest {
        qm.playQueue(
            listOf(track("1")), 0,
            QueueSource(QueueItemSourceType.SEARCH, null, "搜索：结果"),
        )
        scope.testScheduler.advanceUntilIdle()
        assertNotNull(store.kvs[HistoryDocCodec.DOC_PLAY_HISTORY])
        assertNull(store.kvs[HistoryDocCodec.DOC_PLAYLIST_HISTORY])
    }

    @Test
    fun `playlistHistoryId 映射：lib 裸 id、nc 数字、srv 透传；不可入库形态跳过`() {
        assertEquals("243816", writer.playlistHistoryId("lib_243816"))
        assertEquals("local_pl_yt_x", writer.playlistHistoryId("lib_local_pl_yt_x"))
        assertEquals("saved_queue_9", writer.playlistHistoryId("lib_saved_queue_9"))
        assertEquals("243816", writer.playlistHistoryId("nc_243816"))
        assertEquals("srv_5", writer.playlistHistoryId("srv_5"))
        assertEquals("243816", writer.playlistHistoryId("243816"))
        assertEquals("local_pl_1", writer.playlistHistoryId("local_pl_1"))

        assertNull(writer.playlistHistoryId(null))
        assertNull(writer.playlistHistoryId(""))
        assertNull(writer.playlistHistoryId("lib_single_song_1"))
        assertNull(writer.playlistHistoryId("lib_local_uploads"))
        assertNull(writer.playlistHistoryId("nc_abc"))
        assertNull(writer.playlistHistoryId("srv_x"))
        assertNull(writer.playlistHistoryId("single_song_1"))
        assertNull(writer.playlistHistoryId("local_uploads"))
        assertNull(writer.playlistHistoryId("weird"))
    }
}
