package io.github.aimkiray.meowsync.ui.ipod

/** Product actions exposed by the iPod Now Playing center-long options child. */
enum class IpodNowPlayingAction {
    Queue,
    Lyrics,
    Download,
    More,
    Speed,
    Quality,
}

data class IpodNowPlayingActionItem(
    val action: IpodNowPlayingAction,
    val label: String,
    val enabled: Boolean = true,
)

/**
 * Fixed Now Playing action order. Download mirrors the player product action:
 * in-flight is disabled, completed opens download management, otherwise it starts
 * a download. Speed and quality open their existing product sheets.
 */
fun ipodNowPlayingActionItems(
    downloading: Boolean,
    downloaded: Boolean,
): List<IpodNowPlayingActionItem> = listOf(
    IpodNowPlayingActionItem(IpodNowPlayingAction.Queue, IpodMenuTree.QUEUE_TITLE),
    IpodNowPlayingActionItem(IpodNowPlayingAction.Lyrics, IpodMenuTree.LYRICS_TITLE),
    IpodNowPlayingActionItem(
        action = IpodNowPlayingAction.Download,
        label = when {
            downloading -> IpodMenuTree.DOWNLOADING_TITLE
            downloaded -> IpodMenuTree.DOWNLOADED_TITLE
            else -> IpodMenuTree.DOWNLOAD_TITLE
        },
        enabled = !downloading,
    ),
    IpodNowPlayingActionItem(IpodNowPlayingAction.More, IpodMenuTree.MORE_TITLE),
    IpodNowPlayingActionItem(IpodNowPlayingAction.Speed, IpodMenuTree.SPEED_TITLE),
    IpodNowPlayingActionItem(IpodNowPlayingAction.Quality, IpodMenuTree.QUALITY_TITLE),
)

/**
 * Upstream scrub granularity is one second per raw wheel tick. [direction] must be
 * the unmultiplied tick direction; velocity belongs only to row-selection owners.
 */
fun ipodNowPlayingScrubPositionMs(currentMs: Long, durationMs: Long, direction: Int): Long {
    if (durationMs <= 0L) return currentMs.coerceAtLeast(0L)
    val step = if (direction > 0) 1L else -1L
    return (currentMs + step * 1_000L).coerceIn(0L, durationMs)
}
