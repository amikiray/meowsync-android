package io.github.aimkiray.meowsync.feature.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.LocalDownloadedCovers
import io.github.aimkiray.meowsync.ui.ipod.IpodMediaRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodOptionsList
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.downloadsWheelIds
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.onOffLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun IpodDownloadsLcd(
    uiState: DownloadsViewModel.DownloadsUiState,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onRetryFailed: () -> Unit,
    onCancelAll: () -> Unit,
    onPlay: (DownloadRowUi) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
) {
    val playing = LocalIpodPlaying.current
    val rows = uiState.rows
    var optionsTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    val optionsRow = optionsTrackId?.let { id -> rows.firstOrNull { it.trackId == id } }
    LaunchedEffect(optionsTrackId, rows) {
        if (optionsTrackId != null && optionsRow == null) optionsTrackId = null
    }
    val ids = downloadsWheelIds(
        loaded = uiState.loaded,
        hasRetryableFailed = uiState.hasRetryableFailed,
        inFlightCount = uiState.inFlightCount,
        rowIds = rows.map { it.trackId },
    )
    val enabled = List(ids.size) { true }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val resolvedId = ids.getOrNull(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex, ids) {
        selectedId = ids.getOrNull(selectedIndex)
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    fun activate(index: Int) {
        val id = ids.getOrNull(index) ?: return
        when (id) {
            "wifi" -> onSetWifiOnly(!uiState.wifiOnly)
            "retry" -> onRetryFailed()
            "cancel_all" -> onCancelAll()
            else -> {
                val row = rows.firstOrNull { it.trackId == id } ?: return
                if (row.state == DownloadState.COMPLETED) {
                    onPlay(row)
                } else {
                    optionsTrackId = row.trackId
                }
            }
        }
    }
    BackHandler(enabled = overlayOpen || optionsTrackId != null) {
        if (overlayOpen) onDismissOverlay() else optionsTrackId = null
    }
    if (optionsRow != null) {
        DownloadTaskOptions(
            row = optionsRow,
            playing = playing,
            overlayOpen = overlayOpen,
            onDismissOverlay = onDismissOverlay,
            onPause = { onPause(optionsRow.trackId); optionsTrackId = null },
            onResume = { onResume(optionsRow.trackId); optionsTrackId = null },
            onCancel = { onCancel(optionsRow.trackId); optionsTrackId = null },
            onBack = { optionsTrackId = null; true },
        )
        return
    }
    IpodMenuTarget(
        itemCount = ids.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                selectedId = ids.getOrNull(liveIndex.step(enabled, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) { activate(liveIndex.current) }
        },
        onLongActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val id = ids.getOrNull(liveIndex.current) ?: return@wheelActivateIfUnlocked
                if (id != "wifi" && id != "retry" && id != "cancel_all") {
                    if (rows.any { it.trackId == id }) {
                        optionsTrackId = id
                    }
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay) },
    )
    val covers = LocalDownloadedCovers.current
    val lcd = LocalIpodColors.current
    val lastHeaderId = when {
        uiState.inFlightCount > 0 -> "cancel_all"
        uiState.hasRetryableFailed -> "retry"
        else -> "wifi"
    }
    Scaffold(containerColor = Color.Transparent) { padding ->
        padding
        Column(Modifier.fillMaxSize()) {
            IpodStatusBar(title = IpodMenuTree.DOWNLOADS_TITLE, playing = playing)
            when {
                !uiState.loaded -> PixelLoader(
                    style = PixelLoaderStyle.Spin,
                    loadingLabel = "加载中",
                    modifier = Modifier.fillMaxSize(),
                )
                else -> LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    item(key = "wifi") {
                        Column(Modifier.fillMaxWidth()) {
                            IpodSettingsRow(
                                label = "仅 Wi-Fi 下载",
                                value = onOffLabel(uiState.wifiOnly),
                                selected = resolvedId == "wifi",
                                navigable = false,
                                onClick = {
                                    if (overlayOpen) return@IpodSettingsRow
                                    selectedId = "wifi"
                                    onSetWifiOnly(!uiState.wifiOnly)
                                },
                            )
                            if (lastHeaderId == "wifi") {
                                HorizontalDivider(thickness = 1.dp, color = lcd.divider)
                            }
                        }
                    }
                    if (uiState.hasRetryableFailed) {
                        item(key = "retry") {
                            Column(Modifier.fillMaxWidth()) {
                                IpodSettingsRow(
                                    label = "重试失败",
                                    selected = resolvedId == "retry",
                                    navigable = false,
                                    onClick = {
                                        if (overlayOpen) return@IpodSettingsRow
                                        selectedId = "retry"
                                        onRetryFailed()
                                    },
                                )
                                if (lastHeaderId == "retry") {
                                    HorizontalDivider(thickness = 1.dp, color = lcd.divider)
                                }
                            }
                        }
                    }
                    if (uiState.inFlightCount > 0) {
                        item(key = "cancel_all") {
                            Column(Modifier.fillMaxWidth()) {
                                IpodSettingsRow(
                                    label = "全部取消",
                                    selected = resolvedId == "cancel_all",
                                    navigable = false,
                                    onClick = {
                                        if (overlayOpen) return@IpodSettingsRow
                                        selectedId = "cancel_all"
                                        onCancelAll()
                                    },
                                )
                                HorizontalDivider(thickness = 1.dp, color = lcd.divider)
                            }
                        }
                    }
                    if (rows.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = PixelIcons.Download,
                                title = "暂无下载任务",
                                subtitle = "在歌单、搜索或播放历史中长按中心键可下载曲目",
                                modifier = Modifier.fillMaxWidth().fillParentMaxHeight(0.85f),
                            )
                        }
                    } else {
                        itemsIndexed(rows, key = { _, row -> row.trackId }) { _, row ->
                            val selected = resolvedId == row.trackId
                            IpodMediaRow(
                                title = row.title,
                                subtitle = listOfNotNull(
                                    row.subtitle.takeIf { it.isNotBlank() },
                                    row.stateLabel,
                                    row.sizeText.takeIf { it.isNotBlank() },
                                ).joinToString(" · "),
                                selected = selected,
                                coverUrl = covers?.coverUri(row.trackId),
                                playing = false,
                                onClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = row.trackId
                                    activate(ids.indexOf(row.trackId))
                                },
                                onLongClick = {
                                    if (overlayOpen) return@IpodMediaRow
                                    selectedId = row.trackId
                                    optionsTrackId = row.trackId
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskOptions(
    row: DownloadRowUi,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Boolean,
) {
    val labels = when (row.state) {
        DownloadState.RUNNING, DownloadState.QUEUED -> listOf(
            IpodMenuTree.PAUSE_TITLE,
            IpodMenuTree.CANCEL_TITLE,
        )
        DownloadState.PAUSED -> listOf(
            IpodMenuTree.RESUME_TITLE,
            IpodMenuTree.CANCEL_TITLE,
        )
        DownloadState.FAILED -> buildList {
            if (row.retryable) add(IpodMenuTree.RETRY_TITLE)
            add(IpodMenuTree.DELETE_TITLE)
        }
        DownloadState.COMPLETED -> listOf(IpodMenuTree.DELETE_TITLE)
    }
    var selectedId by rememberSaveable { mutableStateOf(labels.firstOrNull()) }
    IpodOptionsList(
        title = IpodMenuTree.OPTIONS_TITLE,
        labels = labels,
        playing = playing,
        selectedId = selectedId,
        onSelectedId = { selectedId = it },
        overlayOpen = overlayOpen,
        onDismissOverlay = onDismissOverlay,
        onActivate = { index ->
            when (labels.getOrNull(index)) {
                IpodMenuTree.PAUSE_TITLE -> onPause()
                IpodMenuTree.RESUME_TITLE, IpodMenuTree.RETRY_TITLE -> onResume()
                IpodMenuTree.CANCEL_TITLE, IpodMenuTree.DELETE_TITLE -> onCancel()
            }
        },
        onLocalBack = onBack,
    )
}
