package io.github.aimkiray.meowsync.ui.ipod

import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.core.util.coverUrls
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Saveable Home pages that are not public routes. */
enum class IpodHomePage {
    Main,
    Music,
    CoverFlow,
    Playlists,
    Archives,
}

enum class IpodMenuId {
    Music,
    Settings,
    Shuffle,
    NowPlaying,
    CoverFlow,
    Playlists,
    Archives,
    History,
    Downloads,
    Search,
}

data class IpodMenuItem(
    val id: IpodMenuId,
    val label: String,
    val enabled: Boolean = true,
)

sealed class IpodMenuAction {
    data class OpenHomePage(val page: IpodHomePage) : IpodMenuAction()
    data object OpenSettings : IpodMenuAction()
    data object OpenSearch : IpodMenuAction()
    data object OpenHistory : IpodMenuAction()
    data object OpenDownloads : IpodMenuAction()
    data object OpenPlayer : IpodMenuAction()
    data object Shuffle : IpodMenuAction()
    data object None : IpodMenuAction()
}

object IpodMenuTree {
    const val MAIN_TITLE = "主菜单"
    const val MUSIC_TITLE = "音乐"
    const val COVER_FLOW_TITLE = "Cover Flow"
    const val COVER_FLOW_A11Y = "封面流"
    const val PLAYLISTS_TITLE = "我的歌单"
    const val ARCHIVES_TITLE = "云端下载"
    const val HISTORY_TITLE = "播放历史"
    const val DOWNLOADS_TITLE = "本机下载"
    const val SEARCH_TITLE = "搜索"
    const val SETTINGS_TITLE = "设置"
    const val SHUFFLE_TITLE = "随机播放"
    const val NOW_PLAYING_TITLE = "正在播放"
    const val PLAY_TITLE = "播放"
    const val OPTIONS_TITLE = "选项"
    const val SHUFFLE_PLAY_TITLE = "乱序"
    const val DOWNLOAD_TITLE = "下载"
    const val OPEN_TITLE = "打开"
    const val REFRESH_TITLE = "刷新"
    const val DELETE_TITLE = "删除"
    const val CANCEL_TITLE = "取消"
    const val PAUSE_TITLE = "暂停"
    const val RESUME_TITLE = "继续"
    const val RETRY_TITLE = "重试"
    const val DELETE_DOWNLOAD_TITLE = "删除已下载"
    const val QUEUE_TITLE = "队列"
    const val LYRICS_TITLE = "歌词"
    const val MORE_TITLE = "更多"
    const val SPEED_TITLE = "倍速"
    const val QUALITY_TITLE = "音质"
    const val DOWNLOADING_TITLE = "下载中"
    const val DOWNLOADED_TITLE = "已下载"
    const val SEARCH_TAB_SONGS = "tab:0"
    const val SEARCH_TAB_PLAYLISTS = "tab:1"
    const val SEARCH_TAB_TOGGLE = "tab:toggle"

    fun mainItems(nowPlayingEnabled: Boolean, shuffleEnabled: Boolean): List<IpodMenuItem> = listOf(
        IpodMenuItem(IpodMenuId.Music, MUSIC_TITLE),
        IpodMenuItem(IpodMenuId.Settings, SETTINGS_TITLE),
        IpodMenuItem(IpodMenuId.Shuffle, SHUFFLE_TITLE, enabled = shuffleEnabled),
        IpodMenuItem(IpodMenuId.NowPlaying, NOW_PLAYING_TITLE, enabled = nowPlayingEnabled),
    )

    fun musicItems(): List<IpodMenuItem> = listOf(
        IpodMenuItem(IpodMenuId.CoverFlow, COVER_FLOW_TITLE),
        IpodMenuItem(IpodMenuId.Playlists, PLAYLISTS_TITLE),
        IpodMenuItem(IpodMenuId.Archives, ARCHIVES_TITLE),
        IpodMenuItem(IpodMenuId.History, HISTORY_TITLE),
        IpodMenuItem(IpodMenuId.Downloads, DOWNLOADS_TITLE),
        IpodMenuItem(IpodMenuId.Search, SEARCH_TITLE),
    )

