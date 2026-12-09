package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.home.ipodShuffleTracks
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class IpodMenuTreeTest {

    @Test
    fun mainMenu_labelsAndOrder() {
        val items = IpodMenuTree.mainItems(nowPlayingEnabled = true, shuffleEnabled = true)
        assertEquals(
            listOf("音乐", "设置", "随机播放", "正在播放"),
            items.map { it.label },
        )
        assertEquals(
            listOf(IpodMenuId.Music, IpodMenuId.Settings, IpodMenuId.Shuffle, IpodMenuId.NowPlaying),
            items.map { it.id },
        )
        assertTrue(items.all { it.enabled })
    }

    @Test
    fun nowPlaying_staysVisibleWhenDisabled() {
        val items = IpodMenuTree.mainItems(nowPlayingEnabled = false, shuffleEnabled = false)
        val nowPlaying = items.last()
        assertEquals("正在播放", nowPlaying.label)
        assertFalse(nowPlaying.enabled)
        assertFalse(items.first { it.id == IpodMenuId.Shuffle }.enabled)
    }

    @Test
    fun musicMenu_labelsAndOrder() {
        assertEquals(
            listOf("Cover Flow", "我的歌单", "云端下载", "播放历史", "本机下载", "搜索"),
            IpodMenuTree.musicItems().map { it.label },
        )
    }

    @Test
    fun centerOnMusic_opensMusic_evenWithNowPlaying() {
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.Music),
            IpodMenuTree.activateMain(IpodMenuId.Music, nowPlayingEnabled = true),
        )
    }

    @Test
    fun nowPlaying_withoutCurrent_isNone() {
        assertEquals(
            IpodMenuAction.None,
            IpodMenuTree.activateMain(IpodMenuId.NowPlaying, nowPlayingEnabled = false),
        )
        assertEquals(
            IpodMenuAction.OpenPlayer,
            IpodMenuTree.activateMain(IpodMenuId.NowPlaying, nowPlayingEnabled = true),
        )
    }

    @Test
    fun musicDestinations() {
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.CoverFlow),
            IpodMenuTree.activateMusic(IpodMenuId.CoverFlow),
        )
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.Playlists),
            IpodMenuTree.activateMusic(IpodMenuId.Playlists),
        )
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.Archives),
            IpodMenuTree.activateMusic(IpodMenuId.Archives),
        )
        assertEquals(IpodMenuAction.OpenHistory, IpodMenuTree.activateMusic(IpodMenuId.History))
        assertEquals(IpodMenuAction.OpenDownloads, IpodMenuTree.activateMusic(IpodMenuId.Downloads))
        assertEquals(IpodMenuAction.OpenSearch, IpodMenuTree.activateMusic(IpodMenuId.Search))
    }

    @Test
    fun homePages_mapToIndependentLayerKinds() {
        assertEquals(IpodHomeLayerKind.Split, ipodHomeLayerKind(IpodHomePage.Main))
        assertEquals(IpodHomeLayerKind.Split, ipodHomeLayerKind(IpodHomePage.Music))
        assertEquals(IpodHomeLayerKind.CoverFlow, ipodHomeLayerKind(IpodHomePage.CoverFlow))
        assertEquals(IpodHomeLayerKind.Full, ipodHomeLayerKind(IpodHomePage.Playlists))
        assertEquals(IpodHomeLayerKind.Full, ipodHomeLayerKind(IpodHomePage.Archives))
        assertEquals(0, ipodHomeDepth(IpodHomePage.Main))
        assertEquals(1, ipodHomeDepth(IpodHomePage.Music))
        assertEquals(2, ipodHomeDepth(IpodHomePage.CoverFlow))
        assertEquals(2, ipodHomeDepth(IpodHomePage.Playlists))
        assertEquals(2, ipodHomeDepth(IpodHomePage.Archives))
        assertTrue(ipodRouteSplit("settings"))
        assertFalse(ipodRouteSplit("player"))
        assertFalse(ipodRouteSplit("search"))
        assertFalse(ipodRouteSplit("playlist"))
    }

    @Test
    fun libraryPlaylistRoute_encodesLibPrefix() {
        assertEquals("lib_33894312", libraryPlaylistRouteId("33894312"))
        assertEquals("lib_local_pl_yt_x", libraryPlaylistRouteId("local_pl_yt_x"))
        assertEquals(
            "lib_33894312",
            PlaylistIdCodec.decode(libraryPlaylistRouteId("33894312"))?.encoded,
        )
    }

    @Test
    fun coverFlow_emptyAndSingleAreSafe() {
        assertEquals(emptyList(), coverFlowItems(emptyList()))
        assertEquals(-1, stepCoverIndex(0, 0, 1))
        val one = listOf(
            LibraryPlaylistBrief("lib_1", "A", "http://cover", 3, 0L),
        )
        val covers = coverFlowItems(one)
        assertEquals(1, covers.size)
        assertEquals(0, stepCoverIndex(1, 0, 1))
        assertEquals(0, stepCoverIndex(1, 0, -1))
    }

    @Test
    fun coverFlow_offsetsMatchUpstream() {
        // Classipod offsets are proportional to carousel width: sign(pos) *
        // width * (0.25 * min(d, 1) + 0.085 * clamp(d - 1, 0, 3)).
        val width = 314.dp
        assertEquals(0f, coverFlowOffsetX(0f, width).value)
        assertEquals(78.5f, coverFlowOffsetX(1f, width).value, 0.0001f)
        assertEquals(105.19f, coverFlowOffsetX(2f, width).value, 0.0001f)
        assertEquals(-78.5f, coverFlowOffsetX(-1f, width).value, 0.0001f)
        assertEquals(-105.19f, coverFlowOffsetX(-2f, width).value, 0.0001f)
        assertEquals(102.dp, coverFlowCoverSize(300.dp, 240.dp))
        assertEquals(400, CoverFlowPageAnimMs)
        assertTrue(coverFlowCameraDistance(128f) > 0f)
    }

    @Test
    fun coverFlow_skipsBlankCoverUrl() {
        assertEquals(
            emptyList(),
            coverFlowItems(
                listOf(
                    LibraryPlaylistBrief("lib_1", "A", null, 3, 0L),
                    LibraryPlaylistBrief("lib_2", "B", "  ", 1, 0L),
                    LibraryPlaylistBrief("lib_3", "C", "", 2, 0L),
                ),
            ),
        )
        val mixed = coverFlowItems(
            listOf(
                LibraryPlaylistBrief("lib_1", "A", null, 3, 0L),
                LibraryPlaylistBrief("lib_2", "B", "http://cover", 1, 0L),
            ),
        )
        assertEquals(listOf("lib_2"), mixed.map { it.playlistId })
    }

    @Test
    fun shuffleOpensPlayer_onlyOnMain() {
        assertTrue(shuffleOpensPlayer(IpodHomePage.Main))
        assertFalse(shuffleOpensPlayer(IpodHomePage.Music))
        assertFalse(shuffleOpensPlayer(IpodHomePage.CoverFlow))
        assertFalse(shuffleOpensPlayer(IpodHomePage.Playlists))
    }

    @Test
    fun listPlayOpensPlayer_listYesCoverFlowNo() {
        assertTrue(listPlayOpensPlayer(IpodPlaySurface.List))
        assertFalse(listPlayOpensPlayer(IpodPlaySurface.CoverFlowBackside))
    }

    @Test
    fun ipodListPlay_songTapPlayAllAndShuffleOpenPlayerImmediately() = runTest {
        for (action in listOf("songTap", "playAll", "shufflePlay")) {
            val order = mutableListOf<String>()
            ipodListPlay(
                play = { order += "play:$action"; true },
                openPlayer = { order += "open:$action" },
            )
            assertEquals(listOf("play:$action", "open:$action"), order)
        }
    }

    @Test
    fun ipodListPlay_rejectedPlayDoesNotOpenPlayer() = runTest {
        var opened = false
        ipodListPlay(
            play = { false },
            openPlayer = { opened = true },
        )
        assertFalse(opened)
    }

    @Test
    fun ipodListPlay_coverFlowBacksideStaysEmbedded() = runTest {
        var opened = false
        var played = false
        ipodListPlay(
            play = { played = true; true },
            openPlayer = { opened = true },
            surface = IpodPlaySurface.CoverFlowBackside,
        )
        assertTrue(played)
        assertFalse(opened)
    }

    @Test
    fun pixelListPlay_isOutsideIpodOpenPolicy() {
        // Pixel playlist/search/history/downloads call viewModel.playAt /
        // playDownloaded directly and never ipodListPlay, so MiniPlayer stays
        // the path. Only List is in the open-player set.
        assertEquals(
            listOf(IpodPlaySurface.List),
            IpodPlaySurface.entries.filter { listPlayOpensPlayer(it) },
        )
    }

    @OptIn(ExperimentalAtomicApi::class)
    @Test
    fun shuffleInFlight_casRejectsSecondStart() {
        val inFlight = AtomicBoolean(false)
        assertTrue(inFlight.compareAndSet(false, true))
        assertFalse(inFlight.compareAndSet(false, true))
        inFlight.store(false)
        assertTrue(inFlight.compareAndSet(false, true))
    }

    @Test
    fun searchResultWheelIds_putTabToggleFirst() {
        val ids = searchResultWheelIds(listOf("tr:0:a", "tr:1:b"))
        assertEquals(IpodMenuTree.SEARCH_TAB_TOGGLE, ids[0])
        assertEquals(listOf("tr:0:a", "tr:1:b"), ids.drop(1))
    }

    @Test
    fun downloadsWheelIds_emptyUntilLoaded() {
        assertEquals(
            emptyList(),
            downloadsWheelIds(
                loaded = false,
                hasRetryableFailed = true,
                inFlightCount = 2,
                rowIds = listOf("t1"),
            ),
        )
        assertEquals(
            emptyList(),
            downloadsWheelIds(
                loaded = true,
                hasRetryableFailed = false,
                inFlightCount = 0,
                rowIds = emptyList(),
            ),
        )
        assertEquals(
            listOf("retry", "cancel_all", "t1"),
            downloadsWheelIds(
                loaded = true,
                hasRetryableFailed = true,
                inFlightCount = 1,
                rowIds = listOf("t1"),
            ),
        )
        assertEquals(
            listOf("t1", "t2"),
            downloadsWheelIds(
                loaded = true,
                hasRetryableFailed = false,
                inFlightCount = 0,
                rowIds = listOf("t1", "t2"),
            ),
        )
        assertEquals(-1, preserveSelection(emptyList(), emptyList(), "retry"))
    }

    @Test
    fun playlistSubtitle_formatsCountDownloadedAndTombstone() {
        assertEquals("42 首", ipodPlaylistSubtitle(trackCount = 42, downloadedCount = 0, tombstoned = false))
        assertEquals("42 首 · 已下 10", ipodPlaylistSubtitle(trackCount = 42, downloadedCount = 10, tombstoned = false))
        assertEquals("已删除", ipodPlaylistSubtitle(trackCount = 42, downloadedCount = 10, tombstoned = true))
        assertEquals("已删除", ipodPlaylistSubtitle(trackCount = 0, downloadedCount = 0, tombstoned = true))
    }

    @Test
    fun trackOptions_onlyDeleteWhenCompletedDownload() {
        assertEquals(listOf("下载"), ipodTrackOptionLabels(downloaded = false))
        assertEquals(listOf("删除已下载"), ipodTrackOptionLabels(downloaded = true))
        assertTrue(ipodTrackIsDownloaded(DownloadState.COMPLETED))
        assertFalse(ipodTrackIsDownloaded(null))
        assertFalse(ipodTrackIsDownloaded(DownloadState.QUEUED))
        assertFalse(ipodTrackIsDownloaded(DownloadState.RUNNING))
        assertFalse(ipodTrackIsDownloaded(DownloadState.PAUSED))
        assertFalse(ipodTrackIsDownloaded(DownloadState.FAILED))
    }

    @Test
    fun menuStepDelta_capsShortMenusToSingleStep_andKeepsVelocityForLongLists() {
        val fastForward = IpodWheelRotation(direction = 1, velocity = 14f)
        val fastBackward = IpodWheelRotation(direction = -1, velocity = 14f)
        val midForward = IpodWheelRotation(direction = 1, velocity = 10f)
        // Short menus (<= 8 items) step 1-by-1 without overshoot
        assertEquals(1, ipodMenuStepDelta(fastForward, itemCount = 1))
        assertEquals(1, ipodMenuStepDelta(fastForward, itemCount = 4))
        assertEquals(1, ipodMenuStepDelta(fastForward, itemCount = 8))
        assertEquals(-1, ipodMenuStepDelta(fastBackward, itemCount = 7))
        // Long lists (> 8 items) keep full Rockbox 1/3/5/8 velocity acceleration
        assertEquals(8, ipodMenuStepDelta(fastForward, itemCount = 9))
        assertEquals(-8, ipodMenuStepDelta(fastBackward, itemCount = 50))
        assertEquals(5, ipodMenuStepDelta(midForward, itemCount = 20))
        // Underlying wheelSelectionDelta contract is untouched
        assertEquals(8, wheelSelectionDelta(fastForward))
    }

    @Test
    fun shuffleTracks_prefersRecent_thenQueue_thenEmpty() {
        val recent = listOf(Track(id = "a"))
        val queue = listOf(Track(id = "b"))
        assertEquals(recent, ipodShuffleTracks(recent, queue))
        assertEquals(queue, ipodShuffleTracks(emptyList(), queue))
        assertEquals(emptyList(), ipodShuffleTracks(emptyList(), emptyList()))
    }

    @Test
    fun previewAndCoverFlow_useThumbSizedUrl() {
        val noBase: ServerUrlProvider? = null
        val raw = "https://p1.music.126.net/cover.jpg"
        val expected = coverThumbUrl(raw, IPOD_COVER_THUMB_PX, noBase)
        val items = coverFlowItems(
            listOf(LibraryPlaylistBrief("lib_1", "A", raw, 3, 0L)),
            base = noBase,
        )
        assertEquals(expected, items.single().coverUrl)
        assertNotEquals(raw, items.single().coverUrl)
        assertEquals(
            expected,
            previewCoverUrl(
                listOf(LibraryPlaylistBrief("lib_1", "A", raw, 3, 0L)),
                emptyList(),
                base = noBase,
            ),
        )
        val trackRaw = "https://p1.music.126.net/track.jpg"
        assertEquals(
            coverThumbUrl(trackRaw, IPOD_COVER_THUMB_PX, noBase),
            previewCoverUrl(
                emptyList(),
                listOf(Track(id = "t", picUrl = trackRaw)),
                base = noBase,
            ),
        )
    }

    @Test
    fun previewTrackArt_resolvesNeteaseAlbumFallback() {
        // Netease tracks never carry top-level picUrl — the recent-track
        // preview branches must resolve through al.picUrl via the canonical
        // chain, or every netease recent track drops out of the rotation.
        val noBase: ServerUrlProvider? = null
        val alRaw = "https://p1.music.126.net/album.jpg"
        val neteaseTrack = Track(
            id = "33894312",
            al = buildJsonObject { put("picUrl", alRaw) },
        )
        assertEquals(
            coverThumbUrl(alRaw, IPOD_COVER_THUMB_PX, noBase),
            previewCoverUrl(emptyList(), listOf(neteaseTrack), base = noBase),
        )
        assertEquals(
            listOf(coverThumbUrl(alRaw, IPOD_COVER_THUMB_PX, noBase)),
            previewCoverUrls(emptyList(), listOf(neteaseTrack), base = noBase),
        )
        // Tracks with no artwork anywhere contribute nothing, never a null entry.
        assertEquals(emptyList(), previewCoverUrls(emptyList(), listOf(Track(id = "x")), base = noBase))
        assertEquals(null, previewCoverUrl(emptyList(), listOf(Track(id = "x")), base = noBase))
        val local = "file:///covers/33894312.cover"
        assertEquals(
            listOf(local, coverThumbUrl(alRaw, IPOD_COVER_THUMB_PX, noBase)),
            previewCoverChains(
                emptyList(),
                listOf(neteaseTrack),
                base = noBase,
                downloadedCoverUri = { if (it == "33894312") local else null },
            ).single(),
        )
    }

    @Test
    fun largeCoverRequestPx_scalesPhysicalDisplayWithHeadroom() {
        // 128 dp at the 3.25 px/dp validation density is 416 physical px;
        // 1.25× headroom makes the Cover Flow/Ken Burns request exactly 520 px.
        assertEquals(520, ipodLargeCoverRequestPx(416))
        assertEquals(600, ipodLargeCoverRequestPx(480))
        // Fractional products round up instead of undersampling.
        assertEquals(322, ipodLargeCoverRequestPx(257))
        assertEquals(1000, ipodLargeCoverRequestPx(800))
    }

    @Test
    fun largeCoverRequestPx_clampsLowAndHighEdges() {
        assertEquals(320, ipodLargeCoverRequestPx(-1))
        assertEquals(320, ipodLargeCoverRequestPx(0))
        assertEquals(320, ipodLargeCoverRequestPx(255))
        assertEquals(320, ipodLargeCoverRequestPx(256))
        assertEquals(1024, ipodLargeCoverRequestPx(819))
        assertEquals(1024, ipodLargeCoverRequestPx(820))
        assertEquals(1024, ipodLargeCoverRequestPx(2_000))
    }

    @Test
    fun largeCoverRequestPx_isMonotonicAcrossDisplaySizes() {
        var previous = ipodLargeCoverRequestPx(-100)
        for (displayPx in -99..1_200) {
            val current = ipodLargeCoverRequestPx(displayPx)
            assertTrue(
                current >= previous,
                "request regressed at $displayPx px: $previous -> $current",
            )
            previous = current
        }
    }

    @Test
    fun coverFlowAndPreview_forwardExplicitLargeRequestSize() {
        val noBase: ServerUrlProvider? = null
        val raw = "https://p1.music.126.net/cover.jpg"
        val largePx = 520
        val expected = coverThumbUrl(raw, largePx, noBase)
        val item = coverFlowItems(
            listOf(LibraryPlaylistBrief("lib_1", "A", raw, 3, 0L)),
            base = noBase,
            sizePx = largePx,
        ).single()
        assertEquals(expected, item.coverUrl)
        assertEquals(
            listOf(expected),
            previewCoverUrls(
                listOf(LibraryPlaylistBrief("lib_1", "A", raw, 3, 0L)),
                emptyList(),
                base = noBase,
                sizePx = largePx,
            ),
        )
    }
}

