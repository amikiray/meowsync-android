package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.platformParseHttpUrl
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_BOUNDED_RE
import io.github.aimkiray.meowsync.core.util.isImgProxyHost
import io.github.aimkiray.meowsync.feature.history.HistoryDocCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// ── 歌单 id 前缀族（与 Web `shared/predicates.js` L67-69 同源字面量）──

/** 单曲分享临时壳 id 前缀（`SINGLE_SONG_PREFIX`） */
const val SINGLE_SONG_PREFIX = "single_song_"

/** 待播队列存成的歌单 id 前缀（`SAVED_QUEUE_PREFIX`） */
const val SAVED_QUEUE_PREFIX = "saved_queue_"

/** 用户手动/导入壳歌单 id 前缀（`LOCAL_PLAYLIST_PREFIX`） */
const val LOCAL_PL_PREFIX = "local_pl_"

private val BLANK_LOCAL_PLAYLIST_ID_RE = Regex("^local_pl_\\d+$")
private val PROVIDER_SHELL_ID_RE = Regex("^local_pl_(yt|bili|qq)_([A-Za-z0-9_-]+)$")
private val MIX_PLAYLIST_ID_RE = Regex("^local_pl_mix_[0-9a-z]+$")
private val ALL_ZEROS_RE = Regex("^0+$")
private val FILE_COVER_PATH_RE = Regex("^(?:/[^/]+)?/downloads/songs/file_[0-9a-z]{8,40}/file$")

const val PLAYLIST_NAME_MAX_CODE_POINTS = 40
const val PLAYLIST_COVER_URL_MAX_LENGTH = 500

/** Web `isLocalPlaylistId`（predicates.js:119-122）：三类非数字 id = 本地内存态歌单 */
fun isLocalPlaylistId(id: String?): Boolean {
    val s = id ?: return false
    return s.startsWith(SINGLE_SONG_PREFIX) ||
        s.startsWith(SAVED_QUEUE_PREFIX) ||
        s.startsWith(LOCAL_PL_PREFIX)
}

/** Web `isBlankLocalPlaylistId`（playlist-edit.js:21）：自建空白本地单 `^local_pl_\d+$` */
fun isBlankLocalPlaylistId(id: String?): Boolean =
    id != null && BLANK_LOCAL_PLAYLIST_ID_RE.matches(id)

/**
 * Web `isEditablePlaylistId`（playlist-edit.js:27）：
 * 允许编辑名称与封面的歌单——自建空白单 / QQ·B站·YT 导入壳 / mix 分享导入单 / 网易云数值单；
 * 排除 `single_song_*` / `saved_queue_*` / `local_uploads`。
 */
fun isEditablePlaylistId(id: String?): Boolean {
    val s = id ?: return false
    return BLANK_LOCAL_PLAYLIST_ID_RE.matches(s) ||
        PROVIDER_SHELL_ID_RE.matches(s) ||
        MIX_PLAYLIST_ID_RE.matches(s) ||
        (NETEASE_ID_BOUNDED_RE.matches(s) && !ALL_ZEROS_RE.matches(s))
}

/**
 * Web `isEphemeralPlaylistId`（predicates.js:126-128）：single_song_/saved_queue_
 * 前缀的单是「播放行为的产物」（分享壳/队列快照）——推送面闸用：
 * `SyncRepository.sendableChanges` 对 dirty ephemeral 行跳过不发
 *（web `buildChanges` `isEphemeralPlaylistId→continue` 同口径）。
 */
fun isEphemeralPlaylistId(id: String?): Boolean {
    val s = id ?: return false
    return s.startsWith(SINGLE_SONG_PREFIX) || s.startsWith(SAVED_QUEUE_PREFIX)
}

/** 追加结果——前四值与 web `appendSongToLibraryPlaylist` 返回词同形；NOT_FOUND 为 repo 层行缺失补值 */
enum class PlaylistAppendResult { ADDED, RESTORED, EXISTS, NOT_FOUND, INVALID }

/** 封面编辑模式——对齐 Web `updateLocalPlaylist` 的 keep / clear / url 三态 */
enum class PlaylistCoverMode { KEEP, CLEAR, URL }

data class PlaylistEditInput(
    val name: String,
    val coverMode: PlaylistCoverMode = PlaylistCoverMode.KEEP,
    val coverUrl: String = "",
)

enum class PlaylistUpdateError { NOT_EDITABLE, EMPTY_NAME, DUPLICATE_NAME, BAD_COVER, NOT_FOUND, INVALID }

