package io.github.aimkiray.meowsync.core.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * Android actual：`context.applicationContext` + `Room.databaseBuilder`
 *（dbname 与迁移链不变——迁移链由 `buildAppDatabase` 注册，同对象同序）。
 *
 * 驱动钉 `BundledSQLiteDriver`（与 iOS 同栈的 bundled SQLite，KMP 口径一致），
 * 不再走 framework `SupportSQLiteOpenHelper`/`SQLiteConnectionPool`——
 * 实证缺陷：framework 连接池在启动并发负载下 waiter 队列永久饥饿
 *（logcat："unable to grant a connection … 0 active, 1 idle, 1 available"），
 * 全部 suspend DAO 写（下载域 delete/pause/resume/retry/enqueue）静默挂死；
 * 切 bundled 驱动绕开该池后真机验证写操作立即生效。
 * `setQueryCoroutineContext(Dispatchers.IO)` 指定 suspend DAO/flow 查询的
 * 执行上下文（bundled 驱动下 Room 要求的调度面，IO 线程承载阻塞调用）。
 */
internal actual fun appDatabaseBuilder(context: Any?): RoomDatabase.Builder<AppDatabase> {
    val appContext = (context as? Context)?.applicationContext
        ?: error("appDatabaseBuilder 需要 android Context")
    return Room.databaseBuilder(appContext, AppDatabase::class.java, AppDatabase.NAME)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
}
