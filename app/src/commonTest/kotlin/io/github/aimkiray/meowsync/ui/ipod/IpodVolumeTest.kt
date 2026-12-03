package io.github.aimkiray.meowsync.ui.ipod

import io.github.aimkiray.meowsync.core.playback.IPOD_VOLUME_VISIBLE_MS
import io.github.aimkiray.meowsync.core.playback.ipodVolumeTimeoutElapsed
import io.github.aimkiray.meowsync.core.playback.ipodWheelVolume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodVolumeTest {
    @Test
    fun `forward rotation steps exactly 0_04`() {
        assertEquals(0.54f, ipodWheelVolume(0.5f, 1), 0.000001f)
        assertEquals(0.46f, ipodWheelVolume(0.5f, -1), 0.000001f)
    }

    @Test
    fun `repeated forward reaches exactly 1 and never exceeds`() {
        var volume = 0.5f
        repeat(13) { volume = ipodWheelVolume(volume, 1) }
        assertEquals(1f, volume, 0.000001f)
        assertEquals(1f, ipodWheelVolume(volume, 1), 0.000001f)
    }

    @Test
    fun `backward floor is exactly 0_01`() {
        assertEquals(0.01f, ipodWheelVolume(0.05f, -1), 0.000001f)
        assertEquals(0.01f, ipodWheelVolume(0.01f, -1), 0.000001f)
    }

    @Test
    fun `boundary rotations still activate and refresh serial`() {
        var state = IpodVolumeUiState()
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.Rotate)
        assertTrue(state.active)
        assertEquals(1L, state.interactionSerial)
        // Reducer visibility is independent of clamped scalar; boundary rotate still interacts.
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.Rotate)
        assertTrue(state.active)
        assertEquals(2L, state.interactionSerial)
    }

    @Test
    fun `timeout threshold is exact 3000 ms`() {
        assertFalse(ipodVolumeTimeoutElapsed(2_999L))
        assertTrue(ipodVolumeTimeoutElapsed(3_000L))
        assertEquals(3_000L, IPOD_VOLUME_VISIBLE_MS)
    }

    @Test
    fun `stale timeout cannot hide newer interaction`() {
        var state = reduceIpodVolumeEvent(IpodVolumeUiState(), IpodVolumeEvent.Rotate)
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.Timeout(1L))
        assertFalse(state.active)
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.Rotate)
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.Timeout(1L))
        assertTrue(state.active)
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.Timeout(2L))
        assertFalse(state.active)
    }

    @Test
    fun `scrub disables and hides volume and exit does not resurrect`() {
        var state = reduceIpodVolumeEvent(IpodVolumeUiState(), IpodVolumeEvent.Rotate)
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.EnterScrub)
        assertFalse(state.enabled)
        assertFalse(state.active)
        val serial = state.interactionSerial
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.Rotate)
        assertEquals(serial, state.interactionSerial)
        state = reduceIpodVolumeEvent(state, IpodVolumeEvent.ExitScrub)
        assertTrue(state.enabled)
        assertFalse(state.active)
    }

    @Test
    fun `ownership priority actions over scrub over volume`() {
        assertEquals(
            IpodNowPlayingRotationOwner.Actions,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = true, scrubbing = true),
        )
        assertEquals(
            IpodNowPlayingRotationOwner.Scrub,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = true),
        )
        assertEquals(
            IpodNowPlayingRotationOwner.Volume,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = false),
        )
        assertEquals(
            IpodNowPlayingRotationOwner.Overlay,
            ipodNowPlayingRotationOwner(overlayOpen = true, actionsOpen = true, scrubbing = true),
        )
    }

    @Test
    fun `lane matrix and directional translations`() {
        assertEquals(IpodControlLane.Normal, ipodVisibleControlLane(false, false))
        assertEquals(IpodControlLane.Volume, ipodVisibleControlLane(false, true))
        assertEquals(IpodControlLane.Scrub, ipodVisibleControlLane(true, true))
        assertEquals(0f, ipodControlLaneTranslationPercent(IpodControlLane.Normal, IpodControlLane.Normal))
        assertEquals(-110f, ipodControlLaneTranslationPercent(IpodControlLane.Normal, IpodControlLane.Volume))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Volume, IpodControlLane.Normal))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Scrub, IpodControlLane.Normal))
    }
}
