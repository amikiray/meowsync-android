package app.meowsync.di

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.meowsync.core.data.AppDatabase
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.IosConnectivityObserver
import app.meowsync.core.data.IosLocalFileLocator
import app.meowsync.core.data.KeyValueStore
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.QueueSnapshotDao
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.data.buildAppDatabase
import app.meowsync.core.data.createSettingsDataStore
import app.meowsync.core.download.DownloadLayout
import app.meowsync.core.download.PlatformFile
import app.meowsync.core.data.documentDirectoryPath
import app.meowsync.core.network.CookieStore
import app.meowsync.core.network.KeyValueCookieStore
import app.meowsync.core.network.KeyValueServerUrlProvider
import app.meowsync.core.network.KtorMeowSyncApi
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MeowSyncClientConfig
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.PingRepository
import app.meowsync.core.network.ServerReachability
import app.meowsync.core.network.ServerUrlProvider
import app.meowsync.core.network.SessionCookieJar
import app.meowsync.core.network.SessionCookies
import app.meowsync.core.network.SessionCookiesStorage
import app.meowsync.core.network.SessionManager
import app.meowsync.core.network.epochMillisNow
import app.meowsync.core.network.iosMeowSyncHttpClient
import app.meowsync.core.network.meowSyncHttpClient
import app.meowsync.core.playback.IosPlaybackErrorMapper
import app.meowsync.core.playback.IosPlaybackHost
import app.meowsync.core.playback.IosQueuePlayer
import app.meowsync.core.playback.PlaybackController
import app.meowsync.core.playback.QueueManager
import app.meowsync.core.playback.StreamPrefetcher
import app.meowsync.core.playback.StreamUrlResolver
import app.meowsync.core.playback.TrackRegistry
import app.meowsync.core.util.JsonUtil
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSBundle
import platform.Foundation.NSLog
import platform.UIKit.UIDevice

/**
 * W2a iOS DI 图（koin-core，无 koin-android）——镜像 androidMain
 * `di/AppModule`/`DatabaseModule`/`NetworkModule`/`PlaybackModule` 的
 * 播放域及其直接依赖；ViewModel/Repository 全图属 Phase 3，本棒不装。
 *
 * androidContext 等价物：
 * - `applicationScopeQualifier`（androidMain AppModule 私有）→ 本文件同名
 *   `named` qualifier，`Dispatchers.Default` 单体；
 * - `SharedPreferences` → `KeyValueStore`（NSUserDefaults actual）；
 * - 主线程亲和 scope（IosQueuePlayer/IosPlaybackHost 构造契约）→
 *   `mainScopeQualifier`（android 无对应件——其主线程约束由 service/
 *   controller 的 Dispatchers.Main 调用点保证）。
 */

/** 应用级协程作用域限定符（与 android `applicationScopeQualifier` 同值同名空间） */
val applicationScopeQualifier = named("ApplicationScope")

/** 主线程亲和 scope——IosQueuePlayer（resolve 协程）/IosPlaybackHost（类头契约）注入用 */
val mainScopeQualifier = named("IosMainScope")

/** §3.2 prefetch 专用 HttpClient——`followRedirects=false` 是 302 终链捕获语义前提 */
val prefetchHttpClientQualifier = named("PrefetchHttpClient")

/** §5 全局装配：Json / 平台 KV / 双 scope */
val iosAppModule: Module =
    module {
        single<Json> { JsonUtil.json }

        /** 同步读持久化载体——CookieStore/ServerUrlProvider/download_token 共用 */
        single { KeyValueStore() }

        single<CoroutineScope>(applicationScopeQualifier) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default)
        }
        single<CoroutineScope>(mainScopeQualifier) {
            CoroutineScope(SupervisorJob() + Dispatchers.Main)
        }
    }

