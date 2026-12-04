package io.github.aimkiray.meowsync.feature.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.player.SourcePickerSheet
import io.github.aimkiray.meowsync.feature.player.SourcePickerViewModel
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredContentPadding
import io.github.aimkiray.meowsync.ui.components.AddToPlaylistSheet
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.TrackMenuButton
import io.github.aimkiray.meowsync.ui.components.TrackRow
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.launchIpodListPlay
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTopBar
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.4/§6.15 history 屏：两个列表——「最近歌单」(`doc:meowsync-playlist-history`)
 * + 「最近曲目」(`doc:meowsync-play-history`)，均来自 `synced_kv` 直通。
 * 歌单行跳 `playlist/lib_<id>`；曲行点击 = 整条历史成队播放。
 *
 * W4 像素换皮：`PixelTopBar`（C-2 自持 statusBars 默认——壳层常驻 0-inset）+ §6.11 同款 sticky caption
 * 节头（`pxBg@0.85` 半透遮罩盖滚动内容）+ `PixelListItem` 歌单行 + `TrackRow` 曲行。
 * ViewModel 调用与 LazyColumn key 零改动。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: HistoryViewModel = koinViewModel(),
) {
    val tracks by viewModel.recentTracks.collectAsStateWithLifecycle()
    val playlists by viewModel.recentPlaylists.collectAsStateWithLifecycle()
    val queueState by viewModel.queueState.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    // download-refresh §5.4：行 ⋮「删除已下载」双闸查表 + 确认候选
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    var deleteTrackCandidate by remember { mutableStateOf<Track?>(null) }
    // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」picker 候选 + 目标曲暂存
    val addablePlaylists by viewModel.addablePlaylists.collectAsStateWithLifecycle()
    var addToPlaylistTarget by remember { mutableStateOf<Track?>(null) }
    // unlock-manual §6.4/换源矩阵 D6：history 屏自持 SourcePickerViewModel——
    // 行 ⋮ 可对任意历史曲开面板（绑/解绑是曲级写，player/queue 宿主同形态）
    val sourceVm: SourcePickerViewModel = koinViewModel()
    val sourcePickerState by sourceVm.pickerState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val playScope = rememberCoroutineScope()
    val currentId = queueState.current?.track?.id

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.openPlaylist.collect { onOpenPlaylist(it) }
    }
    // 换源面板成败提示走本屏 snackbar 管线（与 viewModel.notice 同槽共栈）
    LaunchedEffect(sourceVm) {
        sourceVm.notice.collect { snackbarHostState.showSnackbar(it) }
    }

    if (isIpodChrome()) {
        IpodHistoryLcd(
            tracks = tracks,
            playlists = playlists,
            currentTrackId = currentId,
            isPlaying = isPlaying,
            snackbarHostState = snackbarHostState,
            onOpenPlaylist = viewModel::openPlaylistEntry,
            onPlayAt = { i ->
                playScope.launchIpodListPlay(play = { viewModel.playAtAccepted(i) }, openPlayer = onOpenPlayer)
            },
            downloadStates = downloadStates,
            overlayOpen = deleteTrackCandidate != null,
            onDismissOverlay = { deleteTrackCandidate = null },
            onDownloadTrack = viewModel::downloadTrack,
            onDeleteDownload = { deleteTrackCandidate = it },
        )
    } else {
    Scaffold(
        // v4 §0#5：透明容器——壁纸在场透 main_bg，无壁纸透 AppScaffold 垫底 pxBg
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
        topBar = {
            PixelTopBar(
                title = "播放历史",
                onNavigation = onBack,
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (tracks.isEmpty() && playlists.isEmpty()) {
            EmptyState(
                icon = PixelIcons.Clock,
                title = "还没有播放历史",
                subtitle = "在 Web 端或本端播放后同步到这里",
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        } else {
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = centeredContentPadding(maxWidth, AdaptiveWidths.List),
                ) {
                    if (playlists.isNotEmpty()) {
                        stickyHeader(key = "pl_header") {
                            SectionHeader("最近歌单")
                        }
                        itemsIndexed(
                            playlists,
                            key = { i, p -> "pl_$i:${p.id}" },
                        ) { _, entry ->
                            PlaylistHistoryRow(
                                entry = entry,
                                onClick = { viewModel.openPlaylistEntry(entry.id) },
                            )
                        }
                    }
                    if (tracks.isNotEmpty()) {
                        stickyHeader(key = "track_header") {
                            SectionHeader("最近曲目")
                        }
                        itemsIndexed(
                            tracks,
                            key = { i, t -> "tr_$i:${t.id}" },
                        ) { i, track ->
                            TrackRow(
                                track = track,
                                isCurrent = track.id == currentId,
                                isPlaying = isPlaying,
                                onClick = { viewModel.playAt(i) },
                                trailing = {
                                    TrackMenuButton(
                                        track = track,
                                        onPlayNext = { viewModel.addNext(track) },
                                        onAddToQueue = { viewModel.addToQueue(track) },
                                        onDownload = { viewModel.downloadTrack(track) },
                                        downloadState = downloadStates[track.id],
                                        onDeleteDownload = {
                                            deleteTrackCandidate = track
                                        },
                                        onAddToPlaylist = {
                                            addToPlaylistTarget = track
                                        },
                                        onSwitchSource = {
                                            sourceVm.openPicker(track)
                                        },
                                    )
                                },
                            )
                        }
                    }
                    item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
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
    // 行选 = viewModel.addToPlaylist 写路径（notice 经本屏 snackbar），sheet 行点即关惯例
    addToPlaylistTarget?.let { t ->
        AddToPlaylistSheet(
            playlists = addablePlaylists,
            onPick = { viewModel.addToPlaylist(t, it.playlistId) },
            onDismiss = { addToPlaylistTarget = null },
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
 * §6.11/§6.15 节头：`caption` 档 `pxTextDim` + 全宽 `1dp` 下线；
 * sticky 头须遮底——透明会透出滚动其下的行内容；v5 §0#14② 实底
 * `pxBg` 在壁纸上成硬色带，改 85% 半透 scrim（遮罩保、滚行透显弱化）。
 */
@Composable
private fun SectionHeader(text: String) {
    val headerBg = if (isIpodChrome()) {
        LocalIpodColors.current.background.copy(alpha = 0.92f)
    } else {
        PixelColors.pxBg.copy(alpha = 0.85f)
    }
    Column(Modifier.fillMaxWidth().background(headerBg)) {
        PixelText(
            text = text,
            style = PixelTypography.caption,
            color = PixelColors.pxTextDim,
            // v5 C-12：横缘 12dp 与 PixelListItem/TrackRow 行垫对齐
            modifier = Modifier.padding(
                start = 12.dp,
                top = 10.dp,
                end = 12.dp,
                bottom = 6.dp,
            ),
        )
        PixelDivider()
    }
}

/** 「最近歌单」行：48 封面 + marquee 歌单名 + 曲数 + chevron（点击进详情） */
@Composable
private fun PlaylistHistoryRow(
    entry: HistoryDocCodec.PlaylistEntry,
    onClick: () -> Unit,
) {
    PixelListItem(
        headline = entry.name.ifBlank { "(未命名歌单)" },
        supporting = entry.trackCount?.let { "$it 首" } ?: "歌单",
        leading = {
            CoverImage(
                // base 喂白名单图床 /img-proxy 包装（ytimg 等直连会裂图）
                url = coverThumbUrl(
                    entry.coverImgUrl,
                    96,
                    LocalServerUrlProvider.current,
                ),
                modifier = Modifier.size(48.dp),
                contentDescription = null,
            )
        },
        trailing = {
            Icon(
                imageVector = chromeIcon(PixelIcons.ChevronRight),
                contentDescription = null,
                tint = chromeColor(PixelColors.pxTextDim),
                modifier = Modifier.size(16.dp),
            )
        },
        onClick = onClick,
    )
}