data class PlaylistCoverCandidate(
    val url: String,
    val label: String,
)

/** 曲目元数据编辑载荷——对齐 Web `SongFormDialog` 4 字段 */
data class TrackMetaPatch(
    val name: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
)

/** 按 Unicode 码点安全截断，不在 emoji 代理对中间切断（对齐 Web `[...str].slice(0, max).join('')`） */
internal fun sliceCodePoints(input: String, maxCodePoints: Int): String {
    if (maxCodePoints <= 0 || input.isEmpty()) return ""
    var count = 0
    var i = 0
    while (i < input.length && count < maxCodePoints) {
        val ch = input[i]
        i += if (ch.isHighSurrogate() && i + 1 < input.length && input[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return input.substring(0, i)
}

/** 对齐 Web `normalizePlaylistName`（playlist-edit.js:46）：trim 后按码点截 40，空串返回 null */
fun normalizePlaylistName(raw: String?): String? =
    sliceCodePoints(raw?.trim().orEmpty(), PLAYLIST_NAME_MAX_CODE_POINTS).takeIf { it.isNotEmpty() }

/**
 * 对齐 Web `createLocalPlaylist` 重名自动编号：
 * 精确匹配（区分大小写），命中时依次生成 `名(2)` / `名(3)`…，总长仍钳制在 40 码点内。
 */
data class ResolvedPlaylistName(
    val name: String,
    val autoNumbered: Boolean,
)

fun resolveUniquePlaylistName(raw: String?, existingNames: Collection<String>): ResolvedPlaylistName? {
    val base = normalizePlaylistName(raw) ?: return null
    val taken = existingNames.toSet()
    if (base !in taken) return ResolvedPlaylistName(base, autoNumbered = false)
    var i = 2
    while (true) {
        val suffix = "($i)"
        val candidate = sliceCodePoints(base, PLAYLIST_NAME_MAX_CODE_POINTS - suffix.length) + suffix
        if (candidate !in taken) return ResolvedPlaylistName(candidate, autoNumbered = true)
        i++
    }
}

/**
 * 对齐 Web `acceptCoverUrl`（playlist-edit.js:85）：
 * - 拒绝空串、超 500 字符、含空白/反斜杠、`//` 协议相对、带 userinfo；
 * - 放行本服 `file_` 封面工件（相对形或无凭据 http(s)，query 须含 `kind=cover` & `playlistId=local_uploads`）；
 * - 放行白名单 `IMG_PROXY_HOSTS` 的默认端口 http(s) 绝对 URL。
 */
fun acceptCoverUrl(raw: String?): String? {
    val url = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (url.length > PLAYLIST_COVER_URL_MAX_LENGTH) return null
    if (url.any { it.isWhitespace() || it == '\\' }) return null
    if (url.startsWith("//")) return null
    if (url.startsWith("/")) {
        val parsed = platformParseHttpUrl("http://cover-parse.invalid$url") ?: return null
        if (parsed.host != "cover-parse.invalid" || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return null
        }
        return if (isLocalFileCover(parsed.encodedPath, parsed.queryParameter("kind"), parsed.queryParameter("playlistId"))) {
            url
        } else {
            null
        }
    }
    val parsed = platformParseHttpUrl(url) ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    val canonical = canonicalAbsoluteCover(url, parsed.scheme, parsed.host)
    if (isLocalFileCover(parsed.encodedPath, parsed.queryParameter("kind"), parsed.queryParameter("playlistId"))) {
        return canonical
    }
    if (parsed.isDefaultPort() && isImgProxyHost(parsed.host)) {
        return canonical
    }
    return null
}

private fun isLocalFileCover(encodedPath: String, kind: String?, playlistId: String?): Boolean =
    FILE_COVER_PATH_RE.matches(encodedPath) && kind == "cover" && playlistId == "local_uploads"

private fun canonicalAbsoluteCover(rawUrl: String, scheme: String, host: String): String {
    val schemeSep = rawUrl.indexOf("://")
    if (schemeSep < 0) return rawUrl
    val afterScheme = rawUrl.substring(schemeSep + 3)
    val suffixStart = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
    val authority = if (suffixStart >= 0) afterScheme.substring(0, suffixStart) else afterScheme
    val suffix = if (suffixStart >= 0) afterScheme.substring(suffixStart) else ""
    return "${scheme.lowercase()}://${authority.lowercase()}$suffix"
}

/** 对齐 Web `trackCoverCandidates`（playlist-edit.js:111）：从曲目列表提取最多 12 个合法唯一封面 */
fun trackCoverCandidates(tracks: List<Track>, limit: Int = 12): List<PlaylistCoverCandidate> {
    val out = ArrayList<PlaylistCoverCandidate>(minOf(tracks.size, limit))
    val seen = HashSet<String>()
    for (t in tracks) {
        val raw = (t.picUrl ?: t.albumOrNull?.picUrl)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val accepted = acceptCoverUrl(raw) ?: continue
        if (!seen.add(accepted)) continue
        out += PlaylistCoverCandidate(accepted, t.name.ifBlank { "未命名" })
        if (out.size >= limit) break
    }
    return out
}

/**
 * 解析时长输入（对齐 Web `SongFormDialog` `parseDurationMs`）：
 * 空白 → 0L（自动）；支持 `mm:ss`、`h:mm:ss` 或纯秒数；非法返回 null。
 */
fun parseDurationMsInput(raw: String): Long? {
    val s = raw.trim()
    if (s.isEmpty()) return 0L
    if (':' !in s) {
        val sec = s.toLongOrNull()?.takeIf { it >= 0L } ?: return null
        return sec * 1000L
    }
    val parts = s.split(':')
    if (parts.size !in 2..3) return null
    val nums = parts.map { p -> p.toLongOrNull()?.takeIf { it >= 0L } ?: return null }
    val totalSec = when (nums.size) {
        2 -> {
            if (nums[1] >= 60L) return null
            nums[0] * 60L + nums[1]
        }
        else -> {
            if (nums[1] >= 60L || nums[2] >= 60L) return null
            nums[0] * 3600L + nums[1] * 60L + nums[2]
        }
    }
    return totalSec * 1000L
}

/**
 * 对齐 Web `groupTracksByArtist`（track-order.js:83）：
 * 主唱名聚类（拉丁组先行、组内稳定保持原相对序、无名沉尾）。
 */
fun groupTracksByArtist(tracks: List<Track>): List<Track> {
    if (tracks.size < 2) return tracks
    return tracks.sortedWith { a, b ->
        val ka = a.ar.firstOrNull()?.name?.trim().orEmpty()
        val kb = b.ar.firstOrNull()?.name?.trim().orEmpty()
        when {
            ka.isEmpty() && kb.isEmpty() -> 0
            ka.isEmpty() -> 1
            kb.isEmpty() -> -1
            else -> {
                val la = ka[0].code in 0..0x7F
                val lb = kb[0].code in 0..0x7F
                if (la != lb) {
                    if (la) -1 else 1
                } else {
                    compareNaturalCaseInsensitive(ka, kb)
                }
            }
        }
    }
}

private fun compareNaturalCaseInsensitive(a: String, b: String): Int {
    var ia = 0
    var ib = 0
    while (ia < a.length && ib < b.length) {
        val ca = a[ia]
        val cb = b[ib]
        if (ca.isDigit() && cb.isDigit()) {
            var ea = ia
            while (ea < a.length && a[ea].isDigit()) ea++
            var eb = ib
            while (eb < b.length && b[eb].isDigit()) eb++
            val na = a.substring(ia, ea).trimStart('0')
            val nb = b.substring(ib, eb).trimStart('0')
            val cmp = if (na.length != nb.length) na.length.compareTo(nb.length) else na.compareTo(nb)
            if (cmp != 0) return cmp
            ia = ea
            ib = eb
        } else {
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            ia++
            ib++
        }
    }
    return a.length.compareTo(b.length)
}

/**
 * `PlaylistDoc`（读侧合并）的写侧对称件——Web `usePlaylistLibrary.js` 全量歌单/曲目 CRUD
 * 的纯函数移植（新增/编辑歌单、追加/移除/编辑/重排曲目）。doc 未知字段一律保真，JVM/iOS 共用。
 */
object PlaylistDocEdit {

    data class Outcome(
        val result: PlaylistAppendResult,
        val doc: JsonObject,
        val trackCount: Int,
    )

    data class UpdateOutcome(
        val ok: Boolean,
        val changed: Boolean,
        val doc: JsonObject,
        val name: String,
        val displayCoverImgUrl: String?,
        val error: PlaylistUpdateError? = null,
    )

    data class RemoveTrackOutcome(
        val removed: Boolean,
        val doc: JsonObject,
        val trackCount: Int,
        val displayCoverImgUrl: String?,
    )

    data class EditTrackOutcome(
        val hit: Boolean,
        val changed: Boolean,
        val doc: JsonObject,
    )

    data class ReorderTracksOutcome(
        val changed: Boolean,
        val doc: JsonObject,
        val displayCoverImgUrl: String?,
    )

    /** 构造空白本地单文档（对齐 Web `createLocalPlaylist` L1042-1050） */
    fun newBlankLocalPlaylistDoc(playlistId: String, name: String, now: Long): JsonObject =
        buildJsonObject {
            put("id", playlistId)
            put("name", name)
            put("coverImgUrl", "")
            put("creator", buildJsonObject { put("nickname", "我") })
            put("trackCount", 0)
            put("tracks", buildJsonArray {})
            put("isLocal", true)
            put("updatedAt", now)
        }

    fun appendTrackToDoc(
        doc: JsonObject,
        playlistId: String,
        entry: JsonObject,
        now: Long,
        json: Json,
    ): Outcome {
        val sid = (entry["id"] as? JsonPrimitive)?.contentOrNull
        if (sid.isNullOrEmpty()) {
            return Outcome(PlaylistAppendResult.INVALID, doc, effectiveTrackCount(doc))
        }

        val isLocal = isLocalPlaylistId(playlistId)
        val removedIds = stringIdSet(doc["removedTrackIds"])
        val remoteIds = stringIdSet(doc["lastRemoteIds"])
        val inTracks = trackIdIn(doc["tracks"], sid)
        val inAdded = trackIdIn(doc["addedTracks"], sid)
        if (sid in removedIds && (sid in remoteIds || (!isLocal && (inTracks || inAdded)))) {
            val out = doc.toMutableMap()
            out["removedTrackIds"] = JsonArray(
                (doc["removedTrackIds"] as? JsonArray).orEmpty()
                    .filter { (it as? JsonPrimitive)?.contentOrNull != sid },
            )
            // Pre-existing docs that already hold sid in addedTracks + removedTrackIds
            // self-heal by stripping the tombstone without double-incrementing trackCount.
            val nextCount = if (inAdded && sid !in remoteIds && !inTracks) {
                effectiveTrackCount(doc)
            } else {
                effectiveTrackCount(doc) + 1
            }
            out["trackCount"] = JsonPrimitive(nextCount)
            stampWrite(out, playlistId, now)
            return Outcome(PlaylistAppendResult.RESTORED, JsonObject(out), nextCount)
        }

        if (inTracks || inAdded || sid in remoteIds) {
            return Outcome(PlaylistAppendResult.EXISTS, doc, effectiveTrackCount(doc))
        }

        val out = doc.toMutableMap()
        if (isLocal) {
            out["tracks"] = JsonArray((doc["tracks"] as? JsonArray).orEmpty() + entry)
        } else {
            out["addedTracks"] = JsonArray((doc["addedTracks"] as? JsonArray).orEmpty() + entry)
            // Never allow sid to coexist in addedTracks and removedTrackIds: when
            // lastRemoteIds is absent/stale, PlaylistDoc.parse would drop sid from both
            // fetched (tombstoned) and addedTracks (deduped against fetchedIds).
            if (sid in removedIds) {
                out["removedTrackIds"] = JsonArray(
                    (doc["removedTrackIds"] as? JsonArray).orEmpty()
                        .filter { (it as? JsonPrimitive)?.contentOrNull != sid },
                )
            }
            val overrides = doc["trackOverrides"] as? JsonObject
            if (overrides != null && sid in overrides) {
                out["trackOverrides"] = JsonObject(overrides.toMutableMap().apply { remove(sid) })
            }
        }
        val nextCount = effectiveTrackCount(doc) + 1
        out["trackCount"] = JsonPrimitive(nextCount)
        stampWrite(out, playlistId, now)
        return Outcome(PlaylistAppendResult.ADDED, JsonObject(out), nextCount)
    }

    /**
     * 对齐 Web `updateLocalPlaylist`（usePlaylistLibrary.js:1063-1182）：
     * - 改名：非空白单原名未改时允许超 40 码点；改回 `originName` 时清 `nameCustom`/`originName`；
     * - 封面：`KEEP` 不动，`CLEAR` 空白单清 `coverCustom`+`coverImgUrl=""` / 非空白单恢复 `originCoverImgUrl`，
     *   `URL` 校验后写 `coverImgUrl`+`coverCustom=true`（非空白单首次改保留 `originCoverImgUrl`）。
     */
    fun updatePlaylistDoc(
        doc: JsonObject,
        playlistId: String,
        input: PlaylistEditInput,
        otherPlaylistNames: Collection<String>,
        now: Long,
    ): UpdateOutcome {
        val currentName = (doc["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val currentDisplayCover = PlaylistDoc.displayCoverOf(doc, playlistId)
        if (!isEditablePlaylistId(playlistId)) {
            return UpdateOutcome(false, false, doc, currentName, currentDisplayCover, PlaylistUpdateError.NOT_EDITABLE)
        }
        val isBlank = isBlankLocalPlaylistId(playlistId)
        val rawTrimmedName = input.name.trim()
        if (rawTrimmedName.isEmpty()) {
            return UpdateOutcome(false, false, doc, currentName, currentDisplayCover, PlaylistUpdateError.EMPTY_NAME)
        }

        val nameCustom = (doc["nameCustom"] as? JsonPrimitive)?.booleanOrNull == true
        val hasOriginName = "originName" in doc
        val originName = (doc["originName"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val nameUnchanged = !isBlank && rawTrimmedName == currentName.trim()
        val restoreOriginName = !isBlank && !nameUnchanged && nameCustom && hasOriginName &&
            rawTrimmedName == originName.trim()

        val resolvedName = when {
            nameUnchanged -> currentName
            restoreOriginName -> originName
            else -> normalizePlaylistName(rawTrimmedName)
                ?: return UpdateOutcome(false, false, doc, currentName, currentDisplayCover, PlaylistUpdateError.EMPTY_NAME)
        }
        if (resolvedName in otherPlaylistNames) {
            return UpdateOutcome(false, false, doc, currentName, currentDisplayCover, PlaylistUpdateError.DUPLICATE_NAME)
        }

        val nextCover = when (input.coverMode) {
            PlaylistCoverMode.URL -> acceptCoverUrl(input.coverUrl)
                ?: return UpdateOutcome(false, false, doc, currentName, currentDisplayCover, PlaylistUpdateError.BAD_COVER)
            else -> ""
        }

        val coverCustom = (doc["coverCustom"] as? JsonPrimitive)?.booleanOrNull == true
        val existingCover = (doc["coverImgUrl"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val existingPicUrl = (doc["picUrl"] as? JsonPrimitive)?.contentOrNull
        val hasPicUrl = "picUrl" in doc
        val existingOriginCover = (doc["originCoverImgUrl"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val restoredCover = when {
            isBlank -> ""
            coverCustom -> existingOriginCover
            else -> existingCover
        }
        val storedCover = if (input.coverMode == PlaylistCoverMode.URL) nextCover else restoredCover
        val picDirty = input.coverMode != PlaylistCoverMode.KEEP && hasPicUrl && existingPicUrl != storedCover
        val coverSame = when (input.coverMode) {
            PlaylistCoverMode.KEEP -> true
            PlaylistCoverMode.URL -> coverCustom && existingCover == nextCover && !picDirty
            PlaylistCoverMode.CLEAR ->
                "coverCustom" !in doc &&
                    (isBlank || "originCoverImgUrl" !in doc) &&
                    existingCover == storedCover &&
                    !picDirty
        }
        val nameChanged = resolvedName != currentName
        if (!nameChanged && coverSame) {
            return UpdateOutcome(true, false, doc, currentName, currentDisplayCover)
        }

        val out = doc.toMutableMap()
        out["name"] = JsonPrimitive(resolvedName)
        if (!isBlank && nameChanged) {
            if (restoreOriginName) {
                out.remove("nameCustom")
                out.remove("originName")
            } else {
                if (!nameCustom) out["originName"] = JsonPrimitive(currentName)
                out["nameCustom"] = JsonPrimitive(true)
            }
        }
        when (input.coverMode) {
            PlaylistCoverMode.KEEP -> Unit
            PlaylistCoverMode.URL -> {
                if (!isBlank && !coverCustom) {
                    val prevOrigin = existingCover.ifEmpty { existingPicUrl.orEmpty() }
                    out["originCoverImgUrl"] = JsonPrimitive(prevOrigin)
                }
                out["coverImgUrl"] = JsonPrimitive(nextCover)
                out["coverCustom"] = JsonPrimitive(true)
                if (hasPicUrl) out["picUrl"] = JsonPrimitive(nextCover)
            }
            PlaylistCoverMode.CLEAR -> {
                out["coverImgUrl"] = JsonPrimitive(storedCover)
                out.remove("coverCustom")
                if (!isBlank) out.remove("originCoverImgUrl")
                if (hasPicUrl) out["picUrl"] = JsonPrimitive(storedCover)
            }
        }
        stampWrite(out, playlistId, now)
        val finalDoc = JsonObject(out)
        return UpdateOutcome(
            ok = true,
            changed = true,
            doc = finalDoc,
            name = resolvedName,
            displayCoverImgUrl = PlaylistDoc.displayCoverOf(finalDoc, playlistId),
        )
    }

    /**
     * 对齐 Web `removeSongFromPlaylist`（usePlaylistLibrary.js:803-839）：
     * - 本地单：从 `tracks` 过滤 `songId`，`trackCount = tracks.size`；
     * - 远端单：`addedTracks` 命中则过滤（若 `lastRemoteIds` 同含则补墓碑）；否则追加 `removedTrackIds`。
     * 不清理 `trackOrder`（维持 Web 墓碑恢复回原槽语义）。
     */
    fun removeTrackFromDoc(
        doc: JsonObject,
        playlistId: String,
        songId: String,
        currentVisibleCount: Int,
        now: Long,
        knownRemoteTrack: Boolean = false,
    ): RemoveTrackOutcome {
        if (songId.isBlank()) {
            return RemoveTrackOutcome(false, doc, effectiveTrackCount(doc), PlaylistDoc.displayCoverOf(doc, playlistId))
        }
        val out = doc.toMutableMap()
        if (isLocalPlaylistId(playlistId)) {
            val prevTracks = (doc["tracks"] as? JsonArray).orEmpty()
            val nextTracks = prevTracks.filter {
                ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull != songId
            }
            if (nextTracks.size == prevTracks.size) {
                return RemoveTrackOutcome(false, doc, effectiveTrackCount(doc), PlaylistDoc.displayCoverOf(doc, playlistId))
            }
            out["tracks"] = JsonArray(nextTracks)
            out["trackCount"] = JsonPrimitive(nextTracks.size)
            stampWrite(out, playlistId, now)
            val finalDoc = JsonObject(out)
            return RemoveTrackOutcome(true, finalDoc, nextTracks.size, PlaylistDoc.displayCoverOf(finalDoc, playlistId))
        }

        val prevAdded = (doc["addedTracks"] as? JsonArray).orEmpty()
        val inAdded = prevAdded.any {
            ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull == songId
        }
        val prevRemoteArr = (doc["lastRemoteIds"] as? JsonArray).orEmpty()
        val remoteIds = stringIdSet(doc["lastRemoteIds"])
        val isRemoteMember = knownRemoteTrack || songId in remoteIds
        val prevRemoved = (doc["removedTrackIds"] as? JsonArray).orEmpty()
        val alreadyRemoved = prevRemoved.any { (it as? JsonPrimitive)?.contentOrNull == songId }
        if (inAdded) {
            out["addedTracks"] = JsonArray(
                prevAdded.filter {
                    ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull != songId
                },
            )
            if (isRemoteMember && !alreadyRemoved) {
                out["removedTrackIds"] = JsonArray(prevRemoved + JsonPrimitive(songId))
            }
        } else {
            if (alreadyRemoved) {
                return RemoveTrackOutcome(false, doc, effectiveTrackCount(doc), PlaylistDoc.displayCoverOf(doc, playlistId))
            }
            out["removedTrackIds"] = JsonArray(prevRemoved + JsonPrimitive(songId))
        }
        // 已知属于远端成员的曲目补录进 lastRemoteIds，确保后续重新加入时能走 RESTORED 摘除墓碑而非隐身
        if (knownRemoteTrack && songId !in remoteIds) {
            out["lastRemoteIds"] = JsonArray(prevRemoteArr + JsonPrimitive(songId))
        }
        val nextCount = if (currentVisibleCount > 0) {
            (currentVisibleCount - 1).coerceAtLeast(0)
        } else {
            (effectiveTrackCount(doc) - 1).coerceAtLeast(0)
        }
        out["trackCount"] = JsonPrimitive(nextCount)
        stampWrite(out, playlistId, now)
        val finalDoc = JsonObject(out)
        return RemoveTrackOutcome(true, finalDoc, nextCount, PlaylistDoc.displayCoverOf(finalDoc, playlistId))
    }

    /**
     * 对齐 Web `applyTrackEdit`（usePlaylistLibrary.js:1272-1350）：
     * - 本地单：就地修改 `tracks`（有改动才写 `custom=true`）；
     * - 远端单 `addedTracks` 成员：就地修改并清理同 id 旧 `trackOverrides`；
     * - 远端单原生曲：写入 `trackOverrides[sid]`（无改动不落死键）。
     */
    fun editTrackInDoc(
        doc: JsonObject,
        playlistId: String,
        songId: String,
        patch: TrackMetaPatch,
        remoteTrack: Track? = null,
        now: Long,
    ): EditTrackOutcome {
        val nextName = patch.name.trim()
        if (songId.isBlank() || nextName.isEmpty()) {
            return EditTrackOutcome(hit = false, changed = false, doc = doc)
        }
        val nextArtistRaw = patch.artist.trim()
        val nextArtist = nextArtistRaw.ifEmpty { "未知艺术家" }
        val nextAlbum = patch.album.trim()
        val nextDurationMs = patch.durationMs.coerceAtLeast(0L)

        fun applyInPlace(arr: JsonArray): Pair<JsonArray, Pair<Boolean, Boolean>> {
            var hit = false
            var changed = false
            val updated = arr.map { el ->
                val obj = el as? JsonObject ?: return@map el
                if ((obj["id"] as? JsonPrimitive)?.contentOrNull != songId) return@map el
                hit = true
                val curName = (obj["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val curArtists = (obj["ar"] as? JsonArray).orEmpty()
                    .mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
                    .filter { it.isNotEmpty() }
                    .joinToString(", ")
                    .ifEmpty { "未知艺术家" }
                val curAlObj = (obj["al"] as? JsonObject) ?: (obj["album"] as? JsonObject)
                val curAlbum = (curAlObj?.get("name") as? JsonPrimitive)?.contentOrNull
                    ?: (obj["al"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["album"] as? JsonPrimitive)?.contentOrNull
                    ?: ""
                val curDt = (obj["dt"] as? JsonPrimitive)?.longOrNull
                    ?: (obj["duration"] as? JsonPrimitive)?.longOrNull
                        ?.let { if (it < 100_000L) it * 1000L else it }
                    ?: 0L
                val itemChanged = curName != nextName ||
                    curArtists != nextArtist ||
                    curAlbum != nextAlbum ||
                    curDt != nextDurationMs
                if (!itemChanged) return@map el
                changed = true
                val m = obj.toMutableMap()
                m["name"] = JsonPrimitive(nextName)
                m["ar"] = buildJsonArray { add(buildJsonObject { put("name", nextArtist) }) }
                val alMap = curAlObj?.toMutableMap() ?: mutableMapOf()
                alMap["name"] = JsonPrimitive(nextAlbum)
                m["al"] = JsonObject(alMap)
                m["dt"] = JsonPrimitive(nextDurationMs)
                m["custom"] = JsonPrimitive(true)
                JsonObject(m)
            }
            return JsonArray(updated) to (hit to changed)
        }

        val out = doc.toMutableMap()
        if (isLocalPlaylistId(playlistId)) {
            val prevTracks = doc["tracks"] as? JsonArray ?: return EditTrackOutcome(false, false, doc)
            val (nextTracks, status) = applyInPlace(prevTracks)
            val (hit, changed) = status
            if (!hit || !changed) return EditTrackOutcome(hit, false, doc)
            out["tracks"] = nextTracks
            stampWrite(out, playlistId, now)
            return EditTrackOutcome(hit = true, changed = true, doc = JsonObject(out))
        }

        val prevAdded = doc["addedTracks"] as? JsonArray
        if (prevAdded != null) {
            val (nextAdded, status) = applyInPlace(prevAdded)
            val (hit, changed) = status
            if (hit) {
                val overrides = doc["trackOverrides"] as? JsonObject
                val droppedOverride = overrides != null && songId in overrides
                if (!changed && !droppedOverride) return EditTrackOutcome(true, false, doc)
                out["addedTracks"] = nextAdded
                if (droppedOverride) {
                    out["trackOverrides"] = JsonObject(overrides.toMutableMap().apply { remove(songId) })
                }
                stampWrite(out, playlistId, now)
                return EditTrackOutcome(hit = true, changed = true, doc = JsonObject(out))
            }
        }

        val remoteIds = stringIdSet(doc["lastRemoteIds"])
        val memberOf = remoteTrack != null || songId in remoteIds || trackIdIn(doc["tracks"], songId)
        if (!memberOf) return EditTrackOutcome(hit = false, changed = false, doc = doc)

        val overrides = doc["trackOverrides"] as? JsonObject
        val prevOverride = overrides?.get(songId) as? JsonObject
        if (remoteTrack != null) {
            val eff = PlaylistDoc.applyTrackOverrides(remoteTrack, prevOverride)
            val effArtist = eff.artistsText
            val effAlbum = eff.albumName.orEmpty()
            val unchanged = eff.name == nextName &&
                effArtist == nextArtist &&
                effAlbum == nextAlbum &&
                eff.durationMs == nextDurationMs
            if (unchanged) return EditTrackOutcome(hit = true, changed = false, doc = doc)
        }

        val nextEntry = (prevOverride?.toMutableMap() ?: mutableMapOf()).apply {
            put("name", JsonPrimitive(nextName))
            put("artist", JsonPrimitive(nextArtistRaw))
            put("album", JsonPrimitive(nextAlbum))
            put("durationMs", JsonPrimitive(nextDurationMs))
        }
        val nextOverrides = (overrides?.toMutableMap() ?: mutableMapOf()).apply {
            put(songId, JsonObject(nextEntry))
        }
        out["trackOverrides"] = JsonObject(nextOverrides)
        stampWrite(out, playlistId, now)
        return EditTrackOutcome(hit = true, changed = true, doc = JsonObject(out))
    }

    /**
     * 对齐 Web `applySongsOrder`（usePlaylistLibrary.js:846-869）：
     * - 本地单：按 `orderedIds` 重排 `tracks`（未命中项保持原相对序坠尾）；
     * - 远端单：写入 `trackOrder = orderedIds`。
     */
    fun reorderTracksInDoc(
        doc: JsonObject,
        playlistId: String,
        orderedIds: List<String>,
        now: Long,
    ): ReorderTracksOutcome {
        val cleanIds = orderedIds.filter { it.isNotBlank() }
        val out = doc.toMutableMap()
        if (isLocalPlaylistId(playlistId)) {
            val prevTracks = (doc["tracks"] as? JsonArray).orEmpty()
            if (prevTracks.size < 2) {
                return ReorderTracksOutcome(false, doc, PlaylistDoc.displayCoverOf(doc, playlistId))
            }
            val pos = HashMap<String, Int>(cleanIds.size)
            cleanIds.forEachIndexed { idx, id -> if (id !in pos) pos[id] = idx }
            val listed = ArrayList<Pair<JsonElement, Int>>(prevTracks.size)
            val unlisted = ArrayList<JsonElement>()
            for (el in prevTracks) {
                val id = ((el as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
                val p = id?.let { pos[it] }
                if (p == null) unlisted += el else listed += el to p
            }
            listed.sortBy { it.second }
            val reordered = listed.map { it.first } + unlisted
            if (reordered == prevTracks) {
                return ReorderTracksOutcome(false, doc, PlaylistDoc.displayCoverOf(doc, playlistId))
            }
            out["tracks"] = JsonArray(reordered)
            stampWrite(out, playlistId, now)
            val finalDoc = JsonObject(out)
            return ReorderTracksOutcome(true, finalDoc, PlaylistDoc.displayCoverOf(finalDoc, playlistId))
        }

        val prevOrder = (doc["trackOrder"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (prevOrder == cleanIds) {
            return ReorderTracksOutcome(false, doc, PlaylistDoc.displayCoverOf(doc, playlistId))
        }
        out["trackOrder"] = JsonArray(cleanIds.map(::JsonPrimitive))
        stampWrite(out, playlistId, now)
        val finalDoc = JsonObject(out)
        return ReorderTracksOutcome(true, finalDoc, PlaylistDoc.displayCoverOf(finalDoc, playlistId))
    }

    /**
     * `Track → slimTrack JsonObject`——持久化瘦身白名单，单源委托 `HistoryDocCodec.slimTrack`。
     */
    fun slimTrackJson(track: Track, json: Json): JsonObject =
        HistoryDocCodec.slimTrack(track, json)

    /** 写分支共用簿记：内容变盖当前刻 + `id` 键缺席/空值补 playlistId */
    private fun stampWrite(out: MutableMap<String, JsonElement>, playlistId: String, now: Long) {
        out["updatedAt"] = JsonPrimitive(now)
        if ((out["id"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) {
            out["id"] = JsonPrimitive(playlistId)
        }
    }

    /** web `(pl.trackCount ?? pl.tracks?.length ?? 0)` 回退链 */
    private fun effectiveTrackCount(doc: JsonObject): Int =
        (doc["trackCount"] as? JsonPrimitive)?.intOrNull
            ?: (doc["tracks"] as? JsonArray)?.size ?: 0

    /** id 集合：数字/字符串元素一律归一为串（web `String(id)` 口径） */
    private fun stringIdSet(el: JsonElement?): Set<String> =
        (el as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .toSet()

    /** tracks/addedTracks 数组成员 id 命中（`String(t.id)` 同口径归一） */
    private fun trackIdIn(el: JsonElement?, sid: String): Boolean =
        (el as? JsonArray).orEmpty().any {
            ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull == sid
        }
}
