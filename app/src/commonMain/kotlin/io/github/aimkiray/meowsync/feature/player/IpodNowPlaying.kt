package io.github.aimkiray.meowsync.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.LoopMode
import io.github.aimkiray.meowsync.core.playback.PlaybackOrder
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.feature.settings.shortQualityLabel
import io.github.aimkiray.meowsync.generated.resources.Res
import io.github.aimkiray.meowsync.generated.resources.ipod_default_cover
import io.github.aimkiray.meowsync.ui.components.coverRequestPx
import io.github.aimkiray.meowsync.ui.components.trackCoverUrls
import io.github.aimkiray.meowsync.ui.ipod.IPOD_REFLECTION_HEIGHT_FRACTION
import io.github.aimkiray.meowsync.ui.ipod.IpodCssEase
import io.github.aimkiray.meowsync.ui.ipod.IpodIcons
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodNowPlayingAction
import io.github.aimkiray.meowsync.ui.ipod.IpodNowPlayingControlLanes
import io.github.aimkiray.meowsync.ui.ipod.IpodNowPlayingRotationOwner
import io.github.aimkiray.meowsync.ui.ipod.IpodOverflowText
import io.github.aimkiray.meowsync.ui.ipod.IpodRawMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodReflectedCover
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.ipodFitCoverInMax
import io.github.aimkiray.meowsync.ui.ipod.ipodMenuStepDelta
import io.github.aimkiray.meowsync.ui.ipod.ipodNowPlayingActionItems
import io.github.aimkiray.meowsync.ui.ipod.ipodNowPlayingRotationOwner
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberIpodCoverPainter
import io.github.aimkiray.meowsync.ui.ipod.rememberIpodCoverSourcePx
import io.github.aimkiray.meowsync.ui.ipod.rememberIpodNowPlayingControlState
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelEffects
import org.jetbrains.compose.resources.painterResource

/** Upstream Now Playing artwork edge cap: 8rem at the 16px root font = 128dp. */
private val IPOD_NOW_PLAYING_MAX_COVER_SIZE = 128.dp

/** Symmetric breathing room reserved inside the 70% metadata row. */
internal val IpodNowPlayingRowVerticalPadding = 10.dp

/**
 * Largest cover edge whose in-bounds reflection assembly fits the 70% row while
 * preserving [IpodNowPlayingRowVerticalPadding] at both vertical edges.
 */
internal fun ipodNowPlayingCoverSize(rowHeight: Dp): Dp =
    minOf(
        IPOD_NOW_PLAYING_MAX_COVER_SIZE,
        (rowHeight - IpodNowPlayingRowVerticalPadding * 2) /
            (1f + IPOD_REFLECTION_HEIGHT_FRACTION),
    ).coerceAtLeast(0.dp)

/** Compact track index label for the Now Playing micro-status strip (`"1 / 67"`), or null if invalid. */
internal fun ipodNowPlayingTrackPositionLabel(
    currentIndex: Int,
    totalCount: Int,
): String? = if (totalCount > 0 && currentIndex in 0 until totalCount) {
    "${currentIndex + 1} / $totalCount"
} else {
    null
}

/** Directional hint (`+1` next, `-1` previous) for the Now Playing track-switch slide animation. */
internal fun ipodTrackSwitchDirection(
    previousIndex: Int,
    currentIndex: Int,
    totalCount: Int,
): Int {
    if (previousIndex !in 0 until totalCount || currentIndex !in 0 until totalCount) return 1
    if (totalCount > 2) {
        if (previousIndex == totalCount - 1 && currentIndex == 0) return 1
        if (previousIndex == 0 && currentIndex == totalCount - 1) return -1
    }
    return if (currentIndex < previousIndex) -1 else 1
}

private class IpodTrackSwitchMemory(
    var queueId: Long,
    var index: Int,
    var direction: Int = 1,
)

