package io.github.aimkiray.meowsync.feature.settings

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.SessionManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IpodSettingsMenuTest {

    @Test
    fun rootCategories_haveSixConciseRowsAndPreviews() {
        val ui = SettingsViewModel.UiState(
            serverUrl = "https://music.example.com/",
            audioQuality = SettingsRepository.QUALITY_HIGH,
            loopMode = "ALL",
            wifiOnly = true,
            downloadToken = "secret-token",
            uiChrome = SettingsRepository.UI_CHROME_IPOD,
            themeMode = "light",
            deviceColor = SettingsRepository.DEVICE_COLOR_SILVER,
            session = SessionManager.SessionState.LOGGED_IN,
            account = AccountInfo(
                authEnabled = true,
                authenticated = true,
                username = "alice",
                role = "admin",
            ),
            pingResult = "连接正常",
        )
        val rows = settingsCategoryRows(ui, versionName = "1.2.3")
        assertEquals(6, rows.size)
        assertEquals(
            listOf("服务器", "账号", "播放", "下载与缓存", "外观", "关于"),
            rows.map { it.label },
        )
        assertTrue(rows.all { it.navigable })
        assertEquals("music.example.com · 正常", rows[0].previewValue)
        assertEquals("alice · admin", rows[1].previewValue)
        assertEquals("高音质 · 列表循环", rows[2].previewValue)
        assertEquals("仅 Wi-Fi 开 · 令牌已配", rows[3].previewValue)
        assertEquals("iPod · 浅色 · 银色", rows[4].previewValue)
        assertEquals("MeowSync 1.2.3", rows[5].previewValue)
    }

    @Test
    fun conciseHelpers_formatHostPingAndQualityCleanly() {
        assertEquals("未配置", conciseServerHost(""))
        assertEquals("未配置", conciseServerHost("   "))
        assertEquals("host:8080", conciseServerHost("http://host:8080/"))
        assertEquals("music.meowsync.dev", conciseServerHost("https://music.meowsync.dev///"))
        assertEquals("高音质", shortQualityLabel(SettingsRepository.QUALITY_HIGH))
        assertEquals("标准", shortQualityLabel(SettingsRepository.QUALITY_STANDARD))
        assertEquals("测试中…", concisePingStatus("连接正常", inFlight = true))
        assertEquals("正常", concisePingStatus("连接正常", inFlight = false))
        assertEquals("连接超时", concisePingStatus("连接超时", inFlight = false))
        assertNull(concisePingStatus(null, inFlight = false))
    }

    @Test
    fun subPages_exposeExpectedRowsAndActions() {
        val baseUi = SettingsViewModel.UiState(
            serverUrl = "https://music.example.com",
            audioQuality = SettingsRepository.QUALITY_STANDARD,
            loopMode = "ONE",
            wifiOnly = false,
            downloadToken = null,
            uiChrome = SettingsRepository.UI_CHROME_IPOD,
            themeMode = "dark",
            deviceColor = SettingsRepository.DEVICE_COLOR_BLACK,
            session = SessionManager.SessionState.LOGGED_IN,
            account = AccountInfo(authEnabled = true, authenticated = true, username = "bob", role = "user"),
        )

        val server = settingsSubRows(SettingsLeaf.Server, baseUi)
        assertEquals(listOf("当前地址", "测试连接", "更换服务器"), server.map { it.label })
        assertFalse(server[0].enabled)
        assertTrue(server[1].enabled)
        assertFalse(server[1].navigable)
        assertTrue(server[2].navigable)

        // While ping is in flight, the ping row stays enabled so wheel highlight never jumps away.
        val serverPinging = settingsSubRows(SettingsLeaf.Server, baseUi.copy(pingInFlight = true))
        assertTrue(serverPinging[1].enabled)
        assertEquals("测试中…", serverPinging[1].value)

        val accountLoggedIn = settingsSubRows(SettingsLeaf.Account, baseUi)
        assertEquals(listOf("当前账号", "退出登录"), accountLoggedIn.map { it.label })
        assertFalse(accountLoggedIn[0].enabled)
        assertEquals(SettingAction.Logout, accountLoggedIn[1].action)

        val accountOpen = settingsSubRows(
            SettingsLeaf.Account,
            baseUi.copy(session = SessionManager.SessionState.OPEN, account = AccountInfo(false, false)),
        )
        assertEquals(listOf("当前账号"), accountOpen.map { it.label })
        assertEquals("开放模式", accountOpen[0].value)

        val accountLoggedOut = settingsSubRows(
            SettingsLeaf.Account,
            baseUi.copy(session = SessionManager.SessionState.LOGGED_OUT, account = AccountInfo(true, false)),
        )
        assertEquals(listOf("当前账号", "去登录"), accountLoggedOut.map { it.label })
        assertTrue(accountLoggedOut[1].navigable)

        val playback = settingsSubRows(SettingsLeaf.Playback, baseUi)
        assertEquals(listOf("默认音质", "循环模式"), playback.map { it.label })
        assertEquals(listOf("标准", "单曲循环"), playback.map { it.value })
        assertTrue(playback.all { it.navigable })

        val download = settingsSubRows(SettingsLeaf.Download, baseUi)
        assertEquals(listOf("仅 Wi-Fi 下载", "下载令牌", "清除缓存"), download.map { it.label })
        assertEquals(listOf("关", "未配置", null), download.map { it.value })
        assertFalse(download[0].navigable)
        assertTrue(download[1].navigable)
        assertEquals("clear_cache", download[2].id)
        assertTrue(download[2].enabled)
        assertFalse(download[2].navigable)
        assertEquals(SettingAction.ClearCache, download[2].action)

        val appearance = settingsSubRows(SettingsLeaf.Appearance, baseUi, fullscreenSupported = true)
        assertEquals(listOf("界面风格", "屏幕主题", "机身颜色", "全屏显示"), appearance.map { it.label })
        assertEquals(listOf("iPod", "深色", "黑色", "开"), appearance.map { it.value })
        assertEquals(listOf(true, true, true, false), appearance.map { it.navigable })
        assertEquals("ipod_fullscreen", appearance[3].id)
        assertEquals(SettingAction.ToggleFullscreen, appearance[3].action)

        val appearanceNotFullscreen = settingsSubRows(
            SettingsLeaf.Appearance,
            baseUi.copy(ipodFullscreen = false),
            fullscreenSupported = true,
        )
        assertEquals("关", appearanceNotFullscreen[3].value)
        assertEquals(SettingAction.ToggleFullscreen, appearanceNotFullscreen[3].action)

        val appearanceUnsupported = settingsSubRows(
            SettingsLeaf.Appearance,
            baseUi,
            fullscreenSupported = false,
        )
        assertEquals(listOf("界面风格", "屏幕主题", "机身颜色"), appearanceUnsupported.map { it.label })
        assertTrue(appearanceUnsupported.all { it.navigable })
        assertTrue(appearanceUnsupported.none { it.id == "ipod_fullscreen" })
    }

    @Test
    fun hierarchy_choicePagesReturnToParentCategory() {
        assertNull(settingsLeafParent(SettingsLeaf.Root))
        assertEquals(SettingsLeaf.Root, settingsLeafParent(SettingsLeaf.Server))
        assertEquals(SettingsLeaf.Root, settingsLeafParent(SettingsLeaf.Account))
        assertEquals(SettingsLeaf.Root, settingsLeafParent(SettingsLeaf.Playback))
        assertEquals(SettingsLeaf.Root, settingsLeafParent(SettingsLeaf.Download))
        assertEquals(SettingsLeaf.Root, settingsLeafParent(SettingsLeaf.Appearance))
        assertEquals(SettingsLeaf.Root, settingsLeafParent(SettingsLeaf.About))
        assertEquals(SettingsLeaf.Playback, settingsLeafParent(SettingsLeaf.Quality))
        assertEquals(SettingsLeaf.Playback, settingsLeafParent(SettingsLeaf.Loop))
        assertEquals(SettingsLeaf.Download, settingsLeafParent(SettingsLeaf.Token))
        assertEquals(SettingsLeaf.Appearance, settingsLeafParent(SettingsLeaf.Chrome))
        assertEquals(SettingsLeaf.Appearance, settingsLeafParent(SettingsLeaf.Theme))
        assertEquals(SettingsLeaf.Appearance, settingsLeafParent(SettingsLeaf.DeviceColor))
        assertEquals(0, settingsLeafDepth(SettingsLeaf.Root))
        assertEquals(1, settingsLeafDepth(SettingsLeaf.Appearance))
        assertEquals(2, settingsLeafDepth(SettingsLeaf.Token))
        assertEquals(2, settingsLeafDepth(SettingsLeaf.Theme))
    }

    @Test
    fun choiceChecked_andAboutIndexMapping() {
        assertTrue(settingsChoiceChecked("dark", "dark"))
        assertFalse(settingsChoiceChecked("light", "dark"))

        assertEquals(-1, aboutLogicalToLazyIndex(-1))
        assertEquals(0, aboutLogicalToLazyIndex(0))
        assertEquals(3, aboutLogicalToLazyIndex(3))
        // Index 4 skips the "开源许可" section header at LazyColumn index 4
        assertEquals(5, aboutLogicalToLazyIndex(4))
        assertEquals(7, aboutLogicalToLazyIndex(6))
    }
}
