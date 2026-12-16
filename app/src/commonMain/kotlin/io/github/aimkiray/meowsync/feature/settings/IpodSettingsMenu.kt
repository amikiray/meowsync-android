package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.compose.LocalPlatformContext
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.feature.onboarding.NavTarget
import io.github.aimkiray.meowsync.feature.onboarding.navigateTo
import io.github.aimkiray.meowsync.ui.ipod.IPOD_VIEW_CHILD_ANIMATION_MS
import io.github.aimkiray.meowsync.ui.ipod.IpodCssEase
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdFontFamily
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuRow
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodOverlayActionButton
import io.github.aimkiray.meowsync.ui.ipod.IpodSectionHeader
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsPreview
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodSplitScreenLayer
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.imeWheelLocked
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.nearestEnabled
import io.github.aimkiray.meowsync.ui.ipod.onOffLabel
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField

private const val IPOD_ABOUT_REPO_URL = "https://github.com/aimkiray/meowsync"
private const val IPOD_ABOUT_REPO_DISPLAY = "github.com/aimkiray/meowsync"

private data class AboutLicenseEntry(
    val id: String,
    val name: String,
    val detail: String,
)

private val IPOD_ABOUT_LICENSES = listOf(
    AboutLicenseEntry("lic_pixelarticons", "pixelarticons", "MIT License · © Gerrit Halfmann"),
    AboutLicenseEntry("lic_fusion_pixel", "Fusion Pixel", "SIL Open Font License 1.1 · © TakWolf"),
    AboutLicenseEntry("lic_silkscreen", "Silkscreen", "SIL Open Font License 1.1 · © The Silkscreen Project Authors"),
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun IpodSettingsMenu(
    navController: NavController,
    viewModel: SettingsViewModel,
    uiState: SettingsViewModel.UiState,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val context = LocalPlatformContext.current
    var leaf by rememberSaveable { mutableStateOf(SettingsLeaf.Root.name) }
    val page = SettingsLeaf.entries.firstOrNull { it.name == leaf } ?: SettingsLeaf.Root
    fun setPage(next: SettingsLeaf) { leaf = next.name }
    var showLogout by rememberSaveable { mutableStateOf(false) }
    var showClear by rememberSaveable { mutableStateOf(false) }
    val playing = LocalIpodPlaying.current
    val categoryRows = settingsCategoryRows(uiState)

    var rootSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var serverSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var accountSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var playbackSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var downloadSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var appearanceSelectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var aboutSelectedId by rememberSaveable { mutableStateOf<String?>(null) }

    val overlayOpen = showLogout || showClear
    fun dismissOverlay() {
        showLogout = false
        showClear = false
    }
    fun handleAction(action: SettingAction) {
        when (action) {
            SettingAction.OpenServer -> setPage(SettingsLeaf.Server)
            SettingAction.OpenAccount -> setPage(SettingsLeaf.Account)
            SettingAction.OpenPlayback -> setPage(SettingsLeaf.Playback)
            SettingAction.OpenDownload -> setPage(SettingsLeaf.Download)
            SettingAction.OpenAppearance -> setPage(SettingsLeaf.Appearance)
            SettingAction.OpenAbout -> setPage(SettingsLeaf.About)
            SettingAction.ToggleWifi -> viewModel.setWifiOnly(!uiState.wifiOnly)
            SettingAction.OpenQuality -> setPage(SettingsLeaf.Quality)
            SettingAction.OpenLoop -> setPage(SettingsLeaf.Loop)
            SettingAction.OpenChrome -> setPage(SettingsLeaf.Chrome)
            SettingAction.OpenTheme -> setPage(SettingsLeaf.Theme)
            SettingAction.OpenDeviceColor -> setPage(SettingsLeaf.DeviceColor)
            SettingAction.ToggleFullscreen -> viewModel.setIpodFullscreen(!uiState.ipodFullscreen)
            SettingAction.OpenToken -> setPage(SettingsLeaf.Token)
            SettingAction.TestConnection -> if (!uiState.pingInFlight) viewModel.testConnection()
            SettingAction.ChangeServer -> viewModel.changeServer()
            SettingAction.Logout -> showLogout = true
            SettingAction.Login -> navController.navigateTo(NavTarget("login"))
            SettingAction.ClearCache -> showClear = true
            SettingAction.None -> Unit
        }
    }

    BackHandler(enabled = LocalIpodDestinationActive.current && (overlayOpen || page != SettingsLeaf.Root)) {
        if (overlayOpen) {
            dismissOverlay()
        } else {
            settingsLeafParent(page)?.let(::setPage)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
    ) { padding ->
        padding
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val forward = settingsLeafDepth(targetState) >= settingsLeafDepth(initialState)
                val dir = if (forward) 1 else -1
                (
                    slideInHorizontally(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase)) { full -> dir * full } +
                        fadeIn(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase))
                    ) togetherWith (
                    slideOutHorizontally(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase)) { full -> -dir * full } +
                        fadeOut(tween(IPOD_VIEW_CHILD_ANIMATION_MS, easing = IpodCssEase))
                    )
            },
            label = "ipodSettingsPages",
        ) { targetPage ->
            val wheelOn = transition.targetState == EnterExitState.Visible
            when (targetPage) {
                SettingsLeaf.Root -> SettingsRootList(
                    rows = categoryRows,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    selectedId = rootSelectedId,
                    onSelectedId = { rootSelectedId = it },
                    onAction = ::handleAction,
                )
                SettingsLeaf.Server -> SettingsSubPage(
                    title = "服务器",
                    rows = settingsSubRows(SettingsLeaf.Server, uiState),
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    selectedId = serverSelectedId,
                    onSelectedId = { serverSelectedId = it },
                    onAction = ::handleAction,
                    onBack = { setPage(SettingsLeaf.Root) },
                )
                SettingsLeaf.Account -> SettingsSubPage(
                    title = "账号",
                    rows = settingsSubRows(SettingsLeaf.Account, uiState),
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    selectedId = accountSelectedId,
                    onSelectedId = { accountSelectedId = it },
                    onAction = ::handleAction,
                    onBack = { setPage(SettingsLeaf.Root) },
                )
                SettingsLeaf.Playback -> SettingsSubPage(
                    title = "播放",
                    rows = settingsSubRows(SettingsLeaf.Playback, uiState),
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    selectedId = playbackSelectedId,
                    onSelectedId = { playbackSelectedId = it },
                    onAction = ::handleAction,
                    onBack = { setPage(SettingsLeaf.Root) },
                )
                SettingsLeaf.Download -> SettingsSubPage(
                    title = "下载与缓存",
                    rows = settingsSubRows(SettingsLeaf.Download, uiState),
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    selectedId = downloadSelectedId,
                    onSelectedId = { downloadSelectedId = it },
                    onAction = ::handleAction,
                    onBack = { setPage(SettingsLeaf.Root) },
                )
                SettingsLeaf.Appearance -> SettingsSubPage(
                    title = "外观",
                    rows = settingsSubRows(SettingsLeaf.Appearance, uiState),
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    selectedId = appearanceSelectedId,
                    onSelectedId = { appearanceSelectedId = it },
                    onAction = ::handleAction,
                    onBack = { setPage(SettingsLeaf.Root) },
                )
                SettingsLeaf.About -> SettingsAboutPage(
                    uiState = uiState,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    selectedId = aboutSelectedId,
                    onSelectedId = { aboutSelectedId = it },
                    onTestConnection = viewModel::testConnection,
                    onBack = { setPage(SettingsLeaf.Root) },
                )
                SettingsLeaf.Quality -> ChoicePage(
                    title = "默认音质",
                    options = listOf(
                        SettingsRepository.QUALITY_HIGH to qualityLabel(SettingsRepository.QUALITY_HIGH),
                        SettingsRepository.QUALITY_STANDARD to qualityLabel(SettingsRepository.QUALITY_STANDARD),
                    ),
                    selectedKey = uiState.audioQuality,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    onPick = {
                        viewModel.setAudioQuality(it)
                        setPage(SettingsLeaf.Playback)
                    },
                    onBack = { setPage(SettingsLeaf.Playback) },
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
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    onPick = {
                        viewModel.setLoopMode(it)
                        setPage(SettingsLeaf.Playback)
                    },
                    onBack = { setPage(SettingsLeaf.Playback) },
                )
                SettingsLeaf.Token -> SettingsTokenPage(
                    current = uiState.downloadToken,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    onSave = {
                        viewModel.setDownloadToken(it)
                        setPage(SettingsLeaf.Download)
                    },
                    onClear = {
                        viewModel.setDownloadToken(null)
                        setPage(SettingsLeaf.Download)
                    },
                    onBack = { setPage(SettingsLeaf.Download) },
                )
                SettingsLeaf.Chrome -> ChoicePage(
                    title = "界面风格",
                    options = listOf(
                        SettingsRepository.UI_CHROME_PIXEL to chromeLabel(SettingsRepository.UI_CHROME_PIXEL),
                        SettingsRepository.UI_CHROME_IPOD to chromeLabel(SettingsRepository.UI_CHROME_IPOD),
                    ),
                    selectedKey = uiState.uiChrome,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    onPick = {
                        viewModel.setUiChrome(it)
                        setPage(SettingsLeaf.Appearance)
                    },
                    onBack = { setPage(SettingsLeaf.Appearance) },
                )
                SettingsLeaf.Theme -> ChoicePage(
                    title = "屏幕主题",
                    options = listOf(
                        "system" to themeLabel("system"),
                        "light" to themeLabel("light"),
                        "dark" to themeLabel("dark"),
                    ),
                    selectedKey = uiState.themeMode,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    onPick = {
                        viewModel.setThemeMode(it)
                        setPage(SettingsLeaf.Appearance)
                    },
                    onBack = { setPage(SettingsLeaf.Appearance) },
                )
                SettingsLeaf.DeviceColor -> ChoicePage(
                    title = "机身颜色",
                    options = deviceColorOptions(),
                    selectedKey = uiState.deviceColor,
                    playing = playing,
                    overlayOpen = overlayOpen,
                    wheelEnabled = wheelOn,
                    onDismissOverlay = ::dismissOverlay,
                    onPick = {
                        viewModel.setDeviceColor(it)
                        setPage(SettingsLeaf.Appearance)
                    },
                    onBack = { setPage(SettingsLeaf.Appearance) },
                )
            }
        }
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
    rows: List<SettingsCategoryRow>,
    playing: Boolean,
    overlayOpen: Boolean,
    wheelEnabled: Boolean,
    onDismissOverlay: () -> Unit,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    onAction: (SettingAction) -> Unit,
) {
    val ids = rows.map { it.id }
    val enabled = List(rows.size) { true }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val selected = rows.getOrNull(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = rows.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(ids.getOrNull(liveIndex.step(enabled, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                rows.getOrNull(liveIndex.current)?.let { onAction(it.action) }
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
                        IpodMenuRow(
                            label = row.label,
                            selected = index == selectedIndex,
                            navigable = row.navigable,
                            onClick = {
                                if (overlayOpen) return@IpodMenuRow
                                onSelectedId(row.id)
                                onAction(row.action)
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
                value = selected?.previewValue,
                debounced = false,
            )
        },
    )
}

@Composable
private fun SettingsSubPage(
    title: String,
    rows: List<SettingRow>,
    playing: Boolean,
    overlayOpen: Boolean,
    wheelEnabled: Boolean,
    onDismissOverlay: () -> Unit,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    onAction: (SettingAction) -> Unit,
    onBack: () -> Unit,
) {
    val ids = rows.map { it.id }
    val enabled = rows.map { it.enabled }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = rows.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(ids.getOrNull(liveIndex.step(enabled, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                rows.getOrNull(liveIndex.current)?.let { if (it.enabled) onAction(it.action) }
            }
        },
        onLocalBack = {
            wheelLocalBackOverlay(overlayOpen, onDismissOverlay) {
                onBack()
                true
            }
        },
    )
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = title, playing = playing)
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            itemsIndexed(rows, key = { _, r -> r.id }) { index, row ->
                IpodSettingsRow(
                    label = row.label,
                    value = row.value,
                    selected = index == selectedIndex,
                    enabled = row.enabled,
                    navigable = row.navigable,
                    onClick = {
                        if (overlayOpen || !row.enabled) return@IpodSettingsRow
                        onSelectedId(row.id)
                        onAction(row.action)
                    },
                )
            }
        }
    }
}

