package io.github.aimkiray.meowsync.di

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.github.aimkiray.meowsync.core.data.AppDatabase
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.IosConnectivityObserver
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.data.PlayHistoryWriter
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.PlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import io.github.aimkiray.meowsync.core.data.RoomSyncStore
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncMetaDao
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncStore
import io.github.aimkiray.meowsync.core.data.SyncedKvDao
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.buildAppDatabase
import io.github.aimkiray.meowsync.core.data.createSettingsDataStore
import io.github.aimkiray.meowsync.core.download.ApiDownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.download.DownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.DownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.core.download.DownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadTransport
import io.github.aimkiray.meowsync.core.download.DownloadWakeLock
import io.github.aimkiray.meowsync.core.download.IosDownloadLogger
import io.github.aimkiray.meowsync.core.download.IosDownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.IosDownloadNotifier
import io.github.aimkiray.meowsync.core.download.IosDownloadServiceController
import io.github.aimkiray.meowsync.core.download.IosNetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.IosUrlSessionDownloadTransport
import io.github.aimkiray.meowsync.core.download.NetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.PlatformFile
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.data.documentDirectoryPath
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.KeyValueCookieStore
import io.github.aimkiray.meowsync.core.network.KeyValueServerUrlProvider
import io.github.aimkiray.meowsync.core.network.KtorMeowSyncApi
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MeowSyncClientConfig
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionCookiesStorage
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.epochMillisNow
import io.github.aimkiray.meowsync.core.network.iosMeowSyncHttpClient
import io.github.aimkiray.meowsync.core.network.meowSyncHttpClient
import io.github.aimkiray.meowsync.core.playback.IosPlaybackErrorMapper
import io.github.aimkiray.meowsync.core.playback.IosPlaybackHost
import io.github.aimkiray.meowsync.core.playback.IosQueuePlayer
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlayingTrackCoverHydrator
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.themepack.themePacksRoot
import io.github.aimkiray.meowsync.core.themepack.themePacksScratch
import io.github.aimkiray.meowsync.core.unlock.UnlockRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import io.github.aimkiray.meowsync.feature.downloads.DownloadsViewModel
import io.github.aimkiray.meowsync.feature.history.HistoryViewModel
import io.github.aimkiray.meowsync.feature.home.HomeViewModel
import io.github.aimkiray.meowsync.feature.login.LoginViewModel
import io.github.aimkiray.meowsync.feature.onboarding.OnboardingViewModel
import io.github.aimkiray.meowsync.feature.player.LyricsViewModel
import io.github.aimkiray.meowsync.feature.player.PlayerViewModel
import io.github.aimkiray.meowsync.feature.player.QueueViewModel
import io.github.aimkiray.meowsync.feature.player.SourcePickerViewModel
import io.github.aimkiray.meowsync.feature.playlist.PlaylistViewModel
import io.github.aimkiray.meowsync.feature.search.SearchViewModel
import io.github.aimkiray.meowsync.feature.settings.SettingsViewModel
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.ktor3.KtorNetworkFetcherFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okio.FileSystem
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIDevice

