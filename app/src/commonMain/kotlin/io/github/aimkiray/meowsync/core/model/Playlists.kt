package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.FlexibleStringIdSerializer
import kotlinx.serialization.Serializable

/** §4.8 / §5.3 服务端歌单（archives） */
@Serializable
data class ServerPlaylistsResponse(val code: Int, val playlists: List<ServerPlaylist> = emptyList())

@Serializable
data class ServerPlaylistResponse(val code: Int, val playlist: ServerPlaylist? = null)

@Serializable
data class ServerPlaylist(
    val id: Long,
    val neteasePlaylistId: String? = null,
    val name: String = "",
    val coverImgUrl: String? = null,
    val creator: Creator? = null,          // 嵌套 {nickname}，非平铺 creatorNickname
    val trackCount: Int = 0,
    val source: String? = null,            // local_uploads 伪歌单带 "upload" 类标记
    val isDefault: Boolean = false,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val lastSyncedAt: String? = null,
    val tracks: List<Track>? = null,       // detail 响应才带
)

@Serializable
data class Creator(val nickname: String? = null)

@Serializable
data class ImportPlaylistBody(val neteasePlaylistId: String, val isDefault: Boolean? = null)

/** §5.3 网易云侧歌单模型 */
@Serializable
data class NeteasePlaylistBrief(
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String,
    val name: String = "",
    val coverImgUrl: String? = null,
    val picUrl: String? = null,                // personalized/toplist 上游用 picUrl 形态
    val playCount: Long? = null,
    val trackCount: Int? = null,
    val creator: Creator? = null,
    val description: String? = null,
)

@Serializable
data class NeteasePlaylistDetailResponse(val code: Int, val playlist: NeteasePlaylistDetail? = null)

@Serializable
data class NeteasePlaylistDetail(
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String,
    val name: String = "",
    val coverImgUrl: String? = null,
    val trackCount: Int = 0,
    val creator: Creator? = null,
    val description: String? = null,
    val trackIds: List<TrackIdRef>? = null,
)

@Serializable
data class TrackIdRef(val id: Long? = null)

@Serializable
data class TrackAllResponse(val code: Int, val songs: List<Track> = emptyList())

@Serializable
data class SongDetailResponse(val code: Int, val songs: List<Track> = emptyList())

@Serializable
data class ToplistResponse(val code: Int, val list: List<NeteasePlaylistBrief> = emptyList())
