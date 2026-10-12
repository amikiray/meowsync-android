package app.meowsync.di

import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import app.meowsync.BuildConfig
import app.meowsync.core.model.ApiErrorBody
import app.meowsync.core.network.AntiCacheInterceptor
import app.meowsync.core.network.BaseUrlInterceptor
import app.meowsync.core.network.CookieStore
import app.meowsync.core.network.DownloadTokenInterceptor
import app.meowsync.core.network.DownloadTokenStore
import app.meowsync.core.network.KtorMeowSyncApi
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MeowSyncClientConfig
import app.meowsync.core.network.ServerContactInterceptor
import app.meowsync.core.network.ServerReachability
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.network.SessionCookieJar
import app.meowsync.core.network.SessionCookies
import app.meowsync.core.network.SessionCookiesStorage
import app.meowsync.core.network.SessionExpiryInterceptor
import app.meowsync.core.network.SessionManager
import app.meowsync.core.network.SharedPrefsCookieStore
import app.meowsync.core.network.SharedPrefsServerUrlStore
import app.meowsync.core.network.TimeoutOverrideInterceptor
import app.meowsync.core.network.UserAgentInterceptor
import app.meowsync.core.network.meowSyncHttpClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun cookieStore(prefs: SharedPreferences): CookieStore = SharedPrefsCookieStore(prefs)

    @Provides
    @Singleton
    fun serverUrlStore(prefs: SharedPreferences): ServerUrlStore = SharedPrefsServerUrlStore(prefs)

    @Provides
    @Singleton
    fun downloadTokenStore(prefs: SharedPreferences): DownloadTokenStore = DownloadTokenStore(prefs)

    /** §6.2 会话 cookie 内胆（commonMain）——SessionCookieJar 与 Ktor HttpCookies 共享 */
    @Provides
    @Singleton
    fun sessionCookies(store: CookieStore): SessionCookies =
        SessionCookies(store, System::currentTimeMillis)

    @Provides
    @Singleton
    fun sessionCookieJar(cookies: SessionCookies): SessionCookieJar = SessionCookieJar(cookies)

    /** §6.1 单例 OkHttpClient——Coil / ExoPlayer OkHttpDataSource / OkHttpDownloader / PingRepository 复用 */
    @Provides
    @Singleton
    fun okHttpClient(
        cookieJar: SessionCookieJar,
        sessionManager: SessionManager,
        serverUrlStore: ServerUrlStore,
        tokenStore: DownloadTokenStore,
        reachability: ServerReachability,
    ): OkHttpClient = buildOkHttpClient(
        cookieJar = cookieJar,
        serverUrlStore = serverUrlStore,
        tokenProvider = tokenStore::token,
        onSessionExpired = sessionManager::notifySessionExpired,
        reachability = reachability,
        onHttpError = { status, error ->
            Log.w(TAG, "HTTP $status: ${error?.code} ${error?.message?.take(LOG_BODY_MAX)}")
        },
        userAgent = "MeowSync-Android/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})",
    )

    private const val TAG = "MeowSyncApi"
    private const val LOG_BODY_MAX = 200

    /** §6.1/§6.5 API 传输 Ktor client——OkHttp 引擎保网络栈一致，行为由 common 插件提供 */
    @Provides
    @Singleton
    fun httpClient(
        cookies: SessionCookies,
        sessionManager: SessionManager,
        serverUrlStore: ServerUrlStore,
        tokenStore: DownloadTokenStore,
        reachability: ServerReachability,
    ): HttpClient = buildMeowSyncHttpClient(
        cookies = cookies,
        serverUrlStore = serverUrlStore,
        tokenProvider = tokenStore::token,
        onSessionExpired = sessionManager::notifySessionExpired,
        onHttpError = { status, error ->
            Log.w(TAG, "HTTP $status: ${error?.code} ${error?.message?.take(LOG_BODY_MAX)}")
        },
        reachability = reachability,
        userAgent = "MeowSync-Android/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})",
    )

    @Provides
    @Singleton
    fun meowSyncApi(client: HttpClient): MeowSyncApi = KtorMeowSyncApi(client)
}

