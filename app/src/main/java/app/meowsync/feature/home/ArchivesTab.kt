package app.meowsync.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.ServerPlaylist
import app.meowsync.feature.playlist.PlaylistIdCodec
import app.meowsync.ui.adaptive.AdaptiveWidths
import app.meowsync.ui.adaptive.centeredSideInset
import app.meowsync.ui.components.CoverImage
import app.meowsync.ui.components.Render
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.remoteCoverThumb
import app.meowsync.ui.pixel.PixelButton
import app.meowsync.ui.pixel.PixelButtonSize
import app.meowsync.ui.pixel.PixelButtonVariant
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelEmptyState
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelListItem
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography

/**
 * §13.4/§6.5 archives tab：固定区块头「云端歌单」+「导入」`PixelButton(Small)`
 * （原 FAB 导入入口迁入，三态下恒可达）；`GET /playlists` 渲染为
 * `PixelListItem` 行（leading 封面块 + 歌单名 marquee + 曲数 caption +
 * trailing 已下载徽标/⋮ 菜单）。行点击 → `srv_<dbId>`；行尾菜单：刷新
 * （local_uploads 隐藏）/下载整单/删除（`pxError`）。导入对话框在 HomeScreen。
 */
@Composable
fun ArchivesTab(
    state: ScreenState<List<ServerPlaylist>>,
    downloadedCounts: Map<String, Int>,
    busy: Boolean = false,
    onImport: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onRetry: () -> Unit,
    onRefreshRow: (ServerPlaylist) -> Unit,
    onDeleteRow: (ServerPlaylist) -> Unit,
    onDownloadAll: (ServerPlaylist) -> Unit,
) {
    // rememberLazyListState = rememberSaveable 底座：tab 来回切不丢滚动位置
    val listState = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = centeredSideInset(maxWidth, AdaptiveWidths.List)
        Column(Modifier.fillMaxSize()) {
            HomeSectionHeader(
                title = "云端歌单",
                modifier = Modifier.padding(
                    start = 16.dp + side,
                    end = 8.dp + side,
                    top = 8.dp,
                    bottom = 4.dp,
                ),
            ) {
                PixelButton(
                    label = "导入",
                    onClick = onImport,
                    size = PixelButtonSize.Small,
                    variant = PixelButtonVariant.Outline,
                )
            }
            state.Render(onRetry = onRetry) { list ->
                if (list.isEmpty()) {
                    PixelEmptyState(
                        icon = PixelIcons.Archive,
                        title = "还没有云端歌单",
                        supporting = "点「导入」从网易云歌单 ID 导入",
                        actionLabel = "导入",
                        onAction = onImport,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = side),
                    ) {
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
                        item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
                    }
                }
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
    PixelListItem(
        headline = playlist.name.ifBlank { "(未命名歌单)" },
        supporting = listOfNotNull(
            "${playlist.trackCount} 首",
            if (isUploads) "上传资产" else null,
            playlist.creator?.nickname?.takeIf { it.isNotBlank() },
        ).joinToString(" · "),
        onClick = onClick,
        leading = {
            CoverImage(
                url = remoteCoverThumb(playlist.coverImgUrl, 104),
                modifier = Modifier.size(56.dp), // §6.4：与本地歌单行同尺寸
                steps = 2,
                contentDescription = null,
            )
        },
        trailing = {
            if (downloaded > 0) {
                DownloadedTag(downloaded)
                Spacer(Modifier.width(4.dp))
            }
            RowMenu(
                isUploads = isUploads,
                busy = busy,
                onRefresh = onRefresh,
                onDelete = onDelete,
                onDownloadAll = onDownloadAll,
            )
        },
    )
}

/** 行尾三点菜单：ghost `PixelIconButton` + `DropdownMenu` 行为壳（像素壳注入） */
@Composable
private fun RowMenu(
    isUploads: Boolean,
    busy: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        PixelIconButton(
            icon = PixelIcons.MoreVertical,
            onClick = { menuOpen = true },
            contentDescription = "更多",
            boxed = false,
        )
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            shape = PixelCornerShape(steps = 2, step = 2.dp),
            containerColor = PixelColors.pxSurfaceHi,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, PixelColors.pxBorder),
        ) {
            // local_uploads 伪单：刷新/删除均被服务端硬拒——不展示
            if (!isUploads) {
                DropdownMenuItem(
                    text = { PixelText("刷新", style = PixelTypography.body) },
                    onClick = { menuOpen = false; onRefresh() },
                    enabled = !busy,
                )
            }
            DropdownMenuItem(
                text = { PixelText("下载整单", style = PixelTypography.body) },
                onClick = { menuOpen = false; onDownloadAll() },
                enabled = !busy,
            )
            if (!isUploads) {
                DropdownMenuItem(
                    text = {
                        PixelText(
                            "删除",
                            style = PixelTypography.body,
                            color = PixelColors.pxError,
                        )
                    },
                    onClick = { menuOpen = false; onDelete() },
                    enabled = !busy,
                )
            }
        }
    }
}
