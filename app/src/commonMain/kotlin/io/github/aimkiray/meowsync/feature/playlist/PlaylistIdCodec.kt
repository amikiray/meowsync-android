package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE

/**
 * §13.1 `playlist/{id}` 路由 id 编解码——`<scope>_<raw>` 三前缀：
 * - `lib_<webId>`：同步用户歌单（synced_playlist 行 id，如 `local_pl_*`/网易数字 id）
 * - `srv_<dbId>`：服务端歌单（GET /playlists 行 id；local_uploads 伪单同此形态）
 * - `nc_<neteaseId>`：远端未导入网易云歌单（搜索结果进入）
 *
 * 纯函数（JVM 可测）。raw 部分可含 `_`（`local_pl_yt_xxx`），仅按首个前缀切分。
 */
object PlaylistIdCodec {

    enum class Scope(val prefix: String) {
        LIB("lib_"), SRV("srv_"), NC("nc_"),
    }

    /** 解码结果；[encoded] 回编码（恒等 round-trip 于 decode(encode)=同值） */
    data class Ref(val scope: Scope, val raw: String) {
        val encoded: String get() = encode(scope, raw)
    }

    fun encode(scope: Scope, raw: String): String = scope.prefix + raw

    fun encodeLib(webId: String): String = encode(Scope.LIB, webId)
    fun encodeSrv(dbId: Long): String = encode(Scope.SRV, dbId.toString())
    fun encodeNc(neteaseId: String): String = encode(Scope.NC, neteaseId)

    /** 非法形态（空前缀命中但 raw 空 / 未知前缀）→ null，调用侧落错误态 */
    fun decode(encoded: String): Ref? {
        for (scope in Scope.entries) {
            if (encoded.startsWith(scope.prefix)) {
                val raw = encoded.removePrefix(scope.prefix)
                return if (raw.isBlank()) null else Ref(scope, raw)
            }
        }
        return null
    }

    private val ID_PARAM_RE = Regex("[?&#]id=(\\d+)")

    /**
     * archives「从网易云 ID 导入」输入归一：接受裸数字 id 或
     * `music.163.com/playlist?id=xxx` / 分享短链。
     * 链接形态优先锚 `?id=`/`&id=`/`#id=` 参数名提取（防 userid 等杂散
     * 数字段抢跑），裸数字段（≥4 位）仅作自由文本兜底。
     */
    fun parseNeteasePlaylistIdInput(input: String): String? {
        val trimmed = input.trim()
        if (NETEASE_ID_RE.matches(trimmed)) return trimmed
        ID_PARAM_RE.find(trimmed)?.groupValues?.get(1)?.let { return it }
        return Regex("\\d{4,}").find(trimmed)?.value
    }
}
