package app.meowsync.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.ServerPlaylist
import app.meowsync.feature.playlist.PlaylistIdCodec
import app.meowsync.ui.components.CoverImage
import app.meowsync.ui.components.EmptyState
import app.meowsync.ui.components.Render
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.remoteCoverThumb

/**
 * §13.4 archives tab：`GET /playlists` 渲染（local_uploads 伪单排头）。行点击 →
 * `srv_<dbId>`；行尾菜单：刷新（local_uploads 隐藏）/下载整单/删除。
 * 导入入口是 HomeScreen 上的 FAB。
 */
@Composable
fun ArchivesTab(
    state: ScreenState<List<ServerPlaylist>>,
    downloadedCounts: Map<String, Int>,
    busy: Boolean = false,
    onOpenPlaylist: (String) -> Unit,
    onRetry: () -> Unit,
    onRefreshRow: (ServerPlaylist) -> Unit,
    onDeleteRow: (ServerPlaylist) -> Unit,
    onDownloadAll: (ServerPlaylist) -> Unit,
) {
    // rememberLazyListState = rememberSaveable 底座：tab 来回切不丢滚动位置
    val listState = rememberLazyListState()
    state.Render(onRetry = onRetry) { list ->
        if (list.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.Archive,
                title = "还没有服务端歌单",
                subtitle = "点右下角 + 从网易云歌单 ID 导入",
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(list, key = { it.id }) { p ->
                    ArchivesRow(
                        playlist = p,
                        downloaded = downloadedCounts[PlaylistIdCodec.encodeSrv(p.id)] ?: 0,
                        busy = busy,
                        onClick = { onOpenPlaylist(PlaylistIdCodec.encodeSrv(p.id)) },
                        onRefresh = { onRefreshRow(p) },
                        onDelete = { onDeleteRow(p) },
                        onDownloadAll = { onDownloadAll(p) },
                    )
                }
                item(key = "bottom_space") { Spacer(Modifier.height(96.dp)) }
            }
        }
    }
}

@Composable
private fun ArchivesRow(
    playlist: ServerPlaylist,
    downloaded: Int,
    busy: Boolean,
    onClick: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    val isUploads = playlist.neteasePlaylistId == "local_uploads"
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = listOfNotNull(
                        "${playlist.trackCount} 首",
                        if (isUploads) "上传资产" else null,
                        playlist.creator?.nickname?.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (downloaded > 0) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        Text(
                            text = "已下载 $downloaded",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
        var menuOpen by remember { mutableStateOf(false) }
        IconButton(onClick = { menuOpen = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "更多")
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            // local_uploads 伪单：刷新/删除均被服务端硬拒——不展示
            if (!isUploads) {
                DropdownMenuItem(
                    text = { Text("刷新") },
                    onClick = { menuOpen = false; onRefresh() },
                    enabled = !busy,
                )
            }
            DropdownMenuItem(
                text = { Text("下载整单") },
                onClick = { menuOpen = false; onDownloadAll() },
                enabled = !busy,
            )
            if (!isUploads) {
                DropdownMenuItem(
                    text = { Text("删除") },
                    onClick = { menuOpen = false; onDelete() },
                    enabled = !busy,
                )
            }
        }
    }
}
