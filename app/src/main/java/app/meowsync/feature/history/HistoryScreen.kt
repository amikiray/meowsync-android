package app.meowsync.feature.history

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.meowsync.ui.components.CoverImage
import app.meowsync.ui.components.EmptyState
import app.meowsync.ui.components.TrackMenuButton
import app.meowsync.ui.components.TrackRow
import app.meowsync.ui.components.remoteCoverThumb

/**
 * §13.4 history 屏：两个列表——「最近歌单」(`doc:meowsync-playlist-history`)
 * + 「最近曲目」(`doc:meowsync-play-history`)，均来自 `synced_kv` 直通。
 * 歌单行跳 `playlist/lib_<id>`；曲行点击 = 整条历史成队播放。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    viewModel: HistoryViewModel = hiltViewModel(),
) {
    val tracks by viewModel.recentTracks.collectAsStateWithLifecycle()
    val playlists by viewModel.recentPlaylists.collectAsStateWithLifecycle()
    val qqLoggedIn by viewModel.qqLoggedIn.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.openPlaylist.collect { onOpenPlaylist(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("播放历史") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                windowInsets = WindowInsets(),
            )
        },
    ) { padding ->
        if (tracks.isEmpty() && playlists.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.History,
                title = "还没有播放历史",
                subtitle = "在 Web 端或本端播放后同步到这里",
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                if (playlists.isNotEmpty()) {
                    item(key = "pl_header") {
                        SectionHeader("最近歌单")
                    }
                    itemsIndexed(
                        playlists,
                        key = { i, p -> "pl_$i:${p.id}" },
                    ) { _, entry ->
                        PlaylistHistoryRow(
                            entry = entry,
                            onClick = { viewModel.openPlaylistEntry(entry.id) },
                        )
                    }
                }
                if (tracks.isNotEmpty()) {
                    item(key = "track_header") {
                        SectionHeader("最近曲目")
                    }
                    itemsIndexed(
                        tracks,
                        key = { i, t -> "tr_$i:${t.id}" },
                    ) { i, track ->
                        TrackRow(
                            track = track,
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
                item(key = "bottom_space") { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun PlaylistHistoryRow(
    entry: HistoryDocCodec.PlaylistEntry,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(
            url = remoteCoverThumb(entry.coverImgUrl, 96),
            modifier = Modifier.size(48.dp),
            corner = 8.dp,
            contentDescription = null,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.name.ifBlank { "(未命名歌单)" },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entry.trackCount?.let { "$it 首" } ?: "歌单",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.QueueMusic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
