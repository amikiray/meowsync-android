package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.ArtistListSerializer
import io.github.aimkiray.meowsync.core.util.FlexibleStringIdSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

/** §5.1 多来源单曲（wire 与 domain 合一） */
@Serializable
data class Track(
    @Serializable(with = FlexibleStringIdSerializer::class)
    val id: String,                          // "33894312" | "bv_BV1xx_p2" | "yt_xxx" | "qq_mid" | "file_..."
    val name: String = "",
    @Serializable(with = ArtistListSerializer::class)
    val ar: List<Artist> = emptyList(),      // 兼容元素为裸字符串的老数据
    val al: JsonElement? = null,             // 对象形或字符串形（老数据）——经 albumOrNull/albumName 归一
    val album: JsonElement? = null,          // 部分上游形态用 album 而非 al
    val picUrl: String? = null,
    val dt: Long? = null,                    // ms
    val duration: Long? = null,              // file_ 曲：媒体秒数；其他曲同 dt 兜底
    val fee: Int? = null,
    val privilege: TrackPrivilege? = null,
    @Serializable(with = FlexibleStringIdSerializer::class)
    val neteaseId: String? = null,           // wire 上可能是数字——与 id 同走柔性 id 序列化
    val bilibili: BilibiliMeta? = null,
    val youtube: YoutubeMeta? = null,
    val qq: QqMeta? = null,
    val file: FileMeta? = null,
    val custom: JsonElement? = null,         // Web 编辑曲目落 Boolean(true)，旧/扩展数据可为 JsonObject
) {
    val durationMs: Long get() = dt ?: duration?.let { if (it < 100000) it * 1000 else it } ?: 0L

    /** 归一后的专辑对象：al/album 两形取先；对象形 decode 为 Album */
    val albumOrNull: Album? get() = decodeAlbum(al) ?: decodeAlbum(album)

    val albumName: String? get() = (al as? JsonPrimitive)?.contentOrNull
        ?: (album as? JsonPrimitive)?.contentOrNull ?: albumOrNull?.name

    val artistsText: String
        get() = ar.mapNotNull { it.name }.ifEmpty { null }?.joinToString(", ") ?: "未知艺术家"

    /** §4.7 isVip 谓词 */
    val isVip: Boolean
        get() = fee == 1 || privilege?.fee == 1 || qq?.payPlay == true || qq?.vipOnly == true

    /** §4.7 isUnplayable 谓词（qq 曲在服务端 QQ 凭据登录态下视为可播） */
    fun isUnplayable(qqLoggedIn: Boolean): Boolean = isVip && !(qq != null && qqLoggedIn)

    companion object {
        private val albumJson = Json { ignoreUnknownKeys = true }

        /** 对象形→decode 为 Album；字符串形/其他→null（字符串走 albumName） */
        fun decodeAlbum(e: JsonElement?): Album? = when (e) {
            is JsonObject -> runCatching { albumJson.decodeFromJsonElement<Album>(e) }.getOrNull()
            else -> null
        }
    }
}
