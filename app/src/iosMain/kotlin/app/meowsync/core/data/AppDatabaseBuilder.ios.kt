package app.meowsync.core.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * iOS actual：`NSDocumentDirectory/meowsync.db` + `BundledSQLiteDriver`——
 * 照 S4 spike（`spikes/di-db/probe` DiGraph）已跑通的 Room KMP 装配：
 * 无 Context/`instantiateImpl` 显参，`@ConstructedBy` 生成物回接实例化。
 */
internal actual fun appDatabaseBuilder(context: Any?): RoomDatabase.Builder<AppDatabase> =
    Room.databaseBuilder<AppDatabase>(
        name = "${documentDirectoryPath()}/${AppDatabase.NAME}",
    )
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