/**
 * iOS DI 图（koin-core + koin-core-viewmodel，无 koin-android）——W2a 建
 * 播放域，Phase-3 扩为全量图：镜像 androidMain `di/AppModule`/`DatabaseModule`/
 * `NetworkModule`/`PlaybackModule`/`DownloadModule`/`ViewModelModule` 六件。
 *
 * `PlayHistoryWriter`（§12.1）已接入本图——Phase-5 commonMain 化后
 * `iosDataModule` `single { PlayHistoryWriter(...) }` 注册 + `startIosKoin`
 * `.start()` 挂接，与 android `DatabaseModule`/`MeowSyncApp` 逐条对拍。
 *
 * Phase-4 D1 起下载宿主为真件：`IosUrlSessionDownloadTransport`
 * （NSURLSession `.part`+Range 续传，语义对齐 `OkHttpDownloader`）与
 * `ApiDownloadPlanResolver`（P1 上提 commonMain 单源——原
 * `IosDownloadPlanResolver` 平移件已并入）——
 * `TrackDownloadManager` 引擎/队列/LocalFileLocator 全链真转。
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

/** 持久层 + data 域单体（镜像 android DatabaseModule 全表） */
val iosDataModule: Module =
    module {
        /** Room KMP builder（BundledSQLiteDriver，NSApplicationSupportDirectory/meowsync.db——D2 迁出 Files.app 暴露面） */
        single<AppDatabase> { buildAppDatabase() }

        // DAO 与 android 同口径 factory（Room 内部缓存保同实例）
        factory<SyncedPlaylistDao> { get<AppDatabase>().syncedPlaylistDao() }
        factory<SyncedKvDao> { get<AppDatabase>().syncedKvDao() }
        factory<PlaylistTombstoneDao> { get<AppDatabase>().playlistTombstoneDao() }
        factory<QueueSnapshotDao> { get<AppDatabase>().queueSnapshotDao() }
        factory<DownloadDao> { get<AppDatabase>().downloadDao() }
        factory<SyncMetaDao> { get<AppDatabase>().syncMetaDao() }

        single<SyncStore> { RoomSyncStore(get()) }

        /** settings DataStore——`createSettingsDataStore(context)` iOS 忽略 context */
        single<DataStore<Preferences>> { createSettingsDataStore(null) }

        single {
            val kv = get<KeyValueStore>()
            SettingsRepository(get<DataStore<Preferences>>(), kv, kv::verifyServerCredentials)
        }

        /**
         * 主题包存取（themepack-A §5.2，android `databaseModule` 同条目）：
         * FileSystem.SYSTEM + NSDocumentDirectory/themes +
         * NSCachesDirectory/themepack-scratch（context 忽略——iOS 两缝传 null）。
         * `SettingsViewModel.themePackStore` 注入 + MainViewController
         * `LocalThemePackSource` 装配共用本单件。
         */
        single {
            ThemePackStore(
                FileSystem.SYSTEM,
                themePacksRoot(null),
                themePacksScratch(null),
            )
        }

        /** NWPathMonitor——「有可用路径」信号（§7.5：可达性裁决恒归 ServerReachability） */
        single<ConnectivityObserver> { IosConnectivityObserver() }

        single { SyncApplier() }

        single {
            PlaylistCacheRepository(
                playlistDao = get(),
                kvDao = get(),
                json = get<Json>(),
            )
        }

        /** §3.6/§12.3 同步引擎——`start()`/`onForeground()` 由 startIosKoin 驱动 */
        single {
            SyncRepository(
                api = get(),
                store = get(),
                applier = get(),
                json = get(),
                connectivity = get(),
                appScope = get(applicationScopeQualifier),
            )
        }

        /**
         * §12.1 本端播放历史写库回推 collector（android DatabaseModule 同条目，
         * 类已 commonMain 化）——`start()` 由 startIosKoin 驱动，只读挂
         * QueueManager StateFlow。
         */
        single {
            PlayHistoryWriter(
                queueManager = get(),
                sync = get(),
                store = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
            )
        }

        /**
         * S2-3 换服迁移收口（android DatabaseModule 同条目）——依赖横跨
         * playback/download 模块，Koin 懒解析跨模块无装配序约束。
         */
        single {
            ServerSwitchJanitor(
                settings = get(),
                syncRepository = get(),
                syncedPlaylistDao = get(),
                syncedKvDao = get(),
                playlistTombstoneDao = get(),
                syncMetaDao = get(),
                queueSnapshotDao = get(),
                queueManager = get(),
                downloadManager = get(),
                lyricsRepository = get(),
                sessionManager = get(),
            )
        }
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
        single { SessionCookies(get<CookieStore>(), ::epochMillisNow, initiallyReady = false) }
        single { SessionCookieJar(get<SessionCookies>()) }

        single { SessionManager(get()) }

        /**
         * 主 Ktor client（Darwin + common 传输插件——base 重写/UA/_t/token/
         * 超时矩阵/401 会话失效与 android okhttp 链逐环同语义）。
         * `onServerContact/onServerFailure` 挂 `ServerReachability` 记账口
         * （= android `ServerContactInterceptor` 等价——/ping 豁免与 IO/取消
         * 判定由 common 插件收口）；惰性 `get`——client 创建期不触达
         * reachability（reachability→ping→client 环由 ping 惰性槽兜底）。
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

        /**
         * `pingRepository` 以 `() ->` 惰性槽破 DI 环（android dagger.Lazy 等价）：
         * PingRepository → HttpClient → transport onServerContact → 本类
         * （看门狗首探发生在图建完之后，无早取）。
         */
        single {
            ServerReachability(
                pingRepository = { get() },
                serverUrlProvider = get(),
                connectivity = get(),
                scope = get(applicationScopeQualifier),
            )
        }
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
                settings = get(),
                scope = get(applicationScopeQualifier),
            )
        }

        /**
         * local-file-shortcut 工件探测闸——播放/下载两腿共用单例（下载腿经
         * `ApiDownloadPlanResolver`/`TrackDownloadManager` 消费同实例；
         * android playbackModule 同条目）：绑定判决窄口由 `UnlockRepository`
         *（同模块注册）实现；verdict/floor 缓存按 host 键段隔离。
         */
        single {
            ServerArtifactProber(
                api = get(),
                bindings = get<UnlockRepository>(),
                serverUrlProvider = get(),
                // br-gate：audioQuality 顶层快照源（iosDataModule 单例）
                settings = get(),
                clock = ::epochMillisNow,
                logger = get(),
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
                prober = get(),
            )
        }

        /**
         * §12.9 在播曲封面水合（slimTrack 历史条/下载 stub 进队后封面兜底——
         * `start()` 由 startIosKoin 驱动，只读挂 QueueManager StateFlow；
         * android PlaybackModule 同条目）。
         */
        single {
            PlayingTrackCoverHydrator(
                queueManager = get(),
                music = get(),
                connectivity = get(),
                appScope = get(applicationScopeQualifier),
                localCovers = get(),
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
                // I4：failedUri = 失败物化项 AVURLAsset 终链——媒体链 401
                // SESSION_EXPIRED 的 host 判据输入（errorLog 无响应头面，
                // android `x-ms-auth` 检测的 iOS 替代证物）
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
                // I4：媒体链 401 host 判据的当前 base 读口
                serverUrlProvider = get(),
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
                // F3：锁屏封面链本地 .cover 工件居首（对齐 android MediaItemMapper）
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
            )
        }

        // lyrics 域单体（消费侧挂播放链，归本模块——android playbackModule 同条目）
        single { LyricsRepository(api = get(), music = get(), downloads = get(), json = get()) }

        // unlock-manual 域单体（android playbackModule 同条目）
        single { UnlockRepository(api = get(), json = get()) }
    }

