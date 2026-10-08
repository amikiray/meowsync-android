package app.meowsync.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.network.SessionManager
import app.meowsync.feature.onboarding.NavTarget
import app.meowsync.feature.onboarding.navigateTo

/**
 * §14 设置屏（settings 路由）。
 *
 * 导航契约（U5 NavHost）：`settings` 挂本屏；「更换服务器」→ `onboarding`；
 * 退出登录 → `login`（清栈）。其余项全走 [SettingsViewModel]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    navController: NavController,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    var showQualityDialog by rememberSaveable { mutableStateOf(false) }
    var showThemeDialog by rememberSaveable { mutableStateOf(false) }
    var showTokenDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutDialog by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(navController) {
        viewModel.navEvents.collect { navController.navigateTo(it) }
    }
    LaunchedEffect(uiState.notice) {
        uiState.notice?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeNotice()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = { navController.navigateUp() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                windowInsets = WindowInsets(),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            // ── 服务器 ──
            SectionHeader("服务器")
            ListItem(
                headlineContent = {
                    Text(uiState.serverUrl.ifBlank { "未配置" })
                },
                supportingContent = {
                    Text(
                        buildString {
                            append("当前服务器")
                            uiState.pingResult?.let { append(" · $it") }
                        },
                    )
                },
            )
            Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                TextButton(onClick = viewModel::testConnection) { Text("测试连接") }
                TextButton(onClick = viewModel::changeServer) { Text("更换服务器") }
            }
            HorizontalDivider()

            // ── 账号 ──
            SectionHeader("账号")
            AccountSection(
                uiState = uiState,
                onLogout = { showLogoutDialog = true },
                onGoLogin = { navController.navigateTo(NavTarget("login")) },
            )
            HorizontalDivider()

            // ── 播放 ──
            SectionHeader("播放")
            ListItem(
                headlineContent = { Text("默认音质") },
                supportingContent = { Text(qualityLabel(uiState.audioQuality)) },
                modifier = Modifier.clickable { showQualityDialog = true },
            )
            HorizontalDivider()

            // ── 下载 ──
            SectionHeader("下载")
            ListItem(
                headlineContent = { Text("仅 Wi-Fi 下载") },
                supportingContent = { Text("蜂窝网络下暂停排队任务") },
                trailingContent = {
                    Switch(checked = uiState.wifiOnly, onCheckedChange = viewModel::setWifiOnly)
                },
                modifier = Modifier.clickable { viewModel.setWifiOnly(!uiState.wifiOnly) },
            )
            ListItem(
                headlineContent = { Text("下载令牌") },
                supportingContent = {
                    Text(
                        if (uiState.downloadToken.isNullOrBlank()) {
                            "未配置（部署启用 DOWNLOAD_TOKEN 时填写）"
                        } else {
                            "已配置（••••••）"
                        },
                    )
                },
                modifier = Modifier.clickable { showTokenDialog = true },
            )
            HorizontalDivider()

            // ── 外观 ──
            SectionHeader("外观")
            ListItem(
                headlineContent = { Text("主题") },
                supportingContent = { Text(themeLabel(uiState.themeMode)) },
                modifier = Modifier.clickable { showThemeDialog = true },
            )
            HorizontalDivider()

            // ── 存储 ──
            SectionHeader("存储")
            ListItem(
                headlineContent = { Text("清除缓存") },
                supportingContent = { Text("清空封面与网络缓存（不影响已下载曲目与登录态）") },
                modifier = Modifier.clickable { viewModel.clearCaches(context) },
            )
            HorizontalDivider()

            // ── 关于 ──
            ListItem(
                headlineContent = { Text("关于 MeowSync") },
                supportingContent = { Text("版本 / 源码 / 连通性") },
                leadingContent = { Icon(Icons.Filled.Info, contentDescription = null) },
                modifier = Modifier.clickable { showAbout = true },
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showAbout) {
        AboutSheet(
            serverUrl = uiState.serverUrl,
            pingResult = uiState.pingResult,
            onRefreshPing = viewModel::refreshPing,
            onDismiss = { showAbout = false },
        )
    }
    if (showQualityDialog) {
        OptionDialog(
            title = "默认音质",
            options = listOf(
                SettingsRepository.QUALITY_HIGH to qualityLabel(SettingsRepository.QUALITY_HIGH),
                SettingsRepository.QUALITY_STANDARD to qualityLabel(SettingsRepository.QUALITY_STANDARD),
            ),
            selected = uiState.audioQuality,
            onSelect = { viewModel.setAudioQuality(it); showQualityDialog = false },
            onDismiss = { showQualityDialog = false },
        )
    }
    if (showThemeDialog) {
        OptionDialog(
            title = "主题",
            options = SettingsRepository.THEME_MODES.map { it to themeLabel(it) }
                .sortedBy { (mode, _) -> THEME_ORDER.indexOf(mode) },
            selected = uiState.themeMode,
            onSelect = { viewModel.setThemeMode(it); showThemeDialog = false },
            onDismiss = { showThemeDialog = false },
        )
    }
    if (showTokenDialog) {
        TokenDialog(
            current = uiState.downloadToken,
            onSave = { viewModel.setDownloadToken(it); showTokenDialog = false },
            onClear = { viewModel.setDownloadToken(null); showTokenDialog = false },
            onDismiss = { showTokenDialog = false },
        )
    }
    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("退出登录") },
            text = { Text("将清除本机登录会话（已下载曲目保留）") },
            confirmButton = {
                TextButton(onClick = { viewModel.logout(); showLogoutDialog = false }) {
                    Text("退出登录", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * §14 账号区：部署三态 → 未启用鉴权 / 已登录（username+role） / 未登录。
 * 派生口径统一「session 恒优先」：SessionManager 是全屏一致事实源，
 * `account`（authStatus+/auth/me 聚合）只补 username/role 细节。
 */
