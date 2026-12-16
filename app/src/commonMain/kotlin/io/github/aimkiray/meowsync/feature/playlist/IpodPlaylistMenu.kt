package io.github.aimkiray.meowsync.feature.playlist

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.ErrorState
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.trackCoverUrls
import io.github.aimkiray.meowsync.ui.ipod.IPOD_COVER_THUMB_PX
import io.github.aimkiray.meowsync.ui.ipod.IpodMediaRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodOptionsList
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodTrackDownloadOptions
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.ipodTrackIsDownloaded
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun IpodPlaylistLcd(
    state: ScreenState<PlaylistDetail>,
    currentTrackId: String?,
    isPlaying: Boolean,
    snackbarHostState: SnackbarHostState,
    onRetry: () -> Unit,
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
    onPlayAt: (Int) -> Unit,
    downloadedCount: Int = 0,
    onDeleteDownloaded: (() -> Unit)? = null,
    downloadStates: Map<String, DownloadState> = emptyMap(),
    overlayOpen: Boolean = false,
    onDismissOverlay: () -> Unit = {},
    onDownloadTrack: (Track) -> Unit = {},
    onDeleteTrackDownload: (Track) -> Unit = {},
    onEditPlaylist: (() -> Unit)? = null,
    onRemovePlaylist: (() -> Unit)? = null,
    onRemoveTrackFromPlaylist: ((Track) -> Unit)? = null,
) {
    val playing = LocalIpodPlaying.current
    var showOptions by rememberSaveable { mutableStateOf(false) }
    var songsSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var optionsSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var trackOptionsKey by rememberSaveable { mutableStateOf<String?>(null) }
    val ready = state as? ScreenState.Ready
    val tracks = ready?.data?.tracks.orEmpty()
    val optionsTrack = trackOptionsKey?.let { key ->
        val i = key.substringBefore(':').toIntOrNull() ?: return@let null
        tracks.getOrNull(i)?.takeIf { key == "$i:${it.id}" }
    }
    LaunchedEffect(trackOptionsKey, ready, tracks) {
        if (ready != null && trackOptionsKey != null && optionsTrack == null) trackOptionsKey = null
    }
    BackHandler(enabled = LocalIpodDestinationActive.current && (overlayOpen || showOptions || optionsTrack != null)) {
        when {
            overlayOpen -> onDismissOverlay()
            optionsTrack != null -> trackOptionsKey = null
            else -> showOptions = false
        }
    }
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
    ) { padding ->
        padding
        when {
            optionsTrack != null -> IpodTrackDownloadOptions(
                downloaded = ipodTrackIsDownloaded(downloadStates[optionsTrack.id]),
                playing = playing,
                overlayOpen = overlayOpen,
                onDismissOverlay = onDismissOverlay,
                onDownload = { onDownloadTrack(optionsTrack); trackOptionsKey = null },
                onDelete = { onDeleteTrackDownload(optionsTrack); trackOptionsKey = null },
                onBack = { trackOptionsKey = null; true },
                onRemoveFromPlaylist = onRemoveTrackFromPlaylist?.let { fn ->
                    { fn(optionsTrack); trackOptionsKey = null }
                },
            )
            showOptions -> OptionsPage(
                playing = playing,
                selectedId = optionsSelectedId,
                onSelectedId = { optionsSelectedId = it },
                downloadedCount = downloadedCount,
                overlayOpen = overlayOpen,
                onDismissOverlay = onDismissOverlay,
                onPlayAll = { onPlayAll(); showOptions = false },
                onPlayShuffled = { onPlayShuffled(); showOptions = false },
                onDownloadAll = { onDownloadAll(); showOptions = false },
                onDeleteDownloaded = onDeleteDownloaded?.let { del ->
                    { del(); showOptions = false }
                },
                onEditPlaylist = onEditPlaylist?.let { edit ->
                    { edit(); showOptions = false }
                },
                onRemovePlaylist = onRemovePlaylist?.let { remove ->
                    { remove(); showOptions = false }
                },
                onBack = { showOptions = false },
            )
            else -> when (state) {
                ScreenState.Loading -> {
                    IpodMenuTarget(
                        itemCount = 0,
                        onStep = {},
                        onActivate = {},
                        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay) },
                    )
                    Column(Modifier.fillMaxSize()) {
                        IpodStatusBar(title = "歌单", playing = playing)
                        LoadingBox(Modifier.fillMaxSize())
                    }
                }
                is ScreenState.Error -> {
                    IpodMenuTarget(
                        itemCount = 0,
                        onStep = {},
                        onActivate = {
                            wheelActivateIfUnlocked(overlayOpen) {
                                if (state.retryable) onRetry()
                            }
                        },
                        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay) },
                    )
                    Column(Modifier.fillMaxSize()) {
                        IpodStatusBar(title = "歌单", playing = playing)
                        ErrorState(
                            message = state.message,
                            onRetry = if (state.retryable) onRetry else null,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                is ScreenState.Ready -> PlaylistSongsPage(
                    detail = state.data,
                    currentTrackId = currentTrackId,
                    isPlaying = isPlaying,
                    playingGlyph = playing,
                    selectedId = songsSelectedId,
                    onSelectedId = { songsSelectedId = it },
                    overlayOpen = overlayOpen,
                    onDismissOverlay = onDismissOverlay,
                    onPlayAll = onPlayAll,
                    onOpenOptions = { showOptions = true },
                    onPlayAt = onPlayAt,
                    onOpenTrackOptions = { trackOptionsKey = it },
                )
            }
        }
    }
}