    fun activateMain(id: IpodMenuId, nowPlayingEnabled: Boolean): IpodMenuAction = when (id) {
        IpodMenuId.Music -> IpodMenuAction.OpenHomePage(IpodHomePage.Music)
        IpodMenuId.Settings -> IpodMenuAction.OpenSettings
        IpodMenuId.Shuffle -> IpodMenuAction.Shuffle
        IpodMenuId.NowPlaying ->
            if (nowPlayingEnabled) IpodMenuAction.OpenPlayer else IpodMenuAction.None
        else -> IpodMenuAction.None
    }

    fun activateMusic(id: IpodMenuId): IpodMenuAction = when (id) {
        IpodMenuId.CoverFlow -> IpodMenuAction.OpenHomePage(IpodHomePage.CoverFlow)
        IpodMenuId.Playlists -> IpodMenuAction.OpenHomePage(IpodHomePage.Playlists)
        IpodMenuId.Archives -> IpodMenuAction.OpenHomePage(IpodHomePage.Archives)
        IpodMenuId.History -> IpodMenuAction.OpenHistory
        IpodMenuId.Downloads -> IpodMenuAction.OpenDownloads
        IpodMenuId.Search -> IpodMenuAction.OpenSearch
        else -> IpodMenuAction.None
    }
}

/** Main = 0, Music = 1, Cover Flow / playlists / archives = 2. */
fun ipodHomeDepth(page: IpodHomePage): Int = when (page) {
    IpodHomePage.Main -> 0
    IpodHomePage.Music -> 1
    IpodHomePage.CoverFlow, IpodHomePage.Playlists, IpodHomePage.Archives -> 2
}

fun ipodRouteSplit(routeBase: String?): Boolean = routeBase == "settings"

fun firstEnabledIndex(enabled: List<Boolean>): Int =
    enabled.indexOfFirst { it }.let { if (it < 0) -1 else it }

/**
 * One step, skip disabled, clamp at both ends, no wrap.
 * [current] may be -1 (empty / all disabled).
 */
fun stepSelection(enabled: List<Boolean>, current: Int, delta: Int): Int {
    if (enabled.isEmpty() || enabled.none { it } || delta == 0) {
        return if (enabled.none { it }) -1 else current.coerceIn(-1, enabled.lastIndex)
    }
    val direction = if (delta > 0) 1 else -1
    var steps = kotlin.math.abs(delta)
    var index = current
    if (index !in enabled.indices || !enabled[index]) {
        index = nearestEnabled(enabled, if (index < 0) 0 else index)
        if (index < 0) return -1
        steps--
        if (steps == 0) return index
    }
    repeat(steps) {
        var next = index + direction
        while (next in enabled.indices && !enabled[next]) next += direction
        if (next !in enabled.indices) return index
        index = next
    }
    return index
}

fun nearestEnabled(enabled: List<Boolean>, around: Int): Int {
    if (enabled.isEmpty()) return -1
    val start = around.coerceIn(0, enabled.lastIndex)
    if (enabled[start]) return start
    var radius = 1
    while (true) {
        val lo = start - radius
        val hi = start + radius
        val loOk = lo >= 0
        val hiOk = hi <= enabled.lastIndex
        if (!loOk && !hiOk) return -1
        if (loOk && enabled[lo]) return lo
        if (hiOk && enabled[hi]) return hi
        radius++
    }
}

fun preserveSelection(ids: List<String>, enabled: List<Boolean>, previousId: String?): Int {
    if (ids.isEmpty() || enabled.none { it }) return -1
    val at = previousId?.let { id -> ids.indexOf(id).takeIf { it >= 0 } }
    return if (at != null) nearestEnabled(enabled, at) else firstEnabledIndex(enabled)
}

class WheelStepGate(
    private val windowMs: Long = 75L,
    private val nowMs: () -> Long,
) {
    private var lastAcceptMs: Long = Long.MIN_VALUE / 4

    fun tryAccept(): Boolean {
        val now = nowMs()
        if (now - lastAcceptMs < windowMs) return false
        lastAcceptMs = now
        return true
    }
}

/** iPod list/preview thumbs — 160 px request for 48 dp media rows. */
internal const val IPOD_COVER_THUMB_PX = 160

