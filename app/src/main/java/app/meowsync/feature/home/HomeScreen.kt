package app.meowsync.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.meowsync.ui.adaptive.AdaptiveWidths
import app.meowsync.ui.adaptive.centeredMaxWidth
import app.meowsync.ui.pixel.PixelCard
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelDialog
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelNavBar
import app.meowsync.ui.pixel.PixelNavItem
import app.meowsync.ui.pixel.PixelNavRail
import app.meowsync.ui.pixel.PixelSnackbarHost
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTextField
import app.meowsync.ui.pixel.PixelTopBar
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.pixelFrame

/**
 * §13.4/§6.3 home 屏：`PixelTopBar`（title=MeowSync，搜索/设置 ghost 图标，
 * D-9 `WindowInsets(0)` 由 PixelTopBar 默认值承接）+ 固定 quick action 条
 * （下载/历史两卡，居中限宽 560）+ 双 Tab 内容区。Tab 条本身挂在 AppScaffold bottomBar
 * （MiniPlayerSlot 之下），选中态由壳层 `homeTab` 持有并透传。
 *
 * §6.5：导入入口由 FAB 迁入 ArchivesTab 区块头「导入」`PixelButton(Small)`；
 * 导入对话框换 `PixelDialog` 皮（输入/按钮逻辑不变）。
 */
@Composable
fun HomeScreen(
    tab: HomeTab,
    onOpenPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val archives by viewModel.archives.collectAsStateWithLifecycle()
    val recent by viewModel.recentTracks.collectAsStateWithLifecycle()
    val downloadedCounts by viewModel.downloadedCounts.collectAsStateWithLifecycle()
    val downloadedTotal by viewModel.downloadedTotal.collectAsStateWithLifecycle()
    val syncing by viewModel.syncing.collectAsStateWithLifecycle()
    val archivesRefreshing by viewModel.archivesRefreshing.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val tombstonedIds by viewModel.tombstonedIds.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showImportDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        containerColor = Color.Transparent, // 透出 AppScaffold 的 pxBg+扫描线底衬
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
        topBar = {
            PixelTopBar(
                title = "MeowSync",
                navigationIcon = null, // home 无返回
                windowInsets = WindowInsets(0), // D-9：insets 置空约定原样保留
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
            when (tab) {
                HomeTab.LIBRARY -> LibraryTab(
                    playlists = library,
                    recent = recent,
                    downloadedCounts = downloadedCounts,
                    tombstonedIds = tombstonedIds,
                    refreshing = syncing,
                    onRefresh = viewModel::syncNow,
                    onOpenPlaylist = onOpenPlaylist,
                    onPlayRecent = { i -> viewModel.playRecent(i); onOpenPlayer() },
                    onShowAllRecent = onOpenHistory,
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

/** 下载卡 caption：N>0 显示「下载 · N」，否则「下载」（JVM 直测） */
internal fun downloadsQuickLabel(downloadedTotal: Int): String =
    if (downloadedTotal > 0) "下载 · $downloadedTotal" else "下载"

/**
 * §6.3 quick action 条（Finamp：搜索在 app bar，quick actions 为补充入口）：
 * 两卡 [下载 · N, 历史]，整行居中限宽 QuickActions(560)。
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
            .padding(horizontal = 16.dp, vertical = 8.dp),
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
            label = "历史",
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
        Column(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null, // 卡片合并朗读 label
                tint = PixelColors.pxPrimary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.height(6.dp))
            PixelText(
                text = label,
                style = PixelTypography.caption,
                color = PixelColors.pxTextDim,
                maxLines = 1,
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
 * `caption` 字（CJK 文案不走 8sp `chip`，对齐 TrackRow 内 SourceTag 口径）。
 */
@Composable
internal fun DownloadedTag(count: Int) {
    val color = PixelColors.pxPrimary
    Box(
        Modifier.pixelFrame(
            shape = PixelCornerShape(steps = 2, step = 1.dp),
            backgroundColor = color.copy(alpha = 0.12f),
            borderColor = color,
            borderWidth = 1.dp,
        ),
    ) {
        PixelText(
            text = "本机已下载 $count",
            style = PixelTypography.caption,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

/** 两种导航形态共用的 items（顺序 = HomeTab 序：0 本地歌单 / 1 云端歌单） */
private val HomeNavItems = listOf(
    PixelNavItem(
        icon = PixelIcons.ListBox,
        label = "本地歌单",
        contentDescription = "本地歌单，与 Web 端同步",
    ),
    PixelNavItem(
        icon = PixelIcons.Cloud,
        label = "云端歌单",
        contentDescription = "云端歌单，服务端歌单与下载镜像",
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
        text = "输入网易云歌单 ID 或分享链接；导入后歌单保存在服务器，出现在「云端歌单」",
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
