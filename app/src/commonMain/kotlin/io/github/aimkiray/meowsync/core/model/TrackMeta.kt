package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.Serializable

@Serializable
data class TrackPrivilege(val fee: Int? = null)

@Serializable
data class BilibiliMeta(
    val bvid: String? = null, val cid: Long? = null,
    val page: Int? = null, val cover: String? = null,
    val author: String? = null, val title: String? = null,
)

@Serializable
data class YoutubeMeta(
    val videoId: String? = null, val author: String? = null,
    val authorClean: String? = null,
    /** wire 上带 title（web buildYouTubeSong 同字段）——检索喂料用 provider 原标题 */
    val title: String? = null,
)

@Serializable
data class QqMeta(
    val mid: String? = null, val mediaMid: String? = null,
    val payPlay: Boolean? = null, val vipOnly: Boolean? = null,
)

@Serializable
data class FileMeta(
    val hasCover: Boolean? = null, val coverV: Long? = null,
    val hasVideo: Boolean? = null, val ext: String? = null,
)
