package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.Serializable

/** §5.3 搜索 / 个性化模型 */
@Serializable
data class CloudSearchResponse(val code: Int, val result: SearchSongsResult? = null)

@Serializable
data class SearchSongsResult(val songs: List<Track> = emptyList(), val songCount: Int = 0)

@Serializable
data class PlaylistSearchResponse(val code: Int, val result: SearchPlaylistsResult? = null)

@Serializable
data class SearchPlaylistsResult(
    val playlists: List<NeteasePlaylistBrief> = emptyList(),
    val playlistCount: Int = 0,
)

@Serializable
data class SuggestResponse(val code: Int, val result: SuggestResult? = null)

@Serializable
data class SuggestResult(val allMatch: List<SuggestItem> = emptyList())

@Serializable
data class SuggestItem(val keyword: String = "", val type: Int? = null)

@Serializable
data class SearchHotResponse(val code: Int, val result: SearchHotResult? = null)

@Serializable
data class SearchHotResult(val hots: List<SearchHotItem> = emptyList())

@Serializable
data class SearchHotItem(val first: String = "")

@Serializable
data class PersonalizedResponse(val code: Int, val result: List<NeteasePlaylistBrief> = emptyList())

@Serializable
data class CheckMusicResponse(val code: Int? = null, val success: Boolean? = null, val message: String? = null)
