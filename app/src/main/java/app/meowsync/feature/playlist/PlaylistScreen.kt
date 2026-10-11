package app.meowsync.feature.playlist

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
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
import app.meowsync.ui.pixel.PixelButton
import app.meowsync.ui.pixel.PixelButtonSize
import app.meowsync.ui.pixel.PixelButtonVariant
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelDivider
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle
import app.meowsync.ui.pixel.PixelMarquee
import app.meowsync.ui.pixel.PixelSnackbarHost
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTopBar
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.pixelShadow

/**
 * §13.4/§6.6 `playlist/{id}` 详情屏：`PixelTopBar`（D-9 空 insets 约定内建于
 * 组件）+ 头部专辑块（像素封面大图 + marquee 歌单名 + meta + 播放/乱序/下载
 * `PixelButton` 行，对齐 Finamp `album_screen_content_flexible_space_bar.dart`
 * 的 cover → name/meta → action row → tracks 结构）；
 * 曲目 LazyColumn（keyed by index+id，千曲虚拟化渲染）；行点击 → playQueue；
 * §6.6 `PullToRefreshBox` 下拉触发 `viewModel.reload()`，指示器同 §6.3
 * `PixelLoader(Spin)` 步进菊花口径。
 *
 * W4 像素换皮：顶部菜单仍挂 `DropdownMenu` 行为壳（切角/`pxSurfaceHi` 底/
 * `pxBorder` 描边注入，同 `TrackMenuButton` 口径），ViewModel 调用零改动。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    onBack: () -> Unit,
    viewModel: PlaylistViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.close.collect { onBack() }
    }

    // §6.6 下拉刷新指示态：reload 终态（Ready/Error）到达即收口——
    // srv_/nc_ 经 Loading 翻转、lib_ 重演有新发射时都走这里
    var refreshing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state !is ScreenState.Loading) refreshing = false
    }

    val title = (state as? ScreenState.Ready)?.data?.title ?: "歌单"
    val scope = (state as? ScreenState.Ready)?.data?.scope
    // local_uploads 伪单：刷新/删除均被服务端硬拒——整组菜单直接不挂
    val isUploads = (state as? ScreenState.Ready)?.data?.isUploadsPlaylist == true

    Scaffold(
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
        topBar = {
            PixelTopBar(
                title = title,
                onNavigation = onBack,
                actions = {
                    if ((scope == PlaylistIdCodec.Scope.SRV ||
                            scope == PlaylistIdCodec.Scope.LIB) && !isUploads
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
                                if (scope == PlaylistIdCodec.Scope.SRV) {
                                    DropdownMenuItem(
                                        text = {
                                            PixelText("刷新歌单", style = PixelTypography.body)
                                        },
                                        onClick = {
                                            menuOpen = false
                                            viewModel.refreshServer()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = {
                                        PixelText(
                                            text = if (scope == PlaylistIdCodec.Scope.LIB) {
                                                "从曲库移除"
                                            } else {
                                                "删除歌单"
                                            },
                                            style = PixelTypography.body,
                                            color = PixelColors.pxError,
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        viewModel.deletePlaylist()
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.Render(onRetry = viewModel::reload) { detail ->
                // §6.6 PullToRefreshBox 仅包已加载曲目区——error/empty 由 Render 三态自持
                val refreshState = rememberPullToRefreshState()
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = {
                        viewModel.reload()
                        // srv_/nc_ reload 同步翻 ScreenState.Loading（loadJob 起跳即写），
                        // 指示态挂到终态由 LaunchedEffect(state) 清；lib_/早退路径不翻
                        // Loading（Room 重演等值去重可零发射）——同步仍在终态即刻收口，
                        // 指示器不挂死
                        refreshing = viewModel.state.value is ScreenState.Loading
                    },
                    state = refreshState,
                    modifier = Modifier.fillMaxSize(),
                    indicator = {
                        // §6.3 同款：拉动中/刷新中 PixelLoader 步进菊花
                        if (refreshing || refreshState.distanceFraction > 0f) {
                            PixelLoader(
                                style = PixelLoaderStyle.Spin,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                    },
                ) {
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
                                    icon = PixelIcons.ListBox,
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
                                    // 同 id 多入列 → 同 id 行都亮（Finamp 同语义）
                                    isCurrent = track.id == queue.current?.track?.id,
                                    isPlaying = isPlaying,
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
}

/**
 * §6.6 头部（Finamp `album_screen` 骨架）：大封面块置顶（`FilterQuality.None`
 * 马赛克放大 + `steps=3` 大切角 + 4dp 硬投影）→ marquee 歌单名 `title` →
 * meta `bodySm` → `PixelButton(Medium)` 操作行；小屏（372×428 外屏）封面缩 120dp。
 */
@Composable
private fun PlaylistHeader(
    detail: PlaylistDetail,
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    // §6.6 小屏收缩：视口高判定同 LoginScreen（LocalWindowInfo.containerSize）
    val compact = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    } < 500.dp
    val coverSize = if (compact) 120.dp else 160.dp
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CoverImage(
                    url = remoteCoverThumb(detail.coverImgUrl, 300),
                    modifier = Modifier
                        .size(coverSize)
                        .pixelShadow(
                            offset = 4.dp,
                            color = PixelColors.pxShadow,
                            shape = PixelCornerShape(steps = 3, step = 2.dp),
                        ),
                    steps = 3,
                    contentDescription = detail.title,
                )
            }
            Spacer(Modifier.height(12.dp))
            PixelMarquee(
                text = detail.title,
                style = PixelTypography.title,
                color = PixelColors.pxText,
                modifier = Modifier.fillMaxWidth(),
            )
            detail.subtitle?.let {
                Spacer(Modifier.height(4.dp))
                PixelText(
                    text = it,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            detail.description?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(6.dp))
                PixelText(
                    text = it,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row {
                PixelButton(
                    label = "播放",
                    onClick = onPlayAll,
                    modifier = Modifier.weight(1f),
                    size = PixelButtonSize.Medium,
                    variant = PixelButtonVariant.Filled,
                    icon = PixelIcons.Play,
                    flat = true,
                )
                Spacer(Modifier.width(8.dp))
                PixelButton(
                    label = "乱序",
                    onClick = onPlayShuffled,
                    modifier = Modifier.weight(1f),
                    size = PixelButtonSize.Medium,
                    variant = PixelButtonVariant.Outline,
                    icon = PixelIcons.Shuffle,
                )
                Spacer(Modifier.width(8.dp))
                PixelButton(
                    label = "下载",
                    onClick = onDownloadAll,
                    modifier = Modifier.weight(1f),
                    size = PixelButtonSize.Medium,
                    variant = PixelButtonVariant.Outline,
                    icon = PixelIcons.Download,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        PixelDivider()
    }
}
