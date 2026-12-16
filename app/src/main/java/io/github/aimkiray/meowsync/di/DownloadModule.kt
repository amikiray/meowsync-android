package io.github.aimkiray.meowsync.di

import io.github.aimkiray.meowsync.core.download.ConnectivityDownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.ConnectivityManagerChangeSignal
import io.github.aimkiray.meowsync.core.download.ContextDownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.download.DownloadNetworkPort
import io.github.aimkiray.meowsync.core.download.DownloadNotifier
import io.github.aimkiray.meowsync.core.download.DownloadServiceController
import io.github.aimkiray.meowsync.core.download.DownloadTransport
import io.github.aimkiray.meowsync.core.download.DownloadWakeLock
import io.github.aimkiray.meowsync.core.download.LogDownloadLogger
import io.github.aimkiray.meowsync.core.download.NetworkChangeSignal
import io.github.aimkiray.meowsync.core.download.OkHttpDownloadTransport
import io.github.aimkiray.meowsync.core.download.OkHttpDownloader
import io.github.aimkiray.meowsync.core.download.PowerManagerDownloadWakeLock
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.bind
import org.koin.dsl.module

/** Android 下载层宿主端口装配（引擎 TrackDownloadManager / Scanner / CoverIndex / PlanResolver 已收口至 commonCoreModule） */
val downloadModule =
    module {
        single { ContextDownloadServiceController(androidContext()) } bind DownloadServiceController::class
        single { ConnectivityManagerChangeSignal(androidContext()) } bind NetworkChangeSignal::class
        single { PowerManagerDownloadWakeLock(androidContext()) } bind DownloadWakeLock::class
        single { OkHttpDownloadTransport(get()) } bind DownloadTransport::class
        single { ConnectivityDownloadNetworkPort(get()) } bind DownloadNetworkPort::class
        single { LogDownloadLogger() } bind DownloadLogger::class
        single { DownloadLayout(androidContext().filesDir) }
        single { DownloadNotifier(androidContext()) }
        factory { OkHttpDownloader(get()) }
    }
