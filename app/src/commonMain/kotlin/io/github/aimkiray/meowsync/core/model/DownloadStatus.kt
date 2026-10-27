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
)
