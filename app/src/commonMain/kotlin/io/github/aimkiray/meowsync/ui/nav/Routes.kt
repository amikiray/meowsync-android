package io.github.aimkiray.meowsync.ui.nav

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * §13.1 路由表——类型安全路由（Navigation 2.9 `@Serializable` 对象路由）。
 *
 * `@SerialName` 与规格路由字符串逐字对齐：对象路由 pattern 即 serialName
 *（`playlist` → `playlist/{id}`，`login` → `login?setup={setup}`——可选参数
 * 落查询串）。U7 各屏以字符串路由跳转（`NavTarget("home")` /
 * `"login?setup=true"`），同名 pattern 天然匹配。
 */
object Routes {
    /** 首次配置 server URL + ping 验证（U7 `feature/onboarding/`） */
    @Serializable
    @SerialName("onboarding")
    data object Onboarding

    /** 登录 / setup 双模：`login?setup=true`（U7 `feature/login/`） */
    @Serializable
    @SerialName("login")
    data class Login(val setup: Boolean = false)

    /** 双 Tab 主页：library（同步用户歌单 + 下载伪单）/ archives（/playlists） */
    @Serializable
    @SerialName("home")
    data object Home

    /** 歌单详情：`id` 为 PlaylistIdCodec 编码串（`lib_*`/`srv_*`/`nc_*`） */
    @Serializable
    @SerialName("playlist")
    data class Playlist(val id: String)

    /** 搜索页：suggest/hot/双 Tab 结果 */
    @Serializable
    @SerialName("search")
    data object Search

    /** 全屏播放页（U6 `feature/player/`） */
    @Serializable
    @SerialName("player")
    data object Player

    /** 队列页（U6） */
    @Serializable
    @SerialName("queue")
    data object Queue

    /** 歌词页（U6） */
    @Serializable
    @SerialName("lyrics")
    data object Lyrics

    /** 下载管理（U7 `feature/downloads/`） */
    @Serializable
    @SerialName("downloads")
    data object Downloads

    /** 设置（U7 `feature/settings/`） */
    @Serializable
    @SerialName("settings")
    data object Settings

    /** 播放历史（doc:meowsync-play-* 同步数据） */
    @Serializable
    @SerialName("history")
    data object History
}

/**
 * `currentRoute`（destination.route pattern 串，如 `playlist/{id}`、
 * `login?setup={setup}`）→ 路由基名（`playlist`/`login`）。显隐判定用。
 */
fun routeBase(route: String?): String? =
    route?.substringBefore('?')?.substringBefore('/')?.takeIf { it.isNotBlank() }
