package app.meowsync.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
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
import app.meowsync.ui.pixel.PixelButton
import app.meowsync.ui.pixel.PixelButtonSize
import app.meowsync.ui.pixel.PixelButtonVariant
import app.meowsync.ui.pixel.PixelCard
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelListItem
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle
import app.meowsync.ui.pixel.PixelMarquee
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.pixelFrame

/** §6.4 歌单条目视图模式：列表 `PixelListItem` 行 / 网格 `PixelCard` 卡（Finamp view 切换） */
private enum class LibraryViewMode { List, Grid }

/**
 * §13.4/§6.4 library tab：「最近播放」横排（`PixelCard` 卡）→ 区块头「歌单库」
 * （右侧 grid/list 切换 `PixelIconButton`，rememberSaveable 本地态不落 VM）→
 * 歌单条目 → 「本地下载」伪单行。下拉触发 SyncRepository pull，指示器换
 * `PixelLoader` 步进菊花。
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
    onShowAllRecent: () -> Unit,
) {
    // rememberSaveable 底座：tab 来回切不丢滚动位置/视图模式（viewMode 本地态，不落 VM）
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    var viewMode by rememberSaveable { mutableStateOf(LibraryViewMode.List) }
    val refreshState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        state = refreshState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            // §6.3：下拉指示器换 PixelLoader 步进菊花（拉动中/刷新中可见）
            if (refreshing || refreshState.distanceFraction > 0f) {
                PixelLoader(
                    style = PixelLoaderStyle.Spin,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
        },
    ) {
        playlists.Render(onRetry = onRefresh) { list ->
            when (viewMode) {
                LibraryViewMode.List -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (recent.isNotEmpty()) {
                        item(key = "recent_header") {
                            HomeSectionHeader(
                                title = "最近播放",
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    end = 8.dp,
                                    top = 8.dp,
                                    bottom = 4.dp,
                                ),
                            ) {
                                PixelButton(
                                    label = "全部",
                                    onClick = onShowAllRecent,
                                    size = PixelButtonSize.Small,
                                    variant = PixelButtonVariant.Ghost,
                                )
                            }
                        }
                        item(key = "recent_row") {
                            RecentTracksRow(
                                recent = recent,
                                onPlay = onPlayRecent,
                                contentPadding = PaddingValues(horizontal = 16.dp),
                            )
                        }
                    }
                    item(key = "library_header") {
                        LibrarySectionHeader(
                            viewMode = viewMode,
                            onToggle = {
                                viewMode = if (viewMode == LibraryViewMode.Grid) {
                                    LibraryViewMode.List
                                } else {
                                    LibraryViewMode.Grid
                                }
                            },
                            modifier = Modifier.padding(
                                start = 16.dp,
                                end = 8.dp,
                                top = 8.dp,
                                bottom = 4.dp,
                            ),
                        )
                    }
                    if (list.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = PixelIcons.ListBox,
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
                    item(key = "downloads_stub") {
                        DownloadsStubRow(
                            downloadedTotal = downloadedTotal,
                            onClick = onOpenDownloads,
                        )
                    }
                    item(key = "bottom_space") { Spacer(Modifier.height(24.dp)) }
                }

                LibraryViewMode.Grid -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (recent.isNotEmpty()) {
                        item(key = "recent_header", span = { GridItemSpan(maxLineSpan) }) {
                            // 横向 inset 已由网格 contentPadding 提供
                            HomeSectionHeader(
                                title = "最近播放",
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            ) {
                                PixelButton(
                                    label = "全部",
                                    onClick = onShowAllRecent,
                                    size = PixelButtonSize.Small,
                                    variant = PixelButtonVariant.Ghost,
                                )
                            }
                        }
                        item(key = "recent_row", span = { GridItemSpan(maxLineSpan) }) {
                            RecentTracksRow(
                                recent = recent,
                                onPlay = onPlayRecent,
                                contentPadding = PaddingValues(0.dp),
                            )
                        }
                    }
                    item(key = "library_header", span = { GridItemSpan(maxLineSpan) }) {
                        LibrarySectionHeader(
                            viewMode = viewMode,
                            onToggle = {
                                viewMode = if (viewMode == LibraryViewMode.Grid) {
                                    LibraryViewMode.List
                                } else {
                                    LibraryViewMode.Grid
                                }
                            },
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                        )
                    }
                    if (list.isEmpty()) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                            EmptyState(
                                icon = PixelIcons.ListBox,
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
                            LibraryPlaylistCard(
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
                    // 「本地下载」伪单恒为 PixelListItem 行（§6.4），网格下跨满一行
                    item(key = "downloads_stub", span = { GridItemSpan(maxLineSpan) }) {
                        DownloadsStubRow(
                            downloadedTotal = downloadedTotal,
                            onClick = onOpenDownloads,
                        )
                    }
                }
            }
        }
    }
}

/** 「歌单库」区块头：标题 + 右侧 grid/list 切换（`PixelIcons.Grid2x2`/`BulletList`） */
@Composable
private fun LibrarySectionHeader(
    viewMode: LibraryViewMode,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HomeSectionHeader(title = "歌单库", modifier = modifier) {
        val toGrid = viewMode == LibraryViewMode.List
        PixelIconButton(
            icon = if (toGrid) PixelIcons.Grid2x2 else PixelIcons.BulletList,
            onClick = onToggle,
            contentDescription = if (toGrid) "切换为网格视图" else "切换为列表视图",
            boxed = false,
        )
    }
}

