package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.model.Track
import okio.IOException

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
 * 的部分。生产实现 `ApiDownloadPlanResolver` 滞留 androidMain（依赖
 * `MeowSyncApi`/`MusicRepository`/`ServerUrlStore`/okhttp——T2/T3 未迁）；
 * 引擎只依赖本接口，iOS 由 Phase-2/4 提供 actual 实现。
 */
interface DownloadPlanResolver {
    /** 音频终链（http/https；provider 302 端点直接给端点 URL，传输层自动跟随） */
    suspend fun audioUrl(trackId: String, track: Track?): String

    /** 封面副工件（原图 / `file_` 的 kind=cover 端点）；无封面 → null */
    suspend fun coverArtifact(track: Track?): RemoteArtifact?

    /** 歌词副工件（§10.3 主 LRC 原文 / `file_` 的 kind=lyrics）；无词 → null */
    suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact?
}
