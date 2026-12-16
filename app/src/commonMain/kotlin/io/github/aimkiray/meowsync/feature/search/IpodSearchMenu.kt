package io.github.aimkiray.meowsync.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistBrief
import io.github.aimkiray.meowsync.core.model.SearchHotItem
import io.github.aimkiray.meowsync.core.model.SuggestItem
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.ErrorState
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.trackCoverUrls
import io.github.aimkiray.meowsync.ui.ipod.IPOD_COVER_THUMB_PX
import io.github.aimkiray.meowsync.ui.ipod.IpodIcons
import io.github.aimkiray.meowsync.ui.ipod.IpodMediaRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodSectionHeader
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.IpodTrackDownloadOptions
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.firstEnabledIndex
import io.github.aimkiray.meowsync.ui.ipod.imeTapLocked
import io.github.aimkiray.meowsync.ui.ipod.imeWheelLocked
import io.github.aimkiray.meowsync.ui.ipod.ipodTrackIsDownloaded
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.playlistCountLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.searchResultWheelIds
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
    downloadStates: Map<String, DownloadState> = emptyMap(),
    overlayOpen: Boolean = false,
    onDismissOverlay: () -> Unit = {},
    onDownloadTrack: (Track) -> Unit = {},
    onDeleteDownload: (Track) -> Unit = {},
) {
    val playing = LocalIpodPlaying.current
    val lcd = LocalIpodColors.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var fieldFocused by rememberSaveable { mutableStateOf(false) }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var trackOptionsKey by rememberSaveable { mutableStateOf<String?>(null) }
    var resultsSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val resultsListState = rememberLazyListState()
    val ready = songs as? ScreenState.Ready
    val songList = ready?.data.orEmpty()
    val optionsTrack = trackOptionsKey?.let { key ->
        val idx = key.removePrefix("tr:").substringBefore(':').toIntOrNull()
        songList.getOrNull(idx ?: -1)?.takeIf { key == "tr:$idx:${it.id}" }
            ?: songList.firstOrNull { it.id == key }
    }
    LaunchedEffect(trackOptionsKey, ready, songList) {
        if (ready != null && trackOptionsKey != null && optionsTrack == null) trackOptionsKey = null
    }
    fun dismissIme() {
        fieldFocused = false
        focusManager.clearFocus()
    }
    BackHandler(enabled = LocalIpodDestinationActive.current && (fieldFocused || overlayOpen || optionsTrack != null)) {
        when {
            overlayOpen -> onDismissOverlay()
            optionsTrack != null -> trackOptionsKey = null
            else -> dismissIme()
        }
    }
    LaunchedEffect(Unit) {
        if (query.isEmpty() && !searched) focusRequester.requestFocus()
    }
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
    ) { padding ->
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
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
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
                trailing = if (query.isNotEmpty()) {
                    {
                        Icon(
                            imageVector = IpodIcons.Close,
                            contentDescription = "清除搜索",
                            tint = lcd.textSecondary,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Button,
                                    onClick = { onQueryChange("") },
                                ),
                        )
                    }
                } else {
                    null
                },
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
                    overlayOpen = overlayOpen,
                    onDismissOverlay = onDismissOverlay,
                    selectedId = resultsSelectedId,
                    onSelectedId = { resultsSelectedId = it },
                    listState = resultsListState,
                    onOpenTrackOptions = { key ->
                        dismissIme()
                        trackOptionsKey = key
                    },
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
            itemCount = 0,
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
    Column(Modifier.fillMaxSize()) {
        IpodSectionHeader(title = "热门搜索")
        WheelLabelList(
            labels = labels,
            inputLocked = inputLocked,
            onDismissIme = onDismissIme,
            onActivate = { index -> labels.getOrNull(index)?.let(onPick) },
        )
    }
}

