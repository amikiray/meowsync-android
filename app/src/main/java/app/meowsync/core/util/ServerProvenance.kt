package app.meowsync.core.util

import app.meowsync.core.model.ServerPlaylist

/**
 * §4.8 服务端 `playlists` 行来源四类（行内徽标文案见 [tag]）：
 * - [NeteaseImport]：`neteasePlaylistId` 全数字——网易云歌单导入（上游可重拉）；
 * - [Mirror]：客户端下载本地歌单时服务端自动建的镜像行
 *   （`local_pl_*`/`saved_queue_*` 前缀 nid，及 null/未知 nid 兜底）；
 * - [Uploads]：`local_uploads` 上传资产伪单；
 * - [Default]：`isDefault=true` 默认歌单。
 */
enum class ServerProvenance(val tag: String) {
    NeteaseImport("网易云导入"),
    Mirror("镜像"),
    Uploads("上传资产"),
    Default("默认"),
}

/**
 * 行来源判定，优先级：Uploads（nid == `local_uploads`——字面量对齐
 * `PlayHistoryWriter.UPLOADS_PLAYLIST_ID`/Web `shared/predicates.js`，
 * 该 const 在 private companion 内不可达）> Default（`isDefault`）>
 * NeteaseImport（nid 全数字，`NETEASE_ID_RE`）> Mirror（其余——
 * `local_pl_*`/`saved_queue_*`/null nid 均归镜像兜底）。
 */
fun ServerPlaylist.provenance(): ServerProvenance = when {
    neteasePlaylistId == "local_uploads" -> ServerProvenance.Uploads
    isDefault -> ServerProvenance.Default
    neteasePlaylistId?.let { NETEASE_ID_RE.matches(it) } == true -> ServerProvenance.NeteaseImport
    else -> ServerProvenance.Mirror
}

/**
 * 服务端「从网易云重新拉取」可否走通：仅数字 nid 行有上游对应物——
 * 镜像/uploads/null nid 行服务端回 400，屏侧据此藏入口（VM 侧仍兜底守卫）。
 */
fun ServerPlaylist.refreshableByUpstream(): Boolean =
    neteasePlaylistId?.let { NETEASE_ID_RE.matches(it) } == true