class WheelOverlayLockTest {

    @Test
    fun activate_noOpWhileImeOwnsFocus() {
        var count = 0
        wheelActivateIfUnlocked(blocked = true) { count++ }
        assertEquals(0, count)
        wheelActivateIfUnlocked(blocked = false) { count++ }
        assertEquals(1, count)
    }

    @Test
    fun step_noOpWhileLocked() {
        var stepped = 0
        wheelStepIfUnlocked(blocked = true, delta = 1) { stepped += it }
        assertEquals(0, stepped)
        wheelStepIfUnlocked(blocked = false, delta = 2) { stepped += it }
        assertEquals(2, stepped)
    }

    @Test
    fun localBack_dismissesOverlayThenFallsBack() {
        var dismissed = 0
        var fallback = 0
        assertTrue(
            wheelLocalBackOverlay(overlayOpen = true, dismissOverlay = { dismissed++ }) {
                fallback++
                true
            },
        )
        assertEquals(1, dismissed)
        assertEquals(0, fallback)
        assertTrue(
            wheelLocalBackOverlay(overlayOpen = false, dismissOverlay = { dismissed++ }) {
                fallback++
                true
            },
        )
        assertEquals(1, dismissed)
        assertEquals(1, fallback)
        assertFalse(wheelLocalBackOverlay(overlayOpen = false, dismissOverlay = { dismissed++ }))
    }

