package app.meowsync.core.data

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.meowsync.core.network.DownloadTokenStore
import app.meowsync.core.network.SharedPrefsServerUrlStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** §7.2 DataStore `settings` 文件（preferencesDataStore 委托） */
internal val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
)

/**
 * §7.2 设置仓库（DataStore）。
 *
 * 协调点（task §4/§7.2）：`server_url` 与 `download_token` 两键须同时写
 * `SharedPrefsServerUrlStore`/`DownloadTokenStore`——拦截器（OkHttp 同步链）
 * 只能同步读 SharedPreferences，读不到 DataStore。写路径双写；读口走
 * DataStore Flow，并对「SP 已写而 DS 未写」的外部写场景做 SP 兜底回填。
 */
@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    private val prefs: SharedPreferences,
) {
    /** 同步读口的 SP 委托载体（与 U1 NetworkModule 绑定的同一 prefs 文件） */
    private val serverUrlStore = SharedPrefsServerUrlStore(prefs)
    private val tokenStore = DownloadTokenStore(prefs)

    // ── 键清单 §7.2 ──
    companion object {
        val KEY_SERVER_URL = stringPreferencesKey("server_url")
        val KEY_AUDIO_QUALITY = intPreferencesKey("audio_quality")
        val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only_downloads")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val KEY_DOWNLOAD_TOKEN = stringPreferencesKey("download_token")
        val KEY_QQ_LOGGED_IN = booleanPreferencesKey("qq_logged_in")
        val KEY_LYRIC_FONT_SCALE = floatPreferencesKey("lyric_font_scale")
        val KEY_LYRIC_DISPLAY_MODE = stringPreferencesKey("lyric_display_mode")
        val KEY_PIXEL_SCANLINES = booleanPreferencesKey("pixel_scanlines")
        val KEY_PIXEL_DITHER = booleanPreferencesKey("pixel_dither")

        const val DEFAULT_AUDIO_QUALITY = 320000
        const val DEFAULT_THEME_MODE = "system"
        const val DEFAULT_SPEED = 1.0f
        const val DEFAULT_LYRIC_FONT_SCALE = 1.0f
        const val DEFAULT_LYRIC_DISPLAY_MODE = "dual"
        const val DEFAULT_PIXEL_SCANLINES = true
        const val DEFAULT_PIXEL_DITHER = false

        /** SP 侧 server_url 键（SharedPrefsServerUrlStore 私有键同字面值——兜底读用） */
        private const val SP_KEY_SERVER_URL = "server_url"
        const val QUALITY_HIGH = 320000
        const val QUALITY_STANDARD = 192000
        val THEME_MODES = setOf("system", "dark", "light")
        val SPEED_RANGE = 0.5f..3.0f

        /** §13.4 歌词页显示模式取值域：双语 / 仅原文 / 仅译文（默认 = DEFAULT_LYRIC_DISPLAY_MODE） */
        const val LYRIC_MODE_DUAL = "dual"
        const val LYRIC_MODE_ORIGINAL = "original"
        const val LYRIC_MODE_TRANSLATION = "translation"
        val LYRIC_DISPLAY_MODES =
            setOf(LYRIC_MODE_DUAL, LYRIC_MODE_ORIGINAL, LYRIC_MODE_TRANSLATION)
    }

    /**
     * 带前缀的完整 base URL；未配置为空串。SP 兜底覆盖「外部先写 SP」场景——
     * 回 SP 原始串而非 HttpUrl.toString()：DS 存的就是 trim 后原文，HttpUrl
     * 归一会补尾斜杠/编码，两读口形态须一致（否则设置页显示抖动）。
     */
    val serverUrl: Flow<String> = dataStore.data.map { p ->
        p[KEY_SERVER_URL]?.takeIf { it.isNotBlank() }
            ?: prefs.getString(SP_KEY_SERVER_URL, null)?.trim()?.takeIf { it.isNotBlank() }
            ?: ""
    }

    /** `br` 参数映射：320000 高音质 / 192000 标准 */
    val audioQuality: Flow<Int> = dataStore.data.map {
        it[KEY_AUDIO_QUALITY] ?: DEFAULT_AUDIO_QUALITY
    }

    /** 蜂窝下暂停排队下载任务（§11.2） */
    val wifiOnly: Flow<Boolean> = dataStore.data.map { it[KEY_WIFI_ONLY] ?: true }

    val themeMode: Flow<String> = dataStore.data.map {
        it[KEY_THEME_MODE]?.takeIf(THEME_MODES::contains) ?: DEFAULT_THEME_MODE
    }

    /** 0.5–3.0（§8.2 playbackParameters.speed 持久化） */
    val playbackSpeed: Flow<Float> = dataStore.data.map {
        it[KEY_PLAYBACK_SPEED]?.coerceIn(SPEED_RANGE) ?: DEFAULT_SPEED
    }

    /** §4.9 可选写令牌（DOWNLOAD_TOKEN 部署）；null=未配置 */
    val downloadToken: Flow<String?> = dataStore.data.map { p ->
        p[KEY_DOWNLOAD_TOKEN]?.takeIf { it.isNotBlank() } ?: tokenStore.token()
    }

    /** /qq/status 缓存（冷启兜底，§4.7 isUnplayable 凭据感知） */
    val qqLoggedIn: Flow<Boolean> = dataStore.data.map { it[KEY_QQ_LOGGED_IN] ?: false }

    val lyricFontScale: Flow<Float> = dataStore.data.map {
        it[KEY_LYRIC_FONT_SCALE] ?: DEFAULT_LYRIC_FONT_SCALE
    }

    /** §13.4 歌词页显示模式（dual/original/translation），未知值兜底 dual */
    val lyricDisplayMode: Flow<String> = dataStore.data.map {
        it[KEY_LYRIC_DISPLAY_MODE]?.takeIf(LYRIC_DISPLAY_MODES::contains)
            ?: DEFAULT_LYRIC_DISPLAY_MODE
    }.distinctUntilChanged()

    /** §7.3/§8 CRT 扫描线总开关（REDESIGN-SPEC：默认开、设置可关）；经 LocalPixelEffects 生效 */
    val pixelScanlines: Flow<Boolean> = dataStore.data.map {
        it[KEY_PIXEL_SCANLINES] ?: DEFAULT_PIXEL_SCANLINES
    }

    /** §8.3 播放器底衬 Bayer 抖动网点（默认关，可选增强）；经 LocalPixelEffects 生效 */
    val pixelDither: Flow<Boolean> = dataStore.data.map {
        it[KEY_PIXEL_DITHER] ?: DEFAULT_PIXEL_DITHER
    }

    /**
     * 写 server_url：先写 SP（拦截器即刻可见），再落 DataStore。
     * 归一化与 SharedPrefsServerUrlStore 同口径：trim；非 http(s) URL 视为清除。
     */
    suspend fun setServerUrl(raw: String) {
        val normalized = raw.trim().takeIf { it.isNotBlank() && it.toHttpUrlOrNull() != null }
        serverUrlStore.set(normalized)
        dataStore.edit { p ->
            if (normalized == null) p[KEY_SERVER_URL] = "" else p[KEY_SERVER_URL] = normalized
        }
    }

    /** 写 download_token：双写 SP + DataStore；blank/null = 清除 */
    suspend fun setDownloadToken(token: String?) {
        val normalized = token?.trim()?.takeIf { it.isNotBlank() }
        tokenStore.set(normalized)
        dataStore.edit { p ->
            if (normalized == null) p.remove(KEY_DOWNLOAD_TOKEN) else p[KEY_DOWNLOAD_TOKEN] = normalized
        }
    }

    suspend fun setAudioQuality(br: Int) {
        require(br == QUALITY_HIGH || br == QUALITY_STANDARD) { "unsupported br: $br" }
        dataStore.edit { it[KEY_AUDIO_QUALITY] = br }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        dataStore.edit { it[KEY_WIFI_ONLY] = enabled }
    }

    suspend fun setThemeMode(mode: String) {
        require(mode in THEME_MODES) { "unsupported themeMode: $mode" }
        dataStore.edit { it[KEY_THEME_MODE] = mode }
    }

    suspend fun setPlaybackSpeed(speed: Float) {
        dataStore.edit { it[KEY_PLAYBACK_SPEED] = speed.coerceIn(SPEED_RANGE) }
    }

    suspend fun setQqLoggedIn(loggedIn: Boolean) {
        dataStore.edit { it[KEY_QQ_LOGGED_IN] = loggedIn }
    }

    suspend fun setLyricFontScale(scale: Float) {
        dataStore.edit { it[KEY_LYRIC_FONT_SCALE] = scale }
    }

    suspend fun setLyricDisplayMode(mode: String) {
        require(mode in LYRIC_DISPLAY_MODES) { "unsupported lyricDisplayMode: $mode" }
        dataStore.edit { it[KEY_LYRIC_DISPLAY_MODE] = mode }
    }

    suspend fun setPixelScanlines(enabled: Boolean) {
        dataStore.edit { it[KEY_PIXEL_SCANLINES] = enabled }
    }

    suspend fun setPixelDither(enabled: Boolean) {
        dataStore.edit { it[KEY_PIXEL_DITHER] = enabled }
    }
}
