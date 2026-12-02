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
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.ipod.IpodMediaRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.firstEnabledIndex
import io.github.aimkiray.meowsync.ui.ipod.playlistCountLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.stepSelection
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost

private sealed class HistoryRow {
    data class Playlist(val entry: HistoryDocCodec.PlaylistEntry) : HistoryRow()
    data class Song(val index: Int, val track: Track) : HistoryRow()
}

@Composable
internal fun IpodHistoryLcd(
    tracks: List<Track>,
    playlists: List<HistoryDocCodec.PlaylistEntry>,
    currentTrackId: String?,
    isPlaying: Boolean,
    snackbarHostState: SnackbarHostState,
    onOpenPlaylist: (String) -> Unit,
    onPlayAt: (Int) -> Unit,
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
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    val base = LocalServerUrlProvider.current
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    fun activate(index: Int) {
        when (val row = rows.getOrNull(index)) {
            is HistoryRow.Playlist -> onOpenPlaylist(row.entry.id)
            is HistoryRow.Song -> onPlayAt(row.index)
            null -> Unit
        }
    }
    IpodMenuTarget(
        onStep = { delta ->
            selectedId = ids.getOrNull(stepSelection(enabled, selectedIndex, delta))
        },
        onActivate = { activate(selectedIndex) },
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
                                    selectedId = ids[index]
                                    onOpenPlaylist(row.entry.id)
                                },
                            )
                            is HistoryRow.Song -> IpodMediaRow(
                                title = row.track.name.ifBlank { "(未命名)" },
                                subtitle = row.track.artistsText,
                                selected = index == selectedIndex,
                                coverUrl = coverThumbUrl(row.track.picUrl, 160, base),
                                playing = row.track.id == currentTrackId && isPlaying,
                                onClick = {
                                    selectedId = ids[index]
                                    onPlayAt(row.index)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
