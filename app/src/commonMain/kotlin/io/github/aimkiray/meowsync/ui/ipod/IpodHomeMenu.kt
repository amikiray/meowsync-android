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
import io.github.aimkiray.meowsync.feature.home.ArchivesTab
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.ui.components.EmptyState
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
    archivesRefreshing: Boolean,
    nowPlayingEnabled: Boolean,
    shuffleEnabled: Boolean,
    onOpenPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    onShuffle: () -> Unit,
    onImport: () -> Unit,
    onPullRefreshArchives: () -> Unit,
    onRetryArchives: () -> Unit,
    onRefreshArchiveRow: (ServerPlaylist) -> Unit,
    onDeleteArchiveRow: (ServerPlaylist) -> Unit,
    onDownloadArchive: (ServerPlaylist) -> Unit,
    modifier: Modifier = Modifier,
) {
    val holder = LocalIpodHomePageHolder.current
    var localPage by rememberSaveable { mutableStateOf(IpodHomePage.Main.name) }
    val page = holder?.page ?: (IpodHomePage.entries.find { it.name == localPage } ?: IpodHomePage.Main)
    fun setPage(next: IpodHomePage) {
        holder?.page = next
        localPage = next.name
    }
    val playing = LocalIpodPlaying.current
    BackHandler(enabled = page != IpodHomePage.Main) {
        setPage(when (page) {
            IpodHomePage.CoverFlow, IpodHomePage.Playlists, IpodHomePage.Archives -> IpodHomePage.Music
            else -> IpodHomePage.Main
        })
    }
    val playlists = (library as? ScreenState.Ready)?.data.orEmpty()
    val covers = remember(playlists) { coverFlowItems(playlists) }
    val previewUrl = previewCoverUrl(page, playlists, recent)
    when (page) {
        IpodHomePage.Main -> IpodSplitMenu(
            title = IpodMenuTree.MAIN_TITLE,
            items = IpodMenuTree.mainItems(nowPlayingEnabled, shuffleEnabled),
            playing = playing,
            previewUrl = previewUrl,
            previewKind = mainPreviewKind(IpodMenuTree.mainItems(nowPlayingEnabled, shuffleEnabled)),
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
                    coverIndex = stepCoverIndex(covers.size, coverIndex, delta)
                },
                onActivate = {
                    covers.getOrNull(safeIndex)?.let { onOpenPlaylist(it.playlistId) }
                },
                onLocalBack = {
                    setPage(IpodHomePage.Music)
                    true
                },
            )
            Column(modifier.fillMaxSize()) {
                IpodStatusBar(title = IpodMenuTree.COVER_FLOW_TITLE, playing = playing)
                IpodCoverFlow(
                    items = covers,
                    selectedIndex = safeIndex,
                    onSelectIndex = { coverIndex = it },
                    onOpen = { onOpenPlaylist(it.playlistId) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        IpodHomePage.Playlists -> IpodPlaylistCollection(
            playlists = playlists,
            tombstonedIds = tombstonedIds,
            downloadedCounts = downloadedCounts,
            playing = playing,
            onOpenPlaylist = onOpenPlaylist,
            onLocalBack = {
                setPage(IpodHomePage.Music)
                true
            },
            modifier = modifier,
        )
        IpodHomePage.Archives -> {
            var selected by rememberSaveable { mutableIntStateOf(0) }
            val rows = (archives as? ScreenState.Ready)?.data.orEmpty()
            val commandCount = 1
            val total = commandCount + rows.size
            val enabled = List(total) { true }
            IpodMenuTarget(
                onStep = { delta -> selected = stepSelection(enabled, selected, delta) },
                onActivate = {
                    if (selected == 0) onImport()
                    else rows.getOrNull(selected - 1)?.let {
                        onOpenPlaylist(PlaylistIdCodec.encodeSrv(it.id))
                    }
                },
                onLocalBack = {
                    setPage(IpodHomePage.Music)
                    true
                },
            )
            Column(modifier.fillMaxSize()) {
                IpodStatusBar(title = IpodMenuTree.ARCHIVES_TITLE, playing = playing)
                ArchivesTab(
                    state = archives,
                    downloadedCounts = downloadedCounts,
                    busy = archivesBusy,
                    pullRefreshing = archivesRefreshing,
                    onPullRefresh = onPullRefreshArchives,
                    onImport = onImport,
                    onOpenPlaylist = onOpenPlaylist,
                    onRetry = onRetryArchives,
                    onRefreshRow = onRefreshArchiveRow,
                    onDeleteRow = onDeleteArchiveRow,
                    onDownloadAll = onDownloadArchive,
                )
            }
        }
    }
}

@Composable
private fun IpodSplitMenu(
    title: String,
    items: List<IpodMenuItem>,
    playing: Boolean,
    previewUrl: String?,
    previewKind: (IpodMenuItem) -> Pair<ImageVector, Pair<String, String?>>,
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
            val next = stepSelection(enabled, selectedIndex, delta)
            selectedId = ids.getOrNull(next)
        },
        onActivate = {
            val item = items.getOrNull(selectedIndex)
            if (item != null && item.enabled) onActivate(item.id)
        },
        onLocalBack = onLocalBack,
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
            val next = stepSelection(enabled, selectedIndex, delta)
            selectedId = ids.getOrNull(next)
        },
        onActivate = {
            ids.getOrNull(selectedIndex)?.let(onOpenPlaylist)
        },
        onLocalBack = onLocalBack,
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
                        coverUrl = coverThumbUrl(p.coverImgUrl, 160, base),
                        onClick = {
                            selectedId = p.playlistId
                            onOpenPlaylist(p.playlistId)
                        },
                    )
                }
            }
        }
    }
}

private fun previewCoverUrl(
    page: IpodHomePage,
    playlists: List<LibraryPlaylistBrief>,
    recent: List<Track>,
): String? {
    playlists.firstOrNull { !it.coverImgUrl.isNullOrBlank() }?.coverImgUrl?.let { return it }
    recent.firstOrNull { !it.picUrl.isNullOrBlank() }?.picUrl?.let { return it }
    return null
}
