package io.github.aimkiray.meowsync.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import okio.Path

/**
 * 持久层平台接缝（T3 KMP 化集中点，形制对齐 `core/download/DownloadPlatform.kt`）。
 */

/**
 * 同步读写 KV 载体（spec：SharedPreferences / NSUserDefaults）——
 * OkHttp 拦截器链路只能同步读 SharedPreferences（`SharedPrefsServerUrlStore`/
 * `DownloadTokenStore` 的同文件同键载体），故 server_url/download_token 双写
 * 走本类而非 DataStore Flow。
 *
 * androidMain actual 包 `SharedPreferences`；iosMain actual 包 `NSUserDefaults`。
 * expect class 不声明构造器——各平台 actual 自带构造签名（依赖即平台对象）。
 */
expect class KeyValueStore {
    /** 同步读：无存值 → null（不剔空白——空白语义归调用方） */
    fun getString(key: String): String?

    /** 同步写：`value == null` 即删除该键（对齐 `SharedPreferences.Editor.remove`） */
    fun setString(key: String, value: String?)
}

/**
 * §7.2 `settings.preferences_pb` 文件路径（okio `Path`）。
 * - androidMain：`applicationContext.filesDir/datastore/settings.preferences_pb`
 *   ——与原 `preferencesDataStore(name = "settings")` 委托产物逐字同位（存量设置不丢）；
 * - iosMain：`NSApplicationSupportDirectory/settings.preferences_pb`（Phase-4
 *   D2 起自 Documents 迁入——Documents 开 UIFileSharing 后整棵可见）。
 *
 * `context`：Android 必传 `Context`；iOS 忽略（传 null）。
 */
internal expect fun settingsDataStorePath(context: Any?): Path

/**
 * §7.2 `settings` preferences DataStore 工厂——`PreferenceDataStoreFactory`
 * 默认装配（corruptionHandler=null / migrations=[] / scope=IO+SupervisorJob）
 * 与原 `preferencesDataStore` 委托默认值逐字一致。
 */
internal fun createSettingsDataStore(context: Any?): DataStore<Preferences> =
    PreferenceDataStoreFactory.createWithPath(
        produceFile = { settingsDataStorePath(context) },
    )

/**
 * http(s) URL 校验（`SettingsRepository.setServerUrl` 归一化用）。
 * - androidMain：`okhttp3.HttpUrl.toHttpUrlOrNull() != null`——行为逐字保真；
 * - iosMain：ktor `Url` 解析 + scheme/host 判据（okhttp 边角口径留作 iOS 实现期校验）。
 */
internal expect fun isHttpUrl(raw: String): Boolean

/**
 * http(s) URL 归一化（`OnboardingViewModel.normalizeServerUrl` 用）——
 * 解析 + 判 http/https + 判 host 非空，返回**平台序列化形态**（含尾斜杠/
 * 端口省略等解析器归一口径）；非法/非 http(s)/缺 host → null。
 * - androidMain：`okhttp3.HttpUrl.toHttpUrlOrNull()?.toString()`——与原
 *   `OnboardingViewModel` 逐字同一调用链，接受/拒绝集合与序列化输出不变；
 * - iosMain：ktor `Url` 解析 + 同判据（空 path 补 `/` 对齐 okhttp 序列化形）。
 */
internal expect fun normalizeHttpUrlOrNull(raw: String): String?
