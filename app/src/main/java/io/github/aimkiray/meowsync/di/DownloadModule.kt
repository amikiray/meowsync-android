package io.github.aimkiray.meowsync.di

import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.download.ApiDownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.ConnectivityDownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.ConnectivityManagerChangeSignal
import io.github.aimkiray.meowsync.core.download.ContextDownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.download.DownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.DownloadNotifier
import io.github.aimkiray.meowsync.core.download.DownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.core.download.DownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadTransport
import io.github.aimkiray.meowsync.core.download.DownloadWakeLock
import io.github.aimkiray.meowsync.core.download.LogDownloadLogger
import io.github.aimkiray.meowsync.core.download.NetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.OkHttpDownloadTransport
import io.github.aimkiray.meowsync.core.download.OkHttpDownloader
import io.github.aimkiray.meowsync.core.download.PowerManagerDownloadWakeLock
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.unlock.UnlockRepository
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
                readyCredentialGeneration = get<SessionCookies>().readyCredentialGeneration,
                wakeLock = get(),
                logger = get(),
                // 工件 404 自愈重 plan 的探测逐出钩（local-file-shortcut；
                // playbackModule 注册的同一单例）
                artifactProber = get(),
                // source-switch §3.2：手选绑定/解绑写事件 → COMPLETED/RUNNING
                // 行联动重下（playbackModule 注册的同一 UnlockRepository 单例；
                // Bound/Cleared 双写成功才发射）
                bindingEvents = get<UnlockRepository>().bindingEvents,
                ioDispatcher = Dispatchers.IO,
            )
        } bind LocalFileLocator::class

        /**
         * download-refresh §5.1：歌单「检查音源更新」扫描器——applicationScope
         * 单例（离页/屏销毁续跑；全局单飞防限流桶互踩）。`probe` 窄口由
         * `UnlockRepository`（playbackModule 注册）实现；`intervalMs` 缺省
         * 2.5s≈24/min。
         */
        single {
            DownloadRefreshScanner(
                probe = get<UnlockRepository>(),
                downloads = get(),
                scope = get(applicationScopeQualifier),
                clock = System::currentTimeMillis,
                logger = get(),
            )
        }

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

        // P1：上提 commonMain 单源（qq/lyric 改经 `MeowSyncApi.neteaseApi`
        // 代理通道，裸 OkHttp 直调退役；下载侧以 exemptUiRequestTimeout 豁免
        // §6.4b 20s UI 直等档，复原基线无总时限口径）——ctor 不再要 OkHttpClient
        // 末位 prober：local-file-shortcut 服务端工件探测闸（playbackModule
        // 注册的同一单例——DOWNLOAD_STRICT 腿）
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
