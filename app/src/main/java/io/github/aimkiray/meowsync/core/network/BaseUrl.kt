package io.github.aimkiray.meowsync.core.network

import android.content.SharedPreferences
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * §6.7 当前服务端 base URL 的同步读口。
 * 写路径：U7 onboarding/设置页负责调用 set()（U2 SettingsRepository 落 DataStore 时应同步调用，
 * 或直接以本 store 为 server_url 的持久化载体——见 SPEC §7.2 收口说明）。
 */
interface ServerUrlStore : ServerUrlProvider {
    fun currentHttpUrl(): HttpUrl?

    /** commonMain `ServerUrlProvider` 桥：HttpUrl 序列化串透传（toString 归一形态不变） */
    override fun currentHttpUrlString(): String? = currentHttpUrl()?.toString()
}

/** SharedPreferences 持久化实现（同步读满足拦截器需求；同一 prefs 文件与 CookieStore 共存）。 */
class SharedPrefsServerUrlStore(prefs: SharedPreferences) : ServerUrlStore {
    private val kv = KeyValueStore(prefs)
    override fun currentHttpUrl(): HttpUrl? =
        kv.getString(KEY)?.takeIf { it.isNotBlank() }
            ?.let { runCatching { it.trim().toHttpUrlOrNull() }.getOrNull() }

    /** 归一化：去空白；HttpUrl 解析失败/非 http(s) 视为清除 */
    fun set(raw: String?) {
        val normalized = raw?.trim()?.takeIf { it.isNotBlank() && it.toHttpUrlOrNull() != null }
        kv.setString(KEY, normalized)
    }

    private companion object { const val KEY = "server_url" }
}

/** §4.9 DOWNLOAD_TOKEN 写保护头的同步读口（写值经 settings 页落 SharedPreferences）。 */
class DownloadTokenStore(prefs: SharedPreferences) {
    private val kv = KeyValueStore(prefs)
    fun token(): String? = kv.getString(KEY)?.takeIf { it.isNotBlank() }
    fun set(token: String?) {
        kv.setString(KEY, token?.trim()?.takeIf { it.isNotBlank() })
    }

    private companion object { const val KEY = "download_token" }
}

/**
 * §6.7 Retrofit 固定 baseUrl `http://meowsync.invalid/`（占位），
 * 本拦截器注册在链首，把占位 host 请求重写成当前 serverUrl（保留 base 路径前缀）。
 * 直链（CDN 封面、第三方媒体等绝对 URL）原样放行。
 */
class BaseUrlInterceptor(
    private val serverUrlStore: ServerUrlStore,
    private val generation: () -> Long? = { 0L },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val snapshotGeneration = generation()
        val base = serverUrlStore.currentHttpUrl()
        val original = request.url
        val url = if (original.host == PLACEHOLDER_HOST) {
            if (base == null) throw IOException("MeowSync server url not configured")
            base.newBuilder()
                .encodedPath(base.encodedPath.removeSuffix("/") + original.encodedPath)
                .encodedQuery(original.encodedQuery)
                .fragment(original.fragment)
                .build()
        } else original
        val scope = CredentialScope(base?.httpOrigin(), base?.toString(), snapshotGeneration, pinnedLocalhost = true)
        scope.checkNext(url.httpOrigin())
        return chain.proceed(request.newBuilder().url(url).tag(CredentialScope::class.java, scope).build())
    }

    companion object { const val PLACEHOLDER_HOST = "meowsync.invalid" }
}

/**
 * §4.5/§8.6 url 形态归一：`http(s)://` 原样；`/` 开头拼到 base URL（含前缀，
 * 如 `/audio-proxy/t/<token>` → `<base>/audio-proxy/t/<token>`）；其他形态判非法。
 */
fun ServerUrlStore.absoluteUrl(url: String): String? {
    if (url.startsWith("http://") || url.startsWith("https://")) return url
    if (!url.startsWith("/")) return null
    val base = currentHttpUrl() ?: return null
    return base.toString().removeSuffix("/") + url
}