    @Test
    fun imeFocused_keepsOwner_localBackConsumesMenu() {
        val controller = IpodMenuController()
        val fieldFocused = true
        var imeDismissed = 0
        var routePopped = 0
        var activated = 0
        var stepped = 0
        controller.register(
            IpodMenuOwner(
                onStep = { rotation ->
                    wheelStepIfUnlocked(fieldFocused, rotation.direction) { stepped += it }
                },
                onActivate = { wheelActivateIfUnlocked(fieldFocused) { activated++ } },
                onLocalBack = {
                    wheelLocalBackOverlay(fieldFocused, { imeDismissed++ }) {
                        routePopped++
                        false
                    }
                },
            ),
        )
        controller.step(IpodWheelRotation(direction = 1, velocity = 20f))
        controller.activate()
        val consumed = controller.localBack()
        assertTrue(controller.hasOwner)
        assertEquals(0, stepped)
        assertEquals(0, activated)
        assertTrue(consumed)
        assertEquals(1, imeDismissed)
        assertEquals(0, routePopped)
    }

    @Test
    fun imeFocused_tapActivates_wheelCenterDoesNot() {
        assertTrue(imeWheelLocked(true))
        assertFalse(imeTapLocked(true))
        assertFalse(imeWheelLocked(false))
        assertFalse(imeTapLocked(false))
        var taps = 0
        var centers = 0
        val ime = true
        if (!imeTapLocked(ime)) taps++
        wheelActivateIfUnlocked(imeWheelLocked(ime)) { centers++ }
        assertEquals(1, taps)
        assertEquals(0, centers)
    }
}

