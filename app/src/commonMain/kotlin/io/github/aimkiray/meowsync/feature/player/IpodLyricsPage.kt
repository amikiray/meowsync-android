package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.feature.onboarding.LocalNavEntryId
import io.github.aimkiray.meowsync.feature.onboarding.popOrHome
import io.github.aimkiray.meowsync.ui.ipod.IpodLiveValue
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuRowHeight
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodRawMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.IpodWheelRotation
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.nav.routeBase
import io.github.aimkiray.meowsync.ui.ipod.ipodMenuStepDelta
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.stepSelection
import io.github.aimkiray.meowsync.ui.ipod.wheelSelectionDelta
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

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
 *   short press opens the Lyrics Settings overlay (`歌词设置`) for display mode,
 *   time-offset alignment, and font scale; center long press re-engages
 *   auto-follow immediately when manually scrolled;
 * - plain (unsynced) lyrics render as static scrollable text; loading/empty
 *   states are centered LCD-typography text;
 * - MENU unwinds adjust mode → settings overlay → Now Playing; track changes
 *   while open reload through the shared VM collector and re-key the list state.
 */

/** Wheel manual scroll granularity per velocity-expanded selection delta. */
internal const val IPOD_LYRIC_WHEEL_STEP_DP = 40

/** Auto-follow pause after the user's last manual scroll settles. */
internal const val IPOD_LYRIC_FOLLOW_PAUSE_MS = 4_000L

internal const val IPOD_LYRIC_SETTINGS_TITLE = "歌词设置"
private const val IPOD_LYRIC_NOTICE_MS = 2_500L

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
 * user-manual suppression window is armed, never mid-user-gesture. Long-center
 * press clears the window explicitly, so it is not part of this decision.
 */
internal fun ipodLyricFollowSuppressed(suppressedUntilMs: Long, nowMs: Long): Boolean =
    nowMs < suppressedUntilMs

// ── Lyrics Settings Panel pure state & reducers ──────────────────────────────

internal enum class IpodLyricSettingId {
    DisplayMode,
    Offset,
    OffsetReset,
    FontScale,
}

internal enum class IpodLyricAdjustTarget {
    Offset,
    FontScale,
}

internal fun ipodLyricsSettingsValueIsTabular(
    id: IpodLyricSettingId,
    enabled: Boolean,
): Boolean = when (id) {
    IpodLyricSettingId.Offset -> enabled
    IpodLyricSettingId.FontScale -> true
    IpodLyricSettingId.DisplayMode,
    IpodLyricSettingId.OffsetReset,
    -> false
}

internal data class IpodLyricSettingRow(
    val id: IpodLyricSettingId,
    val label: String,
    val value: String,
    val enabled: Boolean,
    val adjusting: Boolean,
)

internal fun ipodLyricSettingRows(
    displayMode: String,
    hasTranslation: Boolean,
    synced: Boolean,
    hasTrack: Boolean,
    offsetMs: Int,
    savingOffset: Boolean,
    offsetSaveFailed: Boolean,
    fontScale: Float,
    adjustTarget: IpodLyricAdjustTarget?,
): List<IpodLyricSettingRow> {
    hasTranslation // display mode remains configurable even on tracks without translations
    val offsetAvailable = synced && hasTrack
    return buildList {
        add(
            IpodLyricSettingRow(
                id = IpodLyricSettingId.DisplayMode,
                label = "歌词显示",
                value = lyricDisplayModeLabel(displayMode),
                enabled = true,
                adjusting = false,
            ),
        )
        add(
            IpodLyricSettingRow(
                id = IpodLyricSettingId.Offset,
                label = "时间对齐",
                value = if (!offsetAvailable) {
                    "仅滚动歌词"
                } else {
                    val suffix = when {
                        savingOffset -> " …"
                        offsetSaveFailed -> " !"
                        else -> ""
                    }
                    formatOffsetMs(offsetMs) + suffix
                },
                enabled = offsetAvailable,
                adjusting = offsetAvailable && adjustTarget == IpodLyricAdjustTarget.Offset,
            ),
        )
        if (offsetAvailable && offsetMs != 0) {
            add(
                IpodLyricSettingRow(
                    id = IpodLyricSettingId.OffsetReset,
                    label = "复位时间对齐",
                    value = "归零",
                    enabled = !savingOffset,
                    adjusting = false,
                ),
            )
        }
        add(
            IpodLyricSettingRow(
                id = IpodLyricSettingId.FontScale,
                label = "字体大小",
                value = fontScaleLabel(fontScale),
                enabled = true,
                adjusting = adjustTarget == IpodLyricAdjustTarget.FontScale,
            ),
        )
    }
}