private val IpodNowPlayingMicroStripHeight = 18.dp
private const val IPOD_TRACK_SWITCH_ANIMATION_MS = 220

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun IpodNowPlaying(
    item: QueueItem,
    playback: PlaybackUiState,
    queue: QueueState,
    quality: Int,
    downloadState: DownloadState?,
    ownedPositionMs: Long,
    failureHint: String?,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long, Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSpeedClick: () -> Unit,
    onQualityClick: () -> Unit,
    onQueueClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onDownloadedClick: () -> Unit,
    onMoreClick: () -> Unit,
    actionsOpen: Boolean,
    onActionsOpenChange: (Boolean) -> Unit,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    wheelEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // Hardware transport remains wheel-owned and product actions live behind the center-long child.
    quality; onTogglePlayPause; onPrev; onNext

    val lcd = LocalIpodColors.current
    val controls = rememberIpodNowPlayingControlState(
        queueId = item.queueId,
        playback = playback,
        ownedPositionMs = ownedPositionMs,
        onSeek = onSeek,
    )

    val actionItems = ipodNowPlayingActionItems(
        downloading = isDownloading(downloadState),
        downloaded = isDownloaded(downloadState),
    )
    val actionIds = actionItems.map { it.action.name }
    val actionEnabled = actionItems.map { it.enabled }
    var selectedActionId by rememberSaveable(item.queueId) { mutableStateOf<String?>(null) }
    val selectedActionIndex = preserveSelection(actionIds, actionEnabled, selectedActionId)
    val liveActionIndex = rememberLiveSelectionIndex(selectedActionIndex)
    val actionsListState = rememberLazyListState()
    LaunchedEffect(selectedActionIndex, actionIds) {
        selectedActionId = actionIds.getOrNull(selectedActionIndex)
    }
    LaunchedEffect(actionsOpen, selectedActionIndex) {
        if (actionsOpen) actionsListState.jumpToSelectedIfHidden(selectedActionIndex)
    }

    fun openActions() {
        if (controls.dragging) return
        controls.closeScrubAndFlush(onSeek)
        onActionsOpenChange(true)
    }

    fun activateAction(index: Int) {
        val action = actionItems.getOrNull(index)
        if (action == null || !action.enabled) return
        onActionsOpenChange(false)
        when (action.action) {
            IpodNowPlayingAction.Queue -> onQueueClick()
            IpodNowPlayingAction.Lyrics -> onLyricsClick()
            IpodNowPlayingAction.Download -> {
                if (isDownloaded(downloadState)) onDownloadedClick() else onDownloadClick()
            }
            IpodNowPlayingAction.More -> onMoreClick()
            IpodNowPlayingAction.Speed -> onSpeedClick()
            IpodNowPlayingAction.Quality -> onQualityClick()
        }
    }

    BackHandler(
        enabled = LocalIpodDestinationActive.current && (actionsOpen || controls.scrubbing) && !overlayOpen,
    ) {
        when {
            actionsOpen -> onActionsOpenChange(false)
            controls.dragging -> Unit
            else -> controls.closeScrubAndFlush(onSeek)
        }
    }
    IpodRawMenuTarget(
        enabled = wheelEnabled,
        onStep = { rotation ->
            when (ipodNowPlayingRotationOwner(overlayOpen, actionsOpen, controls.scrubbing)) {
                IpodNowPlayingRotationOwner.Overlay -> Unit
                IpodNowPlayingRotationOwner.Actions -> {
                    val next = liveActionIndex.step(
                        actionEnabled,
                        ipodMenuStepDelta(rotation, actionItems.size),
                    )
                    selectedActionId = actionIds.getOrNull(next)
                }
                IpodNowPlayingRotationOwner.Scrub ->
                    controls.rotateScrub(playback.durationMs, rotation.direction)
                IpodNowPlayingRotationOwner.Volume ->
                    controls.rotateVolume(playback.volume, rotation.direction, onVolumeChange)
            }
        },
        onActivate = {
            if (!overlayOpen) {
                if (actionsOpen) {
                    activateAction(liveActionIndex.current)
                } else {
                    controls.toggleScrub(ownedPositionMs, onSeek)
                }
            }
        },
        onLongActivate = {
            if (!overlayOpen && !actionsOpen) openActions()
        },
        onLocalBack = {
            wheelLocalBackOverlay(
                overlayOpen = overlayOpen,
                dismissOverlay = onDismissOverlay,
            ) {
                when {
                    actionsOpen -> {
                        onActionsOpenChange(false)
                        true
                    }
                    controls.dragging -> true
                    controls.scrubbing -> {
                        controls.closeScrubAndFlush(onSeek)
                        true
                    }
                    else -> false
                }
            }
        },
    )

    if (actionsOpen) {
        LazyColumn(modifier.fillMaxSize(), state = actionsListState) {
            itemsIndexed(actionItems, key = { _, action -> action.action.name }) { index, action ->
                val rowLabel = if (action.action == IpodNowPlayingAction.Download) {
                    IpodMenuTree.DOWNLOAD_TITLE
                } else {
                    action.label
                }
                val rowValue = when (action.action) {
                    IpodNowPlayingAction.Download -> when {
                        isDownloading(downloadState) -> IpodMenuTree.DOWNLOADING_TITLE
                        isDownloaded(downloadState) -> IpodMenuTree.DOWNLOADED_TITLE
                        else -> null
                    }
                    IpodNowPlayingAction.Speed -> speedLabel(playback.speed)
                    IpodNowPlayingAction.Quality -> shortQualityLabel(quality)
                    else -> null
                }
                val navigable = action.action != IpodNowPlayingAction.Download
                IpodSettingsRow(
                    label = rowLabel,
                    value = rowValue,
                    selected = index == selectedActionIndex,
                    enabled = action.enabled,
                    navigable = navigable,
                    onClick = {
                        if (!overlayOpen) {
                            selectedActionId = action.action.name
                            activateAction(index)
                        }
                    },
                )
            }
        }
        return
    }
    val trackSwitchMemory = remember {
        IpodTrackSwitchMemory(queueId = item.queueId, index = queue.currentIndex)
    }
    val trackSwitchDirection = if (item.queueId != trackSwitchMemory.queueId) {
        ipodTrackSwitchDirection(
            previousIndex = trackSwitchMemory.index,
            currentIndex = queue.currentIndex,
            totalCount = queue.items.size,
        )
    } else {
        trackSwitchMemory.direction
    }
    SideEffect {
        trackSwitchMemory.queueId = item.queueId
        trackSwitchMemory.index = queue.currentIndex
        trackSwitchMemory.direction = trackSwitchDirection
    }
    val reducedMotion = LocalPixelEffects.current.reducedMotion
    val trackSwitchSlidePx = with(LocalDensity.current) { 16.dp.roundToPx() }
    val trackPositionLabel = ipodNowPlayingTrackPositionLabel(
        currentIndex = queue.currentIndex,
        totalCount = queue.items.size,
    )

    Column(modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(7f)
                .fillMaxWidth()
                .combinedClickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                    onLongClick = {
                        if (!overlayOpen && !actionsOpen) openActions()
                    },
                ),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(IpodNowPlayingMicroStripHeight)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (trackPositionLabel != null) {
                    IpodText(
                        text = trackPositionLabel,
                        color = lcd.textSecondary,
                        style = IpodTypography.duration.copy(
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (queue.order == PlaybackOrder.SHUFFLED) {
                    Icon(
                        imageVector = IpodIcons.Shuffle,
                        contentDescription = "乱序",
                        tint = lcd.playbackIcon,
                        modifier = Modifier.size(12.dp),
                    )
                }
                if (queue.loopMode != LoopMode.NONE) {
                    if (queue.order == PlaybackOrder.SHUFFLED) {
                        Spacer(Modifier.width(4.dp))
                    }
                    Icon(
                        imageVector = if (queue.loopMode == LoopMode.ONE) {
                            IpodIcons.RepeatOne
                        } else {
                            IpodIcons.Repeat
                        },
                        contentDescription = if (queue.loopMode == LoopMode.ONE) {
                            "单曲循环"
                        } else {
                            "列表循环"
                        },
                        tint = lcd.playbackIcon,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
            ) {
                val npCoverSize = ipodNowPlayingCoverSize(maxHeight)
                AnimatedContent(
                    targetState = item,
                    contentKey = { it.queueId },
                    transitionSpec = {
                        val transform = if (reducedMotion) {
                            fadeIn(tween(120)) togetherWith fadeOut(tween(120))
                        } else {
                            val dir = trackSwitchDirection
                            (
                                fadeIn(tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase)) +
                                    slideInHorizontally(
                                        tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase),
                                    ) { dir * trackSwitchSlidePx }
                                ) togetherWith (
                                fadeOut(tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase)) +
                                    slideOutHorizontally(
                                        tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase),
                                    ) { -dir * trackSwitchSlidePx }
                                )
                        }
                        transform using SizeTransform(clip = false)
                    },
                    modifier = Modifier.fillMaxSize(),
                    label = "ipodNowPlayingTrackSwitch",
                ) { targetItem ->
                    val targetTrack = targetItem.track
                    val isCurrentSlot = targetItem.queueId == item.queueId
                    val slotFailureHint = targetItem.failedReason?.let { "播放失败：${failedReasonLabel(it)}" }
                        ?: if (isCurrentSlot) failureHint else null
                    Row(
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = IpodNowPlayingRowVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IpodReflectiveCover(
                            track = targetTrack,
                            coverSize = npCoverSize,
                            modifier = if (isCurrentSlot) {
                                Modifier
                                    .semantics { contentDescription = "查看歌词" }
                                    .combinedClickable(
                                        indication = null,
                                        interactionSource = remember { MutableInteractionSource() },
                                        role = Role.Button,
                                        onClick = {
                                            if (!overlayOpen && !actionsOpen && !controls.dragging) {
                                                controls.closeScrubAndFlush(onSeek)
                                                onLyricsClick()
                                            }
                                        },
                                        onLongClick = {
                                            if (!overlayOpen && !actionsOpen) openActions()
                                        },
                                    )
                            } else {
                                Modifier
                            },
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            IpodOverflowText(
                                text = targetTrack.name.ifBlank { "(未命名)" },
                                color = lcd.text,
                                style = IpodTypography.nowPlayingTitle,
                                modifier = Modifier.fillMaxWidth(),
                                marqueeEnabled = true,
                            )
                            Spacer(Modifier.height(4.dp))
                            IpodText(
                                text = targetTrack.artistsText,
                                color = lcd.textSecondary,
                                style = IpodTypography.nowPlayingMeta,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val album = targetTrack.albumName
                            if (!album.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                IpodText(
                                    text = album,
                                    color = lcd.textSecondary,
                                    style = IpodTypography.nowPlayingMeta,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (slotFailureHint != null) {
                                Spacer(Modifier.height(4.dp))
                                IpodText(
                                    text = slotFailureHint,
                                    style = IpodTypography.caption,
                                    color = lcd.error,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        Box(
            Modifier
                .weight(3f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            IpodNowPlayingControlLanes(
                state = controls,
                playback = playback,
                ownedPositionMs = ownedPositionMs,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** tannerv metadata perspective depth ratio: 1000px camera for a 128px cover. */
private const val NowPlayingCameraDepthRatio = 1000f / 128f

/** RenderNode/Sk3DView treats the camera distance as inches: 72 points each. */
private const val NowPlayingCameraInchPoints = 72f

@Composable
private fun IpodReflectiveCover(
    track: Track,
    coverSize: Dp,
    modifier: Modifier = Modifier,
) {
    val defaultPainter = painterResource(Res.drawable.ipod_default_cover)
    val urls = trackCoverUrls(track, coverRequestPx(coverSize))
    val painter = rememberIpodCoverPainter(
        urls = urls,
        coverSize = coverSize,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.Medium,
        fallbackPainter = defaultPainter,
    )
    val (srcW, srcH) = rememberIpodCoverSourcePx(painter)
    val (coverW, coverH) = ipodFitCoverInMax(coverSize, srcW, srcH)
    val paintedHeightPx = with(LocalDensity.current) { coverH.roundToPx().toFloat() }
    IpodReflectedCover(
        painter = painter,
        coverSize = coverW,
        coverHeight = coverH,
        modifier = modifier.graphicsLayer {
            rotationY = 35f
            cameraDistance = maxOf(size.width, paintedHeightPx) *
                NowPlayingCameraDepthRatio / NowPlayingCameraInchPoints
            transformOrigin = TransformOrigin(0.5f, 0.5f)
            clip = false
        },
        contentDescription = track.name,
        showPlaceholder = false,
        showArtworkBorder = true,
    )
}
