package io.github.aimkiray.meowsync.feature.search

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistBrief
import io.github.aimkiray.meowsync.core.model.SearchHotItem
import io.github.aimkiray.meowsync.core.model.SuggestItem
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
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
import io.github.aimkiray.meowsync.ui.ipod.playlistCountLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.stepSelection
import io.github.aimkiray.meowsync.ui.ipod.imeTapLocked
import io.github.aimkiray.meowsync.ui.ipod.imeWheelLocked
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun IpodSearchLcd(
    query: String,
    suggestions: List<SuggestItem>,
    hot: List<SearchHotItem>,
    searched: Boolean,
    songs: ScreenState<List<Track>>,
    playlists: ScreenState<List<NeteasePlaylistBrief>>,
    currentTrackId: String?,
    isPlaying: Boolean,
    snackbarHostState: SnackbarHostState,
    onQueryChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onRetry: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    val playing = LocalIpodPlaying.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var fieldFocused by rememberSaveable { mutableStateOf(false) }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    fun dismissIme() {
        fieldFocused = false
        focusManager.clearFocus()
    }
    BackHandler(enabled = fieldFocused) { dismissIme() }
    LaunchedEffect(Unit) {
        if (query.isEmpty() && !searched) focusRequester.requestFocus()
    }
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            IpodStatusBar(title = IpodMenuTree.SEARCH_TITLE, playing = playing)
            PixelTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged { fieldFocused = it.hasFocus },
                placeholder = "搜索歌曲或歌单",
                singleLine = true,
                dense = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        onSubmit(query)
                        dismissIme()
                    },
                ),
            )
            when {
                fieldFocused && query.isNotBlank() -> SuggestPage(
                    query = query,
                    suggestions = suggestions,
                    inputLocked = fieldFocused,
                    onDismissIme = { dismissIme() },
                    onPick = { kw ->
                        onSubmit(kw)
                        dismissIme()
                    },
                )
                !searched -> HotPage(
                    hot = hot,
                    inputLocked = fieldFocused,
                    onDismissIme = { dismissIme() },
                    onPick = { kw ->
                        onSubmit(kw)
                        dismissIme()
                    },
                )
                else -> ResultsPage(
                    tabIndex = tabIndex,
                    onTabChange = { tabIndex = it },
                    songs = songs,
                    playlists = playlists,
                    currentTrackId = currentTrackId,
                    isPlaying = isPlaying,
                    inputLocked = fieldFocused,
                    onDismissIme = { dismissIme() },
                    onRetry = onRetry,
                    onPlayAt = onPlayAt,
                    onOpenPlaylist = onOpenPlaylist,
                )
            }
        }
    }
}

@Composable
private fun SuggestPage(
    query: String,
    suggestions: List<SuggestItem>,
    inputLocked: Boolean,
    onDismissIme: () -> Unit,
    onPick: (String) -> Unit,
) {
    val rows = buildList {
        if (suggestions.isEmpty() && query.isNotBlank()) add("搜索「$query」" to query)
        suggestions.forEach { add(it.keyword to it.keyword) }
    }
    WheelLabelList(
        labels = rows.map { it.first },
        inputLocked = inputLocked,
        onDismissIme = onDismissIme,
        onActivate = { index -> rows.getOrNull(index)?.let { onPick(it.second) } },
    )
}