class IpodHomePageHolderTest {

    @Test
    fun resetToMain_writesPageSynchronously() {
        val holder = IpodHomePageHolder(IpodHomePage.Archives)
        assertEquals(IpodHomePage.Archives, holder.page)
        holder.resetToMain()
        assertEquals(IpodHomePage.Main, holder.page)
        holder.page = IpodHomePage.Music
        holder.resetToMain()
        assertEquals(IpodHomePage.Main, holder.page)
    }

    @Test
    fun saver_restoresNamedPage() {
        val archives = IpodHomePageHolder.Saver.restore("Archives")
        assertEquals(IpodHomePage.Archives, archives?.page)
        val unknown = IpodHomePageHolder.Saver.restore("Nope")
        assertEquals(IpodHomePage.Main, unknown?.page)
    }
}

class IpodSelectionTest {

    @Test
    fun firstEnabled_and_skipDisabled_and_clamp() {
        val enabled = listOf(true, false, true, false)
        assertEquals(0, firstEnabledIndex(enabled))
        assertEquals(2, stepSelection(enabled, 0, 1))
        assertEquals(2, stepSelection(enabled, 2, 1))
        assertEquals(0, stepSelection(enabled, 2, -1))
        assertEquals(0, stepSelection(enabled, 0, -1))
        assertEquals(-1, firstEnabledIndex(listOf(false, false)))
        assertEquals(-1, stepSelection(listOf(false, false), 0, 1))
        assertEquals(-1, stepSelection(emptyList(), 0, 1))
    }

