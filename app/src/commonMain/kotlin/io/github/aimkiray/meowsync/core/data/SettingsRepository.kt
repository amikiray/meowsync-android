package io.github.aimkiray.meowsync.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.aimkiray.meowsync.core.themepack.PACK_ID_PATTERN
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * §7.2 设置仓库（DataStore）。
 *
 * 协调点（task §4/§7.2）：`server_url` 与 `download_token` 两键须同时写
 * 同步读载体（原 `SharedPrefsServerUrlStore`/`DownloadTokenStore`——拦截器
 * OkHttp 同步链只能同步读平台 KV，读不到 DataStore；KMP 化后该载体抽象为
 * `KeyValueStore`，Android actual 落同一 SharedPreferences 文件同键位）。
 * 写路径双写；读口走 DataStore Flow，并对「KV 已写而 DS 未写」的外部写场景
 * 做 KV 兜底回填。
 *
 * 注入面：KMP 化摘除 `@Inject`（javax.inject 无 common 变体）——装配收口在
 * `di/DatabaseModule` 显式 `@Provides`（singleton 语义不变）。
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val kv: KeyValueStore,
) {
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
    }

    /**
     * 带前缀的完整 base URL；未配置为空串。KV 兜底覆盖「外部先写平台 KV」场景——
     * 回 KV 原始串而非 HttpUrl.toString()：DS 存的就是 trim 后原文，HttpUrl
     * 归一会补尾斜杠/编码，两读口形态须一致（否则设置页显示抖动）。
     */
    val serverUrl: Flow<String> = dataStore.data.map { p ->
        p[KEY_SERVER_URL]?.takeIf { it.isNotBlank() }
            ?: kv.getString(SP_KEY_SERVER_URL)?.trim()?.takeIf { it.isNotBlank() }
            ?: ""
    }

    /**
     * S3 换服迁移未完成标记读口：非空 = 目标 base URL（已完成 flip、清域可能
     * 被返回键/进程死亡截断）。读不到（上游异常）由消费方按「无未完成迁移」
     * 降级并告警——不阻塞登录。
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

    val themeMode: Flow<String> = dataStore.data.map {
        it[KEY_THEME_MODE]?.takeIf(THEME_MODES::contains) ?: DEFAULT_THEME_MODE
    }

    /** 0.5–3.0（§8.2 playbackParameters.speed 持久化） */
    val playbackSpeed: Flow<Float> = dataStore.data.map {
        it[KEY_PLAYBACK_SPEED]?.coerceIn(SPEED_RANGE) ?: DEFAULT_SPEED
    }

    /** §4.9 可选写令牌（DOWNLOAD_TOKEN 部署）；null=未配置 */
    val downloadToken: Flow<String?> = dataStore.data.map { p ->
        p[KEY_DOWNLOAD_TOKEN]?.takeIf { it.isNotBlank() }
            ?: kv.getString(SP_KEY_DOWNLOAD_TOKEN)?.trim()?.takeIf { it.isNotBlank() }
    }

    /** /qq/status 缓存（冷启兜底，§4.7 isUnplayable 凭据感知） */
    val qqLoggedIn: Flow<Boolean> = dataStore.data.map { it[KEY_QQ_LOGGED_IN] ?: false }

    /** §13.4 歌词字号缩放 0.8–1.6（读口钳制同 playbackSpeed 口径） */
    val lyricFontScale: Flow<Float> = dataStore.data.map {
        it[KEY_LYRIC_FONT_SCALE]?.coerceIn(LYRIC_FONT_SCALE_RANGE)
            ?: DEFAULT_LYRIC_FONT_SCALE
    }.distinctUntilChanged()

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

    /** §9.1 队列循环模式偏好——存 `LoopMode.name`（NONE/ALL/ONE）；未写/脏值兜底 DEFAULT_LOOP_MODE（=ALL）自愈 */
    val loopMode: Flow<String> = dataStore.data.map {
        it[KEY_LOOP_MODE]?.takeIf(LOOP_MODES::contains) ?: DEFAULT_LOOP_MODE
    }.distinctUntilChanged()

    /**
     * `theme_id` 读口（§5.3）——`pixel`（内置）| `pack:<packId>`（白名单钉形，
     * 脏值/残值回落 pixel，同 themeMode 自愈口径 + distinctUntilChanged）。
     * 包删后残留 `pack:*` 由解析层 `load()==null → pixel` 二次自愈（双保险）。
     */
    val themeId: Flow<String> = dataStore.data.map {
        it[KEY_THEME_ID]?.takeIf { v ->
            v == THEME_ID_PIXEL || THEME_ID_PATTERN.matches(v)
        } ?: DEFAULT_THEME_ID
    }.distinctUntilChanged()

    /**
     * 写 server_url：先写平台 KV（拦截器即刻可见），再落 DataStore。
     * 归一化与原口径同位：trim；非 http(s) URL 视为清除
     *（isHttpUrl Android actual 即 `toHttpUrlOrNull() != null` 原判据）。
     */
    suspend fun setServerUrl(raw: String) {
        val normalized = raw.trim().takeIf { it.isNotBlank() && isHttpUrl(it) }
        kv.setString(SP_KEY_SERVER_URL, normalized)
        dataStore.edit { p ->
            if (normalized == null) p[KEY_SERVER_URL] = "" else p[KEY_SERVER_URL] = normalized
        }
    }

    /** 写 download_token：双写平台 KV + DataStore；blank/null = 清除 */
    suspend fun setDownloadToken(token: String?) {
        val normalized = token?.trim()?.takeIf { it.isNotBlank() }
        kv.setString(SP_KEY_DOWNLOAD_TOKEN, normalized)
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
        dataStore.edit { it[KEY_LYRIC_FONT_SCALE] = scale.coerceIn(LYRIC_FONT_SCALE_RANGE) }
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
}
