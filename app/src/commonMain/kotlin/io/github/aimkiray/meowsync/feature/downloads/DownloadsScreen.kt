package io.github.aimkiray.meowsync.feature.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.feature.onboarding.LocalNavEntryId
import io.github.aimkiray.meowsync.feature.onboarding.popOrHome
import io.github.aimkiray.meowsync.ui.nav.routeBase
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredSideInset
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.GhostTextAction
import io.github.aimkiray.meowsync.ui.components.LocalDownloadedCovers
import io.github.aimkiray.meowsync.ui.components.PixelTag
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdRowMinHeight
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.launchIpodListPlay
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelCard
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelProgressBar
import io.github.aimkiray.meowsync.ui.pixel.PixelSettingTile
import io.github.aimkiray.meowsync.ui.pixel.PixelSwitch
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTopBar
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.pixelFrame
import org.koin.compose.viewmodel.koinViewModel

/**
 * §11.5/§6.14 下载管理屏（downloads 路由）：`downloads` Flow 驱动列表——
 * 曲名/艺人、状态徽标、分段进度条、大小；暂停/继续/删除单行；
 * 顶部「仅 Wi-Fi」开关、Finamp `downloads_overview.dart` 式汇总卡
 * （「重试失败」「全部取消」迁入卡内右下）；COMPLETED 行点击 → 即点即播（单曲队列）。
 *
 * 像素换皮（W6）：`PixelTopBar`（C-2 自持 statusBars 默认——壳层常驻 0-inset）、
 * `PixelSettingTile`+`PixelSwitch` 顶部开关、状态 = Spin loader/Check/
 * SquareAlert 徽标（§6.14 图标组）、`PixelProgressBar` 行底 6dp、
 * `PixelDialog` 双确认框。ViewModel 调用与导航契约零改动。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DownloadsScreen(
    navController: NavController,
    onOpenPlayer: () -> Unit,
    viewModel: DownloadsViewModel = koinViewModel(),
) {
    // S15：与其余屏同口径的 lifecycle 收集（切后台不白跑 combine）
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playScope = rememberCoroutineScope()
    val entryId = LocalNavEntryId.current
    val currentEntry by navController.currentBackStackEntryAsState()
    val isDownloadsTop = routeBase(currentEntry?.destination?.route) == "downloads"
    val canPop = isDownloadsTop && navController.previousBackStackEntry != null
    // 通知单栈落地（previousBackStackEntry==null）时系统返回键回 home 而非直接退出应用
    BackHandler(enabled = isDownloadsTop && !canPop) { navController.popOrHome(entryId) }
    var showClearAllDialog by rememberSaveable { mutableStateOf(false) }
    var deleteCandidate by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(deleteCandidate, uiState.loaded, uiState.rows) {
        if (!uiState.loaded) return@LaunchedEffect
        val candidate = deleteCandidate ?: return@LaunchedEffect
        if (uiState.rows.none { it.trackId == candidate }) {
            deleteCandidate = null
        }
    }

    if (isIpodChrome()) {
        val overlayOpen = showClearAllDialog || deleteCandidate != null
        IpodDownloadsLcd(
            uiState = uiState,
            overlayOpen = overlayOpen,
            onDismissOverlay = {
                showClearAllDialog = false
                deleteCandidate = null
            },
            onRetryFailed = viewModel::retryFailed,
            onCancelAll = { showClearAllDialog = true },
            onPlay = { row ->
                playScope.launchIpodListPlay(
                    play = { viewModel.playDownloadedAccepted(row) },
                    openPlayer = onOpenPlayer,
                )
            },
            onPause = viewModel::pause,
            onResume = viewModel::resume,
            onCancel = { deleteCandidate = it },
        )
    } else {
    Scaffold(
        // v4 §0#5：透明容器——壁纸在场透 main_bg，无壁纸透 AppScaffold 垫底 pxBg
        containerColor = Color.Transparent,
        topBar = {
            PixelTopBar(
                title = "下载管理",
                // downloads 可作通知落地 startDestination——栈空时回 home 而非退壳
                onNavigation = { navController.popOrHome(entryId) },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val side = centeredSideInset(maxWidth, AdaptiveWidths.List)
            Column(Modifier.fillMaxSize()) {
                // ── 仅 Wi-Fi 开关（重试/全部取消已迁入汇总卡）──
                PixelSettingTile(
                    headline = "仅 Wi-Fi 下载",
                    modifier = Modifier.padding(horizontal = side),
                    trailing = {
                        PixelSwitch(
                            checked = uiState.wifiOnly,
                            onCheckedChange = viewModel::setWifiOnly,
                        )
                    },
                    onClick = { viewModel.setWifiOnly(!uiState.wifiOnly) },
                )
                PixelDivider()

                when {
                    // S13：首帧 combine 未发射 → Loading，不再闪空态文案
                    !uiState.loaded -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        PixelLoader(style = PixelLoaderStyle.Spin, loadingLabel = "加载中")
                    }
                    uiState.rows.isEmpty() -> {
                        PixelEmptyState(
                            icon = PixelIcons.Download,
                            title = "暂无下载任务",
                            supporting = "在歌单或曲目菜单中点「下载到本机」",
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = side),
                        ) {
                        // §6.14 Finamp downloads_overview 汇总块——随列表滚走，给小屏留行高
                        item(contentType = "summary") {
                            DownloadsSummary(
                                completed = uiState.rows.count {
                                    it.state == DownloadState.COMPLETED
                                },
                                completedBytes = uiState.rows
                                    .filter { it.state == DownloadState.COMPLETED }
                                    .sumOf { it.bytes },
                                inFlight = uiState.inFlightCount,
                                showRetry = uiState.hasRetryableFailed,
                                onRetryFailed = viewModel::retryFailed,
                                onCancelAll = { showClearAllDialog = true },
                            )
                        }
                        items(uiState.rows, key = { it.trackId }) { row ->
                            DownloadRow(
                                row = row,
                                onPause = { viewModel.pause(row.trackId) },
                                onResume = { viewModel.resume(row.trackId) },
                                onCancel = { deleteCandidate = row.trackId },
                                // 本地文件已落盘——即点即播，不再二次确认
                                onClick = { viewModel.playDownloaded(row) },
                                clickEnabled = row.state == DownloadState.COMPLETED,
                            )
                            PixelDivider()
                        }
                        item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
                        }
                    }
                }
            }
        }
    }
    }

    if (showClearAllDialog) {
        PixelDialog(
            title = "全部取消",
            text = "将删除全部下载任务与本机下载文件，确定继续？",
            icon = PixelIcons.WarningDiamond,
            confirmLabel = "全部取消",
            onConfirm = { viewModel.cancelAll(); showClearAllDialog = false },
            confirmDestructive = true,
            dismissLabel = "返回",
            onDismiss = { showClearAllDialog = false },
        )
    }

    // 单行删除轻确认——下载文件随任务一并删除，误触点 X 不可恢复
    deleteCandidate?.let { id ->
        val row = uiState.rows.firstOrNull { it.trackId == id }
        PixelDialog(
            title = "删除下载任务",
            text = "将删除「${row?.title ?: id}」的下载任务与已下载文件，确定继续？",
            icon = PixelIcons.WarningDiamond,
            confirmLabel = "删除",
            onConfirm = { viewModel.cancel(id); deleteCandidate = null },
            confirmDestructive = true,
            dismissLabel = "取消",
            onDismiss = { deleteCandidate = null },
        )
    }
}

/**
 * §6.14 顶部汇总块：`PixelCard` 内「已下载 N 首 · X MB」+ 进行中计数；
 * 卡内下方右侧「重试失败」「全部取消」Ghost 动作（原顶部独立行迁入——
 * phone 实宽 ≈332dp，与汇总文案同行会挤压截断）。
 */
