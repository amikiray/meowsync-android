package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.model.NeteasePlaylistDetail
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.TrackAllResponse
import io.github.aimkiray.meowsync.core.network.MusicRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Shared Netease playlist member fetcher (server `playlist-sync.js` semantics):
 * authoritative `trackIds` are fetched through `song_detail` in chunks of at
 * most 500 and then re-projected in trackIds order; when trackIds are absent,
 * `playlist_track_all` is paged at 500/page with a hard total cap.
 */
internal object NeteasePlaylistTracks {
    /** `song_detail` single-batch upstream limit; larger requests are rejected. */
    const val SONG_DETAIL_BATCH = 500

    /** `playlist_track_all` fallback page size. */
    const val TRACK_ALL_PAGE = 500

    /** Paged-fallback total fuse against stale/inconsistent playlist metadata. */
    const val TRACK_ALL_CAP = 20_000

    suspend fun fetch(
        music: MusicRepository,
        json: Json,
        neteaseId: String,
        detail: NeteasePlaylistDetail,
    ): List<Track> {
        val rawTrackIds = detail.trackIds
        val trackIds = rawTrackIds?.mapNotNull { it.id?.toString() }
        return when {
            rawTrackIds != null && rawTrackIds.isEmpty() -> emptyList()
            trackIds == null -> fetchTrackAllPaged(music, json, neteaseId)
            // A non-empty trackIds array whose elements are all malformed is an
            // upstream failure, not an empty playable playlist.
            trackIds.isEmpty() -> throw IllegalStateException("歌单曲目接口返回异常")
            else -> {
                val byId = HashMap<String, Track>(trackIds.size)
                for (chunk in trackIds.chunked(SONG_DETAIL_BATCH)) {
                    for (song in music.songDetail(chunk)) {
                        if (song.id.isNotBlank() && song.id !in byId) byId[song.id] = song
                    }
                }
                trackIds.mapNotNull { byId[it] }
            }
        }
    }

    /** `trackIds`-absent fallback: offset paging stops on a short page or the cap. */
    private suspend fun fetchTrackAllPaged(
        music: MusicRepository,
        json: Json,
        neteaseId: String,
    ): List<Track> {
        val out = ArrayList<Track>()
        var offset = 0
        while (true) {
            val page = music.call(
                "playlist_track_all",
                mapOf(
                    "id" to neteaseId,
                    "limit" to TRACK_ALL_PAGE.toString(),
                    "offset" to offset.toString(),
                ),
            ).let { json.decodeFromJsonElement<TrackAllResponse>(it).songs }
            out += page
            offset += TRACK_ALL_PAGE
            if (page.size < TRACK_ALL_PAGE || out.size >= TRACK_ALL_CAP) break
        }
        return out
    }
}
