package io.github.aimkiray.meowsync.core.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * §8.5 懒解析装配（选定方案 C）：`DataSource.open()` 时把 `meowsync://resolve/<id>`
 * 改写成真实 URI，交给 `DefaultDataSource` 分流（`file:`/`content:` → 本地源；
 * `http(s)` → `OkHttpDataSource`）。每次 open/重试/续播都重新解析——签名 URL 过期自愈。
 *
 * `DataSource.open` 在 ExoPlayer loader 线程，`runBlocking` 安全；加 30s 上限防死（§18）。
 *
 * status-enrich §4：upstream 与 ResolvingDataSource 之间夹
 * [ArtifactHealingDataSource]——`/file` 工件终链 open 撞 404 时经
 * [ArtifactLinkHealer] 重解一次（对齐 iOS P6 `isTerminalLinkSuspect`→
 * forceRefresh 自愈口；防环预算账在 [ArtifactLinkHealer] 内）。
 */
class StreamResolvingDataSourceFactory(
    private val upstream: DefaultDataSource.Factory,
    private val resolver: StreamUrlResolver,
    private val prober: ServerArtifactProber,
) : DataSource.Factory {

    /** /file 404 自愈器——工厂级单例（DataSource 重建不重置防环预算账） */
    @OptIn(UnstableApi::class)     // ArtifactLinkHealer 为 @UnstableApi 标注类
    private val healer = ArtifactLinkHealer(prober, resolver)

    // ResolvingDataSource/DataSpec 改写面整体为 unstable
    @OptIn(UnstableApi::class)
    override fun createDataSource(): DataSource =
        ResolvingDataSource(
            ArtifactHealingDataSource(upstream.createDataSource(), healer::healSpec),
            object : ResolvingDataSource.Resolver {
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec = runBlocking {
                    try {
                        withTimeout(RESOLVE_TIMEOUT_MS) {
                            val resolved = resolver.resolveUri(dataSpec.uri.toString())
                            var spec = dataSpec.withUri(Uri.parse(resolved.uri))
                            if (resolved.headers.isNotEmpty()) {
                                spec = spec.buildUpon()
                                    .setHttpRequestHeaders(spec.httpRequestHeaders + resolved.headers)
                                    .build()
                            }
                            spec
                        }
                    } catch (e: UnplayableException) {
                        // §8.5：分类原因进消息串，原异常留 cause 链供 PlaybackErrorHandler 归因
                        throw IOException("unplayable:${e.reason}", e)
                    } catch (e: TimeoutCancellationException) {
                        // resolve 30s 上限——转 IOException 进 cause 链，错误面归 PAUSE_NETWORK
                        throw IOException("resolve timeout", e)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // ApiException/网络 IO 等原异常保留在 cause 链（PlaybackErrorHandler
                        // 按 isTransientIoCause 识别 5xx/429/超时 → PAUSE_NETWORK）
                        throw IOException("resolve failed: ${e.message}", e)
                    }
                }
            },
        )

    companion object { const val RESOLVE_TIMEOUT_MS = 30_000L }
}

/**
 * `/file` 工件 404 自愈中间层（status-enrich §4）——夹在 ResolvingDataSource
 * 与 DefaultDataSource 之间，看到的是已解析终链 spec：upstream open 抛
 * `InvalidResponseCodeException` 时交 [heal] 钩裁决；携回新 spec 先
 * `upstream.close()` 复位再重放 open 一次（重放再败原样上抛——不自愈二次，
 * 预算收口在 healer 侧）。其余方法全透明委托。
 *
 * 重放前 close 是 media3 `DefaultDataSource` 契约硬要求：其 `open()` 首行
 * `checkState(dataSource == null)`，而 `dataSource` 字段在委托 `open()` 之前
 * 已置 `baseDataSource`——上游 open 失败抛 404 后字段仍非空，不 close 直接
 * 重放恒抛 `IllegalStateException`（S-1）。`DefaultDataSource.close()` 在字段
 * 非空时委托 close 并 finally 置 null——失败 open 的半开态收口安全（404 径
 * `OkHttpDataSource` 抛前已 `closeConnectionQuietly`，其 close 幂等置空不抛）。
 */
