package io.github.aimkiray.meowsync.feature.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.trackCoverUrls
import io.github.aimkiray.meowsync.ui.ipod.IPOD_COVER_THUMB_PX
import io.github.aimkiray.meowsync.ui.ipod.IpodMediaRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodSectionHeader
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodTrackDownloadOptions
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.firstEnabledIndex
import io.github.aimkiray.meowsync.ui.ipod.ipodTrackIsDownloaded
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.playlistCountLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost

private sealed class HistoryRow {
    data class Playlist(val entry: HistoryDocCodec.PlaylistEntry) : HistoryRow()
    data class Song(val index: Int, val track: Track) : HistoryRow()
}

/**
 * Maps a logical row index across `[playlists..., tracks...]` to its LazyColumn item
 * index accounting for the non-selectable `IpodSectionHeader` items ("最近歌单" / "最近曲目").
 */
internal fun historyLogicalToLazyIndex(
    logicalIndex: Int,
    playlistCount: Int,
    trackCount: Int,
): Int {
    if (logicalIndex < 0) return -1
    return if (playlistCount > 0) {
        when {
            logicalIndex < playlistCount -> logicalIndex + 1
            trackCount > 0 && logicalIndex < playlistCount + trackCount -> logicalIndex + 2
            else -> -1
        }
    } else {
        if (trackCount > 0 && logicalIndex < trackCount) logicalIndex + 1 else -1
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
internal fun IpodHistoryLcd(
    tracks: List<Track>,
    playlists: List<HistoryDocCodec.PlaylistEntry>,
    currentTrackId: String?,
    isPlaying: Boolean,
    snackbarHostState: SnackbarHostState,
    onOpenPlaylist: (String) -> Unit,
    onPlayAt: (Int) -> Unit,
    downloadStates: Map<String, DownloadState> = emptyMap(),
    overlayOpen: Boolean = false,
    onDismissOverlay: () -> Unit = {},
    onDownloadTrack: (Track) -> Unit = {},
    onDeleteDownload: (Track) -> Unit = {},
) {
    val playing = LocalIpodPlaying.current
    val rows = buildList {
        playlists.forEach { add(HistoryRow.Playlist(it)) }
        tracks.forEachIndexed { i, t -> add(HistoryRow.Song(i, t)) }
    }
    val ids = rows.mapIndexed { idx, row ->
        when (row) {
            is HistoryRow.Playlist -> "pl:$idx:${row.entry.id}"
            is HistoryRow.Song -> "tr:${row.index}:${row.track.id}"
        }
    }
    val enabled = List(ids.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.getOrNull(firstEnabledIndex(enabled))) }
    var trackOptionsKey by rememberSaveable { mutableStateOf<String?>(null) }
    val optionsTrack = trackOptionsKey?.let { key ->
        val i = key.removePrefix("tr:").substringBefore(':').toIntOrNull()
        tracks.getOrNull(i ?: -1)?.takeIf { key == "tr:$i:${it.id}" }
    }
    LaunchedEffect(trackOptionsKey, tracks) {
        if (trackOptionsKey != null && optionsTrack == null) trackOptionsKey = null
    }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val listState = rememberLazyListState()
    val base = LocalServerUrlProvider.current
    LaunchedEffect(selectedIndex, playlists.size, tracks.size) {
        val lazyIdx = historyLogicalToLazyIndex(selectedIndex, playlists.size, tracks.size)
        if (lazyIdx >= 0) listState.jumpToSelectedIfHidden(lazyIdx)
    }
    fun activate(index: Int) {
        when (val row = rows.getOrNull(index)) {
            is HistoryRow.Playlist -> onOpenPlaylist(row.entry.id)
            is HistoryRow.Song -> onPlayAt(row.index)
            null -> Unit
        }
    }
    BackHandler(enabled = LocalIpodDestinationActive.current && (overlayOpen || optionsTrack != null)) {
        if (overlayOpen) onDismissOverlay() else trackOptionsKey = null
    }
    if (optionsTrack != null) {
        IpodTrackDownloadOptions(
            downloaded = ipodTrackIsDownloaded(downloadStates[optionsTrack.id]),
            playing = playing,
            overlayOpen = overlayOpen,
            onDismissOverlay = onDismissOverlay,
            onDownload = { onDownloadTrack(optionsTrack); trackOptionsKey = null },
            onDelete = { onDeleteDownload(optionsTrack); trackOptionsKey = null },
            onBack = { trackOptionsKey = null; true },
        )
        return
    }
    IpodMenuTarget(
        itemCount = ids.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                selectedId = ids.getOrNull(liveIndex.step(enabled, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) { activate(liveIndex.current) }
        },
        onLongActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val active = liveIndex.current
                val row = rows.getOrNull(active)
                if (row is HistoryRow.Song) {
                    trackOptionsKey = ids.getOrNull(active)
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay) },
    )
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
    ) { padding ->
        padding
        Column(Modifier.fillMaxSize()) {
            IpodStatusBar(title = IpodMenuTree.HISTORY_TITLE, playing = playing)
            if (rows.isEmpty()) {
                EmptyState(
                    icon = PixelIcons.Clock,
                    title = "还没有播放历史",
                    subtitle = "在 Web 端或本端播放后同步到这里",
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    if (playlists.isNotEmpty()) {
                        item(key = "hdr_playlists") {
                            IpodSectionHeader(title = "最近歌单")
                        }
                        itemsIndexed(playlists, key = { index, p -> "pl:$index:${p.id}" }) { index, entry ->
                            IpodMediaRow(
                                title = entry.name.ifBlank { "(未命名歌单)" },
                                subtitle = entry.trackCount?.let { playlistCountLabel(it) } ?: "歌单",
                                selected = index == selectedIndex,
                                coverUrl = coverThumbUrl(entry.coverImgUrl, 160, base),
                                onClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = ids[index]
                                    onOpenPlaylist(entry.id)
                                },
                            )
                        }
                    }
                    if (tracks.isNotEmpty()) {
                        item(key = "hdr_tracks") {
                            IpodSectionHeader(title = "最近曲目")
                        }
                        itemsIndexed(tracks, key = { i, t -> "tr:$i:${t.id}" }) { i, track ->
                            val logicalIdx = playlists.size + i
                            IpodMediaRow(
                                title = track.name.ifBlank { "(未命名)" },
                                subtitle = track.artistsText,
                                selected = logicalIdx == selectedIndex,
                                coverUrls = trackCoverUrls(track, IPOD_COVER_THUMB_PX),
                                playing = track.id == currentTrackId && isPlaying,
                                onClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = ids[logicalIdx]
                                    onPlayAt(i)
                                },
                                onLongClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = ids[logicalIdx]
                                    trackOptionsKey = ids[logicalIdx]
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
