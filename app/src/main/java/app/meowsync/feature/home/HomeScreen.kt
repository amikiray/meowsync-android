package app.meowsync.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * §13.4 home 屏：顶部 MeowSync 栏（搜索/历史/下载/设置入口）+ 双 Tab 内容区。
 * Tab 条本身挂在 AppScaffold bottomBar（MiniPlayerSlot 之下），选中态由壳层
 * `homeTab` 持有并透传。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    tab: HomeTab,
    onOpenPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val archives by viewModel.archives.collectAsStateWithLifecycle()
    val recent by viewModel.recentTracks.collectAsStateWithLifecycle()
    val downloadedCounts by viewModel.downloadedCounts.collectAsStateWithLifecycle()
    val downloadedTotal by viewModel.downloadedTotal.collectAsStateWithLifecycle()
    val syncing by viewModel.syncing.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val tombstonedIds by viewModel.tombstonedIds.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showImportDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.notice.collect { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text("MeowSync", color = MaterialTheme.colorScheme.primary)
                },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Filled.Search, contentDescription = "搜索")
                    }
                    IconButton(onClick = onOpenHistory) {
                        Icon(Icons.Filled.History, contentDescription = "播放历史")
                    }
                    IconButton(onClick = onOpenDownloads) {
                        Icon(Icons.Filled.Download, contentDescription = "下载管理")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                },
                windowInsets = WindowInsets(),
            )
        },
        floatingActionButton = {
            if (tab == HomeTab.ARCHIVES) {
                FloatingActionButton(onClick = { showImportDialog = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "从网易云导入歌单")
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                HomeTab.LIBRARY -> LibraryTab(
                    playlists = library,
                    recent = recent,
                    downloadedCounts = downloadedCounts,
                    downloadedTotal = downloadedTotal,
                    tombstonedIds = tombstonedIds,
                    refreshing = syncing,
                    onRefresh = viewModel::syncNow,
                    onOpenPlaylist = onOpenPlaylist,
                    onOpenDownloads = onOpenDownloads,
                    onPlayRecent = viewModel::playRecent,
                )
                HomeTab.ARCHIVES -> ArchivesTab(
                    state = archives,
                    downloadedCounts = downloadedCounts,
                    busy = busy,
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

/** §13.2 home 专用底栏 Tab 条（AppScaffold bottomBar 挂载，仅 home 路由显示） */
@Composable
fun HomeTabBar(
    selected: HomeTab,
    onSelect: (HomeTab) -> Unit,
) {
    NavigationBar {
        NavigationBarItem(
            selected = selected == HomeTab.LIBRARY,
            onClick = { onSelect(HomeTab.LIBRARY) },
            icon = { Icon(Icons.Filled.LibraryMusic, contentDescription = null) },
            label = { Text("歌单库") },
        )
        NavigationBarItem(
            selected = selected == HomeTab.ARCHIVES,
            onClick = { onSelect(HomeTab.ARCHIVES) },
            icon = { Icon(Icons.Filled.Archive, contentDescription = null) },
            label = { Text("服务端歌单") },
        )
    }
}

/** §13.4 archives「从网易云 ID 导入」对话框：接受裸 id 或分享链接 */
@Composable
private fun ImportPlaylistDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入网易云歌单") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("歌单 ID 或链接") },
                placeholder = { Text("123456789 或 music.163.com/playlist?id=…") },
                singleLine = true,
                enabled = !busy,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(input) },
                enabled = !busy && input.isNotBlank(),
            ) { Text("导入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}
