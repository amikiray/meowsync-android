package io.github.aimkiray.meowsync.feature.playlist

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
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.Render
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.ipod.IpodMediaRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.firstEnabledIndex
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.stepSelection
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
) {
    val playing = LocalIpodPlaying.current
    var showOptions by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showOptions) { showOptions = false }
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
    ) { padding ->
        padding
        if (showOptions) {
            OptionsPage(
                playing = playing,
                onPlayAll = { onPlayAll(); showOptions = false },
                onPlayShuffled = { onPlayShuffled(); showOptions = false },
                onDownloadAll = { onDownloadAll(); showOptions = false },
                onBack = { showOptions = false },
            )
        } else {
            state.Render(onRetry = onRetry) { detail ->
                PlaylistSongsPage(
                    detail = detail,
                    currentTrackId = currentTrackId,
                    isPlaying = isPlaying,
                    playingGlyph = playing,
                    onPlayAll = onPlayAll,
                    onOpenOptions = { showOptions = true },
                    onPlayAt = onPlayAt,
                )
            }
        }
    }
}

@Composable
private fun OptionsPage(
    playing: Boolean,
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
    onBack: () -> Unit,
) {
    val labels = listOf(
        IpodMenuTree.PLAY_TITLE,
        IpodMenuTree.SHUFFLE_PLAY_TITLE,
        IpodMenuTree.DOWNLOAD_TITLE,
    )
    val actions = listOf(onPlayAll, onPlayShuffled, onDownloadAll)
    val enabled = List(labels.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(labels.first()) }
    val selectedIndex = preserveSelection(labels, enabled, selectedId)
    IpodMenuTarget(
        onStep = { delta ->
            selectedId = labels.getOrNull(stepSelection(enabled, selectedIndex, delta)) ?: selectedId
        },
        onActivate = { actions.getOrNull(selectedIndex)?.invoke() },
        onLocalBack = { onBack(); true },
    )
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = IpodMenuTree.OPTIONS_TITLE, playing = playing)
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(labels, key = { _, label -> label }) { index, label ->
                IpodMenuRow(
                    label = label,
                    selected = index == selectedIndex,
                    centered = true,
                    navigable = false,
                    onClick = { actions[index]() },
                )
            }
        }
    }
}

@Composable
private fun PlaylistSongsPage(
    detail: PlaylistDetail,
    currentTrackId: String?,
    isPlaying: Boolean,
    playingGlyph: Boolean,
    onPlayAll: () -> Unit,
    onOpenOptions: () -> Unit,
    onPlayAt: (Int) -> Unit,
) {
    val commands = listOf(IpodMenuTree.PLAY_TITLE, IpodMenuTree.OPTIONS_TITLE)
    val tracks = detail.tracks
    val ids = commands + tracks.mapIndexed { i, t -> "$i:${t.id}" }
    val enabled = List(ids.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.getOrNull(firstEnabledIndex(enabled))) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    IpodMenuTarget(
        onStep = { delta ->
            selectedId = ids.getOrNull(stepSelection(enabled, selectedIndex, delta))
        },
        onActivate = {
            when (selectedIndex) {
                0 -> onPlayAll()
                1 -> onOpenOptions()
                else -> {
                    val trackIndex = selectedIndex - commands.size
                    if (trackIndex in tracks.indices) onPlayAt(trackIndex)
                }
            }
        },
        onLocalBack = { false },
    )
    val base = LocalServerUrlProvider.current
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = detail.title.ifBlank { "歌单" }, playing = playingGlyph)
        if (tracks.isEmpty()) {
            Column(Modifier.fillMaxSize()) {
                IpodMenuRow(
                    label = IpodMenuTree.PLAY_TITLE,
                    selected = selectedIndex == 0,
                    onClick = {
                        selectedId = commands[0]
                        onPlayAll()
                    },
                )
                IpodMenuRow(
                    label = IpodMenuTree.OPTIONS_TITLE,
                    selected = selectedIndex == 1,
                    onClick = {
                        selectedId = commands[1]
                        onOpenOptions()
                    },
                )
                EmptyState(
                    icon = PixelIcons.ListBox,
                    title = "歌单为空",
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(commands, key = { _, label -> "cmd_$label" }) { index, label ->
                    IpodMenuRow(
                        label = label,
                        selected = index == selectedIndex,
                        onClick = {
                            selectedId = commands[index]
                            if (index == 0) onPlayAll() else onOpenOptions()
                        },
                    )
                }
                itemsIndexed(tracks, key = { i, t -> "$i:${t.id}" }) { i, track ->
                    val rowIndex = i + commands.size
                    IpodMediaRow(
                        title = track.name.ifBlank { "(未命名)" },
                        subtitle = track.artistsText,
                        selected = rowIndex == selectedIndex,
                        coverUrl = coverThumbUrl(track.picUrl, 160, base),
                        playing = track.id == currentTrackId && isPlaying,
                        onClick = {
                            selectedId = ids[rowIndex]
                            onPlayAt(i)
                        },
                    )
                }
            }
        }
    }
}