internal data class IpodLyricSettingsState(
    val open: Boolean = false,
    val selectedId: IpodLyricSettingId? = null,
    val adjustTarget: IpodLyricAdjustTarget? = null,
)

internal sealed interface IpodLyricSettingsEffect {
    data object None : IpodLyricSettingsEffect
    data object CycleDisplayMode : IpodLyricSettingsEffect
    data class AdjustOffset(val deltaMs: Int) : IpodLyricSettingsEffect
    data object ResetOffset : IpodLyricSettingsEffect
    data class AdjustFontScale(val delta: Float) : IpodLyricSettingsEffect
}

internal data class IpodLyricSettingsStepResult(
    val state: IpodLyricSettingsState,
    val effect: IpodLyricSettingsEffect = IpodLyricSettingsEffect.None,
    val consumed: Boolean = true,
)

internal fun ipodLyricSettingsOpen(state: IpodLyricSettingsState): IpodLyricSettingsState =
    state.copy(
        open = true,
        selectedId = IpodLyricSettingId.DisplayMode,
        adjustTarget = null,
    )

internal fun ipodLyricSettingsSanitize(
    state: IpodLyricSettingsState,
    synced: Boolean,
    hasTrack: Boolean,
): IpodLyricSettingsState =
    if ((!synced || !hasTrack) && state.adjustTarget == IpodLyricAdjustTarget.Offset) {
        state.copy(adjustTarget = null)
    } else {
        state
    }

internal fun ipodLyricSettingsSelectedIndex(
    rows: List<IpodLyricSettingRow>,
    selectedId: IpodLyricSettingId?,
): Int = preserveSelection(
    ids = rows.map { it.id.name },
    enabled = rows.map { it.enabled },
    previousId = selectedId?.name,
)

internal fun ipodLyricSettingsRotate(
    state: IpodLyricSettingsState,
    rows: List<IpodLyricSettingRow>,
    rotation: IpodWheelRotation,
): IpodLyricSettingsStepResult {
    if (!state.open) return IpodLyricSettingsStepResult(state, consumed = false)
    return when (state.adjustTarget) {
        IpodLyricAdjustTarget.Offset -> {
            val offsetEnabled = rows.firstOrNull { it.id == IpodLyricSettingId.Offset }?.enabled == true
            if (!offsetEnabled) {
                IpodLyricSettingsStepResult(state.copy(adjustTarget = null))
            } else if (rotation.direction == 0) {
                IpodLyricSettingsStepResult(state)
            } else {
                val deltaMs = if (rotation.direction > 0) {
                    LyricsViewModel.OFFSET_STEP_MS
                } else {
                    -LyricsViewModel.OFFSET_STEP_MS
                }
                IpodLyricSettingsStepResult(state, IpodLyricSettingsEffect.AdjustOffset(deltaMs))
            }
        }
        IpodLyricAdjustTarget.FontScale -> {
            if (rotation.direction == 0) {
                IpodLyricSettingsStepResult(state)
            } else {
                val delta = if (rotation.direction > 0) {
                    LyricsViewModel.FONT_SCALE_STEP
                } else {
                    -LyricsViewModel.FONT_SCALE_STEP
                }
                IpodLyricSettingsStepResult(state, IpodLyricSettingsEffect.AdjustFontScale(delta))
            }
        }
        null -> {
            val enabled = rows.map { it.enabled }
            val currentIndex = ipodLyricSettingsSelectedIndex(rows, state.selectedId)
            val delta = ipodMenuStepDelta(rotation, rows.size)
            val nextIndex = stepSelection(enabled, currentIndex, delta)
            val nextId = rows.getOrNull(nextIndex)?.id
            IpodLyricSettingsStepResult(state.copy(selectedId = nextId))
        }
    }
}

internal fun ipodLyricSettingsActivate(
    state: IpodLyricSettingsState,
    rows: List<IpodLyricSettingRow>,
    selectedIndex: Int = ipodLyricSettingsSelectedIndex(rows, state.selectedId),
): IpodLyricSettingsStepResult {
    if (!state.open) return IpodLyricSettingsStepResult(ipodLyricSettingsOpen(state))
    if (state.adjustTarget != null) {
        return IpodLyricSettingsStepResult(state.copy(adjustTarget = null))
    }
    val row = rows.getOrNull(selectedIndex)
    if (row == null || !row.enabled) return IpodLyricSettingsStepResult(state)
    return when (row.id) {
        IpodLyricSettingId.DisplayMode -> IpodLyricSettingsStepResult(
            state = state.copy(selectedId = row.id),
            effect = IpodLyricSettingsEffect.CycleDisplayMode,
        )
        IpodLyricSettingId.Offset -> IpodLyricSettingsStepResult(
            state = state.copy(selectedId = row.id, adjustTarget = IpodLyricAdjustTarget.Offset),
        )
        IpodLyricSettingId.OffsetReset -> IpodLyricSettingsStepResult(
            state = state.copy(selectedId = row.id),
            effect = IpodLyricSettingsEffect.ResetOffset,
        )
        IpodLyricSettingId.FontScale -> IpodLyricSettingsStepResult(
            state = state.copy(selectedId = row.id, adjustTarget = IpodLyricAdjustTarget.FontScale),
        )
    }
}

