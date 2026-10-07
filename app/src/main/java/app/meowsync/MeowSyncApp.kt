package app.meowsync

import android.app.Application
import app.meowsync.core.network.SessionCookieJar
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import okhttp3.OkHttpClient

@HiltAndroidApp
class MeowSyncApp : Application() {

    /** 触发即完成 §6.2 预热加载（init 从持久层回填 ms_session） */
    @Inject lateinit var sessionCookieJar: SessionCookieJar

    /** Coil 取图共享同一 OkHttpClient（Cookie+UA 回带，§6.1） */
    @Inject lateinit var okHttpClient: OkHttpClient

    override fun onCreate() {
        super.onCreate()
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
                }
                .build()
        }
        // TODO(U3/U2): QueueManager 与 SyncRepository 的 applicationScope 启动（§3.6）
    }
}