    @Test
    fun emptyPlaylistPlayRow_isDisabledAndSkipped() {
        val ids = listOf(IpodMenuTree.PLAY_TITLE, IpodMenuTree.OPTIONS_TITLE)
        val enabled = listOf(false, true)
        assertEquals(1, preserveSelection(ids, enabled, null))
        assertEquals(1, preserveSelection(ids, enabled, IpodMenuTree.PLAY_TITLE))
    }

    @Test
    fun downloadsResolvedId_nullAndMissingRetryFallBackToFirstAvailable() {
        val withRetry = downloadsWheelIds(
            loaded = true,
            hasRetryableFailed = true,
            inFlightCount = 0,
            rowIds = listOf("t1"),
        )
        val enabled = List(withRetry.size) { true }
        assertEquals("retry", withRetry.getOrNull(preserveSelection(withRetry, enabled, null)))
        val noRetry = downloadsWheelIds(
            loaded = true,
            hasRetryableFailed = false,
            inFlightCount = 0,
            rowIds = listOf("t1"),
        )
        val noRetryOn = List(noRetry.size) { true }
        assertEquals("t1", noRetry.getOrNull(preserveSelection(noRetry, noRetryOn, "retry")))
    }

    @Test
    fun preserveSelection_byIdentity_thenNearest() {
        val ids = listOf("a", "b", "c")
        assertEquals(1, preserveSelection(ids, listOf(true, true, true), "b"))
        assertEquals(2, preserveSelection(ids, listOf(false, false, true), "b"))
        assertEquals(-1, preserveSelection(ids, listOf(false, false, false), "b"))
        assertEquals(0, preserveSelection(ids, listOf(true, true, true), null))
    }

