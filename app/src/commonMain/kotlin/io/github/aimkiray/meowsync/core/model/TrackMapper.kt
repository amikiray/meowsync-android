package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** §5.4 slimTrack：队列快照与 Room 存量只保留 §5.1 白名单字段 */
object TrackMapper {
    fun slimTrack(json: Json, track: Track): Track =
        json.decodeFromJsonElement(json.encodeToJsonElement(Track.serializer(), track))

    fun slimTrack(json: Json, element: JsonElement): Track =
        json.decodeFromJsonElement(Track.serializer(), element)
}
