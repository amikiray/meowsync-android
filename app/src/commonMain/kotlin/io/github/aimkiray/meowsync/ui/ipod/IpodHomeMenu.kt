package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.feature.home.CoverFlowBacksideResult
import io.github.aimkiray.meowsync.core.util.ServerProvenance
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.core.util.coverUrls
import io.github.aimkiray.meowsync.core.util.provenance
import io.github.aimkiray.meowsync.core.util.refreshableByUpstream
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.ErrorState
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.components.LocalDownloadedCovers
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelEffects
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IpodHomeMenu(
    library: ScreenState<List<LibraryPlaylistBrief>>,
    archives: ScreenState<List<ServerPlaylist>>,
    recent: List<Track>,
    downloadedCounts: Map<String, Int>,
    tombstonedIds: Set<String>,
    archivesBusy: Boolean,
    nowPlayingEnabled: Boolean,
    shuffleEnabled: Boolean,
    coverFlowBackside: CoverFlowBacksideResult?,
    playback: PlaybackUiState?,
    queueState: QueueState?,
    onSelectCoverFlowBackside: (String?) -> Unit,
    onPlayCoverFlowBackside: (Int, (Boolean) -> Unit) -> Unit,
    onCoverFlowSeek: (Long, Long?) -> Unit,
    onCoverFlowVolume: (Float) -> Unit,
    overlayOpen: Boolean = false,
    onDismissOverlay: () -> Unit = {},
    onOpenPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenLyrics: () -> Unit = {},
    onShuffle: () -> Unit,
    onCreatePlaylist: () -> Unit = {},
    onImport: () -> Unit,
    onRetryArchives: () -> Unit,
    onRefreshArchive: (ServerPlaylist) -> Unit = {},
    onDownloadArchive: (ServerPlaylist) -> Unit = {},
    onRequestDeleteArchive: (ServerPlaylist) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val holder = LocalIpodHomePageHolder.current
    val page = holder?.page ?: IpodHomePage.Main
    fun setPage(next: IpodHomePage) {
        holder?.page = next
    }
    val playing = LocalIpodPlaying.current
    val libraryReady = library is ScreenState.Ready
    val playlists = (library as? ScreenState.Ready)?.data.orEmpty()
    val base = LocalServerUrlProvider.current
    // Cover Flow cover edge is dynamic (constraints-driven) in the Classipod
    // spec. The carousel reports its first measured pixel size upward; until
    // then the previous fixed 128 dp edge seeds the request. Coil cache keys
    // change at most once per density/layout, so the re-resolve is cheap.
    val fallbackCoverPx = with(LocalDensity.current) { 128.dp.roundToPx() }
    var measuredCoverPx by remember { mutableIntStateOf(0) }
    val largeCoverPx = ipodLargeCoverRequestPx(
        if (measuredCoverPx > 0) measuredCoverPx else fallbackCoverPx,
    )
    // One density-aware size feeds both large surfaces. The Ken Burns pane is
    // slightly wider than the cover and zooms, but the shared 1.25×
    // headroom covers both; sharing the size also shares Coil cache keys
    // instead of fetching two copies of the same artwork.
    val covers = remember(playlists, base, largeCoverPx) {
        coverFlowItems(playlists, base, sizePx = largeCoverPx)
    }
    val localCovers = LocalDownloadedCovers.current
    val previewChains = remember(playlists, recent, base, largeCoverPx, localCovers) {
        previewCoverChains(
            playlists,
            recent,
            base,
            sizePx = largeCoverPx,
            downloadedCoverUri = { id -> localCovers?.coverUri(id) },
        )
    }
    val mainItems = IpodMenuTree.mainItems(nowPlayingEnabled, shuffleEnabled)
    val musicItems = IpodMenuTree.musicItems()
    var mainSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var musicSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val previewItems = if (page == IpodHomePage.Main) mainItems else musicItems
    val previewSelectedId = if (page == IpodHomePage.Main) mainSelectedId else musicSelectedId
    val previewIndex = preserveSelection(
        previewItems.map { it.id.name },
        previewItems.map { it.enabled },
        previewSelectedId,
    )
    val previewItem = previewItems.getOrNull(previewIndex)
    val splitPage = ipodHomeSplitPage(page)
    val fullPage = page.takeIf { ipodHomeLayerKind(it) == IpodHomeLayerKind.Full }
    var coverIndex by rememberSaveable { mutableIntStateOf(0) }
    var coverSelectedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var coverPlaying by rememberSaveable { mutableStateOf(false) }
    var coverBacksideIndex by rememberSaveable { mutableIntStateOf(0) }
    val coverIds = covers.map { it.playlistId }
    val coverState = coverFlowSelectionForLibrary(
        CoverFlowSelectionState(
            activeIndex = coverIndex,
            selectedPlaylistId = coverSelectedPlaylistId,
            playing = coverPlaying,
            backsideIndex = coverBacksideIndex,
        ),
        libraryReady,
        coverIds,
    )
    fun setCoverState(next: CoverFlowSelectionState) {
        coverIndex = next.activeIndex
        coverSelectedPlaylistId = next.selectedPlaylistId
        coverPlaying = next.playing
        coverBacksideIndex = next.backsideIndex
    }
    LaunchedEffect(libraryReady, coverState, coverIds) {
        if (!libraryReady) return@LaunchedEffect
        if (coverState.activeIndex != coverIndex ||
            coverState.selectedPlaylistId != coverSelectedPlaylistId ||
            coverState.playing != coverPlaying ||
            coverState.backsideIndex != coverBacksideIndex
        ) {
            setCoverState(coverState)
        }
    }
    LaunchedEffect(coverSelectedPlaylistId) {
        onSelectCoverFlowBackside(coverSelectedPlaylistId)
    }
    val hasCurrentQueueItem = queueState?.current != null
    LaunchedEffect(coverState.mode, hasCurrentQueueItem) {
        val unwound = unwindCoverFlowPlayingWithoutQueue(coverState, hasCurrentQueueItem)
        if (unwound != coverState) {
            setCoverState(unwound)
        }
    }
    val effectiveCoverBackside = coverFlowBackside?.takeIf {
        it.playlistId == coverState.selectedPlaylistId
    }
    val coverBacksideRowCount = coverFlowBacksideRowCount(effectiveCoverBackside)
    LaunchedEffect(coverBacksideRowCount, coverState.mode) {
        val clamped = clampCoverFlowBacksideIndex(coverBacksideRowCount, coverBacksideIndex)
        if (clamped != coverBacksideIndex) coverBacksideIndex = clamped
    }
    var playlistSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val playlistListState = rememberLazyListState()
    var archiveSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var archiveOptionsId by rememberSaveable { mutableStateOf<String?>(null) }
    val archiveListState = rememberLazyListState()
    LaunchedEffect(page) {
        if (page != IpodHomePage.Archives && archiveOptionsId != null) {
            archiveOptionsId = null
        }
        if (page != IpodHomePage.CoverFlow) {
            val reset = resetCoverFlowOnPageLeave(
                CoverFlowSelectionState(
                    activeIndex = coverIndex,
                    selectedPlaylistId = coverSelectedPlaylistId,
                    playing = coverPlaying,
                    backsideIndex = coverBacksideIndex,
                ),
                page,
            )
            if (reset.selectedPlaylistId != coverSelectedPlaylistId ||
                reset.playing != coverPlaying ||
                reset.backsideIndex != coverBacksideIndex
            ) {
                setCoverState(reset)
            }
        }
    }

    BackHandler(enabled = LocalIpodDestinationActive.current && (overlayOpen || page != IpodHomePage.Main)) {
        if (overlayOpen) onDismissOverlay() else if (page == IpodHomePage.CoverFlow) {
            val transition = reduceCoverFlowEvent(
                coverState,
                CoverFlowEvent.Menu,
                coverIds,
                coverBacksideRowCount,
                coverFlowBacksideHasPlayableTracks(effectiveCoverBackside),
            )
            setCoverState(transition.state)
            if (transition.state.selectedPlaylistId != coverState.selectedPlaylistId) {
                onSelectCoverFlowBackside(transition.state.selectedPlaylistId)
            }
            if (transition.effect == CoverFlowEffect.CloseCoverFlow) setPage(IpodHomePage.Music)
        } else {
            setPage(
                when (page) {
                    IpodHomePage.Playlists, IpodHomePage.Archives -> IpodHomePage.Music
                    else -> IpodHomePage.Main
                },
            )
        }
    }

    Box(modifier.fillMaxSize()) {
        IpodCoverFlowLayer(visible = page == IpodHomePage.CoverFlow) {
            IpodCoverFlowPage(
                covers = covers,
                coverState = coverState,
                backside = effectiveCoverBackside,
                playback = playback,
                queueState = queueState,
                onCoverState = ::setCoverState,
                onSelectBackside = onSelectCoverFlowBackside,
                onPlayBackside = onPlayCoverFlowBackside,
                onSeek = onCoverFlowSeek,
                onVolume = onCoverFlowVolume,
                playing = playing,
                overlayOpen = overlayOpen,
                onDismissOverlay = onDismissOverlay,
                onOpenPlaylist = onOpenPlaylist,
                onOpenLyrics = onOpenLyrics,
                onClose = { setPage(IpodHomePage.Music) },
                wheelEnabled = ipodCoverFlowInputEnabled(page),
                onCoverSizePx = { px ->
                    if (px != measuredCoverPx) measuredCoverPx = px
                },
            )
        }
        IpodSplitScreenLayer(
            menuHidden = ipodHomeLayerKind(page) != IpodHomeLayerKind.Split,
            previewHidden = page == IpodHomePage.CoverFlow,
            left = {
                AnimatedContent(
                    targetState = splitPage,
                    transitionSpec = {
                        val forward = ipodHomeDepth(targetState) >= ipodHomeDepth(initialState)
                        val dir = if (forward) 1 else -1
                        (
                            slideInHorizontally(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase)) { full -> dir * full } +
                                fadeIn(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase))
                            ) togetherWith (
                            slideOutHorizontally(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase)) { full -> -dir * full } +
                                fadeOut(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase))
                            )
                    },
                    label = "ipodHomeSplitMenu",
                ) { targetPage ->
                    val wheelOn = ipodSplitMenuInputEnabled(
                        page = page,
                        transitionVisible = transition.targetState == EnterExitState.Visible,
                    )
                    when (targetPage) {
                        IpodHomePage.Main -> IpodSplitMenu(
                            title = IpodMenuTree.MAIN_TITLE,
                            items = mainItems,
                            playing = playing,
                            overlayOpen = overlayOpen,
                            onDismissOverlay = onDismissOverlay,
                            selectedId = mainSelectedId,
                            onSelectedId = { mainSelectedId = it },
                            onActivate = { id ->
                                when (val action = IpodMenuTree.activateMain(id, nowPlayingEnabled)) {
                                    is IpodMenuAction.OpenHomePage -> setPage(action.page)
                                    IpodMenuAction.OpenSettings -> onOpenSettings()
                                    IpodMenuAction.Shuffle -> onShuffle()
                                    IpodMenuAction.OpenPlayer -> onOpenPlayer()
                                    else -> Unit
                                }
                            },
                            onLocalBack = { false },
                            wheelEnabled = wheelOn,
                        )
                        IpodHomePage.Music -> IpodSplitMenu(
                            title = IpodMenuTree.MUSIC_TITLE,
                            items = musicItems,
                            playing = playing,
                            overlayOpen = overlayOpen,
                            onDismissOverlay = onDismissOverlay,
                            selectedId = musicSelectedId,
                            onSelectedId = { musicSelectedId = it },
                            onActivate = { id ->
                                when (val action = IpodMenuTree.activateMusic(id)) {
                                    is IpodMenuAction.OpenHomePage -> setPage(action.page)
                                    IpodMenuAction.OpenHistory -> onOpenHistory()
                                    IpodMenuAction.OpenDownloads -> onOpenDownloads()
                                    IpodMenuAction.OpenSearch -> onOpenSearch()
                                    else -> Unit
                                }
                            },
                            onLocalBack = {
                                setPage(IpodHomePage.Main)
                                true
                            },
                            wheelEnabled = wheelOn,
                        )
                        else -> Unit
                    }
                }
            },
            preview = {
                val item = rememberDebouncedPreview(previewItem) { it != null }
                val currentTrack = queueState?.current?.track
                val nowPlayingCoverUrls = remember(currentTrack, base, largeCoverPx, localCovers) {
                    if (currentTrack == null) {
                        emptyList()
                    } else {
                        buildList {
                            localCovers?.coverUri(currentTrack.id)?.takeIf { it.isNotBlank() }?.let(::add)
                            addAll(coverUrls(currentTrack, base, largeCoverPx))
                        }.distinct()
                    }
                }
                val previewKey = ipodHomePreviewKey(
                    page = page,
                    selectedItem = item,
                    hasMusicCovers = previewChains.isNotEmpty(),
                    currentTrackId = currentTrack?.id,
                    currentTrackName = currentTrack?.name,
                    currentTrackArtist = currentTrack?.artistsText,
                    hasNowPlayingCover = nowPlayingCoverUrls.isNotEmpty(),
                )
                AnimatedContent(
                    targetState = previewKey,
                    transitionSpec = {
                        fadeIn(tween(260, easing = IpodCssEase)) togetherWith
                            fadeOut(tween(220, easing = IpodCssEase))
                    },
                    label = "ipodHomePreview",
                ) { targetKey ->
                    when (targetKey) {
                        is IpodHomePreviewKey.NowPlayingArtwork -> {
                            val snapshot = remember(targetKey.trackId) {
                                IpodLiveValue(currentTrack to nowPlayingCoverUrls)
                            }
                            if (currentTrack != null && currentTrack.id == targetKey.trackId) {
                                val urls = nowPlayingCoverUrls.ifEmpty { snapshot.value.second }
                                snapshot.value = currentTrack to urls
                            }
                            val (renderedTrack, renderedCoverUrls) = snapshot.value
                            if (renderedTrack != null && renderedCoverUrls.isNotEmpty()) {
                                IpodNowPlayingSplitPreview(
                                    track = renderedTrack,
                                    coverUrls = renderedCoverUrls,
                                    playing = playing,
                                )
                            } else {
                                IpodSettingsPreview(
                                    icon = PixelIcons.Play,
                                    label = renderedTrack?.name?.ifBlank { IpodMenuTree.NOW_PLAYING_TITLE }
                                        ?: IpodMenuTree.NOW_PLAYING_TITLE,
                                    value = renderedTrack?.artistsText?.takeIf { it.isNotBlank() },
                                    debounced = false,
                                )
                            }
                        }
                        is IpodHomePreviewKey.IconCard -> {
                            IpodSettingsPreview(
                                icon = ipodHomePreviewIcon(targetKey.id),
                                label = targetKey.label,
                                value = targetKey.value,
                                debounced = false,
                            )
                        }
                        IpodHomePreviewKey.MusicEmpty -> {
                            IpodSettingsPreview(
                                icon = PixelIcons.Music,
                                label = IpodMenuTree.MUSIC_TITLE,
                                value = null,
                                debounced = false,
                            )
                        }
                        IpodHomePreviewKey.MusicArtwork -> {
                            IpodKenBurnsPreview(
                                coverUrl = previewChains.firstOrNull()?.firstOrNull(),
                                visible = ipodHomeLayerKind(page) == IpodHomeLayerKind.Split,
                                coverUrls = previewChains.mapNotNull { it.firstOrNull() },
                                coverChains = previewChains,
                            )
                        }
                    }
                }
            },
        )
        IpodFullScreenLayer(page = fullPage) { renderedPage ->
            val fullWheelOn = ipodFullScreenInputEnabled(fullPage, renderedPage)
            when (renderedPage) {
                IpodHomePage.Playlists -> IpodPlaylistCollection(
                    playlists = playlists,
                    tombstonedIds = tombstonedIds,
                    downloadedCounts = downloadedCounts,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    onDismissOverlay = onDismissOverlay,
                    onCreatePlaylist = onCreatePlaylist,
                    onOpenPlaylist = onOpenPlaylist,
                    onLocalBack = {
                        setPage(IpodHomePage.Music)
                        true
                    },
                    wheelEnabled = fullWheelOn,
                    selectedId = playlistSelectedId,
                    onSelectedId = { playlistSelectedId = it },
                    listState = playlistListState,
                )
                IpodHomePage.Archives -> IpodArchivesPage(
                    archives = archives,
                    archivesBusy = archivesBusy,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    onDismissOverlay = onDismissOverlay,
                    onImport = onImport,
                    onOpenPlaylist = onOpenPlaylist,
                    onRetryArchives = onRetryArchives,
                    onRefreshArchive = onRefreshArchive,
                    onDownloadArchive = onDownloadArchive,
                    onRequestDeleteArchive = onRequestDeleteArchive,
                    onLocalBack = {
                        setPage(IpodHomePage.Music)
                        true
                    },
                    wheelEnabled = fullWheelOn,
                    optionsId = archiveOptionsId,
                    onOptionsId = { archiveOptionsId = it },
                    selectedId = archiveSelectedId,
                    onSelectedId = { archiveSelectedId = it },
                    listState = archiveListState,
                )
                else -> Unit
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun IpodCoverFlowPage(
    covers: List<CoverFlowItem>,
    coverState: CoverFlowSelectionState,
    backside: CoverFlowBacksideResult?,
    playback: PlaybackUiState?,
    queueState: QueueState?,
    onCoverState: (CoverFlowSelectionState) -> Unit,
    onSelectBackside: (String?) -> Unit,
    onPlayBackside: (Int, (Boolean) -> Unit) -> Unit,
    onSeek: (Long, Long?) -> Unit,
    onVolume: (Float) -> Unit,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenLyrics: () -> Unit = {},
    onClose: () -> Unit,
    wheelEnabled: Boolean,
    onCoverSizePx: (Int) -> Unit = {},
) {
    val playlistIds = covers.map { it.playlistId }
    val liveCoverState = remember { IpodLiveValue(coverState) }
    SideEffect { liveCoverState.value = coverState }
    val rowCount = coverFlowBacksideRowCount(backside)
    val playable = coverFlowBacksideHasPlayableTracks(backside)
    val currentQueueItem = if (coverState.mode == CoverFlowMode.Playing) queueState?.current else null
    val ownedPositionMs = if (playback != null && currentQueueItem != null &&
        playback.progressOwnerQueueId == currentQueueItem.queueId
    ) {
        playback.positionMs
    } else {
        0L
    }
    val controls = if (coverState.mode == CoverFlowMode.Playing && playback != null && currentQueueItem != null) {
        rememberIpodNowPlayingControlState(
            queueId = currentQueueItem.queueId,
            playback = playback,
            ownedPositionMs = ownedPositionMs,
        ) { positionMs, queueId -> onSeek(positionMs, queueId) }
    } else {
        null
    }

    fun applyTransition(transition: CoverFlowTransition) {
        val oldSelection = liveCoverState.value.selectedPlaylistId
        liveCoverState.value = transition.state
        onCoverState(transition.state)
        if (transition.state.selectedPlaylistId != oldSelection) {
            onSelectBackside(transition.state.selectedPlaylistId)
        }
        when (val effect = transition.effect) {
            CoverFlowEffect.CloseCoverFlow -> onClose()
            is CoverFlowEffect.SelectBackside -> Unit // selection callback above starts the only fetch
            is CoverFlowEffect.StartPlayback -> onPlayBackside(effect.trackIndex) { accepted ->
                val latest = liveCoverState.value
                if (accepted &&
                    latest.mode == CoverFlowMode.Backside &&
                    latest.selectedPlaylistId == transition.state.selectedPlaylistId
                ) {
                    val acceptedTransition = reduceCoverFlowEvent(
                        latest,
                        CoverFlowEvent.PlaybackAccepted,
                        playlistIds,
                        coverFlowBacksideRowCount(backside),
                        coverFlowBacksideHasPlayableTracks(backside),
                    )
                    liveCoverState.value = acceptedTransition.state
                    onCoverState(acceptedTransition.state)
                }
            }
            CoverFlowEffect.OpenPlaylistFallback -> transition.state.selectedPlaylistId?.let {
                onOpenPlaylist(libraryPlaylistRouteId(it))
            }
            CoverFlowEffect.EmbeddedControlCenter -> controls?.toggleScrub(ownedPositionMs) { positionMs, queueId ->
                onSeek(positionMs, queueId)
            }
            CoverFlowEffect.None -> Unit
        }
    }

    // Upstream embedded NowPlaying onHide: when playback reaches natural
    // queue-end completion, Playing unwinds to Backside. The trigger is the
    // rising edge into a natural ENDED only — repeat modes never reach ENDED,
    // continuous mid-queue transitions stay READY/BUFFERING on both players,
    // and iOS failure-derived ENDED is an error surface, not completion.
    var wasNaturallyEnded by remember { mutableStateOf(false) }
    val naturallyEnded = playback?.let {
        coverFlowPlaybackCompleted(it.playbackState, it.endedIsFailure)
    } == true
    LaunchedEffect(naturallyEnded) {
        val currentState = liveCoverState.value
        if (naturallyEnded && !wasNaturallyEnded && currentState.mode == CoverFlowMode.Playing) {
            applyTransition(
                reduceCoverFlowEvent(
                    currentState,
                    CoverFlowEvent.PlaybackCompleted,
                    playlistIds,
                    rowCount,
                    playable,
                ),
            )
        }
        wasNaturallyEnded = naturallyEnded
    }

    BackHandler(
        enabled = LocalIpodDestinationActive.current &&
            wheelEnabled &&
            !overlayOpen &&
            coverState.mode == CoverFlowMode.Playing &&
            controls?.scrubbing == true,
    ) {
        val activeControls = controls ?: return@BackHandler
        if (!activeControls.dragging) {
            activeControls.closeScrubAndFlush { positionMs, queueId ->
                onSeek(positionMs, queueId)
            }
        }
    }

    IpodRawMenuTarget(
        enabled = wheelEnabled,
        onStep = { rotation ->
            wheelStepIfUnlocked(overlayOpen, rotation.direction) {
                val currentState = liveCoverState.value
                when (currentState.mode) {
                    CoverFlowMode.Playing -> {
                        // Same owner function as Player; Cover Flow has no actions
                        // child. Drag pins scrubbing=true so owner is Scrub and
                        // rotateScrub no-ops until the finger releases.
                        when (
                            ipodNowPlayingRotationOwner(
                                overlayOpen = overlayOpen,
                                actionsOpen = false,
                                scrubbing = controls?.scrubbing == true,
                            )
                        ) {
                            IpodNowPlayingRotationOwner.Overlay,
                            IpodNowPlayingRotationOwner.Actions -> Unit
                            IpodNowPlayingRotationOwner.Scrub ->
                                controls?.rotateScrub(playback?.durationMs ?: 0L, rotation.direction)
                            IpodNowPlayingRotationOwner.Volume -> {
                                val playingControls = controls
                                val playingPlayback = playback
                                if (playingControls != null && playingPlayback != null) {
                                    playingControls.rotateVolume(
                                        playingPlayback.volume,
                                        rotation.direction,
                                        onVolume,
                                    )
                                }
                            }
                        }
                    }
                    else -> applyTransition(
                        reduceCoverFlowEvent(
                            currentState,
                            CoverFlowEvent.Wheel(
                                direction = rotation.direction,
                                rowDelta = wheelSelectionDelta(rotation),
                            ),
                            playlistIds,
                            rowCount,
                            playable,
                        ),
                    )
                }
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                applyTransition(
                    reduceCoverFlowEvent(liveCoverState.value, CoverFlowEvent.Center, playlistIds, rowCount, playable),
                )
            }
        },
        onLocalBack = {
            wheelLocalBackOverlay(overlayOpen, onDismissOverlay) {
                val currentState = liveCoverState.value
                if (currentState.mode == CoverFlowMode.Playing && controls?.scrubbing == true) {
                    if (!controls.dragging) {
                        controls.closeScrubAndFlush { positionMs, queueId ->
                            onSeek(positionMs, queueId)
                        }
                    }
                    true
                } else {
                    applyTransition(
                        reduceCoverFlowEvent(currentState, CoverFlowEvent.Menu, playlistIds, rowCount, playable),
                    )
                    true
                }
            }
        },
    )
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(
            title = if (coverState.mode == CoverFlowMode.Playing) {
                IpodMenuTree.NOW_PLAYING_TITLE
            } else {
                IpodMenuTree.COVER_FLOW_TITLE
            },
            playing = playing,
        )
        IpodCoverFlow(
            items = covers,
            selectedIndex = coverState.activeIndex,
            mode = coverState.mode,
            backside = backside,
            backsideSelectedIndex = coverState.backsideIndex,
            playback = playback,
            currentQueueItem = currentQueueItem,
            nowPlayingControls = controls,
            onSelectIndex = { index ->
                val currentState = liveCoverState.value
                if (!overlayOpen && currentState.mode == CoverFlowMode.Browse && covers.isNotEmpty()) {
                    val updated = currentState.copy(activeIndex = index.coerceIn(0, covers.lastIndex))
                    liveCoverState.value = updated
                    onCoverState(updated)
                }
            },
            onSelectActive = {
                if (!overlayOpen) {
                    applyTransition(
                        reduceCoverFlowEvent(liveCoverState.value, CoverFlowEvent.Center, playlistIds, rowCount, playable),
                    )
                }
            },
            onActivateBacksideIndex = { index ->
                if (!overlayOpen) {
                    val selectedState = liveCoverState.value.copy(
                        backsideIndex = clampCoverFlowBacksideIndex(rowCount, index),
                    )
                    applyTransition(
                        reduceCoverFlowEvent(selectedState, CoverFlowEvent.Center, playlistIds, rowCount, playable),
                    )
                }
            },
            onSelectBacksideIndex = { index ->
                if (!overlayOpen) {
                    val updated = liveCoverState.value.copy(
                        backsideIndex = clampCoverFlowBacksideIndex(rowCount, index),
                    )
                    liveCoverState.value = updated
                    onCoverState(updated)
                }
            },
            onDismissBackside = {
                val currentState = liveCoverState.value
                if (!overlayOpen && currentState.mode == CoverFlowMode.Backside) {
                    applyTransition(
                        reduceCoverFlowEvent(
                            currentState,
                            CoverFlowEvent.Menu,
                            playlistIds,
                            rowCount,
                            playable,
                        ),
                    )
                }
            },
            playingTrackId = queueState?.current?.track?.id,
            isPlaying = playback?.playingIntent == true,
            onPlayingCoverClick = {
                if (!overlayOpen && controls?.dragging != true) {
                    controls?.closeScrubAndFlush { positionMs, queueId ->
                        onSeek(positionMs, queueId)
                    }
                    onOpenLyrics()
                }
            },
            modifier = Modifier.weight(1f),
            onCoverSizePx = onCoverSizePx,
        )
    }
}

@Composable
private fun IpodSplitMenu(
    title: String,
    items: List<IpodMenuItem>,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    onActivate: (IpodMenuId) -> Unit,
    onLocalBack: () -> Boolean,
    wheelEnabled: Boolean,
) {
    val ids = items.map { it.id.name }
    val enabled = items.map { it.enabled }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = items.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                val next = liveIndex.step(enabled, it)
                onSelectedId(ids.getOrNull(next))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val item = items.getOrNull(liveIndex.current)
                if (item != null && item.enabled) onActivate(item.id)
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = title, playing = playing)
        IpodMenuList(
            items = items,
            selectedIndex = selectedIndex,
            onSelect = { index ->
                if (overlayOpen) return@IpodMenuList
                onSelectedId(ids.getOrNull(index))
                val item = items.getOrNull(index)
                if (item != null && item.enabled) onActivate(item.id)
            },
        )
    }
}

