package io.github.aimkiray.meowsync.di

import android.content.Context
import android.content.SharedPreferences
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.module

/** 应用级协程作用域限定符（§3.6 QueueManager/SyncRepository 启动用）——原 @ApplicationScope 的 Koin named 等价 */
val applicationScopeQualifier = named("ApplicationScope")

/** §5 全局装配：Json / 平台 KV 载体 / ApplicationScope */
val appModule =
    module {
        /** §5 全局统一 Json 配置（单一实例） */
        single<Json> { JsonUtil.json }

        /** 同步读持久化载体：CookieJar/ServerUrlStore/DownloadTokenStore 共用（§6.2 CookieJar 同步接口所限） */
        single<SharedPreferences> {
            androidContext().getSharedPreferences("meowsync_prefs", Context.MODE_PRIVATE)
        }

        single<CoroutineScope>(applicationScopeQualifier) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default)
        }
    }
