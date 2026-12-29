package io.github.aimkiray.meowsync.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.aimkiray.meowsync.core.themepack.PACK_ID_PATTERN
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException

/** DataStore preferences; URL and token use the same synchronous KV as the transport. */
class SettingsRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val kv: KeyValueStore,
    private val verifyCredentials: (() -> Unit)?,
    private val ioDispatcher: CoroutineDispatcher = platformIoDispatcher,
) {
    constructor(
        dataStore: DataStore<Preferences>,
        kv: KeyValueStore,
        ioDispatcher: CoroutineDispatcher = platformIoDispatcher,
    ) : this(dataStore, kv, null, ioDispatcher)

    // ── 键清单 §7.2 ──
    companion object {
        val KEY_SERVER_URL = stringPreferencesKey("server_url")

        /**
         * 换服迁移未完成标记（S3）：非空 = 迁移目标地址。语义见
         * [pendingServerSwitch]/[setPendingServerSwitch]——不承载任何用户设置，
         * 迁移成功即清除；独立键避免复用 server_url/download_token 等有主键
         * 造成「标记即改配置」的副作用。
         */
        val KEY_PENDING_SERVER_SWITCH = stringPreferencesKey("pending_server_switch_url")
        val KEY_AUDIO_QUALITY = intPreferencesKey("audio_quality")
        val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only_downloads")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val KEY_PLAYBACK_VOLUME = floatPreferencesKey("playback_volume")
        val KEY_DOWNLOAD_TOKEN = stringPreferencesKey("download_token")
        val KEY_QQ_LOGGED_IN = booleanPreferencesKey("qq_logged_in")
        val KEY_LYRIC_FONT_SCALE = floatPreferencesKey("lyric_font_scale")
        val KEY_LYRIC_DISPLAY_MODE = stringPreferencesKey("lyric_display_mode")
        val KEY_PIXEL_SCANLINES = booleanPreferencesKey("pixel_scanlines")
        val KEY_PIXEL_DITHER = booleanPreferencesKey("pixel_dither")
        val KEY_LOOP_MODE = stringPreferencesKey("loop_mode")

        const val DEFAULT_AUDIO_QUALITY = 320000
        const val DEFAULT_THEME_MODE = "system"
        const val DEFAULT_SPEED = 1.0f
        /** iPod chrome unset default (DESIGN §12). Pixel unset is [DEFAULT_PLAYBACK_VOLUME_PIXEL]. */
        const val DEFAULT_PLAYBACK_VOLUME = 0.5f
        const val DEFAULT_PLAYBACK_VOLUME_PIXEL = 1.0f
        const val DEFAULT_LYRIC_FONT_SCALE = 1.0f
        const val DEFAULT_LYRIC_DISPLAY_MODE = "dual"
        const val DEFAULT_PIXEL_SCANLINES = true
        const val DEFAULT_PIXEL_DITHER = false
        /** §9.1 循环模式出厂默认 = 列表循环（ALL）——未写偏好/脏值时 `loopMode` 读口兜底值 */
        const val DEFAULT_LOOP_MODE = "ALL"

        /** 平台 KV 侧 server_url 键（SharedPrefsServerUrlStore 私有键同字面值——兜底读用） */
        private const val SP_KEY_SERVER_URL = "server_url"
        /** 平台 KV 侧 download_token 键（DownloadTokenStore 私有键同字面值） */
        private const val SP_KEY_DOWNLOAD_TOKEN = "download_token"
        const val QUALITY_HIGH = 320000
        const val QUALITY_STANDARD = 192000
        val THEME_MODES = setOf("system", "dark", "light")
        val SPEED_RANGE = 0.5f..3.0f
        val PLAYBACK_VOLUME_RANGE = 0f..1f

        /** §13.4 歌词字号缩放取值域（步进 0.1，读写口同钳） */
        val LYRIC_FONT_SCALE_RANGE = 0.8f..1.6f

        /** §13.4 歌词页显示模式取值域：双语 / 仅原文 / 仅译文（默认 = DEFAULT_LYRIC_DISPLAY_MODE） */
        const val LYRIC_MODE_DUAL = "dual"
        const val LYRIC_MODE_ORIGINAL = "original"
        const val LYRIC_MODE_TRANSLATION = "translation"
        val LYRIC_DISPLAY_MODES =
            setOf(LYRIC_MODE_DUAL, LYRIC_MODE_ORIGINAL, LYRIC_MODE_TRANSLATION)

        /** §9.1 循环模式取值域 = `LoopMode.name` 串（data 层不引 playback 枚举——白名单形制同 LYRIC_DISPLAY_MODES） */
        val LOOP_MODES = setOf("NONE", "ALL", "ONE")

        // ── 主题包维度 `theme_id`（themepack-candidate-A §5.3；与 theme_mode 三态正交） ──
        val KEY_THEME_ID = stringPreferencesKey("theme_id")
        const val THEME_ID_PIXEL = "pixel"                    // 内置色板
        const val THEME_ID_PACK_PREFIX = "pack:"              // "pack:qq10006048" / "pack:p<12hex>"
        const val DEFAULT_THEME_ID = THEME_ID_PIXEL
        /** 钉形白名单（D8 严形——脏值更严自愈）；packId 取值域引 themepack 包单一事实源 */
        val THEME_ID_PATTERN = Regex("^pack:(${PACK_ID_PATTERN.pattern})$")

        // ── 界面 chrome（与 theme_mode / theme_id 正交；ipod 不是 theme_id） ──
        val KEY_UI_CHROME = stringPreferencesKey("ui_chrome")
        val KEY_DEVICE_COLOR = stringPreferencesKey("device_color")
        val KEY_IPOD_FULLSCREEN = booleanPreferencesKey("ipod_fullscreen")
        const val UI_CHROME_PIXEL = "pixel"
        const val UI_CHROME_IPOD = "ipod"
        const val DEFAULT_UI_CHROME = UI_CHROME_PIXEL
        const val DEVICE_COLOR_SILVER = "silver"
        const val DEVICE_COLOR_BLACK = "black"
        const val DEVICE_COLOR_U2 = "u2"
        const val DEVICE_COLOR_SAKURA = "sakura"
        const val DEVICE_COLOR_BLACK_PINK = "black_pink"
        const val DEVICE_COLOR_RED_WHEEL = "red_wheel"
        const val DEFAULT_DEVICE_COLOR = DEVICE_COLOR_SILVER
        const val DEFAULT_IPOD_FULLSCREEN = true
        val UI_CHROMES = setOf(UI_CHROME_PIXEL, UI_CHROME_IPOD)

        /**
         * Unset [KEY_PLAYBACK_VOLUME] default: Pixel 1.0, iPod 0.5.
         * A persisted key always wins, including across chrome switches.
         */
        fun defaultPlaybackVolume(uiChrome: String?): Float =
            if (uiChrome == UI_CHROME_IPOD) DEFAULT_PLAYBACK_VOLUME else DEFAULT_PLAYBACK_VOLUME_PIXEL
        val DEVICE_COLOR_ORDER = listOf(
            DEVICE_COLOR_SILVER,
            DEVICE_COLOR_BLACK,
            DEVICE_COLOR_U2,
            DEVICE_COLOR_SAKURA,
            DEVICE_COLOR_BLACK_PINK,
            DEVICE_COLOR_RED_WHEEL,
        )
        val DEVICE_COLORS = DEVICE_COLOR_ORDER.toSet()
    }

    private val kvRevision = MutableStateFlow(0L)
    val serverUrl: Flow<String> = kvRevision.map {
        kv.getString(SP_KEY_SERVER_URL)?.trim().orEmpty()
    }.distinctUntilChanged().flowOn(ioDispatcher)

    internal suspend fun verifyServerCredentials() {
        val verify = verifyCredentials ?: return
        withContext(ioDispatcher) {
            try {
                verify()
            } finally {
                kvRevision.update { it + 1 }
            }
        }
    }

    /** Called under the server switch mutex before opening the startup gate. */
    internal suspend fun migrateLegacyServerSettings() {
        val legacy = dataStore.data.first()
        val legacyUrl = legacy[KEY_SERVER_URL]?.trim()?.takeIf { isHttpUrl(it) }
        withContext(ioDispatcher) {
            if (kv.getString(SP_KEY_SERVER_URL) == null && legacyUrl != null) {
                writeServerSetting(SP_KEY_SERVER_URL, legacyUrl)
            }
            // iOS validates the record once the final deployment is committed.
            if (verifyCredentials == null) kv.getString(SP_KEY_DOWNLOAD_TOKEN)
        }
        if (legacy.contains(KEY_SERVER_URL) || legacy.contains(KEY_DOWNLOAD_TOKEN)) {
            dataStore.edit {
                it.remove(KEY_SERVER_URL)
                // A stale token has no reliable deployment binding; never promote it.
                it.remove(KEY_DOWNLOAD_TOKEN)
            }
        }
    }

    /**
     * S3 换服迁移未完成标记读口：非空 = 目标 base URL（已完成 flip、清域可能
     * 被返回键/进程死亡截断）。读取失败阻止同步和启动导航，直到重试成功。
     */
    val pendingServerSwitch: Flow<String?> = dataStore.data.map { p ->
        p[KEY_PENDING_SERVER_SWITCH]?.takeIf { it.isNotBlank() }
    }

    /**
     * S3 迁移标记写口（幂等）：null/blank = 清除；重复写同一值无额外语义。
     * 只落 DataStore（恢复判断在读网前完成，无需拦截器同步读口双写）。
     */
    suspend fun setPendingServerSwitch(targetUrl: String?) {
        val normalized = targetUrl?.trim()?.takeIf { it.isNotBlank() }
        dataStore.edit { p ->
            if (normalized == null) {
                p.remove(KEY_PENDING_SERVER_SWITCH)
            } else {
                p[KEY_PENDING_SERVER_SWITCH] = normalized
            }
        }
    }

    /** `br` 参数映射：320000 高音质 / 192000 标准（白名单外脏值兜底默认，同 themeMode/loopMode 口径） */
    val audioQuality: Flow<Int> = dataStore.data.map {
        it[KEY_AUDIO_QUALITY]?.takeIf { v -> v == QUALITY_HIGH || v == QUALITY_STANDARD }
            ?: DEFAULT_AUDIO_QUALITY
    }

    /** 蜂窝下暂停排队下载任务（§11.2） */
    val wifiOnly: Flow<Boolean> = dataStore.data.map { it[KEY_WIFI_ONLY] ?: true }

    // The startup error screen still needs a theme when the preferences file is unreadable.
    private val appearancePrefs = dataStore.data.catch { error ->
        if (error !is Exception || error is CancellationException) throw error
        emit(emptyPreferences())
    }

    val themeMode: Flow<String> = appearancePrefs.map {
        it[KEY_THEME_MODE]?.takeIf(THEME_MODES::contains) ?: DEFAULT_THEME_MODE
    }

    /** 0.5–3.0（§8.2 playbackParameters.speed 持久化） */
    val playbackSpeed: Flow<Float> = dataStore.data.map {
        it[KEY_PLAYBACK_SPEED]?.takeUnless { v -> v.isNaN() }?.coerceIn(SPEED_RANGE) ?: DEFAULT_SPEED
    }

    /** 归一化 player-media volume（0–1；未写键时 Pixel=1.0 / iPod=0.5；非硬件 stream volume） */
    val playbackVolume: Flow<Float> = dataStore.data.map { prefs ->
        prefs[KEY_PLAYBACK_VOLUME]
            ?.takeUnless { v -> v.isNaN() }
            ?.coerceIn(PLAYBACK_VOLUME_RANGE)
            ?: defaultPlaybackVolume(prefs[KEY_UI_CHROME])
    }.distinctUntilChanged()

    /** §4.9 可选写令牌（DOWNLOAD_TOKEN 部署）；null=未配置 */
    val downloadToken: Flow<String?> = kvRevision.map {
        kv.getString(SP_KEY_DOWNLOAD_TOKEN)?.trim()?.takeIf { it.isNotBlank() }
    }.distinctUntilChanged().flowOn(ioDispatcher)

    /** /qq/status 缓存（冷启兜底，§4.7 isUnplayable 凭据感知） */
    val qqLoggedIn: Flow<Boolean> = dataStore.data.map { it[KEY_QQ_LOGGED_IN] ?: false }

    /** §13.4 歌词字号缩放 0.8–1.6（读口钳制同 playbackSpeed 口径） */
    val lyricFontScale: Flow<Float> = dataStore.data.map {
        it[KEY_LYRIC_FONT_SCALE]?.takeUnless { v -> v.isNaN() }?.coerceIn(LYRIC_FONT_SCALE_RANGE)
            ?: DEFAULT_LYRIC_FONT_SCALE
    }.distinctUntilChanged()

    /** §13.4 歌词页显示模式（dual/original/translation），未知值兜底 dual */
    val lyricDisplayMode: Flow<String> = dataStore.data.map {
        it[KEY_LYRIC_DISPLAY_MODE]?.takeIf(LYRIC_DISPLAY_MODES::contains)
            ?: DEFAULT_LYRIC_DISPLAY_MODE
    }.distinctUntilChanged()

    /** §7.3/§8 CRT 扫描线总开关（REDESIGN-SPEC：默认开、设置可关）；经 LocalPixelEffects 生效 */
    val pixelScanlines: Flow<Boolean> = appearancePrefs.map {
        it[KEY_PIXEL_SCANLINES] ?: DEFAULT_PIXEL_SCANLINES
    }

    /** §8.3 播放器底衬 Bayer 抖动网点（默认关，可选增强）；经 LocalPixelEffects 生效 */
    val pixelDither: Flow<Boolean> = appearancePrefs.map {
        it[KEY_PIXEL_DITHER] ?: DEFAULT_PIXEL_DITHER
    }

    /** §9.1 队列循环模式偏好——存 `LoopMode.name`（NONE/ALL/ONE）；未写/脏值兜底 DEFAULT_LOOP_MODE（=ALL）自愈 */
    val loopMode: Flow<String> = dataStore.data.map {
        it[KEY_LOOP_MODE]?.takeIf(LOOP_MODES::contains) ?: DEFAULT_LOOP_MODE
    }.distinctUntilChanged()

    /**
     * `theme_id` 读口（§5.3）——`pixel`（内置）| `pack:<packId>`（白名单钉形，
     * 脏值/残值回落 pixel，同 themeMode 自愈口径 + distinctUntilChanged）。
     * 包删后残留 `pack:*` 由解析层 `load()==null → pixel` 二次自愈（双保险）。
     */
    val themeId: Flow<String> = appearancePrefs.map {
        it[KEY_THEME_ID]?.takeIf { v ->
            v == THEME_ID_PIXEL || THEME_ID_PATTERN.matches(v)
        } ?: DEFAULT_THEME_ID
    }.distinctUntilChanged()

    /**
     * `ui_chrome`：`pixel` | `ipod`。缺席读默认；脏值（含大小写）读默认并
     * 在事务里回写修复——回写前复核当前 raw，避免盖掉并发的合法选择。
     */
    val uiChrome: Flow<String> = repairedStringPref(
        KEY_UI_CHROME, UI_CHROMES, DEFAULT_UI_CHROME,
    )

    /** `device_color`：`silver` | `black`。形制同 [uiChrome]；隐藏时仍持久化。 */
    val deviceColor: Flow<String> = repairedStringPref(
        KEY_DEVICE_COLOR, DEVICE_COLORS, DEFAULT_DEVICE_COLOR,
    )

    /** iPod 模式沉浸式全屏显示（隐藏状态栏/导航栏，手势边缘上滑临时呼出），默认开。 */
    val ipodFullscreen: Flow<Boolean> = appearancePrefs.map {
        it[KEY_IPOD_FULLSCREEN] ?: DEFAULT_IPOD_FULLSCREEN
    }.distinctUntilChanged()

    suspend fun setServerUrl(raw: String) {
        val normalized = raw.trim().takeIf { it.isNotBlank() && isHttpUrl(it) }
        // Invalidate the only legacy URL source before a user write/clear can supersede it.
        dataStore.edit { it.remove(KEY_SERVER_URL) }
        writeServerSetting(SP_KEY_SERVER_URL, normalized)
    }

    suspend fun setDownloadToken(token: String?) = serverSwitchMigrationMutex.withLock {
        if (pendingServerSwitch.first() != null) throw IOException("server switch incomplete")
        writeDownloadToken(token)
    }

    internal suspend fun clearDownloadTokenForServerSwitch() = writeDownloadToken(null)

    private suspend fun writeDownloadToken(token: String?) {
        dataStore.edit { it.remove(KEY_DOWNLOAD_TOKEN) }
        writeServerSetting(SP_KEY_DOWNLOAD_TOKEN, token?.trim()?.takeIf { it.isNotBlank() })
    }

    private suspend fun writeServerSetting(key: String, value: String?) = withContext(ioDispatcher) {
        kv.setString(key, value)
        kvRevision.update { it + 1 }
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
        val clamped = if (speed.isNaN()) DEFAULT_SPEED else speed.coerceIn(SPEED_RANGE)
        dataStore.edit { it[KEY_PLAYBACK_SPEED] = clamped }
    }

    suspend fun setPlaybackVolume(volume: Float) {
        val clamped = if (volume.isNaN()) DEFAULT_PLAYBACK_VOLUME else volume.coerceIn(PLAYBACK_VOLUME_RANGE)
        dataStore.edit { it[KEY_PLAYBACK_VOLUME] = clamped }
    }

    suspend fun setQqLoggedIn(loggedIn: Boolean) {
        dataStore.edit { it[KEY_QQ_LOGGED_IN] = loggedIn }
    }

    suspend fun setLyricFontScale(scale: Float) {
        val clamped = if (scale.isNaN()) DEFAULT_LYRIC_FONT_SCALE else scale.coerceIn(LYRIC_FONT_SCALE_RANGE)
        dataStore.edit { it[KEY_LYRIC_FONT_SCALE] = clamped }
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

    /** 写 loop_mode：`LoopMode.name` 串（白名单同 setLyricDisplayMode 口径） */
    suspend fun setLoopMode(mode: String) {
        require(mode in LOOP_MODES) { "unsupported loopMode: $mode" }
        dataStore.edit { it[KEY_LOOP_MODE] = mode }
    }

    /**
     * 写 `theme_id`（§5.3）——格式白名单 require（同 setThemeMode 形制）：
     * `pixel` 或 `pack:<packId>`（`qq\d{5,10}`|`p[0-9a-f]{12}`）。
     * 删激活包须先 `setThemeId(THEME_ID_PIXEL)` 再 `store.delete`（先切走再删）。
     */
    suspend fun setThemeId(id: String) {
        require(id == THEME_ID_PIXEL || THEME_ID_PATTERN.matches(id)) {
            "unsupported themeId: $id"
        }
        dataStore.edit { it[KEY_THEME_ID] = id }
    }

    suspend fun setUiChrome(value: String) {
        require(value in UI_CHROMES) { "unsupported uiChrome: $value" }
        dataStore.edit { it[KEY_UI_CHROME] = value }
    }

    suspend fun setDeviceColor(value: String) {
        require(value in DEVICE_COLORS) { "unsupported deviceColor: $value" }
        dataStore.edit { it[KEY_DEVICE_COLOR] = value }
    }

    suspend fun setIpodFullscreen(enabled: Boolean) {
        dataStore.edit { it[KEY_IPOD_FULLSCREEN] = enabled }
    }

    /**
     * 白名单字符串偏好：缺席 → 默认（不eager写）；在场但不在白名单 → 发射默认
     * 并在同一 DataStore 事务里回写默认，且只动本键。
     */
    private fun repairedStringPref(
        key: Preferences.Key<String>,
        allowed: Set<String>,
        default: String,
    ): Flow<String> = appearancePrefs
        .map { it[key] }
        .distinctUntilChanged()
        .transform { raw ->
            when {
                raw == null -> emit(default)
                raw in allowed -> emit(raw)
                else -> {
                    try {
                        dataStore.edit { prefs ->
                            if (prefs[key] == raw) prefs[key] = default
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Self-heal write is best-effort; still emit the safe default.
                    }
                    emit(default)
                }
            }
        }
        .distinctUntilChanged()

    /** Test seam: raw backing value after self-heal, not the Flow default. */
    internal suspend fun peekString(key: Preferences.Key<String>): String? =
        dataStore.data.first()[key]
}
