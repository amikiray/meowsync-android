package app.meowsync.core.data

import app.meowsync.core.model.RejectedItem
import app.meowsync.core.model.SyncChange
import app.meowsync.core.model.SyncItem
import app.meowsync.core.model.SyncPullResponse
import app.meowsync.core.model.SyncPushRequest
import app.meowsync.core.network.ApiException
import app.meowsync.di.ApplicationScope
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

/**
 * §4.11/§5.6 push 响应的**实线**模型。
 *
 * ⚠ 契约核查（与规格偏差，已上报）：服务端实际回包
 * `applied` 是 key 字符串数组（`["playlist:x"]`），`conflicts` 是
 * `{key, item:{key,value,updatedAt,deleted,seq}}` 嵌套形——与 §5.6 声明的
 * `List<SyncItem>` 平铺形态不符（U1 `SyncPushResponse` 在真实 wire 上会
 * 反序列化失败）。本仓库侧做兼容归一：两种形态都吃得下。
 * 参照 Web `sync.js`：conflicts 采纳一律以外层 `key` 为准铺平 item。
 */
@Serializable
data class SyncPushWireResponse(
    val code: Int,
    val applied: List<JsonElement> = emptyList(),
    val conflicts: List<JsonElement> = emptyList(),
    val rejected: List<RejectedItem> = emptyList(),
)

/** sync 拉/推的 wire 面（与 MeowSyncApi 同端点，push 回包用实线形态模型） */
interface SyncWireApi {
    @GET("/sync/pull")
    suspend fun pull(@Query("since") since: Long): SyncPullResponse

    @POST("/sync/push")
    suspend fun push(@Body body: SyncPushRequest): SyncPushWireResponse
}

object SyncWire {
    /** applied 归一：实线串数组 / 规格行形态（{key,...}）都提取 key */
    fun appliedKeys(applied: List<JsonElement>): List<String> =
        applied.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull
                is JsonObject -> (el["key"] as? JsonPrimitive)?.contentOrNull
                else -> null
            }
        }

    /**
     * conflicts 归一为 SyncItem：实线 `{key, item:{…}}` 嵌套 → 内层 item
     * 以外层 key 为准铺平；规格平铺行形态（无 item 字段）→ 整对象 decode。
     */
    fun conflictItems(conflicts: List<JsonElement>, json: Json): List<SyncItem> =
        conflicts.mapNotNull { el ->
            val outer = el as? JsonObject ?: return@mapNotNull null
            val outerKey = (outer["key"] as? JsonPrimitive)?.contentOrNull
            val inner = outer["item"] as? JsonObject
            when {
                inner != null -> runCatching {
                    json.decodeFromJsonElement<SyncItem>(inner)
                }.getOrNull()?.let { item ->
                    if (outerKey != null) item.copy(key = outerKey) else item
                }
                else -> runCatching {
                    json.decodeFromJsonElement<SyncItem>(outer)
                }.getOrNull()
            }
        }
}

/**
 * §12 `SyncRepository`：seq 分页拉取 + 最小集推送（`playlist:<id>` 墓碑 +
 * `lib:index`——**无 doc: push 路径**，§12.1 硬边界）。
 *
 * 拉取（§12.2）：`since` 持久水位线（服务端 seq 域，只进不出）；`hasMore`
 * 以页内最大 seq 续拉；`reset=true`（水位越顶自愈）清三张同步表后按全量
 * 应用；零进展页断连防空转；`serverTime` 不回喂。
 * 推送（§12.3）：未推墓碑 + dirty `lib:index`；`conflicts` 采纳服务端现值；
 * `applied` 标墓碑已推/清 lib 脏；`rejected` 记日志不静默重试。
 * 触发（§12.3）：`start()` 启动一次 + 网络恢复回调；`onForeground()`
 * >60s 补拉；`deleteSyncedPlaylist` 后防抖 1.5s 汇聚；失败指数退避 2s→60s。
 */
