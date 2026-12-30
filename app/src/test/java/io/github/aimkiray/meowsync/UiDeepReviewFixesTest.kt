package io.github.aimkiray.meowsync

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.Futures
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakePlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.core.model.ServerPlaylistResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistsResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.InMemoryCookieStore
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.PingResult
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi as PlaybackFakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.themepack.TestZipBuilder
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.awaitRealCondition
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import io.github.aimkiray.meowsync.feature.home.HomeViewModel
import io.github.aimkiray.meowsync.feature.onboarding.pingErrorMessage
import io.github.aimkiray.meowsync.feature.playlist.PlaylistAppendResult
import io.github.aimkiray.meowsync.feature.playlist.PlaylistDoc
import io.github.aimkiray.meowsync.feature.playlist.PlaylistDocEdit
import io.github.aimkiray.meowsync.feature.playlist.PlaylistViewModel
import io.github.aimkiray.meowsync.feature.settings.SettingsViewModel
import io.github.aimkiray.meowsync.feature.settings.formatPingTestResult
import io.github.aimkiray.meowsync.feature.settings.stagePickedFileStream
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.ServerPlaylistEvents
import io.github.aimkiray.meowsync.ui.components.ipodMenuCanPopBack
import io.github.aimkiray.meowsync.ui.components.longMenuHomeAllowed
import io.github.aimkiray.meowsync.ui.ipod.CoverFlowMode
import io.github.aimkiray.meowsync.ui.ipod.CoverFlowSelectionState
import io.github.aimkiray.meowsync.ui.ipod.IPOD_COMMITTED_SCRUB_TIMEOUT_MS
import io.github.aimkiray.meowsync.ui.ipod.IpodControlLane
import io.github.aimkiray.meowsync.ui.ipod.IpodHomePage
import io.github.aimkiray.meowsync.ui.ipod.IpodNowPlayingControlState
import io.github.aimkiray.meowsync.ui.ipod.IpodVolumeUiState
import io.github.aimkiray.meowsync.ui.ipod.resetCoverFlowOnPageLeave
import io.github.aimkiray.meowsync.ui.ipod.unwindCoverFlowPlayingWithoutQueue
import io.github.aimkiray.meowsync.ui.nav.Routes
import io.github.aimkiray.meowsync.ui.nav.shouldDeliverPending
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression suite for deep UI/feature audit fixes (#6-1 through #6-8).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class UiDeepReviewFixesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var appScope: CoroutineScope

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        appScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
    }

    @After
    fun tearDown() {
        appScope.cancel()
        Dispatchers.resetMain()
    }

    // ── #6-1: SettingsViewModel PingResult identity check ────────

    @Test
    fun `formatPingTestResult maps null, Ok, and every Fail subtype accurately`() {
        assertEquals("未配置服务器地址", formatPingTestResult(null))
        assertEquals("连接正常", formatPingTestResult(PingResult.Ok))

        val fails = listOf(
            PingResult.Fail.InvalidUrl,
            PingResult.Fail.Timeout,
            PingResult.Fail.Tls,
            PingResult.Fail.CleartextBlocked,
            PingResult.Fail.Unreachable,
            PingResult.Fail.Http(502),
            PingResult.Fail.BadResponse,
        )
        for (fail in fails) {
            assertEquals(pingErrorMessage(fail), formatPingTestResult(fail))
        }
    }

    // ── #6-2: Theme-pack picker cancellation & VM cleanup ────────

    @Test
    fun `android stagePickedFileStream deletes partial file on cancellation`() {
        val dest = tmp.newFolder("stage").toOkioPath() / "pick-cancel.zip"
        val payload = ByteArray(128) { it.toByte() }
        var checks = 0
        var caughtCancel = false
        try {
            stagePickedFileStream(
                openInput = { ByteArrayInputStream(payload) },
                dest = dest,
                maxBytes = 1024L,
                chunkBytes = 16,
                isCancelled = { ++checks >= 3 },
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertFalse(FileSystem.SYSTEM.exists(dest))
    }

    @Test
    fun `importThemePack cleans up staged temp file even after viewModelScope is cancelled`() =
        runTest(scheduler) {
            val packStore = ThemePackStore(
                FileSystem.SYSTEM,
                tmp.newFolder("themes").toOkioPath(),
                tmp.newFolder("scratch").toOkioPath(),
            )
            val vm = SettingsViewModel(
                settings = fakeSettingsRepository(),
                api = FakeMeowSyncApi(),
                sessionManager = SessionManager(SessionCookieJar(InMemoryCookieStore())),
                pingRepository = PingRepository(OkHttpClient(), JsonUtil.json),
                json = JsonUtil.json,
                appScope = appScope,
                themePackStore = packStore,
            )
            val staged = tmp.newFile("pick-leaked.zip").toOkioPath()
            FileSystem.SYSTEM.write(staged) {
                write(
                    TestZipBuilder.qqPack(
                        TestZipBuilder.configTxt(
                            "back_color" to "#000000",
                            "skin_floor_color" to "#e9e4ef",
                            "skin_highlight_color" to "#c498e0",
                            "skin_text_main_color" to "#5b3e77",
                            "skin_mask_color" to "#1f5b3e77",
                        ),
                    ),
                )
            }
            assertTrue(FileSystem.SYSTEM.exists(staged))

            // Simulate navigating away from SettingsScreen just before picker callback arrives.
            vm.viewModelScope.cancel()
            vm.importThemePack(staged, "10006048.zip")
            advanceUntilIdle()
            awaitRealCondition { !FileSystem.SYSTEM.exists(staged) }

            assertFalse(FileSystem.SYSTEM.exists(staged))
        }

    // ── #6-3: iPod committedScrubMs timeout & zero-duration guard ─

    @Test
    fun `ipod startDrag and dragTo ignore non-positive duration`() {
        var seekCalls = 0
        val state = newIpodControlState { _, _ -> seekCalls++ }

        state.startDrag(IpodControlLane.Normal, 0.5f, durationMs = 0L)
        assertFalse(state.scrubbing)
        assertFalse(state.dragging)
        assertNull(state.draggingLane)

        state.startDrag(IpodControlLane.Normal, 0.5f, durationMs = -100L)
        assertFalse(state.scrubbing)
        assertFalse(state.dragging)

        state.endDrag(commit = true)
        assertEquals(0, seekCalls)
        assertNull(state.committedScrubMs)

        // Active drag ignores transient durationMs <= 0L updates without zeroing scrubTimeMs.
        state.startDrag(IpodControlLane.Normal, 0.5f, durationMs = 200_000L)
        assertEquals(100_000L, state.scrubTimeMs)
        state.dragTo(0.2f, durationMs = 0L)
        assertEquals(100_000L, state.scrubTimeMs)
    }

    @Test
    fun `ipod committedScrubMs safety timeout releases stale hold and respects serial`() {
        assertEquals(1_500L, IPOD_COMMITTED_SCRUB_TIMEOUT_MS)

        val state = newIpodControlState()
        state.startDrag(IpodControlLane.Normal, 0.9f, durationMs = 200_000L)
        state.endDrag(commit = true)
        assertEquals(180_000L, state.committedScrubMs)
        val firstSerial = state.committedScrubSerial

        // Re-committing same target bumps serial so old timeout cannot prematurely clear it.
        state.commitScrub(180_000L)
        assertTrue(state.committedScrubSerial > firstSerial)
        state.releaseStaleCommittedScrub(ownedPositionMs = 25_000L, expectedSerial = firstSerial)
        assertEquals(180_000L, state.committedScrubMs)

        // Matching serial releases the hold and snaps scrubTimeMs back to live ownedPositionMs.
        state.releaseStaleCommittedScrub(
            ownedPositionMs = 25_000L,
            expectedSerial = state.committedScrubSerial,
        )
        assertNull(state.committedScrubMs)
        assertEquals(25_000L, state.scrubTimeMs)
    }

    // ── #6-4: SongPicker duplicate upstream ID deduplication ─────

    @Test
    fun `searchSongPicker deduplicates duplicate upstream track ids preserving order`() =
        runTest(scheduler) {
            val api = ScriptedPlaylistApi().apply {
                cloudSearchResponder = {
                    """
                    {
                      "code": 200,
                      "result": {
                        "songs": [
                          {"id": 1001, "name": "First"},
                          {"id": 1002, "name": "Second"},
                          {"id": 1001, "name": "DuplicateFirst"},
                          {"id": 1003, "name": "Third"}
                        ]
                      }
                    }
                    """.trimIndent()
                }
            }
            val vm = newPlaylistViewModel(routeId = "lib_local_pl_1", api = api)
            runCurrent()

            vm.searchSongPicker("test query")
            runCurrent()

            val results = vm.songPicker.value.results
            assertEquals(listOf("1001", "1002", "1003"), results.map { it.id })
            assertEquals("First", results.first().name)
        }

    // ── #6-5: Cover Flow reset on page leave & empty queue unwind ─

    @Test
    fun `resetCoverFlowOnPageLeave clears selection and playing when leaving Cover Flow`() {
        val active = CoverFlowSelectionState(
            activeIndex = 3,
            selectedPlaylistId = "pl_42",
            playing = true,
            backsideIndex = 5,
        )
        assertEquals(active, resetCoverFlowOnPageLeave(active, IpodHomePage.CoverFlow))

        val left = resetCoverFlowOnPageLeave(active, IpodHomePage.Main)
        assertEquals(3, left.activeIndex)
        assertNull(left.selectedPlaylistId)
        assertFalse(left.playing)
        assertEquals(0, left.backsideIndex)
        assertEquals(CoverFlowMode.Browse, left.mode)
    }

    @Test
    fun `unwindCoverFlowPlayingWithoutQueue unwinds Playing to Backside only when queue empty`() {
        val playing = CoverFlowSelectionState(
            activeIndex = 2,
            selectedPlaylistId = "pl_7",
            playing = true,
            backsideIndex = 4,
        )
        assertEquals(playing, unwindCoverFlowPlayingWithoutQueue(playing, hasCurrentTrack = true))

        val unwound = unwindCoverFlowPlayingWithoutQueue(playing, hasCurrentTrack = false)
        assertEquals(CoverFlowMode.Backside, unwound.mode)
        assertEquals("pl_7", unwound.selectedPlaylistId)
        assertFalse(unwound.playing)
        assertEquals(4, unwound.backsideIndex)

        val browse = CoverFlowSelectionState(activeIndex = 1)
        assertEquals(browse, unwindCoverFlowPlayingWithoutQueue(browse, hasCurrentTrack = false))
    }

    // ── #6-6: UNKNOWN session live route fallback & auth MENU pop ─

    @Test
    fun `longMenuHomeAllowed and shouldDeliverPending use live route under UNKNOWN session`() {
        // Cold start from Onboarding/Login -> navigated to Home while auth/status failed (UNKNOWN).
        assertTrue(
            longMenuHomeAllowed(
                route = "home",
                state = SessionManager.SessionState.UNKNOWN,
                startDestination = Routes.Onboarding,
            ),
        )
        assertTrue(
            longMenuHomeAllowed(
                route = "player",
                state = SessionManager.SessionState.UNKNOWN,
                startDestination = Routes.Login(),
            ),
        )
        assertTrue(
            shouldDeliverPending(
                state = SessionManager.SessionState.UNKNOWN,
                restoredDest = Routes.Onboarding,
                currentRoute = "home",
            ),
        )
        // Live route on auth screen is still blocked even if startDestination was Home.
        assertFalse(
            longMenuHomeAllowed(
                route = "login",
                state = SessionManager.SessionState.UNKNOWN,
                startDestination = Routes.Home,
            ),
        )
        assertFalse(
            shouldDeliverPending(
                state = SessionManager.SessionState.UNKNOWN,
                restoredDest = Routes.Home,
                currentRoute = "onboarding",
            ),
        )
        // Null live route falls back conservatively to startDestination.
        assertFalse(
            longMenuHomeAllowed(
                route = null,
                state = SessionManager.SessionState.UNKNOWN,
                startDestination = Routes.Onboarding,
            ),
        )
        assertTrue(
            longMenuHomeAllowed(
                route = null,
                state = SessionManager.SessionState.UNKNOWN,
                startDestination = Routes.Home,
            ),
        )
        // Explicitly logged-out / setup-required sessions always block.
        assertFalse(
            longMenuHomeAllowed(
                route = "home",
                state = SessionManager.SessionState.LOGGED_OUT,
                startDestination = Routes.Home,
            ),
        )
    }

    @Test
    fun `ipodMenuCanPopBack allows Login-Onboarding back navigation but blocks app-to-auth pop`() {
        assertTrue(ipodMenuCanPopBack(currentRoute = "onboarding", previousRoute = "login"))
        assertTrue(ipodMenuCanPopBack(currentRoute = "login", previousRoute = "onboarding"))
        assertTrue(ipodMenuCanPopBack(currentRoute = "onboarding", previousRoute = "settings"))
        assertTrue(ipodMenuCanPopBack(currentRoute = "player", previousRoute = "home"))

        assertFalse(ipodMenuCanPopBack(currentRoute = "home", previousRoute = "login"))
        assertFalse(ipodMenuCanPopBack(currentRoute = "player", previousRoute = "onboarding"))
        assertFalse(ipodMenuCanPopBack(currentRoute = "login", previousRoute = null))
    }

    // ── #6-7: Re-adding tombstoned remote track without lastRemoteIds ─

    @Test
    fun `appendTrackToDoc strips tombstone without lastRemoteIds so track stays visible in parse`() {
        val json = JsonUtil.json
        val doc = json.parseToJsonElement(
            """{"id":"12345","name":"Remote","removedTrackIds":["t1","t9"],"trackCount":1}""",
        ) as JsonObject
        val entry = buildJsonObject {
            put("id", "t1")
            put("name", "Track 1")
        }

        val outcome = PlaylistDocEdit.appendTrackToDoc(doc, "12345", entry, now = 2_000L, json = json)
        assertEquals(PlaylistAppendResult.ADDED, outcome.result)
        val remainingRemoved = (outcome.doc["removedTrackIds"] as JsonArray)
            .map { (it as JsonPrimitive).content }
        assertEquals(listOf("t9"), remainingRemoved)

        // End-to-end parse when t1 IS in fetched remote tracks: visible once (not vanished, not duplicated).
        val parsedWithRemote = PlaylistDoc.parse(
            doc = outcome.doc,
            json = json,
            fetchedTracks = listOf(Track(id = "t1", name = "Track 1"), Track(id = "t2", name = "Track 2")),
            playlistId = "12345",
        )
        assertEquals(listOf("t1", "t2"), parsedWithRemote.tracks.map { it.id })

        // End-to-end parse when t1 is NOT in fetched remote tracks: visible via addedTracks.
        val parsedWithoutRemote = PlaylistDoc.parse(
            doc = outcome.doc,
            json = json,
            fetchedTracks = listOf(Track(id = "t2", name = "Track 2")),
            playlistId = "12345",
        )
        assertEquals(listOf("t2", "t1"), parsedWithoutRemote.tracks.map { it.id })

        // Self-healing: pre-existing corrupted doc with t1 in both addedTracks & removedTrackIds.
        val corrupted = json.parseToJsonElement(
            """{"id":"12345","addedTracks":[{"id":"t1","name":"Track 1"}],"removedTrackIds":["t1"],"trackCount":2}""",
        ) as JsonObject
        val healed = PlaylistDocEdit.appendTrackToDoc(corrupted, "12345", entry, now = 3_000L, json = json)
        assertEquals(PlaylistAppendResult.RESTORED, healed.result)
        assertEquals(emptyList<String>(), (healed.doc["removedTrackIds"] as JsonArray).toList())
        assertEquals(2, healed.trackCount)
    }

    // ── #6-8: Scope.SRV delete CAS guard & optimistic Home sync ──

    @Test
    fun `deletePlaylist SRV guards double-tap, hides row immediately, and preserves filter during refresh`() =
        runTest(scheduler) {
            val row1 = ServerPlaylist(id = 10, neteasePlaylistId = "100", name = "Keep", trackCount = 2)
            val row2 = ServerPlaylist(id = 42, neteasePlaylistId = "777", name = "DeleteMe", trackCount = 5)
            val deleteGate = CompletableDeferred<OkResponse>()
            val api = ScriptedPlaylistApi().apply {
                serverPlaylistsResponder = { ServerPlaylistsResponse(200, listOf(row1, row2)) }
                detailResponder = { ServerPlaylistResponse(200, row2) }
                deleteResponder = { deleteGate.await() }
            }
            val homeVm = newHomeViewModel(api)
            val playlistVm = newPlaylistViewModel(routeId = "srv_42", api = api)
            runCurrent()

            assertEquals(listOf(10L, 42L), (homeVm.archives.value as ScreenState.Ready).data.map { it.id })

            // Double-confirm before pop finishes: only one DELETE is dispatched.
            playlistVm.deletePlaylist()
            playlistVm.deletePlaylist()
            runCurrent()

            assertEquals(1, api.deleteCalls)
            assertTrue(42L in ServerPlaylistEvents.inFlightDeleteIds.value)
            assertEquals(listOf(10L), (homeVm.archives.value as ScreenState.Ready).data.map { it.id })

            // Concurrent refreshArchives() returning stale server snapshot must NOT resurrect row 42.
            homeVm.refreshArchives()
            runCurrent()
            assertEquals(listOf(10L), (homeVm.archives.value as ScreenState.Ready).data.map { it.id })

            // Complete DELETE 200 -> clears in-flight state, row stays gone.
            deleteGate.complete(OkResponse(code = 200))
            runCurrent()
            assertFalse(42L in ServerPlaylistEvents.inFlightDeleteIds.value)
            assertEquals(listOf(10L), (homeVm.archives.value as ScreenState.Ready).data.map { it.id })
        }

    @Test
    fun `deletePlaylist SRV failure rolls back HomeViewModel archives row and releases CAS guard`() =
        runTest(scheduler) {
            val row1 = ServerPlaylist(id = 10, neteasePlaylistId = "100", name = "First", trackCount = 2)
            val row2 = ServerPlaylist(id = 42, neteasePlaylistId = "777", name = "Target", trackCount = 5)
            val row3 = ServerPlaylist(id = 99, neteasePlaylistId = "999", name = "Last", trackCount = 1)
            val deleteGate = CompletableDeferred<OkResponse>()
            val api = ScriptedPlaylistApi().apply {
                serverPlaylistsResponder = { ServerPlaylistsResponse(200, listOf(row1, row2, row3)) }
                detailResponder = { ServerPlaylistResponse(200, row2) }
                deleteResponder = { deleteGate.await() }
            }
            val homeVm = newHomeViewModel(api)
            val playlistVm = newPlaylistViewModel(routeId = "srv_42", api = api)
            runCurrent()

            playlistVm.deletePlaylist()
            runCurrent()
            assertEquals(listOf(10L, 99L), (homeVm.archives.value as ScreenState.Ready).data.map { it.id })

            // DELETE fails -> HomeViewModel restores row 42 at original index 1.
            deleteGate.completeExceptionally(IOException("network down"))
            runCurrent()

            assertFalse(42L in ServerPlaylistEvents.inFlightDeleteIds.value)
            assertEquals(
                listOf(10L, 42L, 99L),
                (homeVm.archives.value as ScreenState.Ready).data.map { it.id },
            )

            // CAS guard was released on failure so a retry can proceed.
            api.deleteResponder = { OkResponse(code = 200) }
            playlistVm.deletePlaylist()
            runCurrent()
            assertEquals(2, api.deleteCalls)
            assertEquals(listOf(10L, 99L), (homeVm.archives.value as ScreenState.Ready).data.map { it.id })
        }

    // ── Helpers ──────────────────────────────────────────────────

    private fun newIpodControlState(
        onSeek: (Long, Long) -> Unit = { _, _ -> },
    ): IpodNowPlayingControlState = IpodNowPlayingControlState(
        queueId = 7L,
        scrubbingState = mutableStateOf(false),
        scrubTimeState = mutableStateOf(0L),
        pendingScrubState = mutableStateOf(null),
        volumeUiState = mutableStateOf(IpodVolumeUiState()),
        wheelVolumeState = mutableStateOf(null),
        draggingLaneState = mutableStateOf(null),
        dragEnteredScrubState = mutableStateOf(false),
        committedScrubState = mutableStateOf(null),
        seekInvoker = onSeek,
    )

    private fun newController(api: MeowSyncApi): Pair<PlaybackController, QueueManager> {
        val base = "http://test.local/".toHttpUrl()
        val settings = fakeSettingsRepository()
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val registry = TrackRegistry()
        val queueManager =
            QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, appScope)
        val music = MusicRepository(api, JsonUtil.json)
        val app: Application = RuntimeEnvironment.getApplication()
        val controller = PlaybackController(
            context = app,
            queueManager = queueManager,
            settings = settings,
            prefetcher = StreamPrefetcher(
                queueManager,
                StreamUrlResolver(
                    music = music,
                    downloads = FakeLocalFileLocator(),
                    settings = settings,
                    connectivity = connectivity,
                    registry = registry,
                    baseUrlStore = FakeServerUrlStore(base),
                    prober = testArtifactProber(api, FakeServerUrlStore(base)),
                ),
                OkHttpClient(),
                FakeServerUrlStore(base),
                appScope,
            ),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { it.cancel() },
        )
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        return controller to queueManager
    }

    private fun newHomeViewModel(api: MeowSyncApi): HomeViewModel {
        val settings = fakeSettingsRepository()
        val connectivity = FakeConnectivityObserver(initial = true)
        val (controller, _) = newController(api)
        val manager = testTrackDownloadManager(
            dao = FakeDownloadDao(),
            layout = DownloadLayout(tmp.newFolder()) { Long.MAX_VALUE },
            settings = settings,
            connectivity = connectivity,
            scope = appScope,
        )
        return HomeViewModel(
            api = api,
            playlistCache = PlaylistCacheRepository(
                FakeSyncedPlaylistDao(),
                FakeSyncedKvDao(),
                JsonUtil.json,
            ),
            tombstones = FakePlaylistTombstoneDao(),
            sync = SyncRepository(
                api = api,
                store = FakeSyncStore(),
                applier = SyncApplier(),
                json = JsonUtil.json,
                connectivity = connectivity,
                appScope = appScope,
                initiallyReady = true,
            ),
            downloads = manager,
            controller = controller,
            music = MusicRepository(api, JsonUtil.json),
            settings = settings,
            json = JsonUtil.json,
            appScope = appScope,
        )
    }

    private fun newPlaylistViewModel(routeId: String, api: MeowSyncApi): PlaylistViewModel {
        val settings = fakeSettingsRepository()
        val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        val (controller, queueManager) = newController(api)
        val manager = testTrackDownloadManager(
            dao = FakeDownloadDao(),
            layout = DownloadLayout(tmp.newFolder()) { Long.MAX_VALUE },
            settings = settings,
            connectivity = connectivity,
            scope = appScope,
        )
        val scanner = DownloadRefreshScanner(
            probe = ManualBindingProbe { ManualProbe.NotBound },
            downloads = manager,
            scope = appScope,
            clock = { 10_000L },
            intervalMs = 0,
        )
        return PlaylistViewModel(
            savedStateHandle = SavedStateHandle(mapOf("id" to routeId)),
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            playlistCache = PlaylistCacheRepository(
                FakeSyncedPlaylistDao(),
                FakeSyncedKvDao(),
                JsonUtil.json,
            ),
            sync = SyncRepository(
                api = api,
                store = FakeSyncStore(),
                applier = SyncApplier(),
                json = JsonUtil.json,
                connectivity = connectivity,
                appScope = appScope,
                initiallyReady = true,
            ),
            downloads = manager,
            refresher = scanner,
            controller = controller,
            queueManager = queueManager,
            settings = settings,
            json = JsonUtil.json,
            appScope = appScope,
        )
    }

    // ── #27-3: PlaylistViewModel.downloadAll does not report success when aborted by cancelAll ──

    @Test
    fun `PlaylistViewModel downloadAll suppresses success notice when enqueueAllBatch returns SKIPPED`() =
        runTest(scheduler) {
            val api = ScriptedPlaylistApi()
            val tracks = (1..3).map { Track(id = "t$it", name = "Track $it") }
            api.detailResponder = { id ->
                ServerPlaylistResponse(
                    code = 200,
                    playlist = ServerPlaylist(id = id, name = "BatchTest", tracks = tracks),
                )
            }
            val firstUpsertStarted = CompletableDeferred<Unit>()
            val releaseFirstUpsert = CompletableDeferred<Unit>()
            var gatedOnce = false
            val baseDao = FakeDownloadDao()
            val gatedDao = object : io.github.aimkiray.meowsync.core.data.DownloadDao by baseDao {
                override suspend fun upsert(entity: io.github.aimkiray.meowsync.core.data.DownloadEntity) {
                    if (!gatedOnce) {
                        gatedOnce = true
                        firstUpsertStarted.complete(Unit)
                        releaseFirstUpsert.await()
                    }
                    baseDao.upsert(entity)
                }
            }
            val settings = fakeSettingsRepository(StandardTestDispatcher(scheduler))
            val connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
            val (controller, queueManager) = newController(api)
            val manager = testTrackDownloadManager(
                dao = gatedDao,
                layout = DownloadLayout(tmp.newFolder()) { Long.MAX_VALUE },
                settings = settings,
                connectivity = connectivity,
                scope = appScope,
            )
            val scanner = DownloadRefreshScanner(
                probe = ManualBindingProbe { ManualProbe.NotBound },
                downloads = manager,
                scope = appScope,
                clock = { 10_000L },
                intervalMs = 0,
            )
            val vm = PlaylistViewModel(
                savedStateHandle = SavedStateHandle(mapOf("id" to "srv_99")),
                api = api,
                music = MusicRepository(api, JsonUtil.json),
                playlistCache = PlaylistCacheRepository(
                    FakeSyncedPlaylistDao(),
                    FakeSyncedKvDao(),
                    JsonUtil.json,
                ),
                sync = SyncRepository(
                    api = api,
                    store = FakeSyncStore(),
                    applier = SyncApplier(),
                    json = JsonUtil.json,
                    connectivity = connectivity,
                    appScope = appScope,
                    initiallyReady = true,
                ),
                downloads = manager,
                refresher = scanner,
                controller = controller,
                queueManager = queueManager,
                settings = settings,
                json = JsonUtil.json,
                appScope = appScope,
            )
            val notices = mutableListOf<String>()
            val noticeJob = launch { vm.notice.collect { notices += it } }
            advanceUntilIdle()

            // Start downloadAll; pause inside first upsert, then cancelAll() to bump bulkEnqueueEpoch.
            vm.downloadAll()
            firstUpsertStarted.await()
            val cancelJob = launch { manager.cancelAll() }
            runCurrent()
            releaseFirstUpsert.complete(Unit)
            cancelJob.join()
            advanceUntilIdle()

            assertTrue(
                "Aborted downloadAll must not falsely emit '已加入下载队列': $notices",
                notices.isEmpty(),
            )
            noticeJob.cancel()
        }
}

private class ScriptedPlaylistApi : MeowSyncApi by PlaybackFakeMeowSyncApi() {
    var serverPlaylistsResponder: suspend () -> ServerPlaylistsResponse = { ServerPlaylistsResponse(200) }
    var detailResponder: suspend (Long) -> ServerPlaylistResponse = { ServerPlaylistResponse(200) }
    var deleteResponder: suspend (Long) -> OkResponse = { OkResponse(code = 200) }
    var cloudSearchResponder: suspend (String) -> String = { """{"code":200,"result":{"songs":[]}}""" }
    var deleteCalls = 0

    override suspend fun serverPlaylists(): ServerPlaylistsResponse = serverPlaylistsResponder()

    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse = detailResponder(id)

    override suspend fun deletePlaylist(id: Long): OkResponse {
        deleteCalls++
        return deleteResponder(id)
    }

    override suspend fun neteaseApi(
        apiName: String,
        params: Map<String, String>,
        exemptUiRequestTimeout: Boolean,
    ): JsonObject {
        val raw = if (apiName == "cloudsearch") {
            cloudSearchResponder(params["keywords"].orEmpty())
        } else {
            """{"code":200}"""
        }
        return JsonUtil.json.parseToJsonElement(raw) as JsonObject
    }
}
