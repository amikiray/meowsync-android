package io.github.aimkiray.meowsync

import android.app.Activity
import android.app.Application
import android.os.Bundle
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import io.github.aimkiray.meowsync.di.appModule
import io.github.aimkiray.meowsync.di.commonCoreModule
import io.github.aimkiray.meowsync.di.commonViewModelModule
import io.github.aimkiray.meowsync.di.databaseModule
import io.github.aimkiray.meowsync.di.downloadModule
import io.github.aimkiray.meowsync.di.networkModule
import io.github.aimkiray.meowsync.di.playbackModule
import io.github.aimkiray.meowsync.di.warmUpCommonRuntime
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class MeowSyncApp : Application() {

    /** started activity 计数——0→1 沿即「回前台」事件（不引 lifecycle-process） */
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        val koin = startKoin {
            androidContext(this@MeowSyncApp)
            modules(
                commonCoreModule,
                appModule,
                databaseModule,
                networkModule,
                playbackModule,
                downloadModule,
                commonViewModelModule,
            )
        }.koin

        val okHttpClient = koin.get<OkHttpClient>()
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
                }
                .build()
        }
        val syncRepository = warmUpCommonRuntime(koin) { step, err ->
            platformLogWarn("MeowSyncApp", "$step 预热失败", err)
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (++startedActivities == 1) syncRepository?.onForeground()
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
    }
}