internal fun ipodLyricSettingsBack(state: IpodLyricSettingsState): IpodLyricSettingsStepResult =
    when {
        !state.open -> IpodLyricSettingsStepResult(state, consumed = false)
        state.adjustTarget != null -> IpodLyricSettingsStepResult(
            state = state.copy(adjustTarget = null),
            consumed = true,
        )
        else -> IpodLyricSettingsStepResult(
            state = state.copy(open = false, adjustTarget = null),
            consumed = true,
        )
    }

internal fun ipodLyricPreviewTexts(
    displayLines: List<LyricLine>,
    currentIndex: Int,
    displayMode: String,
): Pair<String, String?> {
    if (displayLines.isNotEmpty()) {
        val line = displayLines.getOrNull(currentIndex) ?: displayLines.first()
        val secondary = line.translation?.takeIf { it.isNotBlank() }
            ?: line.romaji?.takeIf { it.isNotBlank() }
        return line.text to secondary
    }
    return when (displayMode) {
        SettingsRepository.LYRIC_MODE_ORIGINAL -> "示例歌词" to null
        SettingsRepository.LYRIC_MODE_TRANSLATION -> "仅译文预览" to null
        else -> "示例歌词" to "Translation preview"
    }
}

internal fun ipodLyricSettingsHint(adjustTarget: IpodLyricAdjustTarget?): String = when (adjustTarget) {
    IpodLyricAdjustTarget.Offset -> "转动圆环 ±0.5s · 中键/MENU 完成"
    IpodLyricAdjustTarget.FontScale -> "转动圆环调字号 · 中键/MENU 完成"
    null -> "中键切换/调整 · MENU 返回歌词"
}

