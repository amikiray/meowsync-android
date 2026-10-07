package app.meowsync.core.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.DownloadStates
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.LyricResponse
import app.meowsync.core.model.QqLyricResponse
import app.meowsync.core.model.Track
import app.meowsync.core.model.isPlayable
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.network.absoluteUrl
import app.meowsync.core.util.BV_TRACK_ID_RE
import app.meowsync.core.util.FILE_TRACK_ID_RE
import app.meowsync.core.util.NETEASE_ID_RE
import app.meowsync.core.util.QQ_TRACK_ID_RE
import app.meowsync.core.util.YT_TRACK_ID_RE
import app.meowsync.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** 存储不足终败标记（§11.4 error=INSUFFICIENT_STORAGE） */
private class InsufficientStorageException : IOException("insufficient storage")

/**
 * §11 `TrackDownloadManager`：Room 状态机驱动的下载调度器 + `LocalFileLocator` 实现。
 *
 * - 调度：单 pump 协程常驻 `applicationScope`，`Channel(CONFLATED)` 唤醒；
 *   `activeJobs.size < 2` 为并发门（§11.2「并发度 2」），worker 跑 [workerDispatcher]。
 * - Wi-Fi only（§11.2）：`wifiOnly && !isUnmeteredNow` 时 QUEUED 原地等待；
 *   唤醒源 = `isOnline` 翻转 + `NetworkChangeSignal`（metered↔unmetered 同网
 *   切换不改 online 值，NetworkCallback.onCapabilitiesChanged 兜底）+ 队写操作。
 * - 状态机（§11.4）：QUEUED→RUNNING→COMPLETED；暂停/断网→PAUSED；
 *   失败→FAILED(error)；取消→删行+删文件（工件与 .part 同清）。
 *   进程死亡残留 RUNNING 由冷启动 `recoverStaleRunning` 回 QUEUED。
 * - 原子落位：音频写 `.tmp/<id>.part` → 完成 rename 至 `<id>.<ext>`；
 *   封面/歌词副工件同路径形态，失败仅记 error 备注、不置 FAILED。
 * - 网络断开导致的失败按 PAUSED("NETWORK") 记账，在线恢复时自动回 QUEUED
 *   （§11.4 「PAUSED → QUEUED（resume/网络恢复）」）；用户手动 PAUSED 不自动复活。
 *
 * 双构造：`internal` 全参数构造供 JVM 单测注入 dispatcher/时钟；
 * `@Inject` 副构造为 Hilt 生产入口。
 */
