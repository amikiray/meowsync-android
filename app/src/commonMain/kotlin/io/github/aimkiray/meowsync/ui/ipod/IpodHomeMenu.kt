package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.ErrorState
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.ScreenState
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
    overlayOpen: Boolean = false,
    onDismissOverlay: () -> Unit = {},
    onOpenPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    onShuffle: () -> Unit,
    onImport: () -> Unit,
    onRetryArchives: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val holder = LocalIpodHomePageHolder.current
    val page = holder?.page ?: IpodHomePage.Main
    fun setPage(next: IpodHomePage) {
        holder?.page = next
    }
    val playing = LocalIpodPlaying.current
    BackHandler(enabled = overlayOpen || page != IpodHomePage.Main) {
        if (overlayOpen) onDismissOverlay() else {
            setPage(
                when (page) {
                    IpodHomePage.CoverFlow, IpodHomePage.Playlists, IpodHomePage.Archives ->
                        IpodHomePage.Music
                    else -> IpodHomePage.Main
                },
            )
        }
    }
    val playlists = (library as? ScreenState.Ready)?.data.orEmpty()
    val base = LocalServerUrlProvider.current
    val covers = remember(playlists, base) { coverFlowItems(playlists, base) }
    val previewUrl = remember(playlists, recent, base) {
        previewCoverUrl(playlists, recent, base)
    }
    when (page) {
        IpodHomePage.Main -> IpodSplitMenu(
            title = IpodMenuTree.MAIN_TITLE,
            items = IpodMenuTree.mainItems(nowPlayingEnabled, shuffleEnabled),
            playing = playing,
            previewUrl = previewUrl,
            previewKind = mainPreviewKind(IpodMenuTree.mainItems(nowPlayingEnabled, shuffleEnabled)),
            overlayOpen = overlayOpen,
            onDismissOverlay = onDismissOverlay,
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
            modifier = modifier,
        )
        IpodHomePage.Music -> IpodSplitMenu(
            title = IpodMenuTree.MUSIC_TITLE,
            items = IpodMenuTree.musicItems(),
            playing = playing,
            previewUrl = previewUrl,
            previewKind = { PixelIcons.Music to (it.label to null) },
            overlayOpen = overlayOpen,
            onDismissOverlay = onDismissOverlay,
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
            modifier = modifier,
        )
        IpodHomePage.CoverFlow -> {
            var coverIndex by rememberSaveable { mutableIntStateOf(0) }
            val safeIndex = stepCoverIndex(covers.size, coverIndex, 0).let {
                if (it < 0) 0 else it
            }
            LaunchedEffect(covers.size) {
                coverIndex = stepCoverIndex(covers.size, coverIndex, 0).coerceAtLeast(0)
            }
            IpodMenuTarget(
                onStep = { delta ->
                    wheelStepIfUnlocked(overlayOpen, delta) {
                        coverIndex = stepCoverIndex(covers.size, coverIndex, it)
                    }
                },
                onActivate = {
                    wheelActivateIfUnlocked(overlayOpen) {
                        covers.getOrNull(safeIndex)?.let { onOpenPlaylist(it.playlistId) }
                    }
                },
                onLocalBack = {
                    wheelLocalBackOverlay(overlayOpen, onDismissOverlay) {
                        setPage(IpodHomePage.Music)
                        true
                    }
                },
            )
            Column(modifier.fillMaxSize()) {
                IpodStatusBar(title = IpodMenuTree.COVER_FLOW_TITLE, playing = playing)
                IpodCoverFlow(
                    items = covers,
                    selectedIndex = safeIndex,
                    onSelectIndex = { if (!overlayOpen) coverIndex = it },
                    onOpen = { if (!overlayOpen) onOpenPlaylist(it.playlistId) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        IpodHomePage.Playlists -> IpodPlaylistCollection(
            playlists = playlists,
            tombstonedIds = tombstonedIds,
            downloadedCounts = downloadedCounts,
            playing = playing,
            overlayOpen = overlayOpen,
            onDismissOverlay = onDismissOverlay,
            onOpenPlaylist = onOpenPlaylist,
            onLocalBack = {
                setPage(IpodHomePage.Music)
                true
            },
            modifier = modifier,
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
            onLocalBack = {
                setPage(IpodHomePage.Music)
                true
            },
            modifier = modifier,
        )
    }
}

@Composable
private fun IpodSplitMenu(
    title: String,
    items: List<IpodMenuItem>,
    playing: Boolean,
    previewUrl: String?,
    previewKind: (IpodMenuItem) -> Pair<ImageVector, Pair<String, String?>>,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onActivate: (IpodMenuId) -> Unit,
    onLocalBack: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val ids = items.map { it.id.name }
    val enabled = items.map { it.enabled }
    var selectedId by rememberSaveable(ids) { mutableStateOf(ids.getOrNull(firstEnabledIndex(enabled))) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    LaunchedEffect(selectedIndex, ids) {
        selectedId = ids.getOrNull(selectedIndex)
    }
    val selectedItem = items.getOrNull(selectedIndex)
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                val next = stepSelection(enabled, selectedIndex, it)
                selectedId = ids.getOrNull(next)
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val item = items.getOrNull(selectedIndex)
                if (item != null && item.enabled) onActivate(item.id)
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    IpodSplitPane(
        split = true,
        modifier = modifier,
        left = {
            Column(Modifier.fillMaxSize()) {
                IpodStatusBar(title = title, playing = playing)
                IpodMenuList(
                    items = items,
                    selectedIndex = selectedIndex,
                    onSelect = { index ->
                        if (overlayOpen) return@IpodMenuList
                        selectedId = ids.getOrNull(index)
                        val item = items.getOrNull(index)
                        if (item != null && item.enabled) onActivate(item.id)
                    },
                )
            }
        },
        preview = {
            if (selectedItem?.id == IpodMenuId.Settings ||
                selectedItem?.id == IpodMenuId.Shuffle ||
                selectedItem?.id == IpodMenuId.NowPlaying
            ) {
                val (icon, labelValue) = previewKind(selectedItem)
                IpodSettingsPreview(icon = icon, label = labelValue.first, value = labelValue.second)
            } else {
                IpodKenBurnsPreview(coverUrl = previewUrl, visible = true)
            }
        },
    )
}

private fun mainPreviewKind(items: List<IpodMenuItem>): (IpodMenuItem) -> Pair<ImageVector, Pair<String, String?>> =
    { item ->
        val icon = when (item.id) {
            IpodMenuId.Settings -> PixelIcons.Sliders
            IpodMenuId.Shuffle -> PixelIcons.Shuffle
            IpodMenuId.NowPlaying -> PixelIcons.Play
            else -> PixelIcons.Music
        }
        icon to (item.label to null)
    }

@Composable
private fun IpodPlaylistCollection(
    playlists: List<LibraryPlaylistBrief>,
    tombstonedIds: Set<String>,
    downloadedCounts: Map<String, Int>,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onLocalBack: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val ids = playlists.map { it.playlistId }
    val enabled = playlists.map { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.firstOrNull()) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) {
            val visible = listState.layoutInfo.visibleItemsInfo
            val fully = visible.any {
                it.index == selectedIndex &&
                    it.offset >= 0 &&
                    it.offset + it.size <= listState.layoutInfo.viewportEndOffset
            }
            if (!fully) listState.scrollToItem(selectedIndex)
        }
    }
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                val next = stepSelection(enabled, selectedIndex, it)
                selectedId = ids.getOrNull(next)
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                ids.getOrNull(selectedIndex)?.let(onOpenPlaylist)
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    Column(modifier.fillMaxSize()) {
        IpodStatusBar(title = IpodMenuTree.PLAYLISTS_TITLE, playing = playing)
        if (playlists.isEmpty()) {
            EmptyState(
                icon = PixelIcons.Heart,
                title = "还没有歌单",
                subtitle = "同步后出现在这里",
            )
        } else {
            val base = LocalServerUrlProvider.current
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(playlists, key = { _, p -> p.playlistId }) { index, p ->
                    val count = if (p.fromIndexOnly && p.playlistId in tombstonedIds) {
                        "已删除"
                    } else {
                        playlistCountLabel(p.trackCount)
                    }
                    IpodMediaRow(
                        title = p.name.ifBlank { "(未命名)" },
                        subtitle = count,
                        selected = index == selectedIndex,
                        coverUrl = coverThumbUrl(p.coverImgUrl, IPOD_COVER_THUMB_PX, base),
                        onClick = {
                            if (overlayOpen) return@IpodMediaRow
                            selectedId = p.playlistId
                            onOpenPlaylist(p.playlistId)
                        },
                    )
                }
            }
        }
    }
}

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
    onLocalBack: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val rows = (archives as? ScreenState.Ready)?.data.orEmpty()
    val ids = listOf("import") + rows.map { it.id.toString() }
    val enabled = List(ids.size) { index ->
        if (index == 0) !archivesBusy else true
    }
    var selectedId by rememberSaveable { mutableStateOf(ids.first()) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    fun activate(index: Int) {
        if (index == 0) {
            if (!archivesBusy) onImport()
        } else {
            rows.getOrNull(index - 1)?.let {
                onOpenPlaylist(PlaylistIdCodec.encodeSrv(it.id))
            }
        }
    }
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                selectedId = ids.getOrNull(stepSelection(enabled, selectedIndex, it)) ?: selectedId
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) { activate(selectedIndex) }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    val base = LocalServerUrlProvider.current
    Column(modifier.fillMaxSize()) {
        IpodStatusBar(title = IpodMenuTree.ARCHIVES_TITLE, playing = playing)
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            item(key = "import") {
                IpodMenuRow(
                    label = "导入",
                    selected = selectedIndex == 0,
                    enabled = !archivesBusy,
                    onClick = {
                        if (overlayOpen) return@IpodMenuRow
                        selectedId = "import"
                        if (!archivesBusy) onImport()
                    },
                )
            }
            when (val state = archives) {
                ScreenState.Loading -> item(key = "loading") {
                    LoadingBox()
                }
                is ScreenState.Error -> item(key = "error") {
                    ErrorState(
                        message = state.message,
                        onRetry = if (state.retryable) onRetryArchives else null,
                    )
                }
                is ScreenState.Ready -> {
                    if (rows.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = PixelIcons.Archive,
                                title = "还没有已下载歌单",
                                subtitle = "导入网易云歌单，或下载时自动建立镜像",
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
                                    selectedId = p.id.toString()
                                    onOpenPlaylist(PlaylistIdCodec.encodeSrv(p.id))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
