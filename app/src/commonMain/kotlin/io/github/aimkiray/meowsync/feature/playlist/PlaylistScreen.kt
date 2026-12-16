package io.github.aimkiray.meowsync.feature.playlist

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.ServerProvenance
import io.github.aimkiray.meowsync.core.util.coverThumbUrlCandidates
import io.github.aimkiray.meowsync.feature.player.SourcePickerSheet
import io.github.aimkiray.meowsync.feature.player.SourcePickerViewModel
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.LocalWindowWidthClass
import io.github.aimkiray.meowsync.ui.adaptive.WindowWidthClass
import io.github.aimkiray.meowsync.ui.adaptive.centeredContentPadding
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.AddToPlaylistSheet
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.GhostTextAction
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.Render
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.TrackMenuButton
import io.github.aimkiray.meowsync.ui.components.TrackRow
import io.github.aimkiray.meowsync.ui.components.coverRequestPx
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdOverlay
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodOverlayActionButton
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.imeWheelLocked
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.launchIpodListPlay
import io.github.aimkiray.meowsync.ui.ipod.nearestEnabled
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle
import io.github.aimkiray.meowsync.ui.pixel.PixelMenuItem
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTopBar
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.pixelShadow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.4/§6.6 `playlist/{id}` 详情屏：`PixelTopBar`（D-9 空 insets 约定内建于
 * 组件）+ 头部专辑块（像素封面大图 + 歌单名（≤2 行省略）+ meta + 播放/乱序/下载
 * `PixelButton` 行，对齐 Finamp `album_screen_content_flexible_space_bar.dart`
 * 的 cover → name/meta → action row → tracks 结构）；
 * 曲目 LazyColumn（keyed by index+id，千曲虚拟化渲染）；行点击 → playQueue；
 * §6.6 `PullToRefreshBox` 下拉触发 `viewModel.reload()`，指示器同 §6.3
 * `PixelLoader(Spin)` 步进菊花口径。
 *
 * W4 像素换皮：顶部菜单仍挂 `DropdownMenu` 行为壳（切角/`pxSurfaceHi` 底/
 * `pxBorder` 描边注入，同 `TrackMenuButton` 口径）。
 *
 * ⋮ 菜单按 scope 分档（local_uploads 伪单藏全部管理项——「删除歌单」服务端
 * 硬拒属死入口；下载域两项仍挂，download-refresh：file_ 行可删，「检查音源
 * 更新」被 updatable 闸天然滤空）：
 * srv_ →「从网易云重新拉取」（仅 `refreshable` 数字 nid 行——镜像/uploads
 * 服务端必败 400）+「删除歌单」（`!isUploads` 闸）；lib_ →「从曲库移除」；
 * nc_ →「导入到我的歌单」+「在网易云打开」（两项均仅数字 nid 挂载）。
 * 管理项后垫底下载域段（管理段空时分隔线不挂，不浮首行）：
 * 「检查音源更新」（updatable>0 挂载，扫描在飞 disabled）+「删除已下载（N）」
 * （downloaded>0 挂载，pxError 同「删除歌单」档）。管理段+下载域全空
 * （uploads 伪单无下载行）时 ⋮ 入口钮整体不挂——防点开空弹层。
 * 删除/移除均先经
 * `PixelDialog` 轻确认（srv_ 删除级联清服务器文件，lib_ 移除同步删 Web
 * 端歌单+镜像；确认钮 fire-once 防重组前连点重发）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: PlaylistViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val pullRefreshing by viewModel.pullRefreshing.collectAsStateWithLifecycle()
    // download-refresh：⋮ 菜单下载域 gating + 扫描横幅 + 行级「删除已下载」查表
    val downloadMenu by viewModel.downloadMenu.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    // 屏内事件触发的 snackbar（外链无接收应用等）——VM notice 之外的本地提示通道
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.close.collect { onBack() }
    }

    // §6.6 下拉刷新指示态由 VM pullRefreshing 驱动：PullToRefreshBox 仅包 Ready
    // 内容区 → 下拉必走 srv_/nc_ 保内容刷新路径，在途置位、终态（成功/失败 notice）
    // 收口；lib_ Room 重演近即时，不翻指示（首载/错误重试不显示本指示器）

    val detail = (state as? ScreenState.Ready)?.data
    val scope = detail?.scope
    val refreshable = detail?.refreshable == true
    val isMirror = detail?.provenance == ServerProvenance.Mirror
    // uploads 伪单：服务端硬拒删除（VM currentIsUploads 静默早退）——「删除歌单」
    // 属死入口须藏；下载域两项不受此闸
    val isUploads = detail?.isUploadsPlaylist == true
    // nc_ 原单网易云数字 id——菜单「导入到我的歌单」/「在网易云打开」仅数字 id 时挂载
    val ncNeteaseId = detail
        ?.takeIf { it.scope == PlaylistIdCodec.Scope.NC }
        ?.routeId
        ?.let { PlaylistIdCodec.decode(it)?.raw }
        ?.takeIf { NETEASE_ID_RE.matches(it) }
    // ⋮ 菜单管理段判空（纯函数下沉，PlaylistUxLogicTest 钉测）——与下载域
    // hasAnyItem 合流定 ⋮ 入口钮挂载：uploads 伪单管理段全藏且无下载行时
    // 点开即空弹层（P-1），空态直接不挂钮
    val hasManagementItems = hasManagementMenuItems(scope, isUploads, ncNeteaseId)
    // rememberLazyListState = rememberSaveable 底座：保内容刷新/重组不丢滚动位置
    val listState = rememberLazyListState()
    // 顶栏标题归属（S-03）：header 块在视口内时顶栏退居静态 scope 标题
    // （与 PlaylistMeta 大标题不同屏双份），滚出后顶栏接管歌单名；
    // twoPane 侧栏恒驻 meta → 恒静态；首帧预布局空窗（totalItemsCount==0）
    // 视为 header 可见，防闪歌单名
    val widthClass = LocalWindowWidthClass.current
    val viewportHeight = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }
    val headerSpec = playlistHeaderSpec(widthClass, viewportHeight)
    val headerItemVisible by remember {
        derivedStateOf {
            listState.layoutInfo.totalItemsCount == 0 ||
                listState.layoutInfo.visibleItemsInfo.any { it.key == "header" }
        }
    }
    val title = if (headerSpec.twoPane || headerItemVisible) {
        when (scope) {
            PlaylistIdCodec.Scope.LIB -> "我的歌单"
            PlaylistIdCodec.Scope.SRV -> "已下载歌单" // uploads 伪单同口径
            PlaylistIdCodec.Scope.NC -> "网易云歌单"
            null -> "歌单"
        }
    } else {
        detail?.title ?: "歌单"
    }
    // 「在网易云打开」外链出口：LocalUriHandler（CMP common 面——Android
    // 内部走 ACTION_VIEW，iOS 走平台 openURL 外部浏览器），无接收应用时
    // openUri 平台侧回落或抛错 → runCatching 屏内 snackbar
    val uriHandler = LocalUriHandler.current
    var confirmDelete by remember { mutableStateOf(false) }
    var showEditPlaylistDialog by remember { mutableStateOf(false) }
    var editTrackTarget by remember { mutableStateOf<Track?>(null) }
    var showSongPicker by remember { mutableStateOf(false) }
    var reorderMode by remember { mutableStateOf(false) }
    val songPickerState by viewModel.songPicker.collectAsStateWithLifecycle()
    LaunchedEffect(detail?.tracks?.size) {
        if ((detail?.tracks?.size ?: 0) < 2) reorderMode = false
    }
    // 「删除已下载」双确认：批量（⋮ 菜单）+ 单曲（行 ⋮ → sheet 行 → 本框）
    var confirmDeleteDownloads by remember { mutableStateOf(false) }
    var deleteTrackCandidate by remember { mutableStateOf<Track?>(null) }
    // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」picker 候选 + 目标曲暂存
    val addablePlaylists by viewModel.addablePlaylists.collectAsStateWithLifecycle()
    var addToPlaylistTarget by remember { mutableStateOf<Track?>(null) }
    // unlock-manual §6.4/换源矩阵 D6：playlist 屏自持 SourcePickerViewModel——
    // 行 ⋮ 可对任意曲目开面板（绑/解绑是曲级写，player/queue 宿主同形态）
    val sourceVm: SourcePickerViewModel = koinViewModel()
    val sourcePickerState by sourceVm.pickerState.collectAsStateWithLifecycle()
    // 换源面板成败提示走本屏 snackbar 管线（与 viewModel.notice 同槽共栈）
    LaunchedEffect(sourceVm) {
        sourceVm.notice.collect { snackbarHostState.showSnackbar(it) }
    }

    if (isIpodChrome()) {
        IpodPlaylistLcd(
            state = state,
            currentTrackId = queue.current?.track?.id,
            isPlaying = isPlaying,
            snackbarHostState = snackbarHostState,
            onRetry = viewModel::reload,
            onPlayAll = {
                coroutineScope.launchIpodListPlay(play = viewModel::playAllAccepted, openPlayer = onOpenPlayer)
            },
            onPlayShuffled = {
                coroutineScope.launchIpodListPlay(play = viewModel::playShuffledAccepted, openPlayer = onOpenPlayer)
            },
            onDownloadAll = viewModel::downloadAll,
            onPlayAt = { i ->
                coroutineScope.launchIpodListPlay(play = { viewModel.playAtAccepted(i) }, openPlayer = onOpenPlayer)
            },
            downloadedCount = downloadMenu.downloaded,
            onDeleteDownloaded = if (downloadMenu.downloaded > 0) {
                { confirmDeleteDownloads = true }
            } else {
                null
            },
            downloadStates = downloadStates,
            overlayOpen = confirmDelete || showEditPlaylistDialog || confirmDeleteDownloads || deleteTrackCandidate != null,
            onDismissOverlay = {
                confirmDelete = false
                showEditPlaylistDialog = false
                confirmDeleteDownloads = false
                deleteTrackCandidate = null
            },
            onDownloadTrack = viewModel::downloadTrack,
            onDeleteTrackDownload = { deleteTrackCandidate = it },
            onEditPlaylist = if (scope == PlaylistIdCodec.Scope.LIB && detail.editable) {
                { showEditPlaylistDialog = true }
            } else {
                null
            },
            onRemovePlaylist = if (scope == PlaylistIdCodec.Scope.LIB) {
                { confirmDelete = true }
            } else {
                null
            },
            onRemoveTrackFromPlaylist = if (scope == PlaylistIdCodec.Scope.LIB) {
                { track -> viewModel.removeTrackFromCurrentPlaylist(track) }
            } else {
                null
            },
        )
        if (showEditPlaylistDialog && detail != null) {
            IpodRenamePlaylistOverlay(
                initialName = detail.title,
                onDismiss = { showEditPlaylistDialog = false },
                onConfirm = { newName ->
                    viewModel.updateCurrentPlaylist(
                        PlaylistEditInput(name = newName, coverMode = PlaylistCoverMode.KEEP),
                    ) { ok ->
                        if (ok) showEditPlaylistDialog = false
                    }
                },
            )
        }
    } else {
    Scaffold(
        // v4 §0#5：透明容器——壁纸在场透 main_bg，无壁纸透 AppScaffold 垫底 pxBg
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
        topBar = {
            PixelTopBar(
                title = title,
                onNavigation = onBack,
                actions = {
                    // 外壳放宽（download-refresh §5.2）：去 !isUploads——下载域
                    // 两项对 uploads 伪单同样有效（file_ 行可删；update 项被
                    // updatable==0 闸天然滤空），管理项原闸不动；
                    // 空态藏钮（P-1）：管理段全藏且下载域双零时展开即空弹层
                    if ((scope == PlaylistIdCodec.Scope.SRV ||
                            scope == PlaylistIdCodec.Scope.LIB ||
                            scope == PlaylistIdCodec.Scope.NC) &&
                        (hasManagementItems || downloadMenu.hasAnyItem)
                    ) {
                        var menuOpen by remember { mutableStateOf(false) }
                        Box {
                            PixelIconButton(
                                icon = PixelIcons.MoreVertical,
                                onClick = { menuOpen = true },
                                contentDescription = "更多",
                                boxed = false,
                            )
                            val ipodMenu = isIpodChrome()
                            val lcdMenu = if (ipodMenu) LocalIpodColors.current else null
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                shape = if (ipodMenu) {
                                    RectangleShape
                                } else {
                                    PixelCornerShape(steps = 2, step = 2.dp)
                                },
                                containerColor = if (ipodMenu) {
                                    lcdMenu!!.surface
                                } else {
                                    PixelColors.pxSurfaceHi
                                },
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                border = BorderStroke(
                                    1.dp,
                                    if (ipodMenu) lcdMenu!!.divider else PixelColors.pxBorder,
                                ),
                            ) {
                                when (scope) {
                                    PlaylistIdCodec.Scope.SRV -> {
                                        // 仅上游可重拉行（数字 nid）——镜像/上传项服务端必败 400
                                        if (refreshable) {
                                            PixelMenuItem(
                                                text = "从网易云重新拉取",
                                                onClick = {
                                                    menuOpen = false
                                                    viewModel.refreshServer()
                                                },
                                            )
                                        }
                                        // uploads 伪单不露「删除歌单」——服务端硬拒，
                                        // 确认框走完 VM 静默早退=死入口（外壳去
                                        // !isUploads 只放下载域段，管理项仍逐个守闸）
                                        if (!isUploads) {
                                            PixelMenuItem(
                                                text = "删除歌单",
                                                color = PixelColors.pxError,
                                                onClick = {
                                                    menuOpen = false
                                                    confirmDelete = true
                                                },
                                            )
                                        }
                                    }
                                    PlaylistIdCodec.Scope.LIB -> {
                                        PixelMenuItem(
                                            text = "添加歌曲",
                                            onClick = {
                                                menuOpen = false
                                                viewModel.resetSongPicker()
                                                showSongPicker = true
                                            },
                                        )
                                        if (detail.editable) {
                                            PixelMenuItem(
                                                text = "编辑歌单",
                                                onClick = {
                                                    menuOpen = false
                                                    showEditPlaylistDialog = true
                                                },
                                            )
                                        }
                                        if (detail.tracks.size >= 2) {
                                            PixelMenuItem(
                                                text = if (reorderMode) "完成排序" else "调整曲序",
                                                onClick = {
                                                    menuOpen = false
                                                    reorderMode = !reorderMode
                                                },
                                            )
                                            PixelMenuItem(
                                                text = "按歌手归拢",
                                                onClick = {
                                                    menuOpen = false
                                                    viewModel.groupCurrentPlaylistByArtist()
                                                },
                                            )
                                        }
                                        PixelMenuItem(
                                            text = "从曲库移除",
                                            color = PixelColors.pxError,
                                            onClick = {
                                                menuOpen = false
                                                confirmDelete = true
                                            },
                                        )
                                    }
                                    PlaylistIdCodec.Scope.NC -> {
                                        // 导入/外链两项均依赖数字 nid（VM 侧同条件再守一层）
                                        if (ncNeteaseId != null) {
                                            PixelMenuItem(
                                                text = "导入到我的歌单",
                                                onClick = {
                                                    menuOpen = false
                                                    viewModel.importToServer()
                                                },
                                            )
                                            PixelMenuItem(
                                                text = "在网易云打开",
                                                onClick = {
                                                    menuOpen = false
                                                    // 无浏览器/受限资料档案设备上 openUri
                                                    // 平台侧回落或抛错——回落屏内 snackbar
                                                    runCatching {
                                                        uriHandler.openUri(
                                                            neteasePlaylistUrl(ncNeteaseId),
                                                        )
                                                    }.onFailure {
                                                        coroutineScope.launch {
                                                            snackbarHostState.showSnackbar(
                                                                "没有可打开链接的应用",
                                                            )
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                                // ── 下载域（download-refresh §5.2：管理项之后
                                // 垫底；uploads 伪单同样有效——file_ 行可删，
                                // update 项天然被 updatable==0 闸藏）──
                                // 分隔线仅管理段非空时挂——uploads（管理段全藏）/
                                // 无数字 nid 的 nc_ 单裸挂会让线浮在菜单首行
                                if (hasManagementItems && downloadMenu.hasAnyItem) {
                                    PixelDivider()
                                }
                                if (downloadMenu.updatable > 0) {
                                    val scanning =
                                        scanState is DownloadRefreshScanner.ScanState.Running
                                    PixelMenuItem(
                                        text = "检查音源更新",
                                        // disabled 态手动压 dim 保诚实可感性
                                        color = if (scanning) {
                                            PixelColors.pxTextDim
                                        } else {
                                            PixelColors.pxText
                                        },
                                        enabled = !scanning,
                                        onClick = {
                                            menuOpen = false
                                            viewModel.checkDownloadUpdates()
                                        },
                                    )
                                }
                                if (downloadMenu.downloaded > 0) {
                                    PixelMenuItem(
                                        text = "删除已下载（${downloadMenu.downloaded}）",
                                        color = PixelColors.pxError,
                                        onClick = {
                                            menuOpen = false
                                            confirmDeleteDownloads = true
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // 「检查音源更新」进度横幅（download-refresh §5.2）：固定槽不滚走
            // （长歌单进度恒可见）；仅本屏发起的 Running 态挂载——ownerKey 过滤，
            // Done 态不占槽（终态由 notice 承担）
            (scanState as? DownloadRefreshScanner.ScanState.Running)
                ?.takeIf { it.ownerKey == detail?.routeId }
                ?.let { running ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PixelText(
                            text = "正在检查音源更新 ${running.checked}/${running.total}" +
                                if (running.requeued > 0) " · 已重下 ${running.requeued}" else "",
                            style = PixelTypography.caption,
                            color = PixelColors.pxTextDim,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        GhostTextAction(
                            label = "取消",
                            onClick = viewModel::cancelScan,
                        )
                    }
                }
            if (reorderMode && scope == PlaylistIdCodec.Scope.LIB) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PixelColors.pxSurfaceHi)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PixelText(
                        text = "调整曲序中",
                        style = PixelTypography.bodySm,
                        color = PixelColors.pxPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    PixelButton(
                        label = "按歌手归拢",
                        onClick = viewModel::groupCurrentPlaylistByArtist,
                        size = PixelButtonSize.Small,
                        variant = PixelButtonVariant.Outline,
                    )
                    PixelButton(
                        label = "完成",
                        onClick = { reorderMode = false },
                        size = PixelButtonSize.Small,
                        variant = PixelButtonVariant.Filled,
                        flat = true,
                    )
                }
                PixelDivider(thickness = 1.dp)
            }
            state.Render(onRetry = viewModel::reload) { detail ->
                // §6.6 PullToRefreshBox 仅包已加载曲目区——error/empty 由 Render 三态自持
                // headerSpec 已上提屏顶（顶栏标题归属同消费，S-03）
                val refreshState = rememberPullToRefreshState()
                PullToRefreshBox(
                    // srv_/nc_ 保内容刷新在途置位（「从网易云重新拉取」同路）；
                    // lib_ Room 重演近即时不置位，指示器随拉动距离自收不挂死
                    isRefreshing = pullRefreshing,
                    onRefresh = { viewModel.reload() },
                    state = refreshState,
                    modifier = Modifier.fillMaxSize(),
                    indicator = {
                        // §6.3 同款：拉动中/刷新中 PixelLoader 步进菊花
                        if (pullRefreshing || refreshState.distanceFraction > 0f) {
                            PixelLoader(
                                style = PixelLoaderStyle.Spin,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                    },
                ) {
                    if (headerSpec.twoPane) {
                        Row(Modifier.fillMaxSize()) {
                            Column(
                                Modifier
                                    .width(PLAYLIST_SIDE_PANE_WIDTH)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                            ) {
                                PlaylistSidePane(
                                    detail = detail,
                                    coverSize = headerSpec.coverSize,
                                    onPlayAll = viewModel::playAll,
                                    onPlayShuffled = viewModel::playShuffled,
                                    onDownloadAll = viewModel::downloadAll,
                                )
                            }
                            // 栏间 1dp pxBorder 竖线（像素描边语言）
                            Spacer(
                                Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(chromeColor(PixelColors.pxBorder)),
                            )
                            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                                LazyColumn(
                                    Modifier.fillMaxSize(),
                                    state = listState,
                                    contentPadding = centeredContentPadding(maxWidth, AdaptiveWidths.List),
                                ) {
                                    playlistTrackItems(
                                        detail,
                                        queue.current?.track?.id,
                                        isPlaying,
                                        downloadStates,
                                        reorderMode = reorderMode && detail.scope == PlaylistIdCodec.Scope.LIB,
                                        onDeleteDownload = { track -> deleteTrackCandidate = track },
                                        onAddToPlaylist = { track -> addToPlaylistTarget = track },
                                        onSwitchSource = { track -> sourceVm.openPicker(track) },
                                        onEditTrack = if (detail.scope == PlaylistIdCodec.Scope.LIB) {
                                            { track -> editTrackTarget = track }
                                        } else {
                                            null
                                        },
                                        onRemoveTrackFromPlaylist = if (detail.scope == PlaylistIdCodec.Scope.LIB) {
                                            { track -> viewModel.removeTrackFromCurrentPlaylist(track) }
                                        } else {
                                            null
                                        },
                                        onOpenSongPicker = if (detail.scope == PlaylistIdCodec.Scope.LIB) {
                                            {
                                                viewModel.resetSongPicker()
                                                showSongPicker = true
                                            }
                                        } else {
                                            null
                                        },
                                        viewModel = viewModel,
                                    )
                                }
                            }
                        }
                    } else {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            LazyColumn(
                                Modifier.fillMaxSize(),
                                state = listState,
                                contentPadding = centeredContentPadding(maxWidth, AdaptiveWidths.List),
                            ) {
                                item(key = "header") {
                                    PlaylistHeader(
                                        detail = detail,
                                        coverSize = headerSpec.coverSize,
                                        centerActions = headerSpec.centerActions,
                                        onPlayAll = viewModel::playAll,
                                        onPlayShuffled = viewModel::playShuffled,
                                        onDownloadAll = viewModel::downloadAll,
                                    )
                                }
                                playlistTrackItems(
                                    detail,
                                    queue.current?.track?.id,
                                    isPlaying,
                                    downloadStates,
                                    reorderMode = reorderMode && detail.scope == PlaylistIdCodec.Scope.LIB,
                                    onDeleteDownload = { track -> deleteTrackCandidate = track },
                                    onAddToPlaylist = { track -> addToPlaylistTarget = track },
                                    onSwitchSource = { track -> sourceVm.openPicker(track) },
                                    onEditTrack = if (detail.scope == PlaylistIdCodec.Scope.LIB) {
                                        { track -> editTrackTarget = track }
                                    } else {
                                        null
                                    },
                                    onRemoveTrackFromPlaylist = if (detail.scope == PlaylistIdCodec.Scope.LIB) {
                                        { track -> viewModel.removeTrackFromCurrentPlaylist(track) }
                                    } else {
                                        null
                                    },
                                    onOpenSongPicker = if (detail.scope == PlaylistIdCodec.Scope.LIB) {
                                        {
                                            viewModel.resetSongPicker()
                                            showSongPicker = true
                                        }
                                    } else {
                                        null
                                    },
                                    viewModel = viewModel,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }

    // 删除/移除二次确认：srv_ 删除服务端级联清下载队列+音频文件；
    // lib_ 移除推 tombstone 同步删 Web 端歌单（VM 顺清服务端镜像）——即点即发不可恢复
    if (confirmDelete) {
        // fire-once：onConfirm 落帧到重组移除对话框之间，连点第二击仍命中旧帧
        // 会重发 deletePlaylist——flag 活在 confirmDelete 组合域内，重开对话框即复位
        var deleteFired by remember { mutableStateOf(false) }
        when (scope) {
            PlaylistIdCodec.Scope.SRV -> PixelDialog(
                title = "删除歌单",
                text = srvDeleteDialogText(isMirror),
                icon = PixelIcons.WarningDiamond,
                confirmLabel = "删除",
                onConfirm = {
                    confirmDelete = false
                    if (!deleteFired) {
                        deleteFired = true
                        viewModel.deletePlaylist()
                    }
                },
                dismissLabel = "取消",
                onDismiss = { confirmDelete = false },
                confirmDestructive = true,
            )
            PlaylistIdCodec.Scope.LIB -> PixelDialog(
                title = "从曲库移除",
                text = LIB_REMOVE_DIALOG_TEXT,
                icon = PixelIcons.WarningDiamond,
                confirmLabel = "移除",
                onConfirm = {
                    confirmDelete = false
                    if (!deleteFired) {
                        deleteFired = true
                        viewModel.deletePlaylist()
                    }
                },
                dismissLabel = "取消",
                onDismiss = { confirmDelete = false },
                confirmDestructive = true,
            )
            else -> Unit
        }
    }

    // 「删除已下载」批量确认（⋮ 菜单；任意状态行全清——进行中任务一并取消，
    // 文案如实注明；fire-once 同上框先例）
    if (confirmDeleteDownloads) {
        var deleteDownloadsFired by remember { mutableStateOf(false) }
        PixelDialog(
            title = "删除已下载",
            text = "将删除本歌单 ${downloadMenu.downloaded} 首已下载歌曲与下载文件" +
                "（进行中的下载任务一并取消），确定继续？",
            icon = PixelIcons.WarningDiamond,
            confirmLabel = "删除",
            onConfirm = {
                confirmDeleteDownloads = false
                if (!deleteDownloadsFired) {
                    deleteDownloadsFired = true
                    viewModel.deleteDownloaded()
                }
            },
            dismissLabel = "取消",
            onDismiss = { confirmDeleteDownloads = false },
            confirmDestructive = true,
        )
    }

    // TrackMenuSheet「删除已下载」单曲轻确认（DownloadsScreen 行删同惯例——
    // sheet 行点击已 dismiss + 置本态，确认落 vm.deleteTrackDownload）
    deleteTrackCandidate?.let { t ->
        PixelDialog(
            title = "删除下载任务",
            text = "将删除「${t.name}」的下载任务与已下载文件，确定继续？",
            icon = PixelIcons.WarningDiamond,
            confirmLabel = "删除",
            onConfirm = {
                viewModel.deleteTrackDownload(t)
                deleteTrackCandidate = null
            },
            confirmDestructive = true,
            dismissLabel = "取消",
            onDismiss = { deleteTrackCandidate = null },
        )
    }

    // 「添加到歌单」picker：行 ⋮ 菜单点击已置本态 + dismiss TrackMenuSheet；
    // 行选 = viewModel.addToPlaylist 写路径（notice 经本屏 snackbar），sheet 行点即关惯例
    addToPlaylistTarget?.let { t ->
        AddToPlaylistSheet(
            playlists = addablePlaylists,
            onPick = { viewModel.addToPlaylist(t, it.playlistId) },
            onDismiss = { addToPlaylistTarget = null },
            onCreateAndAdd = { name -> viewModel.createPlaylistAndAdd(name, t) },
        )
    }

    if (!isIpodChrome() && showEditPlaylistDialog && detail != null && detail.scope == PlaylistIdCodec.Scope.LIB) {
        EditPlaylistDialog(
            initialName = detail.title,
            initialCoverUrl = detail.coverImgUrl,
            isBlankLocal = detail.isBlankLocal,
            hasCustomCover = detail.hasCustomCover,
            originName = detail.originName,
            coverCandidates = detail.coverCandidates,
            onDismiss = { showEditPlaylistDialog = false },
            onConfirm = { input ->
                viewModel.updateCurrentPlaylist(input) { ok ->
                    if (ok) showEditPlaylistDialog = false
                }
            },
        )
    }

    editTrackTarget?.let { t ->
        EditTrackDialog(
            track = t,
            onDismiss = { editTrackTarget = null },
            onConfirm = { patch ->
                viewModel.editTrackInCurrentPlaylist(t, patch) { ok ->
                    if (ok) editTrackTarget = null
                }
            },
        )
    }

    if (showSongPicker && detail != null && detail.scope == PlaylistIdCodec.Scope.LIB) {
        val existingIds = remember(detail.tracks) { detail.tracks.mapTo(HashSet()) { it.id } }
        SongPickerSheet(
            playlistTitle = detail.title,
            existingTrackIds = existingIds,
            state = songPickerState,
            onQueryChange = viewModel::updateSongPickerQuery,
            onSearch = { viewModel.searchSongPicker() },
            onAdd = viewModel::addPickedSong,
            onDismiss = { showSongPicker = false },
        )
    }

    // 换源面板挂载点（player/queue 宿主同款——非 Closed 即挂，busy 关窗闸在 sheet 内）
    if (sourcePickerState !is SourcePickerViewModel.SourcePickerState.Closed) {
        SourcePickerSheet(
            state = sourcePickerState,
            coverUrl = sourceVm::candidateCoverUrl,
            onQueryChange = sourceVm::updateQuery,
            onSearch = sourceVm::submitKeyword,
            onRestoreDefault = sourceVm::restoreDefault,
            onPick = sourceVm::pick,
            onBindDirect = sourceVm::bindDirect,
            onUnbind = sourceVm::unbind,
            onRetry = sourceVm::retry,
            onDismiss = sourceVm::dismiss,
        )
    }
}

/**
 * §6.6 横向头部（Finamp `album_screen` 骨架的横排变体）：左封面块（`steps=3`
 * 大切角 + 4dp 硬投影，边长由 [PlaylistHeaderSpec] 给定）→ 右 `title` 歌单名
 * ≤2 行 + meta `bodySm` → `PixelButton(Medium)` 操作行（Medium 档限宽 480
 * 居中，其余全宽）；底接 `PixelDivider`。
 */
@Composable
private fun PlaylistHeader(
    detail: PlaylistDetail,
    coverSize: Dp,
    centerActions: Boolean,
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                PlaylistCover(detail, coverSize)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    PlaylistMeta(detail, titleMaxLines = 2, descriptionMaxLines = 2)
                }
            }
            Spacer(Modifier.height(12.dp))
            PlaylistActionRow(
                onPlayAll, onPlayShuffled, onDownloadAll,
                modifier = if (centerActions) {
                    Modifier.centeredMaxWidth(480.dp)
                } else {
                    Modifier.fillMaxWidth()
                },
            )
            Spacer(Modifier.height(8.dp))
        }
        PixelDivider()
    }
}

/**
 * 封面块：`FilterQuality.None` 马赛克放大 + `steps=3` 大切角 + 4dp 硬投影
 *（cd = 歌单名）。请求边长 = 显示 px 经 `coverRequestPx` 收敛（原固定 300
 * 在平板双栏侧栏 ~600px 显示下欠采样）；取候选链——ytimg 大图固定档缺档
 * 404 时由 CoverImage 顺链降档，base 喂白名单图床 /img-proxy 包装。
 */
@Composable
private fun PlaylistCover(detail: PlaylistDetail, size: Dp) {
    val ipod = isIpodChrome()
    CoverImage(
        urls = coverThumbUrlCandidates(
            detail.coverImgUrl,
            coverRequestPx(size),
            LocalServerUrlProvider.current,
        ),
        modifier = Modifier
            .size(size)
            .then(
                if (ipod) {
                    Modifier
                } else {
                    Modifier.pixelShadow(
                        offset = 4.dp,
                        color = PixelColors.pxShadow,
                        shape = PixelCornerShape(steps = 3, step = 2.dp),
                    )
                },
            ),
        steps = if (ipod) 0 else 3,
        shape = if (ipod) RectangleShape else null,
        contentDescription = detail.title,
    )
}

/** 歌单名/副题/描述文字列（横向/侧栏两形态共用，行数上限由调用方定） */
@Composable
private fun PlaylistMeta(
    detail: PlaylistDetail,
    titleMaxLines: Int,
    descriptionMaxLines: Int,
) {
    PixelText(
        text = detail.title,
        style = PixelTypography.title,
        color = PixelColors.pxText,
        maxLines = titleMaxLines,
        overflow = TextOverflow.Ellipsis,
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
            maxLines = descriptionMaxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 三按钮横排操作行（播放 Filled flat / 乱序 Outline / 下载 Outline，各 weight(1f)）。
 * 下载钮 label 定死「下载」+ `PixelIcons.Download` 恒挂（S-03——「下载」2 字 +
 * 18dp 图标 ~84dp/钮，361dp 行宽三钮等分 ~120dp/钮恒放得下，不再按行宽弃图标）。
 */
@Composable
private fun PlaylistActionRow(
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ipod = isIpodChrome()
    Row(modifier.fillMaxWidth()) {
        PixelButton(
            label = "播放",
            onClick = onPlayAll,
            modifier = Modifier.weight(1f),
            size = PixelButtonSize.Medium,
            variant = PixelButtonVariant.Filled,
            icon = if (ipod) null else PixelIcons.Play,
            flat = true,
            fillWidth = true,
        )
        Spacer(Modifier.width(8.dp))
        PixelButton(
            label = "乱序",
            onClick = onPlayShuffled,
            modifier = Modifier.weight(1f),
            size = PixelButtonSize.Medium,
            variant = PixelButtonVariant.Outline,
            icon = if (ipod) null else PixelIcons.Shuffle,
            fillWidth = true,
        )
        Spacer(Modifier.width(8.dp))
        PixelButton(
            label = "下载",
            onClick = onDownloadAll,
            modifier = Modifier.weight(1f),
            size = PixelButtonSize.Medium,
            variant = PixelButtonVariant.Outline,
            icon = if (ipod) null else PixelIcons.Download,
            fillWidth = true,
        )
    }
}

/** Expanded 双栏左栏：封面 → meta（描述 ≤4 行）→ 纵向三按钮（栏高不够时外层 verticalScroll 兜底） */
@Composable
private fun PlaylistSidePane(
    detail: PlaylistDetail,
    coverSize: Dp,
    onPlayAll: () -> Unit,
    onPlayShuffled: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    val ipod = isIpodChrome()
    PlaylistCover(detail, coverSize)
    Spacer(Modifier.height(12.dp))
    PlaylistMeta(detail, titleMaxLines = 2, descriptionMaxLines = 4)
    Spacer(Modifier.height(16.dp))
    PixelButton(
        label = "播放",
        onClick = onPlayAll,
        modifier = Modifier.fillMaxWidth(),
        size = PixelButtonSize.Medium,
        variant = PixelButtonVariant.Filled,
        icon = if (ipod) null else PixelIcons.Play,
        flat = true,
        fillWidth = true,
    )
    Spacer(Modifier.height(8.dp))
    PixelButton(
        label = "乱序",
        onClick = onPlayShuffled,
        modifier = Modifier.fillMaxWidth(),
        size = PixelButtonSize.Medium,
        variant = PixelButtonVariant.Outline,
        icon = if (ipod) null else PixelIcons.Shuffle,
        fillWidth = true,
    )
    Spacer(Modifier.height(8.dp))
    PixelButton(
        // 与 PlaylistActionRow 同口径：Pixel 恒挂图标；iPod 3-up/fillWidth 让出 CJK
        label = "下载",
        onClick = onDownloadAll,
        modifier = Modifier.fillMaxWidth(),
        size = PixelButtonSize.Medium,
        variant = PixelButtonVariant.Outline,
        icon = if (ipod) null else PixelIcons.Download,
        fillWidth = true,
    )
}

/** 曲目区 items（横向/双栏两形态共用；key 契约 `empty` / `"$i:${t.id}"` 逐字不变） */
private fun LazyListScope.playlistTrackItems(
    detail: PlaylistDetail,
    currentTrackId: String?,
    isPlaying: Boolean,
    downloadStates: Map<String, DownloadState>,
    reorderMode: Boolean,
    onDeleteDownload: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    // 换源矩阵 D6：行 ⋮「换源」入口回调透传（宿主置 sourceVm 开屏态）
    onSwitchSource: (Track) -> Unit,
    onEditTrack: ((Track) -> Unit)?,
    onRemoveTrackFromPlaylist: ((Track) -> Unit)?,
    onOpenSongPicker: (() -> Unit)?,
    viewModel: PlaylistViewModel,
) {
    if (detail.tracks.isEmpty()) {
        item(key = "empty") {
            EmptyState(
                icon = PixelIcons.ListBox,
                title = "歌单为空",
                subtitle = if (onOpenSongPicker != null) "可搜索歌曲或粘贴网易云歌曲 ID 添加" else null,
                actionLabel = if (onOpenSongPicker != null) "添加歌曲" else null,
                onAction = onOpenSongPicker,
                modifier = Modifier.fillMaxWidth().height(240.dp),
            )
        }
    } else {
        val lastIdx = detail.tracks.lastIndex
        // §13.4 keyed by index+id——同曲多入列不撞 key
        itemsIndexed(items = detail.tracks, key = { i, t -> "$i:${t.id}" }) { i, track ->
            TrackRow(
                track = track,
                index = i + 1,
                // 同 id 多入列 → 同 id 行都亮（Finamp 同语义）
                isCurrent = track.id == currentTrackId,
                isPlaying = isPlaying,
                onClick = { if (!reorderMode) viewModel.playAt(i) },
                trailing = {
                    if (reorderMode) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            PixelIconButton(
                                icon = PixelIcons.ChevronDown,
                                onClick = { viewModel.moveTrackInCurrentPlaylist(i, i - 1) },
                                contentDescription = "上移",
                                enabled = i > 0,
                                boxed = false,
                                modifier = Modifier.graphicsLayer { rotationZ = 180f },
                            )
                            PixelIconButton(
                                icon = PixelIcons.ChevronDown,
                                onClick = { viewModel.moveTrackInCurrentPlaylist(i, i + 1) },
                                contentDescription = "下移",
                                enabled = i < lastIdx,
                                boxed = false,
                            )
                            if (i > 0) {
                                PixelButton(
                                    label = "置顶",
                                    onClick = { viewModel.moveTrackInCurrentPlaylist(i, 0) },
                                    size = PixelButtonSize.Small,
                                    variant = PixelButtonVariant.Ghost,
                                )
                            }
                        }
                    } else {
                        TrackMenuButton(
                            track = track,
                            onPlayNext = { viewModel.addNext(track) },
                            onAddToQueue = { viewModel.addToQueue(track) },
                            onDownload = { viewModel.downloadTrack(track) },
                            // 「删除已下载」双闸：downloads 行在场即传 state——
                            // 行点击 = 置确认态 + dismiss（PixelDialog 在屏顶渲染）
                            downloadState = downloadStates[track.id],
                            onDeleteDownload = { onDeleteDownload(track) },
                            onAddToPlaylist = { onAddToPlaylist(track) },
                            onSwitchSource = { onSwitchSource(track) },
                            onEditTrack = onEditTrack?.let { cb -> { cb(track) } },
                            onRemoveFromPlaylist = onRemoveTrackFromPlaylist?.let { cb -> { cb(track) } },
                        )
                    }
                },
            )
        }
    }
    item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun IpodRenamePlaylistOverlay(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var input by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var fieldFocused by remember { mutableStateOf(false) }
    val wheelLocked = imeWheelLocked(fieldFocused)
    val canSave = input.trim().isNotEmpty()
    val enabledButtons = listOf(true, canSave)
    var focusedIndex by remember { mutableIntStateOf(0) }
    val resolvedFocus = if (focusedIndex in enabledButtons.indices && enabledButtons[focusedIndex]) {
        focusedIndex
    } else {
        nearestEnabled(enabledButtons, focusedIndex)
    }
    LaunchedEffect(resolvedFocus) { focusedIndex = resolvedFocus }
    val liveFocus = rememberLiveSelectionIndex(resolvedFocus)

    IpodLcdOverlay {
        val lcd = LocalIpodColors.current
        BackHandler(enabled = LocalIpodDestinationActive.current) {
            if (fieldFocused) {
                fieldFocused = false
                focusManager.clearFocus()
            } else {
                onDismiss()
            }
        }
        IpodMenuTarget(
            itemCount = 2,
            onStep = { delta ->
                wheelStepIfUnlocked(wheelLocked, delta) {
                    val next = liveFocus.step(enabledButtons, it)
                    if (next >= 0) focusedIndex = next
                }
            },
            onActivate = {
                wheelActivateIfUnlocked(wheelLocked) {
                    when (liveFocus.current) {
                        0 -> onDismiss()
                        1 -> if (canSave) onConfirm(input.trim())
                    }
                }
            },
            onLocalBack = {
                if (fieldFocused) {
                    fieldFocused = false
                    focusManager.clearFocus()
                } else {
                    onDismiss()
                }
                true
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .background(lcd.background),
        ) {
            IpodStatusBar(
                title = "编辑歌单",
                playing = LocalIpodPlaying.current,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                IpodText(
                    text = "修改歌单名称并同步到 Web 端",
                    style = IpodTypography.caption,
                    color = lcd.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                PixelTextField(
                    value = input,
                    onValueChange = { input = sliceCodePoints(it, PLAYLIST_NAME_MAX_CODE_POINTS) },
                    placeholder = "输入歌单名称",
                    singleLine = true,
                    dense = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { if (canSave) onConfirm(input.trim()) },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { fieldFocused = it.hasFocus },
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IpodOverlayActionButton(
                        label = "取消",
                        focused = resolvedFocus == 0,
                        onClick = {
                            focusedIndex = 0
                            onDismiss()
                        },
                    )
                    IpodOverlayActionButton(
                        label = "保存",
                        focused = resolvedFocus == 1,
                        enabled = canSave,
                        primary = true,
                        onClick = {
                            focusedIndex = 1
                            if (canSave) onConfirm(input.trim())
                        },
                    )
                }
            }
        }
    }
}

/** Expanded 左栏固定宽（裁决稿 §C4） */
internal val PLAYLIST_SIDE_PANE_WIDTH = 340.dp

/** srv_ 删除确认正文（JVM 直测）：镜像/非镜像两口径——与 ArchivesTab 删除确认同文案 */
internal fun srvDeleteDialogText(mirror: Boolean): String =
    if (mirror) {
        "将删除服务器上的镜像及其已下载文件；我的歌单不受影响。"
    } else {
        "将删除该云端歌单及服务器上对应的已下载文件。"
    }

/** lib_「从曲库移除」确认正文（JVM 直测） */
internal const val LIB_REMOVE_DIALOG_TEXT =
    "将同步删除 Web 端同名歌单；服务器上的镜像与已下载文件也会一并清理。"

/** nc_「在网易云打开」原单外链（JVM 直测） */
internal fun neteasePlaylistUrl(nid: String): String =
    "https://music.163.com/#/playlist?id=$nid"

/**
 * 歌单头部形态：
 * - Expanded（≥840）→ 双栏：左栏 340 固定（封面 = 340-32），右栏曲目；
 * - 否则横向头部；视口高 <500dp（外屏/横屏短窗）→ 封面 96（保留 compact「封面更小」语义）；
 *   Medium → 160 且三按钮行限宽 480 居中；Compact → 120。
 * Expanded 优先于短高：双栏把整列高度留给曲目，左栏自带 verticalScroll 兜底（裁决稿原文）。
 */
internal data class PlaylistHeaderSpec(val twoPane: Boolean, val coverSize: Dp, val centerActions: Boolean)

internal fun playlistHeaderSpec(widthClass: WindowWidthClass, viewportHeight: Dp): PlaylistHeaderSpec =
    when {
        widthClass == WindowWidthClass.Expanded ->
            PlaylistHeaderSpec(
                twoPane = true,
                coverSize = PLAYLIST_SIDE_PANE_WIDTH - 32.dp,
                centerActions = false,
            )
        viewportHeight < 500.dp ->
            PlaylistHeaderSpec(
                twoPane = false,
                coverSize = 96.dp,
                centerActions = widthClass == WindowWidthClass.Medium,
            )
        widthClass == WindowWidthClass.Medium ->
            PlaylistHeaderSpec(twoPane = false, coverSize = 160.dp, centerActions = true)
        else -> PlaylistHeaderSpec(twoPane = false, coverSize = 120.dp, centerActions = false)
    }