@Singleton
class TrackDownloadManager internal constructor(
    private val dao: DownloadDao,
    private val downloader: OkHttpDownloader,
    private val planResolver: DownloadPlanResolver,
    private val layout: DownloadLayout,
    private val settings: SettingsRepository,
    private val connectivity: ConnectivityObserver,
    private val serviceController: DownloadServiceController,
    private val networkSignal: NetworkChangeSignal,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val workerDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
) : LocalFileLocator {

    @Inject
    constructor(
        dao: DownloadDao,
        downloader: OkHttpDownloader,
        planResolver: DownloadPlanResolver,
        layout: DownloadLayout,
        settings: SettingsRepository,
        connectivity: ConnectivityObserver,
        serviceController: DownloadServiceController,
        networkSignal: NetworkChangeSignal,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        dao, downloader, planResolver, layout, settings, connectivity,
        serviceController, networkSignal, scope,
        Dispatchers.IO,
        System::currentTimeMillis,
    )

    /** §11.2 下载管理 UI 数据源（DAO Flow 直通） */
    val downloads: Flow<List<DownloadEntity>> get() = dao.observeAll()

    /** 活跃 worker（含 dispatcher 排队中的） */
    private val activeJobs = ConcurrentHashMap<String, Job>()

    /** enqueue 带入的 Track 凭据（进程内）；恢复场景缺失时仅 id 前缀解析 */
    private val trackRefs = ConcurrentHashMap<String, Track>()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lastPersistAt = ConcurrentHashMap<String, Long>()
    private val lastPersistBytes = ConcurrentHashMap<String, Long>()

    init {
        scope.launch { bootstrap() }
    }

    // ── 启动/恢复 ────────────────────────────────────────────────

    private suspend fun bootstrap() {
        layout.ensureDirs()
        dao.recoverStaleRunning(clock())            // §11.4 冷启动 RUNNING→QUEUED
        layout.reapOrphanParts(clock())             // >24h 孤儿 .part 清理
        scope.launch { watchConnectivity() }
        // 网络能力变化（unmetered↔metered 等）→ 唤醒 pump 重估 wifi 门；
        // isOnline 流只覆盖 online 翻转，同网计量性变化要靠这个信号
        scope.launch { networkSignal.changes.collect { wake.trySend(Unit) } }
        pump()
    }

    private suspend fun watchConnectivity() {
        connectivity.isOnline.collect { online ->
            if (online) {
                // 网络恢复：仅「断网自动暂停」的回 QUEUED（用户手动暂停不动）
                dao.byState(listOf(DownloadStates.PAUSED))
                    .filter { it.error == ERR_NETWORK }
                    .forEach {
                        dao.upsert(it.copy(
                            state = DownloadStates.QUEUED,
                            error = null,
                            updatedAt = clock(),
                        ))
                    }
            }
            wake.trySend(Unit)
        }
    }

    private suspend fun pump() {
        while (currentCoroutineContext().isActive) {
            if (wifiBlocked()) {
                // 计量子网上 QUEUED 原地等待；唤醒源：isOnline/networkSignal
                // collect、enqueue/resume/cancel、worker 完成
                wake.receive()
                continue
            }
            if (activeJobs.size >= MAX_PARALLEL) {
                wake.receive()          // 等 worker 完成信号
                continue
            }
            val next = dao.byState(listOf(DownloadStates.QUEUED))
                .firstOrNull { !activeJobs.containsKey(it.trackId) }
            if (next == null) {
                wake.receive()          // 队列空——睡到下个事件
                continue
            }
            startWorker(next.trackId)
        }
    }

    private suspend fun wifiBlocked(): Boolean =
        settings.wifiOnly.first() && !connectivity.isUnmeteredNow()

    // ── 公开 API（§11.2 签名） ──────────────────────────────────

    /** 幂等入队：COMPLETED/RUNNING/QUEUED/PAUSED 已有行直接返回；FAILED/CANCELLED/无行 → QUEUED */
    fun enqueue(track: Track, playlistId: String?) {
        scope.launch {
            enqueueInternal(track, playlistId)
            wake.trySend(Unit)
        }
    }

    fun enqueueAll(tracks: List<Track>, playlistId: String?) {
        scope.launch {
            tracks.forEach { enqueueInternal(it, playlistId) }
            wake.trySend(Unit)
        }
    }

    private suspend fun enqueueInternal(track: Track, playlistId: String?) {
        trackRefs[track.id] = track
        val existing = dao.byTrackId(track.id)
        when (existing?.state) {
            DownloadStates.COMPLETED, DownloadStates.RUNNING,
            DownloadStates.QUEUED, DownloadStates.PAUSED,
            -> {
                // 幂等返回；顺手补登 playlistId 上下文与最新 Track 凭据
                if (playlistId != null && existing.playlistId == null) {
                    dao.upsert(existing.copy(playlistId = playlistId, updatedAt = clock()))
                }
            }
            else -> {
                // FAILED/CANCELLED/无行 → （重）排队；.part 残件保留续传语义
                val hasPart = layout.partFile(track.id).exists()
                dao.upsert(
                    DownloadEntity(
                        trackId = track.id,
                        playlistId = playlistId ?: existing?.playlistId,
                        state = DownloadStates.QUEUED,
                        progress = if (hasPart) existing?.progress ?: 0f else 0f,
                        filePath = null,
                        bytes = if (hasPart) existing?.bytes ?: 0L else 0L,
                        totalBytes = existing?.totalBytes,
                        coverPath = null,
                        lyricsPath = null,
                        downloadedAt = null,
                        error = null,
                        updatedAt = clock(),
                    ),
                )
            }
        }
    }

    fun pause(trackId: String) {
        scope.launch {
            val row = dao.byTrackId(trackId) ?: return@launch
            if (row.state == DownloadStates.QUEUED || row.state == DownloadStates.RUNNING) {
                dao.upsert(row.copy(state = DownloadStates.PAUSED, updatedAt = clock()))
                activeJobs[trackId]?.cancel()
            }
        }
    }

    /** PAUSED/FAILED → QUEUED */
    fun resume(trackId: String) {
        scope.launch {
            val row = dao.byTrackId(trackId) ?: return@launch
            if (row.state == DownloadStates.PAUSED || row.state == DownloadStates.FAILED) {
                dao.upsert(row.copy(
                    state = DownloadStates.QUEUED,
                    error = null,
                    updatedAt = clock(),
                ))
                wake.trySend(Unit)
            }
        }
    }

    /** 删行 + 删三件工件与 .part（§11.4 CANCELLED 语义落为物理删除） */
    fun cancel(trackId: String) {
        scope.launch {
            activeJobs[trackId]?.cancel()
            val row = dao.byTrackId(trackId)
            dao.deleteById(trackId)
            deleteArtifacts(trackId, row)
            trackRefs.remove(trackId)
            wake.trySend(Unit)
        }
    }

    fun cancelAll() {
        scope.launch {
            activeJobs.values.forEach { it.cancel() }
            dao.all().forEach { deleteArtifacts(it.trackId, it) }
            dao.clear()
            trackRefs.clear()
            wake.trySend(Unit)
        }
    }

    suspend fun retryFailed() {
        val failed = dao.byState(listOf(DownloadStates.FAILED))
        failed.forEach {
            dao.upsert(it.copy(state = DownloadStates.QUEUED, error = null, updatedAt = clock()))
        }
        if (failed.isNotEmpty()) wake.trySend(Unit)
    }

    // ── LocalFileLocator（§7.3 命中口径：COMPLETED 行 + 文件存在） ──

    override suspend fun audioFile(trackId: String): File? =
        dao.completed(trackId)?.filePath?.let(::existingArtifact)

    override suspend fun coverFile(trackId: String): File? =
        dao.completed(trackId)?.coverPath?.let(::existingArtifact)

    override suspend fun lyricsFile(trackId: String): File? =
        dao.completed(trackId)?.lyricsPath?.let(::existingArtifact)

    private fun existingArtifact(rel: String): File? =
        layout.resolve(rel).takeIf { it.exists() }

    override suspend fun entry(trackId: String): DownloadEntity? = dao.byTrackId(trackId)

    override fun observeDownloads(): Flow<List<DownloadEntity>> = dao.observeAll()

    override suspend fun markComplete(trackId: String) {
        dao.byTrackId(trackId)?.let {
            dao.upsert(it.copy(
                state = DownloadStates.COMPLETED,
                progress = 1f,
                downloadedAt = clock(),
                updatedAt = clock(),
            ))
        }
    }

    // ── worker ─────────────────────────────────────────────────

    private fun startWorker(trackId: String) {
        val job = scope.launch(workerDispatcher) { runTask(trackId) }
        val wasIdle = activeJobs.isEmpty()
        activeJobs[trackId] = job
        if (wasIdle) serviceController.ensureForeground()
        job.invokeOnCompletion {
            activeJobs.remove(trackId)
            lastPersistAt.remove(trackId)
            lastPersistBytes.remove(trackId)
            if (activeJobs.isEmpty()) serviceController.requestStop()
            wake.trySend(Unit)
        }
    }

    private suspend fun runTask(trackId: String) {
        val row = dao.byTrackId(trackId) ?: return
        if (row.state != DownloadStates.QUEUED) return
        dao.upsert(row.copy(state = DownloadStates.RUNNING, error = null, updatedAt = clock()))
        try {
            val track = trackRefs[trackId]
            val url = planResolver.audioUrl(trackId, track)
            val part = layout.partFile(trackId)
            val result = downloader.download(
                url = url,
                partFile = part,
                onStart = { total ->
                    // §11.4 存储门：enqueue 时 Content-Length 未知，响应头到达后校验
                    if (!layout.hasSpaceFor(total ?: row.totalBytes)) {
                        throw InsufficientStorageException()
                    }
                    dao.byTrackId(trackId)
                        ?.takeIf { it.state == DownloadStates.RUNNING }
                        ?.let {
                            dao.upsert(it.copy(
                                totalBytes = total ?: it.totalBytes,
                                updatedAt = clock(),
                            ))
                        }
                },
                onProgress = { bytes, total -> persistProgress(trackId, bytes, total) },
            )
            // 落位前复查：pause/cancel 中途发生则不动 DB（.part 保留续传）
            val cur = dao.byTrackId(trackId) ?: return
            if (cur.state != DownloadStates.RUNNING) return
            val ext = layout.audioExt(
                result.contentType,
                result.contentDisposition,
                result.url,
            )
            val target = layout.audioFile(trackId, ext)
            target.parentFile?.mkdirs()
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                throw IOException("rename failed: ${part.name} -> ${target.name}")
            }
            val notes = mutableListOf<String>()
            val coverPath = fetchCover(trackId, track, ext, notes)
            val lyricsPath = fetchLyrics(trackId, track, ext, notes)
            dao.upsert(cur.copy(
                state = DownloadStates.COMPLETED,
                progress = 1f,
                bytes = result.bytes,
                totalBytes = result.totalBytes ?: result.bytes,
                filePath = layout.relative(target),
                coverPath = coverPath,
                lyricsPath = lyricsPath,
                downloadedAt = clock(),
                error = notes.takeIf { it.isNotEmpty() }?.joinToString(";"),
                updatedAt = clock(),
            ))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // pause()/cancel() 竞态：DB 已被外部转移则不覆盖
            val cur = dao.byTrackId(trackId) ?: return
            if (cur.state == DownloadStates.PAUSED) return
            val offline = !connectivity.isOnlineNow()
            dao.upsert(cur.copy(
                state = when {
                    e is InsufficientStorageException -> DownloadStates.FAILED
                    offline -> DownloadStates.PAUSED       // §11.4 网络断开 → PAUSED
                    else -> DownloadStates.FAILED
                },
                error = errorReason(e, offline),
                updatedAt = clock(),
            ))
        }
    }

    /** §11.3 每 ~256KB / 300ms 落库节流；完成帧（bytes==total）强制写 */
    private suspend fun persistProgress(trackId: String, bytes: Long, total: Long?) {
        val now = clock()
        val done = total != null && bytes >= total
        if (!done &&
            now - (lastPersistAt[trackId] ?: Long.MIN_VALUE) < PROGRESS_PERSIST_MS &&
            kotlin.math.abs(bytes - (lastPersistBytes[trackId] ?: Long.MIN_VALUE)) < PROGRESS_STEP_BYTES
        ) {
            return
        }
        dao.updateProgress(
            trackId,
            DownloadStates.RUNNING,
            total?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) } ?: 0f,
            bytes,
            null,
            now,
        )
        lastPersistAt[trackId] = now
        lastPersistBytes[trackId] = bytes
    }

    /** §11.3 封面副工件：失败仅记备注 */
    private suspend fun fetchCover(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = planResolver.coverArtifact(track) ?: return null
        if (artifact !is RemoteArtifact.Url) return null
        val tmp = layout.coverPartFile(trackId)
        return try {
            downloader.download(artifact.url, tmp)
            placePart(tmp, layout.coverFile(trackId, ext))
                ?: run { notes += "cover:rename"; null }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "cover:${e.brief()}"
            null
        }
    }

    /** §11.3/§10.3 歌词副工件（主 LRC 原文或纯文本）；失败仅记备注 */
    private suspend fun fetchLyrics(
        trackId: String,
        track: Track?,
        ext: String,
        notes: MutableList<String>,
    ): String? {
        val artifact = planResolver.lyricsArtifact(trackId, track) ?: return null
        val tmp = layout.lyricsPartFile(trackId)
        return try {
            when (artifact) {
                is RemoteArtifact.Url -> downloader.download(artifact.url, tmp)
                is RemoteArtifact.Text -> {
                    tmp.parentFile?.mkdirs()
                    tmp.writeText(artifact.content)
                }
            }
            placePart(tmp, layout.lyricsFile(trackId, ext))
                ?: run { notes += "lrc:rename"; null }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            notes += "lrc:${e.brief()}"
            null
        }
    }

    private fun placePart(part: File, target: File): String? {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        return if (part.renameTo(target)) layout.relative(target) else null
    }

    private fun deleteArtifacts(trackId: String, row: DownloadEntity?) {
        listOfNotNull(row?.filePath, row?.coverPath, row?.lyricsPath)
            .forEach { layout.resolve(it).delete() }
        layout.partFile(trackId).delete()
        layout.coverPartFile(trackId).delete()
        layout.lyricsPartFile(trackId).delete()
    }

    private fun errorReason(e: Throwable, offline: Boolean): String = when {
        e is InsufficientStorageException -> "INSUFFICIENT_STORAGE"
        offline -> ERR_NETWORK
        e is OkHttpDownloader.HttpFailure ->
            if (e.code == HTTP_UNAUTHORIZED) "AUTH" else "HTTP_${e.code}"
        e is DownloadUnplayableException -> "UNPLAYABLE:${e.reason}"
        else -> "IO:${e.brief()}"
    }

    private fun Throwable.brief(): String =
        (message ?: javaClass.simpleName).take(64)

    companion object {
        const val MAX_PARALLEL = 2                      // §11.2 并发度 2
        const val PROGRESS_PERSIST_MS = 300L            // §11.3 落库节流
        const val PROGRESS_STEP_BYTES = 256L * 1024     // §11.3 ~256KB 粒度
        const val ERR_NETWORK = "NETWORK"
        private const val HTTP_UNAUTHORIZED = 401
    }
}

