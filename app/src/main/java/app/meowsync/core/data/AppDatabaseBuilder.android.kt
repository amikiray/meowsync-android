package app.meowsync.core.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Android actual：`context.applicationContext` + `Room.databaseBuilder`——
 * 与原 `DatabaseModule.appDatabase` 的 builder 配置逐字一致（dbname/框架
 * SQLite 驱动默认不变；迁移链由 `buildAppDatabase` 注册，同对象同序）。
 */
internal actual fun appDatabaseBuilder(context: Any?): RoomDatabase.Builder<AppDatabase> {
    val appContext = (context as? Context)?.applicationContext
        ?: error("appDatabaseBuilder 需要 android Context")
    return Room.databaseBuilder(appContext, AppDatabase::class.java, AppDatabase.NAME)
}
