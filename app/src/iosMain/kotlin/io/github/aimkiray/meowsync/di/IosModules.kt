package io.github.aimkiray.meowsync.di

import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.ktor3.KtorNetworkFetcherFactory
import io.github.aimkiray.meowsync.core.data.AppDatabase
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.IosConnectivityObserver
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.buildAppDatabase
import io.github.aimkiray.meowsync.core.data.createSettingsDataStore
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.download.DownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.DownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadTransport
import io.github.aimkiray.meowsync.core.download.DownloadWakeLock
import io.github.aimkiray.meowsync.core.data.documentDirectoryPath
import io.github.aimkiray.meowsync.core.download.IosDownloadLogger
import io.github.aimkiray.meowsync.core.download.IosDownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.IosDownloadNotifier
import io.github.aimkiray.meowsync.core.download.IosDownloadServiceController
import io.github.aimkiray.meowsync.core.download.IosNetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.IosUrlSessionDownloadTransport
import io.github.aimkiray.meowsync.core.download.NetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.PlatformFile
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.util.AppForegroundState
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.KeyValueCookieStore
import io.github.aimkiray.meowsync.core.network.KeyValueServerUrlProvider
import io.github.aimkiray.meowsync.core.network.MeowSyncClientConfig
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionCookiesStorage
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.epochMillisNow
import io.github.aimkiray.meowsync.core.network.iosMeowSyncHttpClient
import io.github.aimkiray.meowsync.core.playback.IosPlaybackErrorMapper
import io.github.aimkiray.meowsync.core.playback.IosPlaybackHost
import io.github.aimkiray.meowsync.core.playback.IosQueuePlayer
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.themepack.themePacksRoot
import io.github.aimkiray.meowsync.core.themepack.themePacksScratch
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okio.FileSystem
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIDevice

/** 主线程亲和 scope——IosQueuePlayer（resolve 协程）/IosPlaybackHost（类头契约）注入用 */
val mainScopeQualifier = named("IosMainScope")

/** §3.2 prefetch 专用 HttpClient——`followRedirects=false` 是 302 终链捕获语义前提 */
val prefetchHttpClientQualifier = named("PrefetchHttpClient")

/** iOS 平台全局装配（公共 Json / ApplicationScope / DAO / Repo / ViewModel 均收口至 commonCoreModule & commonViewModelModule） */
val iosAppModule: Module =
    module {
        single { KeyValueStore() }

        single<CoroutineScope>(mainScopeQualifier) {
            CoroutineScope(SupervisorJob() + Dispatchers.Main)
        }
    }

val iosDataModule: Module =
    module {
        single<AppDatabase> { buildAppDatabase() }
        single<DataStore<Preferences>> { createSettingsDataStore(null) }
        single {
            val kv = get<KeyValueStore>()
            SettingsRepository(get<DataStore<Preferences>>(), kv, kv::verifyServerCredentials)
        }
        single {
            ThemePackStore(
                FileSystem.SYSTEM,
                themePacksRoot(null),
                themePacksScratch(null),
            )
        }
        single<ConnectivityObserver> { IosConnectivityObserver() }
    }

val iosNetworkModule: Module =
    module {
        includes(commonNetworkModule)
        single<CookieStore> { KeyValueCookieStore(get()) }
        single<ServerUrlProvider> { KeyValueServerUrlProvider(get()) }
        single { SessionCookieJar(get<SessionCookies>()) }
        single<HttpClient> { iosMeowSyncHttpClient(transportConfig()) }
        single<HttpClient>(prefetchHttpClientQualifier) {
            iosMeowSyncHttpClient(transportConfig()) { followRedirects = false }
        }
        factory { PingRepository(get(), get()) }
    }