@Composable
private fun DownloadsSummary(
    completed: Int,
    completedBytes: Long,
    inFlight: Int,
    /**
     * 有可重试 FAILED 行才渲「重试失败」（F-01：`hasRetryableFailed`——
     * 与行级/引擎批量过滤同一 `downloadErrorRetryable` 谓词源）；
     * 无失败或仅剩确定性败行（AUTH/UNPLAYABLE/4xx）时入口不挂——
     * 必败重试是死入口
     */
    showRetry: Boolean,
    onRetryFailed: () -> Unit,
    onCancelAll: () -> Unit,
) {
    PixelCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = chromeIcon(PixelIcons.Download),
                contentDescription = null,
                tint = chromeColor(PixelColors.pxPrimary),
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            PixelText(
                text = "已下载 $completed 首 · ${formatBytes(completedBytes)}",
                style = PixelTypography.bodySm,
                color = PixelColors.pxText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (inFlight > 0) {
                PixelText(
                    text = "$inFlight 进行中",
                    style = PixelTypography.caption,
                    color = PixelColors.pxInfo,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        // v5 §0#12：动作行整体闸——无重试且无进行中时整行不渲，
        // 卡内不再留 48dp 高动作槽空洞；「全部取消」仅进行中可点
        if (showRetry || inFlight > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showRetry) {
                    GhostTextAction(
                        label = "重试失败",
                        onClick = onRetryFailed,
                    )
                }
                if (inFlight > 0) {
                    GhostTextAction(
                        label = "全部取消",
                        onClick = onCancelAll,
                        color = PixelColors.pxError,
                    )
                }
            }
        }
    }
}