@Composable
private fun HotPage(
    hot: List<SearchHotItem>,
    inputLocked: Boolean,
    onDismissIme: () -> Unit,
    onPick: (String) -> Unit,
) {
    if (hot.isEmpty()) {
        IpodMenuTarget(
            onStep = {},
            onActivate = {},
            onLocalBack = { wheelLocalBackOverlay(inputLocked, onDismissIme) },
        )
        EmptyState(
            icon = PixelIcons.Music,
            title = "输入关键词搜索",
            subtitle = "支持歌曲、歌单",
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    val labels = hot.map { it.first }
    WheelLabelList(
        labels = labels,
        inputLocked = inputLocked,
        onDismissIme = onDismissIme,
        onActivate = { index -> labels.getOrNull(index)?.let(onPick) },
    )
}

@Composable
private fun WheelLabelList(
    labels: List<String>,
    inputLocked: Boolean,
    onDismissIme: () -> Unit,
    onActivate: (Int) -> Unit,
) {
    val enabled = List(labels.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(labels.getOrNull(firstEnabledIndex(enabled))) }
    val selectedIndex = preserveSelection(labels, enabled, selectedId)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(imeWheelLocked(inputLocked), delta) {
                selectedId = labels.getOrNull(stepSelection(enabled, selectedIndex, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(imeWheelLocked(inputLocked)) {
                if (selectedIndex >= 0) onActivate(selectedIndex)
            }
        },
        onLocalBack = { wheelLocalBackOverlay(inputLocked, onDismissIme) },
    )
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        itemsIndexed(labels, key = { i, label -> "$i:$label" }) { index, label ->
            IpodMenuRow(
                label = label,
                selected = index == selectedIndex,
                onClick = {
                    if (imeTapLocked(inputLocked)) return@IpodMenuRow
                    selectedId = label
                    onActivate(index)
                },
            )
        }
    }
}

@Composable
private fun ResultsPage(
    tabIndex: Int,
    onTabChange: (Int) -> Unit,
    songs: ScreenState<List<Track>>,
    playlists: ScreenState<List<NeteasePlaylistBrief>>,
    currentTrackId: String?,
    isPlaying: Boolean,
    inputLocked: Boolean,
    onDismissIme: () -> Unit,
    onRetry: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    val tabs = listOf("单曲", "歌单")
    Column(Modifier.fillMaxSize()) {
        tabs.forEachIndexed { index, label ->
            IpodMenuRow(
                label = label,
                selected = tabIndex == index,
                onClick = { onTabChange(index) },
            )
        }
        if (tabIndex == 0) {
            songs.Render(onRetry = onRetry) { list ->
                TrackResults(
                    tracks = list,
                    currentTrackId = currentTrackId,
                    isPlaying = isPlaying,
                    inputLocked = inputLocked,
                    onDismissIme = onDismissIme,
                    onPlayAt = onPlayAt,
                )
            }
        } else {
            playlists.Render(onRetry = onRetry) { list ->
                PlaylistResults(
                    playlists = list,
                    inputLocked = inputLocked,
                    onDismissIme = onDismissIme,
                    onOpenPlaylist = onOpenPlaylist,
                )
            }
        }
    }
}

@Composable
private fun TrackResults(
    tracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    inputLocked: Boolean,
    onDismissIme: () -> Unit,
    onPlayAt: (Int) -> Unit,
) {
    if (tracks.isEmpty()) {
        IpodMenuTarget(
            onStep = {},
            onActivate = {},
            onLocalBack = { wheelLocalBackOverlay(inputLocked, onDismissIme) },
        )
        EmptyState(icon = PixelIcons.Music, title = "没有找到相关歌曲")
        return
    }
    val ids = tracks.mapIndexed { i, t -> "$i:${t.id}" }
    val enabled = List(ids.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.getOrNull(firstEnabledIndex(enabled))) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    val base = LocalServerUrlProvider.current
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(imeWheelLocked(inputLocked), delta) {
                selectedId = ids.getOrNull(stepSelection(enabled, selectedIndex, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(imeWheelLocked(inputLocked)) {
                if (selectedIndex in tracks.indices) onPlayAt(selectedIndex)
            }
        },
        onLocalBack = { wheelLocalBackOverlay(inputLocked, onDismissIme) },
    )
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        itemsIndexed(tracks, key = { i, t -> "$i:${t.id}" }) { i, track ->
            IpodMediaRow(
                title = track.name.ifBlank { "(未命名)" },
                subtitle = track.artistsText,
                selected = i == selectedIndex,
                coverUrl = coverThumbUrl(track.picUrl, 160, base),
                playing = track.id == currentTrackId && isPlaying,
                onClick = {
                    if (imeTapLocked(inputLocked)) return@IpodMediaRow
                    selectedId = ids[i]
                    onPlayAt(i)
                },
            )
        }
    }
}

@Composable
private fun PlaylistResults(
    playlists: List<NeteasePlaylistBrief>,
    inputLocked: Boolean,
    onDismissIme: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    if (playlists.isEmpty()) {
        IpodMenuTarget(
            onStep = {},
            onActivate = {},
            onLocalBack = { wheelLocalBackOverlay(inputLocked, onDismissIme) },
        )
        EmptyState(icon = PixelIcons.Music, title = "没有找到相关歌单")
        return
    }
    val ids = playlists.map { it.id }
    val enabled = List(ids.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.firstOrNull()) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    val base = LocalServerUrlProvider.current
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(imeWheelLocked(inputLocked), delta) {
                selectedId = ids.getOrNull(stepSelection(enabled, selectedIndex, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(imeWheelLocked(inputLocked)) {
                playlists.getOrNull(selectedIndex)?.let {
                    onOpenPlaylist(PlaylistIdCodec.encodeNc(it.id))
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(inputLocked, onDismissIme) },
    )
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        itemsIndexed(playlists, key = { _, p -> p.id }) { index, pl ->
            IpodMediaRow(
                title = pl.name.ifBlank { "(未命名歌单)" },
                subtitle = pl.trackCount?.let { playlistCountLabel(it) } ?: "歌单",
                selected = index == selectedIndex,
                coverUrl = coverThumbUrl(pl.coverImgUrl, 160, base),
                onClick = {
                    if (imeTapLocked(inputLocked)) return@IpodMediaRow
                    selectedId = pl.id
                    onOpenPlaylist(PlaylistIdCodec.encodeNc(pl.id))
                },
            )
        }
    }
}
