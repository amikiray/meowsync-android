package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavController
import coil3.compose.LocalPlatformContext
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.feature.onboarding.NavTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsPreview
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodSplitScreenLayer
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.onOffLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.stepSelection
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost

private enum class SettingsLeaf { Root, Quality, Loop, Chrome, Theme, DeviceColor }

private data class SettingRow(
    val id: String,
    val label: String,
    val value: String? = null,
    val icon: ImageVector = PixelIcons.Sliders,
    val enabled: Boolean = true,
    val action: SettingAction,
)

private sealed class SettingAction {
    data object ToggleWifi : SettingAction()
    data object OpenQuality : SettingAction()
    data object OpenLoop : SettingAction()
    data object OpenChrome : SettingAction()
    data object OpenTheme : SettingAction()
    data object OpenDeviceColor : SettingAction()
    data object OpenToken : SettingAction()
    data object TestConnection : SettingAction()
    data object ChangeServer : SettingAction()
    data object Logout : SettingAction()
    data object Login : SettingAction()
    data object ClearCache : SettingAction()
    data object About : SettingAction()
    data object None : SettingAction()
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun IpodSettingsMenu(
    navController: NavController,
    viewModel: SettingsViewModel,
    uiState: SettingsViewModel.UiState,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalPlatformContext.current
    var leaf by rememberSaveable { mutableStateOf(SettingsLeaf.Root.name) }
    val page = SettingsLeaf.entries.firstOrNull { it.name == leaf } ?: SettingsLeaf.Root
    fun setPage(next: SettingsLeaf) { leaf = next.name }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var showLogout by rememberSaveable { mutableStateOf(false) }
    var showClear by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    val playing = LocalIpodPlaying.current
    val rows = settingsRows(uiState)

    LaunchedEffect(uiState.notice) {
        uiState.notice?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeNotice()
        }
    }

