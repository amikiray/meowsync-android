package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.model.FileMeta
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * §12.9 `PlayingTrackCoverHydrator` 测试：
 * - `needsHydration`/`mergeCover` 纯函数判据；
 * - 端到端：slim 曲进队 → `song_detail` 拉回封面 → `QueueManager.updateTrack`
 *   就地愈合（player 无二次 setQueue、registry 同步）；
 * - 离线不发起、回网自然重试；detail 也无封面/空列 → 不扰动且钉账不重试；
 * - 愈合摘除钉账——同 id 裸轨再入队（历史 slim 回播）仍可重试（实机缺陷序列）；
 * - 调用异常摘除钉账——跨曲发射沿重试成功；
 * - `updateTrack` fill-missing：播放期重建入富实例不被陈旧供体回退；
 * - `updateTrack`×`playerListener` 跨线程写对：两侧 CAS 双向不丢写。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayingTrackCoverHydratorTest {

    private val json = JsonUtil.json
    private lateinit var api: FakeMeowSyncApi
    private lateinit var conn: FakeConnectivityObserver
    private lateinit var scope: TestScope
    private lateinit var registry: TrackRegistry
    private lateinit var qm: QueueManager
    private lateinit var player: FakeQueuePlayer
    private lateinit var coverLocator: FakeLocalFileLocator
    private lateinit var coverRows: kotlinx.coroutines.flow.MutableStateFlow<
        List<io.github.aimkiray.meowsync.core.data.DownloadEntity>,
    >
    private lateinit var covers: io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex

    private val src = QueueSource(QueueItemSourceType.SEARCH, null, "搜索")

    private fun coverAl(pic: String) = buildJsonObject {
        put("id", 10)
        put("name", "专辑")
        put("picUrl", pic)
    }

    private fun track(
        id: String,
        picUrl: String? = null,
        alPic: String? = null,
        file: FileMeta? = null,
    ) = Track(id = id, name = "song-$id", picUrl = picUrl, al = alPic?.let(::coverAl), file = file)

    private fun songDetailBody(id: Long, pic: String?): JsonObject = buildJsonObject {
        put("code", 200)
        putJsonArray("songs") {
            addJsonObject {
                put("id", id)
                put("name", "detail-$id")
                if (pic != null) put("al", coverAl(pic))
            }
        }
    }

    private fun startHydrator() {
        PlayingTrackCoverHydrator(
            queueManager = qm,
            music = MusicRepository(api, json),
            connectivity = conn,
            appScope = scope,
            localCovers = covers,
        ).start()
    }

    private fun detailCalls() = api.calls.count { it.startsWith("neteaseApi(song_detail") }

    @BeforeTest
    fun setUp() {
        api = FakeMeowSyncApi()
        conn = FakeConnectivityObserver()
        scope = TestScope()
        registry = TrackRegistry()
        player = FakeQueuePlayer()
        qm = QueueManager(FakeQueueSnapshotDao(), json, registry, testSettingsRepository(), scope)
        qm.attachPlayer(player)
        coverLocator = FakeLocalFileLocator()
        coverRows = kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        covers = io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex(
            locator = coverLocator,
            rows = coverRows,
            appScope = scope,
        )
        covers.start()
    }

    // ── needsHydration ──

    @Test
    fun `needsHydration - 裸网易 id 需水合，已带封面或非网易 id 不触`() {
        assertTrue(PlayingTrackCoverHydrator.needsHydration(track("1888381008")))
        assertTrue(PlayingTrackCoverHydrator.needsHydration(track("1", file = FileMeta(hasCover = false))))
        // 远端封面两路任一存在即不触
        assertFalse(PlayingTrackCoverHydrator.needsHydration(track("1", picUrl = "http://p")))
        assertFalse(PlayingTrackCoverHydrator.needsHydration(track("1", alPic = "http://p")))
        // 本地侧链封面（file.hasCover → /downloads kind=cover）
        assertFalse(PlayingTrackCoverHydrator.needsHydration(track("1", file = FileMeta(hasCover = true))))
        // 非网易 id：file_/yt_/qq_/bv_ 均不可 song_detail 寻址
        assertFalse(PlayingTrackCoverHydrator.needsHydration(track("file_1")))
        assertFalse(PlayingTrackCoverHydrator.needsHydration(track("yt_abc")))
        assertFalse(PlayingTrackCoverHydrator.needsHydration(track("qq_abc")))
        assertFalse(PlayingTrackCoverHydrator.needsHydration(track("bv_x")))
    }

    // ── mergeCover ──

    @Test
    fun `mergeCover - 只补缺不覆盖，detail 也裸返回 null`() {
        val bare = track("1")
        val detail = Track(
            id = "1",
            name = "detail",
            picUrl = "http://top.jpg",
            al = coverAl("http://al.jpg"),
            album = buildJsonObject { put("id", 9); put("name", "A9") },
        )
        val healed = PlayingTrackCoverHydrator.mergeCover(bare, detail)
        assertNotNull(healed)
        assertEquals("http://top.jpg", healed.picUrl)
        assertEquals("http://al.jpg", healed.albumOrNull?.picUrl)
        assertEquals("song-1", healed.name)   // 自有字段不受 detail 干扰

        // 已带字段恒保：detail 值不回灌
        val covered = track("1", picUrl = "http://mine.jpg", alPic = "http://myal.jpg")
        val merged = PlayingTrackCoverHydrator.mergeCover(covered, detail)
        assertEquals("http://mine.jpg", merged?.picUrl)
        assertEquals("http://myal.jpg", merged?.albumOrNull?.picUrl)

        // detail 也无封面 → 无增量 → null
        assertNull(PlayingTrackCoverHydrator.mergeCover(track("1"), Track(id = "1", name = "d")))
    }

    // ── E2E ──

    @Test
    fun `slim 在播曲经 song_detail 愈合 - 队列项+registry 同步且 player 不重排`() = runTest {
        startHydrator()
        api.neteaseHandler = { name, params ->
            if (name == "song_detail") {
                songDetailBody(1, "http://p.jpg")
            } else {
                error("unexpected $name $params")
            }
        }
        qm.playQueue(listOf(track("1"), track("2")), startIndex = 0, source = src)
        scope.testScheduler.advanceUntilIdle()

        val healed = qm.queueState.value.items[0].track
        assertEquals("http://p.jpg", healed.albumOrNull?.picUrl)
        assertEquals("http://p.jpg", registry.get("1")?.albumOrNull?.picUrl)
        // 未愈合曲不扰动
        assertNull(qm.queueState.value.items[1].track.albumOrNull?.picUrl)
        // 纯元数据修订：开播一次 setQueue 后无二次下发
        assertEquals(1, player.ops.count { it.startsWith("setQueue") })
        // 每曲至多一次 song_detail
        assertEquals(1, detailCalls())
    }

    @Test
    fun `离线不发起，回网重发射自然重试`() = runTest {
        startHydrator()
        api.neteaseHandler = { name, _ ->
            if (name == "song_detail") {
                songDetailBody(1, "http://p.jpg")
            } else {
                error("unexpected $name")
            }
        }
        conn.onlineFlow.value = false
        qm.playQueue(listOf(track("1")), startIndex = 0, source = src)
        scope.testScheduler.advanceUntilIdle()
        assertTrue(api.calls.isEmpty())

        conn.onlineFlow.value = true
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, detailCalls())
        assertEquals("http://p.jpg", qm.queueState.value.items[0].track.albumOrNull?.picUrl)
    }

    @Test
    fun `detail 也无封面 - 不扰动且同曲不重试`() = runTest {
        startHydrator()
        api.neteaseHandler = { name, _ ->
            if (name == "song_detail") {
                songDetailBody(1, null)
            } else {
                error("unexpected $name")
            }
        }
        qm.playQueue(listOf(track("1"), track("2")), startIndex = 0, source = src)
        scope.testScheduler.advanceUntilIdle()
        val track1 = qm.queueState.value.items[0].track
        assertNull(track1.albumOrNull?.picUrl)
        assertNull(track1.picUrl)
        assertEquals(1, detailCalls())

        // 换曲再切回同曲：发射沿触发但 tried 钉住——无第二次 detail
        qm.playAt(1)
        qm.playAt(0)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, detailCalls())
    }

    @Test
    fun `愈合后同 id 裸轨再入队（历史 slim 回播）仍可重试`() = runTest {
        startHydrator()
        api.neteaseHandler = { name, _ ->
            if (name == "song_detail") {
                songDetailBody(1, "http://p.jpg")
            } else {
                error("unexpected $name")
            }
        }
        qm.playQueue(listOf(track("1")), startIndex = 0, source = src)
        scope.testScheduler.advanceUntilIdle()
        assertEquals("http://p.jpg", qm.queueState.value.items[0].track.albumOrNull?.picUrl)
        assertEquals(1, detailCalls())

        // 历史 slim 回播——同 id 裸轨异源再入队（实机复现序列：快照复水先愈、回播再裸；
        // 同源同曲再点已走「重选当前」短路不重建——愈合实例留存本就无需重试，
        // 裸实例能顶掉愈合实例的重建面只剩异源入队）
        qm.playQueue(
            listOf(track("1")), startIndex = 0,
            source = QueueSource(QueueItemSourceType.HISTORY, null, "历史"),
        )
        scope.testScheduler.advanceUntilIdle()
        assertEquals("http://p.jpg", qm.queueState.value.items[0].track.albumOrNull?.picUrl)
        assertEquals(2, detailCalls())
    }

    @Test
    fun `detail 调用异常摘除钉账 - 跨曲发射沿重试成功`() = runTest {
        startHydrator()
        var calls = 0
        api.neteaseHandler = { name, _ ->
            if (name != "song_detail") error("unexpected $name")
            calls++
            if (calls == 1) throw ApiException(code = 429, message = "rate", httpStatus = 429)
            songDetailBody(1, "http://p.jpg")
        }
        qm.playQueue(
            listOf(track("1"), track("2", picUrl = "http://c.jpg")),
            startIndex = 0, source = src,
        )
        scope.testScheduler.advanceUntilIdle()
        assertNull(qm.queueState.value.items[0].track.albumOrNull?.picUrl)
        assertEquals(1, detailCalls())

        // 跨曲沿：切到已带封面的 track2（不耗调用）→ 再切回 → 失败摘除可重试
        qm.playAt(1)
        scope.testScheduler.advanceUntilIdle()
        qm.playAt(0)
        scope.testScheduler.advanceUntilIdle()
        assertEquals("http://p.jpg", qm.queueState.value.items[0].track.albumOrNull?.picUrl)
    }

    @Test
    fun `song_detail 空列归「服务端查无」钉账 - 不重试`() = runTest {
        startHydrator()
        api.neteaseHandler = { name, _ ->
            if (name == "song_detail") {
                buildJsonObject {
                    put("code", 200)
                    putJsonArray("songs") {}    // 空列——无本 id 匹配
                }
            } else {
                error("unexpected $name")
            }
        }
        qm.playQueue(listOf(track("1"), track("2")), startIndex = 0, source = src)
        scope.testScheduler.advanceUntilIdle()
        assertNull(qm.queueState.value.items[0].track.albumOrNull?.picUrl)
        assertEquals(1, detailCalls())

        // track2 同样走一次钉账路径；track1 钉住——发射沿不再重发
        qm.playAt(1)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(2, detailCalls())
        qm.playAt(0)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(2, detailCalls())
    }

    @Test
    fun `updateTrack - 同 id 条目就地补缺合并+registry 同步，不在队 no-op`() = runTest {
        qm.playQueue(listOf(track("1"), track("1"), track("2")), startIndex = 0, source = src)
        val rev = qm.queueState.value.revision
        qm.updateTrack(track("1", picUrl = "http://p.jpg"))
        val s = qm.queueState.value
        assertTrue(s.revision > rev)
        assertEquals("http://p.jpg", s.items[0].track.picUrl)
        assertEquals("http://p.jpg", s.items[1].track.picUrl)
        assertNull(s.items[2].track.picUrl)
        assertEquals("http://p.jpg", registry.get("1")?.picUrl)
        assertNull(registry.get("2")?.picUrl)

        // 不在队 id：状态不动
        qm.updateTrack(track("9", picUrl = "http://x.jpg"))
        assertEquals(s.revision, qm.queueState.value.revision)
        assertNull(registry.get("9"))
    }

    @Test
    fun `updateTrack fill-missing - 播放期重建的富实例不被陈旧供体回退`() = runTest {
        val rich = track("1", picUrl = "http://rich.jpg")
            .copy(name = "富名", fee = 1, dt = 123_000)
        qm.playQueue(listOf(rich), startIndex = 0, source = src)
        val rev = qm.queueState.value.revision
        // 水合供体形：陈旧裸快照 + detail 封面——非封面字段不回灌、
        // 已带 picUrl 不覆盖（should-fix：裸快照整体替换会把富实例回退）
        qm.updateTrack(Track(id = "1", name = "陈旧", al = coverAl("http://detail.jpg")))
        val s = qm.queueState.value
        assertTrue(s.revision > rev)
        val cur = s.items[0].track
        assertEquals("富名", cur.name)
        assertEquals(1, cur.fee)
        assertEquals(123_000L, cur.dt)
        assertEquals("http://rich.jpg", cur.picUrl)
        // 缺位字段仍补（fill-missing 不是 no-op）
        assertEquals("http://detail.jpg", cur.albumOrNull?.picUrl)
        // registry 同口径补缺
        val reg = registry.get("1")
        assertNotNull(reg)
        assertEquals("富名", reg.name)
        assertEquals("http://rich.jpg", reg.picUrl)
        assertEquals("http://detail.jpg", reg.albumOrNull?.picUrl)
    }

    @Test
    fun `updateTrack 与 playerListener 跨线程写对 - CAS 双向不丢写`() = runTest {
        qm.playQueue(listOf(track("1"), track("2")), startIndex = 0, source = src)
        val rev0 = qm.queueState.value.revision
        val healCalls = 64
        val transitionCalls = 64
        // Default 线程并发跑 updateTrack（hydrator 真实调用形态）；测试线程同步
        // 驱动 onItemTransition（主线程 listener 形态）。两侧皆 CAS → 每次真实提交
        // 恰 +1：onItemTransition 交替 target 恒变 +1。A-F3 语义变更——updateTrack
        // 不再「命中即 +1」：fill-missing 以当前存储实例为基 mergeCover，仅首个落定
        // 调用把 picUrl 补进裸轨产生真实增量，其余调用对已有 picUrl 的实例零增量
        //（mergeCover 返 null）→ 不扰 revision。
        val healIncrements = 1   // 实际产生封面置位的 heal 次数：供体仅异 picUrl，首补中后即饱和
        val pending = (1..healCalls).map { i ->
            scope.launch(Dispatchers.Default) {
                qm.updateTrack(track("1", picUrl = "http://p$i.jpg"))
            }
        }
        repeat(transitionCalls) { i -> player.listener!!.onItemTransition((i + 1) % 2) }
        pending.joinAll()
        val s = qm.queueState.value
        assertEquals(rev0 + transitionCalls + healIncrements, s.revision)
        // 愈合增量不被盲写回退
        assertNotNull(s.items[0].track.picUrl)
        assertNotNull(registry.get("1")?.picUrl)
    }
}