/** 持久层 + data 域直接依赖（镜像 android DatabaseModule 的播放域相关条目） */
val iosDataModule: Module =
    module {
        /** Room KMP builder（BundledSQLiteDriver，NSDocumentDirectory/meowsync.db） */
        single<AppDatabase> { buildAppDatabase() }

        factory<QueueSnapshotDao> { get<AppDatabase>().queueSnapshotDao() }
        factory<DownloadDao> { get<AppDatabase>().downloadDao() }

        /** settings DataStore——`createSettingsDataStore(context)` iOS 忽略 context */
        single<DataStore<Preferences>> { createSettingsDataStore(null) }

        single { SettingsRepository(get<DataStore<Preferences>>(), get<KeyValueStore>()) }

        /** NWPathMonitor——「有可用路径」信号（§7.5：可达性裁决恒归 ServerReachability） */
        single<ConnectivityObserver> { IosConnectivityObserver() }

        /** 下载工件根：NSDocumentDirectory（iOS「filesDir」等价位——D2 定址前的工作根） */
        single {
            DownloadLayout(PlatformFile(documentDirectoryPath()))
        }

        /** LocalFileLocator：DownloadDao+Layout 命中口径（COMPLETED 行+文件存在） */
        single<LocalFileLocator> { IosLocalFileLocator(dao = get(), layout = get()) }
    }

/**
 * §6 网络栈装配——Ktor/Darwin 单栈（无 okhttp 双轨），凭据注入链与 android 同语义。
 * 语义漂移登记：common `meowSyncHttpClient` 的 `HttpTimeout.connectTimeoutMillis`
 *（10s）在 Darwin 引擎不受支持（NSURLSession 无 connect 阶段超时，仅
 * socket/request 档生效）——iOS 侧建连超时实际由系统 TCP 栈兜底。
 */
val iosNetworkModule: Module =
    module {
        single<CookieStore> { KeyValueCookieStore(get()) }
        single<ServerUrlProvider> { KeyValueServerUrlProvider(get()) }

        /** §6.2 会话 cookie 内胆——Ktor HttpCookies 与 IosQueuePlayer 凭据注入共用 */
        single { SessionCookies(get<CookieStore>(), ::epochMillisNow) }
        single { SessionCookieJar(get<SessionCookies>()) }

        single { SessionManager(get()) }

        /**
         * 主 Ktor client（Darwin + common 传输插件——base 重写/UA/_t/token/
         * 超时矩阵/401 会话失效与 android okhttp 链逐环同语义）。
         * `onServerContact/onServerFailure` 不挂：ios `ServerReachability`
         * actual 尚无记账口（Phase 4 D3 看门狗就位后回填——恒 true 乐观壳）。
         */
        single<HttpClient> { iosMeowSyncHttpClient(transportConfig()) }

        /**
         * prefetch 专用 client：`followRedirects=false`——302 终链捕获是
         * `StreamPrefetcher.defaultWarmFirstByte` 的语义前提（共享 client
         * 跟随跳转会吃掉 Location，回写 `notePrefetchedStream` 永不触发）；
         * 凭据注入链与主 client 同源（同一 SessionCookies/Token 读口）。
         */
        single<HttpClient>(prefetchHttpClientQualifier) {
            meowSyncHttpClient(Darwin, transportConfig()) { followRedirects = false }
        }

        single<MeowSyncApi> { KtorMeowSyncApi(get()) }

        // network 域单体（scope 与 android 同口径：repo factory、Manager/Reachability single）
        factory { MusicRepository(get(), get()) }
        factory { PingRepository(get(), get()) }
        single { ServerReachability() }
    }