private const val IPOD_LARGE_COVER_HEADROOM = 1.25f
private const val IPOD_LARGE_COVER_MIN_PX = 320
private const val IPOD_LARGE_COVER_MAX_PX = 1024

/**
 * Large iPod artwork request edge for [displayPx] physical display pixels.
 *
 * Classipod Cover Flow covers never scale above 1.0, but the shared Ken Burns
 * preview zooms and perspective foreshortening compresses rather than
 * enlarges, so request 1.25× the physical
 * display edge (rounded up) rather than the bare display edge, then clamp the
 * request into 320..1024 px. Requesting the true original image would cost
 * multi-MB downloads per cover with zero perceptual gain at these LCD sizes;
 * 1.25× physical px is visually indistinguishable from original here while
 * bounding bandwidth. CDN host pipelines in `core/util/CoverThumbs.kt` already
 * snap arbitrary requests to valid per-host sizing (QQ discrete 300/500/800
 * buckets, ytimg fixed tiers, netease exact `param`), so every value in this
 * range is safe.
 */
fun ipodLargeCoverRequestPx(displayPx: Int): Int =
    kotlin.math.ceil(displayPx * IPOD_LARGE_COVER_HEADROOM).toInt()
        .coerceIn(IPOD_LARGE_COVER_MIN_PX, IPOD_LARGE_COVER_MAX_PX)

/** Library LCD → `playlist/{id}` must use `lib_<webId>`, same as Pixel LibraryTab. */
internal fun libraryPlaylistRouteId(rawId: String): String = PlaylistIdCodec.encodeLib(rawId)

data class CoverFlowItem(
    val playlistId: String,
    val title: String,
    val coverUrl: String?,
    val subtitle: String,
)

fun coverFlowItems(
    playlists: List<LibraryPlaylistBrief>,
    base: ServerUrlProvider? = null,
    sizePx: Int = IPOD_COVER_THUMB_PX,
): List<CoverFlowItem> =
    playlists.mapNotNull { playlist ->
        val raw = playlist.coverImgUrl?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        CoverFlowItem(
            playlistId = playlist.playlistId,
            title = playlist.name,
            coverUrl = coverThumbUrl(raw, sizePx, base),
            subtitle = playlistCountLabel(playlist.trackCount),
        )
    }

fun previewCoverChains(
    playlists: List<LibraryPlaylistBrief>,
    recent: List<Track>,
    base: ServerUrlProvider? = null,
    sizePx: Int = IPOD_COVER_THUMB_PX,
    downloadedCoverUri: (String) -> String? = { null },
): List<List<String>> = buildList {
    playlists.forEach { playlist ->
        playlist.coverImgUrl?.takeIf { it.isNotBlank() }?.let { raw ->
            coverThumbUrl(raw, sizePx, base)?.let { add(listOf(it)) }
        }
    }
    recent.forEach { track ->
        // Canonical trackCoverUrls chain: downloaded file:// head, file_ artifact,
        // picUrl ?: al.picUrl, ytimg degradation. Each track is one Ken Burns
        // frame whose CoverImage walks the candidates; playlist covers stay
        // a single coverThumbUrl.
        val chain = buildList {
            downloadedCoverUri(track.id)?.takeIf { it.isNotBlank() }?.let(::add)
            addAll(coverUrls(track, base, sizePx))
        }.distinct()
        if (chain.isNotEmpty()) add(chain)
    }
}

fun previewCoverUrls(
    playlists: List<LibraryPlaylistBrief>,
    recent: List<Track>,
    base: ServerUrlProvider? = null,
    sizePx: Int = IPOD_COVER_THUMB_PX,
    downloadedCoverUri: (String) -> String? = { null },
): List<String> = previewCoverChains(playlists, recent, base, sizePx, downloadedCoverUri)
    .mapNotNull { it.firstOrNull() }

fun previewCoverUrl(
    playlists: List<LibraryPlaylistBrief>,
    recent: List<Track>,
    base: ServerUrlProvider? = null,
    sizePx: Int = IPOD_COVER_THUMB_PX,
    downloadedCoverUri: (String) -> String? = { null },
): String? = previewCoverUrls(playlists, recent, base, sizePx, downloadedCoverUri).firstOrNull()

