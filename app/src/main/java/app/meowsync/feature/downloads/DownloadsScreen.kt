package app.meowsync.feature.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import app.meowsync.core.data.DownloadStates
import app.meowsync.feature.onboarding.NavTarget
import app.meowsync.feature.onboarding.navigateTo

/**
 * §11.5 下载管理屏（downloads 路由）：`downloads` Flow 驱动列表——
 * 曲名/艺人、状态徽标、进度条、大小；暂停/继续/删除单行；
 * 顶部「仅 Wi-Fi」开关、「重试失败」、「全部取消」；
 * COMPLETED 行点击 → 询问播放（单曲队列）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    navController: NavController,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    var showClearAllDialog by rememberSaveable { mutableStateOf(false) }
    var playCandidate by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteCandidate by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("下载管理") },
                navigationIcon = {
                    // downloads 可作通知落地 startDestination——栈空时回 home 而非退壳
                    IconButton(
                        onClick = {
                            if (!navController.popBackStack()) {
                                navController.navigateTo(NavTarget("home", clearBackStack = true))
                            }
                        },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                windowInsets = WindowInsets(),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // ── 顶部控制行：仅 Wi-Fi 开关 + 重试失败 + 全部取消 ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "仅 Wi-Fi 下载",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = uiState.wifiOnly,
                    onCheckedChange = viewModel::setWifiOnly,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = viewModel::retryFailed,
                    enabled = uiState.hasFailed,
                ) { Text("重试失败") }
                TextButton(
                    onClick = { showClearAllDialog = true },
                    enabled = uiState.rows.isNotEmpty(),
                ) { Text("全部取消") }
            }
            HorizontalDivider()

            if (uiState.rows.isEmpty()) {
                DownloadsEmpty()
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(uiState.rows, key = { it.trackId }) { row ->
                        DownloadRow(
                            row = row,
                            onPause = { viewModel.pause(row.trackId) },
                            onResume = { viewModel.resume(row.trackId) },
                            onCancel = { deleteCandidate = row.trackId },
                            onClick = { playCandidate = row.trackId },
                            clickEnabled = row.state == DownloadStates.COMPLETED,
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllDialog = false },
            title = { Text("全部取消") },
            text = { Text("将删除全部下载任务与本地下载文件，确定继续？") },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.cancelAll(); showClearAllDialog = false },
                ) { Text("全部取消", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllDialog = false }) { Text("返回") }
            },
        )
    }

    playCandidate?.let { id ->
        val row = uiState.rows.firstOrNull { it.trackId == id }
        AlertDialog(
            onDismissRequest = { playCandidate = null },
            title = { Text("播放已下载曲目") },
            text = { Text(row?.title ?: id) },
            confirmButton = {
                TextButton(
                    onClick = {
                        row?.let(viewModel::playDownloaded)
                        playCandidate = null
                    },
                ) { Text("播放") }
            },
            dismissButton = {
                TextButton(onClick = { playCandidate = null }) { Text("取消") }
            },
        )
    }

    // 单行删除轻确认——下载文件随任务一并删除，误触点 X 不可恢复
    deleteCandidate?.let { id ->
        val row = uiState.rows.firstOrNull { it.trackId == id }
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("删除下载任务") },
            text = { Text("将删除「${row?.title ?: id}」的下载任务与已下载文件，确定继续？") },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.cancel(id); deleteCandidate = null },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DownloadsEmpty() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "暂无下载任务",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "在歌单或曲目菜单中发起下载",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DownloadRow(
    row: DownloadRowUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onClick: () -> Unit,
    clickEnabled: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // 非 COMPLETED 行点击无语义——关 clickable 消无效水波纹
            .clickable(enabled = clickEnabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.subtitle.isNotBlank()) {
                    Text(
                        text = row.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            StateBadge(row = row)
            RowActions(row = row, onPause = onPause, onResume = onResume, onCancel = onCancel)
        }

        if (row.inFlight) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { row.progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = row.errorText ?: row.sizeText,
                style = MaterialTheme.typography.labelSmall,
                color = if (row.errorText != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (row.errorText != null) {
                Text(
                    text = row.sizeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StateBadge(row: DownloadRowUi) {
    val color = when (row.state) {
        DownloadStates.COMPLETED -> MaterialTheme.colorScheme.primary
        DownloadStates.FAILED -> MaterialTheme.colorScheme.error
        DownloadStates.RUNNING -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = row.stateLabel,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun RowActions(
    row: DownloadRowUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    when (row.state) {
        DownloadStates.QUEUED, DownloadStates.RUNNING -> {
            IconButton(onClick = onPause) {
                Icon(Icons.Filled.Pause, contentDescription = "暂停")
            }
        }
        DownloadStates.PAUSED -> {
            IconButton(onClick = onResume) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "继续")
            }
        }
        DownloadStates.FAILED -> {
            IconButton(onClick = onResume) {
                Icon(Icons.Filled.Refresh, contentDescription = "重试")
            }
        }
    }
    IconButton(onClick = onCancel) {
        Icon(Icons.Filled.Close, contentDescription = "删除")
    }
}
