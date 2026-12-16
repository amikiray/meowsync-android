package io.github.aimkiray.meowsync.di

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.github.aimkiray.meowsync.core.data.AppDatabase
import io.github.aimkiray.meowsync.core.data.ConnectivityManagerObserver
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.buildAppDatabase
import io.github.aimkiray.meowsync.core.data.createSettingsDataStore
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.themepack.themePacksRoot
import io.github.aimkiray.meowsync.core.themepack.themePacksScratch
import okio.FileSystem
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.bind
import org.koin.dsl.module

/** Android 持久化与连通性宿主装配（公共 DAO / Sync / Cache / Janitor 已收口至 commonCoreModule） */
val databaseModule =
    module {
        single<AppDatabase> { buildAppDatabase(androidContext().applicationContext) }

        single<DataStore<Preferences>> {
            createSettingsDataStore(androidContext().applicationContext)
        }

        single<KeyValueStore> { KeyValueStore(get()) }

        single { SettingsRepository(get<DataStore<Preferences>>(), get<KeyValueStore>()) }

        single {
            ThemePackStore(
                FileSystem.SYSTEM,
                themePacksRoot(androidContext()),
                themePacksScratch(androidContext()),
            )
        }

        single { ConnectivityManagerObserver(androidContext()) } bind ConnectivityObserver::class
    }
