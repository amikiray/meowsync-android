package io.github.aimkiray.meowsync.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.SyncRepository.LocalPushBlock
import io.github.aimkiray.meowsync.feature.playlist.CreatePlaylistDialog
import io.github.aimkiray.meowsync.feature.playlist.EditPlaylistDialog
import io.github.aimkiray.meowsync.feature.playlist.PLAYLIST_NAME_MAX_CODE_POINTS
import io.github.aimkiray.meowsync.feature.playlist.sliceCodePoints
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.PixelTag
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.ipod.IpodHomeMenu
import io.github.aimkiray.meowsync.ui.ipod.IpodHomePage
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdOverlay
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodOverlayActionButton
import io.github.aimkiray.meowsync.ui.ipod.IpodPlaySurface
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodHomePageHolder
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.imeWheelLocked
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.listPlayOpensPlayer
import io.github.aimkiray.meowsync.ui.ipod.nearestEnabled
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.shuffleOpensPlayer
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import kotlinx.coroutines.launch
import io.github.aimkiray.meowsync.ui.pixel.PixelCard
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelNavBar
import io.github.aimkiray.meowsync.ui.pixel.PixelNavItem
import io.github.aimkiray.meowsync.ui.pixel.PixelNavRail
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTopBar
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.4/§6.3 home 屏：`PixelTopBar`（title=MeowSync，搜索/设置 ghost 图标，
 * C-2：壳层常驻 0-inset，顶栏自持 statusBars——吃组件默认值）+ 固定 quick action 条
 * （本机下载/播放历史两卡 40dp 条卡，居中限宽 560）+ 双 Tab 内容区。Tab 条本身挂在 AppScaffold bottomBar
 * （MiniPlayerSlot 之下），选中态由壳层 `homeTab` 持有并透传。
 *
 * §6.5：导入入口由 FAB 迁入 ArchivesTab 区块头「导入」`PixelButton(Small)`；
 * 导入对话框换 `PixelDialog` 皮（输入/按钮逻辑不变）。
 */
