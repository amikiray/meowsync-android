package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.model.Track
import okio.IOException
import okio.ByteString.Companion.encodeUtf8

/** §11.3 副工件远端来源：直链下载 / 文本内容 */
sealed interface RemoteArtifact {
    data class Url(val url: String) : RemoteArtifact
    data class Text(val content: String) : RemoteArtifact
}

/** 下载侧不可播终败（≈U3 `UnplayableException`，单元内自持避免跨域依赖） */
class DownloadUnplayableException(val reason: String, trackId: String) :
    IOException("unplayable($reason): $trackId")

/** srcTag selects the artifact-404 fallback; it is not a byte validator. */
data class AudioPlan(val url: String, val srcTag: String, val resumeScope: String = "") {
    internal fun lineageKey(): String = listOf(resumeScope, srcTag.substringBefore(':'), url)
        .joinToString("") { "${it.length}:$it" }.encodeUtf8().sha256().hex()

    val isArtifactPlan: Boolean
        get() = srcTag.startsWith(TAG_ART_PREFIX) || srcTag.startsWith(TAG_UP_PREFIX)

    companion object {
        const val TAG_NET = "net"
        const val TAG_ART_PREFIX = "art:"
        const val TAG_UP_PREFIX = "up:"
    }
}

/**
 * §11.3 流程 2「纯 URL 解析」口——等价 §8.6 `StreamUrlResolver` 去掉本地自检
 * 的部分。生产实现 `ApiDownloadPlanResolver` 同在 commonMain（P1 上提：
 * 原 android/ios 双份逐环同构实现合并单源，URL 构建经 `platformHttpUrlBuilder`
 * expect/actual 收口、`qq/lyric` 统一 `MeowSyncApi.neteaseApi` 代理通道）。
 */
interface DownloadPlanResolver {
    /**
     * 音频终链计划（http/https；provider 302 端点直接给端点 URL，传输层自动
     * 跟随）。local-file-shortcut：返回 [AudioPlan]——服务端已下载工件命中
     * 时用 `art:<etag>` 标识，供 404 降级。
     */
    suspend fun audioUrl(trackId: String, track: Track?): AudioPlan

    /** 封面副工件（原图 / `file_` 的 kind=cover 端点）；无封面 → null */
    suspend fun coverArtifact(track: Track?): RemoteArtifact?

    /** 歌词副工件（§10.3 词源原文——合并形态 LRC：主词+同戳层行 / `file_` 的 kind=lyrics）；无词 → null */
    suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact?
}
