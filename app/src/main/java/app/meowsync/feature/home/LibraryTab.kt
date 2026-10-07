package app.meowsync.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.meowsync.core.data.LibraryPlaylistBrief
import app.meowsync.core.model.Track
import app.meowsync.feature.playlist.PlaylistIdCodec
import app.meowsync.ui.components.CoverImage
import app.meowsync.ui.components.EmptyState
import app.meowsync.ui.components.Render
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.TrackCover
import app.meowsync.ui.components.remoteCoverThumb

/**
 * §13.4 library tab：顶部「最近播放」横排 + 「本地下载」伪单 + 同步歌单列表
 *（封面/名/trackCount/「已下载 x」徽标）；下拉触发 SyncRepository pull。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryTab(
    playlists: ScreenState<List<LibraryPlaylistBrief>>,
    recent: List<Track>,
    downloadedCounts: Map<String, Int>,
    downloadedTotal: Int,
    tombstonedIds: Set<String> = emptySet(),
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenDownloads: () -> Unit,
    onPlayRecent: (Int) -> Unit,
) {
    // rememberLazyListState = rememberSaveable 底座：tab 来回切不丢滚动位置
    val listState = rememberLazyListState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        playlists.Render(onRetry = onRefresh) { list ->
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                item(key = "downloads_stub") {
                    DownloadsStubRow(downloadedTotal = downloadedTotal, onClick = onOpenDownloads)
                }
                if (recent.isNotEmpty()) {
                    item(key = "recent_header") {
                        Text(
                            text = "最近播放",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    item(key = "recent_row") {
                        RecentTracksRow(recent = recent, onPlay = onPlayRecent)
                    }
                }
                if (list.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            icon = Icons.Outlined.LibraryMusic,
                            title = "还没有同步的歌单",
                            subtitle = "在 Web 端收藏/创建歌单后下拉同步",
                            modifier = Modifier.fillMaxWidth().height(280.dp),
                        )
                    }
                } else {
                    items(
                        items = list,
                        key = { it.playlistId },
                    ) { brief ->
                        LibraryPlaylistRow(
                            brief = brief,
                            downloaded = downloadedCounts[
                                PlaylistIdCodec.encodeLib(brief.playlistId),
                            ] ?: 0,
                            tombstoned = brief.playlistId in tombstonedIds,
                            onClick = {
                                onOpenPlaylist(PlaylistIdCodec.encodeLib(brief.playlistId))
                            },
                        )
                    }
                }
                item(key = "bottom_space") { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

/** 「本地下载」伪单行（§13.1 library 含下载伪单）→ downloads 路由 */
@Composable
private fun DownloadsStubRow(downloadedTotal: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.size(52.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(14.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("本地下载", style = MaterialTheme.typography.bodyLarge)
            Text(
                text = if (downloadedTotal > 0) "已下载 $downloadedTotal 首" else "离线内容",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 「最近播放」横排卡（doc:meowsync-play-history 渲染） */
@Composable
private fun RecentTracksRow(recent: List<Track>, onPlay: (Int) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(recent, key = { i, t -> "$i:${t.id}" }) { i, track ->
            Column(
                modifier = Modifier
                    .width(112.dp)
                    .clickable { onPlay(i) },
            ) {
                TrackCover(
                    track = track,
                    sizePx = 192,
                    modifier = Modifier.size(112.dp),
                    corner = 8.dp,
                    contentDescription = null,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = track.name,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artistsText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 歌单行：封面 + 名 + trackCount/占位状态 + 「已下载 x」徽标 */
@Composable
private fun LibraryPlaylistRow(
    brief: LibraryPlaylistBrief,
    downloaded: Int,
    tombstoned: Boolean,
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
            url = remoteCoverThumb(brief.coverImgUrl, 96),
            modifier = Modifier.size(52.dp),
            corner = 8.dp,
            contentDescription = null,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = brief.name.ifBlank { "(未命名歌单)" },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // 占位行降透明度：index 有登记但行未到/已删，与可用行视觉区分
                color = if (brief.fromIndexOnly) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (brief.fromIndexOnly) {
                        if (tombstoned) "已删除" else "同步中…"
                    } else {
                        "${brief.trackCount} 首"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    }
}