@Composable
private fun <T> ChoicePage(
    title: String,
    options: List<Pair<T, String>>,
    selectedKey: T,
    playing: Boolean,
    overlayOpen: Boolean,
    wheelEnabled: Boolean,
    onDismissOverlay: () -> Unit,
    onPick: (T) -> Unit,
    onBack: () -> Unit,
) {
    var highlight by rememberSaveable {
        mutableStateOf(options.indexOfFirst { it.first == selectedKey }.coerceAtLeast(0))
    }
    val liveHighlight = rememberLiveSelectionIndex(highlight)
    val enabled = List(options.size) { true }
    val listState = rememberLazyListState()
    LaunchedEffect(highlight, options.size) {
        listState.jumpToSelectedIfHidden(highlight)
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = options.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                val next = liveHighlight.step(enabled, it).coerceAtLeast(0)
                liveHighlight.sync(next)
                highlight = next
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                options.getOrNull(liveHighlight.current)?.let { onPick(it.first) }
            }
        },
        onLocalBack = {
            wheelLocalBackOverlay(overlayOpen, onDismissOverlay) {
                onBack()
                true
            }
        },
    )
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = title, playing = playing)
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            itemsIndexed(options, key = { i, (_, label) -> "$i:$label" }) { index, (key, label) ->
                IpodSettingsRow(
                    label = label,
                    selected = index == highlight,
                    navigable = false,
                    checked = settingsChoiceChecked(key, selectedKey),
                    onClick = {
                        if (overlayOpen) return@IpodSettingsRow
                        highlight = index
                        onPick(key)
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsAboutPage(
    uiState: SettingsViewModel.UiState,
    playing: Boolean,
    overlayOpen: Boolean,
    wheelEnabled: Boolean,
    onDismissOverlay: () -> Unit,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    onTestConnection: () -> Unit,
    onBack: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val lcd = LocalIpodColors.current
    val infoRows = listOf(
        Triple("version", "版本", "$appVersionName ($appVersionCode)"),
        Triple("server", "服务器", uiState.serverUrl.ifBlank { "未配置" }),
        Triple("ping", "连通性", concisePingStatus(uiState.pingResult, uiState.pingInFlight) ?: "点按测试"),
        Triple("source", "源码", IPOD_ABOUT_REPO_DISPLAY),
    )
    val ids = infoRows.map { it.first } + IPOD_ABOUT_LICENSES.map { it.id }
    val enabled = List(ids.size) { true }
    val selectedIndex = preserveSelection(ids, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex, ids) {
        onSelectedId(ids.getOrNull(selectedIndex))
        val lazyIdx = aboutLogicalToLazyIndex(selectedIndex, infoRows.size)
        if (lazyIdx >= 0) listState.jumpToSelectedIfHidden(lazyIdx)
    }
    fun activate(index: Int) {
        when (ids.getOrNull(index)) {
            "ping" -> if (!uiState.pingInFlight) onTestConnection()
            "source" -> runCatching { uriHandler.openUri(IPOD_ABOUT_REPO_URL) }
        }
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = ids.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(ids.getOrNull(liveIndex.step(enabled, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) { activate(liveIndex.current) }
        },
        onLocalBack = {
            wheelLocalBackOverlay(overlayOpen, onDismissOverlay) {
                onBack()
                true
            }
        },
    )
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = "关于", playing = playing)
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            itemsIndexed(infoRows, key = { _, (id, _, _) -> id }) { index, (id, label, value) ->
                IpodSettingsRow(
                    label = label,
                    value = value,
                    selected = index == selectedIndex,
                    navigable = id == "source",
                    onClick = {
                        if (overlayOpen) return@IpodSettingsRow
                        onSelectedId(id)
                        activate(index)
                    },
                )
            }
            item(key = "licenses_header") {
                IpodSectionHeader(title = "开源许可")
            }
            itemsIndexed(IPOD_ABOUT_LICENSES, key = { _, lic -> lic.id }) { i, lic ->
                val logicalIdx = infoRows.size + i
                val isSelected = logicalIdx == selectedIndex
                val titleFg = if (isSelected) lcd.selectedForeground else lcd.text
                val detailFg = if (isSelected) lcd.selectedForeground.copy(alpha = 0.88f) else lcd.textSecondary
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (isSelected) Modifier.background(lcd.selectedBrush) else Modifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                if (overlayOpen) return@clickable
                                onSelectedId(lic.id)
                            },
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .semantics {
                            selected = isSelected
                            contentDescription = "${lic.name}，${lic.detail}"
                        },
                ) {
                    Text(
                        text = lic.name,
                        color = titleFg,
                        style = IpodTypography.menu,
                        fontFamily = IpodLcdFontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = lic.detail,
                        color = detailFg,
                        style = IpodTypography.caption,
                        fontFamily = IpodLcdFontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SettingsTokenPage(
    current: String?,
    playing: Boolean,
    overlayOpen: Boolean,
    wheelEnabled: Boolean,
    onDismissOverlay: () -> Unit,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
) {
    val lcd = LocalIpodColors.current
    val focusManager = LocalFocusManager.current
    var value by rememberSaveable { mutableStateOf(current.orEmpty()) }
    var tokenVisible by rememberSaveable { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    val wheelLocked = overlayOpen || imeWheelLocked(fieldFocused)
    val canClear = !current.isNullOrBlank()
    val canSave = value.isNotBlank()
    val enabledButtons = listOf(canClear, true, canSave)
    var focusedIndex by remember {
        mutableIntStateOf(if (current.orEmpty().isNotBlank()) 2 else 1)
    }
    val resolvedFocus = if (focusedIndex in enabledButtons.indices && enabledButtons[focusedIndex]) {
        focusedIndex
    } else {
        nearestEnabled(enabledButtons, focusedIndex)
    }
    LaunchedEffect(resolvedFocus) { focusedIndex = resolvedFocus }
    val liveFocus = rememberLiveSelectionIndex(resolvedFocus)

    BackHandler(enabled = LocalIpodDestinationActive.current && !overlayOpen && fieldFocused) {
        fieldFocused = false
        focusManager.clearFocus()
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = 3,
        onStep = { delta ->
            wheelStepIfUnlocked(wheelLocked, delta) {
                val next = liveFocus.step(enabledButtons, it)
                if (next >= 0) focusedIndex = next
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(wheelLocked) {
                when (liveFocus.current) {
                    0 -> if (canClear) onClear()
                    1 -> onBack()
                    2 -> if (canSave) onSave(value)
                }
            }
        },
        onLocalBack = {
            wheelLocalBackOverlay(overlayOpen, onDismissOverlay) {
                if (fieldFocused) {
                    fieldFocused = false
                    focusManager.clearFocus()
                    true
                } else {
                    onBack()
                    true
                }
            }
        },
    )
    Column(Modifier.fillMaxSize()) {
        IpodStatusBar(title = "下载令牌", playing = playing)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            IpodText(
                text = "服务端配置 DOWNLOAD_TOKEN 时，写操作需携带该令牌",
                style = IpodTypography.caption,
                color = lcd.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            PixelTextField(
                value = value,
                onValueChange = { value = it },
                placeholder = "输入下载令牌",
                singleLine = true,
                dense = true,
                visualTransformation = if (tokenVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailing = {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = { tokenVisible = !tokenVisible },
                            )
                            .semantics {
                                contentDescription = if (tokenVisible) "隐藏令牌" else "显示令牌"
                                role = Role.Button
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = chromeIcon(if (tokenVisible) PixelIcons.EyeOff else PixelIcons.Eye),
                            contentDescription = null,
                            tint = lcd.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { if (canSave) onSave(value) },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { fieldFocused = it.hasFocus },
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IpodOverlayActionButton(
                    label = "清除",
                    focused = resolvedFocus == 0,
                    enabled = canClear,
                    destructive = true,
                    onClick = {
                        focusedIndex = 0
                        if (canClear) onClear()
                    },
                )
                IpodOverlayActionButton(
                    label = "取消",
                    focused = resolvedFocus == 1,
                    onClick = {
                        focusedIndex = 1
                        onBack()
                    },
                )
                IpodOverlayActionButton(
                    label = "保存",
                    focused = resolvedFocus == 2,
                    enabled = canSave,
                    primary = true,
                    onClick = {
                        focusedIndex = 2
                        if (canSave) onSave(value)
                    },
                )
            }
        }
    }
}