    var rootSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val overlayOpen = showToken || showLogout || showClear || showAbout
    fun dismissOverlay() {
        showToken = false
        showLogout = false
        showClear = false
        showAbout = false
    }
    BackHandler(enabled = overlayOpen || page != SettingsLeaf.Root) {
        if (overlayOpen) dismissOverlay() else setPage(SettingsLeaf.Root)
    }
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
    ) { padding ->
        padding
        when (page) {
            SettingsLeaf.Root -> SettingsRootList(
                rows = rows,
                playing = playing,
                overlayOpen = overlayOpen,
                onDismissOverlay = { dismissOverlay() },
                selectedId = rootSelectedId,
                onSelectedId = { rootSelectedId = it },
                onAction = { action ->
                    when (action) {
                        SettingAction.ToggleWifi -> viewModel.setWifiOnly(!uiState.wifiOnly)
                        SettingAction.OpenQuality -> setPage(SettingsLeaf.Quality)
                        SettingAction.OpenLoop -> setPage(SettingsLeaf.Loop)
                        SettingAction.OpenChrome -> setPage(SettingsLeaf.Chrome)
                        SettingAction.OpenTheme -> setPage(SettingsLeaf.Theme)
                        SettingAction.OpenDeviceColor -> setPage(SettingsLeaf.DeviceColor)
                        SettingAction.OpenToken -> showToken = true
                        SettingAction.TestConnection -> viewModel.testConnection()
                        SettingAction.ChangeServer -> viewModel.changeServer()
                        SettingAction.Logout -> showLogout = true
                        SettingAction.Login -> navController.navigate(NavTarget("login").route)
                        SettingAction.ClearCache -> showClear = true
                        SettingAction.About -> showAbout = true
                        SettingAction.None -> Unit
                    }
                },
            )
            SettingsLeaf.Quality -> ChoicePage(
                title = "默认音质",
                options = listOf(
                    SettingsRepository.QUALITY_HIGH to qualityLabel(SettingsRepository.QUALITY_HIGH),
                    SettingsRepository.QUALITY_STANDARD to qualityLabel(SettingsRepository.QUALITY_STANDARD),
                ),
                selectedKey = uiState.audioQuality,
                playing = playing,
                onPick = { viewModel.setAudioQuality(it); setPage(SettingsLeaf.Root) },
                onBack = { setPage(SettingsLeaf.Root) },
            )
            SettingsLeaf.Loop -> ChoicePage(
                title = "循环模式",
                options = listOf(
                    "NONE" to loopModeLabel("NONE"),
                    "ALL" to loopModeLabel("ALL"),
                    "ONE" to loopModeLabel("ONE"),
                ),
                selectedKey = uiState.loopMode,
                playing = playing,
                onPick = { viewModel.setLoopMode(it); setPage(SettingsLeaf.Root) },
                onBack = { setPage(SettingsLeaf.Root) },
            )
            SettingsLeaf.Chrome -> ChoicePage(
                title = "界面风格",
                options = listOf(
                    SettingsRepository.UI_CHROME_PIXEL to chromeLabel(SettingsRepository.UI_CHROME_PIXEL),
                    SettingsRepository.UI_CHROME_IPOD to chromeLabel(SettingsRepository.UI_CHROME_IPOD),
                ),
                selectedKey = uiState.uiChrome,
                playing = playing,
                onPick = { viewModel.setUiChrome(it); setPage(SettingsLeaf.Root) },
                onBack = { setPage(SettingsLeaf.Root) },
            )
            SettingsLeaf.Theme -> ChoicePage(
                title = "主题",
                options = listOf(
                    "system" to themeLabel("system"),
                    "light" to themeLabel("light"),
                    "dark" to themeLabel("dark"),
                ),
                selectedKey = uiState.themeMode,
                playing = playing,
                onPick = { viewModel.setThemeMode(it); setPage(SettingsLeaf.Root) },
                onBack = { setPage(SettingsLeaf.Root) },
            )
            SettingsLeaf.DeviceColor -> ChoicePage(
                title = "机身颜色",
                options = listOf(
                    SettingsRepository.DEVICE_COLOR_SILVER to deviceColorLabel(SettingsRepository.DEVICE_COLOR_SILVER),
                    SettingsRepository.DEVICE_COLOR_BLACK to deviceColorLabel(SettingsRepository.DEVICE_COLOR_BLACK),
                ),
                selectedKey = uiState.deviceColor,
                playing = playing,
                onPick = { viewModel.setDeviceColor(it); setPage(SettingsLeaf.Root) },
                onBack = { setPage(SettingsLeaf.Root) },
            )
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
    if (showToken) {
        TokenDialog(
            current = uiState.downloadToken,
            onSave = { viewModel.setDownloadToken(it); showToken = false },
            onClear = { viewModel.setDownloadToken(null); showToken = false },
            onDismiss = { showToken = false },
        )
    }
    if (showLogout) {
        PixelDialog(
            title = "退出登录",
            text = "将清除本机登录会话（已下载曲目保留）",
            icon = PixelIcons.Logout,
            confirmLabel = "退出登录",
            onConfirm = { viewModel.logout(); showLogout = false },
            confirmDestructive = true,
            dismissLabel = "取消",
            onDismiss = { showLogout = false },
        )
    }
    if (showClear) {
        PixelDialog(
            title = "清除缓存",
            text = "清空封面与网络缓存（不影响已下载曲目与登录态），确定继续？",
            icon = PixelIcons.Trash,
            confirmLabel = "清除",
            onConfirm = { viewModel.clearCaches(context); showClear = false },
            confirmDestructive = true,
            dismissLabel = "取消",
            onDismiss = { showClear = false },
        )
    }
}

@Composable
private fun SettingsRootList(
    rows: List<SettingRow>,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    onAction: (SettingAction) -> Unit,
) {
    val ids = rows.map { it.id }
    val enabled = rows.map { it.enabled }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val selected = rows.getOrNull(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    IpodMenuTarget(
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(ids.getOrNull(stepSelection(enabled, selectedIndex, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                rows.getOrNull(selectedIndex)?.let { if (it.enabled) onAction(it.action) }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay) },
    )
    IpodSplitScreenLayer(
        menuHidden = false,
        previewHidden = false,
        left = {
            Column(Modifier.fillMaxSize()) {
                IpodStatusBar(title = "设置", playing = playing)
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    itemsIndexed(rows, key = { _, r -> r.id }) { index, row ->
                        IpodSettingsRow(
                            label = row.label,
                            value = row.value,
                            selected = index == selectedIndex,
                            enabled = row.enabled,
                            onClick = {
                                onSelectedId(row.id)
                                if (row.enabled) onAction(row.action)
                            },
                        )
                    }
                }
            }
        },
        preview = {
            IpodSettingsPreview(
                icon = selected?.icon ?: PixelIcons.Sliders,
                label = selected?.label ?: "设置",
                value = selected?.value,
            )
        },
    )
}

@Composable
private fun <T> ChoicePage(
    title: String,
    options: List<Pair<T, String>>,
    selectedKey: T,
    playing: Boolean,
    onPick: (T) -> Unit,
    onBack: () -> Unit,
) {
    val labels = options.map { it.second }
    var highlight by rememberSaveable {
        mutableStateOf(options.indexOfFirst { it.first == selectedKey }.coerceAtLeast(0))
    }
    val enabled = List(options.size) { true }
    IpodMenuTarget(
        onStep = { delta -> highlight = stepSelection(enabled, highlight, delta).coerceAtLeast(0) },
        onActivate = { options.getOrNull(highlight)?.let { onPick(it.first) } },
        onLocalBack = { onBack(); true },
    )
    IpodSplitScreenLayer(
        menuHidden = false,
        previewHidden = false,
        left = {
            Column(Modifier.fillMaxSize()) {
                IpodStatusBar(title = title, playing = playing)
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(labels) { index, label ->
                        IpodMenuRow(
                            label = label,
                            selected = index == highlight,
                            centered = true,
                            navigable = false,
                            onClick = { onPick(options[index].first) },
                        )
                    }
                }
            }
        },
        preview = {
            val opt = options.getOrNull(highlight)
            IpodSettingsPreview(
                icon = PixelIcons.Check,
                label = opt?.second ?: title,
                value = null,
            )
        },
    )
}

private fun settingsRows(ui: SettingsViewModel.UiState): List<SettingRow> = buildList {
    add(
        SettingRow(
            id = "server",
            label = "当前服务器",
            value = ui.serverUrl.ifBlank { "未配置" },
            icon = PixelIcons.Server,
            action = SettingAction.None,
        ),
    )
    add(
        SettingRow(
            id = "ping",
            label = "测试连接",
            value = ui.pingResult,
            icon = PixelIcons.Wifi,
            enabled = !ui.pingInFlight,
            action = SettingAction.TestConnection,
        ),
    )
    add(
        SettingRow(
            id = "change_server",
            label = "更换服务器",
            icon = PixelIcons.Server,
            action = SettingAction.ChangeServer,
        ),
    )
    addAll(accountRows(ui))
    add(
        SettingRow(
            id = "quality",
            label = "默认音质",
            value = qualityLabel(ui.audioQuality),
            icon = PixelIcons.BadgeHd,
            action = SettingAction.OpenQuality,
        ),
    )
    add(
        SettingRow(
            id = "loop",
            label = "循环模式",
            value = loopModeLabel(ui.loopMode),
            icon = PixelIcons.Repeat,
            action = SettingAction.OpenLoop,
        ),
    )
    add(
        SettingRow(
            id = "wifi",
            label = "仅 Wi-Fi 下载",
            value = onOffLabel(ui.wifiOnly),
            icon = PixelIcons.Wifi,
            action = SettingAction.ToggleWifi,
        ),
    )
    add(
        SettingRow(
            id = "token",
            label = "下载令牌",
            value = if (ui.downloadToken.isNullOrBlank()) "未配置" else "已配置",
            icon = PixelIcons.Lock,
            action = SettingAction.OpenToken,
        ),
    )
    add(
        SettingRow(
            id = "chrome",
            label = "界面风格",
            value = chromeLabel(ui.uiChrome),
            icon = PixelIcons.Sliders,
            action = SettingAction.OpenChrome,
        ),
    )
    add(
        SettingRow(
            id = "theme",
            label = "主题",
            value = themeLabel(ui.themeMode),
            icon = PixelIcons.Sliders,
            action = SettingAction.OpenTheme,
        ),
    )
    add(
        SettingRow(
            id = "device",
            label = "机身颜色",
            value = deviceColorLabel(ui.deviceColor),
            icon = PixelIcons.Image,
            action = SettingAction.OpenDeviceColor,
        ),
    )
    add(
        SettingRow(
            id = "cache",
            label = "清除缓存",
            icon = PixelIcons.Trash,
            action = SettingAction.ClearCache,
        ),
    )
    add(
        SettingRow(
            id = "about",
            label = "关于 MeowSync",
            icon = PixelIcons.InfoBox,
            action = SettingAction.About,
        ),
    )
}

private fun accountRows(ui: SettingsViewModel.UiState): List<SettingRow> {
    val account = ui.account
    val session = ui.session
    return when {
        session == SessionManager.SessionState.UNKNOWN && account == null -> listOf(
            SettingRow("account", "账号", "加载中…", PixelIcons.User, action = SettingAction.None),
        )
        session == SessionManager.SessionState.OPEN || account?.authEnabled == false -> listOf(
            SettingRow("account", "未启用鉴权", "开放模式", PixelIcons.User, action = SettingAction.None),
        )
        session == SessionManager.SessionState.LOGGED_IN || account?.authenticated == true -> listOf(
            SettingRow(
                "account",
                account?.username ?: "已登录",
                "角色：${account?.role ?: "user"}",
                PixelIcons.User,
                action = SettingAction.None,
            ),
            SettingRow("logout", "退出登录", icon = PixelIcons.Logout, action = SettingAction.Logout),
        )
        session == SessionManager.SessionState.UNKNOWN -> listOf(
            SettingRow("account", "账号", "状态未知", PixelIcons.User, action = SettingAction.None),
        )
        else -> listOf(
            SettingRow("account", "未登录", "该部署启用了鉴权", PixelIcons.User, action = SettingAction.None),
            SettingRow("login", "去登录", icon = PixelIcons.Login, action = SettingAction.Login),
        )
    }
}