/**
 * §17.4/U4 下载域装配（镜像 android `downloadModule`）。
 *
 * Phase-4 D1 起 `transport`/`planResolver` 已换真件：
 * `IosUrlSessionDownloadTransport`（NSURLSession `.part`+Range 续传，语义
 * 逐条对齐 `OkHttpDownloader`；P5a 起后台会话标识开启 + AppDelegate
 * 回放接线落地）与 `ApiDownloadPlanResolver`（P1 上提 commonMain 单源，
 * 五路 id URL 构建+可播性回退链同源）；
 * `serviceController`/`wakeLock` 空转（FGS/wakelock 概念缺位）。引擎本体
 * （Room 状态机、并发 2、wifi_only 门、§7.3 `LocalFileLocator` 命中口径、
 * `purgeForServerSwitch`）与队列 UI 数据源全链真转。
 *
 * `LocalFileLocator` 由 `TrackDownloadManager` 实现 → bind（android 同式，
 * 取代 W2a 过渡件 `IosLocalFileLocator`——命中口径逐字同构，文件已删）。
 */
val iosDownloadModule: Module =
    module {
        single {
            TrackDownloadManager(
                dao = get(),
                transport = get(),
                planResolver = get(),
                layout = get(),
                settings = get(),
                connectivity = get(),
                serviceController = get(),
                networkSignal = get(),
                scope = get(applicationScopeQualifier),
                workerDispatcher = platformIoDispatcher,
                ioDispatcher = platformIoDispatcher,
                clock = ::epochMillisNow,
                readyCredentialGeneration = get<SessionCookies>().readyCredentialGeneration,
                wakeLock = get(),
                logger = get(),
                // 工件 404 自愈重 plan 的探测逐出钩（local-file-shortcut；
                // iosPlaybackModule 注册的同一单例）
                artifactProber = get(),
                // source-switch §3.2：手选绑定/解绑写事件 → COMPLETED/RUNNING
                // 行联动重下（iosPlaybackModule 注册的同一 UnlockRepository
                // 单例；android downloadModule 同条目）
                bindingEvents = get<UnlockRepository>().bindingEvents,
            )
        } bind LocalFileLocator::class

        /**
         * download-refresh §5.1：歌单「检查音源更新」扫描器——applicationScope
         * 单例（android downloadModule 同条目）。`probe` 窄口由
         * `UnlockRepository`（iosPlaybackModule 注册）实现；`intervalMs`
         * 缺省 2.5s≈24/min。
         */
        single {
            DownloadRefreshScanner(
                probe = get<UnlockRepository>(),
                downloads = get(),
                scope = get(applicationScopeQualifier),
                clock = ::epochMillisNow,
                logger = get(),
            )
        }

        /**
         * S8 本地封面索引（trackId → `file://` 同步读表）——trackCoverUrls/
         * PlayingTrackCoverHydrator 的同步消费面桥接挂起型
         * `LocalFileLocator.coverFile`；`start()` 归 `startIosKoin`（android
         * `MeowSyncApp.onCreate` 对拍）。
         */
        single {
            get<TrackDownloadManager>().let { mgr ->
                DownloadedCoverIndex(
                    locator = mgr,
                    rows = mgr.downloads,
                    appScope = get(applicationScopeQualifier),
                )
            }
        }

        single<DownloadPlanResolver> {
            ApiDownloadPlanResolver(
                api = get(),
                music = get(),
                serverUrlProvider = get(),
                settings = get(),
                json = get(),
                // local-file-shortcut：iosPlaybackModule 注册的同一探测闸单例
                prober = get(),
            )
        }
        single<DownloadServiceController> { IosDownloadServiceController() }
        single<NetworkChangeSignal> { IosNetworkChangeSignal() }
        single<DownloadWakeLock> { DownloadWakeLock.NOOP }
        /**
         * D1 真传输：NSURLSession `.part`+Range 续传（语义逐条对齐
         * OkHttpDownloader；凭据经共享 `serverCredentialHeaders`，UA 对齐
         * iosUserAgent——外部 provider 直链同口径仅带 UA）。P5a 起启用
         * `backgroundSessionIdentifier`——`backgroundSessionConfigurationWithIdentifier`
         * + `downloadTask` + staged/tmp 并入路径（app 挂起期间系统代管续传，
         * 进程被杀事件回放经 `handleBackgroundUrlSessionEvents` 接线收口）。
         * downloadTask 路径 `.part` 只在成功收口时产出——中断续传由
         * resumeData（`.tmp/<safe>.resume`）承载：捕获=引擎停走
         * `cancelByProducingResumeData`、失败走 `didCompleteWithError`
         * 的 `NSURLSessionDownloadTaskResumeData` userInfo 键，消费=
         * `downloadTaskWithResumeData`（daemon 已下字节不丢，= android
         * `.part`+Range 等效件）；杀进程后 daemon 事件回放入 `transfers`
         * 空表早返（daemon tmp 被弃）——未捕获窗口由引擎 DB 行恢复兜底
         * 全量重下（`.resume` 已捕获则 byte 级续传）。
         * S1b 凭据分轨：background 会话恒自动跟跳重定向（S1 凭据门在
         * daemon 上是死代码）——后台会话自此只接零凭据请求（净荷轨，
         * 外部直链/免鉴权路径）；凭据请求走默认会话 dataTask（S1 门
         * live，`.part`+Range 面）。代管口径：凭据轨（server host 门控、
         * 注入会话凭据的请求）挂起后不由 daemon 代管，= P5a 前语义；
         * 净荷轨由 daemon 全量代管（挂起/杀进程续传面不变）。
         */
        single<DownloadTransport> {
            IosUrlSessionDownloadTransport(
                serverUrlProvider = get(),
                sessionCookies = get(),
                downloadToken = { get<KeyValueStore>().getString(KV_KEY_DOWNLOAD_TOKEN) },
                userAgent = iosUserAgent(),
                backgroundSessionIdentifier = IOS_BACKGROUND_DOWNLOAD_SESSION_ID,
                // §7.5 下载流量可达性记账（裸 NSURLSession 不经 ktor 插件链，
                // 自行回灌 noteContact/noteFailure——`ServerContactInterceptor`
                // 等价）；`() ->` 惰性槽防装配期环（reachability→ping→client 链）
                serverReachability = { get<ServerReachability>() },
            )
        }
        single<DownloadNetworkPort> { IosDownloadNetworkPort(get()) }
        single<DownloadLogger> { IosDownloadLogger() }

        /**
         * P5a 下载完成本地通知（UNUserNotificationCenter——android
         * `DownloadNotifier`/FGS 聚合通知的 iOS 收敛形态：只发批次完成沿一条，
         * tap→`PendingNavigation.ROUTE_DOWNLOADS`）。`start()` 由
         * `startIosKoin` 预热段拉起（delegate 须在启动窗口内挂接）。
         */
        single {
            IosDownloadNotifier(
                // F4：共享上游——与各 VM/Index 同一份订阅，不再独拉 dao.observeAll()
                rows = get<TrackDownloadManager>().downloads,
                scope = get(applicationScopeQualifier),
                clock = ::epochMillisNow,
            )
        }

        /**
         * 下载工件根：NSDocumentDirectory（iOS「filesDir」等价位）——D2
         * 定案即「仅 Documents/downloads 暴露 Files.app 供拷出」；db/prefs
         * 已迁 Application Support（`applicationSupportDirectoryPath`），
         * 本根故意留 Documents 不随迁。`NSURLIsExcludedFromBackupKey`
         * 打标收敛在 `PlatformFile.mkdirs()` 单侧（`downloads/` 与 `.tmp/`
         * 全覆盖，目录级标记对子树递归生效，幂等）：大体积媒体工件不进
         * iCloud/iTunes 备份。
         */
        single {
            DownloadLayout(PlatformFile(documentDirectoryPath())).apply {
                ensureDirs()
            }
        }
    }

