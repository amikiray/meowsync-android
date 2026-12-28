package io.github.aimkiray.meowsync

import android.app.Application
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakeSyncApi
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.PlaylistTombstoneEntity
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.ConnectivityDownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.DownloadProgressLedger
import io.github.aimkiray.meowsync.core.download.DownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadTransport
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.download.NetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.RemoteArtifact
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.PrefetcherCore
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.playback.testSettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import io.github.aimkiray.meowsync.feature.player.LyricsViewModel
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression suite for Android background battery drain root causes:
 * - ServerReachability background gating, offline skip, and exponential backoff;
 * - SyncRepository offline/background retry bounds and foreground flush recovery;
 * - PlaybackController background/paused polling halt, idle unbind, and task-removal stop;
 * - LyricsViewModel 120ms interpolation halt in background and while paused;
 * - PrefetcherCore suppression when queue is paused / cold-restored;
 * - DownloadProgressLedger time-bounded throttling on high-speed downloads;
 * - TrackDownloadManager ignoring network capability churn when download queue is empty.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundBatteryOptimizationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-bat", "Battery")

    private fun track(id: String) = Track(id = id, name = "Track $id", dt = 240_000)

    private fun shellController(): MediaController {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
        val unsafe = field.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(MediaController::class.java) as MediaController
    }

    private fun <T> SettableFuture<T>.setOffThread(value: T) {
        Thread { set(value) }.apply { start(); join() }
    }

    // ── 1. ServerReachability ──────────────────────────────────────────────

    @Test
    fun `ServerReachability stops all probing in background and resumes on foreground`() = runBlocking {
        val pings = AtomicInteger(0)
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    pings.incrementAndGet()
                    return MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
                }
            }
            start()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = FakeServerUrlStore(server.url("/"))
            val fg = MutableStateFlow(false)
            val reach = ServerReachability(
                pingRepository = { PingRepository(OkHttpClient(), JsonUtil.json) },
                serverUrlProvider = store,
                connectivity = FakeConnectivityObserver(initial = true),
                scope = scope,
                isForeground = fg,
            )

            // Background: even explicit noteFailure must not fire pings while backgrounded
            reach.noteFailure()
            delay(400)
            assertEquals("No pings allowed in background", 0, pings.get())

            // Return to foreground: probes immediately
            fg.value = true
            withTimeout(5_000) {
                while (pings.get() == 0) delay(20)
            }
            assertEquals(1, pings.get())

            // Back to background: failure pokes stay quiet again
            fg.value = false
            delay(100)
            val before = pings.get()
            reach.noteFailure()
            delay(400)
            assertEquals("No pings after returning to background", before, pings.get())
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun `ServerReachability skips network probe when offline and probes when online returns`() = runBlocking {
        val pings = AtomicInteger(0)
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    pings.incrementAndGet()
                    return MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
                }
            }
            start()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val connectivity = FakeConnectivityObserver(initial = false)
            val store = FakeServerUrlStore(server.url("/"))
            val reach = ServerReachability(
                pingRepository = { PingRepository(OkHttpClient(), JsonUtil.json) },
                serverUrlProvider = store,
                connectivity = connectivity,
                scope = scope,
            )

            withTimeout(5_000) { reach.reachable.first { !it } }
            delay(300)
            assertEquals("Offline device must not issue /ping requests", 0, pings.get())

            connectivity.onlineFlow.value = true
            withTimeout(5_000) { reach.reachable.first { it } }
            assertEquals(1, pings.get())
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun `ServerReachability unreachable backoff scales exponentially up to 60s`() {
        assertEquals(6_000L, ServerReachability.nextProbeIntervalMs(reachable = false, unreachableStreak = 1))
        assertEquals(12_000L, ServerReachability.nextProbeIntervalMs(reachable = false, unreachableStreak = 2))
        assertEquals(24_000L, ServerReachability.nextProbeIntervalMs(reachable = false, unreachableStreak = 3))
        assertEquals(48_000L, ServerReachability.nextProbeIntervalMs(reachable = false, unreachableStreak = 4))
        assertEquals(60_000L, ServerReachability.nextProbeIntervalMs(reachable = false, unreachableStreak = 5))
        assertEquals(60_000L, ServerReachability.nextProbeIntervalMs(reachable = true, unreachableStreak = 0))
    }

    // ── 2. SyncRepository ──────────────────────────────────────────────────

    @Test
    fun `SyncRepository stops offline push immediately and bounds background push retries`() = runTest {
        val store = FakeSyncStore()
        val api = FakeSyncApi()
        val connectivity = FakeConnectivityObserver(initial = false)
        val fg = MutableStateFlow(false)
        val syncScope = TestScope(testScheduler)
        val repo = SyncRepository(
            api = api,
            store = store,
            applier = SyncApplier(),
            json = JsonUtil.json,
            connectivity = connectivity,
            appScope = syncScope,
            initiallyReady = true,
            isForeground = fg,
        )
        repo.pushDebounceMs = 100L
        repo.retryBaseMs = 100L
        var pushAttempts = 0
        api.pushResponder = {
            pushAttempts++
            throw IOException("server unreachable")
        }

        // Offline: zero push attempts even over 10 minutes
        store.putTombstone(PlaylistTombstoneEntity("a", deletedAt = 100, pushed = false))
        repo.requestPush()
        advanceTimeBy(600_000L)
        runCurrent()
        assertEquals(0, pushAttempts)

        // Online in background: capped at maxPushRetriesBackground (2), never loops forever
        connectivity.onlineFlow.value = true
        repo.requestPush()
        advanceTimeBy(600_000L)
        runCurrent()
        assertEquals(SyncRepository.MAX_PUSH_RETRIES_BACKGROUND, pushAttempts)

        // Returning to foreground flushes pending dirty tombstone even within foregroundPullMs
        var nowMs = 1_000_000L
        repo.clock = { nowMs }
        api.pullPages += SyncPullResponse(code = 200)
        api.pushResponder = { req ->
            pushAttempts++
            SyncPushResponse(code = 200, applied = req.changes.map { it.key })
        }
        fg.value = true
        repo.onForeground()
        advanceTimeBy(500L)
        runCurrent()
        assertTrue("Pending push must flush on foreground return", store.tombs["a"]!!.pushed)
    }

    @Test
    fun `SyncRepository skips background pull retries and caps foreground pull retries`() = runTest {
        val store = FakeSyncStore()
        val api = FakeSyncApi()
        val connectivity = FakeConnectivityObserver(initial = true)
        val fg = MutableStateFlow(false)
        val syncScope = TestScope(testScheduler)
        val repo = SyncRepository(
            api = api,
            store = store,
            applier = SyncApplier(),
            json = JsonUtil.json,
            connectivity = connectivity,
            appScope = syncScope,
            initiallyReady = true,
            isForeground = fg,
        )
        var nowMs = 1_000_000L
        repo.clock = { nowMs }
        repo.pullRetryMs = 1_000L
        var pullAttempts = 0
        api.pullHook = {
            pullAttempts++
            throw IOException("unreachable")
        }

        // Background: initial start pull fails once, schedules 0 retries over 10 minutes
        repo.start()
        runCurrent()
        assertEquals(1, pullAttempts)
        advanceTimeBy(600_000L)
        runCurrent()
        assertEquals("Background must not schedule periodic pull retries", 1, pullAttempts)

        // Foreground: even within foregroundPullMs, deferred background failure recovers immediately
        // and foreground retries remain bounded to 1 + MAX_PULL_RETRIES_FOREGROUND attempts total
        pullAttempts = 0
        fg.value = true
        nowMs += 5_000L // deliberately < foregroundPullMs (60s)
        repo.onForeground()
        advanceTimeBy(600_000L)
        runCurrent()
        assertEquals(1 + SyncRepository.MAX_PULL_RETRIES_FOREGROUND, pullAttempts)
    }

    // ── 3. PlaybackController ──────────────────────────────────────────────

    @Test
    fun `PlaybackController halts 500ms polling when paused or in background and unbinds idle service`() =
        runTest {
            val scheduler = testScheduler
            Dispatchers.setMain(StandardTestDispatcher(scheduler))
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
            try {
                val fg = MutableStateFlow(true)
                val qm = QueueManager(
                    FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(), scope,
                )
                val player = FakeQueuePlayer()
                qm.attachPlayer(player)
                val app: Application = RuntimeEnvironment.getApplication()
                val controller = PlaybackController(
                    context = app,
                    queueManager = qm,
                    settings = testSettingsRepository(),
                    prefetcher = StreamPrefetcher(
                        qm,
                        StreamUrlResolver(
                            music = MusicRepository(FakeMeowSyncApi(), JsonUtil.json),
                            downloads = FakeLocalFileLocator(),
                            settings = testSettingsRepository(),
                            connectivity = io.github.aimkiray.meowsync.core.playback.FakeConnectivityObserver(),
                            registry = TrackRegistry(),
                            baseUrlStore = io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(),
                            prober = testArtifactProber(
                                FakeMeowSyncApi(),
                                io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(),
                            ),
                        ),
                        OkHttpClient(),
                        io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(),
                        scope,
                    ),
                    scope = scope,
                    isForeground = fg,
                )
                controller.backgroundUnbindGraceMs = 2_000L
                val released = mutableListOf<MediaController>()
                controller.controllerReleaser = { released += it }
                var builds = 0
                val f1 = SettableFuture.create<MediaController>()
                val f2 = SettableFuture.create<MediaController>()
                val queue = ArrayDeque(listOf(f1, f2))
                controller.futureFactory = {
                    builds++
                    queue.removeFirst()
                }
                var pollCount = 0
                controller.pollSampler = {
                    pollCount++
                    Triple(1_000L, 2_000L, qm.queueState.value.current?.queueId)
                }

                // Connect controller while queue is paused
                qm.playQueue(listOf(track("1")), 0, src, playWhenReady = false)
                scheduler.advanceTimeBy(PlaybackController.RECONNECT_INITIAL_MS + 1)
                val ctrl1 = shellController()
                f1.setOffThread(ctrl1)
                scheduler.runCurrent()
                assertEquals(1, builds)
                assertEquals(1, pollCount)

                // Paused in foreground: 0 additional polls over 60 seconds
                scheduler.advanceTimeBy(60_000L)
                scheduler.runCurrent()
                assertEquals("Paused foreground must not poll every 500ms", 1, pollCount)

                // Playing in foreground: polls resume
                qm.play()
                scheduler.runCurrent()
                scheduler.advanceTimeBy(PlaybackController.POSITION_POLL_MS * 3)
                scheduler.runCurrent()
                assertTrue("Active foreground playback must poll", pollCount >= 4)

                // Playing in background: polls stop, controller stays bound
                fg.value = false
                scheduler.runCurrent()
                val pollsAtBg = pollCount
                scheduler.advanceTimeBy(60_000L)
                scheduler.runCurrent()
                assertEquals("Background playback must not run 500ms UI poll", pollsAtBg, pollCount)
                assertTrue("Active playback must stay bound", released.isEmpty())

                // Pause in background: unbinds after grace period and does NOT respawn zombie service
                qm.pause()
                scheduler.runCurrent()
                scheduler.advanceTimeBy(controller.backgroundUnbindGraceMs + 100L)
                scheduler.runCurrent()
                assertEquals(1, released.size)
                assertTrue(released[0] === ctrl1)

                // Even with non-empty queue, stays unbound in background
                scheduler.advanceTimeBy(60_000L)
                scheduler.runCurrent()
                assertEquals("Idle background must not respawn service", 1, builds)

                // Return to foreground: reconnects cleanly
                fg.value = true
                scheduler.runCurrent()
                assertEquals(2, builds)
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `PlaybackController releaseForServiceStop blocks zombie respawn until explicit play`() =
        runTest {
            val scheduler = testScheduler
            Dispatchers.setMain(StandardTestDispatcher(scheduler))
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
            try {
                val fg = MutableStateFlow(true)
                val qm = QueueManager(
                    FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(), scope,
                )
                qm.attachPlayer(FakeQueuePlayer())
                val app: Application = RuntimeEnvironment.getApplication()
                val controller = PlaybackController(
                    context = app,
                    queueManager = qm,
                    settings = testSettingsRepository(),
                    prefetcher = StreamPrefetcher(
                        qm,
                        StreamUrlResolver(
                            music = MusicRepository(FakeMeowSyncApi(), JsonUtil.json),
                            downloads = FakeLocalFileLocator(),
                            settings = testSettingsRepository(),
                            connectivity = io.github.aimkiray.meowsync.core.playback.FakeConnectivityObserver(),
                            registry = TrackRegistry(),
                            baseUrlStore = io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(),
                            prober = testArtifactProber(
                                FakeMeowSyncApi(),
                                io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(),
                            ),
                        ),
                        OkHttpClient(),
                        io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(),
                        scope,
                    ),
                    scope = scope,
                    isForeground = fg,
                )
                val released = mutableListOf<MediaController>()
                controller.controllerReleaser = { released += it }
                var builds = 0
                val f1 = SettableFuture.create<MediaController>()
                val f2 = SettableFuture.create<MediaController>()
                val futures = ArrayDeque(listOf(f1, f2))
                controller.futureFactory = {
                    builds++
                    futures.removeFirst()
                }
                controller.pollSampler = { Triple(0L, 0L, null) }

                qm.playQueue(listOf(track("1")), 0, src, playWhenReady = false)
                scheduler.advanceTimeBy(PlaybackController.RECONNECT_INITIAL_MS + 1)
                val ctrl1 = shellController()
                f1.setOffThread(ctrl1)
                scheduler.runCurrent()
                assertEquals(1, builds)

                // Simulate onTaskRemoved race (even before isForeground flips to false)
                controller.releaseForServiceStop()
                scheduler.runCurrent()
                assertEquals(1, released.size)
                scheduler.advanceTimeBy(60_000L)
                scheduler.runCurrent()
                assertEquals("Task removal must not respawn service even with non-empty queue", 1, builds)

                // External playback resume (e.g. Bluetooth/notification while backgrounded,
                // bypassing controller.ensureServiceUp) must clear stoppedByTaskRemoval and
                // reconnect cleanly without spinning on Dispatchers.Main.
                fg.value = false
                scheduler.runCurrent()
                qm.play()
                scheduler.runCurrent()
                assertEquals(2, builds)
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
            }
        }

    // ── 4. LyricsViewModel ─────────────────────────────────────────────────

    @Test
    fun `LyricsViewModel stops 120ms tick in background and while paused`() = runTest {
        val scheduler = testScheduler
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val fg = MutableStateFlow(true)
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val api = FakeMeowSyncApi().apply {
            externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
            manualLyricHandler = { throw ApiException(404, "no bind", 404) }
        }
        val qm = QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), settings, scope)
        val app: Application = RuntimeEnvironment.getApplication()
        val base = "http://test.local/".toHttpUrl()
        val controller = PlaybackController(
            context = app,
            queueManager = qm,
            settings = settings,
            prefetcher = StreamPrefetcher(
                qm,
                StreamUrlResolver(
                    music = MusicRepository(FakeMeowSyncApi(), JsonUtil.json),
                    downloads = FakeLocalFileLocator(),
                    settings = settings,
                    connectivity = io.github.aimkiray.meowsync.core.playback.FakeConnectivityObserver(),
                    registry = TrackRegistry(),
                    baseUrlStore = io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(base),
                    prober = testArtifactProber(
                        FakeMeowSyncApi(),
                        io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(base),
                    ),
                ),
                OkHttpClient(),
                io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(base),
                scope,
            ),
            scope = scope,
            isForeground = fg,
        )
        controller.futureFactory = { Futures.immediateFailedFuture(RuntimeException("no-service")) }
        val playbackFlow = MutableStateFlow(PlaybackUiState.IDLE)
        val vm = LyricsViewModel(
            controller = controller,
            lyrics = LyricsRepository(api, MusicRepository(api, JsonUtil.json), FakeLocalFileLocator(), JsonUtil.json),
            serverUrlStore = io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(base),
            settings = settings,
            appScope = scope,
            localCovers = DownloadedCoverIndex(FakeLocalFileLocator(), flowOf(emptyList()), scope),
            playbackSource = playbackFlow,
            isForeground = fg,
        )
        try {
            qm.playQueue(listOf(track("100")), 0, src)
            scheduler.runCurrent()
            val qid = qm.queueState.value.current!!.queueId

            // Playing in background: tick coroutine must not run
            fg.value = false
            playbackFlow.value = PlaybackUiState(
                isPlaying = true,
                playWhenReady = true,
                positionMs = 10_000L,
                speed = 1f,
                progressOwnerQueueId = qid,
            )
            scheduler.runCurrent()
            val posInBg = vm.lyricPositionMs.value.positionMs
            Thread.sleep(150) // allow wall monotonic clock elapsed > 0
            scheduler.advanceTimeBy(LyricsViewModel.LYRIC_TICK_MS * 10)
            scheduler.runCurrent()
            assertEquals("Background must not advance lyric interpolation", posInBg, vm.lyricPositionMs.value.positionMs)

            // Paused in foreground: tick coroutine must not run
            fg.value = true
            playbackFlow.value = playbackFlow.value.copy(isPlaying = false, playWhenReady = false)
            scheduler.runCurrent()
            val posPaused = vm.lyricPositionMs.value.positionMs
            Thread.sleep(150)
            scheduler.advanceTimeBy(LyricsViewModel.LYRIC_TICK_MS * 10)
            scheduler.runCurrent()
            assertEquals("Paused foreground must not advance lyric interpolation", posPaused, vm.lyricPositionMs.value.positionMs)
        } finally {
            vm.getCloseable<AutoCloseable>(
                "androidx.lifecycle.viewmodel.internal.ViewModelCoroutineScope.JOB_KEY",
            )?.close()
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

    // ── 5. PrefetcherCore ──────────────────────────────────────────────────

    @Test
    fun `PrefetcherCore does not hit network for paused cold-restored queue until play`() = runTest {
        val api = FakeMeowSyncApi()
        val songUrls = mutableListOf<String>()
        api.neteaseHandler = { _, params ->
            val id = params["id"] ?: "0"
            songUrls += id
            JsonUtil.json.parseToJsonElement(
                JsonUtil.json.encodeToString(
                    SongUrlResponse(200, listOf(SongUrlItem(id = id, url = "https://cdn.x/$id.mp3"))),
                ),
            ).jsonObject
        }
        val registry = TrackRegistry()
        val base = "http://test.local/base/".toHttpUrl()
        val resolver = StreamUrlResolver(
            music = MusicRepository(api, JsonUtil.json),
            downloads = FakeLocalFileLocator(),
            settings = testSettingsRepository(),
            connectivity = io.github.aimkiray.meowsync.core.playback.FakeConnectivityObserver(online = true),
            registry = registry,
            baseUrlStore = io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(base),
            prober = testArtifactProber(api, io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore(base)),
        )
        val qm = QueueManager(
            FakeQueueSnapshotDao(), JsonUtil.json, registry, testSettingsRepository(), backgroundScope,
        )
        val pf = PrefetcherCore(qm, resolver, backgroundScope)
        val warmed = mutableListOf<String>()
        pf.warmFirstByte = { _, url, _ -> warmed += url }
        pf.start()

        // Paused queue (like cold-start restoreSnapshot): 0 network calls
        qm.playQueue(listOf(track("1"), track("2"), track("3")), startIndex = 1, source = src, playWhenReady = false)
        runCurrent()
        assertTrue("Paused queue must not resolve neighbors", songUrls.isEmpty())
        assertTrue("Paused queue must not warm neighbors", warmed.isEmpty())

        // User starts playback: neighbor prefetch runs immediately
        qm.play()
        runCurrent()
        assertEquals(listOf("3", "1"), songUrls)
        assertEquals(listOf("https://cdn.x/3.mp3", "https://cdn.x/1.mp3"), warmed)
    }

    // ── 6. DownloadProgressLedger ──────────────────────────────────────────

    @Test
    fun `DownloadProgressLedger enforces time floor on high-speed downloads above 256KB`() = runTest {
        val persisted = mutableListOf<Long>()
        val dao = object : DownloadDao by FakeDownloadDao() {
            override suspend fun updateProgressIfRunning(
                trackId: String,
                progress: Float,
                bytes: Long,
                totalBytes: Long?,
            ): Int {
                persisted += bytes
                return 1
            }
        }
        var clockMs = 1_700_000_000_000L
        val ledger = DownloadProgressLedger(dao) { clockMs }
        val total = 50L * 1024 * 1024

        // Simulate 50 chunks of 512KB arriving every 5ms (high-speed LAN = 100 MB/s)
        for (i in 0 until 50) {
            ledger.persist("t-fast", bytes = i * 512L * 1024L, total = total)
            clockMs += 5L
        }
        // Only the initial 0-byte frame should persist within the 300ms window
        assertEquals(listOf(0L), persisted)

        // Once 300ms elapsed, next chunk persists
        clockMs += 60L
        ledger.persist("t-fast", bytes = 26L * 1024 * 1024, total = total)
        assertEquals(2, persisted.size)

        // Final completion frame always persists immediately regardless of window
        clockMs += 5L
        ledger.persist("t-fast", bytes = total, total = total)
        assertEquals(3, persisted.size)
        assertEquals(total, persisted.last())
    }

    // ── 7. TrackDownloadManager empty-queue network churn ──────────────────

    @Test
    fun `TrackDownloadManager ignores network capability churn when download queue is empty`() = runTest {
        val scheduler = TestCoroutineScheduler()
        val scope = TestScope(scheduler)
        val dispatcher = StandardTestDispatcher(scheduler)
        val byStateQueries = AtomicInteger(0)
        val backingDao = FakeDownloadDao()
        val countingDao = object : DownloadDao by backingDao {
            override suspend fun byState(states: List<DownloadState>): List<DownloadEntity> {
                if (DownloadState.QUEUED in states) byStateQueries.incrementAndGet()
                return backingDao.byState(states)
            }
        }
        val signalFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
        val signal = object : NetworkChangeSignal {
            override val changes = signalFlow
        }
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = true }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val manager = TrackDownloadManager(
            dao = countingDao,
            transport = object : DownloadTransport {
                override suspend fun download(
                    url: String,
                    partFile: io.github.aimkiray.meowsync.core.download.PlatformFile,
                    onStart: suspend (Long?) -> Unit,
                    onProgress: suspend (Long, Long?) -> Unit,
                ) = error("unused")
            },
            planResolver = object : DownloadPlanResolver {
                override suspend fun audioUrl(trackId: String, track: Track?) = error("unused")
                override suspend fun coverArtifact(track: Track?): RemoteArtifact? = null
                override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? = null
            },
            layout = DownloadLayout(tmp.newFolder("dl-empty")) { Long.MAX_VALUE },
            settings = settings,
            connectivity = ConnectivityDownloadNetworkPort(connectivity),
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() {}
                override fun requestStop() {}
            },
            networkSignal = signal,
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { 1_000L },
            readyCredentialGeneration = MutableStateFlow(0L),
        )
        try {
            scope.advanceUntilIdle()
            assertTrue(manager.downloadsLoaded.value)
            val queriesAfterBoot = byStateQueries.get()

            // Fire 10 network capability jitter events while download queue is empty
            repeat(10) {
                signalFlow.tryEmit(Unit)
                scope.runCurrent()
            }
            assertEquals(
                "Empty download queue must not query SQLite on network signal jitter",
                queriesAfterBoot,
                byStateQueries.get(),
            )
        } finally {
            scope.cancel()
        }
    }
}
