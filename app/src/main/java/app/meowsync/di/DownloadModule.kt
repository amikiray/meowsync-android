package app.meowsync.di

import android.content.Context
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.download.ApiDownloadPlanResolver
import app.meowsync.core.download.ConnectivityDownloadNetworkPort
import app.meowsync.core.download.ConnectivityManagerChangeSignal
import app.meowsync.core.download.ContextDownloadServiceController
import app.meowsync.core.download.DownloadLayout
import app.meowsync.core.download.DownloadLogger
import app.meowsync.core.download.DownloadNetworkPort
import app.meowsync.core.download.DownloadPlanResolver
import app.meowsync.core.download.DownloadServiceController
import app.meowsync.core.download.DownloadTransport
import app.meowsync.core.download.DownloadWakeLock
import app.meowsync.core.download.LogDownloadLogger
import app.meowsync.core.download.NetworkChangeSignal
import app.meowsync.core.download.OkHttpDownloadTransport
import app.meowsync.core.download.PowerManagerDownloadWakeLock
import app.meowsync.core.download.TrackDownloadManager
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** §17.4 U4 下载层装配 */
@Module
@InstallIn(SingletonComponent::class)
interface DownloadModule {

    /** §7.3 `LocalFileLocator` 由 `TrackDownloadManager` 实现（§11.2） */
    @Binds
    @Singleton
    fun bindLocalFileLocator(impl: TrackDownloadManager): LocalFileLocator

    @Binds
    @Singleton
    fun bindDownloadPlanResolver(impl: ApiDownloadPlanResolver): DownloadPlanResolver

    @Binds
    @Singleton
    fun bindDownloadServiceController(
        impl: ContextDownloadServiceController,
    ): DownloadServiceController

    @Binds
    @Singleton
    fun bindNetworkChangeSignal(
        impl: ConnectivityManagerChangeSignal,
    ): NetworkChangeSignal

    @Binds
    @Singleton
    fun bindDownloadWakeLock(
        impl: PowerManagerDownloadWakeLock,
    ): DownloadWakeLock

    /** T4：`DownloadTransport` 由 `OkHttpDownloader` 薄包实现（common 引擎只依赖口） */
    @Binds
    @Singleton
    fun bindDownloadTransport(impl: OkHttpDownloadTransport): DownloadTransport

    /** T4：`DownloadNetworkPort` 由 `ConnectivityObserver` 薄包实现 */
    @Binds
    @Singleton
    fun bindDownloadNetworkPort(
        impl: ConnectivityDownloadNetworkPort,
    ): DownloadNetworkPort

    /** T4：`DownloadLogger` 由 `android.util.Log` 薄包实现 */
    @Binds
    @Singleton
    fun bindDownloadLogger(impl: LogDownloadLogger): DownloadLogger

    companion object {
        /** §11.3 工件根：`filesDir/downloads`（内部目录，无需运行时权限） */
        @Provides
        @Singleton
        @JvmStatic
        fun downloadLayout(@ApplicationContext context: Context): DownloadLayout =
            DownloadLayout(context.filesDir)

        /**
         * T4：`TrackDownloadManager` 已平移 commonMain（无 @Inject 构造）——
         * 显式 @Provides 装配；workerDispatcher=Dispatchers.IO、
         * clock=System::currentTimeMillis 对齐搬迁前 @Inject 副构造口径。
         */
        @Provides
        @Singleton
        @JvmStatic
        fun trackDownloadManager(
            dao: DownloadDao,
            transport: DownloadTransport,
            planResolver: DownloadPlanResolver,
            layout: DownloadLayout,
            settings: SettingsRepository,
            connectivity: DownloadNetworkPort,
            serviceController: DownloadServiceController,
            networkSignal: NetworkChangeSignal,
            wakeLock: DownloadWakeLock,
            logger: DownloadLogger,
            @ApplicationScope scope: CoroutineScope,
        ): TrackDownloadManager = TrackDownloadManager(
            dao = dao,
            transport = transport,
            planResolver = planResolver,
            layout = layout,
            settings = settings,
            connectivity = connectivity,
            serviceController = serviceController,
            networkSignal = networkSignal,
            scope = scope,
            workerDispatcher = Dispatchers.IO,
            clock = System::currentTimeMillis,
            wakeLock = wakeLock,
            logger = logger,
        )
    }
}
