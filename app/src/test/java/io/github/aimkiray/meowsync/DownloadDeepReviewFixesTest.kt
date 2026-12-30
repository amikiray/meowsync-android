package io.github.aimkiray.meowsync

import android.app.NotificationManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.AudioPlan
import io.github.aimkiray.meowsync.core.download.ConnectivityDownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.DownloadExecutorService
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.download.DownloadNotifier
import io.github.aimkiray.meowsync.core.download.DownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.DownloadProgressLedger
import io.github.aimkiray.meowsync.core.download.DownloadResult
import io.github.aimkiray.meowsync.core.download.DownloadResumeGate
import io.github.aimkiray.meowsync.core.download.DownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadTaskRunner
import io.github.aimkiray.meowsync.core.download.DownloadTransport
import io.github.aimkiray.meowsync.core.download.EnqueueResult
import io.github.aimkiray.meowsync.core.download.NetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.PlatformConcurrentMap
import io.github.aimkiray.meowsync.core.download.PlatformFile
import io.github.aimkiray.meowsync.core.download.RemoteArtifact
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Deep review regression tests for the download subsystem (#7-2, #7-3, #7-4, #7-5, #7-6, #7-8).
 * iOS-specific fixes (#7-1, #7-7, #7-8 iOS path decoder, #7-9) are additionally covered in
 * `iosTest/.../IosUrlSessionDownloadTransportLogicTest.kt`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadDeepReviewFixesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryDownloadDao : DownloadDao {
        val rows = LinkedHashMap<String, DownloadEntity>()
        private val flow = MutableStateFlow<List<DownloadEntity>>(emptyList())

        var suppressFlowEmit = false
        var byTrackIdHook: (suspend (String) -> Unit)? = null
        var upsertHook: (suspend (DownloadEntity) -> Unit)? = null
        var completeHook: (suspend (String, Int) -> Unit)? = null

        fun emitNow() {
            flow.value = rows.values.sortedByDescending { it.updatedAt }
        }

        private fun maybeEmit() {
            if (!suppressFlowEmit) emitNow()
        }

        override suspend fun upsert(entity: DownloadEntity) {
            rows[entity.trackId] = entity
            maybeEmit()
            upsertHook?.invoke(entity)
        }

        override suspend fun byTrackId(trackId: String): DownloadEntity? {
            byTrackIdHook?.invoke(trackId)
            return rows[trackId]
        }

        override suspend fun completed(trackId: String): DownloadEntity? =
            rows[trackId]?.takeIf { it.state == DownloadState.COMPLETED }

        override suspend fun byState(states: List<DownloadState>): List<DownloadEntity> =
            rows.values.filter { it.state in states }.sortedBy { it.updatedAt }

        override fun observeAll(): Flow<List<DownloadEntity>> = flow

        override suspend fun all(): List<DownloadEntity> =
            rows.values.sortedByDescending { it.updatedAt }

        override suspend fun recoverStaleRunning(updatedAt: Long) {
            rows.values.filter { it.state == DownloadState.RUNNING }.forEach {
                rows[it.trackId] = it.copy(state = DownloadState.QUEUED, updatedAt = updatedAt)
            }
            maybeEmit()
        }

        override suspend fun markRunningIfQueued(trackId: String, now: Long): Int {
            val row = rows[trackId] ?: return 0
            if (row.state != DownloadState.QUEUED) return 0
            rows[trackId] = row.copy(state = DownloadState.RUNNING, error = null, updatedAt = now)
            maybeEmit()
            return 1
        }

        override suspend fun updateProgressIfRunning(
            trackId: String,
            progress: Float,
            bytes: Long,
            totalBytes: Long?,
        ): Int {
            val row = rows[trackId] ?: return 0
            if (row.state != DownloadState.RUNNING) return 0
            rows[trackId] = row.copy(
                progress = progress,
                bytes = bytes,
                totalBytes = totalBytes ?: row.totalBytes,
            )
            maybeEmit()
            return 1
        }

        override suspend fun completeIfRunning(
            trackId: String,
            filePath: String,
            coverPath: String?,
            lyricsPath: String?,
            bytes: Long,
            totalBytes: Long?,
            now: Long,
        ): Int {
            val row = rows[trackId]
            if (row == null || row.state != DownloadState.RUNNING) {
                completeHook?.invoke(trackId, 0)
                return 0
            }
            rows[trackId] = row.copy(
                state = DownloadState.COMPLETED,
                progress = 1f,
                filePath = filePath,
                coverPath = coverPath,
                lyricsPath = lyricsPath,
                bytes = bytes,
                totalBytes = totalBytes ?: bytes,
                downloadedAt = now,
                updatedAt = now,
            )
            maybeEmit()
            completeHook?.invoke(trackId, 1)
            return 1
        }

        override suspend fun failIfActive(
            trackId: String,
            state: DownloadState,
            error: String?,
            now: Long,
        ): Int {
            val row = rows[trackId] ?: return 0
            if (row.state != DownloadState.RUNNING) return 0
            rows[trackId] = row.copy(state = state, error = error, updatedAt = now)
            maybeEmit()
            return 1
        }

        override suspend fun pauseIfActive(trackId: String, now: Long): Int {
            val row = rows[trackId] ?: return 0
            if (row.state != DownloadState.QUEUED && row.state != DownloadState.RUNNING) return 0
            rows[trackId] = row.copy(state = DownloadState.PAUSED, updatedAt = now)
            maybeEmit()
            return 1
        }

        override suspend fun clearNetworkErrorIfPaused(trackId: String): Int {
            val row = rows[trackId] ?: return 0
            if (row.state != DownloadState.PAUSED || row.error != "NETWORK") return 0
            rows[trackId] = row.copy(error = null)
            maybeEmit()
            return 1
        }

        override suspend fun noteErrorIfCompleted(trackId: String, error: String): Int {
            val row = rows[trackId] ?: return 0
            if (row.state != DownloadState.COMPLETED) return 0
            rows[trackId] = row.copy(error = error)
            maybeEmit()
            return 1
        }

        override suspend fun backfillPlaylistIdIfActive(trackId: String, playlistId: String): Int {
            val row = rows[trackId] ?: return 0
            if (row.playlistId != null ||
                (row.state != DownloadState.QUEUED && row.state != DownloadState.RUNNING)
            ) return 0
            rows[trackId] = row.copy(playlistId = playlistId)
            maybeEmit()
            return 1
        }

        override suspend fun deleteById(trackId: String) {
            rows.remove(trackId)
            maybeEmit()
        }

        override suspend fun clear() {
            rows.clear()
            maybeEmit()
        }

        override suspend fun clearCompletedPlaylistIds(): Int {
            var count = 0
            rows.values
                .filter { it.state == DownloadState.COMPLETED && it.playlistId != null }
                .forEach {
                    rows[it.trackId] = it.copy(playlistId = null)
                    count++
                }
            maybeEmit()
            return count
        }
    }

    private fun simpleTransport(
        payload: ByteArray = byteArrayOf(1, 2, 3, 4),
    ): DownloadTransport = object : DownloadTransport {
        override suspend fun download(
            url: String,
            partFile: PlatformFile,
            onStart: suspend (Long?) -> Unit,
            onProgress: suspend (Long, Long?) -> Unit,
        ): DownloadResult {
            onStart(payload.size.toLong())
            partFile.parentFile?.mkdirs()
            partFile.writeBytes(payload)
            onProgress(payload.size.toLong(), payload.size.toLong())
            return DownloadResult(
                bytes = payload.size.toLong(),
                totalBytes = payload.size.toLong(),
                contentType = "audio/mpeg",
                contentDisposition = null,
                url = url,
            )
        }
    }

    private fun simpleResolver(
        cover: RemoteArtifact? = null,
        lyrics: RemoteArtifact? = null,
    ): DownloadPlanResolver = object : DownloadPlanResolver {
        override suspend fun audioUrl(trackId: String, track: Track?): AudioPlan =
            AudioPlan("https://cdn.example.com/$trackId.mp3", AudioPlan.TAG_NET)

        override suspend fun coverArtifact(track: Track?): RemoteArtifact? = cover
        override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? = lyrics
    }

    private fun track(id: String) = Track(id = id, name = "Track $id", dt = 180_000L)

    // ── #7-2: redownload pendingServerSwitch gate + bindingEvents server-switch cancel/fence ──

    @Test
    fun `redownload fails during pendingServerSwitch and preserves completed offline file`() {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-redl-switch")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = true }
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = MutableSharedFlow<Unit>()
            },
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 10_000L },
            readyCredentialGeneration = MutableStateFlow(1L),
        )
        runTest(scheduler) {
            try {
                assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("netease_1"), "pl-a"))
                scope.advanceUntilIdle()
                val audio = layout.audioFile("netease_1", "mp3")
                assertEquals(DownloadState.COMPLETED, dao.rows["netease_1"]?.state)
                assertTrue(audio.exists())

                // Pending server switch active: both guarded and unguarded redownload must reject
                settings.setPendingServerSwitch("https://server-b.example/")
                assertEquals(
                    EnqueueResult.FAILED,
                    manager.redownload(
                        track("netease_1"),
                        playlistId = null,
                        requireStates = setOf(DownloadState.COMPLETED, DownloadState.RUNNING),
                    ),
                )
                assertEquals(
                    EnqueueResult.FAILED,
                    manager.redownload(track("netease_1"), playlistId = null),
                )
                assertEquals(DownloadState.COMPLETED, dao.rows["netease_1"]?.state)
                assertTrue("Preserved COMPLETED audio file must remain intact", audio.exists())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `purgeForServerSwitch cancels in-flight bindingEvents and prevents destroying preserved COMPLETED row`() {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-bind-switch")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = true }
        val readyGen = MutableStateFlow<Long?>(1L)
        val bindingEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = MutableSharedFlow<Unit>()
            },
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 20_000L },
            readyCredentialGeneration = readyGen,
            bindingEvents = bindingEvents,
        )
        runTest(scheduler) {
            try {
                scope.advanceUntilIdle()
                manager.enqueue(track("netease_keep"), "pl-old")
                scope.advanceUntilIdle()
                val audio = layout.audioFile("netease_keep", "mp3")
                assertEquals(DownloadState.COMPLETED, dao.rows["netease_keep"]?.state)
                assertTrue(audio.exists())

                // Hold onBindingChanged mid-flight right before redownload acquires opLocks.mutex
                val bindingStarted = CompletableDeferred<Unit>()
                val releaseBinding = CompletableDeferred<Unit>()
                dao.byTrackIdHook = { id ->
                    if (id == "netease_keep" && !bindingStarted.isCompleted) {
                        bindingStarted.complete(Unit)
                        releaseBinding.await()
                    }
                }
                bindingEvents.tryEmit("netease_keep")
                scope.runCurrent()
                bindingStarted.await()
                assertTrue(manager.isSourceTransitioning("netease_keep"))

                // Run full server switch barrier (mark -> purge -> clear marker) while binding event was in flight
                dao.byTrackIdHook = null
                manager.withServerSwitchBarrier { purge ->
                    settings.setPendingServerSwitch("https://server-b.example/")
                    purge()
                    readyGen.value = 2L
                    settings.setPendingServerSwitch(null)
                }
                releaseBinding.complete(Unit)
                scope.advanceUntilIdle()

                val kept = dao.rows["netease_keep"]
                assertNotNull(kept)
                assertEquals(DownloadState.COMPLETED, kept!!.state)
                assertNull("Old server playlistId must be cleared", kept.playlistId)
                assertTrue("Preserved offline audio file must survive server switch", audio.exists())
                assertFalse(
                    "Cancelled bindingEvents coroutine must release sourceTransitioning count",
                    manager.isSourceTransitioning("netease_keep"),
                )
            } finally {
                scope.cancel()
            }
        }
    }

    // ── #7-3: DownloadTaskRunner NonCancellable post-rename commit & reconciliation ──

    @Test
    fun `DownloadTaskRunner cancellation during completeIfRunning keeps committed target and sidecars`() = runTest {
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-commit-cancel")) { Long.MAX_VALUE }.apply { ensureDirs() }
        val trackRefs = PlatformConcurrentMap<String, Track>()
        val t = track("netease_commit")
        trackRefs[t.id] = t
        dao.upsert(
            DownloadEntity(
                trackId = t.id,
                playlistId = "pl",
                title = t.name,
                artist = "",
                state = DownloadState.QUEUED,
                progress = 0f,
                filePath = null,
                bytes = 0L,
                totalBytes = null,
                coverPath = null,
                lyricsPath = null,
                downloadedAt = null,
                error = null,
                updatedAt = 1_000L,
            ),
        )
        // Transport writes audio bytes, cover bytes, and lyrics bytes
        val transport = object : DownloadTransport {
            override suspend fun download(
                url: String,
                partFile: PlatformFile,
                onStart: suspend (Long?) -> Unit,
                onProgress: suspend (Long, Long?) -> Unit,
            ): DownloadResult = download(url, partFile, null, { total, _ -> onStart(total) }, onProgress)

            override suspend fun download(
                url: String,
                partFile: PlatformFile,
                resumeGate: DownloadResumeGate?,
                onStart: suspend (Long?, Long?) -> Unit,
                onProgress: suspend (Long, Long?) -> Unit,
            ): DownloadResult {
                val data = when {
                    url.endsWith(".jpg") -> byteArrayOf(10, 20, 30)
                    url.endsWith(".lrc") -> "[00:01.00]hi".encodeToByteArray()
                    else -> byteArrayOf(1, 2, 3, 4, 5)
                }
                onStart(data.size.toLong(), data.size.toLong())
                partFile.parentFile?.mkdirs()
                partFile.writeBytes(data)
                resumeGate?.lineage?.record("\"etag-1\"", data.size.toLong())
                if (resumeGate != null) {
                    assertTrue("Lineage marker must exist before commit", layout.srcFile(t.id).exists())
                }
                return DownloadResult(data.size.toLong(), data.size.toLong(), "audio/mpeg", null, url)
            }
        }
        val runner = DownloadTaskRunner(
            dao = dao,
            transport = transport,
            planResolver = simpleResolver(
                cover = RemoteArtifact.Url("https://cdn.example.com/c.jpg"),
                lyrics = RemoteArtifact.Url("https://cdn.example.com/l.lrc"),
            ),
            layout = layout,
            connectivity = ConnectivityDownloadNetworkPort(FakeConnectivityObserver(initial = true)),
            trackRefs = trackRefs,
            progress = DownloadProgressLedger(dao) { 5_000L },
            clock = { 5_000L },
            logger = DownloadLogger.NOOP,
        )

        var workerJob: Job? = null
        dao.completeHook = { _, completed ->
            assertEquals(1, completed)
            // Cancel worker right after SQLite commit before completeIfRunning returns to runner
            workerJob?.cancel()
            // Simulate a suspension point returning across dispatchers (like Room's IO executor)
            kotlinx.coroutines.yield()
        }

        workerJob = launch { runner.run(t.id) }
        workerJob.join()

        val row = dao.rows[t.id]
        assertNotNull(row)
        assertEquals(DownloadState.COMPLETED, row!!.state)
        assertNotNull(row.filePath)
        assertNotNull(row.coverPath)
        assertNotNull(row.lyricsPath)
        assertTrue("Committed audio file must not be rolled back to .part", layout.resolve(row.filePath!!)!!.exists())
        assertTrue("Committed cover sidecar must not be deleted", layout.resolve(row.coverPath!!)!!.exists())
        assertTrue("Committed lyrics sidecar must not be deleted", layout.resolve(row.lyricsPath!!)!!.exists())
        assertFalse(".part must not be resurrected after SQLite commit", layout.partFile(t.id).exists())
        assertFalse("Lineage marker must be cleared", layout.srcFile(t.id).exists())
        assertFalse("trackRefs must be cleaned up on terminal COMPLETED", trackRefs.containsKey(t.id))
    }

    @Test
    fun `DownloadTaskRunner cancellation when completeIfRunning returns 0 still reconciles deleted row`() = runTest {
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-commit-zero")) { Long.MAX_VALUE }.apply { ensureDirs() }
        val trackRefs = PlatformConcurrentMap<String, Track>()
        val t = track("netease_zero")
        trackRefs[t.id] = t
        dao.upsert(
            DownloadEntity(
                trackId = t.id,
                playlistId = null,
                title = t.name,
                artist = "",
                state = DownloadState.QUEUED,
                progress = 0f,
                filePath = null,
                bytes = 0L,
                totalBytes = null,
                coverPath = null,
                lyricsPath = null,
                downloadedAt = null,
                error = null,
                updatedAt = 1_000L,
            ),
        )
        var workerJob: Job? = null
        // Delete row right before completeIfRunning commits, then cancel worker during completeIfRunning
        dao.completeHook = { _, completed ->
            assertEquals(0, completed)
            workerJob?.cancel()
            kotlinx.coroutines.yield()
        }
        val wrappedDao = object : DownloadDao by dao {
            override suspend fun completeIfRunning(
                trackId: String,
                filePath: String,
                coverPath: String?,
                lyricsPath: String?,
                bytes: Long,
                totalBytes: Long?,
                now: Long,
            ): Int {
                dao.deleteById(trackId)
                return dao.completeIfRunning(trackId, filePath, coverPath, lyricsPath, bytes, totalBytes, now)
            }
        }
        val runnerWithDelete = DownloadTaskRunner(
            dao = wrappedDao,
            transport = simpleTransport(),
            planResolver = simpleResolver(cover = RemoteArtifact.Url("https://cdn.example.com/c.jpg")),
            layout = layout,
            connectivity = ConnectivityDownloadNetworkPort(FakeConnectivityObserver(initial = true)),
            trackRefs = trackRefs,
            progress = DownloadProgressLedger(wrappedDao) { 5_000L },
            clock = { 5_000L },
            logger = DownloadLogger.NOOP,
        )
        workerJob = launch { runnerWithDelete.run(t.id) }
        workerJob.join()

        assertNull(dao.rows[t.id])
        assertFalse("Orphan audio file must be deleted when row was deleted", layout.audioFile(t.id, "mp3").exists())
        assertFalse("Orphan cover must be deleted when row was deleted", layout.coverFile(t.id, "mp3").exists())
        assertFalse("No .part resurrected for deleted row", layout.partFile(t.id).exists())
    }

    // ── #7-4: DownloadExecutorService stops zombie FGS when dispatch-blocked ──

    @Test
    fun `DownloadExecutorService stops FGS without batch-complete notification when QUEUED is wifi-blocked`() {
        val scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val scope = TestScope(scheduler)
        val workerScheduler = TestCoroutineScheduler()
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-fgs-wifi")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val signalFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
        val readyGen = MutableStateFlow<Long?>(1L)
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = signalFlow
            },
            scope = scope,
            workerDispatcher = StandardTestDispatcher(workerScheduler),
            clock = { 10_000L },
            readyCredentialGeneration = readyGen,
        )
        val app = RuntimeEnvironment.getApplication()
        val notifier = DownloadNotifier(app)
        stopKoin()
        startKoin {
            modules(
                module {
                    single { manager }
                    single { notifier }
                },
            )
        }
        try {
            runTest(scheduler) {
                scope.advanceUntilIdle()
                manager.enqueue(track("q1"), null)
                scope.advanceUntilIdle()
                assertTrue(manager.isDispatchBlocked())
                assertFalse(manager.hasActiveWorkers())

                val controller = Robolectric.buildService(DownloadExecutorService::class.java).create()
                val service = controller.get()
                scheduler.runCurrent()

                assertTrue(
                    "FGS must stopSelf when QUEUED rows are wifi-blocked with 0 active workers",
                    shadowOf(service).isStoppedBySelf,
                )
                val nm = app.getSystemService(NotificationManager::class.java)
                assertNull(
                    "Stopping due to dispatch block must NOT emit batch-complete notification",
                    shadowOf(nm).getNotification(DownloadNotifier.NOTIFICATION_ID_COMPLETED),
                )
                controller.destroy()
            }
        } finally {
            stopKoin()
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `DownloadExecutorService stays alive on unblocked 0-worker handoff and stops when wifi, credential, or switch blocks`() {
        val mainScheduler = TestCoroutineScheduler()
        val managerScheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(mainScheduler))
        val managerScope = TestScope(managerScheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-fgs-handoff")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = true }
        val signalFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
        val readyGen = MutableStateFlow<Long?>(1L)
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = signalFlow
            },
            scope = managerScope,
            workerDispatcher = StandardTestDispatcher(TestCoroutineScheduler()),
            clock = { 10_000L },
            readyCredentialGeneration = readyGen,
        )
        val app = RuntimeEnvironment.getApplication()
        val notifier = DownloadNotifier(app)
        stopKoin()
        startKoin {
            modules(
                module {
                    single { manager }
                    single { notifier }
                },
            )
        }
        try {
            runTest(mainScheduler) {
                managerScope.advanceUntilIdle()
                // Seed QUEUED row without advancing managerScheduler so hasActiveWorkers() == false
                // (exact 0-worker track handoff window) while dispatch is unblocked.
                dao.upsert(
                    DownloadEntity(
                        trackId = "q-handoff",
                        playlistId = null,
                        title = "Handoff",
                        artist = "",
                        state = DownloadState.QUEUED,
                        progress = 0f,
                        filePath = null,
                        bytes = 0L,
                        totalBytes = null,
                        coverPath = null,
                        lyricsPath = null,
                        downloadedAt = null,
                        error = null,
                        updatedAt = 1_000L,
                    ),
                )
                // Propagate DAO StateFlow into manager.downloads without waking pump
                // (so hasActiveWorkers() stays false, modelling the exact 0-worker handoff window).
                managerScope.runCurrent()
                assertEquals(1, manager.downloads.value.size)
                assertFalse(manager.hasActiveWorkers())
                assertFalse(manager.isDispatchBlocked())

                val ctrl1 = Robolectric.buildService(DownloadExecutorService::class.java).create()
                val svc1 = ctrl1.get()
                mainScheduler.runCurrent()
                assertFalse(
                    "Unblocked 0-worker track handoff must keep FGS alive",
                    shadowOf(svc1).isStoppedBySelf,
                )

                // Now flip onto metered network while 0 workers active -> dispatchBlocked flips true -> FGS stops
                connectivity.unmetered = false
                signalFlow.tryEmit(Unit)
                managerScope.runCurrent()
                mainScheduler.runCurrent()
                assertTrue(manager.isDispatchBlocked())
                assertTrue(
                    "Live transition to wifi-blocked with 0 workers must stop FGS",
                    shadowOf(svc1).isStoppedBySelf,
                )
                ctrl1.destroy()

                // Credential gate (readyCredentialGeneration == null) blocks dispatch and stops FGS
                connectivity.unmetered = true
                readyGen.value = null
                managerScope.runCurrent()
                assertTrue(manager.isDispatchBlocked())
                val ctrl2 = Robolectric.buildService(DownloadExecutorService::class.java).create()
                val svc2 = ctrl2.get()
                mainScheduler.runCurrent()
                assertTrue(
                    "FGS must stop when readyCredentialGeneration == null blocks dispatch",
                    shadowOf(svc2).isStoppedBySelf,
                )
                ctrl2.destroy()

                // pendingServerSwitch != null also blocks dispatch and stops FGS without batch-complete notification
                readyGen.value = 2L
                settings.setPendingServerSwitch("https://server-b.example/")
                managerScope.runCurrent()
                assertTrue(manager.isDispatchBlocked())
                val ctrl3 = Robolectric.buildService(DownloadExecutorService::class.java).create()
                val svc3 = ctrl3.get()
                mainScheduler.runCurrent()
                assertTrue(
                    "FGS must stop when pendingServerSwitch blocks dispatch",
                    shadowOf(svc3).isStoppedBySelf,
                )
                val nm = app.getSystemService(NotificationManager::class.java)
                assertNull(shadowOf(nm).getNotification(DownloadNotifier.NOTIFICATION_ID_COMPLETED))
                ctrl3.destroy()
            }
        } finally {
            stopKoin()
            managerScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `DownloadExecutorService does not swallow batch-complete notification on stale RUNNING row when wifi-blocked`() {
        val scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val scope = TestScope(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-fgs-stale-run")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
            },
            scope = scope,
            workerDispatcher = StandardTestDispatcher(TestCoroutineScheduler()),
            clock = { 10_000L },
            readyCredentialGeneration = MutableStateFlow(1L),
        )
        val app = RuntimeEnvironment.getApplication()
        val notifier = DownloadNotifier(app)
        stopKoin()
        startKoin {
            modules(
                module {
                    single { manager }
                    single { notifier }
                },
            )
        }
        try {
            runTest(scheduler) {
                scope.advanceUntilIdle()
                val controller = Robolectric.buildService(DownloadExecutorService::class.java).create()
                val service = controller.get()
                // Simulate stale Room snapshot: Track 1 still shown as RUNNING while worker already unregistered
                // and device is on cellular (wifi-blocked), with Track 2 QUEUED or no QUEUED tracks
                val now = System.currentTimeMillis()
                dao.upsert(
                    DownloadEntity(
                        trackId = "single-1",
                        playlistId = null,
                        title = "Single",
                        artist = "",
                        state = DownloadState.RUNNING,
                        progress = 1f,
                        filePath = null,
                        bytes = 100L,
                        totalBytes = 100L,
                        coverPath = null,
                        lyricsPath = null,
                        downloadedAt = null,
                        error = null,
                        updatedAt = now,
                    ),
                )
                scheduler.runCurrent()
                assertTrue(manager.isDispatchBlocked())
                assertFalse(manager.hasActiveWorkers())
                assertFalse(
                    "Must NOT stop FGS prematurely while Room snapshot still reports RUNNING",
                    shadowOf(service).isStoppedBySelf,
                )

                // Now Room emits COMPLETED: batch-complete notification must fire AND FGS stops
                dao.upsert(
                    dao.rows["single-1"]!!.copy(
                        state = DownloadState.COMPLETED,
                        filePath = "downloads/single-1.mp3",
                        downloadedAt = now + 50L,
                        updatedAt = now + 50L,
                    ),
                )
                scheduler.runCurrent()
                assertTrue(shadowOf(service).isStoppedBySelf)
                val nm = app.getSystemService(NotificationManager::class.java)
                assertNotNull(
                    "Batch-complete notification must fire once COMPLETED row arrives",
                    shadowOf(nm).getNotification(DownloadNotifier.NOTIFICATION_ID_COMPLETED),
                )
                controller.destroy()
            }
        } finally {
            stopKoin()
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

    // ── #7-5: cancelAll and purgeForServerSwitch abort in-flight enqueueAllBatch / enqueueAll ──

    @Test
    fun `cancelAll aborts in-flight enqueueAllBatch via bulkEnqueueEpoch so queue stays empty`() {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-bulk-cancel")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = MutableSharedFlow<Unit>()
            },
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 10_000L },
            readyCredentialGeneration = MutableStateFlow(1L),
        )
        runTest(scheduler) {
            try {
                scope.advanceUntilIdle()
                val tracks = (1..5).map { track("batch_$it") }
                var triggeredCancel = false
                dao.upsertHook = { entity ->
                    if (entity.trackId == "batch_1" && !triggeredCancel) {
                        triggeredCancel = true
                        manager.cancelAll()
                    }
                }
                val batchDeferred = async { manager.enqueueAllBatch(tracks, "pl-batch") }
                scope.advanceUntilIdle()
                val results = batchDeferred.await()

                assertTrue("Batch must stop early with SKIPPED after cancelAll", EnqueueResult.SKIPPED in results)
                assertTrue("Remaining tracks must not all be processed", results.size < tracks.size)
                assertTrue("Queue must remain completely empty after cancelAll", dao.rows.isEmpty())

                // Subsequent enqueueAllBatch after cancelAll completes must succeed under the new epoch
                dao.upsertHook = null
                val nextResults = manager.enqueueAllBatch(listOf(track("after_1"), track("after_2")), "pl-next")
                assertEquals(listOf(EnqueueResult.ENQUEUED, EnqueueResult.ENQUEUED), nextResults)
                assertEquals(setOf("after_1", "after_2"), dao.rows.keys)

                // Non-suspend enqueueAll is also immediately fenced by bulkEnqueueEpoch when cancelAll follows
                manager.enqueueAll((1..5).map { track("async_$it") }, "pl-async")
                manager.cancelAll()
                scope.advanceUntilIdle()
                assertTrue("enqueueAll must not refill queue after cancelAll", dao.rows.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `purgeForServerSwitch aborts in-flight enqueueAllBatch even after pendingServerSwitch clears`() {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-bulk-switch")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = MutableSharedFlow<Unit>()
            },
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 10_000L },
            readyCredentialGeneration = MutableStateFlow(1L),
        )
        runTest(scheduler) {
            try {
                scope.advanceUntilIdle()
                val tracks = (1..4).map { track("sw_$it") }
                val enteredSecond = CompletableDeferred<Unit>()
                val allowSecond = CompletableDeferred<Unit>()
                dao.byTrackIdHook = { id ->
                    if (id == "sw_2" && !enteredSecond.isCompleted) {
                        enteredSecond.complete(Unit)
                        allowSecond.await()
                    }
                }
                val batchDeferred = async { manager.enqueueAllBatch(tracks, "pl-old") }
                scope.runCurrent()
                enteredSecond.await()
                // sw_1 is already enqueued; sw_2 is suspended inside opLocks.mutex("sw_2")?
                // Wait: byTrackIdHook runs inside opLocks.mutex("sw_2"), so release it once purge starts waiting,
                // OR trigger purge right after sw_1 finishes (before sw_2 acquires lock):
                // Release sw_2 so purgeForServerSwitch can acquire opLocks.withAllLocked after sw_2,
                // and verify sw_3 / sw_4 are aborted even though pendingServerSwitch is cleared!
                val purgeDeferred = async {
                    manager.withServerSwitchBarrier { purge ->
                        settings.setPendingServerSwitch("https://server-b.example/")
                        purge()
                        settings.setPendingServerSwitch(null)
                    }
                }
                scope.runCurrent()
                allowSecond.complete(Unit)
                dao.byTrackIdHook = null
                purgeDeferred.await()
                val results = batchDeferred.await()
                scope.advanceUntilIdle()

                assertTrue("Batch must abort with SKIPPED on bulkEnqueueEpoch bump", EnqueueResult.SKIPPED in results)
                assertTrue("No old-server tracks may leak after purgeForServerSwitch", dao.rows.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    // ── #7-6: waitingForWifi eliminates Room StateFlow lag race on networkSignal & wifiOnly ──

    @Test
    fun `networkSignal wakes wifi-blocked pump even when Room downloads StateFlow lags behind DAO`() {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-lag-net")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val signalFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = signalFlow
            },
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 10_000L },
            readyCredentialGeneration = MutableStateFlow(1L),
        )
        runTest(scheduler) {
            try {
                scope.advanceUntilIdle()
                assertTrue(manager.downloadsLoaded.value)
                assertTrue(manager.downloads.value.isEmpty())

                // Simulate Room StateFlow lag: DAO commits QUEUED row, but downloads.value stays stale emptyList()
                dao.suppressFlowEmit = true
                assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("lag_net"), null))
                scope.advanceUntilIdle()
                assertTrue("StateFlow deliberately still stale/empty", manager.downloads.value.isEmpty())
                assertEquals(DownloadState.QUEUED, dao.rows["lag_net"]?.state)

                // Switch to Wi-Fi and fire networkSignal while downloads.value is STILL stale empty!
                connectivity.unmetered = true
                signalFlow.tryEmit(Unit)
                scope.advanceUntilIdle()

                assertEquals(
                    "waitingForWifi must wake pump despite stale downloads.value",
                    DownloadState.COMPLETED,
                    dao.rows["lag_net"]?.state,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `wifiOnly toggle off wakes wifi-blocked pump even when Room downloads StateFlow lags behind DAO`() {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-lag-wifi")) { Long.MAX_VALUE }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
            },
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 10_000L },
            readyCredentialGeneration = MutableStateFlow(1L),
        )
        runTest(scheduler) {
            try {
                scope.advanceUntilIdle()
                assertTrue(manager.downloadsLoaded.value)

                // Simulate Room StateFlow lag
                dao.suppressFlowEmit = true
                assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("lag_wifi"), null))
                scope.advanceUntilIdle()
                assertTrue(manager.downloads.value.isEmpty())
                assertEquals(DownloadState.QUEUED, dao.rows["lag_wifi"]?.state)

                // User disables wifiOnly while downloads.value is STILL stale empty
                settings.setWifiOnly(false)
                scope.advanceUntilIdle()

                assertEquals(
                    "wifiOnly=false must wake pump despite stale downloads.value",
                    DownloadState.COMPLETED,
                    dao.rows["lag_wifi"]?.state,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    // ── #7-8: DownloadLayout.extFromUrl tolerates malformed percent escapes ──

    @Test
    fun `DownloadLayout extFromUrl tolerates malformed percent escapes without throwing`() {
        val layout = DownloadLayout(tmp.newFolder("dl-ext-url")) { Long.MAX_VALUE }
        assertEquals("flac", layout.extFromUrl("https://cdn.example.com/100%ZZ.flac"))
        assertEquals("mp3", layout.extFromUrl("https://cdn.example.com/50%.mp3"))
        assertEquals("ogg", layout.extFromUrl("https://cdn.example.com/%%20.ogg"))
        assertNull(layout.extFromUrl("https://cdn.example.com/track%2"))
        assertNull(layout.extFromUrl("not-a-url%ZZ"))
    }

    // ── #27-2: pumpOnce Dekker wifiBlocked recheck exception must not leak waitingForWifi=true ──

    @Test
    fun `pumpOnce clears waitingForWifi when Dekker wifiBlocked recheck throws transient DataStore IOException`() {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val dao = InMemoryDownloadDao()
        val layout = DownloadLayout(tmp.newFolder("dl-dekker-io")) { Long.MAX_VALUE }
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        var armed = false
        var recheckThrows = 0
        var managerRef: TrackDownloadManager? = null
        val prefsState = MutableStateFlow<Preferences>(
            preferencesOf(SettingsRepository.KEY_WIFI_ONLY to true),
        )
        val flakyStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                if (armed && managerRef?.isWaitingForWifiForTest == true) {
                    armed = false
                    recheckThrows++
                    throw kotlinx.io.IOException("transient DataStore read error")
                }
                emit(prefsState.value)
            }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                val next = transform(prefsState.value)
                prefsState.value = next
                return next
            }
        }
        val settings = SettingsRepository(flakyStore, MapSharedPreferences())
        val manager = TrackDownloadManager(
            dao = dao,
            transport = simpleTransport(),
            planResolver = simpleResolver(),
            layout = layout,
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = object : NetworkChangeSignal {
                override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
            },
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 10_000L },
            readyCredentialGeneration = MutableStateFlow(1L),
        ).also { managerRef = it }
        runTest(scheduler) {
            try {
                scope.runCurrent()
                assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("dekker_io"), null))
                // Arm throw after enqueue() finishes so only pumpOnce()'s Dekker recheck
                // (while waitingForWifi == true) triggers the transient DataStore IOException.
                armed = true
                scope.runCurrent()

                assertEquals(
                    "Injected IOException must trigger inside Dekker wifiBlocked() recheck",
                    1,
                    recheckThrows,
                )
                // waitingForWifi MUST be cleared by finally even though the recheck threw IOException
                assertFalse(
                    "waitingForWifi must not leak true after transient DataStore error",
                    manager.isWaitingForWifiForTest,
                )

                // Network becomes unmetered during pump retry backoff -> next iteration completes cleanly
                connectivity.unmetered = true
                scope.advanceTimeBy(1_100L)
                scope.advanceUntilIdle()
                assertFalse(manager.isWaitingForWifiForTest)
                assertEquals(DownloadState.COMPLETED, dao.rows["dekker_io"]?.state)
            } finally {
                scope.cancel()
            }
        }
    }
}
