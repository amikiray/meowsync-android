package io.github.aimkiray.meowsync.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.feature.playlist.isEditablePlaylistId
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.LocalWindowWidthClass
import io.github.aimkiray.meowsync.ui.adaptive.WindowWidthClass
import io.github.aimkiray.meowsync.ui.adaptive.centeredContentPadding
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.ErrorState
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.TrackCover
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelCard
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelMenuItem
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/** §6.4 歌单条目视图模式：列表 `PixelListItem` 行 / 网格 `PixelCard` 卡（Finamp view 切换） */
private enum class LibraryViewMode { List, Grid }

/**
 * §13.4/§6.4 library tab：「最近播放」横排（`PixelCard` 卡）→ 区块头「我的歌单」
 * （右侧 grid/list 切换 `PixelIconButton`，rememberSaveable 本地态不落 VM）→
 * 歌单条目。下拉触发 SyncRepository pull，指示器换 `PixelLoader` 步进菊花。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryTab(
    playlists: ScreenState<List<LibraryPlaylistBrief>>,
    recent: List<Track>,
    downloadedCounts: Map<String, Int>,
    tombstonedIds: Set<String> = emptySet(),
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onPlayRecent: (Int) -> Unit,
    onShowAllRecent: () -> Unit,
    onCreatePlaylist: (() -> Unit)? = null,
    onEditPlaylist: ((LibraryPlaylistBrief) -> Unit)? = null,
    onDeletePlaylist: ((LibraryPlaylistBrief) -> Unit)? = null,
    onMovePlaylist: ((LibraryPlaylistBrief, Int) -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
) {
    // rememberSaveable 底座：tab 来回切不丢滚动位置/视图模式（viewMode 本地态，不落 VM）
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    var viewMode by rememberSaveable { mutableStateOf(LibraryViewMode.List) }
    val effectiveViewMode = viewMode
    val showViewToggle = true
    val refreshState = rememberPullToRefreshState()
    val recentCardWidth = if (LocalWindowWidthClass.current == WindowWidthClass.Compact) 112.dp else 128.dp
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
        // Loading/Error 态同样落 LazyColumn 可滚子项——PullToRefreshBox 下拉
        // 手势依赖可滚子项，异常态也要可下拉触发 onRefresh 恢复；三态共用
        // listState + 居中 contentPadding（对齐 Ready 单列口径，切态不丢滚动位）
        BoxWithConstraints(Modifier.fillMaxSize()) {
        val listContentPadding = centeredContentPadding(maxWidth, AdaptiveWidths.List)
        when (val s = playlists) {
            ScreenState.Loading -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = listContentPadding,
            ) {
                header?.let { slot ->
                    item(key = "ipod_home_chooser") { slot() }
                }
                item(key = "loading") { LoadingBox(Modifier.fillParentMaxSize()) }
            }
            is ScreenState.Error -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = listContentPadding,
            ) {
                header?.let { slot ->
                    item(key = "ipod_home_chooser") { slot() }
                }
                item(key = "error") {
                    ErrorState(
                        message = s.message,
                        onRetry = if (s.retryable) onRefresh else null,
                        modifier = Modifier.fillParentMaxSize(),
                    )
                }
            }
            is ScreenState.Ready -> {
                val list = s.data
                val movableIds = remember(list) {
                    list.filterNot { it.fromIndexOnly }.map { it.playlistId }
                }
                when (effectiveViewMode) {
                LibraryViewMode.List -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = listContentPadding,
                ) {
                        header?.let { slot ->
                            item(key = "ipod_home_chooser") { slot() }
                        }
                        val libraryHeader: @Composable () -> Unit = {
                            LibrarySectionHeader(
                                viewMode = effectiveViewMode,
                                showViewToggle = showViewToggle,
                                onToggle = {
                                    viewMode = if (viewMode == LibraryViewMode.Grid) {
                                        LibraryViewMode.List
                                    } else {
                                        LibraryViewMode.Grid
                                    }
                                },
                                onCreatePlaylist = onCreatePlaylist,
                                modifier = Modifier.padding(
                                    start = 12.dp,
                                    end = 12.dp,
                                    top = 8.dp,
                                    bottom = 4.dp,
                                ),
                            )
                        }
                        if (list.isEmpty()) {
                            item(key = "library_header") { libraryHeader() }
                            item(key = "empty") {
                                // S-02：空态补动作出口——复用「同步我的歌单」同一路径
                                EmptyState(
                                    icon = PixelIcons.Heart,
                                    title = "还没有我的歌单",
                                    // v5 §0#2：删 fillParentMaxHeight 分数锁高
                                    // （锁死高度把「立即同步」压成细缝）——
                                    // 网格分支同款 heightIn(min) 自然高；
                                    // v6 E-1：随空态收紧下限 200→140（纯保底）
                                    subtitle = "Web 端收藏的歌单会同步到这里",
                                    actionLabel = "立即同步",
                                    onAction = onRefresh,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                                )
                            }
                        }
                        if (recent.isNotEmpty()) {
                            item(key = "recent_header") {
                                HomeSectionHeader(
                                    title = "最近播放",
                                    modifier = Modifier.padding(
                                        start = 12.dp,
                                        end = 12.dp,
                                        top = 8.dp,
                                        bottom = 4.dp,
                                    ),
                                ) {
                                    PixelButton(
                                        label = "全部",
                                        onClick = onShowAllRecent,
                                        size = PixelButtonSize.Small,
                                        variant = PixelButtonVariant.Ghost,
                                        // 右移 Small 档 12dp 内边距——文字右缘对齐节头内容右缘
                                        modifier = Modifier.offset(x = 12.dp),
                                    )
                                }
                            }
                            item(key = "recent_row") {
                                RecentTracksRow(
                                    recent = recent,
                                    onPlay = onPlayRecent,
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                    cardWidth = recentCardWidth,
                                )
                            }
                        }
                        if (list.isNotEmpty()) {
                            item(key = "library_header") { libraryHeader() }
                            items(
                                items = list,
                                key = { it.playlistId },
                            ) { brief ->
                                val pos = movableIds.indexOf(brief.playlistId)
                                LibraryPlaylistRow(
                                    brief = brief,
                                    downloaded = downloadedCounts[
                                        PlaylistIdCodec.encodeLib(brief.playlistId),
                                    ] ?: 0,
                                    tombstoned = brief.playlistId in tombstonedIds,
                                    canMoveUp = pos > 0,
                                    canMoveDown = pos in 0 until movableIds.lastIndex,
                                    onClick = {
                                        onOpenPlaylist(PlaylistIdCodec.encodeLib(brief.playlistId))
                                    },
                                    onEdit = onEditPlaylist?.let { cb -> { cb(brief) } },
                                    onDelete = onDeletePlaylist?.let { cb -> { cb(brief) } },
                                    onMove = onMovePlaylist?.let { cb -> { dir -> cb(brief, dir) } },
                                )
                            }
                        }
                        item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
                    }

                LibraryViewMode.Grid -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 150.dp),
                        state = gridState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = centeredContentPadding(
                            maxWidth,
                            AdaptiveWidths.List,
                            horizontal = 12.dp,
                            bottom = 8.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        header?.let { slot ->
                            item(key = "ipod_home_chooser", span = { GridItemSpan(maxLineSpan) }) {
                                slot()
                            }
                        }
                        // v6 E-1：同列表分支——空库时歌单节头+空态上移「最近播放」之前，
                        // 所有 item 的 span={GridItemSpan(maxLineSpan)} 属性随行不变
                        val libraryHeader: @Composable () -> Unit = {
                            LibrarySectionHeader(
                                viewMode = effectiveViewMode,
                                showViewToggle = showViewToggle,
                                onToggle = {
                                    viewMode = if (viewMode == LibraryViewMode.Grid) {
                                        LibraryViewMode.List
                                    } else {
                                        LibraryViewMode.Grid
                                    }
                                },
                                onCreatePlaylist = onCreatePlaylist,
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            )
                        }
                        if (list.isEmpty()) {
                            item(key = "library_header", span = { GridItemSpan(maxLineSpan) }) {
                                libraryHeader()
                            }
                            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                EmptyState(
                                    icon = PixelIcons.Heart,
                                    title = "还没有我的歌单",
                                    subtitle = "Web 端收藏的歌单会同步到这里",
                                    actionLabel = "立即同步",
                                    onAction = onRefresh,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                                )
                            }
                        }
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
                                        // 右移 Small 档 12dp 内边距——文字右缘对齐节头内容右缘
                                        modifier = Modifier.offset(x = 12.dp),
                                    )
                                }
                            }
                            item(key = "recent_row", span = { GridItemSpan(maxLineSpan) }) {
                                RecentTracksRow(
                                    recent = recent,
                                    onPlay = onPlayRecent,
                                    contentPadding = PaddingValues(0.dp),
                                    cardWidth = recentCardWidth,
                                )
                            }
                        }
                        if (list.isNotEmpty()) {
                            item(key = "library_header", span = { GridItemSpan(maxLineSpan) }) {
                                libraryHeader()
                            }
                            items(
                                items = list,
                                key = { it.playlistId },
                            ) { brief ->
                                val pos = movableIds.indexOf(brief.playlistId)
                                LibraryPlaylistCard(
                                    brief = brief,
                                    downloaded = downloadedCounts[
                                        PlaylistIdCodec.encodeLib(brief.playlistId),
                                    ] ?: 0,
                                    tombstoned = brief.playlistId in tombstonedIds,
                                    canMoveUp = pos > 0,
                                    canMoveDown = pos in 0 until movableIds.lastIndex,
                                    onClick = {
                                        onOpenPlaylist(PlaylistIdCodec.encodeLib(brief.playlistId))
                                    },
                                    onEdit = onEditPlaylist?.let { cb -> { cb(brief) } },
                                    onDelete = onDeletePlaylist?.let { cb -> { cb(brief) } },
                                    onMove = onMovePlaylist?.let { cb -> { dir -> cb(brief, dir) } },
                                )
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

/** 「我的歌单」区块头：标题 + 右侧「新建」与 grid/list 切换 */
@Composable
private fun LibrarySectionHeader(
    viewMode: LibraryViewMode,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    showViewToggle: Boolean = true,
    onCreatePlaylist: (() -> Unit)? = null,
) {
    HomeSectionHeader(
        title = "我的歌单",
        caption = "Web 端歌单库 · 下拉同步",
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (onCreatePlaylist != null) {
                PixelButton(
                    label = "新建",
                    onClick = onCreatePlaylist,
                    size = PixelButtonSize.Small,
                    variant = PixelButtonVariant.Outline,
                    icon = PixelIcons.Plus,
                )
            }
            if (showViewToggle) {
                val toGrid = viewMode == LibraryViewMode.List
                PixelIconButton(
                    icon = if (toGrid) PixelIcons.Grid2x2 else PixelIcons.BulletList,
                    onClick = onToggle,
                    contentDescription = if (toGrid) "切换为网格视图" else "切换为列表视图",
                    // 右移其内 14dp 空白边（48 盒内 20 图标居中）——图标右缘对齐
                    // 节头 12dp 内容右缘，与标题左间距相同；透明盒越界不可见
                    modifier = Modifier.offset(x = 14.dp),
                    boxed = false,
                )
            }
        }
    }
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
    cardWidth: Dp,
) {
    LazyRow(
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(recent, key = { i, t -> "$i:${t.id}" }) { i, track ->
            PixelCard(
                onClick = { onPlay(i) },
                elevated = true,
                modifier = Modifier.width(cardWidth),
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
 * `fromIndexOnly` 占位行整行降透明度且不可点（已删除/同步中幽灵行无详情可跳）。
 */
@Composable
private fun LibraryPlaylistRow(
    brief: LibraryPlaylistBrief,
    downloaded: Int,
    tombstoned: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onMove: ((Int) -> Unit)?,
) {
    PixelListItem(
        headline = brief.name.ifBlank { "(未命名歌单)" },
        supporting = if (brief.fromIndexOnly) {
            if (tombstoned) "已删除" else "同步中…"
        } else {
            "${brief.trackCount} 首"
        },
        modifier = Modifier.alpha(if (brief.fromIndexOnly) 0.55f else 1f),
        onClick = if (brief.fromIndexOnly) null else onClick,
        leading = {
            CoverImage(
                // base 喂白名单图床 /img-proxy 包装（ytimg 等直连会裂图）
                url = coverThumbUrl(
                    brief.coverImgUrl,
                    112,
                    LocalServerUrlProvider.current,
                ),
                modifier = Modifier.size(56.dp), // §6.4：leading 56dp 封面块
                steps = 2,
                contentDescription = null,
            )
        },
        trailing = {
            if (downloaded > 0) {
                DownloadedTag(downloaded)
                Spacer(Modifier.width(4.dp))
            }
            if (!brief.fromIndexOnly) {
                LibraryRowMenu(
                    playlistId = brief.playlistId,
                    canMoveUp = canMoveUp,
                    canMoveDown = canMoveDown,
                    onEdit = onEdit,
                    onDelete = onDelete,
                    onMove = onMove,
                )
            }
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
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onMove: ((Int) -> Unit)?,
) {
    PixelCard(
        // fromIndexOnly 幽灵行不可点（同列表行口径）
        onClick = if (brief.fromIndexOnly) null else onClick,
        elevated = true,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (brief.fromIndexOnly) 0.55f else 1f),
    ) {
        CoverImage(
            // base 喂白名单图床 /img-proxy 包装（ytimg 等直连会裂图）
            url = coverThumbUrl(
                brief.coverImgUrl,
                320,
                LocalServerUrlProvider.current,
            ),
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
                .padding(start = 8.dp, end = 4.dp, bottom = 6.dp)
                .heightIn(min = 28.dp)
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
                modifier = Modifier.weight(1f),
            )
            if (downloaded > 0) {
                Spacer(Modifier.width(4.dp))
                DownloadedTag(downloaded)
            }
            if (!brief.fromIndexOnly) {
                LibraryRowMenu(
                    playlistId = brief.playlistId,
                    canMoveUp = canMoveUp,
                    canMoveDown = canMoveDown,
                    onEdit = onEdit,
                    onDelete = onDelete,
                    onMove = onMove,
                )
            }
        }
    }
}

@Composable
private fun LibraryRowMenu(
    playlistId: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onMove: ((Int) -> Unit)?,
) {
    val editable = onEdit != null && isEditablePlaylistId(playlistId)
    val hasAny = editable || (onMove != null && (canMoveUp || canMoveDown)) || onDelete != null
    if (!hasAny) return
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        PixelIconButton(
            icon = PixelIcons.MoreVertical,
            onClick = { menuOpen = true },
            contentDescription = "歌单操作",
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
            if (editable) {
                PixelMenuItem(
                    text = "编辑歌单",
                    onClick = { menuOpen = false; onEdit?.invoke() },
                )
            }
            if (onMove != null && canMoveUp) {
                PixelMenuItem(
                    text = "上移",
                    onClick = { menuOpen = false; onMove(-1) },
                )
            }
            if (onMove != null && canMoveDown) {
                PixelMenuItem(
                    text = "下移",
                    onClick = { menuOpen = false; onMove(1) },
                )
            }
            if (onMove != null && canMoveUp) {
                PixelMenuItem(
                    text = "置顶",
                    onClick = { menuOpen = false; onMove(Int.MIN_VALUE) },
                )
            }
            if (onDelete != null) {
                PixelMenuItem(
                    text = "从曲库移除",
                    color = PixelColors.pxError,
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
    }
}
