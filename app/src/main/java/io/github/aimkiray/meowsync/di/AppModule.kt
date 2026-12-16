package io.github.aimkiray.meowsync.di

import android.content.Context
import android.content.SharedPreferences
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

/** Android 平台级全局装配（公共 Json / ApplicationScope 已收口至 commonCoreModule） */
val appModule =
    module {
        /** 同步读持久化载体：CookieJar/ServerUrlStore/DownloadTokenStore 共用 */
        single<SharedPreferences> {
            androidContext().getSharedPreferences("meowsync_prefs", Context.MODE_PRIVATE)
        }
    }
