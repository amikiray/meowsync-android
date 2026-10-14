package app.meowsync.di

import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.download.ApiDownloadPlanResolver
import app.meowsync.core.download.ConnectivityDownloadNetworkPort
import app.meowsync.core.download.ConnectivityManagerChangeSignal
import app.meowsync.core.download.ContextDownloadServiceController
import app.meowsync.core.download.DownloadedCoverIndex
import app.meowsync.core.download.DownloadLayout
import app.meowsync.core.download.DownloadLogger
import app.meowsync.core.download.DownloadNetworkPort
import app.meowsync.core.download.DownloadNotifier
import app.meowsync.core.download.DownloadPlanResolver
import app.meowsync.core.download.DownloadServiceController
import app.meowsync.core.download.DownloadTransport
import app.meowsync.core.download.DownloadWakeLock
import app.meowsync.core.download.LogDownloadLogger
import app.meowsync.core.download.NetworkChangeSignal
import app.meowsync.core.download.OkHttpDownloadTransport
import app.meowsync.core.download.OkHttpDownloader
import app.meowsync.core.download.PowerManagerDownloadWakeLock
import app.meowsync.core.download.TrackDownloadManager
import kotlinx.coroutines.Dispatchers
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.bind
import org.koin.dsl.module

/** §17.4 U4 下载层装配（T5 Koin 化：原 @Binds 接口绑定以 `single{}bind` 对位，scope 不变） */
val downloadModule =
    module {
        /**
         * T4：`TrackDownloadManager` 已平移 commonMain（无 @Inject 构造）——
         * 显式装配；workerDispatcher=Dispatchers.IO、
         * clock=System::currentTimeMillis 对齐搬迁前 @Inject 副构造口径。
         * §7.3 `LocalFileLocator` 由 `TrackDownloadManager` 实现（§11.2）→ bind。
         */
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
                workerDispatcher = Dispatchers.IO,
                clock = System::currentTimeMillis,
                wakeLock = get(),
                logger = get(),
            )
        } bind LocalFileLocator::class

        /**
         * S8 本地封面索引（trackId → `file://` 同步读表）——MediaItemMapper/
         * trackCoverUrls/PlayingTrackCoverHydrator 的同步消费面桥接挂起型
         * `LocalFileLocator.coverFile`；`start()` 归 `MeowSyncApp.onCreate`。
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

        single { ApiDownloadPlanResolver(get(), get(), get(), get(), get(), get()) } bind DownloadPlanResolver::class
        single { ContextDownloadServiceController(androidContext()) } bind DownloadServiceController::class
        single { ConnectivityManagerChangeSignal(androidContext()) } bind NetworkChangeSignal::class
        single { PowerManagerDownloadWakeLock(androidContext()) } bind DownloadWakeLock::class

        /** T4：`DownloadTransport` 由 `OkHttpDownloader` 薄包实现（common 引擎只依赖口） */
        single { OkHttpDownloadTransport(get()) } bind DownloadTransport::class

        /** T4：`DownloadNetworkPort` 由 `ConnectivityObserver` 薄包实现 */
        single { ConnectivityDownloadNetworkPort(get()) } bind DownloadNetworkPort::class

        /** T4：`DownloadLogger` 由 `android.util.Log` 薄包实现 */
        single { LogDownloadLogger() } bind DownloadLogger::class

        /** §11.3 工件根：`filesDir/downloads`（内部目录，无需运行时权限） */
        single { DownloadLayout(androidContext().filesDir) }

        /** §11.2 下载聚合通知（channel `meowsync_downloads`） */
        single { DownloadNotifier(androidContext()) }

        // 原 unscoped @Inject → factory（OkHttpDownloadTransport 上游；streamClient 每实例派生）
        factory { OkHttpDownloader(get()) }
    }
