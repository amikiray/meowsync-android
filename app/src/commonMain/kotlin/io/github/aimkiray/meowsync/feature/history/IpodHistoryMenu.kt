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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.ExperimentalComposeUiApi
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
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodTrackDownloadOptions
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.firstEnabledIndex
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.playlistCountLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.stepSelection
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost

private sealed class HistoryRow {
    data class Playlist(val entry: HistoryDocCodec.PlaylistEntry) : HistoryRow()
    data class Song(val index: Int, val track: Track) : HistoryRow()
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
    val ids = rows.map {
        when (it) {
            is HistoryRow.Playlist -> "pl:${it.entry.id}"
            is HistoryRow.Song -> "tr:${it.index}:${it.track.id}"
        }
    }
    val enabled = List(ids.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.getOrNull(firstEnabledIndex(enabled))) }
    var trackOptionsKey by rememberSaveable { mutableStateOf<String?>(null) }
    val optionsTrack = trackOptionsKey?.let { key ->
        val i = key.removePrefix("tr:").substringBefore(':').toIntOrNull()
        tracks.getOrNull(i ?: -1)?.takeIf { key == "tr:$i:${it.id}" }
    }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    val base = LocalServerUrlProvider.current
    LaunchedEffect(selectedIndex) {
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    fun activate(index: Int) {
        when (val row = rows.getOrNull(index)) {
            is HistoryRow.Playlist -> onOpenPlaylist(row.entry.id)
            is HistoryRow.Song -> onPlayAt(row.index)
            null -> Unit
        }
    }
    BackHandler(enabled = overlayOpen || trackOptionsKey != null) {
        if (overlayOpen) onDismissOverlay() else trackOptionsKey = null
    }
    if (optionsTrack != null) {
        IpodTrackDownloadOptions(
            downloaded = downloadStates[optionsTrack.id] != null,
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
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                selectedId = ids.getOrNull(stepSelection(enabled, selectedIndex, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) { activate(selectedIndex) }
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
                    itemsIndexed(rows, key = { _, row ->
                        when (row) {
                            is HistoryRow.Playlist -> "pl:${row.entry.id}"
                            is HistoryRow.Song -> "tr:${row.index}:${row.track.id}"
                        }
                    }) { index, row ->
                        when (row) {
                            is HistoryRow.Playlist -> IpodMediaRow(
                                title = row.entry.name.ifBlank { "(未命名歌单)" },
                                subtitle = row.entry.trackCount?.let { playlistCountLabel(it) } ?: "歌单",
                                selected = index == selectedIndex,
                                coverUrl = coverThumbUrl(row.entry.coverImgUrl, 160, base),
                                onClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = ids[index]
                                    onOpenPlaylist(row.entry.id)
                                },
                            )
                            is HistoryRow.Song -> IpodMediaRow(
                                title = row.track.name.ifBlank { "(未命名)" },
                                subtitle = row.track.artistsText,
                                selected = index == selectedIndex,
                                coverUrls = trackCoverUrls(row.track, IPOD_COVER_THUMB_PX),
                                playing = row.track.id == currentTrackId && isPlaying,
                                onClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = ids[index]
                                    onPlayAt(row.index)
                                },
                                onLongClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = ids[index]
                                    trackOptionsKey = ids[index]
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
