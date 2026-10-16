package io.github.aimkiray.meowsync

import android.app.Activity
import android.app.Application
import android.os.Bundle
import io.github.aimkiray.meowsync.core.data.PlayHistoryWriter
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.playback.PlayingTrackCoverHydrator
import io.github.aimkiray.meowsync.di.appModule
import io.github.aimkiray.meowsync.di.databaseModule
import io.github.aimkiray.meowsync.di.downloadModule
import io.github.aimkiray.meowsync.di.networkModule
import io.github.aimkiray.meowsync.di.playbackModule
import io.github.aimkiray.meowsync.di.viewModelModule
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class MeowSyncApp : Application() {

    /** started activity 计数——0→1 沿即「回前台」事件（不引 lifecycle-process） */
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        // T5 DI 换血：Hilt→Koin——模块装配与单例拓扑等价（di/*Module.kt 逐条对拍）
        val koin = startKoin {
            androidContext(this@MeowSyncApp)
            modules(
                appModule,
                databaseModule,
                networkModule,
                playbackModule,
                downloadModule,
                viewModelModule,
            )
        }.koin

        // 注入期副作用保持原 @Inject 字段语义（单例实例化顺序不变）：
        /** 触发即完成 §6.2 预热加载（init 从持久层回填 ms_session） */
        koin.get<SessionCookieJar>()
        /** Coil 取图共享同一 OkHttpClient（Cookie+UA 回带，§6.1） */
        val okHttpClient = koin.get<OkHttpClient>()
        /** §3.6/§12.3 启动即首拉 + 网络恢复补拉（内部幂等） */
        val syncRepository = koin.get<SyncRepository>()
        /** §12.1 本端播放历史写库回推 collector（内部幂等；只读 QueueManager StateFlow） */
        val playHistoryWriter = koin.get<PlayHistoryWriter>()

        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
                }
                .build()
        }
        syncRepository.start()
        // §12.1 播放历史上报 collector 常驻（早于 service attach 也安全——
        // queueState/playback 是 QueueManager 自持 StateFlow）
        playHistoryWriter.start()
        // S8 本地封面索引常驻（downloads 行流 → file:// URI 表；幂等 start）；
        // N-f：先于水合器起跑——hydrator 的本地封面候选须命中已建索引
        koin.get<DownloadedCoverIndex>().start()
        // §12.9 在播曲封面水合 collector 常驻（幂等 start）
        koin.get<PlayingTrackCoverHydrator>().start()
        // §12.3 回前台补拉：started 计数 0→1 沿调 onForeground（内部 >60s 节流，
        // 冷启动首 activity 也走此口——与 start() 首拉由 lastPullTry 闸去重）
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (++startedActivities == 1) syncRepository.onForeground()
            }

            override fun onActivityStopped(activity: Activity) {
                if (startedActivities > 0) startedActivities--
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        // QueueManager 无需 app 级启动：快照写跑在注入的 @ApplicationScope，
        // 播放器挂接由 MeowSyncPlaybackService 生命周期驱动（§8.1）。
    }
}