/**
 * 默认网络能力变化信号（metered↔unmetered 切换等 **不改变** `isOnline` 的事件）。
 * Wi-Fi only 门（§11.2）的唤醒源之一：prod 实现注册 ConnectivityManager
 * 默认网络回调；JVM 单测以 fake 手动发射。
 */
interface NetworkChangeSignal {
    /** onAvailable/onCapabilitiesChanged/onLost 任一触发发 Unit */
    val changes: Flow<Unit>
}

/** ConnectivityManager 默认网络回调包装（§11.2 wifi_only 调度用） */
class ConnectivityManagerChangeSignal @Inject constructor(
    @ApplicationContext context: Context,
) : NetworkChangeSignal {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override val changes: Flow<Unit> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(Unit)
            }
            override fun onLost(network: Network) { trySend(Unit) }
        }
        cm?.registerDefaultNetworkCallback(callback)
        awaitClose {
            if (cm != null) runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }.conflate()
}

/** §11.3 副工件远端来源：直链下载 / 文本内容 */
sealed interface RemoteArtifact {
    data class Url(val url: String) : RemoteArtifact
    data class Text(val content: String) : RemoteArtifact
}

/** 下载侧不可播终败（≈U3 `UnplayableException`，单元内自持避免跨域依赖） */
class DownloadUnplayableException(val reason: String, trackId: String) :
    IOException("unplayable($reason): $trackId")

