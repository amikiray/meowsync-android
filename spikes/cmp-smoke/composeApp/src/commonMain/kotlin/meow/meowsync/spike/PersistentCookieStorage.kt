package meow.meowsync.spike

import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.Url

/**
 * ms_session 单值持久化 CookiesStorage。
 *
 * login 响应的 Set-Cookie 经 HttpCookies 插件进 addCookie() → 值落
 * NSUserDefaults；进程终止→重启后 loadSession() 仍在 → get() 按请求 URL
 * 现场拼 Cookie 供回（domain 取 requestUrl.host 恒匹配，path="/" 全覆盖），
 * 门控端点免重登。RAW 编码 = 不透明 token 原样回传。
 */
class PersistentCookieStorage : CookiesStorage {
    private var cached: String? = SpikePlatform.loadSession()

    override suspend fun get(requestUrl: Url): List<Cookie> {
        val value = cached ?: SpikePlatform.loadSession().also { cached = it }
        if (value.isNullOrEmpty()) return emptyList()
        return listOf(
            Cookie(
                name = "ms_session",
                value = value,
                encoding = CookieEncoding.RAW,
                domain = requestUrl.host,
                path = "/"
            )
        )
    }

    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) {
        if (cookie.name != "ms_session") return
        // deleteCookie 落地形态为「空值 + Max-Age=0」——空值即清除信号
        val value = if (cookie.value.isBlank()) null else cookie.value
        cached = value
        SpikePlatform.saveSession(value)
    }

    /**
     * 内存缓存 + 持久化一并清除（持久化侧与 addCookie 空值分支同一调用语义）。
     * 直调 SpikePlatform.saveSession(null) 会漏 cached——同进程 get() 仍命中旧值。
     */
    fun clear() {
        cached = null
        SpikePlatform.saveSession(null)
    }

    override fun close() {}
}
