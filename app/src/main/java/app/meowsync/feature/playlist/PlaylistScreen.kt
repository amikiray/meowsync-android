package app.meowsync.feature.playlist

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.meowsync.ui.components.CoverImage
import app.meowsync.ui.components.EmptyState
import app.meowsync.ui.components.Render
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.TrackMenuButton
import app.meowsync.ui.components.TrackRow
import app.meowsync.ui.components.remoteCoverThumb
import app.meowsync.feature.playlist.PlaylistIdCodec.Scope

/**
 * §13.4 `playlist/{id}` 详情屏：头部封面+标题+「播放/乱序播放/下载」按钮行；
 * 曲目 LazyColumn（keyed by index+id，千曲虚拟化渲染）；行点击 → playQueue。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    onBack: () -> Unit,
    viewModel: PlaylistViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val qqLoggedIn by viewModel.qqLoggedIn.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.close.collect { onBack() }
    }

    val title = (state as? ScreenState.Ready)?.data?.title ?: "歌单"
    val scope = (state as? ScreenState.Ready)?.data?.scope
    // local_uploads 伪单：刷新/删除均被服务端硬拒——整组菜单直接不挂
    val isUploads = (state as? ScreenState.Ready)?.data?.isUploadsPlaylist == true

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if ((scope == Scope.SRV || scope == Scope.LIB) && !isUploads) {
                        var menuOpen by remember { mutableStateOf(false) }
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "更多")
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            if (scope == Scope.SRV) {
                                DropdownMenuItem(
                                    text = { Text("刷新歌单") },
                                    onClick = { menuOpen = false; viewModel.refreshServer() },
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(if (scope == Scope.LIB) "从曲库移除" else "删除歌单")
                                },
                                onClick = { menuOpen = false; viewModel.deletePlaylist() },
                            )
                        }
                    }
                },
                windowInsets = WindowInsets(),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.Render(onRetry = viewModel::reload) { detail ->
                LazyColumn(Modifier.fillMaxSize()) {
                    item(key = "header") {
                        PlaylistHeader(
                            detail = detail,
                            onPlayAll = viewModel::playAll,
                            onPlayShuffled = viewModel::playShuffled,
                            onDownloadAll = viewModel::downloadAll,
                        )
                    }
                    if (detail.tracks.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = Icons.Outlined.LibraryMusic,
                                title = "歌单为空",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(240.dp),
                            )
                        }
                    } else {
                        // §13.4 keyed by index+id——同曲多入列不撞 key
                        itemsIndexed(
                            items = detail.tracks,
                            key = { i, t -> "$i:${t.id}" },
                        ) { i, track ->
                            TrackRow(
                                track = track,
                                index = i + 1,
                                qqLoggedIn = qqLoggedIn,
                                onClick = { viewModel.playAt(i) },
                                trailing = {
                                    TrackMenuButton(
                                        onPlayNext = { viewModel.addNext(track) },
                                        onAddToQueue = { viewModel.addToQueue(track) },
                                        onDownload = { viewModel.downloadTrack(track) },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** §13.4 头部：封面大图 + 标题/副行 + 播放/乱序/下载按钮行 */
@Composable
private fun PlaylistHeader(
    detail: PlaylistDetail,
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverImage(
                url = remoteCoverThumb(detail.coverImgUrl, 300),
                modifier = Modifier.size(96.dp),
                corner = 10.dp,
                contentDescription = detail.title,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = detail.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                detail.subtitle?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        detail.description?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row {
            Button(onClick = onPlayAll, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("播放")
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onPlayShuffled, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("乱序")
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onDownloadAll, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("下载")
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
