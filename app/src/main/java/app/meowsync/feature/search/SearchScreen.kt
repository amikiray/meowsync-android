package app.meowsync.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.meowsync.core.model.NeteasePlaylistBrief
import app.meowsync.feature.playlist.PlaylistIdCodec
import app.meowsync.ui.components.CoverImage
import app.meowsync.ui.components.EmptyState
import app.meowsync.ui.components.Render
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.TrackMenuButton
import app.meowsync.ui.components.TrackRow
import app.meowsync.ui.components.remoteCoverThumb

/**
 * §13.4 search 屏：M3 SearchBar（展开态 = suggest 下拉）+ hot 标签云 +
 * 结果双 Tab（单曲 cloudsearch / 歌单 search）；歌单行跳 `playlist/nc_<id>`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val hot by viewModel.hot.collectAsStateWithLifecycle()
    val searched by viewModel.searched.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val qqLoggedIn by viewModel.qqLoggedIn.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var barExpanded by rememberSaveable { mutableStateOf(false) }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SearchBar(
                inputField = {
                    SearchBarDefaults.InputField(
                        query = query,
                        onQueryChange = viewModel::onQueryChange,
                        onSearch = { kw ->
                            viewModel.submit(kw)
                            barExpanded = false
                        },
                        expanded = barExpanded,
                        onExpandedChange = { barExpanded = it },
                        placeholder = { Text("搜索歌曲或歌单") },
                        leadingIcon = {
                            if (barExpanded) {
                                IconButton(onClick = { barExpanded = false }) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "收起",
                                    )
                                }
                            } else {
                                IconButton(onClick = onBack) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "返回",
                                    )
                                }
                            }
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { viewModel.onQueryChange("") }) {
                                    Icon(Icons.Filled.Close, contentDescription = "清空")
                                }
                            }
                        },
                    )
                },
                expanded = barExpanded,
                onExpandedChange = { barExpanded = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (barExpanded) 0.dp else 12.dp),
            ) {
                // 展开态 = suggest 下拉（§13.4）
                LazyColumn(Modifier.fillMaxSize()) {
                    if (suggestions.isEmpty() && query.isNotBlank()) {
                        item(key = "suggest_submit") {
                            SuggestRow(
                                label = "搜索「$query」",
                                onClick = {
                                    viewModel.submit(query)
                                    barExpanded = false
                                },
                            )
                        }
                    }
                    itemsIndexed(
                        suggestions,
                        // suggest 回包可撞同 keyword+type——index 入 key 防重复 key 崩溃
                        key = { i, it -> "$i:${it.keyword}:${it.type ?: 0}" },
                    ) { _, item ->
                        SuggestRow(
                            label = item.keyword,
                            onClick = {
                                viewModel.submit(item.keyword)
                                barExpanded = false
                            },
                        )
                    }
                }
            }

            // Column 第二子节点须 weight——fillMaxSize 会量满整列高度裁掉底部
            Box(Modifier.weight(1f)) {
                when {
                    !searched -> HotSection(hot = hot, onPick = {
                        viewModel.submit(it)
                        barExpanded = false
                    })
                    else -> SearchResults(
                        tabIndex = tabIndex,
                        onTabChange = { tabIndex = it },
                        songs = songs,
                        playlists = playlists,
                        qqLoggedIn = qqLoggedIn,
                        onRetry = viewModel::retry,
                        onPlayAt = viewModel::playAt,
                        onPlayNext = viewModel::addNext,
                        onAddToQueue = viewModel::addToQueue,
                        onDownload = viewModel::downloadTrack,
                        onOpenPlaylist = onOpenPlaylist,
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** §13.4 hot 标签云（search_hot，未搜索态的引导区） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HotSection(
    hot: List<app.meowsync.core.model.SearchHotItem>,
    onPick: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.Whatshot,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "热门搜索",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        if (hot.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.MusicNote,
                title = "输入关键词搜索",
                subtitle = "支持歌曲、歌单",
                modifier = Modifier.fillMaxWidth().height(240.dp),
            )
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                hot.forEach { item ->
                    SuggestionChip(
                        onClick = { onPick(item.first) },
                        label = { Text(item.first) },
                    )
                }
            }
        }
    }
}

/** 结果双 Tab：单曲 / 歌单（§13.4） */
@Composable
private fun SearchResults(
    tabIndex: Int,
    onTabChange: (Int) -> Unit,
    songs: ScreenState<List<app.meowsync.core.model.Track>>,
    playlists: ScreenState<List<NeteasePlaylistBrief>>,
    qqLoggedIn: Boolean,
    onRetry: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onPlayNext: (app.meowsync.core.model.Track) -> Unit,
    onAddToQueue: (app.meowsync.core.model.Track) -> Unit,
    onDownload: (app.meowsync.core.model.Track) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tabIndex) {
            Tab(
                selected = tabIndex == 0,
                onClick = { onTabChange(0) },
                text = { Text("单曲") },
            )
            Tab(
                selected = tabIndex == 1,
                onClick = { onTabChange(1) },
                text = { Text("歌单") },
            )
        }
        // TabRow 之下的列表区须 weight——fillMaxSize 会量满整列高度裁底
        Box(Modifier.weight(1f)) {
            when (tabIndex) {
                0 -> songs.Render(onRetry = onRetry) { list ->
                    if (list.isEmpty()) {
                        EmptyState(icon = Icons.Outlined.MusicNote, title = "没有找到相关歌曲")
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            itemsIndexed(list, key = { i, t -> "$i:${t.id}" }) { i, track ->
                                TrackRow(
                                    track = track,
                                    qqLoggedIn = qqLoggedIn,
                                    onClick = { onPlayAt(i) },
                                    trailing = {
                                        TrackMenuButton(
                                            onPlayNext = { onPlayNext(track) },
                                            onAddToQueue = { onAddToQueue(track) },
                                            onDownload = { onDownload(track) },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                else -> playlists.Render(onRetry = onRetry) { list ->
                    if (list.isEmpty()) {
                        EmptyState(icon = Icons.Outlined.MusicNote, title = "没有找到相关歌单")
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(list, key = { it.id }) { pl ->
                                PlaylistResultRow(
                                    playlist = pl,
                                    onClick = {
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
}

@Composable
private fun PlaylistResultRow(playlist: NeteasePlaylistBrief, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(
            url = remoteCoverThumb(playlist.coverImgUrl, 96),
            modifier = Modifier.size(52.dp),
            corner = 8.dp,
            contentDescription = null,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = playlist.name.ifBlank { "(未命名歌单)" },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    playlist.trackCount?.let { "$it 首" },
                    playlist.creator?.nickname?.takeIf { it.isNotBlank() }?.let { "by $it" },
                ).joinToString(" · ").ifBlank { "歌单" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
