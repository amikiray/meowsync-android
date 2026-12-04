package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
        // Normal exits left (-110%) whenever Scrub or Volume is active.
        assertEquals(0f, ipodControlLaneTranslationPercent(IpodControlLane.Normal, IpodControlLane.Normal))
        assertEquals(-110f, ipodControlLaneTranslationPercent(IpodControlLane.Normal, IpodControlLane.Scrub))
        assertEquals(-110f, ipodControlLaneTranslationPercent(IpodControlLane.Normal, IpodControlLane.Volume))
        // Scrub enters from and exits to the right (+110%).
        assertEquals(0f, ipodControlLaneTranslationPercent(IpodControlLane.Scrub, IpodControlLane.Scrub))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Scrub, IpodControlLane.Normal))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Scrub, IpodControlLane.Volume))
        // Volume enters from and exits to the right (+110%).
        assertEquals(0f, ipodControlLaneTranslationPercent(IpodControlLane.Volume, IpodControlLane.Volume))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Volume, IpodControlLane.Normal))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Volume, IpodControlLane.Scrub))
    }

    @Test
    fun `scrub accent color meets WCAG AA contrast on light and dark LCD`() {
        fun contrastRatio(a: Color, b: Color): Float {
            val hi = maxOf(a.luminance(), b.luminance())
            val lo = minOf(a.luminance(), b.luminance())
            return (hi + 0.05f) / (lo + 0.05f)
        }
        val lightAccent = ipodScrubAccentColor(IpodLightColors)
        val darkAccent = ipodScrubAccentColor(IpodDarkColors)
        assertEquals(IpodLightColors.selectedBottom, lightAccent)
        assertEquals(IpodDarkColors.selectedTop, darkAccent)
        assertTrue(contrastRatio(lightAccent, IpodLightColors.background) >= 4.5f)
        assertTrue(contrastRatio(darkAccent, IpodDarkColors.background) >= 4.5f)
    }

    @Test
    fun `lane matrix is exclusive`() {
        assertEquals(IpodControlLane.Scrub, ipodVisibleControlLane(true, true))
        assertEquals(IpodControlLane.Volume, ipodVisibleControlLane(false, true))
        assertEquals(IpodControlLane.Normal, ipodVisibleControlLane(false, false))
    }

    @Test
    fun `cover flow playing uses shared owner with actions closed`() {
        assertEquals(
            IpodNowPlayingRotationOwner.Volume,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = false),
        )
        assertEquals(
            IpodNowPlayingRotationOwner.Scrub,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = true),
        )
        assertEquals(
            IpodNowPlayingRotationOwner.Overlay,
            ipodNowPlayingRotationOwner(overlayOpen = true, actionsOpen = false, scrubbing = true),
        )
    }

    @Test
    fun `displayed volume prefers in-flight wheel scalar`() {
        assertEquals(0.54f, ipodDisplayedVolume(0.54f, 0.5f))
        assertEquals(0.5f, ipodDisplayedVolume(null, 0.5f))
    }

    @Test
    fun `playback volume mirror ignores stale snapshots until caught up`() {
        assertTrue(ipodShouldAcceptPlaybackVolume(0.5f, null, pending = false))
        assertTrue(ipodShouldAcceptPlaybackVolume(0.5f, 0.5f, pending = false))
        assertFalse(ipodShouldAcceptPlaybackVolume(0.5f, 0.54f, pending = true))
        assertTrue(ipodShouldAcceptPlaybackVolume(0.54f, 0.54f, pending = true))
        assertFalse(ipodShouldAcceptPlaybackVolume(0.5f, 0.58f, pending = true))
        assertTrue(ipodShouldAcceptPlaybackVolume(0.8f, 0.54f, pending = false))
    }

    @Test
    fun `only the visible progress lane accepts drag`() {
        assertTrue(ipodLaneAcceptsDrag(IpodControlLane.Normal, IpodControlLane.Normal))
        assertFalse(ipodLaneAcceptsDrag(IpodControlLane.Scrub, IpodControlLane.Normal))
        assertFalse(ipodLaneAcceptsDrag(IpodControlLane.Normal, IpodControlLane.Volume))
        assertTrue(ipodLaneAcceptsDrag(IpodControlLane.Scrub, IpodControlLane.Scrub))
        assertFalse(ipodLaneAcceptsDrag(IpodControlLane.Volume, IpodControlLane.Volume))
        assertFalse(ipodLaneAcceptsDrag(IpodControlLane.Normal, IpodControlLane.Scrub))
    }

    @Test
    fun `fresh control state starts in volume ownership not scrub`() {
        val state = volumeControlState()
        assertFalse(state.scrubbing)
        assertFalse(state.volumeState.active)
        assertEquals(
            IpodNowPlayingRotationOwner.Volume,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = state.scrubbing),
        )
        assertEquals(
            IpodControlLane.Normal,
            ipodVisibleControlLane(state.scrubbing, state.volumeState.active),
        )
    }

    @Test
    fun `toggle scrub then exit restores volume owner without resurrecting the lane`() {
        val state = volumeControlState()
        state.toggleScrub(30_000L) { _, _ -> }
        assertEquals(
            IpodNowPlayingRotationOwner.Scrub,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = state.scrubbing),
        )
        state.toggleScrub(30_000L) { _, _ -> }
        assertFalse(state.scrubbing)
        assertEquals(
            IpodNowPlayingRotationOwner.Volume,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = state.scrubbing),
        )
        assertFalse(state.volumeState.active)
        assertEquals(
            IpodControlLane.Normal,
            ipodVisibleControlLane(state.scrubbing, state.volumeState.active),
        )
    }

    @Test
    fun `rotateVolume applies local wheel scalar and ignores stale playback argument`() {
        val state = volumeControlState()
        val applied = mutableListOf<Float>()
        val first = ipodWheelVolume(0.5f, 1)
        val second = ipodWheelVolume(first, 1)
        state.rotateVolume(0.5f, 1) { applied += it }
        assertEquals(first, requireNotNull(state.wheelVolume), 0.000001f)
        assertTrue(state.wheelVolumePending)
        assertEquals(first, applied.single(), 0.000001f)
        state.rotateVolume(0.5f, 1) { applied += it }
        assertEquals(second, requireNotNull(state.wheelVolume), 0.000001f)
        assertEquals(2, applied.size)
        assertEquals(second, applied[1], 0.000001f)
        assertEquals(second, ipodDisplayedVolume(state.wheelVolume, 0.5f), 0.000001f)
    }

    @Test
    fun `rotateVolume boundary tick reveals lane without pending a scalar jump`() {
        val state = volumeControlState()
        state.wheelVolume = 1f
        state.rotateVolume(1f, 1) { }
        assertEquals(1f, state.wheelVolume)
        assertFalse(state.wheelVolumePending)
        assertTrue(state.volumeState.active)
    }

    private fun volumeControlState(): IpodNowPlayingControlState = IpodNowPlayingControlState(
        queueId = 1L,
        scrubbingState = mutableStateOf(false),
        scrubTimeState = mutableStateOf(0L),
        pendingScrubState = mutableStateOf(null),
        volumeUiState = mutableStateOf(IpodVolumeUiState()),
        wheelVolumeState = mutableStateOf(null),
        draggingLaneState = mutableStateOf(null),
        dragEnteredScrubState = mutableStateOf(false),
        committedScrubState = mutableStateOf(null),
        seekInvoker = { _, _ -> },
    )
}