/**
 * §11.3 流程 2「纯 URL 解析」口——等价 §8.6 `StreamUrlResolver` 去掉本地自检
 * 的部分。U3 resolver 并行开发中，本单元内置等价实现（`ApiDownloadPlanResolver`）；
 * 收敛时可由 U3 resolver 包一层替换本接口（仅 DI 绑定替换，无调用点改动）。
 */
interface DownloadPlanResolver {
    /** 音频终链（http/https；provider 302 端点直接给端点 URL，OkHttp 自动跟随） */
    suspend fun audioUrl(trackId: String, track: Track?): String

    /** 封面副工件（原图 / `file_` 的 kind=cover 端点）；无封面 → null */
    suspend fun coverArtifact(track: Track?): RemoteArtifact?

    /** 歌词副工件（§10.3 主 LRC 原文 / `file_` 的 kind=lyrics）；无词 → null */
    suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact?
}

/**
 * [DownloadPlanResolver] 生产实现：§8.6 各 provider 分支直调 `MeowSyncApi`/
 * `MusicRepository` + `ServerUrlStore`（纯 URL 路径，不含本地自检）。
 *
 * 取舍备注：
 * - Track 凭据内存化（manager `trackRefs`），进程恢复后缺失时仅凭 id 前缀解析——
 *   `bv_`/`yt_`/`qq_`/`file_` id 自带最小凭据；缺 `page`/`mmid` 用缺省值（§8.6 同口径）。
 * - 网易数字 id 走 `song_url` 单曲懒请求（服务端 30/min 限流，禁批量），
 *   `isPlayable` 判定链与 §4.5/§8.6 一致：试听/解锁失败 → 同曲 provider 回退 →
 *   降档 192000 重试一次 → 抛 `DownloadUnplayableException`。
 * - `file_` 歌词走 `kind=lyrics` 工件端点；`qq_` 走 `{base}/qq/lyric`（不在
 *   `MeowSyncApi` 面——U3 LyricsRepository 才声明它，下载侧裸 OkHttp 直调，
 *   响应仍复用 `QqLyricResponse` 模型）；网易系 `lyric → lyric_new → external` 级联；
 *   `bv_/yt_` 仅 external 链（track 缺失则跳过）。
 */
