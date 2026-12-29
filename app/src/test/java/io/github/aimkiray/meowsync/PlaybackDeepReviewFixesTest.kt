package io.github.aimkiray.meowsync

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import io.github.aimkiray.meowsync.core.data.QueueSnapshotEntity
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.SharedPrefsCookieStore
import io.github.aimkiray.meowsync.core.playback.ArtifactLinkHealer
import io.github.aimkiray.meowsync.core.playback.ExoQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.playback.LoopMode
import io.github.aimkiray.meowsync.core.playback.MapSharedPreferences
import io.github.aimkiray.meowsync.core.playback.MediaItemMapper
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlaybackControllerCore
import io.github.aimkiray.meowsync.core.playback.PlaybackErrorHandler
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueuePlayer
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.playback.playAlreadyEffective
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.playback.testSettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Deterministic regression tests for playback deep review fixes (#10-1..#10-14).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class PlaybackDeepReviewFixesTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-deep", "DeepReview")

    private fun track(id: String, neteaseId: String? = null) =
        Track(id = id, name = "Track $id", neteaseId = neteaseId)

    private fun songUrlBody(vararg items: SongUrlItem): JsonObject =
        JsonUtil.json.parseToJsonElement(
            JsonUtil.json.encodeToString(SongUrlResponse(200, items.toList())),
        ).jsonObject

    private fun shellController(): MediaController {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
        val unsafe = field.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(MediaController::class.java) as MediaController
    }

    private fun <T> SettableFuture<T>.setOffThread(value: T) {
        Thread { set(value) }.apply { start(); join() }
    }

    // ── #10-1: Audio Offload toggled by playback speed ──

    @Test
    fun `ExoQueuePlayer enables AudioOffload only at 1x and disables it for non-1x speed`() {
        val context = RuntimeEnvironment.getApplication()
        val exoPlayer = ExoPlayer.Builder(context).build()
        val mapper = MediaItemMapper(
            object : ServerUrlStore {
                override fun currentHttpUrl() = null
            },
            DownloadedCoverIndex(FakeLocalFileLocator(), flowOf(emptyList()), TestScope()),
        )
        try {
            val queuePlayer = ExoQueuePlayer(exoPlayer, mapper)
            assertEquals(
                TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED,
                exoPlayer.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode,
            )

            queuePlayer.setSpeed(1.5f)
            assertEquals(1.5f, exoPlayer.playbackParameters.speed, 0.0001f)
            assertEquals(
                TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
                exoPlayer.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode,
            )

            queuePlayer.setSpeed(0.75f)
            assertEquals(0.75f, exoPlayer.playbackParameters.speed, 0.0001f)
            assertEquals(
                TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
                exoPlayer.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode,
            )

            queuePlayer.setSpeed(1.0f)
            assertEquals(1.0f, exoPlayer.playbackParameters.speed, 0.0001f)
            assertEquals(
                TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED,
                exoPlayer.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode,
            )
        } finally {
            exoPlayer.release()
        }
    }

    // ── #10-2: Failed-track recovery on iOS/common and Android LOG_ONLY/STATE_IDLE ──

    @Test
    fun `playOrRestartEnded retries failed mid-queue track in place instead of jumping to index 0`() =
        runTest {
            val player = FakeQueuePlayer()
            val qm = QueueManager(
                FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(),
                backgroundScope,
            )
            qm.attachPlayer(player)
            qm.playQueue(listOf(track("t0"), track("t1"), track("t2")), startIndex = 1, source = src)
            assertEquals(1, qm.queueState.value.currentIndex)

            // Simulate iOS failed slot reporting STATE_ENDED with endedIsFailure = true
            player.endedIsFailure = true
            player.playbackState = QueuePlayer.STATE_ENDED
            player.listener?.onStateChanged()
            val opsBefore = player.ops.size

            // togglePlayPause / play must retry index 1 in place (no seekToIndex(0,0))
            qm.togglePlayPause()
            val ops = player.ops.drop(opsBefore)
            assertTrue("Must not jump failed track back to index 0: $ops", ops.none { it.startsWith("seekToIndex") })
            assertTrue("Must invoke player.play() for in-place retry: $ops", ops.any { it.startsWith("play") })
            assertEquals(1, qm.queueState.value.currentIndex)
        }

    @Test
    fun `playAlreadyEffective excludes STATE_IDLE and LOG_ONLY error pauses playback`() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(main)
        val scope = CoroutineScope(SupervisorJob() + main)
        try {
            val player = FakeQueuePlayer()
            val qm = QueueManager(
                FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(), scope,
            )
            qm.attachPlayer(player)
            qm.playQueue(listOf(track("t0"), track("t1")), startIndex = 0, source = src)

            // Attached STATE_IDLE with stale playWhenReady=true must NOT make play() a no-op
            player.playbackState = QueuePlayer.STATE_IDLE
            player.playWhenReady = true
            player.isPlaying = false
            assertFalse(playAlreadyEffective(player, shouldBePlaying = true))
            val opsBeforeIdlePlay = player.ops.size
            qm.play()
            assertEquals(listOf("play"), player.ops.drop(opsBeforeIdlePlay))

            // Terminal LOG_ONLY error must pause playback so UI, polling, and idle-stop unstick
            val handler = PlaybackErrorHandler(
                queueManager = qm,
                sessionManager = SessionManager(SessionCookieJar(SharedPrefsCookieStore(MapSharedPreferences()))),
                scope = scope,
            )
            player.playbackState = QueuePlayer.STATE_IDLE
            player.playWhenReady = true
            val opsBeforeErr = player.ops.size
            handler.onPlayerError(
                object : PlaybackException("codec error", null, 1000, android.os.Bundle.EMPTY, 0L) {},
            )
            runCurrent()
            assertEquals(listOf("pause"), player.ops.drop(opsBeforeErr))
            assertFalse(player.playWhenReady)
            assertFalse(qm.playback.value.playingIntent)

            // Subsequent play() recovers cleanly
            val opsBeforeRecover = player.ops.size
            qm.play()
            assertEquals(listOf("play"), player.ops.drop(opsBeforeRecover))
            assertTrue(player.playWhenReady)
        } finally {
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

    // ── #10-3: QueueManager.restoreSnapshot guarded by queueMutationEpoch ──

    @Test
    fun `restoreSnapshot aborts if clearAll mutates queue while DB read is in flight`() = runTest {
        val backing = FakeQueueSnapshotDao()
        val seedRegistry = TrackRegistry()
        val seedQm = QueueManager(
            backing, JsonUtil.json, seedRegistry, testSettingsRepository(), backgroundScope,
        )
        seedQm.playQueue(listOf(track("old1"), track("old2")), startIndex = 0, source = src)
        seedQm.writeSnapshot()
        val staleRow = backing.stored!!

        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val gatedDao = object : QueueSnapshotDao {
            override suspend fun upsert(entity: QueueSnapshotEntity) = backing.upsert(entity)
            override suspend fun clear() = backing.clear()
            override suspend fun get(): QueueSnapshotEntity? {
                readEntered.complete(Unit)
                releaseRead.await()
                return staleRow
            }
        }
        val registry = TrackRegistry()
        val player = FakeQueuePlayer()
        val qm = QueueManager(
            gatedDao, JsonUtil.json, registry, testSettingsRepository(), backgroundScope,
        )
        qm.attachPlayer(player)

        val restoreJob = async { qm.restoreSnapshot() }
        readEntered.await()

        // Concurrent clearAll (e.g. ServerSwitchJanitor.migrate) runs while restoreSnapshot awaits DB
        qm.clearAll()
        releaseRead.complete(Unit)

        assertFalse("Stale DB snapshot must not resurrect cleared queue", restoreJob.await())
        assertTrue(qm.queueState.value.items.isEmpty())
        assertTrue(player.items.isEmpty())
        assertNull(registry.get("old1"))
    }

    // ── #10-4: Natural STATE_ENDED pauses player so seekTo does not auto-play ──

    @Test
    fun `natural STATE_ENDED pauses player so seeking ended track stays paused`() = runTest {
        val player = FakeQueuePlayer()
        val qm = QueueManager(
            FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(),
            testSettingsRepository(preferencesOf(SettingsRepository.KEY_LOOP_MODE to "NONE")),
            backgroundScope,
        )
        qm.attachPlayer(player)
        runCurrent()
        qm.playQueue(listOf(track("a"), track("b")), startIndex = 1, source = src)
        assertTrue(player.playWhenReady)

        // Natural end at tail under LoopMode.NONE
        player.simulateNaturalEnd()
        assertEquals(QueuePlayer.STATE_ENDED, player.playbackState)
        assertFalse("Natural STATE_ENDED must pause player to keep playWhenReady synced", player.playWhenReady)
        assertFalse(qm.playback.value.playingIntent)

        // Scrubbing ended track exits STATE_ENDED without auto-playing
        qm.seekTo(30_000L)
        assertEquals(QueuePlayer.STATE_READY, player.playbackState)
        assertEquals(30_000L, player.positionMs)
        assertFalse("Seeking an ended track must remain paused", player.playWhenReady)
        assertFalse(qm.playback.value.playingIntent)

        // Explicit play resumes from 30s on track b (does not reset to index 0)
        qm.play()
        assertTrue(player.playWhenReady)
        assertEquals(1, qm.queueState.value.currentIndex)
        assertEquals(30_000L, player.positionMs)
    }

    // ── #10-5: ArtifactLinkHealer refuses mid-file byte offset healing ──

    @Test
    fun `ArtifactLinkHealer refuses position greater than 0 and preserves budget for position 0`() =
        runTest {
            val base = "http://test.local/base/".toHttpUrl()
            val api = FakeMeowSyncApi()
            api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
            api.neteaseHandler = { _, params ->
                songUrlBody(SongUrlItem(id = params["id"] ?: "0", url = "https://cdn.x/${params["id"]}.mp3"))
            }
            val urlStore = FakeServerUrlStore(base)
            val prober = testArtifactProber(api, urlStore)
            val resolver = StreamUrlResolver(
                music = MusicRepository(api, JsonUtil.json),
                downloads = FakeLocalFileLocator(),
                settings = testSettingsRepository(),
                connectivity = FakeConnectivityObserver(online = true),
                registry = TrackRegistry(),
                baseUrlStore = urlStore,
                prober = prober,
            )
            val healer = ArtifactLinkHealer(prober, resolver)
            val artifactUrl = "http://test.local/base/downloads/songs/42/file?playlistId=9&kind=audio"

            val midSpec = DataSpec.Builder()
                .setUri(Uri.parse(artifactUrl))
                .setPosition(4096L)
                .build()
            val err404 = HttpDataSource.InvalidResponseCodeException(
                404, "not found", IOException("404"), emptyMap(), midSpec, ByteArray(0),
            )
            assertNull("Mid-stream byte offset must not splice fallback URL", healer.healSpec(midSpec, err404))

            val startSpec = DataSpec.Builder()
                .setUri(Uri.parse(artifactUrl))
                .setPosition(0L)
                .build()
            val healed = healer.healSpec(
                startSpec,
                HttpDataSource.InvalidResponseCodeException(
                    404, "not found", IOException("404"), emptyMap(), startSpec, ByteArray(0),
                ),
            )
            assertEquals("https://cdn.x/42.mp3", healed?.uri?.toString())
        }

    // ── #10-8: StreamUrlResolver snapshot consistency + independent observeConfiguration ──

    @Test
    fun `StreamUrlResolver uses snapshot qqLoggedIn and never falls through to stale server after probe`() =
        runTest {
            val baseA = "http://server-a.local/".toHttpUrl()
            val baseB = "http://server-b.local/".toHttpUrl()
            val api = FakeMeowSyncApi()
            val urlStore = FakeServerUrlStore(baseA)
            val registry = TrackRegistry()
            val settings = testSettingsRepository(
                preferencesOf(SettingsRepository.KEY_QQ_LOGGED_IN to false),
            )
            val prober = testArtifactProber(api, urlStore)
            val resolver = StreamUrlResolver(
                music = MusicRepository(api, JsonUtil.json),
                downloads = FakeLocalFileLocator(),
                settings = settings,
                connectivity = FakeConnectivityObserver(online = true),
                registry = registry,
                baseUrlStore = urlStore,
                prober = prober,
            )

            // 1) qqLoggedIn flips false -> true during probe (verdict Absent): resolveStream must use
            //    snapshot.qqLoggedIn (false -> Netease bound route) rather than re-reading live true.
            val qqTrack = track("qq_mid123", neteaseId = "999")
            registry.put(qqTrack)
            api.songDownloadStatusHandler = {
                settings.setQqLoggedIn(true)
                SongDownloadStatusResponse(200, data = null)
            }
            api.neteaseHandler = { _, params ->
                songUrlBody(SongUrlItem(id = params["id"] ?: "0", url = "https://cdn.x/ne-${params["id"]}.mp3"))
            }
            assertEquals("https://cdn.x/ne-999.mp3", resolver.resolve("qq_mid123").uri)

            // 2) Server switches A -> B mid-probe while probe returns Ready: must re-snapshot on B,
            //    NOT fall through to resolveStream() with stale baseA / burn song_url quota.
            api.calls.clear()
            var probeCount = 0
            api.songDownloadStatusHandler = {
                probeCount++
                if (probeCount == 1) {
                    urlStore.url = baseB
                    SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 1))
                } else {
                    SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 2))
                }
            }
            val resolved = resolver.resolve("1001")
            assertEquals(
                "http://server-b.local/downloads/songs/1001/file?playlistId=2&kind=audio",
                resolved.uri,
            )
            assertTrue(
                "Must not fall through to song_url on stale snapshot: ${api.calls}",
                api.calls.none { it.startsWith("neteaseApi(song_url") },
            )

            // 3) Pinned prefetch snapshot invalidated mid-probe must abort without calling song_url.
            api.calls.clear()
            val pinned = resolver.resolveEpochSnapshot("2002")
            api.songDownloadStatusHandler = {
                resolver.invalidate("2002")
                SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 3))
            }
            val failure = runCatching { resolver.resolve(pinned) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(api.calls.none { it.startsWith("neteaseApi(song_url") })
        }

    @Test
    fun `PlaybackController observes resolver configuration even before MediaController connects`() =
        runTest {
            val main = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(main)
            val scope = CoroutineScope(SupervisorJob() + main)
            try {
                val baseA = "http://server-a.local/".toHttpUrl()
                val baseB = "http://server-b.local/".toHttpUrl()
                val settings = testSettingsRepository(ioDispatcher = main)
                settings.setServerUrl(baseA.toString())
                val urlStore = FakeServerUrlStore(baseA)
                val api = FakeMeowSyncApi()
                var songUrlCalls = 0
                api.neteaseHandler = { _, params ->
                    songUrlCalls++
                    songUrlBody(SongUrlItem(id = params["id"] ?: "0", url = "https://cdn.x/${params["id"]}-$songUrlCalls.mp3"))
                }
                val resolver = StreamUrlResolver(
                    music = MusicRepository(api, JsonUtil.json),
                    downloads = FakeLocalFileLocator(),
                    settings = settings,
                    connectivity = FakeConnectivityObserver(online = true),
                    registry = TrackRegistry(),
                    baseUrlStore = urlStore,
                    prober = testArtifactProber(api, urlStore),
                )
                val qm = QueueManager(
                    FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), settings, scope,
                )
                val prefetcher = StreamPrefetcher(qm, resolver, OkHttpClient(), urlStore, scope)
                val app: Application = RuntimeEnvironment.getApplication()
                val controller = PlaybackController(
                    context = app,
                    queueManager = qm,
                    settings = settings,
                    prefetcher = prefetcher,
                    scope = scope,
                    isForeground = MutableStateFlow(false),
                )
                // MediaController never connects -> prefetcher.start() never runs!
                controller.futureFactory = { Futures.immediateFailedFuture(RuntimeException("offline")) }
                runCurrent()

                // Populate cache on server A
                assertEquals("https://cdn.x/42-1.mp3", resolver.resolve("42").uri)
                assertEquals(1, songUrlCalls)

                // A -> B -> A server switch must invalidate resolveCache via PlaybackController's
                // independent observeConfiguration() even though MediaController never connected.
                settings.setServerUrl(baseB.toString())
                runCurrent()
                settings.setServerUrl(baseA.toString())
                runCurrent()

                assertEquals("https://cdn.x/42-2.mp3", resolver.resolve("42").uri)
                assertEquals(2, songUrlCalls)

                // Calling observeConfiguration() again concurrently is idempotent (returns immediately).
                val duplicateJob = launch { resolver.observeConfiguration() }
                runCurrent()
                assertTrue("Duplicate observeConfiguration() must return immediately", duplicateJob.isCompleted)
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
            }
        }

    // ── #10-11: Cached/observed volume and speed, detached speed preservation, no reset overwrite ──

    @Test
    fun `QueueManager caches saved volume and speed before attach, preserves speed on detach, and keeps user 1x reset`() =
        runTest {
            val main = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(main)
            val scope = CoroutineScope(SupervisorJob() + main)
            try {
                val settings = testSettingsRepository(
                    preferencesOf(
                        SettingsRepository.KEY_PLAYBACK_VOLUME to 0.35f,
                        SettingsRepository.KEY_PLAYBACK_SPEED to 1.5f,
                    ),
                )
                val qm = QueueManager(
                    FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), settings, scope,
                )
                runCurrent()

                // Detached cold state already reflects saved volume and speed
                assertEquals(0.35f, qm.playback.value.volume, 0.0001f)
                assertEquals(1.5f, qm.playback.value.speed, 0.0001f)

                // Cold attach applies saved volume and speed before any playback
                val player1 = FakeQueuePlayer()
                qm.attachPlayer(player1)
                assertEquals(0.35f, player1.volume, 0.0001f)
                assertEquals(1.5f, player1.speed, 0.0001f)

                // Detaching preserves cached speed instead of snapping back to 1.0x
                qm.detachPlayer()
                assertEquals(1.5f, qm.playback.value.speed, 0.0001f)

                // Detached setSpeed updates UI immediately and replays on next attach
                qm.setSpeed(1.25f)
                assertEquals(1.25f, qm.playback.value.speed, 0.0001f)
                val player2 = FakeQueuePlayer()
                qm.attachPlayer(player2)
                assertEquals(1.25f, player2.speed, 0.0001f)

                // Cold-start user reset to 1.0x must not be overwritten by async DataStore/restoreSnapshot
                val qm2 = QueueManager(
                    FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), settings, scope,
                )
                val player3 = FakeQueuePlayer()
                qm2.attachPlayer(player3)
                qm2.setSpeed(1.0f) // user explicitly resets to 1.0x before async restore completes
                qm2.restoreSnapshot()
                runCurrent()
                assertEquals(1.0f, player3.speed, 0.0001f)
                assertEquals(1.0f, qm2.playback.value.speed, 0.0001f)
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
            }
        }

    // ── #10-13: seekTo clamps negative values and updates lastPositionMs before refreshPlayback ──

    @Test
    fun `QueueManager seekTo updates detached playback position immediately and clamps negative input`() =
        runTest {
            val qm = QueueManager(
                FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(),
                backgroundScope,
            )
            qm.playQueue(listOf(track("a")), startIndex = 0, source = src, playWhenReady = false)

            qm.seekTo(12_345L)
            assertEquals(12_345L, qm.playback.value.positionMs)

            qm.seekTo(-500L)
            assertEquals(0L, qm.playback.value.positionMs)

            val player = FakeQueuePlayer()
            qm.attachPlayer(player)
            assertEquals(0L, player.positionMs)
        }

    // ── #10-14: ensureServiceUp while backgrounded & idle is adopted and unbound ──

    @Test
    fun `PlaybackController ensureServiceUp while backgrounded and idle is adopted and unbound after grace period`() =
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
                            connectivity = FakeConnectivityObserver(),
                            registry = TrackRegistry(),
                            baseUrlStore = FakeServerUrlStore(),
                            prober = testArtifactProber(FakeMeowSyncApi(), FakeServerUrlStore()),
                        ),
                        OkHttpClient(),
                        FakeServerUrlStore(),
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
                val futures = ArrayDeque(listOf(f1, f2))
                controller.futureFactory = {
                    builds++
                    futures.removeFirst()
                }
                controller.pollSampler = { Triple(0L, 0L, null) }

                // Initial bind while paused, then move to background and let it unbind
                qm.playQueue(listOf(track("1")), 0, src, playWhenReady = false)
                scheduler.advanceTimeBy(PlaybackController.RECONNECT_INITIAL_MS + 1)
                val ctrl1 = shellController()
                f1.setOffThread(ctrl1)
                scheduler.runCurrent()
                assertEquals(1, builds)

                fg.value = false
                scheduler.runCurrent()
                scheduler.advanceTimeBy(controller.backgroundUnbindGraceMs + 100L)
                scheduler.runCurrent()
                assertEquals(1, released.size)
                assertTrue(released[0] === ctrl1)

                // Now parked in awaitPlaybackDemand() while backgrounded and idle.
                // Invoke a non-playing command that triggers ensureServiceUp() (e.g. toggleLoop).
                controller.toggleLoop()
                assertEquals(2, builds)
                val ctrl2 = shellController()
                f2.setOffThread(ctrl2)
                scheduler.runCurrent()

                // Must be adopted by init loop and unbound after backgroundUnbindGraceMs (not orphaned!)
                scheduler.advanceTimeBy(controller.backgroundUnbindGraceMs + 100L)
                scheduler.runCurrent()
                assertEquals("Background idle controller from ensureServiceUp must be unbound", 2, released.size)
                assertTrue(released[1] === ctrl2)
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
            }
        }

    // ── #26-2: QueueManager preference sync stale-read clobber guard & cold-start volumeSetLocally ──

    @Test
    fun `QueueManager preference sync drops stale DataStore read when local speed or volume write occurs mid-read`() =
        runTest {
            val main = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(main)
            val scope = CoroutineScope(SupervisorJob() + main)
            try {
                val prefState = MutableStateFlow(
                    preferencesOf(
                        SettingsRepository.KEY_PLAYBACK_VOLUME to 0.4f,
                        SettingsRepository.KEY_PLAYBACK_SPEED to 1.0f,
                    ),
                )
                val gateStaleSpeedRead = CompletableDeferred<Unit>()
                val gateStaleVolumeRead = CompletableDeferred<Unit>()
                var suspendNextSpeedRead = false
                var suspendNextVolumeRead = false
                val gatedStore = object : DataStore<Preferences> {
                    override val data: Flow<Preferences> = flow {
                        val snapshot = prefState.value
                        if (suspendNextSpeedRead) {
                            suspendNextSpeedRead = false
                            gateStaleSpeedRead.await()
                            emit(snapshot)
                            return@flow
                        }
                        if (suspendNextVolumeRead) {
                            suspendNextVolumeRead = false
                            gateStaleVolumeRead.await()
                            emit(snapshot)
                            return@flow
                        }
                        prefState.collect { emit(it) }
                    }

                    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                        val next = transform(prefState.value)
                        prefState.value = next
                        return next
                    }
                }
                val settings = SettingsRepository(gatedStore, KeyValueStore(MapSharedPreferences()), main)
                val qm = QueueManager(
                    FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), settings, scope,
                )
                val player = FakeQueuePlayer()
                qm.attachPlayer(player)
                runCurrent()
                assertEquals(0.4f, player.volume, 0.0001f)
                assertEquals(1.0f, player.speed, 0.0001f)

                val ctl = PlaybackControllerCore(qm, settings, scope)

                // Trigger an external speed emission whose .first() suspends with stale 1.25f.
                suspendNextSpeedRead = true
                settings.setPlaybackSpeed(1.25f)
                runCurrent()

                // While that .first() is suspended, user locally sets speed to 1.75f (and even finishes writing!).
                ctl.setSpeed(1.75f)
                runCurrent()
                assertEquals(1.75f, player.speed, 0.0001f)

                // Releasing the stale 1.25f read must NOT clobber 1.75f.
                gateStaleSpeedRead.complete(Unit)
                runCurrent()
                assertEquals(1.75f, player.speed, 0.0001f)
                assertEquals(1.75f, qm.playback.value.speed, 0.0001f)

                // Repeat for volume: stale 0.55f read must NOT clobber local 0.85f write.
                suspendNextVolumeRead = true
                settings.setPlaybackVolume(0.55f)
                runCurrent()

                ctl.setVolume(0.85f)
                runCurrent()
                assertEquals(0.85f, player.volume, 0.0001f)

                gateStaleVolumeRead.complete(Unit)
                runCurrent()
                assertEquals(0.85f, player.volume, 0.0001f)
                assertEquals(0.85f, qm.playback.value.volume, 0.0001f)
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `observeSettingsVolume preserves cold-start local volume without clobbering or latching volumeSetLocally`() =
        runTest {
            val main = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(main)
            val scope = CoroutineScope(SupervisorJob() + main)
            try {
                val settings = testSettingsRepository(
                    initial = preferencesOf(SettingsRepository.KEY_PLAYBACK_VOLUME to 0.3f),
                    ioDispatcher = main,
                )
                val qm = QueueManager(
                    FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), settings, scope,
                )
                val player = FakeQueuePlayer()
                qm.attachPlayer(player)
                // Local cold-start write before async preference collectors run
                qm.setVolume(0.8f)
                val observer = scope.launch { qm.observeSettingsVolume() }
                runCurrent()

                // Neither init nor observeSettingsVolume may overwrite cold-start local 0.8f with stale 0.3f.
                assertEquals(0.8f, player.volume, 0.0001f)
                assertEquals(0.8f, qm.playback.value.volume, 0.0001f)

                // Subsequent external preference write still propagates cleanly.
                settings.setPlaybackVolume(0.6f)
                runCurrent()
                assertEquals(0.6f, player.volume, 0.0001f)
                assertEquals(0.6f, qm.playback.value.volume, 0.0001f)
                observer.cancel()
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
            }
        }
}
