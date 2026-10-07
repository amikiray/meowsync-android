package app.meowsync.core.playback

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import java.io.IOException
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * §8.5 懒解析装配（选定方案 C）：`DataSource.open()` 时把 `meowsync://resolve/<id>`
 * 改写成真实 URI，交给 `DefaultDataSource` 分流（`file:`/`content:` → 本地源；
 * `http(s)` → `OkHttpDataSource`）。每次 open/重试/续播都重新解析——签名 URL 过期自愈。
 *
 * `DataSource.open` 在 ExoPlayer loader 线程，`runBlocking` 安全；加 30s 上限防死（§18）。
 */
class StreamResolvingDataSourceFactory @Inject constructor(
    private val upstream: DefaultDataSource.Factory,
    private val resolver: StreamUrlResolver,
) : DataSource.Factory {

    override fun createDataSource(): DataSource =
        ResolvingDataSource(
            upstream.createDataSource(),
            object : ResolvingDataSource.Resolver {
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec = runBlocking {
                    try {
                        withTimeout(RESOLVE_TIMEOUT_MS) {
                            val resolved = resolver.resolveUri(dataSpec.uri)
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
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw IOException("resolve failed: ${e.message}", e)
                    }
                }
            },
        )

    companion object { const val RESOLVE_TIMEOUT_MS = 30_000L }
}
