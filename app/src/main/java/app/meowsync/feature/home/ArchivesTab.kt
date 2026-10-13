package app.meowsync.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.ServerPlaylist
import app.meowsync.core.util.ServerProvenance
import app.meowsync.core.util.coverThumbUrl
import app.meowsync.core.util.provenance
import app.meowsync.core.util.refreshableByUpstream
import app.meowsync.feature.playlist.PlaylistIdCodec
import app.meowsync.ui.adaptive.AdaptiveWidths
import app.meowsync.ui.adaptive.centeredSideInset
import app.meowsync.ui.components.CoverImage
import app.meowsync.ui.components.LocalServerUrlStore
import app.meowsync.ui.components.Render
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.pixel.PixelButton
import app.meowsync.ui.pixel.PixelButtonSize
import app.meowsync.ui.pixel.PixelButtonVariant
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelDialog
import app.meowsync.ui.pixel.PixelEmptyState
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelListItem
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.pixelFrame

/**
 * §13.4/§6.5 archives tab：固定区块头「云端歌单」+「导入」`PixelButton(Small)`
 * （原 FAB 导入入口迁入，三态下恒可达）；`GET /playlists` 渲染为
 * `PixelListItem` 行（leading 封面块 + 歌单名 marquee + 曲数 caption +
 * trailing 出处徽标/已下载徽标/⋮ 菜单）。行点击 → `srv_<dbId>`；行尾菜单：
 * 「从网易云重新拉取」（仅 `refreshableByUpstream` 数字 nid 行）/「下载到本机」/
 * 「删除歌单」（uploads 伪单隐藏，`PixelDialog` 轻确认——srv_ 删除级联清
 * 服务器已下载文件）。下拉 = `onPullRefresh`（重拉 /playlists）。导入对话框在 HomeScreen。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivesTab(
    state: ScreenState<List<ServerPlaylist>>,
    downloadedCounts: Map<String, Int>,
    busy: Boolean = false,
    pullRefreshing: Boolean,
    onPullRefresh: () -> Unit,
    onImport: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onRetry: () -> Unit,
    onRefreshRow: (ServerPlaylist) -> Unit,
    onDeleteRow: (ServerPlaylist) -> Unit,
    onDownloadAll: (ServerPlaylist) -> Unit,
) {
    // rememberLazyListState = rememberSaveable 底座：tab 来回切不丢滚动位置
    val listState = rememberLazyListState()
    var pendingDelete by remember { mutableStateOf<ServerPlaylist?>(null) }
    val refreshState = rememberPullToRefreshState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = centeredSideInset(maxWidth, AdaptiveWidths.List)
        Column(Modifier.fillMaxSize()) {
            HomeSectionHeader(
                title = "云端歌单",
                caption = "服务端歌单 · 导入或随下载产生",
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
            PullToRefreshBox(
                isRefreshing = pullRefreshing,
                onRefresh = onPullRefresh,
                state = refreshState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                indicator = {
                    // 与 LibraryTab 同口径：PixelLoader 步进菊花（拉动中/刷新中可见）
                    if (pullRefreshing || refreshState.distanceFraction > 0f) {
                        PixelLoader(
                            style = PixelLoaderStyle.Spin,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }
                },
            ) {
                state.Render(onRetry = onRetry) { list ->
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = side),
                    ) {
                        if (list.isEmpty()) {
                            // 空态须作 item 落进 LazyColumn——PullToRefreshBox
                            // 下拉手势依赖可滚子项（同 LibraryTab 口径）
                            item(key = "empty") {
                                PixelEmptyState(
                                    icon = PixelIcons.Cloud,
                                    title = "还没有云端歌单",
                                    supporting = "保存在服务器的歌单 · 可导入网易云歌单，下载时也会自动建立镜像",
                                    actionLabel = "导入",
                                    onAction = onImport,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .fillParentMaxHeight(0.5f),
                                )
                            }
                        } else {
                            items(list, key = { it.id }) { p ->
                                ArchivesRow(
                                    playlist = p,
                                    downloaded = downloadedCounts[
                                        PlaylistIdCodec.encodeSrv(p.id),
                                    ] ?: 0,
                                    busy = busy,
                                    onClick = {
                                        onOpenPlaylist(PlaylistIdCodec.encodeSrv(p.id))
                                    },
                                    onRefresh = { onRefreshRow(p) },
                                    onDelete = { pendingDelete = p },
                                    onDownloadAll = { onDownloadAll(p) },
                                )
                            }
                        }
                        item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
                    }
                }
            }
        }
    }

    // srv_ 删除会级联清服务器已下载文件——轻确认（参照 DownloadsScreen 删除确认用法）
    pendingDelete?.let { p ->
        PixelDialog(
            title = "删除歌单",
            text = archivesDeleteDialogText(p),
            icon = PixelIcons.WarningDiamond,
            confirmLabel = "删除",
            onConfirm = { onDeleteRow(p); pendingDelete = null },
            dismissLabel = "取消",
            onDismiss = { pendingDelete = null },
        )
    }
}

/**
 * 删除确认正文（JVM 直测）：镜像行删的是服务器镜像与其已下载文件；
 * 其余（网易云导入/默认）删云端歌单本体及服务器对应已下载文件。
 */
