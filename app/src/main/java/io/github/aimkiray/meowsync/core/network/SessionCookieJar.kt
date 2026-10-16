package io.github.aimkiray.meowsync.core.network

import android.content.SharedPreferences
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
 * 实现已上提 commonMain [SessionCookies]（语义逐位一致，持久化格式不变），
 * 本类保留 okhttp CookieJar 门面供 playback/download/ping 的 okhttp 链使用；
 * Ktor 传输路径经 [SessionCookiesStorage] 接入同一内胆——DI 下两者共享
 * 同一 [SessionCookies] 单例，会话态天然一致。
 */
class OkHttpSessionCookieJar(private val sessionCookies: SessionCookies) : CookieJar {
    constructor(store: CookieStore) : this(
        SessionCookies(store, System::currentTimeMillis),
    )

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        sessionCookies.saveResponseCookies(url.host, cookies.map { it.toSessionCookie() })
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        sessionCookies.cookiesForRequest(
            host = url.host,
            requestPath = url.encodedPath,
            secureScheme = url.isHttps,
        ).map { it.toOkHttpCookie(url.host) }

    fun clear() = sessionCookies.clear()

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
