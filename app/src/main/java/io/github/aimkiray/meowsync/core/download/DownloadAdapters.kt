package io.github.aimkiray.meowsync.core.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.LyricResponse
import io.github.aimkiray.meowsync.core.model.QqLyricResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.isPlayable
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.absoluteUrl
import io.github.aimkiray.meowsync.core.util.BV_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.FILE_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.QQ_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.YT_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.proxiedCoverUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

// ── T4 拆分：本文件收编 `TrackDownloadManager` 原 android 尾部 impl ──
// 引擎本体已平移 commonMain；以下类仍为纯 android 实现（Koin 装配见 DownloadModule）。

/**
 * `DownloadTransport` 生产实现：`OkHttpDownloader` 薄包（§11 方案 B 执行体）。
 * `OkHttpDownloader.Result` → common `DownloadResult` 字段一一映射；
 * `HttpFailure` → `DownloadHttpException`（`code`+`authMarked` 双带——
 * 引擎据此 `401 && authMarked → AUTH`，裸 401 → `HTTP_401`，D8）。
 * 一参 `onStart` 旧口桥到二参形（丢弃余量——旧口调用方不消费 D4 信息）。
 */
class OkHttpDownloadTransport(
    private val downloader: OkHttpDownloader,
) : DownloadTransport {
    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult =
        download(url, partFile, { total, _ -> onStart(total) }, onProgress)

    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult = try {
        downloader.download(url, partFile, onStart, onProgress).let {
            DownloadResult(
                bytes = it.bytes,
                totalBytes = it.totalBytes,
                contentType = it.contentType,
                contentDisposition = it.contentDisposition,
                url = it.url,
            )
        }
    } catch (e: OkHttpDownloader.HttpFailure) {
        // HttpFailure.message 已含 "HTTP <code>: " 前缀——DownloadHttpException
        // 也会拼前缀，先剥离防双重
        throw DownloadHttpException(
            e.code,
            e.message?.removePrefix("HTTP ${e.code}: ") ?: "http failure",
            e.authMarked,
        )
    }
}

/**
 * common 口 `DownloadNetworkPort` 的 Android 实现：`ConnectivityObserver`
 * 薄包（接口面逐方法同名委托——T3 域组件，本类只做接线不加行为）。
 */
class ConnectivityDownloadNetworkPort(
    private val observer: ConnectivityObserver,
) : DownloadNetworkPort {
    override val isOnline: Flow<Boolean> = observer.isOnline
    override fun isOnlineNow(): Boolean = observer.isOnlineNow()
    override fun isUnmeteredNow(): Boolean = observer.isUnmeteredNow()
}

/**
 * common 口 `DownloadLogger` 的 Android 实现：`android.util.Log` 薄包。
 * JVM 单测未 mock android.util.Log——runCatching 静默，prod 正常落 logcat
 * （口径与搬迁前引擎内 logWarn/logInfo 一致）。
 */
class LogDownloadLogger : DownloadLogger {
    override fun info(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    override fun warn(msg: String, e: Throwable?) {
        runCatching { Log.w(TAG, msg, e) }
    }

    private companion object {
        const val TAG = "TrackDownloadManager"
    }
}

/** ConnectivityManager 默认网络回调包装（§11.2 wifi_only 调度用；接口见 common `DownloadPorts`） */
class ConnectivityManagerChangeSignal(
    context: Context,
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
class ApiDownloadPlanResolver(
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
        // 下载取原图（非 §8.7 缩略档）；http→https 混合内容规避同口径。
        // 远程封面经 img-proxy 代取——ytimg 等图床直连会裂图，与 coverUrl 默认
        // proxied 同口径/同白名单；白名单外 host 归 null=跳过封面侧车（有 base
        // 时不放设备直连源站），无 base 原样透传维持旧直连行为
        val raw = track.picUrl ?: track.albumOrNull?.picUrl ?: return null
        val direct = if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
        return proxiedCoverUrl(direct, serverUrlStore.currentHttpUrl())
            ?.let { RemoteArtifact.Url(it) }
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