@Composable
private fun OptionsPage(
    playing: Boolean,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    downloadedCount: Int,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
    onDeleteDownloaded: (() -> Unit)?,
    onEditPlaylist: (() -> Unit)?,
    onRemovePlaylist: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val editLabel = "编辑歌单"
    val removeLabel = "从曲库移除"
    val labels = buildList {
        add(IpodMenuTree.PLAY_TITLE)
        add(IpodMenuTree.SHUFFLE_PLAY_TITLE)
        add(IpodMenuTree.DOWNLOAD_TITLE)
        if (onEditPlaylist != null) add(editLabel)
        if (onRemovePlaylist != null) add(removeLabel)
        if (downloadedCount > 0 && onDeleteDownloaded != null) {
            add(IpodMenuTree.DELETE_DOWNLOAD_TITLE)
        }
    }
    IpodOptionsList(
        title = IpodMenuTree.OPTIONS_TITLE,
        labels = labels,
        playing = playing,
        selectedId = selectedId,
        onSelectedId = onSelectedId,
        overlayOpen = overlayOpen,
        onDismissOverlay = onDismissOverlay,
        onActivate = { index ->
            when (labels.getOrNull(index)) {
                IpodMenuTree.PLAY_TITLE -> onPlayAll()
                IpodMenuTree.SHUFFLE_PLAY_TITLE -> onPlayShuffled()
                IpodMenuTree.DOWNLOAD_TITLE -> onDownloadAll()
                editLabel -> onEditPlaylist?.invoke()
                removeLabel -> onRemovePlaylist?.invoke()
                IpodMenuTree.DELETE_DOWNLOAD_TITLE -> onDeleteDownloaded?.invoke()
            }
        },
        onLocalBack = { onBack(); true },
    )
}

@Composable
private fun PlaylistSongsPage(
    detail: PlaylistDetail,
    currentTrackId: String?,
    isPlaying: Boolean,
    playingGlyph: Boolean,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onPlayAll: () -> Unit,
    onOpenOptions: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onOpenTrackOptions: (String) -> Unit,
) {
    val commands = listOf(IpodMenuTree.PLAY_TITLE, IpodMenuTree.OPTIONS_TITLE)
    val tracks = detail.tracks
    val ids = commands + tracks.mapIndexed { i, t -> "$i:${t.id}" }
    val playEnabled = tracks.isNotEmpty()
    val enabled = List(ids.size) { index -> index != 0 || playEnabled }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    IpodMenuTarget(
        itemCount = ids.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(ids.getOrNull(liveIndex.step(enabled, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val active = liveIndex.current
                when (active) {
                    0 -> if (playEnabled) onPlayAll()
                    1 -> onOpenOptions()
                    else -> {
                        val trackIndex = active - commands.size
                        if (trackIndex in tracks.indices) onPlayAt(trackIndex)
                    }
                }
            }
        },
        onLongActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val active = liveIndex.current
                val trackIndex = active - commands.size
                if (trackIndex in tracks.indices) {
                    onOpenTrackOptions(ids[active])
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay) },
    )
    val lcd = LocalIpodColors.current
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = detail.title.ifBlank { "歌单" }, playing = playingGlyph)
        if (tracks.isEmpty()) {
            Column(Modifier.fillMaxSize()) {
                IpodMenuRow(
                    label = IpodMenuTree.PLAY_TITLE,
                    selected = selectedIndex == 0,
                    enabled = playEnabled,
                    navigable = false,
                    onClick = {
                        if (overlayOpen || !playEnabled) return@IpodMenuRow
                        onSelectedId(commands[0])
                        onPlayAll()
                    },
                )
                IpodMenuRow(
                    label = IpodMenuTree.OPTIONS_TITLE,
                    selected = selectedIndex == 1,
                    navigable = true,
                    onClick = {
                        if (overlayOpen) return@IpodMenuRow
                        onSelectedId(commands[1])
                        onOpenOptions()
                    },
                )
                HorizontalDivider(thickness = 1.dp, color = lcd.divider)
                EmptyState(
                    icon = PixelIcons.ListBox,
                    title = "歌单为空",
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(commands, key = { _, label -> "cmd_$label" }) { index, label ->
                    Column(Modifier.fillMaxWidth()) {
                        IpodMenuRow(
                            label = label,
                            selected = index == selectedIndex,
                            navigable = index == 1,
                            onClick = {
                                if (overlayOpen) return@IpodMenuRow
                                onSelectedId(commands[index])
                                if (index == 0) onPlayAll() else onOpenOptions()
                            },
                        )
                        if (index == commands.lastIndex) {
                            HorizontalDivider(thickness = 1.dp, color = lcd.divider)
                        }
                    }
                }
                itemsIndexed(tracks, key = { i, t -> "$i:${t.id}" }) { i, track ->
                    val rowIndex = i + commands.size
                    IpodMediaRow(
                        title = track.name.ifBlank { "(未命名)" },
                        subtitle = track.artistsText,
                        selected = rowIndex == selectedIndex,
                        coverUrls = trackCoverUrls(track, IPOD_COVER_THUMB_PX),
                        playing = track.id == currentTrackId && isPlaying,
                        onClick = {
                            if (overlayOpen) return@IpodMediaRow
                            onSelectedId(ids[rowIndex])
                            onPlayAt(i)
                        },
                        onLongClick = {
                            if (overlayOpen) return@IpodMediaRow
                            onSelectedId(ids[rowIndex])
                            onOpenTrackOptions(ids[rowIndex])
                        },
                    )
                }
            }
        }
    }
}
