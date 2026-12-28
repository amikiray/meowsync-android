package io.github.aimkiray.meowsync

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.util.AppForegroundState
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import io.github.aimkiray.meowsync.di.appModule
import io.github.aimkiray.meowsync.di.applicationScopeQualifier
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingBackgroundRunnable: Runnable? = null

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
        val foregroundState = koin.get<AppForegroundState>()

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                pendingBackgroundRunnable?.let {
                    mainHandler.removeCallbacks(it)
                    pendingBackgroundRunnable = null
                }
                if (++startedActivities == 1) {
                    val wasForeground = foregroundState.isForeground.value
                    foregroundState.setForeground(true)
                    if (!wasForeground) syncRepository?.onForeground()
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (startedActivities > 0 && --startedActivities == 0) {
                    // 700ms 延迟确认后台态（对齐 ProcessLifecycleOwner 口径）：避免屏幕旋转或
                    // NavTrampolineActivity 跳转瞬间的短暂 1→0→1 抖动，同时不依赖 isChangingConfigurations
                    // 导致永远滞留前台态。
                    pendingBackgroundRunnable?.let { mainHandler.removeCallbacks(it) }
                    val runnable = Runnable {
                        pendingBackgroundRunnable = null
                        if (startedActivities != 0) return@Runnable
                        foregroundState.setForeground(false)
                        // Persist current playback position once on background entry when playing so
                        // we don't need periodic background position snapshots.
                        runCatching {
                            val scope = koin.get<CoroutineScope>(applicationScopeQualifier)
                            val qm = koin.get<QueueManager>()
                            scope.launch(Dispatchers.Main.immediate) {
                                if (qm.queueState.value.current != null && qm.playback.value.isPlaying) {
                                    qm.persistSnapshot()
                                }
                            }
                        }
                    }
                    pendingBackgroundRunnable = runnable
                    mainHandler.postDelayed(runnable, BACKGROUND_DEBOUNCE_MS)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private companion object {
        private const val BACKGROUND_DEBOUNCE_MS = 700L
    }
}
