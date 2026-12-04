package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.feature.onboarding.popOrHome
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import kotlin.math.abs
import kotlin.time.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity

/**
 * iPod-chrome lyrics page — the native 歌词 child inside the LCD experience,
 * pushed on top of Now Playing by the center-long action sheet entry. The Pixel
 * `LyricsScreen` branches here when `isIpodChrome()`; data layer (fetch chain,
 * parsing, position interpolation) is the shared `LyricsViewModel` verbatim.
 *
 * Design (iPod-native):
 * - `IpodStatusBar` header carries the track title (content-scoped dynamic
 *   titles are the established playlist-screen convention; falls back to 歌词);
 * - synced lyrics auto-scroll with the current line centered and highlighted
 *   in the iPod blue selection brush (the LCD accent — same brush/foreground
 *   as menu-row selection); translation/romaji render as smaller dim lines;
 * - wheel rotation scrolls manually (velocity-expanded like row-selection
 *   owners) and pauses auto-follow for [IPOD_LYRIC_FOLLOW_PAUSE_MS]; center
 *   press re-engages follow immediately by snapping back to the current line;
 * - plain (unsynced) lyrics render as static scrollable text; loading/empty
 *   states are centered LCD-typography text;
 * - MENU unwinds through the default frame path (no local child state) back
 *   to Now Playing; track changes while open reload through the shared VM
 *   collector and re-key the list state.
 */

/** Wheel manual scroll granularity per velocity-expanded selection delta. */
internal const val IPOD_LYRIC_WHEEL_STEP_DP = 40

/** Auto-follow pause after the user's last manual scroll settles. */
internal const val IPOD_LYRIC_FOLLOW_PAUSE_MS = 4_000L

/** Content state machine for the lyrics LCD body — pure, unit-tested. */
internal enum class IpodLyricsContentKind {
    Loading,
    Empty,
    Plain,
    Synced,
}

/**
 * Body content decision. Loading only wins while nothing has arrived yet — a
 * hot reload (binding/rematch) keeps the previous lines visible instead of
 * flashing the loader. `synced` with an empty line set cannot occur in practice
 * (the repo falls back to plain-text lines) but degrades to Empty safely.
 */
internal fun ipodLyricsContentKind(
    loading: Boolean,
    lineCount: Int,
    synced: Boolean,
): IpodLyricsContentKind = when {
    lineCount == 0 && loading -> IpodLyricsContentKind.Loading
    lineCount == 0 -> IpodLyricsContentKind.Empty
    synced -> IpodLyricsContentKind.Synced
    else -> IpodLyricsContentKind.Plain
}

/**
 * Whether auto-follow may steal the scroll position this frame: never while the
 * user-manual suppression window is armed, never mid-user-gesture. Center press
 * clears the window explicitly, so it is not part of this decision.
 */
internal fun ipodLyricFollowSuppressed(suppressedUntilMs: Long, nowMs: Long): Boolean =
    nowMs < suppressedUntilMs

@OptIn(ExperimentalComposeUiApi::class)   // CMP BackHandler（LyricsScreen 同口径）
@Composable
internal fun IpodLyricsPage(
    nav: NavController,
    vm: LyricsViewModel,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val lcd = LocalIpodColors.current

    // System back gestures mirror the frame MENU button: pop to Now Playing.
    BackHandler { nav.popOrHome() }

    Column(
        Modifier
            .fillMaxSize()
            .background(lcd.background),
    ) {
        IpodStatusBar(
            title = ui.trackName.ifEmpty { IpodMenuTree.LYRICS_TITLE },
            playing = LocalIpodPlaying.current,
        )
        val kind = ipodLyricsContentKind(ui.loading, ui.lines.size, ui.synced)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (kind) {
                IpodLyricsContentKind.Loading -> IpodLyricsCenteredText("加载歌词…")
                IpodLyricsContentKind.Empty -> IpodLyricsCenteredText("暂无歌词")
                IpodLyricsContentKind.Plain -> IpodPlainLyrics(
                    trackId = ui.trackId,
                    lines = ui.lines,
                )
                IpodLyricsContentKind.Synced -> run {
                    // R7-01 同口径：本帧非委托快照——行回调闭包持本实例属主戳+
                    // 偏移，残行旧 lambda 不可能携新帧戳误 seek 新条目。
                    val uiState = ui
                    IpodSyncedLyrics(
                        trackId = uiState.trackId,
                        // Memoized: a fresh filtered instance per recomposition would
                        // re-key the centering effect and derived index spuriously.
                        lines = remember(ui.lines, ui.displayMode) {
                            visibleLines(ui.lines, ui.displayMode)
                        },
                        positionFlow = vm.lyricPositionMs,
                        linesOwnerQueueId = uiState.queueId,
                        offsetMs = uiState.offsetMs,
                        onLineClick = vm.lyricLineClick(uiState),
                    )
                }
            }
        }
    }
}

