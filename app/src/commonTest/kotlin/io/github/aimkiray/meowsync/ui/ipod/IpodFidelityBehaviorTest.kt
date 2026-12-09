package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.ui.components.longMenuHomeAllowed
import io.github.aimkiray.meowsync.ui.pixel.ipodDestructiveHeaderForeground
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodFidelityBehaviorTest {
    @Test
    fun nearestEdgeScrollDelta_onlyScrollsOccludedEdge() {
        assertNear(0f, nearestEdgeScrollDeltaPx(10f, 40f, 0f, 100f))
        assertNear(-5f, nearestEdgeScrollDeltaPx(-5f, 30f, 0f, 100f))
        assertNear(10f, nearestEdgeScrollDeltaPx(70f, 110f, 0f, 100f))
    }

    @Test
    fun nearestEdgeReveal_offscreenBelowAlignsToBottomAfterMaterialize() {
        // scrollToItem puts the row at the top (offset 0); nearest-edge for a
        // below-target then pushes it to the bottom edge of the viewport.
        assertNear(-80f, nearestEdgeRevealDeltaPx(0f, 20f, 0f, 100f, goingDown = true))
        assertNear(0f, nearestEdgeRevealDeltaPx(0f, 20f, 0f, 100f, goingDown = false))
    }

    @Test
    fun topInset_preventsStickyHeaderOcclusionOnUpwardReveal() {
        val topInset = 24
        val vpStart = effectiveViewportStartPx(viewportStartOffset = 0, topInsetPx = topInset)
        assertNear(24f, vpStart)
        assertNear(0f, effectiveViewportStartPx(0, -10))
        // Item sitting partially behind the 24px sticky header scrolls down by -14px to sit at y=24.
        assertNear(-14f, nearestEdgeScrollDeltaPx(10f, 62f, vpStart, 200f))
        // Item already cleanly below the 24px sticky header stays put.
        assertNear(0f, nearestEdgeScrollDeltaPx(24f, 76f, vpStart, 200f))
        // Offscreen upward scroll uses -topInset offset so the row lands below the sticky header.
        assertEquals(-24, revealScrollOffsetPx(goingDown = false, topInsetPx = topInset))
        assertEquals(0, revealScrollOffsetPx(goingDown = true, topInsetPx = topInset))
        assertNear(0f, nearestEdgeRevealDeltaPx(24f, 52f, vpStart, 200f, goingDown = false))
        assertNear(-148f, nearestEdgeRevealDeltaPx(0f, 52f, vpStart, 200f, goingDown = true))
    }

    @Test
    fun destructiveDialogHeaderForeground_meetsWcagAAOnLightAndDarkLcd() {
        fun contrastRatio(a: Color, b: Color): Float {
            val l1 = maxOf(a.luminance(), b.luminance())
            val l2 = minOf(a.luminance(), b.luminance())
            return (l1 + 0.05f) / (l2 + 0.05f)
        }
        val lightFg = ipodDestructiveHeaderForeground(IpodLightColors)
        val darkFg = ipodDestructiveHeaderForeground(IpodDarkColors)
        assertEquals(Color.White, lightFg)
        assertEquals(IpodDarkColors.background, darkFg)
        assertTrue(contrastRatio(lightFg, IpodLightColors.error) >= 4.5f)
        assertTrue(contrastRatio(darkFg, IpodDarkColors.error) >= 4.5f)
    }

    @Test
    fun kenBurnsCadence_fadeStartsFiveSecondsApart() {
        assertEquals(5_000L, KEN_BURNS_CYCLE_MS)
        assertEquals(2_000, KEN_BURNS_FADE_MS)
        assertEquals(20_000, KEN_BURNS_PAN_MS)
        val rotated = kenBurnsRotate(listOf(listOf("a"), listOf("b"), listOf("c")))
        assertEquals(listOf(listOf("b"), listOf("c"), listOf("a")), rotated)
    }

    @Test
    fun progressGeometryAndFraction_areFixedUpstreamValues() {
        assertEquals(40.dp, IpodProgressLabelWidth)
        assertEquals(16.dp, IpodProgressBarHeight)
        assertNear(0.25f, ipodProgressFraction(30_000, 120_000))
        assertNear(0f, ipodProgressFraction(30_000, 0))
        assertNear(1f, ipodProgressFraction(130_000, 120_000))
    }

    @Test
    fun kenBurnsMotionPresets_alternateWithinOverscaledBounds() {
        val presets = (0..7).map(::kenBurnsMotionForCycle)
        // Four distinct presets repeating with period 4.
        assertEquals(4, presets.take(4).toSet().size)
        for (i in 0..3) {
            assertEquals(presets[i], presets[i + 4])
            assertEquals(presets[i], kenBurnsMotionForCycle(i - 4))
        }
        // Adjacent cycles alternate zoom-in / zoom-out and pan directions.
        for (i in 0..3) {
            val current = presets[i]
            val next = presets[i + 1]
            val currentZoomIn = current.endScale > current.startScale
            val nextZoomIn = next.endScale > next.startScale
            assertTrue(currentZoomIn != nextZoomIn, "cycle $i and ${i + 1} must alternate zoom direction")
            val minScale = minOf(current.startScale, current.endScale)
            assertTrue(minScale >= 1.06f, "minScale must provide overscaled bleed margin")
            val halfBleedY = (minScale - 1f) / 2f
            assertTrue(abs(current.startOffsetYFrac) <= halfBleedY)
            assertTrue(abs(current.endOffsetYFrac) <= halfBleedY)
            // On a classic 2:3 right half-pane (paneW/paneH = 2/3, side = paneH),
            // horizontal half-bleed in side fractions is (scale - 2/3) / 2.
            val halfBleedXOnSplitPane = (minScale - 2f / 3f) / 2f
            assertTrue(abs(current.startOffsetXFrac) <= halfBleedXOnSplitPane)
            assertTrue(abs(current.endOffsetXFrac) <= halfBleedXOnSplitPane)
        }
    }

    @Test
    fun kenBurnsReconcileStack_preservesFrontCoverAcrossRefreshes() {
        val initial = listOf(listOf("a"), listOf("b", "b-fallback"), listOf("c"))
        // Rotated to "b" in front.
        val current = kenBurnsRotate(initial)
        assertEquals("b", current.first().first())

        // Background library refresh reorders items, adds "d", and updates "b"'s fallback chain.
        val refreshed = listOf(listOf("d"), listOf("a"), listOf("b", "b-v2"), listOf("c"))
        val reconciled = kenBurnsReconcileStack(current, refreshed)
        assertEquals(
            listOf(listOf("b", "b-v2"), listOf("c"), listOf("d"), listOf("a")),
            reconciled,
        )

        // When the currently shown cover is removed, fall back cleanly to the new list.
        val withoutFront = listOf(listOf("d"), listOf("a"))
        assertEquals(withoutFront, kenBurnsReconcileStack(current, withoutFront))

        // Empty cases behave cleanly.
        assertEquals(emptyList(), kenBurnsReconcileStack(current, emptyList()))
        assertEquals(refreshed, kenBurnsReconcileStack(emptyList(), refreshed))
    }

    @Test
    fun kenBurnsReconcileStack_preserveNextKeepsIncomingCoverDuringFade() {
        val activeFade = listOf(listOf("a"), listOf("b"), listOf("c"))

        // Reorder + insertion during active fade: [D, B, C, A] -> [A, B, D, C]
        val reordered = listOf(listOf("d"), listOf("b", "b-v2"), listOf("c"), listOf("a", "a-v2"))
        val reconciled = kenBurnsReconcileStack(activeFade, reordered, preserveNext = true)
        assertEquals(
            listOf(listOf("a", "a-v2"), listOf("b", "b-v2"), listOf("d"), listOf("c")),
            reconciled,
        )

        // When incoming next cover "b" is removed during fade, "a" stays front and
        // index 1 changes so caller can detect next removal and abort the crossfade cleanly.
        val nextRemoved = listOf(listOf("d"), listOf("c"), listOf("a"))
        val reconciledWithoutNext = kenBurnsReconcileStack(activeFade, nextRemoved, preserveNext = true)
        assertEquals(listOf(listOf("a"), listOf("d"), listOf("c")), reconciledWithoutNext)
        assertTrue(reconciledWithoutNext.getOrNull(1)?.firstOrNull() != "b")

        // When front cover "a" itself is removed during fade, fall back to newFrames.
        val frontRemoved = listOf(listOf("d"), listOf("b"), listOf("c"))
        assertEquals(frontRemoved, kenBurnsReconcileStack(activeFade, frontRemoved, preserveNext = true))
    }

    @Test
    fun homePreviewKey_keepsKenBurnsContinuousAcrossMainAndMusicMenus() {
        val musicItem = IpodMenuItem(IpodMenuId.Music, IpodMenuTree.MUSIC_TITLE)
        val coverFlowItem = IpodMenuItem(IpodMenuId.CoverFlow, IpodMenuTree.COVER_FLOW_TITLE)
        val playlistsItem = IpodMenuItem(IpodMenuId.Playlists, IpodMenuTree.PLAYLISTS_TITLE)
        val settingsItem = IpodMenuItem(IpodMenuId.Settings, IpodMenuTree.SETTINGS_TITLE)
        val shuffleItem = IpodMenuItem(IpodMenuId.Shuffle, IpodMenuTree.SHUFFLE_TITLE)
        val nowPlayingItem = IpodMenuItem(IpodMenuId.NowPlaying, IpodMenuTree.NOW_PLAYING_TITLE)

        val mainMusicKey = ipodHomePreviewKey(
            page = IpodHomePage.Main,
            selectedItem = musicItem,
            hasMusicCovers = true,
            currentTrackId = "t1",
            currentTrackName = "Song",
            currentTrackArtist = "Artist",
            hasNowPlayingCover = true,
        )
        val subCoverFlowKey = ipodHomePreviewKey(
            page = IpodHomePage.Music,
            selectedItem = coverFlowItem,
            hasMusicCovers = true,
            currentTrackId = "t1",
            currentTrackName = "Song",
            currentTrackArtist = "Artist",
            hasNowPlayingCover = true,
        )
        val subPlaylistsKey = ipodHomePreviewKey(
            page = IpodHomePage.Music,
            selectedItem = playlistsItem,
            hasMusicCovers = true,
            currentTrackId = "t1",
            currentTrackName = "Song",
            currentTrackArtist = "Artist",
            hasNowPlayingCover = true,
        )
        assertEquals(IpodHomePreviewKey.MusicArtwork, mainMusicKey)
        assertEquals(IpodHomePreviewKey.MusicArtwork, subCoverFlowKey)
        assertEquals(IpodHomePreviewKey.MusicArtwork, subPlaylistsKey)

        // No covers falls back to MusicEmpty on both Main(Music) and Music sub-menu.
        assertEquals(
            IpodHomePreviewKey.MusicEmpty,
            ipodHomePreviewKey(
                page = IpodHomePage.Main,
                selectedItem = musicItem,
                hasMusicCovers = false,
                currentTrackId = null,
                currentTrackName = null,
                currentTrackArtist = null,
                hasNowPlayingCover = false,
            ),
        )

        // Settings and Shuffle map to distinct IconCard keys.
        assertEquals(
            IpodHomePreviewKey.IconCard(IpodMenuId.Settings, IpodMenuTree.SETTINGS_TITLE, null),
            ipodHomePreviewKey(
                page = IpodHomePage.Main,
                selectedItem = settingsItem,
                hasMusicCovers = true,
                currentTrackId = "t1",
                currentTrackName = "Song",
                currentTrackArtist = "Artist",
                hasNowPlayingCover = true,
            ),
        )
        assertEquals(
            IpodHomePreviewKey.IconCard(IpodMenuId.Shuffle, IpodMenuTree.SHUFFLE_TITLE, null),
            ipodHomePreviewKey(
                page = IpodHomePage.Main,
                selectedItem = shuffleItem,
                hasMusicCovers = true,
                currentTrackId = "t1",
                currentTrackName = "Song",
                currentTrackArtist = "Artist",
                hasNowPlayingCover = true,
            ),
        )

        // NowPlaying maps to NowPlayingArtwork when a cover is available, else IconCard with metadata.
        assertEquals(
            IpodHomePreviewKey.NowPlayingArtwork("t1"),
            ipodHomePreviewKey(
                page = IpodHomePage.Main,
                selectedItem = nowPlayingItem,
                hasMusicCovers = true,
                currentTrackId = "t1",
                currentTrackName = "Song",
                currentTrackArtist = "Artist",
                hasNowPlayingCover = true,
            ),
        )
        assertEquals(
            IpodHomePreviewKey.IconCard(IpodMenuId.NowPlaying, "Song", "Artist"),
            ipodHomePreviewKey(
                page = IpodHomePage.Main,
                selectedItem = nowPlayingItem,
                hasMusicCovers = true,
                currentTrackId = "t1",
                currentTrackName = "Song",
                currentTrackArtist = "Artist",
                hasNowPlayingCover = false,
            ),
        )
    }

    @Test
    fun previewAndLayerTimings_matchUpstream() {
        assertEquals(220L, IPOD_PREVIEW_DEBOUNCE_MS)
        assertEquals(350, IPOD_SPLIT_ANIMATION_MS)
        assertEquals(350, IPOD_VIEW_LAYER_ANIMATION_MS)
        assertEquals(50, IPOD_SPLIT_HIDE_DELAY_MS)
        assertEquals(300, IPOD_VIEW_CHILD_ANIMATION_MS)
        assertEquals(300, IPOD_COVER_FLOW_LAYER_FADE_MS)
    }

    @Test
    fun longMenuHomeGuard_blocksAuthRoutesAndUndeliverableSessions() {
        assertFalse(
            longMenuHomeAllowed(
                route = "login",
                state = SessionManager.SessionState.LOGGED_IN,
                startDestination = "home",
            ),
        )
        assertFalse(
            longMenuHomeAllowed(
                route = "onboarding",
                state = SessionManager.SessionState.LOGGED_IN,
                startDestination = "home",
            ),
        )
        assertTrue(
            longMenuHomeAllowed(
                route = "player",
                state = SessionManager.SessionState.LOGGED_IN,
                startDestination = "home",
            ),
        )
        assertFalse(
            longMenuHomeAllowed(
                route = "player",
                state = SessionManager.SessionState.SETUP_REQUIRED,
                startDestination = "home",
            ),
        )
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