internal sealed interface IpodHomePreviewKey {
    data object MusicArtwork : IpodHomePreviewKey
    data object MusicEmpty : IpodHomePreviewKey
    data class NowPlayingArtwork(val trackId: String) : IpodHomePreviewKey
    data class IconCard(
        val id: IpodMenuId,
        val label: String,
        val value: String?,
    ) : IpodHomePreviewKey
}

internal fun ipodHomePreviewKey(
    page: IpodHomePage,
    selectedItem: IpodMenuItem?,
    hasMusicCovers: Boolean,
    currentTrackId: String?,
    currentTrackName: String?,
    currentTrackArtist: String?,
    hasNowPlayingCover: Boolean,
): IpodHomePreviewKey {
    if (page == IpodHomePage.Main && selectedItem != null) {
        when (selectedItem.id) {
            IpodMenuId.NowPlaying -> {
                return if (currentTrackId != null && hasNowPlayingCover) {
                    IpodHomePreviewKey.NowPlayingArtwork(currentTrackId)
                } else {
                    IpodHomePreviewKey.IconCard(
                        id = IpodMenuId.NowPlaying,
                        label = currentTrackName?.ifBlank { selectedItem.label } ?: selectedItem.label,
                        value = currentTrackArtist?.takeIf { it.isNotBlank() },
                    )
                }
            }
            IpodMenuId.Settings, IpodMenuId.Shuffle -> {
                return IpodHomePreviewKey.IconCard(
                    id = selectedItem.id,
                    label = selectedItem.label,
                    value = null,
                )
            }
            else -> Unit
        }
    }
    return if (hasMusicCovers) {
        IpodHomePreviewKey.MusicArtwork
    } else {
        IpodHomePreviewKey.MusicEmpty
    }
}

