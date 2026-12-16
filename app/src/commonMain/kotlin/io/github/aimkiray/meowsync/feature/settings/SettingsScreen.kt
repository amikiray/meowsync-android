package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.navigation.NavController
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.themepack.themePackImportSupported
import io.github.aimkiray.meowsync.feature.onboarding.NavTarget
import io.github.aimkiray.meowsync.feature.onboarding.LocalNavEntryId
import io.github.aimkiray.meowsync.feature.onboarding.navigateTo
import io.github.aimkiray.meowsync.feature.onboarding.popEntrySafely
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.GhostTextAction
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelDialogPanel
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelRadio
import io.github.aimkiray.meowsync.ui.pixel.PixelSettingTile
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelSwitch
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTopBar
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import coil3.compose.LocalPlatformContext
import org.koin.compose.viewmodel.koinViewModel

/**
 * §14/§6.16 设置屏（settings 路由）。
 *
 * 导航契约（U5 NavHost）：`settings` 挂本屏；「更换服务器」→ `onboarding`；
 * 退出登录 → `login`（清栈）。其余项全走 [SettingsViewModel]。
 *
 * 像素换皮（W6）：分节标题 + `PixelSettingTile` 行（Finamp
 * `toggleable_list_tile.dart`/`finamp_settings_dropdown.dart` 对应——
 * 开关行 `PixelSwitch`、选择行走 `value`+chevron 开 `PixelDialog` 单选）、
 * 危险项（退出登录/清除缓存）`pxError` 字 + `PixelDialog` 确认、
 * `PixelSnackbarHost`。ViewModel 调用零改动。
 */
