package io.github.aimkiray.meowsync.core.data

import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.aimkiray.meowsync.core.network.DownloadTokenStore
import io.github.aimkiray.meowsync.core.network.SharedPrefsServerUrlStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 极简 Map 版 SharedPreferences——仅 SettingsRepository 同权威路径用到的方法有实现 */
private class MapSharedPreferences : SharedPreferences {
    val map = HashMap<String, Any?>()

    var failCommit = false

    override fun getString(key: String, defValue: String?): String? =
        map[key] as? String ?: defValue

    override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues

    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) {}

    inner class Editor : SharedPreferences.Editor {
        private val ops = mutableListOf<() -> Unit>()
        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { ops += { map[key] = values } }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }
        override fun remove(key: String): SharedPreferences.Editor = apply { ops += { map.remove(key) } }
        override fun clear(): SharedPreferences.Editor = apply { ops += { map.clear() } }
        override fun commit(): Boolean {
            if (failCommit) return false
            ops.forEach { it() }; ops.clear(); return true
        }
        override fun apply() { ops.forEach { it() }; ops.clear() }
    }
}

/**
 * §7.2 SettingsRepository：DataStore 默认值/写读 + server_url/download_token
 * 同权威 SharedPrefsServerUrlStore/DownloadTokenStore（拦截器同步读口）协调点。
 */