    @Test
    fun preserveSelection_keepsRowAfterOptionsChild() {
        val archives = listOf("import", "42", "99")
        val archivesOn = List(archives.size) { true }
        assertEquals(1, preserveSelection(archives, archivesOn, "42"))
        assertEquals(0, preserveSelection(archives, archivesOn, null))
        val search = searchResultWheelIds(listOf("tr:0:a", "tr:1:b"))
        val searchOn = List(search.size) { true }
        assertEquals(2, preserveSelection(search, searchOn, "tr:1:b"))
        assertEquals(0, preserveSelection(search, searchOn, null))
    }

    @Test
    fun liveSelectionIndex_chainsThreeSynchronousTicksInOneBurst() {
        val enabled = List(6) { true }
        val liveIndex = IpodLiveSelectionIndex(initial = 0)
        val liveQueueIndex = IpodLiveSelectionIndex(initial = 0)
        val controller = IpodMenuController()
        val seen = mutableListOf<Int>()
        controller.register(
            IpodMenuOwner(
                onStep = { rotation ->
                    val delta = ipodMenuStepDelta(rotation, itemCount = enabled.size)
                    seen += liveIndex.step(enabled, delta)
                    liveQueueIndex.stepClamped(enabled.size, delta)
                },
                onActivate = {},
                onLocalBack = { false },
            ),
        )
        val accumulator = WheelAngleAccumulator(thresholdDeg = 23f)
        accumulator.advance(0) { }
        accumulator.advance(70) { dir ->
            controller.step(IpodWheelRotation(direction = dir, velocity = 14f))
        }
        assertEquals(listOf(1, 2, 3), seen)
        assertEquals(3, liveIndex.current)
        assertEquals(3, liveQueueIndex.current)
    }

