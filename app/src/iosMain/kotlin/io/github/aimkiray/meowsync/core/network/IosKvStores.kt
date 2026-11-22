package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.IOS_COOKIE_KEY
import io.github.aimkiray.meowsync.core.data.IOS_SERVER_URL_KEY
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.normalizeHttpUrlOrNull

/** The iOS KV routes this cookie only to Keychain; startup must not swallow a load error. */
class KeyValueCookieStore(private val kv: KeyValueStore) : StartupHydratingCookieStore {
    override fun load(): String? = kv.getString(IOS_COOKIE_KEY)
    override fun save(serialized: String?) = kv.setString(IOS_COOKIE_KEY, serialized)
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
        kv.getString(IOS_SERVER_URL_KEY)?.let(::normalizeHttpUrlOrNull)
}