@Composable
private fun WheelLabelList(
    labels: List<String>,
    inputLocked: Boolean,
    onDismissIme: () -> Unit,
    onActivate: (Int) -> Unit,
) {
    val ids = labels.mapIndexed { i, label -> "$i:$label" }
    val enabled = List(labels.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.getOrNull(firstEnabledIndex(enabled))) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    IpodMenuTarget(
        itemCount = labels.size,
        onStep = { delta ->
            wheelStepIfUnlocked(imeWheelLocked(inputLocked), delta) {
                selectedId = ids.getOrNull(liveIndex.step(enabled, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(imeWheelLocked(inputLocked)) {
                val active = liveIndex.current
                if (active >= 0) onActivate(active)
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
                    selectedId = ids[index]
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
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    listState: LazyListState,
    onOpenTrackOptions: (String) -> Unit,
) {
    val lcd = LocalIpodColors.current
    val songList = (songs as? ScreenState.Ready)?.data.orEmpty()
    val playlistList = (playlists as? ScreenState.Ready)?.data.orEmpty()
    val resultIds = if (tabIndex == 0) {
        songList.mapIndexed { i, t -> "tr:$i:${t.id}" }
    } else {
        playlistList.mapIndexed { i, pl -> "pl:$i:${pl.id}" }
    }
    val ids = searchResultWheelIds(resultIds)
    val enabled = List(ids.size) { true }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val base = LocalServerUrlProvider.current
    val wheelLocked = imeWheelLocked(inputLocked) || overlayOpen
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    fun toggleTab() {
        onTabChange(if (tabIndex == 0) 1 else 0)
    }
    fun activate(index: Int) {
        when (ids.getOrNull(index)) {
            IpodMenuTree.SEARCH_TAB_TOGGLE -> toggleTab()
            else -> {
                val resultIndex = index - 1
                if (tabIndex == 0) {
                    if (resultIndex in songList.indices) onPlayAt(resultIndex)
                } else {
                    playlistList.getOrNull(resultIndex)?.let {
                        onOpenPlaylist(PlaylistIdCodec.encodeNc(it.id))
                    }
                }
            }
        }
    }
    IpodMenuTarget(
        itemCount = ids.size,
        onStep = { delta ->
            wheelStepIfUnlocked(wheelLocked, delta) {
                onSelectedId(ids.getOrNull(liveIndex.step(enabled, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(wheelLocked) { activate(liveIndex.current) }
        },
        onLongActivate = {
            wheelActivateIfUnlocked(wheelLocked) {
                val active = liveIndex.current
                if (tabIndex == 0 && active >= 1) {
                    val resultIndex = active - 1
                    songList.getOrNull(resultIndex)?.let { track ->
                        onOpenTrackOptions("tr:$resultIndex:${track.id}")
                    }
                }
            }
        },
        onLocalBack = {
            wheelLocalBackOverlay(overlayOpen, onDismissOverlay) {
                wheelLocalBackOverlay(inputLocked, onDismissIme)
            }
        },
    )
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        item(key = IpodMenuTree.SEARCH_TAB_TOGGLE) {
            Column(Modifier.fillMaxWidth()) {
                IpodSettingsRow(
                    label = "搜索类型",
                    value = if (tabIndex == 0) "单曲" else "歌单",
                    selected = selectedIndex == 0,
                    navigable = false,
                    onClick = {
                        if (imeTapLocked(inputLocked) || overlayOpen) return@IpodSettingsRow
                        onSelectedId(IpodMenuTree.SEARCH_TAB_TOGGLE)
                        toggleTab()
                    },
                )
                HorizontalDivider(thickness = 1.dp, color = lcd.divider)
            }
        }
        if (tabIndex == 0) {
            when (val state = songs) {
                ScreenState.Loading -> item(key = "loading") {
                    LoadingBox(Modifier.fillMaxWidth().fillParentMaxHeight(0.85f))
                }
                is ScreenState.Error -> item(key = "error") {
                    ErrorState(
                        message = state.message,
                        onRetry = if (state.retryable) onRetry else null,
                        modifier = Modifier.fillMaxWidth().fillParentMaxHeight(0.85f),
                    )
                }
                is ScreenState.Ready -> {
                    if (songList.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = PixelIcons.Music,
                                title = "没有找到相关歌曲",
                                modifier = Modifier.fillMaxWidth().fillParentMaxHeight(0.85f),
                            )
                        }
                    } else {
                        itemsIndexed(songList, key = { i, t -> "tr:$i:${t.id}" }) { i, track ->
                            val rowIndex = i + 1
                            IpodMediaRow(
                                title = track.name.ifBlank { "(未命名)" },
                                subtitle = track.artistsText,
                                selected = rowIndex == selectedIndex,
                                coverUrls = trackCoverUrls(track, IPOD_COVER_THUMB_PX),
                                playing = track.id == currentTrackId && isPlaying,
                                onClick = {
                                    if (imeTapLocked(inputLocked) || overlayOpen) return@IpodMediaRow
                                    onSelectedId(ids.getOrNull(rowIndex))
                                    onPlayAt(i)
                                },
                                onLongClick = {
                                    if (imeTapLocked(inputLocked) || overlayOpen) return@IpodMediaRow
                                    onSelectedId(ids.getOrNull(rowIndex))
                                    onOpenTrackOptions("tr:$i:${track.id}")
                                },
                            )
                        }
                    }
                }
            }
        } else {
            when (val state = playlists) {
                ScreenState.Loading -> item(key = "loading") {
                    LoadingBox(Modifier.fillMaxWidth().fillParentMaxHeight(0.85f))
                }
                is ScreenState.Error -> item(key = "error") {
                    ErrorState(
                        message = state.message,
                        onRetry = if (state.retryable) onRetry else null,
                        modifier = Modifier.fillMaxWidth().fillParentMaxHeight(0.85f),
                    )
                }
                is ScreenState.Ready -> {
                    if (playlistList.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = PixelIcons.Music,
                                title = "没有找到相关歌单",
                                modifier = Modifier.fillMaxWidth().fillParentMaxHeight(0.85f),
                            )
                        }
                    } else {
                        itemsIndexed(playlistList, key = { i, p -> "pl:$i:${p.id}" }) { i, pl ->
                            val rowIndex = i + 1
                            IpodMediaRow(
                                title = pl.name.ifBlank { "(未命名歌单)" },
                                subtitle = pl.trackCount?.let { playlistCountLabel(it) } ?: "歌单",
                                selected = rowIndex == selectedIndex,
                                coverUrl = coverThumbUrl(pl.coverImgUrl, 160, base),
                                onClick = {
                                    if (imeTapLocked(inputLocked) || overlayOpen) return@IpodMediaRow
                                    onSelectedId(ids.getOrNull(rowIndex))
                                    onOpenPlaylist(PlaylistIdCodec.encodeNc(pl.id))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