    @Test
    fun liveSelectionIndex_skipsDisabledMidBurst_reversesAndHandlesEmptyList() {
        val enabled = listOf(true, false, true, false, true, true)
        val liveIndex = IpodLiveSelectionIndex(initial = 0)
        val accumulator = WheelAngleAccumulator(thresholdDeg = 23f)
        val forwardSeen = mutableListOf<Int>()
        accumulator.advance(0) { }
        // +70° -> 3 forward ticks skipping disabled indices 1 and 3: 0 -> 2 -> 4 -> 5.
        accumulator.advance(70) { dir ->
            forwardSeen += liveIndex.step(enabled, dir)
        }
        assertEquals(listOf(2, 4, 5), forwardSeen)
        assertEquals(5, liveIndex.current)

        // Reverse burst (-70° from anchor 70° -> 0°) -> 3 backward ticks: 5 -> 4 -> 2 -> 0.
        val reverseSeen = mutableListOf<Int>()
        accumulator.reset()
        accumulator.advance(70) { }
        accumulator.advance(0) { dir ->
            reverseSeen += liveIndex.step(enabled, dir)
        }
        assertEquals(listOf(4, 2, 0), reverseSeen)
        assertEquals(0, liveIndex.current)

        // Empty list returns -1 for both step() and stepClamped().
        val emptyLive = IpodLiveSelectionIndex(initial = 2)
        assertEquals(-1, emptyLive.step(emptyList(), 1))
        assertEquals(-1, emptyLive.current)
        assertEquals(-1, emptyLive.stepClamped(0, 1))
        assertEquals(-1, emptyLive.current)
    }
}