/**
 * §6.14 下载行：占位封面块 + marquee 曲名/艺人 + 状态徽标（Spin/Check/
 * 方形警示牌）+ 行底 6dp `PixelProgressBar` + 行操作；大小文案按
 * [downloadSizeSlot] 落位（副标题末尾 / 进度条右侧 / 错误行右侧）。
 * 布局复刻 `PixelListItem` 槽位节奏（12dp 横垫、leading 48、trailing 组）。
 */
@Composable
private fun DownloadRow(
    row: DownloadRowUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onClick: () -> Unit,
    clickEnabled: Boolean,
) {
    // S6：COMPLETED 副工件备注（noteText）占同一行槽但不上错误色
    val slot = downloadSizeSlot(row.inFlight, row.errorText != null || row.noteText != null)
    val ipod = isIpodChrome()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = IpodLcdRowMinHeight)
            // 非 COMPLETED 行点击无语义——关 clickable 消无效水波纹
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = clickEnabled,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 封面槽：已下载 .cover 工件（LocalDownloadedCovers）优先；
            // 无工件（含未注入环境）回退 §6.19 像素占位块（pxSurfaceHi + 图标）
            val cover = LocalDownloadedCovers.current?.coverUri(row.trackId)
            if (cover != null) {
                CoverImage(
                    url = cover,
                    modifier = Modifier.size(48.dp),
                    steps = 2,
                    contentDescription = null,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .then(
                            if (ipod) {
                                Modifier.background(LocalIpodColors.current.surface)
                            } else {
                                Modifier.pixelFrame(
                                    shape = PixelCornerShape(steps = 2, step = 2.dp),
                                    backgroundColor = PixelColors.pxSurfaceHi,
                                    borderColor = PixelColors.pxBorder,
                                    borderWidth = 1.dp,
                                )
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = chromeIcon(PixelIcons.Download),
                        contentDescription = null,
                        tint = if (ipod) {
                            LocalIpodColors.current.textSecondary.copy(alpha = 0.45f)
                        } else {
                            PixelColors.pxBorder.copy(alpha = 0.4f)
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                PixelMarquee(
                    text = row.title,
                    style = PixelTypography.body,
                    color = PixelColors.pxText,
                )
                downloadSubtitleLine(row.subtitle, row.sizeText, slot)?.let { line ->
                    // v6 E-2：主/副标题缝补 2dp（对齐 PixelListItem 主副行节奏）
                    Spacer(Modifier.height(2.dp))
                    PixelText(
                        text = line,
                        style = PixelTypography.bodySm,
                        color = PixelColors.pxTextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            DownloadStatus(row)
            RowActions(row = row, onPause = onPause, onResume = onResume, onCancel = onCancel)
        }

        if (row.inFlight) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PixelProgressBar(
                    progress = { row.progress },
                    modifier = Modifier
                        .weight(1f)
                        // S11：进度条范围语义——负值哨兵（RUNNING 无总长）报不定态
                        .semantics {
                            progressBarRangeInfo = downloadProgressRangeInfo(row.progress)
                        },
                    height = 6.dp,
                    // 状态语义（§2.1）：进行中 pxInfo，排队/暂停压暗
                    color = if (row.state == DownloadState.RUNNING) {
                        PixelColors.pxInfo
                    } else {
                        PixelColors.pxTextDim
                    },
                )
                Spacer(Modifier.width(8.dp))
                PixelText(
                    text = row.sizeText,
                    style = PixelTypography.mono,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
        }

        // 状态说明行：FAILED/PAUSED 错误文案红字；COMPLETED 副工件备注低度灰字
        // （常态大小已并入副标题/进度条右，不再单列——本槽只在有文案时出现）
        val statusLine = row.errorText ?: row.noteText
        if (statusLine != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PixelText(
                    text = statusLine,
                    style = PixelTypography.caption,
                    color = if (row.errorText != null) {
                        PixelColors.pxError
                    } else {
                        PixelColors.pxTextDim
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (slot == DownloadSizeSlot.ErrorLine) {
                    PixelText(
                        text = row.sizeText,
                        style = PixelTypography.mono,
                        color = PixelColors.pxTextDim,
                    )
                }
            }
        }
    }
}

/**
 * §6.14 状态指示：RUNNING=`PixelLoader`(Spin) pxInfo、COMPLETED=`Check` 绿、
 * FAILED=SquareAlert 红徽标、排队/暂停/取消=暗色 `StateTag`。
 */
@Composable
private fun DownloadStatus(row: DownloadRowUi) {
    // S11：状态徽标语义——TalkBack 读「排队中/下载中/已暂停/已完成/失败/已取消」
    //（PixelLoader 自带 stateDescription=loadingLabel；其余分支由本槽承载）
    when (row.state) {
        DownloadState.RUNNING -> PixelLoader(
            style = PixelLoaderStyle.Spin,
            color = PixelColors.pxInfo,
            loadingLabel = row.stateLabel,
            // Spin 自带 16dp 内垫——限 48dp 槽位得居中 ~16dp 步进菊花
            modifier = Modifier.size(48.dp),
        )
        else -> Box(
            Modifier
                .size(48.dp)
                .semantics { stateDescription = row.stateLabel },
            contentAlignment = Alignment.Center,
        ) {
            when (row.state) {
                DownloadState.COMPLETED -> Icon(
                    imageVector = chromeIcon(PixelIcons.Check),
                    contentDescription = null,
                    tint = chromeColor(PixelColors.pxPrimary),
                    modifier = Modifier.size(20.dp),
                )
                DownloadState.FAILED -> PixelTag(
                    label = row.stateLabel,
                    color = PixelColors.pxError,
                    icon = PixelIcons.SquareAlert,
                    contentPadding = DownloadStateTagPadding,
                )
                else -> PixelTag(
                    label = row.stateLabel,
                    color = PixelColors.pxTextDim,
                    contentPadding = DownloadStateTagPadding,
                )
            }
        }
    }
}

/**
 * 行操作：暂停/继续/重试 + 恒在「删除」——ghost 图标钮（§5.2 boxed=false）。
 * F-03：FAILED 且 retryable=false（AUTH/UNPLAYABLE/4xx 确定性败）不渲
 * 「重试必败」死入口——归因其 errorText 红字文案自明，行上只留「删除」；
 * 对位 `ScreenState.Error(retryable=false)` 不给重试钮的既有口径。
 */
@Composable
private fun RowActions(
    row: DownloadRowUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    // S11：同表多行同名操作钮不可辨——描述带曲名（「暂停 晴天」「删除 晴天」）
    when (row.state) {
        DownloadState.QUEUED, DownloadState.RUNNING -> {
            PixelIconButton(
                icon = PixelIcons.Pause,
                onClick = onPause,
                contentDescription = "暂停 ${row.title}",
                boxed = false,
            )
        }
        DownloadState.PAUSED -> {
            PixelIconButton(
                icon = PixelIcons.Play,
                onClick = onResume,
                contentDescription = "继续 ${row.title}",
                boxed = false,
            )
        }
        DownloadState.FAILED -> {
            // F-03：retryable=false（AUTH/UNPLAYABLE/4xx）重试必再败——
            // 不渲 Refresh 死入口；errorLabel 归因文案已在错误行给出
            if (row.retryable) {
                PixelIconButton(
                    icon = PixelIcons.Refresh,
                    onClick = onResume,
                    contentDescription = "重试 ${row.title}",
                    boxed = false,
                )
            }
        }
        DownloadState.COMPLETED -> Unit   // 完成行无暂停/继续/重试动作
    }
    PixelIconButton(
        icon = PixelIcons.Close,
        onClick = onCancel,
        contentDescription = "删除 ${row.title}",
        boxed = false,
    )
}

/**
 * 行内状态徽标 `PixelTag` 的原 `StateTag` 内边距口径（横 5dp——
 * 比多数派 caption 徽标 4dp 横垫宽 1dp，微差经 `contentPadding` 保留）。
 */
private val DownloadStateTagPadding = PaddingValues(horizontal = 5.dp, vertical = 2.dp)

/** 行底进度条范围语义（S11）：负值哨兵（RUNNING 无总长）→ 不定态，否则 0..1 定值区间。 */
internal fun downloadProgressRangeInfo(progress: Float): ProgressBarRangeInfo =
    if (progress < 0f) {
        ProgressBarRangeInfo.Indeterminate
    } else {
        ProgressBarRangeInfo(progress, 0f..1f)
    }

/** 大小文案落位：进行中→进度条右侧；有错误→错误行右侧；常态→并入副标题 */
internal enum class DownloadSizeSlot { Subtitle, Progress, ErrorLine }

internal fun downloadSizeSlot(inFlight: Boolean, hasError: Boolean): DownloadSizeSlot = when {
    inFlight -> DownloadSizeSlot.Progress
    hasError -> DownloadSizeSlot.ErrorLine
    else -> DownloadSizeSlot.Subtitle
}

/** 副标题行：Subtitle 槽 = 「副标题 · 大小」（副标题空则只显大小）；其余槽仅副标题（空→null 不渲染） */
internal fun downloadSubtitleLine(subtitle: String, sizeText: String, slot: DownloadSizeSlot): String? =
    if (slot == DownloadSizeSlot.Subtitle) {
        listOf(subtitle, sizeText).filter { it.isNotBlank() }.joinToString(" · ")
    } else {
        subtitle.takeIf { it.isNotBlank() }
    }