/**
 * U5+ 各屏 ViewModel 装配——镜像 android `viewModelModule` 全 12 条。
 * `org.koin.core.module.dsl.viewModel` 为 koin-core-viewmodel common DSL
 * （iOS artifact 已在 classpath——koin-compose-viewmodel api 传递）；
 * `SavedStateHandle` 由 ViewModel 创建期 extras 注入参数链（`get()` 即取——
 * iOS 侧经 JetBrains navigation fork 的 NavBackStackEntry（SavedStateRegistryOwner
 * 跨端实现）供给，与 android nav-compose 同径）。
 */
val iosViewModelModule: Module =
    module {
        viewModel {
            DownloadsViewModel(
                downloadsManager = get(),
                settings = get(),
                trackRegistry = get(),
                playbackController = get(),
            )
        }
        viewModel {
            HistoryViewModel(
                playlistCache = get(),
                controller = get(),
                queueManager = get(),
                downloads = get(),
                settings = get(),
                json = get(),
                // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」写口
                sync = get(),
            )
        }
        viewModel {
            HomeViewModel(
                api = get(),
                playlistCache = get(),
                tombstones = get(),
                sync = get(),
                downloads = get(),
                controller = get(),
                music = get(),
                settings = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
            )
        }
        viewModel {
            LoginViewModel(
                api = get(),
                sessionManager = get(),
                json = get(),
                settings = get(),
                savedStateHandle = get(),
            )
        }
        viewModel {
            OnboardingViewModel(
                pingRepository = get(),
                settings = get(),
                api = get(),
                sessionManager = get(),
                cookieJar = get(),
                janitor = get(),
                json = get(),
            )
        }
        viewModel {
            PlayerViewModel(
                controller = get(),
                queueManager = get(),
                settings = get(),
                downloads = get(),
                serverUrlStore = get(),
                localCovers = get(),
                // 候选规格 B §E：菜单「添加到歌单」picker 数据源 + 写口（android viewModelModule 同条目）
                playlistCache = get(),
                sync = get(),
            )
        }
        viewModel {
            QueueViewModel(
                queueManager = get(),
                downloads = get(),
                serverUrlStore = get(),
                localCovers = get(),
                // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」picker 数据源 + 写口
                playlistCache = get(),
                sync = get(),
            )
        }
        viewModel {
            LyricsViewModel(
                controller = get(),
                lyrics = get(),
                serverUrlStore = get(),
                settings = get(),
                appScope = get(applicationScopeQualifier),
                localCovers = get(),
            )
        }
        // unlock-manual §6.4：换源面板 VM（android viewModelModule 同条目——
        // 宿主屏各持实例）
        viewModel {
            SourcePickerViewModel(
                unlock = get(),
                resolver = get(),
                controller = get(),
                serverUrlStore = get(),
                api = get(),   // D7 直绑远端解析只读口（/unlock/resolve-media）
            )
        }
        viewModel {
            PlaylistViewModel(
                savedStateHandle = get(),
                api = get(),
                music = get(),
                playlistCache = get(),
                sync = get(),
                downloads = get(),
                // download-refresh §5.1：检查音源更新扫描器（appScope 单例）
                refresher = get(),
                controller = get(),
                queueManager = get(),
                settings = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
            )
        }
        viewModel {
            SearchViewModel(
                music = get(),
                controller = get(),
                queueManager = get(),
                downloads = get(),
                settings = get(),
                // 候选规格 B §E：行 ⋮「添加到歌单」picker 数据源 + 写口（android viewModelModule 同条目）
                playlistCache = get(),
                sync = get(),
            )
        }
        viewModel {
            SettingsViewModel(
                settings = get(),
                api = get(),
                sessionManager = get(),
                pingRepository = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
                // themepack-A §5.5：iOS 导入通道已开——注入真 store
                // （iosDataModule 单件，android viewModelModule 同位接线）
                themePackStore = get(),
            )
        }
    }

