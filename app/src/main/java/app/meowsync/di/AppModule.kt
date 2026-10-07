package app.meowsync.di

import android.content.Context
import android.content.SharedPreferences
import app.meowsync.core.util.JsonUtil
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json

/** 应用级协程作用域限定符（§3.6 QueueManager/SyncRepository 启动用） */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /** §5 全局统一 Json 配置（单一实例） */
    @Provides
    @Singleton
    fun json(): Json = JsonUtil.json

    /** 同步读持久化载体：CookieJar/ServerUrlStore/DownloadTokenStore 共用（§6.2 CookieJar 同步接口所限） */
    @Provides
    @Singleton
    fun sharedPreferences(@ApplicationContext context: Context): SharedPreferences =
        context.getSharedPreferences("meowsync_prefs", Context.MODE_PRIVATE)

    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
