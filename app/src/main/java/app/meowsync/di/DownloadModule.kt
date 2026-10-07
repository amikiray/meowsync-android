package app.meowsync.di

import android.content.Context
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.download.ApiDownloadPlanResolver
import app.meowsync.core.download.ConnectivityManagerChangeSignal
import app.meowsync.core.download.ContextDownloadServiceController
import app.meowsync.core.download.DownloadLayout
import app.meowsync.core.download.DownloadPlanResolver
import app.meowsync.core.download.DownloadServiceController
import app.meowsync.core.download.DownloadWakeLock
import app.meowsync.core.download.NetworkChangeSignal
import app.meowsync.core.download.PowerManagerDownloadWakeLock
import app.meowsync.core.download.TrackDownloadManager
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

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

    companion object {
        /** §11.3 工件根：`filesDir/downloads`（内部目录，无需运行时权限） */
        @Provides
        @Singleton
        @JvmStatic
        fun downloadLayout(@ApplicationContext context: Context): DownloadLayout =
            DownloadLayout(context.filesDir)
    }
}
