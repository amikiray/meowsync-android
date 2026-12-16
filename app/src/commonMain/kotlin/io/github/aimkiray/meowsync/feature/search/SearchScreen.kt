package io.github.aimkiray.meowsync.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistBrief
import io.github.aimkiray.meowsync.core.model.SuggestItem
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.player.SourcePickerSheet
import io.github.aimkiray.meowsync.feature.player.SourcePickerViewModel
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredContentPadding
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.AddToPlaylistSheet
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.Render
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.TrackMenuButton
import io.github.aimkiray.meowsync.ui.components.TrackRow
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.launchIpodListPlay
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelBadge
import io.github.aimkiray.meowsync.ui.pixel.PixelChip
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelSegmented
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.4/§6.7 search 屏：像素搜索条（ghost 返回键 + `PixelTextField` + 清空键）
 * 替代 M3 SearchBar——焦点态即展开态：输入框聚焦 = suggest 联想层，
 * 提交/收起钮/系统返回 = 收起 + 清焦点；hot 标签云 `PixelChip` × `FlowRow`；
 * 结果双段 `PixelSegmented`（单曲 cloudsearch / 歌单 search）；
 * 歌单行跳 `playlist/nc_<id>`。ViewModel 调用与 LazyColumn key 零改动。
 */
// common BackHandler（androidx.compose.ui.backhandler）挂 ExperimentalComposeUiApi
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: SearchViewModel = koinViewModel(),
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val hot by viewModel.hot.collectAsStateWithLifecycle()
    val searched by viewModel.searched.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    // S-04 当前曲高亮：结果行 TrackRow 的 isCurrent/isPlaying 数据源
    val queueState by viewModel.queueState.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    // download-refresh §5.4：行 ⋮「删除已下载」双闸查表 + 确认候选
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    var deleteTrackCandidate by remember { mutableStateOf<Track?>(null) }
    // 候选规格 B §E：行 ⋮「添加到歌单」picker 候选 + 目标曲暂存（deleteTrackCandidate 态范式同款）
    val addablePlaylists by viewModel.addablePlaylists.collectAsStateWithLifecycle()
    var addToPlaylistTarget by remember { mutableStateOf<Track?>(null) }
    // unlock-manual §6.4/换源矩阵 D6：search 屏自持 SourcePickerViewModel——
    // 行 ⋮ 可对任意结果曲开面板（绑/解绑是曲级写，player/queue 宿主同形态）
    val sourceVm: SourcePickerViewModel = koinViewModel()
    val sourcePickerState by sourceVm.pickerState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val playScope = rememberCoroutineScope()
    var barExpanded by rememberSaveable { mutableStateOf(false) }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }
    // 换源面板成败提示走本屏 snackbar 管线（与 viewModel.notice 同槽共栈）
    LaunchedEffect(sourceVm) {
        sourceVm.notice.collect { snackbarHostState.showSnackbar(it) }
    }

    // 收层收口：收起钮/系统返回/提交共用——焦点态即展开态，收起必须清焦点；
    // 否则输入框持焦残留，再点不触发 onFocusChanged → 联想层无法再展开
    val collapseBar = {
        barExpanded = false
        focusManager.clearFocus()
    }

    // 展开态系统返回 = 收建议层（原 M3 SearchBar 内建 BackHandler 语义平移）
    BackHandler(enabled = barExpanded) { collapseBar() }

    // 提交收口：联想点选/热搜 chip/IME Search 共走——提交 + 收层 + 清焦点
    val submitAndCollapse = { kw: String ->
        viewModel.submit(kw)
        collapseBar()
    }

    if (isIpodChrome()) {
        IpodSearchLcd(
            query = query,
            suggestions = suggestions,
            hot = hot,
            searched = searched,
            songs = songs,
            playlists = playlists,
            currentTrackId = queueState.current?.track?.id,
            isPlaying = isPlaying,
            snackbarHostState = snackbarHostState,
            onQueryChange = viewModel::onQueryChange,
            onSubmit = { kw -> viewModel.submit(kw) },
            onRetry = viewModel::retry,
            onPlayAt = { i ->
                playScope.launchIpodListPlay(play = { viewModel.playAtAccepted(i) }, openPlayer = onOpenPlayer)
            },
            onOpenPlaylist = onOpenPlaylist,
            downloadStates = downloadStates,
            overlayOpen = deleteTrackCandidate != null,
            onDismissOverlay = { deleteTrackCandidate = null },
            onDownloadTrack = viewModel::downloadTrack,
            onDeleteDownload = { deleteTrackCandidate = it },
        )
    } else {
    // S-04 首帧自动聚焦：仅「空查询且未搜过」的纯进场弹键盘；
    // 必须放在 Pixel 分支内——iPod 分支由 IpodSearchLcd 自持 FocusRequester，
    // 未挂载 Pixel SearchBarRow 时 requestFocus 会抛 FocusRequester is not initialized。
    LaunchedEffect(Unit) {
        if (query.isEmpty() && !searched) focusRequester.requestFocus()
    }
    Scaffold(
        // v4 §0#5：透明容器——壁纸在场透 main_bg，无壁纸透 AppScaffold 垫底 pxBg
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
        // 搜索带占 topBar 槽位——与其余屏 PixelTopBar 同位：顶到外层
        // 状态栏内边距下沿，不留内容区顶隙
        topBar = {
            SearchBarRow(
                query = query,
                expanded = barExpanded,
                onQueryChange = viewModel::onQueryChange,
                onExpandedChange = { barExpanded = it },
                onCollapse = collapseBar,
                onBack = onBack,
                onSubmit = submitAndCollapse,
                fieldModifier = Modifier.focusRequester(focusRequester),
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                // 外屏 372×428 + 键盘：IME 弹起时压缩结果区，输入框/suggest 不被遮
                .imePadding(),
        ) {

            // Column 第二子节点须 weight——fillMaxSize 会量满整列高度裁掉底部
            Box(Modifier.weight(1f)) {
                when {
                    // 空查询展开态回落热门区（S-04 连带守卫：自动聚焦弹 IME 后
                    // 直输即可，不渲染无内容的 SuggestList 空白区）
                    barExpanded && query.isNotBlank() -> SuggestList(
                        query = query,
                        suggestions = suggestions,
                        onPick = submitAndCollapse,
                    )
                    !searched -> HotSection(hot = hot, onPick = submitAndCollapse)
                    else -> SearchResults(
                        tabIndex = tabIndex,
                        onTabChange = { tabIndex = it },
                        songs = songs,
                        playlists = playlists,
                        currentTrackId = queueState.current?.track?.id,
                        isPlaying = isPlaying,
                        downloadStates = downloadStates,
                        onRetry = viewModel::retry,
                        onPlayAt = viewModel::playAt,
                        onPlayNext = viewModel::addNext,
                        onAddToQueue = viewModel::addToQueue,
                        onDownload = viewModel::downloadTrack,
                        onDeleteDownload = { deleteTrackCandidate = it },
                        onAddToPlaylist = { addToPlaylistTarget = it },
                        onSwitchSource = { sourceVm.openPicker(it) },
                        onOpenPlaylist = onOpenPlaylist,
                    )
                }
            }
        }
    }
    }

    // TrackMenuSheet「删除已下载」单曲轻确认（PlaylistScreen 同惯例——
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
    // 行选 = vm.addToPlaylist 写路径（notice 经屏顶 snackbar），sheet 行点即关惯例
    addToPlaylistTarget?.let { t ->
        AddToPlaylistSheet(
            playlists = addablePlaylists,
            onPick = { viewModel.addToPlaylist(t, it.playlistId) },
            onDismiss = { addToPlaylistTarget = null },
            onCreateAndAdd = { name -> viewModel.createPlaylistAndAdd(name, t) },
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
 * §6.7 顶栏内嵌搜索框：`pxSurface` 条带 + `2dp` 底边（PixelTopBar 同款骨架），
 * leading 收起/返回 ghost 键（收起态 = 收建议层 + 清焦点），trailing 清空键。
 * `PixelTextField` 无 label——placeholder 承载搜索提示；IME = Search 提交。
 *
 * themepack-visual-v3 §0#10 同款（评审增补收口）：`mainBgPath` 在场 →
 * 透明底 + 藏 `2dp` 分割线——PixelTopBar 同口径判定（QQ
 * `skin_topbar_bg_color=#00000000` 语义：搜索条直通地板色/壁纸，
 * 实底 `pxSurface` 会成一条与透明顶栏族割裂的色带）；无壁纸原样。
 */
@Composable
private fun SearchBarRow(
    query: String,
    expanded: Boolean,
    onQueryChange: (String) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    onCollapse: () -> Unit,
    onBack: () -> Unit,
    onSubmit: (String) -> Unit,
    // 屏侧拼接输入框修饰（S-04 FocusRequester 首帧聚焦），并到字段链首
    fieldModifier: Modifier = Modifier,
) {
    // v3 §0#10/§1 评审增补：与 PixelTopBar 同款透明化判定（槽位存在性，
    // 不取 painter Success——与 PixelTopBar 行为一致；底图失败时 Scaffold
    // pxBg 兜底，透明栏透地板色可接受）
    val transparentBar = LocalPixelDecor.current.mainBgPath != null
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (transparentBar) Color.Transparent else chromeColor(PixelColors.pxSurface),
            )
            // C-2：壳层常驻 0-inset，搜索条自持 statusBars（透明底也垫到壁纸下）
            .statusBarsPadding(),
    ) {
        Row(
            Modifier
                .centeredMaxWidth(AdaptiveWidths.List)
                .heightIn(min = 56.dp)
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelIconButton(
                icon = PixelIcons.ArrowLeft,
                onClick = { if (expanded) onCollapse() else onBack() },
                contentDescription = if (expanded) "收起" else "返回",
                boxed = false,
            )
            PixelTextField(
                value = query,
                // 输入即展开联想层（M3 InputField 输入再展开语义）
                onValueChange = {
                    onQueryChange(it)
                    onExpandedChange(true)
                },
                modifier = fieldModifier
                    .weight(1f)
                    .padding(vertical = 4.dp)
                    // 焦点态即展开态：聚焦展开、失焦收起
                    .onFocusChanged { onExpandedChange(it.hasFocus) },
                placeholder = "搜索歌曲或歌单",
                singleLine = true,
                dense = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit(query) }),
            )
            if (query.isNotEmpty()) {
                PixelIconButton(
                    icon = PixelIcons.Close,
                    onClick = { onQueryChange("") },
                    contentDescription = "清空",
                    boxed = false,
                )
            }
        }
        // 装饰激活态藏底部分割线——同 PixelTopBar：壁纸直通搜索条下缘，
        // 2dp 硬线会把地板色带切成两段
        if (!transparentBar) {
            PixelDivider(thickness = 2.dp)
        }
    }
}