/**
 * §6.1 Ktor 传输装配（internal 供单测复用同一链路）：
 * OkHttp 引擎保持与既有 okhttp 栈一致（10s 连/30s 读写、连接失败重试、跟随重定向），
 * BaseUrl 重写/UA/`_t`/token/超时矩阵/会话失效/可达性记账/ms_session 全部
 * 由 common 插件与 [SessionCookies] 内胆提供——与 okhttp 链逐环同语义（见
 * [meowSyncHttpClient] 装配注释）。
 */
internal fun buildMeowSyncHttpClient(
    cookies: SessionCookies,
    serverUrlStore: ServerUrlStore,
    tokenProvider: () -> String?,
    onSessionExpired: () -> Unit,
    userAgent: String,
    onHttpError: ((status: Int, error: ApiErrorBody?) -> Unit)? = null,
    reachability: ServerReachability? = null,
): HttpClient = meowSyncHttpClient(
    OkHttp,
    MeowSyncClientConfig(
        baseUrl = { serverUrlStore.currentHttpUrl()?.toString() },
        userAgent = userAgent,
        cookieStorage = SessionCookiesStorage(cookies),
        downloadToken = tokenProvider,
        nowMs = System::currentTimeMillis,
        onSessionExpired = onSessionExpired,
        onHttpError = onHttpError,
        onServerContact = { host, port -> reachability?.noteContact(host, port) },
        onServerFailure = { reachability?.noteFailure() },
    ),
) {
    engine {
        config {
            connectTimeout(10, TimeUnit.SECONDS)
            readTimeout(30, TimeUnit.SECONDS)
            writeTimeout(30, TimeUnit.SECONDS)
            retryOnConnectionFailure(true)
        }
    }
}

/**
 * §6.1 装配（internal 供单测复用同一链路）：
 * BaseUrlInterceptor 注册在最先（§6.7），随后 UA → _t 反缓存 → 超时覆写 →
 * 写令牌 → 会话失效 →（可选）服务器可达性记账 →（DEBUG）HTTP 日志；
 * 不发 Origin/Sec-Fetch-* 头（§4.1）。
 * token/_t 注入与可达性记账均经 serverUrlStore 同 host 校验（拦截器在
 * BaseUrl 重写后运行）；ServerContactInterceptor 挂链尾——request 已是
 * 各拦截器装饰后的最终形态，只对真实网络应答/IO 失败记账。
 */
internal fun buildOkHttpClient(
    cookieJar: SessionCookieJar,
    serverUrlStore: ServerUrlStore,
    tokenProvider: () -> String?,
    onSessionExpired: () -> Unit,
    userAgent: String,
    onHttpError: ((status: Int, error: ApiErrorBody?) -> Unit)? = null,
    reachability: ServerReachability? = null,
): OkHttpClient = OkHttpClient.Builder()
    .addInterceptor(BaseUrlInterceptor(serverUrlStore))
    .cookieJar(cookieJar)
    .addInterceptor(UserAgentInterceptor(userAgent))
    .addInterceptor(AntiCacheInterceptor(serverUrlStore))
    .addInterceptor(TimeoutOverrideInterceptor())
    .addInterceptor(DownloadTokenInterceptor(tokenProvider, serverUrlStore))
    .addInterceptor(SessionExpiryInterceptor(onSessionExpired, onHttpError))
    .apply {
        if (reachability != null) {
            addInterceptor(ServerContactInterceptor(serverUrlStore, reachability))
        }
        if (BuildConfig.DEBUG) {
            addInterceptor(
                HttpLoggingInterceptor().apply {
                    redactHeader("Cookie")
                    redactHeader("Set-Cookie")
                    level = HttpLoggingInterceptor.Level.BASIC
                },
            )
        }
    }
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .followRedirects(true)
    .followSslRedirects(true)
    .build()
