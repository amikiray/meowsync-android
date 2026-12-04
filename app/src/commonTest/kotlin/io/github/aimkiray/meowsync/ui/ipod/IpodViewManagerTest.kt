package io.github.aimkiray.meowsync.ui.ipod

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodViewManagerTest {

    @Test
    fun homePages_mapToSplitCoverFlowAndFullLayers() {
        assertEquals(IpodHomeLayerKind.Split, ipodHomeLayerKind(IpodHomePage.Main))
        assertEquals(IpodHomeLayerKind.Split, ipodHomeLayerKind(IpodHomePage.Music))
        assertEquals(IpodHomeLayerKind.CoverFlow, ipodHomeLayerKind(IpodHomePage.CoverFlow))
        assertEquals(IpodHomeLayerKind.Full, ipodHomeLayerKind(IpodHomePage.Playlists))
        assertEquals(IpodHomeLayerKind.Full, ipodHomeLayerKind(IpodHomePage.Archives))
    }

    @Test
    fun splitWidths_areExactlyOneHalf_atEveryAnimationProgress() {
        listOf(0f, 0.25f, 0.5f, 1f).forEach { progress ->
            val menu = ipodSplitMenuGeometry(ownWidthPx = 157f, hiddenProgress = progress)
            val preview = ipodSplitPreviewGeometry(ownWidthPx = 157f, hiddenProgress = progress)
            assertEquals(0.5f, menu.widthFraction, "menu width at progress $progress")
            assertEquals(0.5f, preview.widthFraction, "preview width at progress $progress")
        }
    }

    @Test
    fun hiddenTranslations_useOwnFixedWidth() {
        val ownWidth = 157f
        assertEquals(0f, ipodHiddenSplitTranslationX(ownWidth, progress = 0f))
        assertEquals(-ownWidth, ipodHiddenSplitTranslationX(ownWidth, progress = 1f))
        assertEquals(-ownWidth / 2f, ipodHiddenSplitTranslationX(ownWidth, progress = 0.5f))

        assertEquals(0f, ipodHiddenPreviewTranslationX(ownWidth, progress = 0f))
        assertEquals(ownWidth, ipodHiddenPreviewTranslationX(ownWidth, progress = 1f))
        assertEquals(1f, ipodPreviewAlpha(hiddenProgress = 0f))
        assertEquals(0f, ipodPreviewAlpha(hiddenProgress = 1f))
    }

    @Test
    fun fullScreenTranslation_usesFullWidthWithoutChangingWidth() {
        val fullWidth = 314f
        assertEquals(0f, ipodFullScreenTranslationX(fullWidth, hiddenProgress = 0f))
        assertEquals(fullWidth, ipodFullScreenTranslationX(fullWidth, hiddenProgress = 1f))
        assertEquals(fullWidth / 2f, ipodFullScreenTranslationX(fullWidth, hiddenProgress = 0.5f))
        listOf(0f, 0.5f, 1f).forEach { progress ->
            assertEquals(1f, ipodFullScreenLayerGeometry(fullWidth, progress).widthFraction)
        }
    }

    @Test
    fun splitHideAndShowTiming_matchUpstreamDelays() {
        val hiding = ipodSplitMenuTiming(menuHidden = true)
        assertEquals(IPOD_VIEW_LAYER_ANIMATION_MS, hiding.durationMs)
        assertEquals(IPOD_SPLIT_HIDE_DELAY_MS, hiding.delayMs)
        assertEquals(350, hiding.durationMs)
        assertEquals(50, hiding.delayMs)

        val showing = ipodSplitMenuTiming(menuHidden = false)
        assertEquals(IPOD_VIEW_LAYER_ANIMATION_MS, showing.durationMs)
        assertEquals(0, showing.delayMs)
        assertEquals(350, showing.durationMs)
    }

    @Test
    fun layerZOrders_keepCoverFlowBelowSplitAndFullAboveSplit() {
        assertTrue(IPOD_COVER_FLOW_LAYER_Z_INDEX < IPOD_SPLIT_LAYER_Z_INDEX)
        assertTrue(IPOD_FULL_SCREEN_LAYER_Z_INDEX > IPOD_SPLIT_LAYER_Z_INDEX)
        assertEquals(0f, IPOD_COVER_FLOW_LAYER_Z_INDEX)
        assertEquals(2f, IPOD_SPLIT_LAYER_Z_INDEX)
        assertEquals(3f, IPOD_FULL_SCREEN_LAYER_Z_INDEX)
    }

    @Test
    fun staticSettingsSplit_initializesAlreadyVisible() {
        assertEquals(0f, ipodLayerInitialHiddenProgress(hidden = false))
        assertEquals(1f, ipodLayerInitialHiddenProgress(hidden = true))
        assertEquals(0, ipodSplitMenuTiming(menuHidden = false).delayMs)
    }

    @Test
    fun underlyingSplitPageAndFullExitContent_areRetained() {
        assertEquals(IpodHomePage.Main, ipodHomeSplitPage(IpodHomePage.Main))
        assertEquals(IpodHomePage.Music, ipodHomeSplitPage(IpodHomePage.Music))
        assertEquals(IpodHomePage.Music, ipodHomeSplitPage(IpodHomePage.CoverFlow))
        assertEquals(IpodHomePage.Music, ipodHomeSplitPage(IpodHomePage.Playlists))
        assertEquals(IpodHomePage.Music, ipodHomeSplitPage(IpodHomePage.Archives))

        assertEquals(
            IpodHomePage.Playlists,
            ipodFullScreenRenderedPage(IpodHomePage.Playlists, IpodHomePage.Archives),
        )
        assertEquals(
            IpodHomePage.Playlists,
            ipodFullScreenRenderedPage(null, IpodHomePage.Playlists),
        )
        assertEquals(null, ipodFullScreenRenderedPage(null, null))
    }

    @Test
    fun hiddenAndExitLayers_doNotOwnWheelInput() {
        assertTrue(ipodSplitMenuInputEnabled(IpodHomePage.Main, transitionVisible = true))
        assertTrue(ipodSplitMenuInputEnabled(IpodHomePage.Music, transitionVisible = true))
        assertFalse(ipodSplitMenuInputEnabled(IpodHomePage.Music, transitionVisible = false))
        assertFalse(ipodSplitMenuInputEnabled(IpodHomePage.CoverFlow, transitionVisible = true))
        assertFalse(ipodSplitMenuInputEnabled(IpodHomePage.Playlists, transitionVisible = true))

        assertTrue(ipodCoverFlowInputEnabled(IpodHomePage.CoverFlow))
        assertFalse(ipodCoverFlowInputEnabled(IpodHomePage.Music))

        assertTrue(ipodFullScreenInputEnabled(IpodHomePage.Playlists, IpodHomePage.Playlists))
        assertTrue(ipodFullScreenInputEnabled(IpodHomePage.Archives, IpodHomePage.Archives))
        assertFalse(ipodFullScreenInputEnabled(null, IpodHomePage.Playlists))
        assertFalse(ipodFullScreenInputEnabled(IpodHomePage.Music, IpodHomePage.Playlists))
    }

    @Test
    fun splitShadowAlpha_holdsUntilThreeQuartersThenFadesSmoothlyToZero() {
        assertEquals(1f, ipodSplitShadowAlpha(0f), 0.001f)
        assertEquals(1f, ipodSplitShadowAlpha(0.5f), 0.001f)
        assertEquals(1f, ipodSplitShadowAlpha(0.75f), 0.001f)
        assertEquals(0.5f, ipodSplitShadowAlpha(0.875f), 0.001f)
        assertEquals(0f, ipodSplitShadowAlpha(1f), 0.001f)
        assertEquals(1f, ipodSplitShadowAlpha(-0.2f), 0.001f)
        assertEquals(0f, ipodSplitShadowAlpha(1.2f), 0.001f)
    }

    @Test
    fun rawOwnerRotation_isNotVelocityPremultiplied() {
        val controller = IpodMenuController()
        var direction = 0
        var velocity = 0f
        controller.register(
            IpodMenuOwner(
                onStep = {
                    direction = it.direction
                    velocity = it.velocity
                },
                onActivate = {},
                onLocalBack = { false },
            ),
        )
        controller.step(IpodWheelRotation(direction = -1, velocity = 14f))
        assertEquals(-1, direction)
        assertEquals(14f, velocity)
    }
}
