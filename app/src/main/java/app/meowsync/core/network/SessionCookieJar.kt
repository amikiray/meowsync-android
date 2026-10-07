package app.meowsync.core.network

import android.content.SharedPreferences
import app.meowsync.core.util.JsonUtil
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * CookieJar 的同步持久化后端抽象（loadForRequest 是同步接口，不能用 DataStore）。
 * 生产实现为 SharedPreferences 包装；单测用内存 fake。
 */
interface CookieStore {
    fun load(): String?
    fun save(serialized: String?)
}

class SharedPrefsCookieStore(private val prefs: SharedPreferences) : CookieStore {
    override fun load(): String? = prefs.getString(KEY, null)
    override fun save(serialized: String?) {
        prefs.edit().apply {
            if (serialized == null) remove(KEY) else putString(KEY, serialized)
        }.apply()
    }

    private companion object { const val KEY = "session_cookies" }
}

/**
 * §6.2 持久化 CookieJar——只持久化 `ms_session`（其余 Set-Cookie 无业务价值），
 * 按 host 隔离；存储与回带对 scheme 不敏感（按 host+path 匹配）。
 */
class SessionCookieJar(private val store: CookieStore) : CookieJar {
    private val cache = ConcurrentHashMap<String, Cookie>()   // host -> cookie

    init {
        // 启动时回填 cache，过期项剔除（§6.2 CookieJar 预热加载）
        runCatching {
            store.load()
                ?.let { JsonUtil.json.decodeFromString<List<PersistedCookie>>(it) }
                ?.forEach { p ->
                    p.toCookie()
                        ?.takeIf { it.expiresAt > System.currentTimeMillis() }
                        ?.let { cache[p.host] = it }
                }
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        var changed = false
        for (cookie in cookies) {
            if (cookie.name != SESSION_COOKIE_NAME) continue
            if (cookie.expiresAt <= System.currentTimeMillis() || cookie.value.isEmpty()) {
                changed = cache.remove(url.host) != null || changed
            } else {
                cache[url.host] = cookie
                changed = true
            }
        }
        if (changed) persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        // matches() 内含 secure（http 不回带 Secure cookie）与 path 匹配判定
        val cookie = cache[url.host]?.takeIf { it.matches(url) } ?: return emptyList()
        if (cookie.expiresAt <= System.currentTimeMillis()) {
            cache.remove(url.host)
            persist()
            return emptyList()
        }
        return listOf(cookie)
    }

    fun clear() {
        cache.clear()
        store.save(null)
    }

    private fun persist() {
        val rows = cache.map { (host, c) -> PersistedCookie(host, c.name, c.value, c.expiresAt, c.secure, c.httpOnly) }
        store.save(JsonUtil.json.encodeToString(rows))
    }

    @Serializable
    private data class PersistedCookie(
        val host: String, val name: String, val value: String,
        val expiresAt: Long, val secure: Boolean = false, val httpOnly: Boolean = false,
    ) {
        fun toCookie(): Cookie? = runCatching {
            Cookie.Builder()
                .name(name).value(value)
                .hostOnlyDomain(host).path("/")
                .expiresAt(expiresAt)
                .apply { if (secure) secure(); if (httpOnly) httpOnly() }
                .build()
        }.getOrNull()
    }

    private companion object { const val SESSION_COOKIE_NAME = "ms_session" }
}