@UnstableApi
internal class ArtifactHealingDataSource(
    private val upstream: DataSource,
    private val heal: (DataSpec, HttpDataSource.InvalidResponseCodeException) -> DataSpec?,
) : DataSource {

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long =
        try {
            upstream.open(dataSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            val healed = heal(dataSpec, e) ?: throw e
            // media3 契约：失败 open 后 DefaultDataSource.dataSource 字段仍非空，
            // 重放前必须 close() 复位（finally 置 null）——否则重放入口
            // checkState(dataSource == null) 恒抛 IllegalStateException
            upstream.close()
            upstream.open(healed)    // 重放仅一次——再 404 原样上抛落 SKIP_NEXT 面
        }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()
}

/**
 * `/file` 工件 404 自愈裁决（status-enrich §4，对齐 iOS P6
 * `isTerminalLinkSuspect`→forceRefresh）：播放链 open 撞 404 且失败链命中
 * 探测工件 URL 判形（[artifactTrackIdFromUrl]——与正缓存写块
 * `isProbedArtifactUrl` 同源）→ `prober.forget` 逐探测判决 +
 * `resolver.resolve(forceRefresh=true)` 逐正缓存重解一次，携新终链 spec
 * 交 [ArtifactHealingDataSource] 重放。
 *
 * **防环**：`trackId|host` 一次性预算（healedKeys）——重放仍 404/重解失败
 * 即弃（null → 原 404 上抛，落 PlaybackErrorHandler SKIP_NEXT 既有面）；
 * 表有界摘头。挂在 DataSource.open（loader 线程）——`runBlocking`+30s
 * 上限与 resolveDataSpec 同口径。
 */
@UnstableApi
internal class ArtifactLinkHealer(
    private val prober: ServerArtifactProber,
    private val resolver: StreamUrlResolver,
    // 超时上限可注入——单测缩到毫秒级钉「挂起超时」径（生产取 30s 默认）
    private val healTimeoutMs: Long = StreamResolvingDataSourceFactory.RESOLVE_TIMEOUT_MS,
) {

    /** `trackId|host:port` 防环冷却账本——同键在冷却窗内仅自愈一次，超时自然过期可再自愈 */
    private val healedKeys = LinkedHashMap<String, Long>()
    private val healedLock = Any()

    /**
     * 404 工件链自愈重解：仅限流起始字节位（`dataSpec.position == 0L`）且命中判形、
     * 未在冷却窗 → 新终链 spec（携 resolved.headers）；中段字节偏移（`position > 0L`）
     * 不在 DataSource 层透明换源，避免把不同编码/码率的回退流硬拼接到旧字节偏移导致
     * 解复用器报错或 HTTP 416。其余失败归 null（原 404 上抛）。CE 传播不吞且回滚预算。
     */
    fun healSpec(
        dataSpec: DataSpec,
        error: HttpDataSource.InvalidResponseCodeException,
    ): DataSpec? {
        if (error.responseCode != 404) return null
        if (dataSpec.position != 0L) return null
        val trackId = artifactTrackIdFromUrl(dataSpec.uri.toString()) ?: return null
        val healKey = "$trackId|${dataSpec.uri.host ?: "none"}:${dataSpec.uri.port}"
        val nowMs = System.nanoTime() / 1_000_000L
        synchronized(healedLock) {
            val prevAt = healedKeys[healKey]
            if (prevAt != null && nowMs - prevAt < HEAL_COOLDOWN_MS) return null
            healedKeys.remove(healKey)
            healedKeys[healKey] = nowMs
            while (healedKeys.size > HEAL_BUDGET_MAX) healedKeys.remove(healedKeys.keys.first())
        }
        return runBlocking {
            try {
                withTimeout(healTimeoutMs) {
                    prober.forget(trackId)
                    val resolved = resolver.resolve(trackId, forceRefresh = true)
                    val builder = dataSpec.buildUpon().setUri(resolved.uri.toUri())
                    if (resolved.headers.isNotEmpty()) {
                        builder.setHttpRequestHeaders(dataSpec.httpRequestHeaders + resolved.headers)
                    }
                    builder.build()
                }
            } catch (e: TimeoutCancellationException) {
                null
            } catch (e: CancellationException) {
                synchronized(healedLock) {
                    if (healedKeys[healKey] == nowMs) healedKeys.remove(healKey)
                }
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    private companion object {
        const val HEAL_BUDGET_MAX = 128
        const val HEAL_COOLDOWN_MS = 60_000L
    }
}