@OptIn(ExperimentalComposeUiApi::class)   // CMP BackHandler（LyricsScreen 同口径）
@Composable
internal fun IpodLyricsPage(
    nav: NavController,
    vm: LyricsViewModel,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val lcd = LocalIpodColors.current
    val playing = LocalIpodPlaying.current
    val density = LocalDensity.current
    val scrollKey: Any? = ui.queueId ?: ui.trackId
    val wheelScrollQueue = remember(scrollKey) { Channel<Pair<Boolean, Float>>(Channel.UNLIMITED) }

    val kind = ipodLyricsContentKind(ui.loading, ui.lines.size, ui.synced)
    val displayLines = remember(ui.lines, ui.displayMode) {
        visibleLines(ui.lines, ui.displayMode)
    }
    val hasTranslation = remember(ui.lines) {
        ui.lines.any { it.translation != null || it.romaji != null }
    }

    val plainListState = remember(scrollKey) { LazyListState() }
    val syncedListState = remember(scrollKey) { LazyListState() }
    var suppressedUntilMs by remember(scrollKey) { mutableLongStateOf(0L) }
    var followToken by remember(scrollKey) { mutableIntStateOf(0) }

    var settingsState by remember { mutableStateOf(IpodLyricSettingsState()) }
    val liveSettings = remember { IpodLiveValue(settingsState) }
    SideEffect { liveSettings.value = settingsState }

    var transientNotice by remember { mutableStateOf<String?>(null) }
    var transientNoticeSeq by remember { mutableIntStateOf(0) }
    LaunchedEffect(vm) {
        vm.notice.collect { msg ->
            transientNotice = msg
            transientNoticeSeq++
        }
    }
    LaunchedEffect(transientNoticeSeq) {
        if (transientNoticeSeq == 0) return@LaunchedEffect
        delay(IPOD_LYRIC_NOTICE_MS)
        transientNotice = null
    }

    val settingRows = remember(
        ui.displayMode,
        hasTranslation,
        ui.synced,
        ui.trackId,
        ui.offsetMs,
        ui.savingOffset,
        ui.offsetSaveFailed,
        ui.fontScale,
        settingsState.adjustTarget,
    ) {
        ipodLyricSettingRows(
            displayMode = ui.displayMode,
            hasTranslation = hasTranslation,
            synced = ui.synced,
            hasTrack = ui.trackId != null,
            offsetMs = ui.offsetMs,
            savingOffset = ui.savingOffset,
            offsetSaveFailed = ui.offsetSaveFailed,
            fontScale = ui.fontScale,
            adjustTarget = settingsState.adjustTarget,
        )
    }
    val enabledList = remember(settingRows) { settingRows.map { it.enabled } }
    val selectedIndex = ipodLyricSettingsSelectedIndex(settingRows, settingsState.selectedId)
    val liveSelectedIndex = rememberLiveSelectionIndex(selectedIndex)

    fun updateSettings(next: IpodLyricSettingsState) {
        liveSettings.value = next
        settingsState = next
    }

    fun applyEffect(effect: IpodLyricSettingsEffect) {
        when (effect) {
            IpodLyricSettingsEffect.None -> Unit
            IpodLyricSettingsEffect.CycleDisplayMode -> vm.cycleDisplayMode()
            is IpodLyricSettingsEffect.AdjustOffset -> vm.adjustOffset(effect.deltaMs)
            IpodLyricSettingsEffect.ResetOffset -> vm.resetOffset()
            is IpodLyricSettingsEffect.AdjustFontScale -> vm.adjustFontScale(effect.delta)
        }
    }

    LaunchedEffect(ui.trackId, ui.synced) {
        val next = ipodLyricSettingsSanitize(liveSettings.value, ui.synced, ui.trackId != null)
        if (next != liveSettings.value) {
            updateSettings(next)
        }
    }

    LaunchedEffect(settingsState.open, selectedIndex, settingRows) {
        val cur = liveSettings.value
        if (!cur.open) return@LaunchedEffect
        val resolvedId = settingRows.getOrNull(
            ipodLyricSettingsSelectedIndex(settingRows, cur.selectedId),
        )?.id
        if (resolvedId != null && resolvedId != cur.selectedId) {
            updateSettings(cur.copy(selectedId = resolvedId))
        }
    }

    LaunchedEffect(wheelScrollQueue, syncedListState, plainListState) {
        for ((syncedTarget, firstStep) in wheelScrollQueue) {
            var total = firstStep
            var targetSynced = syncedTarget
            while (true) {
                val next = wheelScrollQueue.tryReceive().getOrNull() ?: break
                if (next.first == targetSynced) {
                    total += next.second
                } else {
                    if (total != 0f) {
                        (if (targetSynced) syncedListState else plainListState).scrollBy(total)
                    }
                    targetSynced = next.first
                    total = next.second
                }
            }
            if (total != 0f) {
                (if (targetSynced) syncedListState else plainListState).scrollBy(total)
            }
        }
    }

    // Single hoisted raw wheel owner eliminates any race between background lyrics and settings overlay.
    IpodRawMenuTarget(
        onStep = { rotation ->
            val current = liveSettings.value
            if (current.open) {
                if (current.adjustTarget != null) {
                    val result = ipodLyricSettingsRotate(current, settingRows, rotation)
                    updateSettings(result.state)
                    applyEffect(result.effect)
                } else {
                    val delta = ipodMenuStepDelta(rotation, settingRows.size)
                    val nextIndex = liveSelectedIndex.step(enabledList, delta)
                    val nextId = settingRows.getOrNull(nextIndex)?.id
                    updateSettings(current.copy(selectedId = nextId))
                }
            } else {
                val delta = wheelSelectionDelta(rotation)
                if (delta != 0) {
                    val stepPx = with(density) { (IPOD_LYRIC_WHEEL_STEP_DP.dp * delta).toPx() }
                    when (kind) {
                        IpodLyricsContentKind.Synced -> {
                            suppressedUntilMs = nowMs() + IPOD_LYRIC_FOLLOW_PAUSE_MS
                            wheelScrollQueue.trySend(true to stepPx)
                        }
                        IpodLyricsContentKind.Plain -> {
                            wheelScrollQueue.trySend(false to stepPx)
                        }
                        IpodLyricsContentKind.Loading,
                        IpodLyricsContentKind.Empty -> Unit
                    }
                }
            }
        },
        onActivate = {
            val current = liveSettings.value
            if (!current.open) {
                val opened = ipodLyricSettingsOpen(current)
                updateSettings(opened)
                liveSelectedIndex.sync(ipodLyricSettingsSelectedIndex(settingRows, opened.selectedId))
            } else {
                val result = ipodLyricSettingsActivate(current, settingRows, liveSelectedIndex.current)
                updateSettings(result.state)
                applyEffect(result.effect)
            }
        },
        onLongActivate = {
            if (!liveSettings.value.open &&
                kind == IpodLyricsContentKind.Synced &&
                ipodLyricFollowSuppressed(suppressedUntilMs, nowMs())
            ) {
                suppressedUntilMs = 0L
                followToken++
            }
        },
        onLocalBack = {
            val result = ipodLyricSettingsBack(liveSettings.value)
            if (result.consumed) {
                updateSettings(result.state)
            }
            result.consumed
        },
    )

    // System back gestures mirror the frame MENU button: unwind adjust mode -> close settings -> pop to Now Playing.
    val entryId = LocalNavEntryId.current
    val currentEntry by nav.currentBackStackEntryAsState()
    val isLyricsTop = routeBase(currentEntry?.destination?.route) == "lyrics"
    val canPop = isLyricsTop && nav.previousBackStackEntry != null
    BackHandler(enabled = LocalIpodDestinationActive.current && (settingsState.open || !canPop)) {
        val result = ipodLyricSettingsBack(liveSettings.value)
        if (result.consumed) {
            updateSettings(result.state)
        } else {
            nav.popOrHome(entryId)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(lcd.background),
    ) {
        Column(Modifier.fillMaxSize()) {
            IpodStatusBar(
                title = ui.trackName.ifEmpty { IpodMenuTree.LYRICS_TITLE },
                playing = playing,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (kind) {
                    IpodLyricsContentKind.Loading -> IpodLyricsCenteredText("加载歌词…")
                    IpodLyricsContentKind.Empty -> IpodLyricsCenteredText("暂无歌词")
                    IpodLyricsContentKind.Plain -> IpodPlainLyrics(
                        listState = plainListState,
                        lines = displayLines,
                        fontScale = ui.fontScale,
                    )
                    IpodLyricsContentKind.Synced -> run {
                        // R7-01 同口径：本帧非委托快照——行回调闭包持本实例属主戳+
                        // 偏移，残行旧 lambda 不可能携新帧戳误 seek 新条目。
                        val uiState = ui
                        val onLineClick = remember(uiState.queueId, uiState.offsetMs) {
                            vm.lyricLineClick(uiState)
                        }
                        IpodSyncedLyrics(
                            trackId = uiState.trackId,
                            listState = syncedListState,
                            lines = displayLines,
                            positionFlow = vm.lyricPositionMs,
                            linesOwnerQueueId = uiState.queueId,
                            offsetMs = uiState.offsetMs,
                            fontScale = uiState.fontScale,
                            suppressedUntilMs = suppressedUntilMs,
                            onSuppressedUntilChange = { suppressedUntilMs = it },
                            followToken = followToken,
                            onBumpFollowToken = { followToken++ },
                            onLineClick = onLineClick,
                        )
                    }
                }
            }
        }

        if (settingsState.open) {
            IpodLyricsSettingsOverlay(
                playing = playing,
                rows = settingRows,
                selectedIndex = selectedIndex,
                adjustTarget = settingsState.adjustTarget,
                displayMode = ui.displayMode,
                fontScale = ui.fontScale,
                synced = ui.synced,
                offsetMs = ui.offsetMs,
                offsetSaveFailed = ui.offsetSaveFailed,
                displayLines = displayLines,
                positionFlow = vm.lyricPositionMs,
                linesOwnerQueueId = ui.queueId,
                notice = transientNotice,
                onRowClick = { row, index ->
                    liveSelectedIndex.sync(index)
                    val cur = liveSettings.value
                    when (row.id) {
                        IpodLyricSettingId.DisplayMode -> {
                            updateSettings(cur.copy(selectedId = row.id, adjustTarget = null))
                            vm.cycleDisplayMode()
                        }
                        IpodLyricSettingId.OffsetReset -> {
                            if (row.enabled) {
                                updateSettings(cur.copy(selectedId = row.id, adjustTarget = null))
                                vm.resetOffset()
                            }
                        }
                        IpodLyricSettingId.Offset -> {
                            if (row.enabled) {
                                val nextTarget = if (cur.adjustTarget == IpodLyricAdjustTarget.Offset) {
                                    null
                                } else {
                                    IpodLyricAdjustTarget.Offset
                                }
                                updateSettings(cur.copy(selectedId = row.id, adjustTarget = nextTarget))
                            }
                        }
                        IpodLyricSettingId.FontScale -> {
                            val nextTarget = if (cur.adjustTarget == IpodLyricAdjustTarget.FontScale) {
                                null
                            } else {
                                IpodLyricAdjustTarget.FontScale
                            }
                            updateSettings(cur.copy(selectedId = row.id, adjustTarget = nextTarget))
                        }
                    }
                },
                onAdjustStep = { row, index, direction ->
                    if (!row.enabled || direction == 0) return@IpodLyricsSettingsOverlay
                    liveSelectedIndex.sync(index)
                    val cur = liveSettings.value
                    val rowTarget = when (row.id) {
                        IpodLyricSettingId.Offset -> IpodLyricAdjustTarget.Offset
                        IpodLyricSettingId.FontScale -> IpodLyricAdjustTarget.FontScale
                        else -> null
                    }
                    val nextTarget = if (cur.adjustTarget == rowTarget) cur.adjustTarget else null
                    updateSettings(cur.copy(selectedId = row.id, adjustTarget = nextTarget))
                    when (row.id) {
                        IpodLyricSettingId.Offset -> {
                            val deltaMs = if (direction > 0) {
                                LyricsViewModel.OFFSET_STEP_MS
                            } else {
                                -LyricsViewModel.OFFSET_STEP_MS
                            }
                            vm.adjustOffset(deltaMs)
                        }
                        IpodLyricSettingId.FontScale -> {
                            val delta = if (direction > 0) {
                                LyricsViewModel.FONT_SCALE_STEP
                            } else {
                                -LyricsViewModel.FONT_SCALE_STEP
                            }
                            vm.adjustFontScale(delta)
                        }
                        else -> Unit
                    }
                },
            )
        }
    }
}

@Composable
private fun IpodLyricsSettingsOverlay(
    playing: Boolean,
    rows: List<IpodLyricSettingRow>,
    selectedIndex: Int,
    adjustTarget: IpodLyricAdjustTarget?,
    displayMode: String,
    fontScale: Float,
    synced: Boolean,
    offsetMs: Int,
    offsetSaveFailed: Boolean,
    displayLines: List<LyricLine>,
    positionFlow: StateFlow<LyricPosition>,
    linesOwnerQueueId: Long?,
    notice: String?,
    onRowClick: (IpodLyricSettingRow, Int) -> Unit,
    onAdjustStep: (IpodLyricSettingRow, Int, Int) -> Unit,
) {
    val lcd = LocalIpodColors.current
    Column(
        Modifier
            .fillMaxSize()
            .background(lcd.background)
            // Swallow unhandled taps on the overlay surface so they never seek underlying lyrics.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Main).changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        IpodStatusBar(
            title = IPOD_LYRIC_SETTINGS_TITLE,
            playing = playing,
        )
        Column(Modifier.fillMaxWidth()) {
            rows.forEachIndexed { index, row ->
                val isSelected = index == selectedIndex
                val adjustable = row.enabled &&
                    (row.id == IpodLyricSettingId.Offset || row.id == IpodLyricSettingId.FontScale)
                if (adjustable) {
                    IpodLyricAdjustableRow(
                        row = row,
                        selected = isSelected,
                        errorTint = row.id == IpodLyricSettingId.Offset && offsetSaveFailed,
                        onRowClick = { onRowClick(row, index) },
                        onDecrement = { onAdjustStep(row, index, -1) },
                        onIncrement = { onAdjustStep(row, index, +1) },
                    )
                } else {
                    IpodSettingsRow(
                        label = row.label,
                        value = row.value,
                        selected = isSelected,
                        enabled = row.enabled,
                        navigable = false,
                        onClick = { onRowClick(row, index) },
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(lcd.divider),
        )
        IpodLyricsSettingsPreview(
            displayLines = displayLines,
            displayMode = displayMode,
            fontScale = fontScale,
            synced = synced,
            offsetMs = offsetMs,
            positionFlow = positionFlow,
            linesOwnerQueueId = linesOwnerQueueId,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        )
        IpodText(
            text = notice ?: ipodLyricSettingsHint(adjustTarget),
            style = IpodTypography.caption,
            color = if (notice != null) lcd.error else lcd.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun IpodLyricAdjustableRow(
    row: IpodLyricSettingRow,
    selected: Boolean,
    errorTint: Boolean,
    onRowClick: () -> Unit,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
) {
    val lcd = LocalIpodColors.current
    val fg = when {
        !row.enabled -> lcd.textSecondary
        selected -> lcd.selectedForeground
        else -> lcd.text
    }
    val valueColor = when {
        !row.enabled -> lcd.textSecondary
        selected -> lcd.selectedForeground
        errorTint -> lcd.error
        else -> lcd.textSecondary
    }
    val stepColor = when {
        !row.enabled -> lcd.textSecondary.copy(alpha = 0.45f)
        selected -> lcd.selectedForeground
        else -> lcd.textSecondary
    }
    val decDesc = if (row.id == IpodLyricSettingId.Offset) "减少歌词偏移 0.5 秒" else "减小歌词字号"
    val incDesc = if (row.id == IpodLyricSettingId.Offset) "增加歌词偏移 0.5 秒" else "增大歌词字号"
    Row(
        Modifier
            .fillMaxWidth()
            .height(IpodMenuRowHeight)
            .then(if (selected) Modifier.background(lcd.selectedBrush) else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = row.enabled,
                role = Role.Button,
                onClick = onRowClick,
            )
            .padding(start = 8.dp, end = 4.dp)
            .semantics {
                this.selected = selected
                contentDescription = "${row.label}，${row.value}"
                if (!row.enabled) disabled()
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IpodText(
            text = row.label,
            style = IpodTypography.menu,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .then(
                    if (row.adjusting) {
                        Modifier.background(
                            if (selected) {
                                lcd.selectedForeground.copy(alpha = 0.22f)
                            } else {
                                lcd.surface
                            },
                        )
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .widthIn(min = 22.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = row.enabled,
                        role = Role.Button,
                        onClick = onDecrement,
                    )
                    .semantics {
                        contentDescription = decDesc
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center,
            ) {
                IpodText(
                    text = if (row.adjusting) "◀" else "−",
                    style = IpodTypography.bodySm.copy(
                        fontWeight = if (row.adjusting) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = stepColor,
                    maxLines = 1,
                )
            }
            val tabularValue = ipodLyricsSettingsValueIsTabular(row.id, row.enabled)
            val valueWeight = if (row.adjusting) FontWeight.Bold else FontWeight.Normal
            val valueStyle = if (tabularValue) {
                IpodTypography.duration.copy(
                    fontSize = 13.sp,
                    lineHeight = 15.6.sp,
                    fontWeight = valueWeight,
                )
            } else {
                IpodTypography.bodySm.copy(fontWeight = valueWeight)
            }
            IpodText(
                text = row.value,
                style = valueStyle,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .widthIn(min = if (tabularValue) 52.dp else 42.dp, max = 96.dp),
            )
            Box(
                Modifier
                    .fillMaxHeight()
                    .widthIn(min = 22.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = row.enabled,
                        role = Role.Button,
                        onClick = onIncrement,
                    )
                    .semantics {
                        contentDescription = incDesc
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center,
            ) {
                IpodText(
                    text = if (row.adjusting) "▶" else "+",
                    style = IpodTypography.bodySm.copy(
                        fontWeight = if (row.adjusting) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = stepColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun IpodLyricsSettingsPreview(
    displayLines: List<LyricLine>,
    displayMode: String,
    fontScale: Float,
    synced: Boolean,
    offsetMs: Int,
    positionFlow: StateFlow<LyricPosition>,
    linesOwnerQueueId: Long?,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val currentIndex = if (synced) {
        val sampleState = positionFlow.collectAsStateWithLifecycle()
        val derived by remember(displayLines, offsetMs, linesOwnerQueueId) {
            derivedStateOf {
                val posMs = pairedLyricPosition(sampleState.value, linesOwnerQueueId)
                currentLyricIndex(displayLines, posMs, offsetMs.toLong())
            }
        }
        derived
    } else {
        0
    }
    val (primary, secondary) = ipodLyricPreviewTexts(displayLines, currentIndex, displayMode)
    Column(
        modifier = modifier
            .clipToBounds()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IpodText(
            text = primary,
            style = ipodLyricLineStyle(highlighted = true, fontScale = fontScale),
            color = lcd.text,
            maxLines = if (secondary != null) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (secondary != null) {
            IpodText(
                text = secondary,
                style = scaledLyricStyle(IpodTypography.caption, fontScale),
                color = lcd.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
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

/** Unsynced plain lyrics: static scrollable LCD text, wheel-scrollable. */
@Composable
private fun IpodPlainLyrics(
    listState: LazyListState,
    lines: List<LyricLine>,
    fontScale: Float,
) {
    val lcd = LocalIpodColors.current
    val style = scaledLyricStyle(IpodTypography.bodySm, fontScale)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        itemsIndexed(lines, key = { i, _ -> "plain#$i" }) { _, line ->
            IpodText(
                text = line.text,
                style = style,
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
 * center long press snaps back to the current line at once.
 */
@Composable
private fun IpodSyncedLyrics(
    trackId: String?,
    listState: LazyListState,
    lines: List<LyricLine>,
    positionFlow: StateFlow<LyricPosition>,
    linesOwnerQueueId: Long?,
    offsetMs: Int,
    fontScale: Float,
    suppressedUntilMs: Long,
    onSuppressedUntilChange: (Long) -> Unit,
    followToken: Int,
    onBumpFollowToken: () -> Unit,
    onLineClick: (LyricLine) -> Unit,
) {
    val sampleState = positionFlow.collectAsStateWithLifecycle()
    // Same terminal pairing as the Pixel engine: defer State.value read into derivedStateOf (D-H4).
    val currentLine by remember(lines, offsetMs, linesOwnerQueueId) {
        derivedStateOf {
            val posMs = pairedLyricPosition(sampleState.value, linesOwnerQueueId)
            currentLyricIndex(lines, posMs, offsetMs.toLong())
        }
    }

    val scrollKey: Any? = linesOwnerQueueId ?: trackId
    var userScrollSeen by remember(scrollKey) { mutableStateOf(false) }
    var programmaticScroll by remember(scrollKey) { mutableStateOf(false) }
    var firstPositioned by remember(scrollKey) { mutableStateOf(false) }
    var scrollGeneration by remember(scrollKey) { mutableIntStateOf(0) }
    var lastFollowToken by remember(scrollKey) { mutableIntStateOf(followToken) }
    var prevLines by remember(scrollKey) { mutableStateOf(lines) }

    // Touch drags arm the same suppression window, including when interrupting programmatic scroll.
    LaunchedEffect(listState, scrollKey) {
        launch {
            listState.interactionSource.interactions.collect { interaction ->
                if (interaction is androidx.compose.foundation.interaction.DragInteraction.Start) {
                    userScrollSeen = true
                }
            }
        }
        snapshotFlow { listState.isScrollInProgress }.collect { inProgress ->
            if (inProgress && !programmaticScroll) {
                userScrollSeen = true
            } else if (!inProgress && userScrollSeen) {
                userScrollSeen = false
                onSuppressedUntilChange(nowMs() + IPOD_LYRIC_FOLLOW_PAUSE_MS)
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
        if (!ipodLyricFollowSuppressed(suppressedUntilMs, nowMs()) && !listState.isScrollInProgress) {
            onBumpFollowToken()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val vpH = constraints.maxHeight
        val density = LocalDensity.current
        val vpHalf = with(density) { (vpH / 2).toDp() }
        val fallbackRowPx = with(density) { (IPOD_LYRIC_ROW_FALLBACK_DP * fontScale).dp.roundToPx() }

        LaunchedEffect(scrollKey, currentLine, vpH, lines, fontScale, followToken) {
            val explicitFollow = followToken != lastFollowToken
            lastFollowToken = followToken
            if (vpH <= 0 || currentLine < 0 ||
                ipodLyricFollowSuppressed(suppressedUntilMs, nowMs()) ||
                (!explicitFollow && listState.isScrollInProgress)
            ) {
                return@LaunchedEffect
            }
            if (explicitFollow) {
                userScrollSeen = false
            }
            val linesRebuilt = prevLines !== lines
            prevLines = lines
            val farJump = abs(currentLine - listState.firstVisibleItemIndex) > IPOD_LYRIC_FAR_JUMP_LINES
            programmaticScroll = true
            val gen = ++scrollGeneration
            try {
                listState.centerIpodLyricLine(
                    index = currentLine,
                    viewportH = vpH,
                    fallbackRowPx = fallbackRowPx,
                    animate = firstPositioned && !linesRebuilt && !farJump,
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
                    fontScale = fontScale,
                    onLineClick = { targetMs ->
                        // 点行跳播立刻解除滚动抑制并回中
                        onSuppressedUntilChange(0L)
                        userScrollSeen = false
                        onBumpFollowToken()
                        onLineClick(targetMs)
                    },
                )
            }
        }
    }
}

internal fun ipodLyricLineStyle(
    highlighted: Boolean,
    fontScale: Float = 1f,
): TextStyle = scaledLyricStyle(
    if (highlighted) {
        IpodTypography.body.copy(fontWeight = FontWeight.Bold)
    } else {
        IpodTypography.coverSubtitle
    },
    fontScale,
)

@Composable
private fun IpodLyricRow(
    line: LyricLine,
    highlighted: Boolean,
    fontScale: Float,
    onLineClick: (LyricLine) -> Unit,
) {
    val lcd = LocalIpodColors.current
    val fg = if (highlighted) lcd.selectedForeground else lcd.textSecondary
    val dimFg = if (highlighted) lcd.selectedForeground.copy(alpha = 0.88f) else lcd.textSecondary
    val subStyle = scaledLyricStyle(IpodTypography.caption, fontScale)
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
            style = ipodLyricLineStyle(highlighted, fontScale),
            color = fg,
            maxLines = 3,
        )
        val translation = line.translation?.takeIf { it.isNotBlank() }
        if (translation != null) {
            IpodText(
                text = translation,
                style = subStyle,
                color = dimFg,
                maxLines = 2,
            )
        }
        val romaji = line.romaji?.takeIf { it.isNotBlank() }
        if (romaji != null) {
            IpodText(
                text = romaji,
                style = subStyle,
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

private fun nowMs(): Long = platformUptimeMillis()

private const val IPOD_LYRIC_ROW_FALLBACK_DP = 44
private const val IPOD_LYRIC_FAR_JUMP_LINES = 10