@Singleton
class SyncRepository @Inject constructor(
    private val wire: SyncWireApi,
    private val store: SyncStore,
    private val applier: SyncApplier,
    private val json: Json,
    private val connectivity: ConnectivityObserver,
    @param:ApplicationScope private val appScope: CoroutineScope,
) {
    private val syncMutex = Mutex()
    private val started = AtomicBoolean(false)
    private var pushJob: Job? = null
    private var pullRetryJob: Job? = null
    @Volatile private var lastPullTry = 0L

    /** 测试钩子：时钟 / 防抖窗 / 退避底数可替换；日志收集可断言 */
    internal var clock: () -> Long = System::currentTimeMillis
    internal var pushDebounceMs: Long = DEBOUNCE_MS
    internal var retryBaseMs: Long = RETRY_BASE_MS
    internal var pullRetryMs: Long = PULL_RETRY_MS
    internal var foregroundPullMs: Long = FOREGROUND_PULL_MS
    internal var log: (String) -> Unit = {}

    /** §3.6 应用启动挂接（MeowSyncApp.onCreate 调用）：首拉 + 网络恢复补拉 */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch { syncSafely() }
        appScope.launch {
            connectivity.isOnline.distinctUntilChanged().collect { online ->
                if (online) syncSafely()
            }
        }
    }

    /** §12.3 回前台补拉（距上次 pull 发起 >60s 才发——事件不刷请求） */
    fun onForeground() {
        if (clock() - lastPullTry >= foregroundPullMs) requestSync()
    }

    /**
     * §12.3 本地删除歌单：删行 + 持久墓碑（pushed=false）+ lib:index 读改写标脏，
     * 防抖汇聚后推送。单事务收口。
     */
    suspend fun deleteSyncedPlaylist(playlistId: String) {
        store.inTransaction {
            store.deletePlaylistRow(playlistId)
            store.putTombstone(PlaylistTombstoneEntity(playlistId, clock(), pushed = false))
            store.trimTombstones(PL_TOMB_CAP)
            rebuildLibIndexLocked()
        }
        requestPush()
    }

    /** 手动同步口（下拉刷新等）：先拉后推，异常抛给调用方 */
    suspend fun syncNow() = syncMutex.withLock {
        pullAllLocked()
        pushPendingLocked()
    }

    /** §12.2 拉取流程——seq 水位分页循环 */
    suspend fun pullAll() = syncMutex.withLock { pullAllLocked() }

    /** §12.3 推送流程——最小集：playlist 墓碑 + lib:index */
    suspend fun pushPending() = syncMutex.withLock { pushPendingLocked() }

    // ── 内部实现（锁内变体）──

    private suspend fun pullAllLocked() {
        lastPullTry = clock()
        var since = store.since().coerceAtLeast(0L)   // 非法 since 防呆
        var guard = 0
        while (true) {
            val page = checkedPull { wire.pull(since) }
            if (page.reset == true) {
                // 水位越顶自愈：清三张同步表 + 水位归零，本页即全量第一页
                store.inTransaction { store.clearSyncTables() }
                since = 0
            }
            store.inTransaction {
                for (item in page.items) applier.applyItem(store, item)
                // 只有「已应用」的 seq 许进水位线；缺 seq/零号项不推进
                page.items.maxOfOrNull { it.seq }
                    ?.takeIf { it > since }
                    ?.let { store.putSince(it) }
            }
            val after = store.since()
            val progressed = after > since
            since = after
            if (page.hasMore != true || !progressed || ++guard >= PAGE_GUARD) break
        }
        store.putMeta(SyncMetaDao.KEY_LAST_PULL_AT, clock().toString())
        // 远端应用可能带出本地赢回推（lib:index 标脏/墓碑回推标记）——排一趟 push
        if (hasPendingPush()) requestPush()
    }

    private suspend fun pushPendingLocked() {
        val tombs = store.unpushedTombstones()
        val lib = store.kv(PlaylistCacheRepository.KEY_LIB_INDEX)
            ?.takeIf { it.localDirty }
        val changes = ArrayList<SyncChange>(tombs.size + 1)
        for (t in tombs) {
            changes += SyncChange(
                key = "${PlaylistCacheRepository.PLAYLIST_PREFIX}${t.playlistId}",
                value = null,
                updatedAt = t.deletedAt,
                deleted = true,
            )
        }
        if (lib != null) {
            val value = if (lib.deleted) {
                null
            } else {
                lib.valueJson?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
            }
            if (!lib.deleted && value == null) {
                log("[sync] lib:index 本地值解析失败，跳过本趟推送")
            }
            if (lib.deleted || value != null) {
                changes += SyncChange(
                    key = PlaylistCacheRepository.KEY_LIB_INDEX,
                    value = value,
                    updatedAt = clock(),
                    deleted = lib.deleted,
                )
            }
        }
        // 单条 value >256KB 会让服务端整批 400——剔出超限项保批次（留在表里下趟照剔）
        val sendable = changes.filter { ch ->
            val bytes = (ch.value?.toString() ?: "null").toByteArray(Charsets.UTF_8).size
            if (bytes > MAX_VALUE_BYTES) {
                log("[sync] 单条 value 超 256KB 上限，跳过推送: ${ch.key}")
                false
            } else {
                true
            }
        }
        if (sendable.isEmpty()) return
        val resp = checkedPush { wire.push(SyncPushRequest(sendable)) }
        store.inTransaction {
            // conflicts 回包=服务端现值：采纳对齐（同 pull 应用路径）
            for (item in SyncWire.conflictItems(resp.conflicts, json)) {
                applier.applyItem(store, item)
            }
            for (key in SyncWire.appliedKeys(resp.applied)) {
                if (key.startsWith(PlaylistCacheRepository.PLAYLIST_PREFIX)) {
                    store.markTombstonePushed(
                        key.removePrefix(PlaylistCacheRepository.PLAYLIST_PREFIX),
                    )
                }
                if (key == PlaylistCacheRepository.KEY_LIB_INDEX) {
                    store.setKvDirty(key, false)
                }
            }
            // rejected：invalid key/future-ts 是客户端 bug——记日志，不静默重试
            for (r in resp.rejected) {
                log("[sync] 服务端拒绝变更: key=${r.key} reason=${r.reason}")
            }
        }
        store.putMeta(SyncMetaDao.KEY_LAST_PUSH_AT, clock().toString())
    }

    private suspend fun hasPendingPush(): Boolean =
        store.unpushedTombstones().isNotEmpty() ||
            store.kv(PlaylistCacheRepository.KEY_LIB_INDEX)?.localDirty == true

    /** lib:index 读改写（§12.3）：保留未知字段，覆写 order/playlists/updatedAt，标脏待推 */
    private suspend fun rebuildLibIndexLocked() {
        val live = store.alivePlaylists()
        val existing = store.kv(PlaylistCacheRepository.KEY_LIB_INDEX)
        val existingObj = existing?.valueJson
            ?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
            as? JsonObject
        val value = LibIndexCodec.rebuildValue(existingObj, live, clock())
        store.upsertKv(
            SyncedKvEntity(
                key = PlaylistCacheRepository.KEY_LIB_INDEX,
                valueJson = value.toString(),
                updatedAt = clock(),
                deleted = false,
                localDirty = true,
            ),
        )
    }

    private suspend fun checkedPull(block: suspend () -> SyncPullResponse): SyncPullResponse {
        val resp = block()
        if (resp.code != 200) throw ApiException(resp.code, "sync pull failed", 200)
        return resp
    }

    private suspend fun checkedPush(block: suspend () -> SyncPushWireResponse): SyncPushWireResponse {
        val resp = block()
        if (resp.code != 200) throw ApiException(resp.code, "sync push failed", 200)
        return resp
    }

    // ── 排程 ──

    private fun requestSync() {
        appScope.launch { syncSafely() }
    }

    private suspend fun syncSafely() {
        syncMutex.withLock {
            runCatching { pullAllLocked() }
                .onFailure { schedulePullRetry() }
            runCatching { pushPendingLocked() }
        }
    }

    /** 推送防抖 1.5s 汇聚 + 失败指数退避 2s→60s（§12.3） */
    internal fun requestPush() {
        if (pushJob?.isActive == true) return
        pushJob = appScope.launch {
            delay(pushDebounceMs)
            var fails = 0
            while (true) {
                try {
                    pushPending()
                    return@launch
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fails++
                    delay(min(RETRY_MAX_MS, retryBaseMs shl min(fails - 1, 5)))
                }
            }
        }
    }

    /** pull 失败的轻量补拉（60s 节流，已有排程不叠加——与 Web 同口径） */
    private fun schedulePullRetry() {
        if (pullRetryJob?.isActive == true) return
        pullRetryJob = appScope.launch {
            delay(pullRetryMs)
            syncSafely()
        }
    }

    companion object {
        const val DEBOUNCE_MS = 1_500L
        const val RETRY_BASE_MS = 2_000L
        const val RETRY_MAX_MS = 60_000L
        const val PULL_RETRY_MS = 60_000L
        const val FOREGROUND_PULL_MS = 60_000L
        /** §12.4 持久墓碑表有界上限（与 Web PL_TOMB_CAP 同口径） */
        const val PL_TOMB_CAP = 512
        /** 服务端单条 value 硬顶 256KB（routes/sync.js MAX_VALUE_BYTES 同源） */
        const val MAX_VALUE_BYTES = 256 * 1024
        private const val PAGE_GUARD = 100
    }
}