/** Wheel center/rotate while the search field owns focus. */
fun imeWheelLocked(fieldFocused: Boolean): Boolean = fieldFocused

/** LCD tap while the search field owns focus — tap still selects and activates. */
fun imeTapLocked(fieldFocused: Boolean): Boolean = false

/** Keep the wheel owner registered; skip activate/step while IME or a dialog owns input. */
fun wheelActivateIfUnlocked(blocked: Boolean, activate: () -> Unit) {
    if (!blocked) activate()
}

fun wheelStepIfUnlocked(blocked: Boolean, delta: Int, step: (Int) -> Unit) {
    if (!blocked) step(delta)
}

/** Overlay consumes MENU/Back; otherwise the page fallback runs. */
fun wheelLocalBackOverlay(
    overlayOpen: Boolean,
    dismissOverlay: () -> Unit,
    fallback: () -> Boolean = { false },
): Boolean {
    if (overlayOpen) {
        dismissOverlay()
        return true
    }
    return fallback()
}

fun stepCoverIndex(count: Int, current: Int, delta: Int): Int {
    if (count <= 0) return -1
    if (count == 1) return 0
    return (current.coerceIn(0, count - 1) + delta).coerceIn(0, count - 1)
}

fun playlistCountLabel(count: Int): String = "$count 首"

internal fun ipodPlaylistSubtitle(
    trackCount: Int,
    downloadedCount: Int,
    tombstoned: Boolean,
): String {
    if (tombstoned) return "已删除"
    val base = playlistCountLabel(trackCount)
    return if (downloadedCount > 0) "$base · 已下 $downloadedCount" else base
}

fun onOffLabel(on: Boolean): String = if (on) "开" else "关"

/** Open Player after shuffle only while 主菜单 is still the visible Home page. */
fun shuffleOpensPlayer(page: IpodHomePage): Boolean = page == IpodHomePage.Main

/** Where an iPod play action originated. */
enum class IpodPlaySurface {
    /** Playlist / search / history / downloads song activate, 播放, 随机播放. */
    List,
    /** Cover Flow backside — embedded Now Playing, never the Player route. */
    CoverFlowBackside,
}

/**
 * Classic iPod: selecting a song from a list goes to Now Playing.
 * Cover Flow backside play stays in the embedded panel.
 * Pixel chrome does not use this policy (MiniPlayer remains the path).
 */
fun listPlayOpensPlayer(surface: IpodPlaySurface): Boolean =
    surface == IpodPlaySurface.List

/**
 * Start the queue then open Now Playing only if the play command is accepted.
 * Used only at iPod list-play call sites. Cover Flow backside stays embedded.
 */
suspend fun ipodListPlay(
    play: suspend () -> Boolean,
    openPlayer: () -> Unit,
    surface: IpodPlaySurface = IpodPlaySurface.List,
) {
    if (play() && listPlayOpensPlayer(surface)) openPlayer()
}

fun CoroutineScope.launchIpodListPlay(
    play: suspend () -> Boolean,
    openPlayer: () -> Unit,
    surface: IpodPlaySurface = IpodPlaySurface.List,
) {
    launch { ipodListPlay(play, openPlayer, surface) }
}

fun searchResultWheelIds(resultIds: List<String>): List<String> =
    listOf(IpodMenuTree.SEARCH_TAB_TOGGLE) + resultIds

fun downloadsWheelIds(
    loaded: Boolean,
    hasRetryableFailed: Boolean,
    inFlightCount: Int,
    rowIds: List<String>,
): List<String> {
    if (!loaded) return emptyList()
    return buildList {
        if (hasRetryableFailed) add("retry")
        if (inFlightCount > 0) add("cancel_all")
        addAll(rowIds)
    }
}

fun ipodTrackIsDownloaded(state: DownloadState?): Boolean =
    state == DownloadState.COMPLETED

fun ipodTrackOptionLabels(downloaded: Boolean): List<String> =
    if (downloaded) listOf(IpodMenuTree.DELETE_DOWNLOAD_TITLE) else listOf(IpodMenuTree.DOWNLOAD_TITLE)
