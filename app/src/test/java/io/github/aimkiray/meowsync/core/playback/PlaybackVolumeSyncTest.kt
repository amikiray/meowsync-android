package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * JVM-only deterministic stress tests for volume-burst serialization and
 * DataStore upstream error handling in [QueueManager.observeSettingsVolume].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackVolumeSyncTest {

    @Test
    fun `delayed DataStore write in wheel burst never rolls live player volume backwards`() = runTest {
        val gateFirstWrite = CompletableDeferred<Unit>()
        val state = MutableStateFlow(emptyPreferences())
        var updateCalls = 0
        val delayedStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = state
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                updateCalls++
                // Block the first explicit volume write (0.54f) mid-flight while 0.58f and 0.62f arrive.
                if (updateCalls == 2) {
                    gateFirstWrite.await()
                }
                val next = transform(state.value)
                state.value = next
                return next
            }
        }
        val settings = SettingsRepository(delayedStore, KeyValueStore(MapSharedPreferences()))
        settings.setUiChrome(SettingsRepository.UI_CHROME_IPOD)

        val player = FakeQueuePlayer()
        val qm = QueueManager(
            FakeQueueSnapshotDao(),
            JsonUtil.json,
            TrackRegistry(),
            settings,
            backgroundScope,
        )
        qm.attachPlayer(player)
        val ctl = PlaybackControllerCore(qm, settings, backgroundScope)
        val observer = backgroundScope.launch { qm.observeSettingsVolume() }
        runCurrent()
        assertEquals(0.5f, player.volume, 0.000001f)
        player.ops.clear()

        // Tick 1 starts and blocks inside DataStore.updateData(0.54f).
        val j1 = launch { ctl.setVolume(0.54f) }
        runCurrent()
        assertEquals(0.54f, player.volume, 0.000001f)

        // Ticks 2 & 3 advance live player immediately to 0.58f -> 0.62f while Tick 1 is still writing 0.54f.
        val j2 = launch { ctl.setVolume(0.58f) }
        val j3 = launch { ctl.setVolume(0.62f) }
        runCurrent()
        assertEquals(0.62f, player.volume, 0.000001f)

        // Release Tick 1's slow 0.54f commit: observeSettingsVolume must NOT whip player back to 0.54f!
        gateFirstWrite.complete(Unit)
        j1.join()
        j2.join()
        j3.join()
        runCurrent()

        val written = player.ops
            .filter { it.startsWith("setVolume(") }
            .map { it.removePrefix("setVolume(").removeSuffix(")").toFloat() }
        // Player smoothly tracks 0.54 -> 0.58 -> 0.62 with zero backwards dip when 0.54 finishes committing.
        assertEquals(listOf(0.54f, 0.58f, 0.62f), written)
        // DataStore writes: 1 (setUiChrome) + 1 (in-flight 0.54) + 1 (final 0.62); superseded 0.58 is coalesced.
        assertEquals(3, updateCalls)
        assertEquals(0.62f, player.volume, 0.000001f)
        assertEquals(0.62f, settings.playbackVolume.first(), 0.000001f)
        observer.cancel()
    }

    @Test
    fun `observeSettingsVolume routes upstream DataStore IOException to onError`() = runTest {
        val failingStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                throw IOException("disk unreadable")
            }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                throw IOException("disk unreadable")
        }
        val settings = SettingsRepository(failingStore, KeyValueStore(MapSharedPreferences()))
        val qm = QueueManager(
            FakeQueueSnapshotDao(),
            JsonUtil.json,
            TrackRegistry(),
            settings,
            backgroundScope,
        )
        val errors = mutableListOf<Throwable>()
        qm.observeSettingsVolume(onError = { errors += it })
        assertEquals(1, errors.size)
        assertTrue(errors.single() is IOException)
    }
}
