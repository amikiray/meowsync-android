package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.ui.graphics.vector.ImageVector
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.ui.ipod.onOffLabel
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons

internal enum class SettingsLeaf {
    Root,
    Server,
    Account,
    Playback,
    Download,
    Appearance,
    About,
    Quality,
    Loop,
    Token,
    Chrome,
    Theme,
    DeviceColor,
}

internal fun settingsLeafParent(leaf: SettingsLeaf): SettingsLeaf? = when (leaf) {
    SettingsLeaf.Root -> null
    SettingsLeaf.Server,
    SettingsLeaf.Account,
    SettingsLeaf.Playback,
    SettingsLeaf.Download,
    SettingsLeaf.Appearance,
    SettingsLeaf.About -> SettingsLeaf.Root
    SettingsLeaf.Quality,
    SettingsLeaf.Loop -> SettingsLeaf.Playback
    SettingsLeaf.Token -> SettingsLeaf.Download
    SettingsLeaf.Chrome,
    SettingsLeaf.Theme,
    SettingsLeaf.DeviceColor -> SettingsLeaf.Appearance
}

internal fun settingsLeafDepth(leaf: SettingsLeaf): Int = when (leaf) {
    SettingsLeaf.Root -> 0
    SettingsLeaf.Server,
    SettingsLeaf.Account,
    SettingsLeaf.Playback,
    SettingsLeaf.Download,
    SettingsLeaf.Appearance,
    SettingsLeaf.About -> 1
    SettingsLeaf.Quality,
    SettingsLeaf.Loop,
    SettingsLeaf.Token,
    SettingsLeaf.Chrome,
    SettingsLeaf.Theme,
    SettingsLeaf.DeviceColor -> 2
}

internal data class SettingsCategoryRow(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val previewValue: String,
    val navigable: Boolean,
    val action: SettingAction,
)

internal data class SettingRow(
    val id: String,
    val label: String,
    val value: String? = null,
    val enabled: Boolean = true,
    val navigable: Boolean = false,
    val action: SettingAction,
)

internal sealed class SettingAction {
    data object OpenServer : SettingAction()
    data object OpenAccount : SettingAction()
    data object OpenPlayback : SettingAction()
    data object OpenDownload : SettingAction()
    data object OpenAppearance : SettingAction()
    data object OpenAbout : SettingAction()
    data object ToggleWifi : SettingAction()
    data object OpenQuality : SettingAction()
    data object OpenLoop : SettingAction()
    data object OpenChrome : SettingAction()
    data object OpenTheme : SettingAction()
    data object OpenDeviceColor : SettingAction()
    data object ToggleFullscreen : SettingAction()
    data object OpenToken : SettingAction()
    data object TestConnection : SettingAction()
    data object ChangeServer : SettingAction()
    data object Logout : SettingAction()
    data object Login : SettingAction()
    data object ClearCache : SettingAction()
    data object None : SettingAction()
}

internal fun shortQualityLabel(br: Int): String = when (br) {
    SettingsRepository.QUALITY_STANDARD -> "标准"
    else -> "高音质"
}

internal fun conciseServerHost(serverUrl: String): String {
    val trimmed = serverUrl.trim()
    if (trimmed.isBlank()) return "未配置"
    return trimmed
        .removePrefix("https://")
        .removePrefix("http://")
        .trimEnd('/')
        .ifBlank { "未配置" }
}

internal fun concisePingStatus(pingResult: String?, inFlight: Boolean): String? = when {
    inFlight -> "测试中…"
    pingResult == "连接正常" -> "正常"
    else -> pingResult
}

internal fun settingsAccountSummary(ui: SettingsViewModel.UiState): String {
    val account = ui.account
    val session = ui.session
    return when {
        session == SessionManager.SessionState.UNKNOWN && account == null -> "加载中…"
        session == SessionManager.SessionState.OPEN ||
            (session == SessionManager.SessionState.UNKNOWN && account?.authEnabled == false) -> "开放模式"
        session == SessionManager.SessionState.LOGGED_IN -> {
            val user = account?.username?.takeIf { it.isNotBlank() } ?: "已登录"
            val role = account?.role?.takeIf { it.isNotBlank() }
            if (role != null) "$user · $role" else user
        }
        session == SessionManager.SessionState.UNKNOWN -> "状态未知"
        else -> "未登录"
    }
}

internal fun settingsServerPreview(ui: SettingsViewModel.UiState): String {
    val host = conciseServerHost(ui.serverUrl)
    val ping = concisePingStatus(ui.pingResult, ui.pingInFlight)?.takeIf { it.isNotBlank() }
    return if (ping != null) "$host · $ping" else host
}

