package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.model.AiStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthStatus
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.InMemoryCookieStore
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 换服迁移（INIT-FLOW-HARDENING 单元 A）：janitor 在 `SyncRepository.syncMutex`
 * 内把 server-scope 持久态逐域清零——断言清除面、锁内执行与单项失败不阻断。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerSwitchJanitorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var settings: SettingsRepository
    private lateinit var syncRepo: SyncRepository
    private lateinit var syncApi: FakeSyncApi
    private lateinit var playlistDao: FakeSyncedPlaylistDao
    private lateinit var kvDao: FakeSyncedKvDao
    private lateinit var tombDao: FakePlaylistTombstoneDao
    private lateinit var metaDao: FakeSyncMetaDao
    private lateinit var snapshotDao: FakeQueueSnapshotDao
    private lateinit var registry: TrackRegistry
    private lateinit var queueManager: QueueManager
    private lateinit var downloadDao: FakeDownloadDao
    private var purgeReadFailure: Exception? = null
    private lateinit var layout: DownloadLayout
    private lateinit var downloadManager: TrackDownloadManager
    private lateinit var api: FakeMeowSyncApi
    private lateinit var locator: FakeLocalFileLocator
    private lateinit var lyricsRepo: LyricsRepository
    private lateinit var sessionManager: SessionManager
    private lateinit var janitor: ServerSwitchJanitor
    private val warnings = mutableListOf<String>()

    private fun playlist(id: String) = SyncedPlaylistEntity(
        playlistId = id, name = "pl-$id", coverImgUrl = null,
        trackCount = 0, updatedAt = 1, deleted = false, rawJson = "{}",
    )

    private fun kv(key: String, dirty: Boolean = false) = SyncedKvEntity(
        key = key, valueJson = "{}", updatedAt = 1, deleted = false, localDirty = dirty,
    )

    private fun dl(id: String, state: DownloadState, playlistId: String? = null) = DownloadEntity(
        trackId = id, playlistId = playlistId, state = state, progress = 0f,
        filePath = null, bytes = 0, totalBytes = null, coverPath = null,
        lyricsPath = null, downloadedAt = null, error = null, updatedAt = 1,
    )

    @Before
    fun setUp() {
        settings = fakeSettingsRepository()
        // 依赖均真身+内存 fake；未驱动的 TestScope 让 pump/防抖永不落跑
        syncApi = FakeSyncApi()
        syncRepo = SyncRepository(
            api = syncApi,
            store = FakeSyncStore(),
            applier = SyncApplier(),
            json = JsonUtil.json,
            connectivity = FakeConnectivityObserver(),
            appScope = TestScope(),
            initiallyReady = true,
        )
        playlistDao = FakeSyncedPlaylistDao()
        kvDao = FakeSyncedKvDao()
        tombDao = FakePlaylistTombstoneDao()
        metaDao = FakeSyncMetaDao()
        snapshotDao = FakeQueueSnapshotDao()
        registry = TrackRegistry()
        queueManager = QueueManager(snapshotDao, JsonUtil.json, registry, settings, TestScope())
        downloadDao = FakeDownloadDao()
        layout = DownloadLayout(tmp.newFolder("files")) { Long.MAX_VALUE }
        downloadManager = testTrackDownloadManager(
            dao = object : DownloadDao by downloadDao {
                override suspend fun all(): List<DownloadEntity> {
                    purgeReadFailure?.let { throw it }
                    return downloadDao.all()
                }
            },
            layout = layout,
            settings = settings,
            connectivity = FakeConnectivityObserver().apply { unmetered = false },
            scope = TestScope(),
        )
        api = FakeMeowSyncApi()
        locator = FakeLocalFileLocator()
        lyricsRepo = LyricsRepository(
            api, MusicRepository(api, JsonUtil.json), locator, JsonUtil.json,
        )
        sessionManager = SessionManager(SessionCookieJar(InMemoryCookieStore()))
        janitor = ServerSwitchJanitor(
            settings = settings,
            syncRepository = syncRepo,
            syncedPlaylistDao = playlistDao,
            syncedKvDao = kvDao,
            playlistTombstoneDao = tombDao,
            syncMetaDao = metaDao,
            queueSnapshotDao = snapshotDao,
            queueManager = queueManager,
            downloadManager = downloadManager,
            lyricsRepository = lyricsRepo,
            sessionManager = sessionManager,
        )
        warnings.clear()
        janitor.warnLog = { msg, e -> warnings += "$msg (${e.message})" }
    }

    @Test
    fun `migrate 全面清除 server-scope 状态`() = runTest {
        // ① 设置域凭据
        settings.setDownloadToken("tok-deploy")
        settings.setQqLoggedIn(true)
        // ② 同步四表：含 dirty 的 lib:index 与未推墓碑——全清（非 clearPristine）
        playlistDao.upsert(playlist("p1"))
        kvDao.upsert(kv("lib:index", dirty = true))
        kvDao.upsert(kv("doc:x"))
        tombDao.upsert(PlaylistTombstoneEntity("p1", deletedAt = 1, pushed = false))
        metaDao.put(SyncMetaEntity(SyncMetaDao.KEY_SINCE, "42"))
        metaDao.put(SyncMetaEntity(SyncMetaDao.KEY_LAST_PULL_AT, "9"))
        // ③ 队列：表快照 + 进程内队列/registry
        snapshotDao.upsert(QueueSnapshotEntity(id = 1, json = "{}", updatedAt = 1))
        queueManager.playQueue(
            listOf(Track(id = "n1", name = "t1"), Track(id = "n2", name = "t2")),
            source = QueueSource(QueueItemSourceType.PLAYLIST, "p1", "pl"),
        )
        // ④ 下载域混态：非终态/file_ 全删，provider COMPLETED 留但 playlistId 置空
        downloadDao.upsert(dl("q1", DownloadState.QUEUED))
        downloadDao.upsert(dl("f1", DownloadState.FAILED))
        val fileAudio = layout.audioFile("file_a", "mp3")
        fileAudio.parentFile?.mkdirs()
        fileAudio.writeBytes(byteArrayOf(1))
        val filePart = layout.partFile("file_a").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(2))
        }
        downloadDao.upsert(
            dl("file_a", DownloadState.COMPLETED, playlistId = "srv_1")
                .copy(filePath = layout.relative(fileAudio)),
        )
        downloadDao.upsert(dl("33894312", DownloadState.COMPLETED, playlistId = "lib_x"))
        // ⑤ 会话态：旧服 LOGGED_IN 残留
        sessionManager.applyStatus(
            AuthStatus(
                authEnabled = true, setupRequired = false,
                authenticated = true, username = "u",
            ),
        )

        janitor.migrate {}

        assertNull(settings.downloadToken.first())
        assertFalse(settings.qqLoggedIn.first())
        assertEquals(1, playlistDao.clearCalls)
        assertTrue(playlistDao.aliveFlow.value.isEmpty())
        assertEquals(1, kvDao.clearCalls)
        assertTrue(kvDao.kvFlow.value.isEmpty())          // dirty 行也清
        assertEquals(1, tombDao.clearCalls)
        assertTrue(tombDao.rows.isEmpty())
        assertEquals(1, metaDao.clearCalls)
        assertTrue(metaDao.map.isEmpty())                  // since/lastPull 全键删
        assertNull(snapshotDao.stored)
        assertTrue(queueManager.queueState.value.items.isEmpty())
        assertEquals(0, registry.size)                     // TrackRegistry 随队列清
        assertNull(downloadDao.rows["q1"])
        assertNull(downloadDao.rows["f1"])
        assertNull(downloadDao.rows["file_a"])             // file_ COMPLETED 也删
        assertFalse(fileAudio.exists())                    // 三件工件同清
        assertFalse(filePart.exists())
        val kept = downloadDao.rows["33894312"]!!
        assertEquals(DownloadState.COMPLETED, kept.state) // provider 行保留
        assertNull(kept.playlistId)                        // 但 playlistId 置空
        assertEquals(SessionManager.SessionState.UNKNOWN, sessionManager.state.value)
        assertNull(sessionManager.username.value)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `migrate 清歌词会话缓存（aiEnabled_译文_bundle）`() = runTest {
        var aiProbes = 0
        var transProbes = 0
        var lyricReads = 0
        api.aiStatusHandler = { AiStatusResponse(200, enabled = true).also { aiProbes++ } }
        api.aiLyricTranslateHandler = {
            AiLyricTranslateResponse(200, tlyric = "t").also { transProbes++ }
        }
        val lrc = tmp.newFile("file_l.lrc").apply { writeText("[00:01.00]词") }
        val counting = object : LocalFileLocator by locator {
            override suspend fun lyricsFile(trackId: String): File? {
                lyricReads++
                return lrc.takeIf { trackId == "file_l" }
            }
        }
        val repo = LyricsRepository(
            api, MusicRepository(api, JsonUtil.json), counting, JsonUtil.json,
        )
        val localJanitor = ServerSwitchJanitor(
            settings, syncRepo, playlistDao, kvDao, tombDao, metaDao,
            snapshotDao, queueManager, downloadManager, repo, sessionManager,
        )
        localJanitor.warnLog = janitor.warnLog

        repo.aiEnabled(); repo.aiEnabled()
        assertEquals(1, aiProbes)                          // 探针成功被记忆
        repo.lyricTranslation("ytm_x"); repo.lyricTranslation("ytm_x")
        assertEquals(1, transProbes)                       // 译文记忆命中
        repo.fetch(Track(id = "file_l")); repo.fetch(Track(id = "file_l"))
        assertEquals(1, lyricReads)                        // bundle LRU 命中

        localJanitor.migrate {}

        repo.aiEnabled()
        assertEquals(2, aiProbes)                          // 缓存清 → 重探
        repo.lyricTranslation("ytm_x")
        assertEquals(2, transProbes)
        repo.fetch(Track(id = "file_l"))
        assertEquals(2, lyricReads)
    }

    @Test
    fun `migrate 在 syncMutex 内执行（flip 与 11 步同锁，翻址先于清域）`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val holder = launch { syncRepo.withSyncLock { gate.await() } }
        runCurrent()                                       // holder 已持锁挂起
        var flipped = false
        var clearCallsAtFlip = -1
        val m = launch {
            janitor.migrate {
                flipped = true
                clearCallsAtFlip = kvDao.clearCalls    // flip 先于清域步——翻址时一步未清
            }
        }
        runCurrent()                                       // migrate 抢锁挂起
        assertFalse(flipped)                               // flip 亦在锁内——持锁期不得执行
        assertEquals(0, kvDao.clearCalls)                  // 锁被占——一步未进
        gate.complete(Unit)
        m.join()
        holder.join()
        assertTrue(flipped)
        assertEquals(0, clearCallsAtFlip)                  // 顺序不变量：翻址先于清域
        assertEquals(1, kvDao.clearCalls)                  // 释锁后迁移落地
    }

    @Test
    fun `in-flight sync cannot cross flip（在途持锁 sync 窗口内 flip 不插队）`() = runTest {
        val pageGate = CompletableDeferred<Unit>()
        val pullEntered = CompletableDeferred<Unit>()
        syncApi.pullHook = {
            pullEntered.complete(Unit)
            pageGate.await()                             // 首页挂起——pullAll 持锁在途
        }
        var flipped = false
        val pull = launch { syncRepo.pullAll() }
        pullEntered.await()                              // 确认在途且已持锁
        runCurrent()
        val m = launch { janitor.migrate { flipped = true } }
        runCurrent()                                     // migrate 抢锁挂起
        assertFalse(flipped)                             // flip 不得插进在途 sync 窗口
        assertEquals(0, kvDao.clearCalls)
        pageGate.complete(Unit)                          // 页落地→pull 收尾释锁
        m.join()
        pull.join()
        assertTrue(flipped)                              // 释锁后 flip+清域落地
        assertEquals(1, kvDao.clearCalls)
        assertEquals(listOf(0L), syncApi.pullSinceLog)   // 在途 pull 先跑完——无错序
    }

    @Test
    fun `flip 异常直接上抛且清域步不执行（锁随后释放可重进）`() = runTest {
        kvDao.upsert(kv("doc:x"))
        try {
            janitor.migrate { throw IOException("flip boom") }
            fail("flip 异常应直接上抛——不做 best-effort 包裹")
        } catch (e: IOException) {
            assertEquals("flip boom", e.message)
        }
        assertEquals(0, kvDao.clearCalls)                  // 清域步未执行
        assertTrue(kvDao.kvFlow.value.isNotEmpty())
        assertTrue(warnings.isEmpty())                     // flip 失败不走 warnLog
        janitor.migrate {}                                 // 锁已释——迁移可再进
        assertEquals(1, kvDao.clearCalls)
    }

    @Test
    fun `failed download purge after marker prevents address flip`() = runTest {
        val old = "https://old.example/"
        val target = "https://new.example/"
        settings.setServerUrl(old)
        purgeReadFailure = IOException("downloads DB unavailable")
        try {
            janitor.migrate(mark = { settings.setPendingServerSwitch(target) }) {
                settings.setServerUrl(target)
            }
            fail("failed purge must prevent the address flip")
        } catch (e: IOException) {
            assertEquals("downloads DB unavailable", e.message)
        }
        assertEquals(target, settings.pendingServerSwitch.first())
        assertEquals(old, settings.serverUrl.first())
        assertEquals(0, kvDao.clearCalls)
    }

    @Test
    fun `critical cleanup failure keeps marker and blocks manual sync until replay`() = runTest {
        val target = "https://new.example/deploy"
        settings.setServerUrl("https://new.example/old-deploy")
        settings.setDownloadToken("tok")
        kvDao.upsert(kv(PlaylistCacheRepository.KEY_LIB_INDEX, dirty = true))
        kvDao.clearError = IOException("kv boom")
        tombDao.upsert(PlaylistTombstoneEntity("p1", deletedAt = 1, pushed = false))

        try {
            janitor.migrate(
                mark = { settings.setPendingServerSwitch(target) },
                complete = { settings.setPendingServerSwitch(null) },
            ) { settings.setServerUrl(target) }
            fail("critical clear failure must propagate")
        } catch (e: IOException) {
            assertEquals("kv boom", e.message)
        }
        assertEquals(target, settings.serverUrl.first())
        assertEquals(target, settings.pendingServerSwitch.first())
        assertTrue(kvDao.kvFlow.value.isNotEmpty())
        assertTrue(warnings.any { it.contains("synced_kv") })
        assertNull(settings.downloadToken.first())
        assertTrue(tombDao.rows.isNotEmpty())
        for (run in listOf<suspend () -> Unit>(
            { syncRepo.syncNow() },
            { syncRepo.pushPending() },
            { syncRepo.pullAll() },
        )) {
            try {
                run()
                fail("sync must be blocked until the marker is cleared")
            } catch (_: kotlinx.io.IOException) {
                assertTrue(syncApi.pullSinceLog.isEmpty())
                assertTrue(syncApi.pushedBodies.isEmpty())
            }
        }

        kvDao.clearError = null
        janitor.migrate(complete = { settings.setPendingServerSwitch(null) }) { settings.setServerUrl(target) }
        assertNull(settings.pendingServerSwitch.first())
        assertTrue(kvDao.kvFlow.value.isEmpty())
        assertTrue(tombDao.rows.isEmpty())
        syncRepo.syncNow()
        assertEquals(listOf(0L), syncApi.pullSinceLog)
        assertTrue(syncApi.pushedBodies.isEmpty())
    }
}
