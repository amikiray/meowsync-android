package io.github.aimkiray.meowsync.core.network

import android.content.SharedPreferences
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * T6c：commonMain `expect class SessionCookieJar` 的 Android 落地——
 * `actual typealias` 使旧 `SessionCookieJar` 引用面（DI/拦截器链/测试构造
 * 调用与 `CookieJar` 接口面）逐字不失效；本类承载搬迁前的全部实现。
 */
actual typealias SessionCookieJar = OkHttpSessionCookieJar

/** SharedPreferences 持久化实现（同步读契约；与 ServerUrlStore 同 prefs 文件共存）。 */
class SharedPrefsCookieStore(prefs: SharedPreferences) : CookieStore {
    private val kv = KeyValueStore(prefs)
    override fun load(): String? = kv.getString(KEY)
    override fun save(serialized: String?) = kv.setString(KEY, serialized)

    private companion object { const val KEY = "session_cookies" }
}

/**
 * §6.2 持久化 CookieJar——只持久化 `ms_session`（其余 Set-Cookie 无业务价值），
 * 按 origin 隔离并匹配 Secure/Path；内胆由 commonMain [SessionCookies] 提供，
 * 本类保留 okhttp CookieJar 门面供 playback/download/ping 的 okhttp 链使用；
 * Ktor 传输路径经 [SessionCookiesStorage] 接入同一内胆——DI 下两者共享
 * 同一 [SessionCookies] 单例，会话态天然一致。
 */
class OkHttpSessionCookieJar(private val sessionCookies: SessionCookies) : CookieJar {
    constructor(store: CookieStore) : this(
        SessionCookies(store, System::currentTimeMillis),
    )

    internal fun generation(): Long? = sessionCookies.generation()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = saveFromResponse(url, cookies, generation())

    internal fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>, generation: Long?) {
        val origin = url.httpOrigin() ?: return
        sessionCookies.saveResponseCookies(origin, cookies.map { it.toSessionCookie() }, generation)
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val origin = url.httpOrigin() ?: return emptyList()
        return sessionCookies.cookiesForRequest(origin, url.encodedPath).map { it.toOkHttpCookie(url.host) }
    }

    fun clear() = sessionCookies.clear()
    internal fun beginServerSwitch() = sessionCookies.beginServerSwitch()
    internal fun finishServerSwitch() = sessionCookies.finishServerSwitch()
    internal fun isReady(): Boolean = sessionCookies.generation() != null

    private fun Cookie.toSessionCookie(): SessionCookie =
        SessionCookie(
            name = name,
            value = value,
            expiresAtMs = expiresAt,
            secure = secure,
            httpOnly = httpOnly,
            path = path,
        )

    private fun SessionCookie.toOkHttpCookie(host: String): Cookie =
        Cookie.Builder()
            .name(name).value(value)
            .hostOnlyDomain(host).path(path)
            .expiresAt(expiresAtMs)
            .apply { if (secure) secure(); if (httpOnly) httpOnly() }
            .build()
}
