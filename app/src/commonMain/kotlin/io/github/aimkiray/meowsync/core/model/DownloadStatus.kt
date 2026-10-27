package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.Serializable

/**
 * `GET /downloads/songs/{id}/status` 响应（local-file-shortcut §1）——
 * 服务端已下载工件探测的只读状态面：
 * - [SongDownloadStatus.audioReady]：audio 工件就绪标记（file_ 型任务可能实际
 *   落到 video 工件——服务端 `/file?kind=audio` 自行降级，客户端无需分支）。
 * - [SongDownloadStatus.audioPlaylistId]：工件所属歌单行 PK，是
 *   `/downloads/songs/{id}/file?kind=audio&playlistId={audioPlaylistId}` 的寻址
 *   键（跨歌单寻址——不捎调用方 playlistId）。
 *
 * 解码容忍：`ignoreUnknownKeys` 下 data 缺省为 null、未知域（downloaded/
 * videoReady/videoPlaylistId/task 等）自然跳过。
 *
 * status-enrich（2026-10-27 sole-spec）data 面增量三字段——旧服务端不回带
 * （全缺省 null，`ServerArtifactProber` 按版本倾斜回落 manual+HEAD 旧径）；
 * `explicitNulls=false` 下「字段缺」与「null 值」同归 null，塌缩径判据只认
 * `audioEtag` 在场（audioReady 命中下 etag 在场即新服务端铁证）。
 */
@Serializable
data class SongDownloadStatusResponse(
    val code: Int,
    val data: SongDownloadStatus? = null,
)

@Serializable
data class SongDownloadStatus(
    val audioReady: Boolean = false,
    val audioPlaylistId: Long? = null,
    /**
     * audioReady 命中工件的 mtime epoch ms（未命中/读败 → null）。
     * `Double` 收双形线型：新服务端发整数字面量（`Math.trunc`），截断修复
     * 前的服务端直发浮点 `mtimeMs`（`1700000000123.456`）——`Long` 会解码
     * 炸整包，消费点 `?.toLong()` 截断归一
     */
    val audioArtifactAt: Double? = null,
    /** 与 /file 端点同式弱 ETag `W/"<size>-<mtimeMs>"`（读败 → null） */
    val audioEtag: String? = null,
    /** `song_unlock_manual` 该曲 updated_at 转 epoch ms（无绑定 → null） */
    val boundUpdatedAt: Long? = null,
)