@Composable
private fun IpodLyricsCenteredText(text: String) {
    val lcd = LocalIpodColors.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        IpodText(
            text = text,
            style = IpodTypography.bodySm,
            color = lcd.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Wheel owner for one lyric body: rotation scrolls the list manually (and, for
 * synced lyrics, arms the follow-suppression window); center press re-engages
 * auto-follow. Exactly one body is composed at a time, so ownership never
 * overlaps; plain lyrics consume the same rotation without a follow concept.
 */
@Composable
private fun IpodLyricsWheelOwner(
    listState: LazyListState?,
    onManualScroll: () -> Unit,
    onReengageFollow: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    IpodMenuTarget(
        onStep = { delta ->
            val state = listState ?: return@IpodMenuTarget
            if (delta != 0) {
                onManualScroll()
                val stepPx = with(density) { (IPOD_LYRIC_WHEEL_STEP_DP.dp * delta).toPx() }
                scope.launch { state.scrollBy(stepPx) }
            }
        },
        onActivate = onReengageFollow,
    )
}

/** Unsynced plain lyrics: static scrollable LCD text, wheel-scrollable. */
@Composable
private fun IpodPlainLyrics(
    trackId: String?,
    lines: List<LyricLine>,
) {
    val lcd = LocalIpodColors.current
    val listState = remember(trackId) { LazyListState() }
    IpodLyricsWheelOwner(
        listState = listState,
        onManualScroll = {},
        onReengageFollow = {},
    )
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        itemsIndexed(lines, key = { i, _ -> "plain#$i" }) { _, line ->
            IpodText(
                text = line.text,
                style = IpodTypography.bodySm,
                color = lcd.text,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
            )
        }
    }
}

/**
 * Synced auto-scrolling lyrics: current line centered via the same centering
 * math as the Pixel engine (`centerScrollOffset`/`centerError`), highlighted
 * with the LCD selection brush. Auto-follow pauses while the user scrolls
 * manually (touch or wheel) and resumes after [IPOD_LYRIC_FOLLOW_PAUSE_MS];
 * center press snaps back to the current line at once.
 */
@Composable
private fun IpodSyncedLyrics(
    trackId: String?,
    lines: List<LyricLine>,
    positionFlow: kotlinx.coroutines.flow.StateFlow<LyricPosition>,
    linesOwnerQueueId: Long?,
    offsetMs: Int,
    onLineClick: (LyricLine) -> Unit,
) {
    val lcd = LocalIpodColors.current
    val listState = remember(trackId) { LazyListState() }
    val sample by positionFlow.collectAsStateWithLifecycle()
    // Same terminal pairing as the Pixel engine: stale owner samples read as 0.
    val positionMs by rememberUpdatedState(pairedLyricPosition(sample, linesOwnerQueueId))
    val currentLine by remember(lines, offsetMs) {
        derivedStateOf { currentLyricIndex(lines, positionMs, offsetMs.toLong()) }
    }

    var suppressedUntilMs by remember { mutableLongStateOf(0L) }
    var followToken by remember { mutableIntStateOf(0) }
    var userScrollSeen by remember { mutableStateOf(false) }
    var programmaticScroll by remember { mutableStateOf(false) }
    var firstPositioned by remember(trackId) { mutableStateOf(false) }
    // Generation token (Pixel engine 同口径): a cancelled older centering pass
    // must not clear programmaticScroll out from under its successor.
    var scrollGeneration by remember { mutableIntStateOf(0) }

    // Touch drags arm the same suppression window, measured from scroll end.
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { inProgress ->
            if (inProgress && !programmaticScroll) {
                userScrollSeen = true
            } else if (!inProgress && userScrollSeen) {
                userScrollSeen = false
                suppressedUntilMs = nowMs() + IPOD_LYRIC_FOLLOW_PAUSE_MS
            }
        }
    }

    // Natural lapse of the suppression window must re-engage follow even when
    // currentLine does not change for a while (long lines, instrumental
    // breaks): re-arming re-keys this effect, so the token only bumps once
    // the final deadline has actually passed.
    LaunchedEffect(suppressedUntilMs) {
        if (suppressedUntilMs <= 0L) return@LaunchedEffect
        val wait = suppressedUntilMs - nowMs()
        if (wait > 0L) delay(wait)
        if (!ipodLyricFollowSuppressed(suppressedUntilMs, nowMs())) {
            followToken++
        }
    }

    IpodLyricsWheelOwner(
        listState = listState,
        onManualScroll = {
            // Wheel steps are discrete gestures: arm the window at once and
            // refresh it on every further tick — rotation never fights follow.
            suppressedUntilMs = nowMs() + IPOD_LYRIC_FOLLOW_PAUSE_MS
        },
        onReengageFollow = {
            suppressedUntilMs = 0L
            followToken++
        },
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val vpH = constraints.maxHeight
        val density = LocalDensity.current
        val vpHalf = with(density) { (vpH / 2).toDp() }
        val fallbackRowPx = with(density) { IPOD_LYRIC_ROW_FALLBACK_DP.dp.roundToPx() }

        LaunchedEffect(currentLine, vpH, lines, followToken) {
            if (vpH <= 0 || currentLine < 0 ||
                ipodLyricFollowSuppressed(suppressedUntilMs, nowMs()) ||
                listState.isScrollInProgress
            ) {
                return@LaunchedEffect
            }
            val farJump = abs(currentLine - listState.firstVisibleItemIndex) > IPOD_LYRIC_FAR_JUMP_LINES
            programmaticScroll = true
            val gen = ++scrollGeneration
            try {
                listState.centerIpodLyricLine(
                    index = currentLine,
                    viewportH = vpH,
                    fallbackRowPx = fallbackRowPx,
                    animate = firstPositioned && !farJump,
                )
                firstPositioned = true
            } finally {
                if (scrollGeneration == gen) programmaticScroll = false
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = vpHalf),
        ) {
            // R6-02 同口径：key 含所呈词表属主戳——条目翻转整列重挂，残留行
            // 的旧 onLineClick 闭包随组合销毁，不可被重绑到新条目名下。
            itemsIndexed(lines, key = { i, _ -> "$linesOwnerQueueId#$i" }) { i, line ->
                IpodLyricRow(
                    line = line,
                    highlighted = i == currentLine,
                    onLineClick = onLineClick,
                )
            }
        }
    }
}