@Composable
fun SettingsScreen(
    navController: NavController,
    viewModel: SettingsViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val themePacks by viewModel.themePacks.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalPlatformContext.current

    // themepack-A §5.5：系统文件选择缝——双端均返回 launcher（iOS 经 UIDocumentPickerViewController）
    val themePackPicker = rememberThemePackPicker { path, hint ->
        viewModel.importThemePack(path, hint)
    }

    var activeDialog by rememberSaveable { mutableStateOf<SettingsDialog?>(null) }

    LaunchedEffect(navController) {
        viewModel.navEvents.collect { navController.navigateTo(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.notices.collect { snackbarHostState.showSnackbar(it) }
    }
    if (isIpodChrome()) {
        IpodSettingsMenu(navController, viewModel, uiState, snackbarHostState)
        return
    }

    val entryId = LocalNavEntryId.current
    Scaffold(
        // v4 §0#5：透明容器——壁纸在场透 main_bg，无壁纸透 AppScaffold 垫底 pxBg
        containerColor = Color.Transparent,
        topBar = {
            PixelTopBar(
                title = "设置",
                onNavigation = { navController.popEntrySafely(entryId) },
            )
        },
        snackbarHost = { PixelSnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .centeredMaxWidth(AdaptiveWidths.Settings),
        ) {
            // ── 服务器 ──
            SectionHeader("服务器")
            PixelSettingTile(
                headline = uiState.serverUrl.ifBlank { "未配置" },
                supporting = buildString {
                    append("当前服务器")
                    uiState.pingResult?.let { append(" · $it") }
                },
                // ping 失败文案较长——3 行截断而非单行省略号掐尾（S2-5）
                supportingMaxLines = 3,
                leading = { TileIcon(PixelIcons.Server) },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                GhostTextAction(
                    "测试连接",
                    onClick = viewModel::testConnection,
                    // ping 在飞期间禁用——AtomicBoolean 防连点之外补可视反馈
                    enabled = !uiState.pingInFlight,
                )
                GhostTextAction("更换服务器", onClick = viewModel::changeServer)
            }
            PixelDivider()

            // ── 账号 ──
            SectionHeader("账号")
            AccountSection(
                uiState = uiState,
                onLogout = { activeDialog = SettingsDialog.Logout },
                onGoLogin = { navController.navigateTo(NavTarget("login")) },
            )
            PixelDivider()

            // ── 播放 ──
            SectionHeader("播放")
            PixelSettingTile(
                headline = "默认音质",
                value = qualityLabel(uiState.audioQuality),
                leading = { TileIcon(PixelIcons.BadgeHd) },
                onClick = { activeDialog = SettingsDialog.Quality },
            )
            // §9.1 循环模式三选项——写 SettingsRepository 真源，
            // QueueManager 收流镜像跟进（F1 单向数据流，屏侧不直触队列）
            PixelSettingTile(
                headline = "循环模式",
                value = loopModeLabel(uiState.loopMode),
                leading = { TileIcon(PixelIcons.Repeat) },
                onClick = { activeDialog = SettingsDialog.Loop },
            )
            PixelDivider()

            // ── 下载 ──
            SectionHeader("下载")
            PixelSettingTile(
                headline = "仅 Wi-Fi 下载",
                supporting = "蜂窝网络下暂停排队任务",
                leading = { TileIcon(PixelIcons.Wifi) },
                trailing = {
                    PixelSwitch(
                        checked = uiState.wifiOnly,
                        onCheckedChange = viewModel::setWifiOnly,
                    )
                },
                onClick = { viewModel.setWifiOnly(!uiState.wifiOnly) },
            )
            PixelSettingTile(
                headline = "下载令牌",
                supporting = if (uiState.downloadToken.isNullOrBlank()) {
                    "未配置（部署启用 DOWNLOAD_TOKEN 时填写）"
                } else {
                    "已配置（••••••）"
                },
                leading = { TileIcon(PixelIcons.Lock) },
                onClick = { activeDialog = SettingsDialog.Token },
            )
            PixelDivider()

            // ── 外观 ──
            SectionHeader("外观")
            PixelSettingTile(
                headline = "界面风格",
                value = chromeLabel(uiState.uiChrome),
                leading = { TileIcon(PixelIcons.Sliders) },
                onClick = { activeDialog = SettingsDialog.Chrome },
            )
            PixelSettingTile(
                headline = "主题",
                value = themeLabel(uiState.themeMode),
                supporting = if (uiState.uiChrome == SettingsRepository.UI_CHROME_IPOD) {
                    "调整 iPod 屏幕的明暗"
                } else {
                    null
                },
                leading = { TileIcon(PixelIcons.Sliders) },
                onClick = { activeDialog = SettingsDialog.Theme },
            )
            if (uiState.uiChrome == SettingsRepository.UI_CHROME_IPOD) {
                PixelSettingTile(
                    headline = "机身颜色",
                    value = deviceColorLabel(uiState.deviceColor),
                    leading = { TileIcon(PixelIcons.Image) },
                    onClick = { activeDialog = SettingsDialog.DeviceColor },
                )
            }
            // themepack-A §5.5：主题包导入入口由 themePackImportSupported 门控（双端均已开）
            // iPod 下不组合入口与 sheet——偏好仍保留
            if (uiState.uiChrome != SettingsRepository.UI_CHROME_IPOD && themePackImportSupported) {
                PixelSettingTile(
                    headline = "主题包",
                    value = themePackLabel(uiState.themeId, themePacks),
                    leading = { TileIcon(PixelIcons.Archive) },
                    onClick = { activeDialog = SettingsDialog.ThemePack },
                )
            }
            if (uiState.uiChrome != SettingsRepository.UI_CHROME_IPOD) {
                PixelSettingTile(
                    headline = "CRT 扫描线",
                    supporting = "全局 CRT 栅格叠层",
                    leading = { TileIcon(PixelIcons.Grid2x2) },
                    trailing = {
                        PixelSwitch(
                            checked = uiState.pixelScanlines,
                            onCheckedChange = viewModel::setPixelScanlines,
                        )
                    },
                    onClick = { viewModel.setPixelScanlines(!uiState.pixelScanlines) },
                )
                PixelSettingTile(
                    headline = "封面抖动",
                    supporting = "封面拜耳抖动网点",
                    leading = { TileIcon(PixelIcons.Image) },
                    trailing = {
                        PixelSwitch(
                            checked = uiState.pixelDither,
                            onCheckedChange = viewModel::setPixelDither,
                        )
                    },
                    onClick = { viewModel.setPixelDither(!uiState.pixelDither) },
                )
            }
            PixelDivider()

            // ── 存储 ──
            SectionHeader("存储")
            DangerTile(
                headline = "清除缓存",
                supporting = "清空封面与网络缓存（不影响已下载曲目与登录态）",
                icon = PixelIcons.Trash,
                onClick = { activeDialog = SettingsDialog.ClearCache },
            )
            PixelDivider()

            // ── 关于 ──
            SectionHeader("关于")
            PixelSettingTile(
                headline = "关于 MeowSync",
                supporting = "版本 / 源码 / 连通性",
                leading = { TileIcon(PixelIcons.InfoBox) },
                onClick = { activeDialog = SettingsDialog.About },
            )
            Spacer(Modifier.height(8.dp))
        }
    }

    when (activeDialog) {
        SettingsDialog.About -> AboutSheet(
            serverUrl = uiState.serverUrl,
            pingResult = uiState.pingResult,
            onRefreshPing = viewModel::refreshPing,
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.Quality -> OptionDialog(
            title = "默认音质",
            options = listOf(
                SettingsRepository.QUALITY_HIGH to qualityLabel(SettingsRepository.QUALITY_HIGH),
                SettingsRepository.QUALITY_STANDARD to qualityLabel(SettingsRepository.QUALITY_STANDARD),
            ),
            selected = uiState.audioQuality,
            onSelect = { viewModel.setAudioQuality(it); activeDialog = null },
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.Loop -> OptionDialog(
            title = "循环模式",
            options = listOf(
                "NONE" to loopModeLabel("NONE"),
                "ALL" to loopModeLabel("ALL"),
                "ONE" to loopModeLabel("ONE"),
            ),
            selected = uiState.loopMode,
            onSelect = { viewModel.setLoopMode(it); activeDialog = null },
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.Chrome -> OptionDialog(
            title = "界面风格",
            options = listOf(
                SettingsRepository.UI_CHROME_PIXEL to chromeLabel(SettingsRepository.UI_CHROME_PIXEL),
                SettingsRepository.UI_CHROME_IPOD to chromeLabel(SettingsRepository.UI_CHROME_IPOD),
            ),
            selected = uiState.uiChrome,
            onSelect = { viewModel.setUiChrome(it); activeDialog = null },
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.Theme -> OptionDialog(
            title = "主题",
            options = SettingsRepository.THEME_MODES.map { it to themeLabel(it) }
                .sortedBy { (mode, _) -> THEME_ORDER.indexOf(mode) },
            selected = uiState.themeMode,
            onSelect = { viewModel.setThemeMode(it); activeDialog = null },
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.DeviceColor -> OptionDialog(
            title = "机身颜色",
            options = deviceColorOptions(),
            selected = uiState.deviceColor,
            onSelect = { viewModel.setDeviceColor(it); activeDialog = null },
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.ThemePack -> if (uiState.uiChrome != SettingsRepository.UI_CHROME_IPOD) {
            ThemePackSheet(
                packs = themePacks,
                themeId = uiState.themeId,
                importing = uiState.themePackImporting,
                onPick = themePackPicker,
                onSelect = viewModel::setThemeId,
                onDelete = viewModel::deleteThemePack,
                onDismiss = { activeDialog = null },
            )
        }
        SettingsDialog.Token -> TokenDialog(
            current = uiState.downloadToken,
            onSave = { viewModel.setDownloadToken(it); activeDialog = null },
            onClear = { viewModel.setDownloadToken(null); activeDialog = null },
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.Logout -> PixelDialog(
            title = "退出登录",
            text = "将清除本机登录会话（已下载曲目保留）",
            icon = PixelIcons.Logout,
            confirmLabel = "退出登录",
            onConfirm = { viewModel.logout(); activeDialog = null },
            confirmDestructive = true,
            dismissLabel = "取消",
            onDismiss = { activeDialog = null },
        )
        SettingsDialog.ClearCache -> PixelDialog(
            title = "清除缓存",
            text = "清空封面与网络缓存（不影响已下载曲目与登录态），确定继续？",
            icon = PixelIcons.Trash,
            confirmLabel = "清除",
            onConfirm = { viewModel.clearCaches(context); activeDialog = null },
            confirmDestructive = true,
            dismissLabel = "取消",
            onDismiss = { activeDialog = null },
        )
        null -> Unit
    }
}

private enum class SettingsDialog {
    Quality,
    Loop,
    Chrome,
    Theme,
    DeviceColor,
    ThemePack,
    Token,
    Logout,
    ClearCache,
    About,
}

/** §6.16 分节头：`title` 档 `pxPrimary`（对齐 PixelGallery `▮ SECTION` 口径）。 */
@Composable
private fun SectionHeader(title: String) {
    PixelText(
        text = title,
        style = PixelTypography.title,
        color = PixelColors.pxPrimary,
        // v5 C-12：页缘 12dp 对称（PixelSettingTile/PixelListItem 行垫同约定）
        modifier = Modifier.padding(start = 12.dp, top = 14.dp, end = 12.dp, bottom = 6.dp),
    )
}

/** 设置行 leading 20dp 像素图标（dim）。 */
@Composable
private fun TileIcon(icon: ImageVector) {
    Icon(
        imageVector = chromeIcon(icon),
        contentDescription = null,
        tint = chromeColor(PixelColors.pxTextDim),
        modifier = Modifier.size(20.dp),
    )
}

/** §6.16 危险项行：`pxError` 主行 + 可选图标 + chevron（点按开确认框）。 */
@Composable
private fun DangerTile(
    headline: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    icon: ImageVector? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = chromeIcon(icon),
                contentDescription = null,
                tint = chromeColor(PixelColors.pxError),
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            PixelText(
                text = headline,
                style = PixelTypography.body,
                color = PixelColors.pxError,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (supporting != null) {
                PixelText(
                    text = supporting,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = chromeIcon(PixelIcons.ChevronRight),
            contentDescription = null,
            tint = chromeColor(PixelColors.pxTextDim),
            modifier = Modifier.size(16.dp),
        )
    }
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
            PixelSettingTile(
                headline = "账号",
                supporting = "加载中…",
                leading = { TileIcon(PixelIcons.User) },
            )
        }
        session == SessionManager.SessionState.OPEN ||
            (session == SessionManager.SessionState.UNKNOWN && account?.authEnabled == false) -> {
            PixelSettingTile(
                headline = "未启用鉴权",
                supporting = "该部署为开放模式，无需登录",
                leading = { TileIcon(PixelIcons.User) },
            )
        }
        session == SessionManager.SessionState.LOGGED_IN -> {
            PixelSettingTile(
                headline = account?.username ?: "已登录",
                supporting = "角色：${account?.role ?: "user"}",
                leading = { TileIcon(PixelIcons.User) },
                trailing = {
                    GhostTextAction(
                        label = "退出登录",
                        onClick = onLogout,
                        color = PixelColors.pxError,
                    )
                },
            )
        }
        session == SessionManager.SessionState.UNKNOWN -> {
            PixelSettingTile(
                headline = "账号",
                supporting = "状态未知（服务器不可达时显示）",
                leading = { TileIcon(PixelIcons.User) },
            )
        }
        else -> {
            PixelSettingTile(
                headline = "未登录",
                supporting = "该部署启用了鉴权",
                leading = { TileIcon(PixelIcons.User) },
                trailing = {
                    GhostTextAction(
                        label = "去登录",
                        onClick = onGoLogin,
                        color = PixelColors.pxPrimary,
                    )
                },
            )
        }
    }
}

/**
 * 单选设置项通用弹窗（音质/主题）：DOS 面板 + `PixelRadio` 行单选，
 * 行为对齐 Finamp `finamp_settings_dropdown.dart`（选中即回写并关）。
 */
@Composable
private fun <T> OptionDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    PixelDialog(
        title = title,
        onDismiss = onDismiss,
        // 选项即点即生效——出口只需 Ghost「取消」，不再挂 Filled「关闭」
        dismissLabel = "取消",
        onDismissClick = onDismiss,
    ) {
        options.forEach { (value, label) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = value == selected,
                        onClick = { onSelect(value) },
                        role = Role.RadioButton,
                    )
                    .padding(horizontal = 8.dp),
            ) {
                PixelRadio(selected = value == selected, onClick = { onSelect(value) })
                PixelText(label, style = PixelTypography.body)
            }
        }
    }
}

/**
 * §4.9 下载令牌输入弹窗：密码形态；支持保存/清除。
 * 三动作按钮 + `PixelTextField`——`PixelDialog` 固定动作槽不够用，
 * 直接用 `Dialog` + 可复用 `PixelDialogPanel`（同模块 internal 面板）。
 */
@Composable
internal fun TokenDialog(
    current: String?,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(current.orEmpty()) }
    var tokenVisible by rememberSaveable { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss) {
        PixelDialogPanel(
            title = "下载令牌",
            icon = PixelIcons.Lock,
            scrollableBody = true,
            actions = {
                PixelButton(
                    label = "清除",
                    onClick = onClear,
                    size = PixelButtonSize.Medium,
                    variant = PixelButtonVariant.Ghost,
                    enabled = !current.isNullOrBlank(),
                )
                PixelButton(
                    label = "取消",
                    onClick = onDismiss,
                    size = PixelButtonSize.Medium,
                    variant = PixelButtonVariant.Ghost,
                )
                Spacer(Modifier.width(8.dp))
                PixelButton(
                    label = "保存",
                    onClick = { onSave(value) },
                    size = PixelButtonSize.Medium,
                    variant = PixelButtonVariant.Filled,
                    enabled = value.isNotBlank(),
                )
            },
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                PixelText(
                    text = "服务端配置 DOWNLOAD_TOKEN 时，写操作需携带该令牌（x-download-token）。",
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                )
                Spacer(Modifier.height(12.dp))
                PixelTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = "令牌",
                    singleLine = true,
                    visualTransformation = if (tokenVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    // 明文切换走 trailing 槽（LoginScreen 同口径）——独立
                    // TalkBack 节点，不入输入字段 merge 域
                    trailing = {
                        PixelIconButton(
                            icon = if (tokenVisible) PixelIcons.EyeOff else PixelIcons.Eye,
                            onClick = { tokenVisible = !tokenVisible },
                            contentDescription = if (tokenVisible) "隐藏令牌" else "显示令牌",
                            boxed = false,
                        )
                    },
                    // IME Done 直交保存（复用「保存」钮 isNotBlank 门槛）
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { if (value.isNotBlank()) onSave(value) },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

internal fun qualityLabel(br: Int): String = when (br) {
    SettingsRepository.QUALITY_STANDARD -> "标准（192 kbps）"
    else -> "高音质（320 kbps）"
}

/** §9.1 循环模式选项文案（NONE/ALL/ONE，Finamp 语义） */
internal fun loopModeLabel(mode: String): String = when (mode) {
    "ALL" -> "列表循环"
    "ONE" -> "单曲循环"
    else -> "关闭"
}

private val THEME_ORDER = listOf("system", "light", "dark")

internal fun themeLabel(mode: String): String = when (mode) {
    "dark" -> "深色"
    "light" -> "浅色"
    else -> "跟随系统"
}

internal fun chromeLabel(chrome: String): String = when (chrome) {
    SettingsRepository.UI_CHROME_IPOD -> "iPod"
    else -> "像素复古"
}

internal fun deviceColorOptions(): List<Pair<String, String>> =
    SettingsRepository.DEVICE_COLOR_ORDER.map { it to deviceColorOptionLabel(it) }

private fun deviceColorOptionLabel(color: String): String = when (color) {
    SettingsRepository.DEVICE_COLOR_BLACK -> "黑色"
    SettingsRepository.DEVICE_COLOR_U2 -> "U2 特别版（黑壳 · 红圈）"
    SettingsRepository.DEVICE_COLOR_SAKURA -> "樱花粉（白壳 · 粉圈）"
    SettingsRepository.DEVICE_COLOR_BLACK_PINK -> "暗夜粉（黑壳 · 粉圈）"
    SettingsRepository.DEVICE_COLOR_RED_WHEEL -> "经典红圈（银壳 · 红圈）"
    else -> "银色"
}

internal fun deviceColorLabel(color: String): String = when (color) {
    SettingsRepository.DEVICE_COLOR_BLACK -> "黑色"
    SettingsRepository.DEVICE_COLOR_U2 -> "U2 红圈"
    SettingsRepository.DEVICE_COLOR_SAKURA -> "樱花粉"
    SettingsRepository.DEVICE_COLOR_BLACK_PINK -> "暗夜粉"
    SettingsRepository.DEVICE_COLOR_RED_WHEEL -> "经典红圈"
    else -> "银色"
}