/** §8 播放域装配——镜像 android `playbackModule`（DataSource/ExoPlayer 件无 iOS 对应物） */
val iosPlaybackModule: Module =
    module {
        single { TrackRegistry() }

        single {
            QueueManager(
                snapshotDao = get(),
                json = get(),
                registry = get(),
                scope = get(applicationScopeQualifier),
            )
        }

        single {
            StreamUrlResolver(
                music = get(),
                downloads = get(),
                settings = get(),
                connectivity = get(),
                registry = get(),
                baseUrlStore = get(),
            )
        }

        single {
            StreamPrefetcher(
                queueManager = get(),
                resolver = get(),
                client = get(prefetchHttpClientQualifier),
                serverUrlStore = get(),
                scope = get(applicationScopeQualifier),
            )
        }

        /**
         * 播放引擎单体（AVPlayer——service 生命周期等价物归 IosPlaybackHost）。
         * `failureReporter` 惰性 `get` mapper：W2a §8.8 错误归因接线——
         * 失败面（resolve 失败/item Failed/errorLog）→ `onItemFailedToPlay`
         * → noteFailureAndSkip/reportPlaybackError/SESSION_EXPIRED 分发；
         * P6 终链重解析归 W2b。惰性解析免装配期环/序依赖。
         */
        single {
            IosQueuePlayer(
                resolver = get(),
                serverUrlProvider = get(),
                sessionCookies = get(),
                downloadToken = { get<KeyValueStore>().getString(KV_KEY_DOWNLOAD_TOKEN) },
                scope = get(mainScopeQualifier),
            ).apply {
                failureReporter = { error, errorLog, resolveError ->
                    get<IosPlaybackErrorMapper>().onItemFailedToPlay(
                        error = error,
                        errorLog = errorLog,
                        resolveError = resolveError,
                    )
                }
            }
        }

        single {
            IosPlaybackErrorMapper(
                queueManager = get(),
                sessionManager = get(),
                scope = get(applicationScopeQualifier),
            )
        }

        /**
         * `IosAudioSessionCenter`/`IosLockScreenBridge` 为 host 内部件（构造
         * 期自建——对照 android MediaSession/ExoPlayer 归 service 所有），不单独注册。
         * artworkLoader：主 `HttpClient`（凭据回带与 Coil/okhttp 链同口径——
         * ms_session 经 HttpCookies、`x-download-token` 按 needsToken 路径；
         * 跟随跳转无害——封面 GET 不依赖 302 Location 捕获语义）。
         */
        single {
            IosPlaybackHost(
                queueManager = get(),
                settings = get(),
                scope = get(mainScopeQualifier),
                serverUrlProvider = get(),
                artworkLoader = IosPlaybackHost.ktorArtworkLoader(get()),
            )
        }

        single {
            PlaybackController(
                queueManager = get(),
                settings = get(),
                prefetcher = get(),
                scope = get(applicationScopeQualifier),
                player = get(),
                host = get(),
            )
        }
    }

/**
 * iOS DI 图入口（W2a）——`MainViewController`/Swift 壳首调；幂等
 * （default context 已建即复用——koin 4.x `GlobalContext` 已移除，
 * 走 `KoinPlatformTools.defaultContext()`）。装配面 = 播放域 + 其
 * 直接依赖（app/data/network），不建全量 app DI（Phase 3 范围）。
 */
fun startIosKoin(): Koin {
    KoinPlatformTools.defaultContext().getOrNull()?.let { return it }
    return startKoin {
        modules(iosAppModule, iosDataModule, iosNetworkModule, iosPlaybackModule)
    }.koin
}

// ── 内部 ──

/** `KeyValueStore` 侧 download_token 键（SettingsRepository.SP_KEY_DOWNLOAD_TOKEN 同字面值） */
private const val KV_KEY_DOWNLOAD_TOKEN = "download_token"

private const val LOG_BODY_MAX = 200

/**
 * §6.1 Ktor 传输行为配置——镜像 android `buildMeowSyncHttpClient` 入参面
 * （base/cookie/token/now/401 钩子逐环同语义；darwin 引擎计时由
 * `epochMillisNow` 提供）。iOS 无 BuildConfig.DEBUG 读口——`requestLogging`
 * 恒 false（NSLog 请求日志如需排查再开）。
 */
private fun Scope.transportConfig(): MeowSyncClientConfig =
    MeowSyncClientConfig(
        baseUrl = { get<ServerUrlProvider>().currentHttpUrlString() },
        userAgent = iosUserAgent(),
        cookieStorage = SessionCookiesStorage(get()),
        downloadToken = {
            get<KeyValueStore>().getString(KV_KEY_DOWNLOAD_TOKEN)
                ?.takeIf { it.isNotBlank() }
        },
        nowMs = ::epochMillisNow,
        onSessionExpired = { get<SessionManager>().notifySessionExpired() },
        onHttpError = { status, error ->
            NSLog("%@", "HTTP $status: ${error?.code} ${error?.message?.take(LOG_BODY_MAX)}")
        },
    )

private fun iosUserAgent(): String {
    val version = NSBundle.mainBundle
        .objectForInfoDictionaryKey("CFBundleShortVersionString") as? String
        ?: "0.1.0"
    return "MeowSync-iOS/$version (iOS ${UIDevice.currentDevice.systemVersion})"
}