internal fun archivesDeleteDialogText(p: ServerPlaylist): String =
    if (p.provenance() == ServerProvenance.Mirror) {
        "将删除服务器上的镜像及其已下载文件；本地歌单不受影响。"
    } else {
        "将删除云端歌单及服务器上对应的已下载文件。"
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
    PixelListItem(
        headline = playlist.name.ifBlank { "(未命名歌单)" },
        supporting = listOfNotNull(
            "${playlist.trackCount} 首",
            playlist.creator?.nickname?.takeIf { it.isNotBlank() },
        ).joinToString(" · "),
        onClick = onClick,
        leading = {
            CoverImage(
                // base 喂白名单图床 /img-proxy 包装（ytimg 等直连会裂图）
                url = coverThumbUrl(
                    playlist.coverImgUrl,
                    104,
                    LocalServerUrlStore.current?.currentHttpUrl(),
                ),
                modifier = Modifier.size(56.dp), // §6.4：与本地歌单行同尺寸
                steps = 2,
                contentDescription = null,
            )
        },
        trailing = {
            ProvenanceTag(playlist.provenance().tag)
            Spacer(Modifier.width(4.dp))
            if (downloaded > 0) {
                DownloadedTag(downloaded)
                Spacer(Modifier.width(4.dp))
            }
            RowMenu(
                playlist = playlist,
                busy = busy,
                onRefresh = onRefresh,
                onDelete = onDelete,
                onDownloadAll = onDownloadAll,
            )
        },
    )
}

/**
 * 行内出处徽标（网易云导入/镜像/上传资产/默认）：与 [DownloadedTag] 同像素
 * 框架（1dp 同色描边 + color@12% 底 + `caption` 字），信息色走 `pxInfo`。
 */
@Composable
private fun ProvenanceTag(tag: String) {
    val color = PixelColors.pxInfo
    Box(
        Modifier.pixelFrame(
            shape = PixelCornerShape(steps = 2, step = 1.dp),
            backgroundColor = color.copy(alpha = 0.12f),
            borderColor = color,
            borderWidth = 1.dp,
        ),
    ) {
        PixelText(
            text = tag,
            style = PixelTypography.caption,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

/** 行尾三点菜单：ghost `PixelIconButton` + `DropdownMenu` 行为壳（像素壳注入） */
@Composable
private fun RowMenu(
    playlist: ServerPlaylist,
    busy: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    // uploads 伪单：删除被服务端硬拒——不展示；「重新拉取」仅数字 nid 行（其余回 400）
    val isUploads = playlist.provenance() == ServerProvenance.Uploads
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
            if (playlist.refreshableByUpstream()) {
                DropdownMenuItem(
                    text = { PixelText("从网易云重新拉取", style = PixelTypography.body) },
                    onClick = { menuOpen = false; onRefresh() },
                    enabled = !busy,
                )
            }
            DropdownMenuItem(
                text = { PixelText("下载到本机", style = PixelTypography.body) },
                onClick = { menuOpen = false; onDownloadAll() },
                enabled = !busy,
            )
            if (!isUploads) {
                DropdownMenuItem(
                    text = {
                        PixelText(
                            "删除歌单",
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