private fun ipodHomePreviewIcon(id: IpodMenuId): ImageVector = when (id) {
    IpodMenuId.Settings -> PixelIcons.Sliders
    IpodMenuId.Shuffle -> PixelIcons.Shuffle
    IpodMenuId.NowPlaying -> PixelIcons.Play
    else -> PixelIcons.Music
}

@Composable
private fun IpodNowPlayingSplitPreview(
    track: Track,
    coverUrls: List<String>,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val dark = lcd.background.luminance() < 0.5f
    val gradientTop = if (dark) Color(0xFF1F2228) else Color(0xFFF6F7FA)
    val gradientBottom = if (dark) Color(0xFF101216) else Color(0xFFE3E7EE)
    val reflectionFloor = lerp(gradientTop, gradientBottom, 0.72f)
    val reducedMotion = LocalPixelEffects.current.reducedMotion
    val coverScale by animateFloatAsState(
        targetValue = if (playing || reducedMotion) 1f else 0.96f,
        animationSpec = tween(220, easing = IpodCssEase),
        label = "ipodNowPlayingPreviewScale",
    )
    val title = track.name.ifBlank { IpodMenuTree.NOW_PLAYING_TITLE }
    val artist = track.artistsText.takeIf { it.isNotBlank() }
    val statusLabel = if (playing) "正在播放" else "已暂停"
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(gradientTop, gradientBottom)))
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = if (artist != null) "$statusLabel：$title，$artist" else "$statusLabel：$title"
            },
    ) {
        val coverMaxEdge = minOf(
            (maxWidth - 8.dp).coerceAtLeast(0.dp),
            ((maxHeight - 44.dp).coerceAtLeast(0.dp)) / (1f + IPOD_REFLECTION_HEIGHT_FRACTION),
        ).coerceAtMost(124.dp)
        val painter = rememberIpodCoverPainter(
            urls = coverUrls,
            coverSize = coverMaxEdge.coerceAtLeast(1.dp),
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.Medium,
        )
        val (srcW, srcH) = rememberIpodCoverSourcePx(painter)
        val (coverW, coverH) = ipodFitCoverInMax(coverMaxEdge, srcW, srcH)
        Column(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IpodReflectedCover(
                painter = painter,
                coverSize = coverW,
                coverHeight = coverH,
                reflectionVisible = true,
                showPlaceholder = true,
                reflectionBackground = reflectionFloor,
                modifier = Modifier.graphicsLayer {
                    scaleX = coverScale
                    scaleY = coverScale
                    clip = false
                },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = title,
                color = lcd.text,
                style = IpodTypography.mediaTitle,
                fontFamily = IpodLcdFontFamily,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (artist != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = artist,
                    color = lcd.textSecondary,
                    style = IpodTypography.mediaSubtitle,
                    fontFamily = IpodLcdFontFamily,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun IpodPlaylistCollection(
    playlists: List<LibraryPlaylistBrief>,
    tombstonedIds: Set<String>,
    downloadedCounts: Map<String, Int>,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onLocalBack: () -> Boolean,
    wheelEnabled: Boolean,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val createKey = "__create_playlist__"
    val ids = listOf(createKey) + playlists.map { it.playlistId }
    val enabled = ids.map { true }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = ids.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                val next = liveIndex.step(enabled, it)
                onSelectedId(ids.getOrNull(next))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val id = ids.getOrNull(liveIndex.current) ?: return@wheelActivateIfUnlocked
                if (id == createKey) {
                    onCreatePlaylist()
                } else {
                    onOpenPlaylist(libraryPlaylistRouteId(id))
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    Column(modifier.fillMaxSize()) {
        IpodStatusBar(title = IpodMenuTree.PLAYLISTS_TITLE, playing = playing)
        val base = LocalServerUrlProvider.current
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            item(key = createKey) {
                IpodMenuRow(
                    label = "新建歌单",
                    selected = selectedIndex == 0,
                    onClick = {
                        if (overlayOpen) return@IpodMenuRow
                        onSelectedId(createKey)
                        onCreatePlaylist()
                    },
                )
            }
            if (playlists.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = PixelIcons.Heart,
                        title = "还没有歌单",
                        subtitle = "可新建歌单或等待同步",
                    )
                }
            } else {
                itemsIndexed(playlists, key = { _, p -> p.playlistId }) { index, p ->
                    val routeId = libraryPlaylistRouteId(p.playlistId)
                    val downloaded = downloadedCounts[routeId] ?: 0
                    IpodMediaRow(
                        title = p.name.ifBlank { "(未命名)" },
                        subtitle = ipodPlaylistSubtitle(
                            trackCount = p.trackCount,
                            downloadedCount = downloaded,
                            tombstoned = p.fromIndexOnly && p.playlistId in tombstonedIds,
                        ),
                        selected = index + 1 == selectedIndex,
                        coverUrl = coverThumbUrl(p.coverImgUrl, IPOD_COVER_THUMB_PX, base),
                        onClick = {
                            if (overlayOpen) return@IpodMediaRow
                            onSelectedId(p.playlistId)
                            onOpenPlaylist(routeId)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun IpodArchivesPage(
    archives: ScreenState<List<ServerPlaylist>>,
    archivesBusy: Boolean,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onImport: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onRetryArchives: () -> Unit,
    onRefreshArchive: (ServerPlaylist) -> Unit,
    onDownloadArchive: (ServerPlaylist) -> Unit,
    onRequestDeleteArchive: (ServerPlaylist) -> Unit,
    onLocalBack: () -> Boolean,
    wheelEnabled: Boolean,
    optionsId: String?,
    onOptionsId: (String?) -> Unit,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val ready = archives as? ScreenState.Ready
    val rows = ready?.data.orEmpty()
    val optionsPlaylist = optionsId?.let { id -> rows.firstOrNull { it.id.toString() == id } }
    LaunchedEffect(optionsId, ready, rows) {
        if (ready != null && optionsId != null && optionsPlaylist == null) onOptionsId(null)
    }
    val ids = listOf("import") + rows.map { it.id.toString() }
    val enabled = List(ids.size) { index ->
        if (index == 0) !archivesBusy else true
    }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    if (optionsPlaylist != null) {
        BackHandler(enabled = LocalIpodDestinationActive.current && wheelEnabled && !overlayOpen) { onOptionsId(null) }
        ArchiveOptionsPage(
            playlist = optionsPlaylist,
            archivesBusy = archivesBusy,
            playing = playing,
            overlayOpen = overlayOpen,
            onDismissOverlay = onDismissOverlay,
            wheelEnabled = wheelEnabled,
            onOpen = {
                onOpenPlaylist(PlaylistIdCodec.encodeSrv(optionsPlaylist.id))
                onOptionsId(null)
            },
            onRefresh = {
                onRefreshArchive(optionsPlaylist)
                onOptionsId(null)
            },
            onDownload = {
                onDownloadArchive(optionsPlaylist)
                onOptionsId(null)
            },
            onDelete = {
                onRequestDeleteArchive(optionsPlaylist)
                onOptionsId(null)
            },
            onBack = { onOptionsId(null); true },
        )
        return
    }
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    fun activate(index: Int) {
        if (index == 0) {
            if (!archivesBusy) onImport()
        } else {
            rows.getOrNull(index - 1)?.let { onOpenPlaylist(PlaylistIdCodec.encodeSrv(it.id)) }
        }
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = ids.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(ids.getOrNull(liveIndex.step(enabled, it)) ?: selectedId)
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) { activate(liveIndex.current) }
        },
        onLongActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val active = liveIndex.current
                if (active > 0) {
                    rows.getOrNull(active - 1)?.let { onOptionsId(it.id.toString()) }
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    val base = LocalServerUrlProvider.current
    val lcd = LocalIpodColors.current
    Column(modifier.fillMaxSize()) {
        IpodStatusBar(title = IpodMenuTree.ARCHIVES_TITLE, playing = playing)
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            item(key = "import") {
                Column(Modifier.fillMaxWidth()) {
                    IpodMenuRow(
                        label = "导入",
                        selected = selectedIndex == 0,
                        enabled = !archivesBusy,
                        onClick = {
                            if (overlayOpen) return@IpodMenuRow
                            onSelectedId("import")
                            if (!archivesBusy) onImport()
                        },
                    )
                    HorizontalDivider(thickness = 1.dp, color = lcd.divider)
                }
            }
            when (val state = archives) {
                ScreenState.Loading -> item(key = "loading") {
                    LoadingBox(Modifier.fillMaxWidth().fillParentMaxHeight(0.85f))
                }
                is ScreenState.Error -> item(key = "error") {
                    ErrorState(
                        message = state.message,
                        onRetry = if (state.retryable) onRetryArchives else null,
                        modifier = Modifier.fillMaxWidth().fillParentMaxHeight(0.85f),
                    )
                }
                is ScreenState.Ready -> {
                    if (rows.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = PixelIcons.Archive,
                                title = "还没有云端下载歌单",
                                subtitle = "导入网易云歌单，或下载时自动建立云端镜像",
                                modifier = Modifier.fillMaxWidth().fillParentMaxHeight(0.85f),
                            )
                        }
                    } else {
                        itemsIndexed(rows, key = { _, p -> p.id }) { index, p ->
                            val rowIndex = index + 1
                            IpodMediaRow(
                                title = p.name.ifBlank { "(未命名)" },
                                subtitle = playlistCountLabel(p.trackCount),
                                selected = selectedIndex == rowIndex,
                                coverUrl = coverThumbUrl(p.coverImgUrl, IPOD_COVER_THUMB_PX, base),
                                onClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    onSelectedId(p.id.toString())
                                    onOpenPlaylist(PlaylistIdCodec.encodeSrv(p.id))
                                },
                                onLongClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    onSelectedId(p.id.toString())
                                    onOptionsId(p.id.toString())
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveOptionsPage(
    playlist: ServerPlaylist,
    archivesBusy: Boolean,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onOpen: () -> Unit,
    onRefresh: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Boolean,
    wheelEnabled: Boolean,
) {
    val canRefresh = playlist.refreshableByUpstream()
    val canDownload = playlist.trackCount > 0
    val canDelete = playlist.provenance() != ServerProvenance.Uploads
    val labels = buildList {
        add(IpodMenuTree.OPEN_TITLE)
        if (canRefresh) add(IpodMenuTree.REFRESH_TITLE)
        if (canDownload) add(IpodMenuTree.DOWNLOAD_TITLE)
        if (canDelete) add(IpodMenuTree.DELETE_TITLE)
    }
    val enabled = labels.map { label ->
        if (label == IpodMenuTree.OPEN_TITLE) true else !archivesBusy
    }
    var selectedId by rememberSaveable { mutableStateOf<String?>(labels.firstOrNull()) }
    IpodOptionsList(
        title = IpodMenuTree.OPTIONS_TITLE,
        labels = labels,
        playing = playing,
        selectedId = selectedId,
        onSelectedId = { selectedId = it },
        enabled = enabled,
        overlayOpen = overlayOpen,
        onDismissOverlay = onDismissOverlay,
        onActivate = { index ->
            when (labels.getOrNull(index)) {
                IpodMenuTree.OPEN_TITLE -> onOpen()
                IpodMenuTree.REFRESH_TITLE -> onRefresh()
                IpodMenuTree.DOWNLOAD_TITLE -> onDownload()
                IpodMenuTree.DELETE_TITLE -> onDelete()
            }
        },
        onLocalBack = onBack,
        wheelEnabled = wheelEnabled,
    )
}
