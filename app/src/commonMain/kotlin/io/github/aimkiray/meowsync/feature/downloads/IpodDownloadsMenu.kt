package io.github.aimkiray.meowsync.feature.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.LocalDownloadedCovers
import io.github.aimkiray.meowsync.ui.ipod.IpodMediaRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.firstEnabledIndex
import io.github.aimkiray.meowsync.ui.ipod.onOffLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.stepSelection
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
    val commands = buildList {
        add("wifi")
        if (uiState.hasRetryableFailed) add("retry")
        if (uiState.inFlightCount > 0) add("cancel_all")
    }
    val rows = uiState.rows
    val ids = commands + rows.map { it.trackId }
    val enabled = List(ids.size) { true }
    var selectedId by rememberSaveable { mutableStateOf(ids.getOrNull(firstEnabledIndex(enabled))) }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    fun activate(index: Int) {
        val id = ids.getOrNull(index) ?: return
        when (id) {
            "wifi" -> onSetWifiOnly(!uiState.wifiOnly)
            "retry" -> onRetryFailed()
            "cancel_all" -> onCancelAll()
            else -> {
                val row = rows.firstOrNull { it.trackId == id } ?: return
                when (row.state) {
                    DownloadState.COMPLETED -> onPlay(row)
                    DownloadState.RUNNING, DownloadState.QUEUED -> onPause(row.trackId)
                    DownloadState.PAUSED -> onResume(row.trackId)
                    DownloadState.FAILED -> if (row.retryable) onResume(row.trackId) else onCancel(row.trackId)
                }
            }
        }
    }
    BackHandler(enabled = overlayOpen) { onDismissOverlay() }
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                selectedId = ids.getOrNull(stepSelection(enabled, selectedIndex, it))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) { activate(selectedIndex) }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay) },
    )
    val covers = LocalDownloadedCovers.current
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
                        IpodSettingsRow(
                            label = "仅 Wi-Fi 下载",
                            value = onOffLabel(uiState.wifiOnly),
                            selected = selectedId == "wifi",
                            onClick = {
                                if (overlayOpen) return@IpodSettingsRow
                                selectedId = "wifi"
                                onSetWifiOnly(!uiState.wifiOnly)
                            },
                        )
                    }
                    if (uiState.hasRetryableFailed) {
                        item(key = "retry") {
                            IpodSettingsRow(
                                label = "重试失败",
                                selected = selectedId == "retry",
                                onClick = {
                                    if (overlayOpen) return@IpodSettingsRow
                                    selectedId = "retry"
                                    onRetryFailed()
                                },
                            )
                        }
                    }
                    if (uiState.inFlightCount > 0) {
                        item(key = "cancel_all") {
                            IpodSettingsRow(
                                label = "全部取消",
                                selected = selectedId == "cancel_all",
                                onClick = {
                                    if (overlayOpen) return@IpodSettingsRow
                                    selectedId = "cancel_all"
                                    onCancelAll()
                                },
                            )
                        }
                    }
                    if (rows.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = PixelIcons.Download,
                                title = "暂无下载任务",
                                subtitle = "在歌单或曲目菜单中点「下载到本机」",
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else {
                        itemsIndexed(rows, key = { _, row -> row.trackId }) { _, row ->
                            val selected = selectedId == row.trackId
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
                            )
                        }
                    }
                }
            }
        }
    }
}