@Composable
fun HomeScreen(
    tab: HomeTab,
    onSelectHomeTab: (HomeTab) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenLyrics: () -> Unit = {},
    viewModel: HomeViewModel = koinViewModel(),
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val archives by viewModel.archives.collectAsStateWithLifecycle()
    val recent by viewModel.recentTracks.collectAsStateWithLifecycle()
    val downloadedCounts by viewModel.downloadedCounts.collectAsStateWithLifecycle()
    val downloadedTotal by viewModel.downloadedTotal.collectAsStateWithLifecycle()
    val syncing by viewModel.syncing.collectAsStateWithLifecycle()
    val localPushBlocks by viewModel.localPushBlocks.collectAsStateWithLifecycle()
    val archivesRefreshing by viewModel.archivesRefreshing.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val tombstonedIds by viewModel.tombstonedIds.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showImportDialog by rememberSaveable { mutableStateOf(false) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var editLibraryTarget by remember { mutableStateOf<LibraryPlaylistEditTarget?>(null) }
    var pendingLibraryDelete by remember { mutableStateOf<LibraryPlaylistBrief?>(null) }
    var pendingArchiveDeleteId by rememberSaveable { mutableStateOf<Long?>(null) }
    val homeScope = rememberCoroutineScope()
    val homePageHolder = LocalIpodHomePageHolder.current

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }

    if (isIpodChrome()) {
        // 仅 iPod 分支订阅 2Hz playback 与 Cover Flow 状态，避免 Pixel 主页随播放进度高频重组
        val coverFlowBackside by viewModel.coverFlowBackside.collectAsStateWithLifecycle()
        val playback by viewModel.playback.collectAsStateWithLifecycle()
        val queueState by viewModel.queueState.collectAsStateWithLifecycle()
        val nowPlayingEnabled by viewModel.hasNowPlaying.collectAsStateWithLifecycle()
        val shuffleEnabled by viewModel.canShuffle.collectAsStateWithLifecycle()
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { PixelSnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { padding ->
        IpodHomeMenu(
            modifier = Modifier.fillMaxSize().padding(padding),
            library = library,
            archives = archives,
            recent = recent,
            downloadedCounts = downloadedCounts,
            tombstonedIds = tombstonedIds,
            archivesBusy = busy,
            nowPlayingEnabled = nowPlayingEnabled,
            shuffleEnabled = shuffleEnabled,
            coverFlowBackside = coverFlowBackside,
            playback = playback,
            queueState = queueState,
            onSelectCoverFlowBackside = viewModel::selectCoverFlowBackside,
            onPlayCoverFlowBackside = { index, onResult ->
                viewModel.playCoverFlowBackside(index) { accepted ->
                    onResult(accepted)
                    if (accepted && listPlayOpensPlayer(IpodPlaySurface.CoverFlowBackside)) {
                        onOpenPlayer()
                    }
                }
            },
            onCoverFlowSeek = viewModel::seekCoverFlow,
            onCoverFlowVolume = viewModel::setCoverFlowVolume,
            overlayOpen = showImportDialog || showCreateDialog || pendingArchiveDeleteId != null,
            onDismissOverlay = {
                showImportDialog = false
                showCreateDialog = false
                pendingArchiveDeleteId = null
            },
            onOpenPlaylist = onOpenPlaylist,
            onOpenSearch = onOpenSearch,
            onOpenHistory = onOpenHistory,
            onOpenDownloads = onOpenDownloads,
            onOpenSettings = onOpenSettings,
            onOpenPlayer = onOpenPlayer,
            onOpenLyrics = onOpenLyrics,
            onShuffle = {
                homeScope.launch {
                    val ok = viewModel.shuffleAll()
                    if (ok && shuffleOpensPlayer(homePageHolder?.page ?: IpodHomePage.Main)) {
                        onOpenPlayer()
                    }
                }
            },
            onCreatePlaylist = { showCreateDialog = true },
            onImport = { showImportDialog = true },
            onRetryArchives = viewModel::refreshArchives,
            onRefreshArchive = viewModel::refreshServerPlaylist,
            onDownloadArchive = viewModel::downloadServerPlaylist,
            onRequestDeleteArchive = { pendingArchiveDeleteId = it.id },
        )
        }
        if (showCreateDialog) {
            IpodCreatePlaylistOverlay(
                onDismiss = { showCreateDialog = false },
                onConfirm = { name ->
                    showCreateDialog = false
                    viewModel.createLocalPlaylist(name)
                },
            )
        }
        if (showImportDialog) {
            IpodImportPlaylistOverlay(
                busy = busy,
                onDismiss = { showImportDialog = false },
                onConfirm = { input ->
                    showImportDialog = false
                    viewModel.importPlaylist(input)
                },
            )
        }
        pendingArchiveDeleteId?.let { id ->
            val ready = archives as? ScreenState.Ready
            val p = ready?.data?.firstOrNull { it.id == id }
            if (p == null) {
                if (ready != null) {
                    LaunchedEffect(id) { pendingArchiveDeleteId = null }
                }
            } else {
                PixelDialog(
                    title = "删除歌单",
                    text = archivesDeleteDialogText(p),
                    icon = PixelIcons.WarningDiamond,
                    confirmLabel = "删除",
                    onConfirm = {
                        viewModel.deleteServerPlaylist(p)
                        pendingArchiveDeleteId = null
                    },
                    dismissLabel = "取消",
                    onDismiss = { pendingArchiveDeleteId = null },
                    confirmDestructive = true,
                )
            }
        }
        return
    }

    Scaffold(
        containerColor = Color.Transparent, // 透出 AppScaffold 的 pxBg+扫描线底衬
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
        topBar = {
            PixelTopBar(
                title = "MeowSync",
                navigationIcon = null, // home 无返回
                actions = {
                    PixelIconButton(
                        icon = PixelIcons.Search,
                        onClick = onOpenSearch,
                        contentDescription = "搜索",
                        boxed = false,
                    )
                    PixelIconButton(
                        icon = PixelIcons.Sliders,
                        onClick = onOpenSettings,
                        contentDescription = "设置",
                        boxed = false,
                    )
                },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // §6.3 quick action 条：每 Tab 顶部固定一条（两 tab 同一组入口）
            QuickActionsRow(
                downloadedTotal = downloadedTotal,
                onOpenDownloads = onOpenDownloads,
                onOpenHistory = onOpenHistory,
            )
            if (tab == HomeTab.LIBRARY && localPushBlocks.isNotEmpty()) {
                val reasons = localPushBlocks.values.toSet().map {
                    when (it) {
                        LocalPushBlock.TOO_LARGE -> "超过 256 KiB"
                        LocalPushBlock.INVALID_VALUE_OR_KEY -> "数据格式不支持"
                    }
                }
                PixelText("部分本地数据未同步：${reasons.joinToString("、")}", modifier = Modifier.padding(horizontal = 16.dp))
            }
            when (tab) {
                HomeTab.LIBRARY -> LibraryTab(
                    playlists = library,
                    recent = recent,
                    downloadedCounts = downloadedCounts,
                    tombstonedIds = tombstonedIds,
                    refreshing = syncing,
                    onRefresh = viewModel::syncNow,
                    onOpenPlaylist = onOpenPlaylist,
                    onPlayRecent = { i ->
                        homeScope.launch {
                            if (viewModel.playRecentAccepted(i)) onOpenPlayer()
                        }
                    },
                    onShowAllRecent = onOpenHistory,
                    onCreatePlaylist = { showCreateDialog = true },
                    onEditPlaylist = { brief ->
                        viewModel.loadPlaylistEditTarget(brief.playlistId) { target ->
                            editLibraryTarget = target
                        }
                    },
                    onDeletePlaylist = { brief -> pendingLibraryDelete = brief },
                    onMovePlaylist = { brief, dir ->
                        viewModel.moveLibraryPlaylist(brief.playlistId, dir)
                    },
                )
                HomeTab.ARCHIVES -> ArchivesTab(
                    state = archives,
                    downloadedCounts = downloadedCounts,
                    busy = busy,
                    pullRefreshing = archivesRefreshing,
                    onPullRefresh = viewModel::pullRefreshArchives,
                    onImport = { showImportDialog = true },
                    onOpenPlaylist = onOpenPlaylist,
                    onRetry = viewModel::refreshArchives,
                    onRefreshRow = viewModel::refreshServerPlaylist,
                    onDeleteRow = viewModel::deleteServerPlaylist,
                    onDownloadAll = viewModel::downloadServerPlaylist,
                )
            }
        }
    }

    if (showCreateDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                showCreateDialog = false
                viewModel.createLocalPlaylist(name)
            },
        )
    }

    editLibraryTarget?.let { target ->
        EditPlaylistDialog(
            initialName = target.name,
            initialCoverUrl = target.coverImgUrl,
            isBlankLocal = target.isBlankLocal,
            hasCustomCover = target.hasCustomCover,
            originName = target.originName,
            coverCandidates = target.coverCandidates,
            onDismiss = { editLibraryTarget = null },
            onConfirm = { input ->
                viewModel.updateLibraryPlaylist(target.playlistId, input) { ok ->
                    if (ok) editLibraryTarget = null
                }
            },
        )
    }

    pendingLibraryDelete?.let { brief ->
        PixelDialog(
            title = "从曲库移除",
            text = "将把《${brief.name.ifBlank { "(未命名歌单)" }}》从我的歌单库移除，并同步到 Web 端。",
            icon = PixelIcons.WarningDiamond,
            confirmLabel = "移除",
            onConfirm = {
                viewModel.deleteLibraryPlaylist(brief.playlistId)
                pendingLibraryDelete = null
            },
            dismissLabel = "取消",
            onDismiss = { pendingLibraryDelete = null },
            confirmDestructive = true,
        )
    }

    if (showImportDialog) {
        ImportPlaylistDialog(
            busy = busy,
            onDismiss = { showImportDialog = false },
            onConfirm = { input ->
                showImportDialog = false
                viewModel.importPlaylist(input)
            },
        )
    }
}

