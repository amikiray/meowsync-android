package meow.meowsync.spike

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.serialization.Serializable

@Serializable
data class LoginBody(val username: String, val password: String)

/**
 * Ktor client + PersistentCookieStorage 装配（engine=Darwin 由 expect 工厂给）。
 * 每个动作返回一行结果文本（状态码+响应摘要），供 UI 日志与 s1-run.log 落盘。
 */
class ApiClient {
    private val cookieStorage = PersistentCookieStorage()
    private val client = createSpikeHttpClient(cookieStorage)

    suspend fun ping(base: String): String = runCatching {
        val r = client.get("$base/ping")
        "GET /ping -> ${r.status.value} body=${r.bodyAsText().take(160)}"
    }.getOrElse { "GET /ping 异常: ${it::class.simpleName} ${it.message}" }

    suspend fun login(base: String, username: String, password: String): String = runCatching {
        val r = client.post("$base/auth/login") {
            contentType(ContentType.Application.Json)
            // 无 Origin 头——服务端 csrfOriginOk 对非浏览器客户端放行
            setBody(LoginBody(username, password))
        }
        val setCookie = r.headers.getAll(HttpHeaders.SetCookie)?.joinToString(" | ") ?: "<none>"
        val persisted = SpikePlatform.loadSession() != null
        "POST /auth/login -> ${r.status.value} body=${r.bodyAsText().take(160)} | Set-Cookie: ${setCookie.take(140)} | NSUserDefaults持久化=$persisted"
    }.getOrElse { "POST /auth/login 异常: ${it::class.simpleName} ${it.message}" }

    suspend fun songUrl(base: String, id: String): String = runCatching {
        val r = client.get("$base/song_url?id=$id&level=exhigh")
        "GET /song_url -> ${r.status.value} body=${r.bodyAsText().take(200)}"
    }.getOrElse { "GET /song_url 异常: ${it::class.simpleName} ${it.message}" }

    suspend fun authMe(base: String): String = runCatching {
        val r = client.get("$base/auth/me")
        "GET /auth/me -> ${r.status.value} body=${r.bodyAsText().take(160)}"
    }.getOrElse { "GET /auth/me 异常: ${it::class.simpleName} ${it.message}" }

    /** Clear Session 唯一入口：内存缓存 + NSUserDefaults 持久化同清，同进程后续门控请求回到 401。 */
    fun clearSession() {
        cookieStorage.clear()
    }
}