/** 展开态 = suggest 联想列表（§13.4）：空联想 + 非空词 → 补「搜索『kw』」行 */
@Composable
private fun SuggestList(
    query: String,
    suggestions: List<SuggestItem>,
    onPick: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = centeredContentPadding(maxWidth, AdaptiveWidths.List),
        ) {
            if (suggestions.isEmpty() && query.isNotBlank()) {
                item(key = "suggest_submit") {
                    SuggestRow(
                        label = "搜索「$query」",
                        onClick = { onPick(query) },
                    )
                }
            }
            itemsIndexed(
                suggestions,
                // suggest 回包可撞同 keyword+type——index 入 key 防重复 key 崩溃
                key = { i, it -> "$i:${it.keyword}:${it.type ?: 0}" },
            ) { _, item ->
                SuggestRow(
                    label = item.keyword,
                    onClick = { onPick(item.keyword) },
                )
            }
            item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun SuggestRow(label: String, onClick: () -> Unit) {
    PixelListItem(
        headline = label,
        leading = {
            Icon(
                chromeIcon(PixelIcons.Search),
                contentDescription = null,
                tint = chromeColor(PixelColors.pxTextDim),
                modifier = Modifier.size(18.dp),
            )
        },
        onClick = onClick,
    )
}

/** §13.4/§6.7 hot 标签云（search_hot，未搜索态的引导区）：PixelChip × FlowRow */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HotSection(
    hot: List<io.github.aimkiray.meowsync.core.model.SearchHotItem>,
    onPick: (String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .centeredMaxWidth(AdaptiveWidths.List)
            // C-12：页缘统一 12dp
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PixelText(
                text = "热门搜索",
                style = PixelTypography.title,
                color = PixelColors.pxPrimary,
            )
            Spacer(Modifier.width(8.dp))
            PixelBadge("HOT", color = PixelColors.pxWarn)
        }
        Spacer(Modifier.height(12.dp))
        if (hot.isEmpty()) {
            EmptyState(
                icon = PixelIcons.Music,
                title = "输入关键词搜索",
                subtitle = "支持歌曲、歌单",
                modifier = Modifier.fillMaxWidth().height(240.dp),
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                hot.forEach { item ->
                    PixelChip(
                        label = item.first,
                        onClick = { onPick(item.first) },
                        // 触控垫收窄到 chip 视觉高：行距与横向 8dp 同距
                        minHeight = 24.dp,
                    )
                }
            }
        }
    }
}