@Singleton
class ApiDownloadPlanResolver @Inject constructor(
    private val api: MeowSyncApi,
    private val music: MusicRepository,
    private val serverUrlStore: ServerUrlStore,
    private val settings: SettingsRepository,
    private val okHttp: OkHttpClient,
    private val json: Json,
) : DownloadPlanResolver {

    private fun base(): HttpUrl =
        serverUrlStore.currentHttpUrl()
            ?: throw DownloadUnplayableException("NO_SERVER_URL", "")

    override suspend fun audioUrl(trackId: String, track: Track?): String = when {
        FILE_TRACK_ID_RE.matches(trackId) -> base().newBuilder()
            .addPathSegments("downloads/songs")
            .addPathSegment(trackId)
            .addPathSegment("file")
            .addQueryParameter("playlistId", "local_uploads")
            .addQueryParameter("kind", "audio")
            .build().toString()

        BV_TRACK_ID_RE.matches(trackId) -> {
            val m = BV_TRACK_ID_RE.find(trackId)!!
            val bvid = track?.bilibili?.bvid ?: m.groupValues[1]
            val p = track?.bilibili?.page ?: m.groupValues[2].toIntOrNull() ?: 1
            base().newBuilder().addPathSegments("bilibili/stream")
                .addQueryParameter("bvid", bvid)
                .addQueryParameter("p", p.toString())
                .addQueryParameter("kind", "audio")
                .build().toString()
        }

        YT_TRACK_ID_RE.matches(trackId) -> {
            val vid = track?.youtube?.videoId
                ?: YT_TRACK_ID_RE.find(trackId)!!.groupValues[1]
            base().newBuilder().addPathSegments("youtube/stream")
                .addQueryParameter("v", vid)
                .addQueryParameter("kind", "audio")
                .build().toString()
        }

        QQ_TRACK_ID_RE.matches(trackId) -> qqStreamUrl(trackId, track)

        NETEASE_ID_RE.matches(trackId) -> resolveNetease(trackId, track)

        else -> throw DownloadUnplayableException("UNSUPPORTED_ID", trackId)
    }

    private suspend fun qqStreamUrl(trackId: String, track: Track?): String {
        val mid = track?.qq?.mid ?: QQ_TRACK_ID_RE.find(trackId)!!.groupValues[1]
        val builder = base().newBuilder().addPathSegments("qq/stream")
            .addQueryParameter("mid", mid)
        track?.qq?.mediaMid?.let { builder.addQueryParameter("mmid", it) }
        // §8.6 prefer=best 映射高音质档
        if (settings.audioQuality.first() == SettingsRepository.QUALITY_HIGH) {
            builder.addQueryParameter("prefer", "best")
        }
        return builder.build().toString()
    }

    private suspend fun resolveNetease(trackId: String, track: Track?): String {
        val br = settings.audioQuality.first()
        val item = music.songUrl(listOf(trackId), br).firstOrNull { it.id == trackId }
            ?: throw DownloadUnplayableException("NOT_FOUND", trackId)
        if (item.isPlayable()) return absolutize(item.url!!, trackId)
        // §8.6 回退：同曲其他 provider 凭据
        providerFallbackUrl(track)?.let { return it }
        // §8.6 回退：降档 192000 再试一次
        if (br != SettingsRepository.QUALITY_STANDARD) {
            val retry = music.songUrl(listOf(trackId), SettingsRepository.QUALITY_STANDARD)
                .firstOrNull { it.id == trackId }
            if (retry?.isPlayable() == true) return absolutize(retry.url!!, trackId)
        }
        throw DownloadUnplayableException(
            if (item.freeTrialInfo != null) "TRIAL_ONLY" else "UNLOCK_FAILED",
            trackId,
        )
    }

    private fun absolutize(url: String, trackId: String): String =
        serverUrlStore.absoluteUrl(url)
            ?: throw DownloadUnplayableException("BAD_URL", trackId)

    /** 同曲 provider 凭据回退链（§8.6 track.bilibili/youtube/qq → 对应 stream 端点） */
    private suspend fun providerFallbackUrl(track: Track?): String? = when {
        track?.bilibili?.bvid != null -> base().newBuilder()
            .addPathSegments("bilibili/stream")
            .addQueryParameter("bvid", track.bilibili.bvid)
            .addQueryParameter("p", (track.bilibili.page ?: 1).toString())
            .addQueryParameter("kind", "audio")
            .build().toString()

        track?.youtube?.videoId != null -> base().newBuilder()
            .addPathSegments("youtube/stream")
            .addQueryParameter("v", track.youtube.videoId)
            .addQueryParameter("kind", "audio")
            .build().toString()

        track?.qq?.mid != null -> qqStreamUrl(track.id, track)

        else -> null
    }

    override suspend fun coverArtifact(track: Track?): RemoteArtifact? {
        track ?: return null
        if (track.file != null || FILE_TRACK_ID_RE.matches(track.id)) {
            if (track.file?.hasCover != true) return null
            val base = serverUrlStore.currentHttpUrl() ?: return null
            return RemoteArtifact.Url(
                base.newBuilder()
                    .addPathSegments("downloads/songs")
                    .addPathSegment(track.id)
                    .addPathSegment("file")
                    .addQueryParameter("playlistId", "local_uploads")
                    .addQueryParameter("kind", "cover")
                    .apply {
                        track.file?.coverV?.let { addQueryParameter("v", it.toString()) }
                    }
                    .build().toString(),
            )
        }
        // 下载取原图（非 §8.7 缩略档）；http→https 混合内容规避同口径
        val raw = track.picUrl ?: track.albumOrNull?.picUrl ?: return null
        return RemoteArtifact.Url(
            if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw,
        )
    }

    override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? =
        when {
            FILE_TRACK_ID_RE.matches(trackId) -> {
                serverUrlStore.currentHttpUrl()?.let { base ->
                    RemoteArtifact.Url(
                        base.newBuilder()
                            .addPathSegments("downloads/songs")
                            .addPathSegment(trackId)
                            .addPathSegment("file")
                            .addQueryParameter("playlistId", "local_uploads")
                            .addQueryParameter("kind", "lyrics")
                            .build().toString(),
                    )
                }
            }

            QQ_TRACK_ID_RE.matches(trackId) -> qqLyrics(trackId, track)

            NETEASE_ID_RE.matches(trackId) -> neteaseLyrics(trackId, track)

            else -> externalLyrics(trackId, track)    // bv_/yt_ 等仅 external 链
        }

    /** `{base}/qq/lyric?mid=`——不在 MeowSyncApi 面（U3 词仓才声明），裸 OkHttp 直调 */
    private suspend fun qqLyrics(trackId: String, track: Track?): RemoteArtifact? {
        val mid = track?.qq?.mid
            ?: QQ_TRACK_ID_RE.find(trackId)?.groupValues?.get(1)
            ?: return null
        val url = base().newBuilder()
            .addPathSegments("qq/lyric")
            .addQueryParameter("mid", mid)
            .build()
        val text = withContext(Dispatchers.IO) {
            runCatching {
                okHttp.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                        ?.let { json.decodeFromString(QqLyricResponse.serializer(), it) }
                        ?.let { it.lyric?.ifBlank { null } ?: it.trans?.ifBlank { null } }
                }
            }.getOrNull()
        }
        return text?.let(RemoteArtifact::Text)
    }

    /** §10.3 级联：`/lyric` → `/lyric_new` → `/lyric/external`（主 LRC 原文） */
    private suspend fun neteaseLyrics(trackId: String, track: Track?): RemoteArtifact? {
        val primary = runCatching { music.lyric(trackId).lrc?.lyric }.getOrNull()
        if (!primary.isNullOrBlank()) return RemoteArtifact.Text(primary)
        val alt = runCatching {
            json.decodeFromJsonElement<LyricResponse>(
                music.call("lyric_new", mapOf("id" to trackId)),
            ).lrc?.lyric
        }.getOrNull()
        if (!alt.isNullOrBlank()) return RemoteArtifact.Text(alt)
        return externalLyrics(trackId, track)
    }

    /** `/lyric/external`：需要 track 元信息（title/artist/duration）；404/异常 → null */
    private suspend fun externalLyrics(trackId: String, track: Track?): RemoteArtifact? {
        track ?: return null
        if (track.name.isBlank()) return null
        val resp = runCatching {
            api.externalLyric(
                id = trackId,
                title = track.name,
                artist = track.artistsText,
                durationSec = track.durationMs / 1000,
            )
        }.getOrNull() ?: return null
        val text = resp.lrc?.takeIf { it.isNotBlank() }
            ?: resp.plain?.takeIf { it.isNotBlank() }
        return text?.let(RemoteArtifact::Text)
    }
}