@Composable
private fun AccountSection(
    uiState: SettingsViewModel.UiState,
    onLogout: () -> Unit,
    onGoLogin: () -> Unit,
) {
    val account = uiState.account
    val session = uiState.session
    when {
        session == SessionManager.SessionState.UNKNOWN && account == null -> {
            ListItem(
                headlineContent = { Text("账号") },
                supportingContent = { Text("加载中…") },
            )
        }
        session == SessionManager.SessionState.OPEN ||
            account?.authEnabled == false -> {
            ListItem(
                headlineContent = { Text("未启用鉴权") },
                supportingContent = { Text("该部署为开放模式，无需登录") },
            )
        }
        session == SessionManager.SessionState.LOGGED_IN ||
            account?.authenticated == true -> {
            ListItem(
                headlineContent = { Text(account?.username ?: "已登录") },
                supportingContent = {
                    Text("角色：${account?.role ?: "user"}")
                },
                trailingContent = {
                    TextButton(onClick = onLogout) {
                        Text("退出登录", color = MaterialTheme.colorScheme.error)
                    }
                },
            )
        }
        session == SessionManager.SessionState.UNKNOWN -> {
            ListItem(
                headlineContent = { Text("账号") },
                supportingContent = { Text("状态未知（服务器不可达时显示）") },
            )
        }
        else -> {
            ListItem(
                headlineContent = { Text("未登录") },
                supportingContent = { Text("该部署启用了鉴权") },
                trailingContent = {
                    TextButton(onClick = onGoLogin) { Text("去登录") }
                },
            )
        }
    }
}

/** 单选设置项通用弹窗（音质/主题） */
@Composable
private fun <T> OptionDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(value) }
                            .padding(vertical = 6.dp),
                    ) {
                        RadioButton(selected = value == selected, onClick = { onSelect(value) })
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

/** §4.9 下载令牌输入弹窗：密码形态；支持保存/清除 */
@Composable
private fun TokenDialog(
    current: String?,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(current.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("下载令牌") },
        text = {
            Column {
                Text(
                    "服务端配置 DOWNLOAD_TOKEN 时，写操作需携带该令牌（x-download-token）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("令牌") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value) }, enabled = value.isNotBlank()) {
                Text("保存")
            }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = onClear,
                    enabled = !current.isNullOrBlank(),
                ) { Text("清除") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

private fun qualityLabel(br: Int): String = when (br) {
    SettingsRepository.QUALITY_STANDARD -> "标准（192 kbps）"
    else -> "高音质（320 kbps）"
}

private val THEME_ORDER = listOf("system", "light", "dark")

private fun themeLabel(mode: String): String = when (mode) {
    "dark" -> "深色"
    "light" -> "浅色"
    else -> "跟随系统"
}
