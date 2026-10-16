package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.model.CheckMusicResponse
import io.github.aimkiray.meowsync.core.model.CloudSearchResponse
import io.github.aimkiray.meowsync.core.model.LyricResponse
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistBrief
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistDetail
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistDetailResponse
import io.github.aimkiray.meowsync.core.model.PersonalizedResponse
import io.github.aimkiray.meowsync.core.model.PlaylistSearchResponse
import io.github.aimkiray.meowsync.core.model.SearchHotItem
import io.github.aimkiray.meowsync.core.model.SearchHotResponse
import io.github.aimkiray.meowsync.core.model.SearchPlaylistsResult
import io.github.aimkiray.meowsync.core.model.SearchSongsResult
import io.github.aimkiray.meowsync.core.model.SongDetailResponse
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.SuggestItem
import io.github.aimkiray.meowsync.core.model.SuggestResponse
import io.github.aimkiray.meowsync.core.model.ToplistResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.TrackAllResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/**
 * §6.5 信封断言：业务 code != 200 → ApiException（httpStatus=200 表示 HTTP 层成功）；
 * code 缺省（网易云个别响应形态）放行。
 */
fun JsonObject.unwrap200(context: String): JsonObject {
    val code = (this["code"] as? JsonPrimitive)?.intOrNull ?: return this
    if (code != 200) {
        throw ApiException(
            code = code,
            message = (this["message"] as? JsonPrimitive)?.contentOrNull
                ?: (this["msg"] as? JsonPrimitive)?.contentOrNull
                ?: "$context failed",
            httpStatus = 200,
        )
    }
    return this
}

/**
 * §6.5 `neteaseApi` 封装：白名单校验 + 信封断言 + 类型化解包。
 * song_url 逐曲懒请求（服务端 30/min 限流），禁止批量预取（§4.5）。
 */
class MusicRepository(
    private val api: MeowSyncApi,
    private val json: Json,
) {
    companion object {
        /** §4.4 动态代理 apiName 白名单 */
        val ALLOWED = setOf(
            "search", "cloudsearch", "search_suggest", "search_hot",
            "playlist_detail", "playlist_track_all", "toplist",
            "song_url", "song_url_v1", "song_detail",
            "lyric", "lyric_new", "check_music",
            "album", "artists", "banner", "personalized",
        )
    }

    suspend fun call(apiName: String, params: Map<String, String>): JsonObject {
        require(apiName in ALLOWED) { "apiName not in allowlist: $apiName" }
        return apiCall(json) { api.neteaseApi(apiName, params) }.unwrap200(apiName)
    }

    suspend fun cloudSearch(kw: String, limit: Int = 30, offset: Int = 0): SearchSongsResult =
        call("cloudsearch", mapOf(
            "keywords" to kw, "type" to "1",
            "limit" to limit.toString(), "offset" to offset.toString(),
        )).let { json.decodeFromJsonElement<CloudSearchResponse>(it).result ?: SearchSongsResult() }

    suspend fun searchPlaylists(kw: String, limit: Int = 100): SearchPlaylistsResult =
        call("search", mapOf("keywords" to kw, "type" to "1000", "limit" to limit.toString()))
            .let { json.decodeFromJsonElement<PlaylistSearchResponse>(it).result ?: SearchPlaylistsResult() }

    suspend fun searchSuggest(kw: String): List<SuggestItem> =
        call("search_suggest", mapOf("keywords" to kw, "type" to "mobile"))
            .let { json.decodeFromJsonElement<SuggestResponse>(it).result?.allMatch ?: emptyList() }

    suspend fun searchHot(): List<SearchHotItem> =
        call("search_hot", emptyMap())
            .let { json.decodeFromJsonElement<SearchHotResponse>(it).result?.hots ?: emptyList() }

    /** playlist_detail：歌单不存在时 code=200 但 playlist=null → null */
    suspend fun playlistDetail(id: String): NeteasePlaylistDetail? =
        call("playlist_detail", mapOf("id" to id))
            .let { json.decodeFromJsonElement<NeteasePlaylistDetailResponse>(it).playlist }

    suspend fun playlistTrackAll(id: String, limit: Int): List<Track> =
        call("playlist_track_all", mapOf("id" to id, "limit" to limit.toString(), "offset" to "0"))
            .let { json.decodeFromJsonElement<TrackAllResponse>(it).songs }

    suspend fun songDetail(ids: List<String>): List<Track> =
        call("song_detail", mapOf("ids" to ids.joinToString(",")))
            .let { json.decodeFromJsonElement<SongDetailResponse>(it).songs }

    suspend fun songUrl(ids: List<String>, br: Int): List<SongUrlItem> =
        call("song_url", mapOf(
            "id" to ids.joinToString(","),
            "br" to br.toString(),
            "purpose" to "playback",
        )).let { json.decodeFromJsonElement<SongUrlResponse>(it).data }

    suspend fun lyric(id: String): LyricResponse =
        call("lyric", mapOf("id" to id))
            .let { json.decodeFromJsonElement<LyricResponse>(it) }

    suspend fun personalized(limit: Int = 12): List<NeteasePlaylistBrief> =
        call("personalized", mapOf("limit" to limit.toString()))
            .let { json.decodeFromJsonElement<PersonalizedResponse>(it).result }

    suspend fun toplist(): List<NeteasePlaylistBrief> =
        call("toplist", emptyMap())
            .let { json.decodeFromJsonElement<ToplistResponse>(it).list }

    suspend fun checkMusic(id: String, br: Int): CheckMusicResponse =
        call("check_music", mapOf("id" to id, "br" to br.toString()))
            .let { json.decodeFromJsonElement<CheckMusicResponse>(it) }
}