internal fun ipodLyricLineStyle(highlighted: Boolean): TextStyle =
    if (highlighted) {
        IpodTypography.body.copy(fontWeight = FontWeight.Bold)
    } else {
        IpodTypography.coverSubtitle
    }

@Composable
private fun IpodLyricRow(
    line: LyricLine,
    highlighted: Boolean,
    onLineClick: (LyricLine) -> Unit,
) {
    val lcd = LocalIpodColors.current
    val fg = if (highlighted) lcd.selectedForeground else lcd.textSecondary
    val dimFg = if (highlighted) lcd.selectedForeground.copy(alpha = 0.88f) else lcd.textSecondary
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (highlighted) Modifier.background(lcd.selectedBrush) else Modifier,
            )
            // The LCD is touch-capable: tapping a line seeks, matching the
            // Pixel screen's lyric-line semantics (wheel has no tap-to-seek).
            .clickable { onLineClick(line) }
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        IpodText(
            text = line.text,
            style = ipodLyricLineStyle(highlighted),
            color = fg,
            maxLines = 3,
        )
        val translation = line.translation?.takeIf { it.isNotBlank() }
        if (translation != null) {
            IpodText(
                text = translation,
                style = IpodTypography.caption,
                color = dimFg,
                maxLines = 2,
            )
        }
        val romaji = line.romaji?.takeIf { it.isNotBlank() }
        if (romaji != null) {
            IpodText(
                text = romaji,
                style = IpodTypography.caption,
                color = dimFg,
                maxLines = 2,
            )
        }
    }
}

/**
 * Two-phase viewport-centering scroll, reusing the Pixel engine's tested pure
 * math (`centerScrollOffset`/`centerError`); simplified to the iPod page's
 * needs — single generation, no lines-rebuild snap (track changes re-key the
 * entire list state instead).
 */
private suspend fun LazyListState.centerIpodLyricLine(
    index: Int,
    viewportH: Int,
    fallbackRowPx: Int,
    animate: Boolean,
) {
    if (viewportH <= 0) return
    val visible = layoutInfo.visibleItemsInfo
    val estRowPx = visible.firstOrNull { it.index == index }?.size
        ?: if (visible.isEmpty()) {
            fallbackRowPx
        } else {
            visible.sumOf { it.size } / visible.size
        }
    var applied = centerScrollOffset(estRowPx, viewportH, layoutInfo.beforeContentPadding)
    if (animate) {
        animateScrollToItem(index, applied)
    } else {
        scrollToItem(index, applied)
    }
    repeat(2) {
        withFrameNanos { }
        val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
        val error = centerError(
            offset = info.offset,
            size = info.size,
            vpH = viewportH,
            beforePad = layoutInfo.beforeContentPadding,
        )
        if (abs(error) <= 8) return
        applied += error
        scrollToItem(index, applied)
    }
}

private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

private const val IPOD_LYRIC_ROW_FALLBACK_DP = 44
private const val IPOD_LYRIC_FAR_JUMP_LINES = 10
