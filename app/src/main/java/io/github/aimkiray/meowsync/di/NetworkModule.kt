package io.github.aimkiray.meowsync.di

import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import io.github.aimkiray.meowsync.BuildConfig
import io.github.aimkiray.meowsync.core.model.ApiErrorBody
import io.github.aimkiray.meowsync.core.network.AntiCacheInterceptor
import io.github.aimkiray.meowsync.core.network.BaseUrlInterceptor
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.DownloadTokenInterceptor
import io.github.aimkiray.meowsync.core.network.DownloadTokenStore
import io.github.aimkiray.meowsync.core.network.KtorMeowSyncApi
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MeowSyncClientConfig
import io.github.aimkiray.meowsync.core.network.ServerContactInterceptor
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionCookiesStorage
import io.github.aimkiray.meowsync.core.network.SessionExpiryInterceptor
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.SharedPrefsCookieStore
import io.github.aimkiray.meowsync.core.network.SharedPrefsServerUrlStore
import io.github.aimkiray.meowsync.core.network.TimeoutOverrideInterceptor
import io.github.aimkiray.meowsync.core.network.UserAgentInterceptor
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.meowSyncHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.koin.dsl.bind
import org.koin.dsl.module

private const val TAG = "MeowSyncApi"
private const val LOG_BODY_MAX = 200

/** §6 网络栈装配 + network 域单体（T5 Koin 化，scope 逐条保持原口径） */
val networkModule =
    module {
        single<CookieStore> { SharedPrefsCookieStore(get()) }
        // T6c：bind ServerUrlProvider——commonMain VM 的 currentHttpUrlString 窄口
        // 与 ServerUrlStore 同实例（DatabaseModule ConnectivityObserver 同式 bind）
        single<ServerUrlStore> { SharedPrefsServerUrlStore(get()) } bind ServerUrlProvider::class
        single<DownloadTokenStore> { DownloadTokenStore(get()) }

        /** §6.2 会话 cookie 内胆（commonMain）——SessionCookieJar 与 Ktor HttpCookies 共享 */
        single { SessionCookies(get<CookieStore>(), System::currentTimeMillis) }
        single { SessionCookieJar(get<SessionCookies>()) }

        /** §6.1 单例 OkHttpClient——Coil / ExoPlayer OkHttpDataSource / OkHttpDownloader / PingRepository 复用 */
        single<OkHttpClient> {
            buildOkHttpClient(
                cookieJar = get(),
                serverUrlStore = get(),
                tokenProvider = get<DownloadTokenStore>()::token,
                onSessionExpired = get<SessionManager>()::notifySessionExpired,
                reachability = get(),
                onHttpError = { status, error ->
                    Log.w(TAG, "HTTP $status: ${error?.code} ${error?.message?.take(LOG_BODY_MAX)}")
                },
                userAgent = "MeowSync-Android/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})",
            )
        }

        /** §6.1/§6.5 API 传输 Ktor client——OkHttp 引擎保网络栈一致，行为由 common 插件提供 */
        single<HttpClient> {
            buildMeowSyncHttpClient(
                cookies = get(),
                serverUrlStore = get(),
                tokenProvider = get<DownloadTokenStore>()::token,
                onSessionExpired = get<SessionManager>()::notifySessionExpired,
                onHttpError = { status, error ->
                    Log.w(TAG, "HTTP $status: ${error?.code} ${error?.message?.take(LOG_BODY_MAX)}")
                },
                reachability = get(),
                userAgent = "MeowSync-Android/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})",
                requestLogging = BuildConfig.DEBUG,
            )
        }

        single<MeowSyncApi> { KtorMeowSyncApi(get()) }

        // ── network 域 @Inject 构造器类（scope 与原注解同口径） ──

        single { SessionManager(get()) }

        // 原 unscoped → factory
        factory { MusicRepository(get(), get()) }
        factory { PingRepository(get(), get()) }

        /**
         * `pingRepository` 以 `() ->` 惰性槽破 DI 环（原 dagger.Lazy 等价）：
         * PingRepository → OkHttpClient → ServerContactInterceptor → 本类
         * （看门狗首探发生在图建完之后，无早取）。
         */
        single {
            ServerReachability(
                pingRepository = { get() },
                serverUrlStore = get(),
                connectivity = get(),
                scope = get(applicationScopeQualifier),
            )
        }
    }

/**
 * §6.1 Ktor 传输装配（internal 供单测复用同一链路）：
 * OkHttp 引擎保持与既有 okhttp 栈一致（10s 连/30s 读写、连接失败重试、跟随重定向），
 * BaseUrl 重写/UA/`_t`/token/超时矩阵/会话失效/可达性记账/ms_session 全部
 * 由 common 插件与 [SessionCookies] 内胆提供——与 okhttp 链逐环同语义（见
 * [meowSyncHttpClient] 装配注释）。
 * [requestLogging] 对齐 okhttp 链 `if (BuildConfig.DEBUG)` 门控：DI 侧传
 * `BuildConfig.DEBUG`；单测默认关（JVM 无 Logcat 宿主，`Logger.DEFAULT`
 * android 变体依赖 android.util.Log）。
 */
internal fun buildMeowSyncHttpClient(
    cookies: SessionCookies,
    serverUrlStore: ServerUrlStore,
    tokenProvider: () -> String?,
    onSessionExpired: () -> Unit,
    userAgent: String,
    onHttpError: ((status: Int, error: ApiErrorBody?) -> Unit)? = null,
    reachability: ServerReachability? = null,
    requestLogging: Boolean = false,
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
        requestLogging = requestLogging,
    ),
) {
    engine {
        config {
            connectTimeout(10, TimeUnit.SECONDS)
            readTimeout(30, TimeUnit.SECONDS)
            writeTimeout(30, TimeUnit.SECONDS)
            // 引擎级兜底总截止：Ktor OkHttp 引擎按 socket 超时值分桶派生 client、
            // 每桶 dispatcher per-host=5、enqueue 排队本身无超时。注意
            // OkHttp callTimeout 的 AsyncTimeout 在 AsyncCall.run() 内才
            // enter——**enqueue 排队时长不计入**，本项只兜「执行+读 body」段。
            // 排队无界按面分层收口：UI 直等路径由 §6.4b 的 20s requestTimeout
            //（协程级 killer，Send 起跑即含排队段）覆盖；sync/pull 分页循环
            // 由 SyncRepository 300s 协程级总截止覆盖；其余路径（含 sync/push
            // 与各长档）残留排队无界为已确认口径——长任务合法、硬截止误杀
            // 代价更高。
            // 取值须 > 全矩阵最大合法档（import/refresh socket 600s）——
            // 90s 一类紧值会把 90/120/240/600s 档长任务误杀在半途；
            // 660s = 最大档 + 60s 传输余量。
            callTimeout(660, TimeUnit.SECONDS)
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