/** 结果双段切换（§6.7 `PixelSegmented`）：单曲 / 歌单（§13.4） */
@Composable
private fun SearchResults(
    tabIndex: Int,
    onTabChange: (Int) -> Unit,
    songs: ScreenState<List<io.github.aimkiray.meowsync.core.model.Track>>,
    playlists: ScreenState<List<NeteasePlaylistBrief>>,
    currentTrackId: String?,
    isPlaying: Boolean,
    downloadStates: Map<String, DownloadState>,
    onRetry: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onPlayNext: (io.github.aimkiray.meowsync.core.model.Track) -> Unit,
    onAddToQueue: (io.github.aimkiray.meowsync.core.model.Track) -> Unit,
    onDownload: (io.github.aimkiray.meowsync.core.model.Track) -> Unit,
    onDeleteDownload: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    // 换源矩阵 D6：行 ⋮「换源」入口回调透传（宿主置 sourceVm 开屏态）
    onSwitchSource: (Track) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        PixelSegmented(
            options = listOf("单曲", "歌单"),
            selected = tabIndex,
            onSelect = onTabChange,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .centeredMaxWidth(360.dp),
        )
        // 分段条之下的列表区须 weight——fillMaxSize 会量满整列高度裁底
        BoxWithConstraints(Modifier.weight(1f)) {
            val listPadding = centeredContentPadding(maxWidth, AdaptiveWidths.List)
            when (tabIndex) {
                0 -> songs.Render(onRetry = onRetry) { list ->
                    if (list.isEmpty()) {
                        EmptyState(icon = PixelIcons.Music, title = "没有找到相关歌曲")
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
                            itemsIndexed(list, key = { i, t -> "$i:${t.id}" }) { i, track ->
                                TrackRow(
                                    track = track,
                                    // S-04：命中当前曲 → 左主色条+波形（非 current
                                    // 行 isPlaying 不生效，TrackRow 内 && 门控）
                                    isCurrent = track.id == currentTrackId,
                                    isPlaying = isPlaying,
                                    onClick = { onPlayAt(i) },
                                    trailing = {
                                        TrackMenuButton(
                                            track = track,
                                            onPlayNext = { onPlayNext(track) },
                                            onAddToQueue = { onAddToQueue(track) },
                                            onDownload = { onDownload(track) },
                                            downloadState = downloadStates[track.id],
                                            onDeleteDownload = { onDeleteDownload(track) },
                                            onAddToPlaylist = { onAddToPlaylist(track) },
                                            onSwitchSource = { onSwitchSource(track) },
                                        )
                                    },
                                )
                            }
                            item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
                        }
                    }
                }
                else -> playlists.Render(onRetry = onRetry) { list ->
                    if (list.isEmpty()) {
                        EmptyState(icon = PixelIcons.Music, title = "没有找到相关歌单")
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
                            itemsIndexed(list, key = { i, pl -> "$i:${pl.id}" }) { _, pl ->
                                PlaylistResultRow(
                                    playlist = pl,
                                    onClick = {
                                        onOpenPlaylist(PlaylistIdCodec.encodeNc(pl.id))
                                    },
                                )
                            }
                            item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
                        }
                    }
                }
            }
        }
    }
}

/** 歌单结果行：`PixelListItem`（48 封面 + marquee 歌单名 + meta + chevron） */
@Composable
private fun PlaylistResultRow(playlist: NeteasePlaylistBrief, onClick: () -> Unit) {
    PixelListItem(
        headline = playlist.name.ifBlank { "(未命名歌单)" },
        supporting = listOfNotNull(
            playlist.trackCount?.let { "$it 首" },
            playlist.creator?.nickname?.takeIf { it.isNotBlank() }?.let { "by $it" },
        ).joinToString(" · ").ifBlank { "歌单" },
        leading = {
            CoverImage(
                // base 喂白名单图床 /img-proxy 包装（ytimg 等直连会裂图）
                url = coverThumbUrl(
                    playlist.coverImgUrl,
                    96,
                    LocalServerUrlProvider.current,
                ),
                modifier = Modifier.size(48.dp),
                contentDescription = null,
            )
        },
        trailing = {
            Icon(
                chromeIcon(PixelIcons.ChevronRight),
                contentDescription = null,
                tint = chromeColor(PixelColors.pxTextDim),
                modifier = Modifier.size(16.dp),
            )
        },
        onClick = onClick,
    )
}
