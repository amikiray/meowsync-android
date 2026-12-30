package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.withLock
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.http.Cookie
import io.ktor.http.Url
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/** Stores whose read failures must keep the startup gate closed until a successful retry. */
internal interface StartupHydratingCookieStore : CookieStore

/**
 * 平台无关的会话 cookie 描述——只覆盖持久化/回带所需字段。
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

/** Shared ms_session store. Origin and cookie Path survive process restarts. */
class SessionCookies(
    private val store: CookieStore,
    private val nowMs: () -> Long,
    initiallyReady: Boolean,
) {
    constructor(store: CookieStore, nowMs: () -> Long) : this(store, nowMs, initiallyReady = true)

    private val lock = PlatformLock()
    private var sessionGeneration = 0L
    private val _readyCredentialGeneration = MutableStateFlow(sessionGeneration.takeIf { initiallyReady })
    // A new generation also wakes observers when a rapid close/reopen is conflated.
    internal val readyCredentialGeneration = _readyCredentialGeneration.asStateFlow()
    private val cache = mutableMapOf<String, SessionCookie>()
    private val hydrateOnOpen = !initiallyReady && store is StartupHydratingCookieStore
    private var startupClearPending = false

    internal fun generation(): Long? = lock.withLock { _readyCredentialGeneration.value }

    internal fun beginServerSwitch(): Unit = lock.withLock {
        sessionGeneration += 1
        _readyCredentialGeneration.value = null
    }

    internal fun finishServerSwitch(): Unit = lock.withLock {
        if (hydrateOnOpen) {
            if (startupClearPending) {
                // A failed clear must not reload the revoked session on retry.
                store.save(null)
                cache.clear()
                startupClearPending = false
            } else {
                hydrate(strict = true)
            }
        }
        sessionGeneration += 1
        _readyCredentialGeneration.value = sessionGeneration
    }

    /** 注入的时钟（平台层提供——Android System.currentTimeMillis / iOS NSDate） */
    internal fun now(): Long = nowMs()

    init {
        if (!hydrateOnOpen) hydrate(strict = store is StartupHydratingCookieStore)
    }

    private fun hydrate(strict: Boolean) {
        // Legacy rows have neither origin nor Path; guessing either would rebind credentials.
        fun loadRows() = store.load()?.let { serialized ->
            try {
                JsonUtil.json.decodeFromString<List<PersistedCookie>>(serialized)
            } catch (_: IllegalArgumentException) {
                if (!hydrateOnOpen) throw IllegalStateException("Invalid stored session cookies")
                // The verified store read succeeded; revoke only the malformed Cookie field.
                store.save(null)
                emptyList()
            }
        }.orEmpty()
        val rows = if (strict) loadRows() else runCatching { loadRows() }.getOrDefault(emptyList())
        cache.clear()
        cache.putAll(rows.mapNotNull { row ->
            val origin = row.origin ?: return@mapNotNull null
            if (row.path?.startsWith('/') != true || row.expiresAt <= nowMs()) return@mapNotNull null
            origin to SessionCookie(row.name, row.value, row.expiresAt, row.secure, row.httpOnly, row.path)
        }.toMap())
        if (rows.any { it.origin == null || it.path == null }) {
            if (strict) persist() else runCatching { persist() }
        }
    }

    internal fun saveResponseCookies(
        origin: HttpOrigin,
        cookies: List<SessionCookie>,
        generation: Long? = generation(),
    ): Unit = lock.withLock {
        if (generation == null || generation != _readyCredentialGeneration.value) return@withLock
        val cookie = cookies.lastOrNull { it.name == SESSION_COOKIE_NAME } ?: return@withLock
        val next = cookie.takeIf { it.expiresAtMs > nowMs() && it.value.isNotEmpty() }
        if (next == null && origin.key !in cache) return@withLock
        val snapshot = cache.toMutableMap().apply {
            if (next == null) remove(origin.key) else put(origin.key, next)
        }
        persist(snapshot)
        startupClearPending = false
        if (next == null) {
            cache.remove(origin.key)
        } else {
            cache[origin.key] = next
        }
    }

    internal fun cookiesForRequest(origin: HttpOrigin, requestPath: String): List<SessionCookie> = lock.withLock {
        if (_readyCredentialGeneration.value == null) return@withLock emptyList()
        val cookie = cache[origin.key] ?: return@withLock emptyList()
        if (cookie.secure && origin.scheme != "https" || !cookiePathMatches(requestPath, cookie.path)) {
            return@withLock emptyList()
        }
        if (cookie.expiresAtMs <= nowMs()) {
            cache.remove(origin.key)
            runCatching { persist() }
            return@withLock emptyList()
        }
        listOf(cookie)
    }

    fun clear() = lock.withLock {
        sessionGeneration += 1
        cache.clear()
        if (_readyCredentialGeneration.value != null) _readyCredentialGeneration.value = sessionGeneration
        startupClearPending = hydrateOnOpen
        store.save(null)
        startupClearPending = false
    }

    private fun persist(snapshot: Map<String, SessionCookie> = cache) {
        val rows = snapshot.map { (origin, c) ->
            PersistedCookie(c.name, c.value, c.expiresAtMs, c.secure, c.httpOnly, origin, c.path)
        }
        store.save(rows.takeIf { it.isNotEmpty() }?.let { JsonUtil.json.encodeToString(it) })
    }

    @Serializable
    private data class PersistedCookie(
        val name: String, val value: String, val expiresAt: Long,
        val secure: Boolean = false, val httpOnly: Boolean = false,
        val origin: String? = null, val path: String? = null,
    )

    private companion object { const val SESSION_COOKIE_NAME = "ms_session" }
}

/**
 * Ktor 传输的 Cookie 存储后端——桥接到 [SessionCookies]，使 Ktor 传输路径与
 * okhttp CookieJar 共享同一会话态（ms_session 持久化语义逐位一致）。
 * ktor Cookie.expires/maxAge → SessionCookie.expiresAtMs：
 * 无过期属性即会话 cookie（MAX_VALUE，与 okhttp 口径一致）。
 */
class SessionCookiesStorage(
    private val sessionCookies: SessionCookies,
) : CookiesStorage {

    override suspend fun get(requestUrl: Url): List<Cookie> {
        val origin = requestUrl.httpOrigin() ?: return emptyList()
        return sessionCookies.cookiesForRequest(origin, requestUrl.encodedPath.ifEmpty { "/" }).map { c ->
            Cookie(name = c.name, value = c.value, path = c.path, secure = c.secure, httpOnly = c.httpOnly)
        }
    }

    internal fun generation(): Long? = sessionCookies.generation()

    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) = addCookie(requestUrl, cookie, generation())

    internal fun addCookie(requestUrl: Url, cookie: Cookie, generation: Long?) {
        val origin = requestUrl.httpOrigin() ?: return
        // RFC6265 §5.2.2/okhttp 口径：Max-Age 优先于 Expires；两者均无 → 会话 cookie
        val expiresAtMs = cookie.maxAge?.let { sessionCookies.now() + it * 1000L }
            ?: cookie.expires?.timestamp
            ?: Long.MAX_VALUE
        sessionCookies.saveResponseCookies(
            origin,
            listOf(
                SessionCookie(
                    name = cookie.name,
                    value = cookie.value,
                    expiresAtMs = expiresAtMs,
                    secure = cookie.secure,
                    httpOnly = cookie.httpOnly,
                    path = cookie.path?.takeIf { it.startsWith('/') }
                        ?: requestUrl.encodedPath.substringBeforeLast('/', "").ifEmpty { "/" },
                ),
            ),
            generation,
        )
    }

    override fun close() {}
}
