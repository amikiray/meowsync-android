package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.normalizeHttpUrlOrNull

/**
 * `CookieStore` 的 iOS 生产实现——`NSUserDefaults`（[KeyValueStore]）后端，
 * 与 android `SharedPrefsCookieStore` **同键同格式**（`session_cookies` +
 * `PersistedCookie` json 列表）——持久化语义逐位一致。
 */
class KeyValueCookieStore(private val kv: KeyValueStore) : CookieStore {
    override fun load(): String? = kv.getString(KEY)
    override fun save(serialized: String?) = kv.setString(KEY, serialized)

    private companion object { const val KEY = "session_cookies" }
}

/**
 * `ServerUrlProvider` 的 iOS 生产实现——`KeyValueStore` 同步读 `server_url`
 * （写路径：`SettingsRepository.setServerUrl` 双写平台 KV + DataStore，
 * 与 Android `SharedPrefsServerUrlStore` 同一协调点）。
 *
 * 读出口径对齐 android `currentHttpUrlString() = HttpUrl.toString()` 归一
 * 序列化形（`http://host` → `http://host/`）：`normalizeHttpUrlOrNull`
 * 为同判据集（解析 + http/https + host 非空），非法/未配置 → null。
 */
class KeyValueServerUrlProvider(private val kv: KeyValueStore) : ServerUrlProvider {
    override fun currentHttpUrlString(): String? =
        kv.getString(KEY)?.let(::normalizeHttpUrlOrNull)

    private companion object { const val KEY = "server_url" }
}
