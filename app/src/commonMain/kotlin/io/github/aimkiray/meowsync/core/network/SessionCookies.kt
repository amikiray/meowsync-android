package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.http.Cookie
import io.ktor.http.Url
import io.ktor.http.isSecure
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * CookieJar 的同步持久化后端抽象（loadForRequest 是同步接口，不能用 DataStore）。
 * 生产实现为平台存储包装（Android SharedPreferences）；单测用内存 fake。
 */
interface CookieStore {
    fun load(): String?
    fun save(serialized: String?)
}

/**
 * 平台无关的会话 cookie 描述——只覆盖持久化/回带所需字段。
 * `host` 不入字段：按 host 分桶（map key），与 SessionCookieJar 同口径。
 * `expiresAtMs`：会话 cookie（无 Expires/Max-Age）为 Long.MAX_VALUE。
 */
class SessionCookie(
    val name: String,
    val value: String,
    val expiresAtMs: Long,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val path: String = "/",
)

/**
 * §6.2 持久化会话 cookie 核心——只持久化 `ms_session`（其余 Set-Cookie 无业务价值），
 * 按 host 隔离；存储与回带对 scheme 不敏感（按 host+path 匹配）。
 * 承载旧 SessionCookieJar 的全部语义（持久化格式逐位一致——PersistedCookie 字段名
 * 未变，存量 SharedPreferences 数据可直接回读），作为 okhttp CookieJar
 * （SessionCookieJar）与 Ktor CookiesStorage（SessionCookiesStorage）的公共内胆，
 * 保证两条传输路径共享同一内存态与持久层。
 * 并发：cache 为 COW 不可变 Map + CAS 更新（Ktor 协程与 okhttp 拦截器线程均可并发触达）。
 */
@OptIn(ExperimentalAtomicApi::class)
class SessionCookies(
    private val store: CookieStore,
    private val nowMs: () -> Long,
) {
    private val cache = AtomicReference<Map<String, SessionCookie>>(emptyMap())   // host -> cookie

    /** 注入的时钟（平台层提供——Android System.currentTimeMillis / iOS NSDate） */
    internal fun now(): Long = nowMs()

    init {
        // 启动时回填 cache，过期项剔除（§6.2 预热加载）
        runCatching {
            store.load()
                ?.let { JsonUtil.json.decodeFromString<List<PersistedCookie>>(it) }
                ?.forEach { p ->
                    p.toSessionCookie()
                        ?.takeIf { it.expiresAtMs > nowMs() }
                        ?.let { cache.store(cache.load() + (p.host to it)) }
                }
        }
    }

    /** Set-Cookie 入账：只收 ms_session；过期/空值视为清除该 host 会话 */
    fun saveResponseCookies(host: String, cookies: List<SessionCookie>) {
        val changed = updateMap { map ->
            var ch = false
            for (cookie in cookies) {
                if (cookie.name != SESSION_COOKIE_NAME) continue
                if (cookie.expiresAtMs <= nowMs() || cookie.value.isEmpty()) {
                    ch = map.remove(host) != null || ch
                } else {
                    map[host] = cookie
                    ch = true
                }
            }
            ch
        }
        if (changed) persist()
    }

    /**
     * 请求回带：secure 只回 https；path 匹配与 okhttp Cookie.pathMatch 同口径；
     * 命中但已过期 → 剔除并持久化（与旧 jar 的「匹配后才发现过期」顺序一致）。
     */
    fun cookiesForRequest(host: String, requestPath: String, secureScheme: Boolean): List<SessionCookie> {
        val cookie = cache.load()[host] ?: return emptyList()
        if (cookie.secure && !secureScheme) return emptyList()
        if (!pathMatch(requestPath, cookie.path)) return emptyList()
        if (cookie.expiresAtMs <= nowMs()) {
            if (updateMap { it.remove(host) != null }) persist()
            return emptyList()
        }
        return listOf(cookie)
    }

    fun clear() {
        cache.store(emptyMap())
        store.save(null)
    }

    private fun persist() {
        val rows = cache.load().map { (host, c) ->
            PersistedCookie(host, c.name, c.value, c.expiresAtMs, c.secure, c.httpOnly)
        }
        store.save(JsonUtil.json.encodeToString(rows))
    }

    /** CAS 更新整表（map 体积极小——每 host 至多一条 ms_session）；返回 f 报告的 changed */
    private inline fun updateMap(crossinline f: (MutableMap<String, SessionCookie>) -> Boolean): Boolean {
        while (true) {
            val cur = cache.load()
            val next = cur.toMutableMap()
            val changed = f(next)
            if (!changed || cache.compareAndSet(cur, next)) return changed
        }
    }

    /**
     * RFC6265 path-match（与 okhttp Cookie.pathMatch 同口径）：
     * 相等；或 request 以 cookie path 为前缀且 cookie path 以 / 结尾；或前缀后恰为 /。
     */
    private fun pathMatch(requestPath: String, cookiePath: String): Boolean =
        requestPath == cookiePath ||
            (requestPath.startsWith(cookiePath) &&
                (cookiePath.endsWith("/") || requestPath[cookiePath.length] == '/'))

    @Serializable
    private data class PersistedCookie(
        val host: String, val name: String, val value: String,
        val expiresAt: Long, val secure: Boolean = false, val httpOnly: Boolean = false,
    ) {
        /** 持久层不含 path（旧实现持久化时亦归一为 "/"）——回填 cookie path 恒为 "/" */
        fun toSessionCookie(): SessionCookie? = runCatching {
            SessionCookie(
                name = name,
                value = value,
                expiresAtMs = expiresAt,
                secure = secure,
                httpOnly = httpOnly,
                path = "/",
            )
        }.getOrNull()
    }

    private companion object { const val SESSION_COOKIE_NAME = "ms_session" }
}

/**
 * Ktor `HttpCookies` 存储后端——桥接到 [SessionCookies]，使 Ktor 传输路径与
 * okhttp CookieJar 共享同一会话态（ms_session 持久化语义逐位一致）。
 * ktor Cookie.expires/maxAge → SessionCookie.expiresAtMs：
 * 无过期属性即会话 cookie（MAX_VALUE，与 okhttp 口径一致）。
 */
class SessionCookiesStorage(
    private val sessionCookies: SessionCookies,
) : CookiesStorage {

    override suspend fun get(requestUrl: Url): List<Cookie> =
        sessionCookies.cookiesForRequest(
            host = requestUrl.host,
            requestPath = requestUrl.encodedPath,
            secureScheme = requestUrl.protocol.isSecure(),
        ).map { c ->
            Cookie(
                name = c.name,
                value = c.value,
                path = c.path,
                secure = c.secure,
                httpOnly = c.httpOnly,
            )
        }

    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) {
        // RFC6265 §5.2.2/okhttp 口径：Max-Age 优先于 Expires；两者均无 → 会话 cookie
        val expiresAtMs = cookie.maxAge?.let { sessionCookies.now() + it * 1000L }
            ?: cookie.expires?.timestamp
            ?: Long.MAX_VALUE
        sessionCookies.saveResponseCookies(
            requestUrl.host,
            listOf(
                SessionCookie(
                    name = cookie.name,
                    value = cookie.value,
                    expiresAtMs = expiresAtMs,
                    secure = cookie.secure,
                    httpOnly = cookie.httpOnly,
                    // okhttp/RFC6265：Path 非 "/" 开头视为缺省——归一 "/"，
                    // 防存值后 pathMatch 对任何请求路径恒假
                    path = cookie.path?.takeIf { it.startsWith("/") } ?: "/",
                ),
            ),
        )
    }

    override fun close() {}
}