internal fun settingsCategoryRows(
    ui: SettingsViewModel.UiState,
    versionName: String = appVersionName,
): List<SettingsCategoryRow> = listOf(
    SettingsCategoryRow(
        id = "server",
        label = "服务器",
        icon = PixelIcons.Server,
        previewValue = settingsServerPreview(ui),
        navigable = true,
        action = SettingAction.OpenServer,
    ),
    SettingsCategoryRow(
        id = "account",
        label = "账号",
        icon = PixelIcons.User,
        previewValue = settingsAccountSummary(ui),
        navigable = true,
        action = SettingAction.OpenAccount,
    ),
    SettingsCategoryRow(
        id = "playback",
        label = "播放",
        icon = PixelIcons.BadgeHd,
        previewValue = "${shortQualityLabel(ui.audioQuality)} · ${loopModeLabel(ui.loopMode)}",
        navigable = true,
        action = SettingAction.OpenPlayback,
    ),
    SettingsCategoryRow(
        id = "download",
        label = "下载与缓存",
        icon = PixelIcons.Download,
        previewValue = "仅 Wi-Fi ${onOffLabel(ui.wifiOnly)} · ${if (!ui.downloadToken.isNullOrBlank()) "令牌已配" else "令牌未配"}",
        navigable = true,
        action = SettingAction.OpenDownload,
    ),
    SettingsCategoryRow(
        id = "appearance",
        label = "外观",
        icon = PixelIcons.Sliders,
        previewValue = "${chromeLabel(ui.uiChrome)} · ${themeLabel(ui.themeMode)} · ${deviceColorLabel(ui.deviceColor)}",
        navigable = true,
        action = SettingAction.OpenAppearance,
    ),
    SettingsCategoryRow(
        id = "about",
        label = "关于",
        icon = PixelIcons.InfoBox,
        previewValue = "MeowSync $versionName",
        navigable = true,
        action = SettingAction.OpenAbout,
    ),
)

internal fun settingsSubRows(
    leaf: SettingsLeaf,
    ui: SettingsViewModel.UiState,
    fullscreenSupported: Boolean = ipodFullscreenSupported,
): List<SettingRow> = when (leaf) {
    SettingsLeaf.Server -> listOf(
        SettingRow(
            id = "server_url",
            label = "当前地址",
            value = ui.serverUrl.ifBlank { "未配置" },
            enabled = false,
            navigable = false,
            action = SettingAction.None,
        ),
        SettingRow(
            id = "ping",
            label = "测试连接",
            value = concisePingStatus(ui.pingResult, ui.pingInFlight),
            enabled = true,
            navigable = false,
            action = SettingAction.TestConnection,
        ),
        SettingRow(
            id = "change_server",
            label = "更换服务器",
            enabled = true,
            navigable = true,
            action = SettingAction.ChangeServer,
        ),
    )
    SettingsLeaf.Account -> buildList {
        add(
            SettingRow(
                id = "account_info",
                label = "当前账号",
                value = settingsAccountSummary(ui),
                enabled = false,
                navigable = false,
                action = SettingAction.None,
            ),
        )
        val account = ui.account
        val session = ui.session
        val authDisabled = session == SessionManager.SessionState.OPEN ||
            (session == SessionManager.SessionState.UNKNOWN && account?.authEnabled == false)
        val loggedIn = session == SessionManager.SessionState.LOGGED_IN
        when {
            authDisabled -> Unit
            loggedIn -> add(
                SettingRow(
                    id = "logout",
                    label = "退出登录",
                    enabled = true,
                    navigable = false,
                    action = SettingAction.Logout,
                ),
            )
            session != SessionManager.SessionState.UNKNOWN -> add(
                SettingRow(
                    id = "login",
                    label = "去登录",
                    enabled = true,
                    navigable = true,
                    action = SettingAction.Login,
                ),
            )
        }
    }
    SettingsLeaf.Playback -> listOf(
        SettingRow(
            id = "quality",
            label = "默认音质",
            value = shortQualityLabel(ui.audioQuality),
            enabled = true,
            navigable = true,
            action = SettingAction.OpenQuality,
        ),
        SettingRow(
            id = "loop",
            label = "循环模式",
            value = loopModeLabel(ui.loopMode),
            enabled = true,
            navigable = true,
            action = SettingAction.OpenLoop,
        ),
    )
    SettingsLeaf.Download -> listOf(
        SettingRow(
            id = "wifi",
            label = "仅 Wi-Fi 下载",
            value = onOffLabel(ui.wifiOnly),
            enabled = true,
            navigable = false,
            action = SettingAction.ToggleWifi,
        ),
        SettingRow(
            id = "token",
            label = "下载令牌",
            value = if (ui.downloadToken.isNullOrBlank()) "未配置" else "已配置",
            enabled = true,
            navigable = true,
            action = SettingAction.OpenToken,
        ),
        SettingRow(
            id = "clear_cache",
            label = "清除缓存",
            value = null,
            enabled = true,
            navigable = false,
            action = SettingAction.ClearCache,
        ),
    )
    SettingsLeaf.Appearance -> buildList {
        add(
            SettingRow(
                id = "chrome",
                label = "界面风格",
                value = chromeLabel(ui.uiChrome),
                enabled = true,
                navigable = true,
                action = SettingAction.OpenChrome,
            ),
        )
        add(
            SettingRow(
                id = "theme",
                label = "屏幕主题",
                value = themeLabel(ui.themeMode),
                enabled = true,
                navigable = true,
                action = SettingAction.OpenTheme,
            ),
        )
        add(
            SettingRow(
                id = "device",
                label = "机身颜色",
                value = deviceColorLabel(ui.deviceColor),
                enabled = true,
                navigable = true,
                action = SettingAction.OpenDeviceColor,
            ),
        )
        if (fullscreenSupported) {
            add(
                SettingRow(
                    id = "ipod_fullscreen",
                    label = "全屏显示",
                    value = onOffLabel(ui.ipodFullscreen),
                    enabled = true,
                    navigable = false,
                    action = SettingAction.ToggleFullscreen,
                ),
            )
        }
    }
    else -> emptyList()
}

internal fun <T> settingsChoiceChecked(optionKey: T, selectedKey: T): Boolean =
    optionKey == selectedKey

internal fun aboutLogicalToLazyIndex(logicalIndex: Int, infoRowCount: Int = 4): Int = when {
    logicalIndex < 0 -> -1
    logicalIndex < infoRowCount -> logicalIndex
    else -> logicalIndex + 1 // skip IpodSectionHeader("开源许可")
}