// sdk>=26 使 datastore atomicMoveTo 走 Files.move(REPLACE_EXISTING)；JVM stub SDK_INT=0 的
// renameTo 分支在 Windows 无法覆盖既有文件
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class SettingsRepositoryTest {

    private lateinit var dir: File
    private lateinit var scope: CoroutineScope
    private lateinit var prefs: MapSharedPreferences
    private lateinit var ds: DataStore<Preferences>
    private lateinit var repo: SettingsRepository

    @Before
    fun setUp() {
        dir = kotlin.io.path.createTempDirectory("msds").toFile()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        prefs = MapSharedPreferences()
        ds = PreferenceDataStoreFactory.create(scope = scope) {
            File(dir, "settings.preferences_pb")
        }
        repo = SettingsRepository(ds, prefs)
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun `默认值面（S7-2 表）`() = runTest {
        assertEquals("", repo.serverUrl.first())
        assertEquals(320000, repo.audioQuality.first())
        assertTrue(repo.wifiOnly.first())
        assertEquals("system", repo.themeMode.first())
        assertEquals(1.0f, repo.playbackSpeed.first())
        assertEquals(1.0f, repo.playbackVolume.first(), 0.000001f)
        assertNull(repo.downloadToken.first())
        assertEquals(false, repo.qqLoggedIn.first())
        assertEquals(1.0f, repo.lyricFontScale.first())
        assertEquals("dual", repo.lyricDisplayMode.first())
        assertEquals(true, repo.pixelScanlines.first())
        assertEquals(false, repo.pixelDither.first())
        assertEquals("ALL", repo.loopMode.first())
        assertEquals(true, repo.ipodFullscreen.first())
    }

    @Test
    fun `DEFAULT_LOOP_MODE 常量钉 - 出厂默认列表循环且在白名单内`() {
        // 读口兜底/toLoopModeOrDefault 共同真源：串值必须是 LoopMode.name 白名单成员
        assertEquals("ALL", SettingsRepository.DEFAULT_LOOP_MODE)
        assertTrue(SettingsRepository.DEFAULT_LOOP_MODE in SettingsRepository.LOOP_MODES)
    }

    @Test
    fun `setLoopMode 写读回 + 脏值自愈`() = runTest {
        repo.setLoopMode("ONE")
        assertEquals("ONE", repo.loopMode.first())
        ds.edit { it[stringPreferencesKey("loop_mode")] = "bogus" }
        // 脏值兜底 DEFAULT_LOOP_MODE（=ALL）自愈
        assertEquals("ALL", repo.loopMode.first())
    }

    @Test
    fun `setServerUrl 同权威：DataStore + SharedPrefsServerUrlStore 同步读口`() = runTest {
        repo.setServerUrl("  http://192.168.1.5:3101/meowsync  ")
        assertEquals("http://192.168.1.5:3101/meowsync", repo.serverUrl.first())
        // 拦截器侧同步读口同值（URL 解析归一后含尾斜杠是 HttpUrl 语义）
        assertEquals(
            "http://192.168.1.5:3101/meowsync",
            SharedPrefsServerUrlStore(prefs).currentHttpUrl()?.toString()?.removeSuffix("/"),
        )
    }

    @Test
    fun `setServerUrl 非法值 → 两侧清除`() = runTest {
        repo.setServerUrl("http://a.b/")
        repo.setServerUrl("not a url")
        assertEquals("", repo.serverUrl.first())
        assertNull(SharedPrefsServerUrlStore(prefs).currentHttpUrl())
    }

    @Test
    fun `setDownloadToken 同权威与清除`() = runTest {
        repo.setDownloadToken("tok-1")
        assertEquals("tok-1", repo.downloadToken.first())
        assertEquals("tok-1", DownloadTokenStore(prefs).token())
        repo.setDownloadToken("  ")
        assertNull(repo.downloadToken.first())
        assertNull(DownloadTokenStore(prefs).token())
    }

    @Test
    fun `KV 同步读口：外部先写 SP 而 DS 无键时 Flow 仍见——原始串形态（不补尾斜杠）`() = runTest {
        SharedPrefsServerUrlStore(prefs).set("http://10.0.0.2:3199/")
        assertEquals("http://10.0.0.2:3199/", repo.serverUrl.first())
    }

    @Test
    fun `KV 读口回原始串而非 HttpUrl 归一形（无尾斜杠输入不补杠）`() = runTest {
        // DS 存 trim 后原文；若兜底回 HttpUrl.toString() 会补尾斜杠——两读口形态不一
        SharedPrefsServerUrlStore(prefs).set("http://10.0.0.2:3199")
        assertEquals("http://10.0.0.2:3199", repo.serverUrl.first())
        // 写入由 KV 提交
        repo.setServerUrl("http://192.168.1.5:3101/meowsync")
        assertEquals("http://192.168.1.5:3101/meowsync", repo.serverUrl.first())
    }

    @Test
    fun `legacy token cannot override authority or reappear after clear and restart`() = runTest {
        repo.setServerUrl("https://configured.example/meowsync")
        repo.setDownloadToken("current")
        ds.edit {
            it[SettingsRepository.KEY_SERVER_URL] = "https://stale.example/"
            it[SettingsRepository.KEY_DOWNLOAD_TOKEN] = "stale"
        }
        assertEquals("current", repo.downloadToken.first())
        assertEquals("https://configured.example/meowsync", repo.serverUrl.first())
        repo.setDownloadToken(null)
        val restarted = SettingsRepository(ds, prefs)
        assertNull(restarted.downloadToken.first())
        assertNull(DownloadTokenStore(prefs).token())
        restarted.migrateLegacyServerSettings()
        assertNull(ds.data.first()[SettingsRepository.KEY_DOWNLOAD_TOKEN])
        assertNull(ds.data.first()[SettingsRepository.KEY_SERVER_URL])
    }

    @Test
    fun `failed token setting and clearing do not publish a new value`() = runTest {
        repo.setDownloadToken("current")
        prefs.failCommit = true
        for (value in listOf("new", null)) {
            try {
                repo.setDownloadToken(value)
                org.junit.Assert.fail("expected failed persistence")
            } catch (_: java.io.IOException) {
                assertEquals("current", repo.downloadToken.first())
            }
        }
    }

    @Test
    fun `其余键写读与取值域钳制`() = runTest {
        repo.setAudioQuality(192000)
        assertEquals(192000, repo.audioQuality.first())
        repo.setWifiOnly(false)
        assertEquals(false, repo.wifiOnly.first())
        repo.setThemeMode("dark")
        assertEquals("dark", repo.themeMode.first())
        repo.setPlaybackSpeed(9f)   // 超界钳到 3.0
        assertEquals(3.0f, repo.playbackSpeed.first())
        repo.setQqLoggedIn(true)
        assertEquals(true, repo.qqLoggedIn.first())
        repo.setLyricFontScale(1.4f)
        assertEquals(1.4f, repo.lyricFontScale.first())
        repo.setLyricDisplayMode("translation")
        assertEquals("translation", repo.lyricDisplayMode.first())
        repo.setPixelScanlines(false)
        assertEquals(false, repo.pixelScanlines.first())
        repo.setPixelDither(true)
        assertEquals(true, repo.pixelDither.first())
        repo.setIpodFullscreen(false)
        assertEquals(false, repo.ipodFullscreen.first())
        repo.setIpodFullscreen(true)
        assertEquals(true, repo.ipodFullscreen.first())
    }

    @Test
    fun `playbackVolume Pixel 未写键默认 1_0 写读回并钳制 0_1 域`() = runTest {
        assertEquals("pixel", repo.uiChrome.first())
        assertEquals(1.0f, repo.playbackVolume.first(), 0.000001f)
        repo.setPlaybackVolume(0.54f)
        assertEquals(0.54f, repo.playbackVolume.first(), 0.000001f)
        repo.setPlaybackVolume(-0.2f)
        assertEquals(0f, repo.playbackVolume.first(), 0.000001f)
        repo.setPlaybackVolume(1.2f)
        assertEquals(1f, repo.playbackVolume.first(), 0.000001f)
    }

    @Test
    fun `playbackVolume iPod 未写键默认 0_5 已写键不随 chrome 变`() = runTest {
        assertEquals(1.0f, SettingsRepository.defaultPlaybackVolume(null), 0.000001f)
        assertEquals(1.0f, SettingsRepository.defaultPlaybackVolume("pixel"), 0.000001f)
        assertEquals(0.5f, SettingsRepository.defaultPlaybackVolume("ipod"), 0.000001f)
        repo.setUiChrome(SettingsRepository.UI_CHROME_IPOD)
        assertEquals(0.5f, repo.playbackVolume.first(), 0.000001f)
        repo.setPlaybackVolume(0.72f)
        assertEquals(0.72f, repo.playbackVolume.first(), 0.000001f)
        repo.setUiChrome(SettingsRepository.UI_CHROME_PIXEL)
        assertEquals(0.72f, repo.playbackVolume.first(), 0.000001f)
    }

    @Test
    fun `lyricDisplayMode - DS 内预置脏值读出兜底 dual`() = runTest {
        // 绕开 setLyricDisplayMode 的取值域守卫直写脏值，验读口兜底口径
        ds.edit { it[SettingsRepository.KEY_LYRIC_DISPLAY_MODE] = "bogus" }
        assertEquals("dual", repo.lyricDisplayMode.first())
    }

    @Test
    fun `setLyricDisplayMode - 非法值抛 IllegalArgumentException`() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.setLyricDisplayMode("bogus") }
        }
    }
}