/** 下载卡 label：N>0 显示「本机下载 · N」，否则「本机下载」（JVM 直测，S-02） */
internal fun downloadsQuickLabel(downloadedTotal: Int): String =
    if (downloadedTotal > 0) "本机下载 · $downloadedTotal" else "本机下载"

/**
 * §6.3 quick action 条（Finamp：搜索在 app bar，quick actions 为补充入口）：
 * 两卡 [本机下载 · N, 播放历史]，40dp 紧凑条卡，整行居中限宽 QuickActions(560)。
 * 「本机下载」点明目的地=本机文件管理，与底栏「已下载」（服务端歌单）分域；
 * 「播放历史」与 HistoryScreen 顶栏标题逐字一致（S-02）。
 */
@Composable
private fun QuickActionsRow(
    downloadedTotal: Int,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    Row(
        modifier = Modifier
            .centeredMaxWidth(AdaptiveWidths.QuickActions)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        QuickActionCard(
            icon = PixelIcons.Download,
            label = downloadsQuickLabel(downloadedTotal),
            onClick = onOpenDownloads,
            modifier = Modifier.weight(1f),
        )
        QuickActionCard(
            icon = PixelIcons.Clock,
            label = "播放历史",
            onClick = onOpenHistory,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QuickActionCard(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PixelCard(onClick = onClick, modifier = modifier) {
        // 40dp 紧凑条卡（S-02）：左 18dp 图标 + 8dp + 单行 label（原 Column 大卡撤）
        Row(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = chromeIcon(icon),
                contentDescription = null, // 卡片合并朗读 label
                tint = chromeColor(PixelColors.pxPrimary),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            PixelText(
                text = label,
                style = PixelTypography.bodySm,
                color = PixelColors.pxText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Finamp `FinampSectionHeader` 对应物：左 `title` 档区块标题（可选 `caption`
 * 说明行，`caption` 档 `pxTextDim` 钉在标题正下方）+ 右侧动作槽
 * （「全部」/切换钮/导入钮）。横向内边距由调用方按容器（列表/网格）给定。
 */
@Composable
internal fun HomeSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    action: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            PixelText(
                text = title,
                style = PixelTypography.title,
                color = PixelColors.pxText,
                maxLines = 1,
            )
            if (caption != null) {
                // C-11：双行文本行距 2dp——title/caption 间留呼吸缝
                Spacer(Modifier.height(2.dp))
                PixelText(
                    text = caption,
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
        }
        action?.invoke(this)
    }
}

/**
 * 「本机已下载 x」行内徽标：1dp `pxPrimary` 同色描边 + `pxPrimary@12%` 底 +
 * `caption` 字（CJK 文案不走 8sp `chip`，共享 [PixelTag] 框架）。
 */
@Composable
internal fun DownloadedTag(count: Int) {
    PixelTag(label = "本机已下载 $count", color = PixelColors.pxPrimary)
}

/** 两种导航形态共用的 items（顺序 = HomeTab 序：0 我的歌单 / 1 已下载） */
private val HomeNavItems = listOf(
    PixelNavItem(
        icon = PixelIcons.Heart,
        label = "我的歌单",
        contentDescription = "我的歌单，与 Web 端同步",
        // themepack-decor-v2：槽名=manifest decor 键前缀，双态齐备才出立绘
        decorSlot = PixelDecor.SLOT_TAB_LIBRARY,
    ),
    PixelNavItem(
        icon = PixelIcons.Archive,
        label = "已下载",
        contentDescription = "已下载，服务端歌单与下载镜像",
        decorSlot = PixelDecor.SLOT_TAB_ARCHIVE,
    ),
)

private fun HomeTab.navIndex(): Int = if (this == HomeTab.LIBRARY) 0 else 1
private fun homeTabAt(index: Int): HomeTab = if (index == 0) HomeTab.LIBRARY else HomeTab.ARCHIVES

/** §6.3 底栏 Tab 条（Compact/Medium，AppScaffold bottomBar 挂载，仅 home 路由）→ `PixelNavBar` */
@Composable
fun HomeTabBar(
    selected: HomeTab,
    onSelect: (HomeTab) -> Unit,
) {
    PixelNavBar(
        items = HomeNavItems,
        selectedIndex = selected.navIndex(),
        onSelect = { onSelect(homeTabAt(it)) },
    )
}

/** Expanded 宽屏侧导航（AppScaffold content 左侧挂载，仅 home 路由）→ `PixelNavRail` */
@Composable
fun HomeNavRail(
    selected: HomeTab,
    onSelect: (HomeTab) -> Unit,
) {
    PixelNavRail(
        items = HomeNavItems,
        selectedIndex = selected.navIndex(),
        onSelect = { onSelect(homeTabAt(it)) },
    )
}

/**
 * §6.5 archives「从网易云 ID 导入」对话框：`PixelDialog` + `PixelTextField` 换皮，
 * 接受裸 id 或分享链接。PixelDialog 按钮无 enabled 槽——空输入/busy 由
 * onConfirm 内联 guard 拦截（原 AlertDialog 的禁用语义等价保留）。
 */
@Composable
private fun ImportPlaylistDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    PixelDialog(
        title = "导入网易云歌单",
        onDismiss = onDismiss,
        text = "输入网易云歌单 ID 或分享链接；导入后歌单保存在服务器，出现在「已下载」",
        confirmLabel = "导入",
        onConfirm = { if (!busy && input.isNotBlank()) onConfirm(input) },
        dismissLabel = "取消",
        onDismissClick = onDismiss,
    ) {
        PixelTextField(
            value = input,
            onValueChange = { input = it },
            label = "歌单 ID 或链接",
            placeholder = "123456789 或 music.163.com/playlist?id=…",
            singleLine = true,
            enabled = !busy,
            // IME Done 直交导入（复用确认钮 !busy + isNotBlank 门槛）
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = { if (!busy && input.isNotBlank()) onConfirm(input) },
            ),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun IpodCreatePlaylistOverlay(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var input by rememberSaveable { mutableStateOf("") }
    var fieldFocused by remember { mutableStateOf(false) }
    val wheelLocked = imeWheelLocked(fieldFocused)
    val canCreate = input.trim().isNotEmpty()
    val enabledButtons = listOf(true, canCreate)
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
                        1 -> if (canCreate) onConfirm(input.trim())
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
                title = "新建歌单",
                playing = LocalIpodPlaying.current,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                IpodText(
                    text = "创建空白本地歌单并同步到 Web 端",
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
                        onDone = { if (canCreate) onConfirm(input.trim()) },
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
                        label = "创建",
                        focused = resolvedFocus == 1,
                        enabled = canCreate,
                        primary = true,
                        onClick = {
                            focusedIndex = 1
                            if (canCreate) onConfirm(input.trim())
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun IpodImportPlaylistOverlay(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var input by rememberSaveable { mutableStateOf("") }
    var fieldFocused by remember { mutableStateOf(false) }
    val wheelLocked = imeWheelLocked(fieldFocused)
    val canImport = !busy && input.isNotBlank()
    val enabledButtons = listOf(true, canImport)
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
                        1 -> if (canImport) onConfirm(input)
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
                title = "导入歌单",
                playing = LocalIpodPlaying.current,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                IpodText(
                    text = "输入网易云歌单 ID 或分享链接，导入后将保存在「云端下载」",
                    style = IpodTypography.caption,
                    color = lcd.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                PixelTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = "123456789 或分享链接",
                    singleLine = true,
                    dense = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { if (canImport) onConfirm(input) },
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
                        label = "导入",
                        focused = resolvedFocus == 1,
                        enabled = canImport,
                        primary = true,
                        onClick = {
                            focusedIndex = 1
                            if (canImport) onConfirm(input)
                        },
                    )
                }
            }
        }
    }
}
