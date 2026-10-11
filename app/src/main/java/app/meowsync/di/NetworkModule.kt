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
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.ServerContactInterceptor
import app.meowsync.core.network.ServerReachability
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.network.SessionCookieJar
import app.meowsync.core.network.SessionExpiryInterceptor
import app.meowsync.core.network.SessionManager
import app.meowsync.core.network.SharedPrefsCookieStore
import app.meowsync.core.network.SharedPrefsServerUrlStore
import app.meowsync.core.network.TimeoutOverrideInterceptor
import app.meowsync.core.network.UserAgentInterceptor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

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

    @Provides
    @Singleton
    fun sessionCookieJar(store: CookieStore): SessionCookieJar = SessionCookieJar(store)

    /** §6.1 单例 OkHttpClient——Retrofit / Coil / ExoPlayer OkHttpDataSource 三方复用 */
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

    @Provides
    @Singleton
    fun retrofit(client: OkHttpClient, json: Json): Retrofit =
        Retrofit.Builder()
            .baseUrl("http://${BaseUrlInterceptor.PLACEHOLDER_HOST}/")   // 占位 host，运行时由 BaseUrlInterceptor 重写
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

    @Provides
    @Singleton
    fun meowSyncApi(retrofit: Retrofit): MeowSyncApi = retrofit.create(MeowSyncApi::class.java)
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
