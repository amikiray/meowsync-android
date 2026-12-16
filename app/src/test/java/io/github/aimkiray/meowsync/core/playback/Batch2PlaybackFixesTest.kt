package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.InMemoryCookieStore
import io.github.aimkiray.meowsync.core.network.OkHttpSessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Batch2PlaybackFixesTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-batch2", "Batch2")

    private fun track(id: String) = Track(id = id, name = "Track $id")

    private fun newManager(scope: CoroutineScope): Pair<QueueManager, FakeQueuePlayer> {
        val qm = QueueManager(
            snapshotDao = FakeQueueSnapshotDao(),
            registry = TrackRegistry(),
            settings = fakeSettingsRepository(),
            json = JsonUtil.json,
            scope = scope,
        )
        val player = FakeQueuePlayer()
        qm.attachPlayer(player)
        return qm to player
    }

    @Test
    fun `playQueue dedup replays tapped track when STATE_ENDED and switches SHUFFLED back to LINEAR`() = runTest {
        val (qm, player) = newManager(backgroundScope)
        val tracks = listOf(track("t0"), track("t1"), track("t2"))
        qm.playQueue(tracks, startIndex = 2, source = src, order = PlaybackOrder.LINEAR)
        player.simulateNaturalEnd()
        assertEquals(QueuePlayer.STATE_ENDED, player.playbackState)

        // Tapping the ended track t2 must play index 2 (t2), not restart at index 0 (t0)
        qm.playQueue(tracks, startIndex = 2, source = src, order = PlaybackOrder.LINEAR)
        assertEquals(2, qm.queueState.value.currentIndex)
        assertEquals("t2", qm.queueState.value.current?.track?.id)
        assertTrue(player.playWhenReady)

        // When queue is SHUFFLED, tapping current track in LINEAR must switch order back to LINEAR
        qm.setPlaybackOrder(PlaybackOrder.SHUFFLED)
        assertEquals(PlaybackOrder.SHUFFLED, qm.queueState.value.order)
        val curId = qm.queueState.value.current!!.track.id
        val linearIdx = tracks.indexOfFirst { it.id == curId }
        qm.playQueue(tracks, startIndex = linearIdx, source = src, order = PlaybackOrder.LINEAR)
        assertEquals(PlaybackOrder.LINEAR, qm.queueState.value.order)

        // STATE_IDLE with shouldBePlaying=true and !isPlaying (e.g. post-error): re-tapping must rebuild/re-prepare
        val oldQueueId = qm.queueState.value.current!!.queueId
        player.playbackState = QueuePlayer.STATE_IDLE
        player.isPlaying = false
        player.playWhenReady = false
        qm.playQueue(tracks, startIndex = linearIdx, source = src, order = PlaybackOrder.LINEAR)
        assertTrue(
            "Re-tapping current track in STATE_IDLE must rebuild queue instead of no-op",
            qm.queueState.value.current!!.queueId != oldQueueId,
        )
    }

    @Test
    fun `skipByOffset ToEnd while detached clears playingIntent`() = runTest {
        val (qm, _) = newManager(backgroundScope)
        qm.playQueue(listOf(track("only")), startIndex = 0, source = src)
        assertTrue(qm.playback.value.playingIntent)
        qm.detachPlayer()

        qm.noteFailureAndSkip("HTTP_404")

        assertFalse(qm.playback.value.playingIntent)
    }

    @Test
    fun `removing current track while detached resets lastPositionMs for promoted track`() = runTest {
        val (qm, player) = newManager(backgroundScope)
        qm.playQueue(listOf(track("a"), track("b")), startIndex = 0, source = src)
        player.positionMs = 90_000L
        qm.pause()
        qm.detachPlayer()

        qm.removeQueueItem(0)
        assertEquals("b", qm.queueState.value.current?.track?.id)

        val reattached = FakeQueuePlayer()
        qm.attachPlayer(reattached)
        assertEquals(0L, reattached.positionMs)
    }

    @Test
    fun `PlaybackControllerCore seekTo immediately projects new position without waiting for poll`() = runTest {
        val coreScope = CoroutineScope(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler))
        val (qm, player) = newManager(coreScope)
        player.durationMs = 200_000L
        val core = object : PlaybackControllerCore(qm, fakeSettingsRepository(), coreScope) {
            fun pushPoll(pos: Long, buf: Long, qid: Long?) = emitPoll(pos, buf, qid)
        }
        try {
            qm.playQueue(listOf(track("a")), startIndex = 0, source = src)
            val qid = qm.queueState.value.current!!.queueId
            core.pushPoll(10_000L, 40_000L, qid)
            assertEquals(10_000L, core.playback.value.positionMs)

            core.seekTo(120_000L, qid)
            assertEquals(120_000L, player.positionMs)
            assertEquals(120_000L, core.playback.value.positionMs)
        } finally {
            coreScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `PlaybackErrorCore reset cancels pending transient retry on long-lived scope`() = runTest {
        val (qm, player) = newManager(backgroundScope)
        qm.playQueue(listOf(track("a")), startIndex = 0, source = src)
        // Simulate playback error stopping the player while QueueManager's shouldBePlaying stays true
        // (so without reset(), retryCurrent() would genuinely resume/re-prepare the player).
        player.playWhenReady = false
        player.playbackState = QueuePlayer.STATE_IDLE
        val sessionManager = SessionManager(OkHttpSessionCookieJar(InMemoryCookieStore()))
        val core = object : PlaybackErrorCore(qm, sessionManager, backgroundScope) {
            override fun launchOnPlayerThread(block: suspend () -> Unit) =
                kotlinx.coroutines.CoroutineScope(coroutineContext).launch { block() }
            fun triggerTransient() = handleTransientError("IO", retryAfterMs = 1_000L, isRateLimited = false)
        }
        core.triggerTransient()
        core.reset()
        advanceTimeBy(5_000L)
        advanceUntilIdle()
        // If reset() did not cancel the retry job, retryCurrent() would have set playWhenReady = true.
        assertFalse(player.playWhenReady)
    }

    @Test
    fun `TrackRegistry maintains LRU eviction and retainOnly`() {
        val reg = TrackRegistry()
        reg.put(track("1"))
        reg.put(track("2"))
        assertEquals("1", reg.get("1")?.id)
        reg.retainOnly(setOf("2"))
        assertNull(reg.get("1"))
        assertEquals("2", reg.get("2")?.id)
        reg.clear()
        assertEquals(0, reg.size)
    }

    @Test
    fun `classifyPlaybackError maps HTTP 429 and 5xx media responses to PAUSE_NETWORK`() {
        assertEquals(
            PlaybackErrorAction.PAUSE_NETWORK,
            classifyPlaybackError(unplayableReason = null, httpStatus = 429, authMarked = false),
        )
        assertEquals(
            PlaybackErrorAction.PAUSE_NETWORK,
            classifyPlaybackError(unplayableReason = null, httpStatus = 503, authMarked = false),
        )
        assertEquals(
            PlaybackErrorAction.PAUSE_NETWORK,
            classifyPlaybackError(unplayableReason = null, httpStatus = 500, authMarked = false),
        )
    }

    @Test
    fun `QueueManager removeByQueueId and moveByQueueId operate safely by identity`() = runTest {
        val (qm, _) = newManager(backgroundScope)
        qm.playQueue(listOf(track("a"), track("b"), track("c")), startIndex = 0, source = src)
        val idB = qm.queueState.value.items[1].queueId
        val idC = qm.queueState.value.items[2].queueId

        assertTrue(qm.moveByQueueId(idC, -1))
        assertEquals(listOf("a", "c", "b"), qm.queueState.value.items.map { it.track.id })

        assertTrue(qm.removeByQueueId(idB))
        assertEquals(listOf("a", "c"), qm.queueState.value.items.map { it.track.id })
        assertFalse(qm.removeByQueueId(idB))
    }

    @Test
    fun `replaceUpcoming evicts dropped tracks from TrackRegistry`() = runTest {
        val reg = TrackRegistry()
        val qm = QueueManager(
            snapshotDao = FakeQueueSnapshotDao(),
            registry = reg,
            settings = fakeSettingsRepository(),
            json = JsonUtil.json,
            scope = backgroundScope,
        )
        qm.playQueue(listOf(track("keep"), track("drop1"), track("drop2")), startIndex = 0, source = src)
        assertNotNull(reg.get("drop1"))

        qm.replaceUpcoming(listOf(track("fresh")), source = src)
        assertNotNull(reg.get("keep"))
        assertNotNull(reg.get("fresh"))
        assertNull(reg.get("drop1"))
        assertNull(reg.get("drop2"))
    }
}