val iosPlaybackModule: Module =
    module {
        single {
            StreamPrefetcher(
                queueManager = get(),
                resolver = get(),
                client = get(prefetchHttpClientQualifier),
                serverUrlStore = get(),
                scope = get(applicationScopeQualifier),
            )
        }
        single {
            IosQueuePlayer(
                resolver = get(),
                serverUrlProvider = get(),
                sessionCookies = get(),
                downloadToken = { get<KeyValueStore>().getString(KV_KEY_DOWNLOAD_TOKEN) },
                scope = get(mainScopeQualifier),
            ).apply {
                failureReporter = { error, errorLog, resolveError, failedUri ->
                    get<IosPlaybackErrorMapper>().onItemFailedToPlay(
                        error = error,
                        errorLog = errorLog,
                        resolveError = resolveError,
                        failedUri = failedUri,
                    )
                }
            }
        }
        single {
            IosPlaybackErrorMapper(
                queueManager = get(),
                sessionManager = get(),
                scope = get(applicationScopeQualifier),
                serverUrlProvider = get(),
            )
        }
        single {
            IosPlaybackHost(
                queueManager = get(),
                settings = get(),
                scope = get(mainScopeQualifier),
                serverUrlProvider = get(),
                artworkLoader = IosPlaybackHost.ktorArtworkLoader(get()),
                localCovers = get(),
                onDetach = { get<IosPlaybackErrorMapper>().reset() },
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
                isForeground = get<AppForegroundState>().isForeground,
            )
        }
    }

val iosDownloadModule: Module =
    module {
        single<DownloadServiceController> { IosDownloadServiceController() }
        single<NetworkChangeSignal> { IosNetworkChangeSignal() }
        single<DownloadWakeLock> { DownloadWakeLock.NOOP }
        single<DownloadTransport> {
            IosUrlSessionDownloadTransport(
                serverUrlProvider = get(),
                sessionCookies = get(),
                downloadToken = { get<KeyValueStore>().getString(KV_KEY_DOWNLOAD_TOKEN) },
                userAgent = iosUserAgent(),
                backgroundSessionIdentifier = IOS_BACKGROUND_DOWNLOAD_SESSION_ID,
                serverReachability = { get<ServerReachability>() },
                onSessionExpired = { get<SessionManager>().notifySessionExpired() },
            )
        }
        single<DownloadNetworkPort> { IosDownloadNetworkPort(get()) }
        single<DownloadLogger> { IosDownloadLogger() }
        single {
            IosDownloadNotifier(
                rows = get<TrackDownloadManager>().downloads,
                scope = get(applicationScopeQualifier),
                clock = ::epochMillisNow,
            )
        }
        single {
            DownloadLayout(PlatformFile(documentDirectoryPath())).apply {
                ensureDirs()
            }
        }
    }

fun startIosKoin(): Koin {
    KoinPlatformTools.defaultContext().getOrNull()?.let { return it }
    val koin = startKoin {
        modules(
            commonCoreModule,
            iosAppModule,
            iosDataModule,
            iosNetworkModule,
            iosPlaybackModule,
            iosDownloadModule,
            commonViewModelModule,
        )
    }.koin

    runCatching { koin.get<IosDownloadNotifier>().start() }
        .onFailure { iosNsLog("IosDownloadNotifier 预热失败：${it.message}") }

    runCatching {
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .components {
                    add(KtorNetworkFetcherFactory(httpClient = { koin.get<HttpClient>() }))
                }
                .build()
        }
    }.onFailure { iosNsLog("Coil ImageLoader 装配失败：${it.message}") }

    val foregroundState = koin.get<AppForegroundState>()
    foregroundState.setForeground(
        UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground,
    )

    warmUpCommonRuntime(koin) { step, err ->
        iosNsLog("$step 预热失败：${err.message}")
    }

    NSNotificationCenter.defaultCenter.addObserverForName(
        UIApplicationDidBecomeActiveNotification,
        null,
        null,
    ) {
        foregroundState.setForeground(true)
        runCatching { koin.get<SyncRepository>().onForeground() }
    }
    NSNotificationCenter.defaultCenter.addObserverForName(
        UIApplicationDidEnterBackgroundNotification,
        null,
        null,
    ) {
        foregroundState.setForeground(false)
    }
    return koin
}

private const val KV_KEY_DOWNLOAD_TOKEN = "download_token"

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
        onHttpError = { status, _ -> iosNsLog("HTTP $status") },
        onServerContact = { host, port -> get<ServerReachability>().noteContact(host, port) },
        onServerFailure = { get<ServerReachability>().noteFailure() },
    )

private fun iosUserAgent(): String {
    val version = NSBundle.mainBundle
        .objectForInfoDictionaryKey("CFBundleShortVersionString") as? String
        ?: "0.1.0"
    val osVersion = UIDevice.currentDevice.systemVersion
    return "MeowSync-iOS/$version (iOS $osVersion)"
}
