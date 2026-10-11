package meow.meowsync.didb

/**
 * cookie 同步读语义的接口面：
 * `load()` 是**非 suspend、无回调**的同步函数——请求构造路径（cookieHeader）
 * 在同一线程内直接拿到值，不引入任何异步边。这是验收点③的形状：
 * 「Keychain/NSUserDefaults 的读取是同步 API，不得把异步引入请求构造路径」。
 */
interface SessionStore {
    /** 实现名标签（避免依赖 ::class.simpleName——Native 反射面不稳定）。 */
    val storeName: String

    /** 同步读：调用线程内立即返回已存值；无存值返回 null。 */
    fun load(): String?

    /** 同步写：null 即清除。 */
    fun save(value: String?)
}

/** Koin 注入用默认实现（NSUserDefaults）——appleMain actual 提供。 */
expect fun createSessionStore(): SessionStore

/** 取证用全量实现清单（NSUserDefaults + Keychain 各自回环实测）。 */
expect fun platformSessionStores(): List<Pair<String, SessionStore>>

/** 消费点：把凭据同步注入请求构造路径——返回值即 Cookie 头原文。 */
interface ApiHeaders {
    fun cookieHeader(): String?
}

class CookieApiHeaders(private val store: SessionStore) : ApiHeaders {
    override fun cookieHeader(): String? {
        // 同步函数体内直取——本行即「请求构造路径」，全程无 suspend/回调
        val v = store.load() ?: return null
        return "ms_session=$v"
    }
}

/** 仓储接口→Room 实现：DAO 调用为 suspend（DB IO），与同步 cookie 读互不干扰。 */
interface PlaylistRepository {
    suspend fun put(entity: SyncedPlaylistEntity)
    suspend fun byId(id: String): SyncedPlaylistEntity?
    suspend fun aliveCount(): Int
}

class RoomPlaylistRepository(private val db: AppDatabase) : PlaylistRepository {
    override suspend fun put(entity: SyncedPlaylistEntity) {
        db.syncedPlaylistDao().upsert(entity)
    }

    override suspend fun byId(id: String): SyncedPlaylistEntity? =
        db.syncedPlaylistDao().byId(id)

    override suspend fun aliveCount(): Int = db.syncedPlaylistDao().alive().size
}

/** scope 语义验证件：一个 scope 实例一份，关闭即弃——挂靠 singleton repo。 */
class SyncRoundContext(val repo: PlaylistRepository) {
    val tag: String = "SyncRoundContext#${++counter}"

    companion object {
        private var counter = 0
    }
}
