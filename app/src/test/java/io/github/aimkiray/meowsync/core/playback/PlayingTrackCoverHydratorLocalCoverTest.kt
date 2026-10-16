package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadStates
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * S8 本地封面工件 × 水合闸（JVM：`PlatformFile`=java.io.File 可建真文件——
 * commonTest 面无法构造 PlatformFile，故本用例滞留 JVM 侧）：
 * 已下载曲的 `.cover` 工件在案 → `localCovers.coverUri` 非空 →
 * hydrator 跳过 `song_detail` 远端水合（渲染链走 file://，不烧远端额）。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayingTrackCoverHydratorLocalCoverTest {

    @get:Rule val tmp = TemporaryFolder()

    private val json = JsonUtil.json
    private lateinit var api: FakeMeowSyncApi
    private lateinit var conn: FakeConnectivityObserver
    private lateinit var scope: TestScope
    private lateinit var registry: TrackRegistry
    private lateinit var qm: QueueManager
    private lateinit var coverLocator: FakeLocalFileLocator
    private lateinit var coverRows: MutableStateFlow<List<DownloadEntity>>
    private lateinit var covers: DownloadedCoverIndex

    private fun entity(trackId: String, coverPath: String? = null) = DownloadEntity(
        trackId = trackId,
        playlistId = null,
        state = DownloadStates.COMPLETED,
        progress = 1f,
        filePath = null,
        bytes = 0,
        totalBytes = null,
        coverPath = coverPath,
        lyricsPath = null,
        downloadedAt = null,
        error = null,
        updatedAt = 0,
        title = "",
        artist = "",
        durationMs = 0,
    )

    private fun track(id: String) = Track(id = id, name = "song-$id")

    private fun songDetailBody(id: Long, pic: String?): JsonObject = buildJsonObject {
        put("code", 200)
        putJsonArray("songs") {
            addJsonObject {
                put("id", id)
                put("name", "detail-$id")
                if (pic != null) {
                    put("al", buildJsonObject {
                        put("id", 10)
                        put("name", "专辑")
                        put("picUrl", pic)
                    })
                }
            }
        }
    }

    @Before
    fun setUp() {
        api = FakeMeowSyncApi()
        conn = FakeConnectivityObserver()
        scope = TestScope()
        registry = TrackRegistry()
        qm = QueueManager(FakeQueueSnapshotDao(), json, registry, testSettingsRepository(), scope)
        qm.attachPlayer(FakeQueuePlayer())
        coverLocator = FakeLocalFileLocator()
        coverRows = MutableStateFlow(emptyList())
        covers = DownloadedCoverIndex(coverLocator, coverRows, scope)
        covers.start()
        PlayingTrackCoverHydrator(
            queueManager = qm,
            music = MusicRepository(api, json),
            connectivity = conn,
            appScope = scope,
            localCovers = covers,
        ).start()
    }

    private fun detailCalls() = api.calls.count { it.startsWith("neteaseApi(song_detail") }

    @Test
    fun `downloaded cover artifact skips song_detail hydration`() = runTest {
        // 已下载曲 .cover 工件在案 → 水合闸提前返回，不打 song_detail
        val f = tmp.newFile("1.cover")
        coverLocator.coverFiles["1"] = f
        coverRows.value = listOf(entity("1", coverPath = "1.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertTrue(covers.coverUri("1") != null)

        api.neteaseHandler = { name, _ -> error("unexpected $name") }
        qm.playQueue(
            tracks = listOf(track("1")),
            startIndex = 0,
            source = QueueSource(QueueItemSourceType.SEARCH, null, "搜索"),
        )
        scope.testScheduler.advanceUntilIdle()
        assertTrue(detailCalls() == 0)
    }

    @Test
    fun `no local cover artifact - bare track hydrates normally`() = runTest {
        // 索引未命中（无下载行/工件缺席）——水合闸不挡，照常补 song_detail
        api.neteaseHandler = { name, _ ->
            if (name == "song_detail") songDetailBody(1, "http://p.jpg") else error("unexpected $name")
        }
        qm.playQueue(
            tracks = listOf(track("1")),
            startIndex = 0,
            source = QueueSource(QueueItemSourceType.SEARCH, null, "搜索"),
        )
        scope.testScheduler.advanceUntilIdle()
        assertTrue(detailCalls() == 1)
        assertTrue(qm.queueState.value.items[0].track.albumOrNull?.picUrl == "http://p.jpg")
    }
}