/**
 * iOS DI 图入口——`MainViewController`/Swift 壳首调；幂等
 * （default context 已建即复用——koin 4.x `GlobalContext` 已移除，
 * 走 `KoinPlatformTools.defaultContext()`）。Phase-3 装配面 = 全量
 * app DI（六模块，与 android `MeowSyncApp.onCreate` 模块表对拍）。
 *
 * 启动期副作用逐条对位 android `MeowSyncApp.onCreate`：
 * - `koin.get<SessionCookieJar>()` → 本函数 `get<SessionCookieJar>()` 预热
 *   （只构造实例；ms_session 在启动门内恢复）；
 * - `koin.get<OkHttpClient>()` + coil `SingletonImageLoader` → 本函数
 *   `SingletonImageLoader.setSafe` 装 ktor3 fetcher（主 `HttpClient`
 *   回带 ms_session/UA/base 重写——§6.1 同口径）；
 * - `syncRepository.start()` 同调用；
 * - `playHistoryWriter.start()` 同调用（§12.1 collector 常驻——早于
 *   player attach 也安全，queueState/playback 是 QueueManager 自持 StateFlow）；
 * - `registerActivityLifecycleCallbacks` 0→1 沿 → `onForeground` →
 *   iOS 对位 `UIApplicationDidBecomeActiveNotification`（`onForeground`
 *   内部 >60s 节流去重，激活沿多发无害）；
 * - `ServerReachability` 看门狗起转：android 经 coil 取 client 间接
 *   触达（client 工厂内 `reachability = get()`）；iOS client 惰性记账
 *   lambda 不早取——显式 `get` 预热。
 */
