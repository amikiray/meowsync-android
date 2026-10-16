package io.github.aimkiray.meowsync.core.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * iOS actual：`NSApplicationSupportDirectory/meowsync.db` + `BundledSQLiteDriver`——
 * 照 S4 spike（`spikes/di-db/probe` DiGraph）已跑通的 Room KMP 装配：
 * 无 Context/`instantiateImpl` 显参，`@ConstructedBy` 生成物回接实例化。
 *
 * 存储根 = Files.app 可见性隔离（Phase-4 D2）：`UIFileSharingEnabled`
 * 开共享后 NSDocumentDirectory 整棵在 Files.app 暴露，db 留 Documents
 * 会被用户删/拷——Room 静默重建空库 = 歌单/队列/下载行全丢 + 下载
 * 工件孤儿泄漏，故迁不可见的 Application Support（根目录由
 * [applicationSupportDirectoryPath] 预建）。存量不迁移，dev 期重置即可。
 */
internal actual fun appDatabaseBuilder(context: Any?): RoomDatabase.Builder<AppDatabase> =
    Room.databaseBuilder<AppDatabase>(
        name = "${applicationSupportDirectoryPath()}/${AppDatabase.NAME}",
    )
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