class IpodMenuControllerTest {

    @Test
    fun staleUnregister_doesNotClearNewerOwner() {
        val controller = IpodMenuController()
        var stepped = 0
        val first = IpodMenuOwner(onStep = {}, onActivate = {}, onLocalBack = { false })
        val second = IpodMenuOwner(
            onStep = { stepped += it.direction },
            onActivate = {},
            onLocalBack = { false },
        )
        val unregisterFirst = controller.register(first)
        controller.register(second)
        unregisterFirst()
        controller.step(IpodWheelRotation(direction = 1, velocity = 20f))
        controller.activate()
        assertEquals(1, stepped)
        assertTrue(controller.hasOwner)
    }

    @Test
    fun noOwner_isNoOp() {
        val controller = IpodMenuController()
        controller.step(IpodWheelRotation(direction = 1, velocity = 20f))
        controller.activate()
        assertFalse(controller.localBack())
        assertFalse(controller.hasOwner)
    }

    @Test
    fun controllerStep_passesRawRotationWithoutVelocityPremultiplication() {
        val controller = IpodMenuController()
        var seen: IpodWheelRotation? = null
        controller.register(
            IpodMenuOwner(
                onStep = { seen = it },
                onActivate = {},
                onLocalBack = { false },
            ),
        )
        controller.step(IpodWheelRotation(direction = -1, velocity = 14f))
        assertEquals(-1, seen?.direction)
        assertEquals(14f, seen?.velocity)
    }

    @Test
    fun quickPushAndPop_restoresRetainedOwnerUnderneath() {
        val controller = IpodMenuController()
        var homeSteps = 0
        var playlistSteps = 0
        val home = IpodMenuOwner(
            onStep = { homeSteps += it.direction },
            onActivate = {},
            onLocalBack = { false },
        )
        val playlist = IpodMenuOwner(
            onStep = { playlistSteps += it.direction },
            onActivate = {},
            onLocalBack = { false },
        )
        val unregisterHome = controller.register(home)
        val unregisterPlaylist = controller.register(playlist)
        assertTrue(controller.activeOwner === playlist)

        // Quick MENU pops Playlist before Home's exit transition disposes Home.
        unregisterPlaylist()
        assertTrue(controller.activeOwner === home)
        assertTrue(controller.hasOwner)

        controller.step(IpodWheelRotation(direction = 1, velocity = 20f))
        assertEquals(1, homeSteps)
        assertEquals(0, playlistSteps)

        unregisterHome()
        assertEquals(null, controller.activeOwner)
        assertFalse(controller.hasOwner)
    }

    @Test
    fun unregisterUnderneath_keepsTopOwnerUntilTopUnregisters() {
        val controller = IpodMenuController()
        val first = IpodMenuOwner(onStep = {}, onActivate = {}, onLocalBack = { false })
        val second = IpodMenuOwner(onStep = {}, onActivate = {}, onLocalBack = { false })
        val unregisterFirst = controller.register(first)
        val unregisterSecond = controller.register(second)

        unregisterFirst()
        assertTrue(controller.activeOwner === second)
        assertTrue(controller.hasOwner)

        unregisterSecond()
        assertEquals(null, controller.activeOwner)
        assertFalse(controller.hasOwner)
    }
}

class WheelDebounceTest {

    @Test
    fun leadingEdge_75ms_withFakeClock() {
        var now = 0L
        val gate = WheelStepGate(75L) { now }
        assertTrue(gate.tryAccept())
        now = 74
        assertFalse(gate.tryAccept())
        now = 75
        assertTrue(gate.tryAccept())
        now = 149
        assertFalse(gate.tryAccept())
        now = 150
        assertTrue(gate.tryAccept())
    }
}