/** 「本地下载」伪单行（§6.4 `PixelListItem` + `PixelIcons.Download` 色块）→ downloads 路由 */
@Composable
private fun DownloadsStubRow(downloadedTotal: Int, onClick: () -> Unit) {
    PixelListItem(
        headline = "本地下载",
        supporting = if (downloadedTotal > 0) "已下载 $downloadedTotal 首" else "离线内容",
        marqueeHeadline = false,
        onClick = onClick,
        leading = {
            Box(
                Modifier
                    .size(56.dp) // §6.4：与歌单行 leading 封面块同尺寸
                    .pixelFrame(
                        shape = PixelCornerShape(steps = 2, step = 2.dp),
                        backgroundColor = PixelColors.pxPrimary.copy(alpha = 0.16f),
                        borderColor = PixelColors.pxPrimary,
                        borderWidth = 1.dp,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = PixelIcons.Download,
                    contentDescription = null,
                    tint = PixelColors.pxPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}

// 卡片文本行高钉死：`ー` 等缺字落系统 CJK 回退字体（不在 fusion_pixel cmap），
// 其字体度量 > lineHeight 时 Compose 行框无法收缩（Trim.Both 只裁内边距、对此无效，
// 真机实测卡片差 16px）。故 Trim.Both 仅归一正常字体行内边距，再叠加
// heightIn(min) 把标题/说明槽钉到最坏情况行高，所有卡片等高。
private val cardTitleStyle: TextStyle
    @Composable get() = PixelTypography.body.copy(
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        ),
    )
private val cardCaptionStyle: TextStyle
    @Composable get() = PixelTypography.caption.copy(
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        ),
    )

/** 「最近播放」横排卡（doc:meowsync-play-history 渲染；§6.4 每项 `PixelCard` 封面+caption） */
@Composable
private fun RecentTracksRow(
    recent: List<Track>,
    onPlay: (Int) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(recent, key = { i, t -> "$i:${t.id}" }) { i, track ->
            PixelCard(
                onClick = { onPlay(i) },
                elevated = true,
                modifier = Modifier.width(112.dp),
            ) {
                TrackCover(
                    track = track,
                    sizePx = 192,
                    modifier = Modifier
                        .padding(8.dp)
                        .fillMaxWidth()
                        .aspectRatio(1f),
                    steps = 3,
                    contentDescription = null,
                )
                PixelMarquee(
                    text = track.name,
                    style = cardTitleStyle,
                    // 回退字体最坏情况标题行框 ~25.1dp，槽位下限统一 26dp
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .heightIn(min = 26.dp)
                        .wrapContentHeight(Alignment.CenterVertically),
                )
                PixelText(
                    text = track.artistsText,
                    style = cardCaptionStyle,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // caption 回退撑高 ~18dp，下限 18dp 令普通/回退两种情况同槽高
                    modifier = Modifier
                        .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                        .heightIn(min = 18.dp)
                        .wrapContentHeight(Alignment.CenterVertically),
                )
            }
        }
    }
}

/**
 * 歌单列表行：`PixelListItem`（leading 48dp 像素封面，主行 marquee 歌单名，
 * 次行曲数/占位状态，trailing 「已下载 x」徽标）。
 * `fromIndexOnly` 占位行整行降透明度（与可用行视觉区分）。
 */
@Composable
private fun LibraryPlaylistRow(
    brief: LibraryPlaylistBrief,
    downloaded: Int,
    tombstoned: Boolean,
    onClick: () -> Unit,
) {
    PixelListItem(
        headline = brief.name.ifBlank { "(未命名歌单)" },
        supporting = if (brief.fromIndexOnly) {
            if (tombstoned) "已删除" else "同步中…"
        } else {
            "${brief.trackCount} 首"
        },
        modifier = Modifier.alpha(if (brief.fromIndexOnly) 0.55f else 1f),
        onClick = onClick,
        leading = {
            CoverImage(
                url = remoteCoverThumb(brief.coverImgUrl, 112),
                modifier = Modifier.size(56.dp), // §6.4：leading 56dp 封面块
                steps = 2,
                contentDescription = null,
            )
        },
        trailing = {
            if (downloaded > 0) DownloadedTag(downloaded)
        },
    )
}

/**
 * 歌单网格卡（Finamp `item_card.dart` 比例：方形封面 + 下两行文本）：
 * `PixelCard` elevated + 内嵌 `steps=3` 封面 + marquee 名 + 曲数 caption。
 */
@Composable
private fun LibraryPlaylistCard(
    brief: LibraryPlaylistBrief,
    downloaded: Int,
    tombstoned: Boolean,
    onClick: () -> Unit,
) {
    PixelCard(
        onClick = onClick,
        elevated = true,
        modifier = Modifier.fillMaxWidth(),
    ) {
        CoverImage(
            url = remoteCoverThumb(brief.coverImgUrl, 320),
            modifier = Modifier
                .padding(8.dp)
                .fillMaxWidth()
                .aspectRatio(1f),
            steps = 3,
            contentDescription = null,
        )
        PixelMarquee(
            text = brief.name.ifBlank { "(未命名歌单)" },
            // 同源行高修复：见 cardTitleStyle 上方注释（Trim.Both + heightIn 钉槽高）
            style = cardTitleStyle,
            color = if (brief.fromIndexOnly) PixelColors.pxTextDim else PixelColors.pxText,
            // 回退字体最坏情况标题行框 ~25.1dp，槽位下限统一 26dp
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .heightIn(min = 26.dp)
                .wrapContentHeight(Alignment.CenterVertically),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            // caption 区同钉 18dp 下限（含 DownloadedTag 时亦不超高）
            modifier = Modifier
                .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                .heightIn(min = 18.dp)
                .wrapContentHeight(Alignment.CenterVertically),
        ) {
            PixelText(
                text = if (brief.fromIndexOnly) {
                    if (tombstoned) "已删除" else "同步中…"
                } else {
                    "${brief.trackCount} 首"
                },
                style = cardCaptionStyle,
                color = PixelColors.pxTextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (downloaded > 0) {
                Spacer(Modifier.width(6.dp))
                DownloadedTag(downloaded)
            }
        }
    }
}