fun startIosKoin(): Koin {
    KoinPlatformTools.defaultContext().getOrNull()?.let { return it }
    val koin = startKoin {
        modules(
            iosAppModule,
            iosDataModule,
            iosNetworkModule,
            iosPlaybackModule,
            iosDownloadModule,
            iosViewModelModule,
        )
    }.koin

    // n1：预热各步独立 runCatching（bootstrap 同款风格——单步装配/起跑
    // 异常只丢该步留痕，后续步骤照走，不拖垮整块预热面终身缺席）
    /** §6.2 预热实例；ms_session 在启动门内恢复。 */
    runCatching { koin.get<SessionCookieJar>() }
        .onFailure { iosNsLog("SessionCookieJar 预热失败：${it.message}") }
    /** 可达性看门狗起转（android 侧经 coil 取 OkHttpClient 间接触达） */
    runCatching { koin.get<ServerReachability>() }
        .onFailure { iosNsLog("ServerReachability 预热失败：${it.message}") }
    /**
     * P5a：下载完成通知 delegate 挂接 + dao 行流观察起转——须在启动窗口
     * （didFinishLaunching 期）完成挂接，否则冷启通知 tap 的
     * `didReceiveNotificationResponse` 会被系统丢弃。
     */
    runCatching { koin.get<IosDownloadNotifier>().start() }
        .onFailure { iosNsLog("IosDownloadNotifier 预热失败：${it.message}") }
    /** §3.6/§12.3 启动即首拉 + 网络恢复补拉（内部幂等） */
    val syncRepository = runCatching { koin.get<SyncRepository>() }
        .onFailure { iosNsLog("SyncRepository 预热失败：${it.message}") }
        .getOrNull()
    /** §12.1 本端播放历史写库回推 collector（内部幂等；只读 QueueManager StateFlow） */
    val playHistoryWriter = runCatching { koin.get<PlayHistoryWriter>() }
        .onFailure { iosNsLog("PlayHistoryWriter 预热失败：${it.message}") }
        .getOrNull()

    /** Coil 取图共享主 HttpClient（ms_session + UA + base 重写回带，§6.1） */
    runCatching {
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .components {
                    add(KtorNetworkFetcherFactory(httpClient = { koin.get<HttpClient>() }))
                }
                .build()
        }
    }.onFailure { iosNsLog("Coil ImageLoader 装配失败：${it.message}") }
    runCatching { syncRepository?.start() }
        .onFailure { iosNsLog("SyncRepository.start 失败：${it.message}") }
    // §12.1 播放历史上报 collector 常驻（android `MeowSyncApp.onCreate` 同位
    // 对拍——queueState/playback 是 QueueManager 自持 StateFlow，早于 player
    // attach 也安全）
    runCatching { playHistoryWriter?.start() }
        .onFailure { iosNsLog("PlayHistoryWriter.start 失败：${it.message}") }
    // S8 本地封面索引常驻（downloads 行流 → file:// URI 表；幂等 start）；
    // N-f：先于水合器起跑（与 android MeowSyncApp 同序对拍）——hydrator
    // 的本地封面候选须命中已建索引
    runCatching { koin.get<DownloadedCoverIndex>().start() }
        .onFailure { iosNsLog("DownloadedCoverIndex.start 失败：${it.message}") }
    // §12.9 在播曲封面水合 collector 常驻（幂等 start；android MeowSyncApp 对拍）
    runCatching { koin.get<PlayingTrackCoverHydrator>().start() }
        .onFailure { iosNsLog("PlayingTrackCoverHydrator.start 失败：${it.message}") }
    // §12.3 回前台补拉：激活沿 → onForeground（内部节流去重）；observer
    // 常驻 app 生命周期（与 Koin 同寿，无需 remove）
    NSNotificationCenter.defaultCenter.addObserverForName(
        UIApplicationDidBecomeActiveNotification,
        null,
        null,
    ) { runCatching { koin.get<SyncRepository>().onForeground() } }
    return koin
}

// ── 内部 ──

/** `KeyValueStore` 侧 download_token 键（SettingsRepository.SP_KEY_DOWNLOAD_TOKEN 同字面值） */
private const val KV_KEY_DOWNLOAD_TOKEN = "download_token"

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
        onHttpError = { status, _ -> iosNsLog("HTTP $status") },
        // 可达性记账（= android reachability 参数等价）——惰性 `get` 防装配期环
        onServerContact = { host, port -> get<ServerReachability>().noteContact(host, port) },
        onServerFailure = { get<ServerReachability>().noteFailure() },
    )

private fun iosUserAgent(): String {
    val version = NSBundle.mainBundle
        .objectForInfoDictionaryKey("CFBundleShortVersionString") as? String
        ?: "0.1.0"
    return "MeowSync-iOS/$version (iOS ${UIDevice.currentDevice.systemVersion})"
}
