package io.github.aimkiray.meowsync.feature.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.playback.LoopMode
import io.github.aimkiray.meowsync.core.playback.PlaybackOrder
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.playback.buffering
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.core.util.SourceKind
import io.github.aimkiray.meowsync.core.util.sourceKind
import io.github.aimkiray.meowsync.ui.components.PixelTag
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelChip
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLine
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.pixelBorder
import io.github.aimkiray.meowsync.ui.pixel.pixelFrame
import io.github.aimkiray.meowsync.ui.pixel.pixelShadow
import io.github.aimkiray.meowsync.ui.pixel.rememberReadyDecorPainter
import io.github.aimkiray.meowsync.ui.pixel.rememberSpinDegrees

@Composable
internal fun PlayerTrackInfo(
    item: QueueItem,
    failureHint: String?,
    dimColor: Color = PixelColors.pxTextDim,
) {
    val track = item.track
    PixelLine(PixelTypography.title, Modifier.fillMaxWidth(), Alignment.Center) {
        PixelMarquee(
            text = track.name,
            style = PixelTypography.title,
            color = PixelColors.pxText,
        )
    }
    Spacer(Modifier.height(6.dp))
    PixelLine(PixelTypography.bodySm, Modifier.fillMaxWidth(), Alignment.Center) {
        PixelText(
            text = track.artistsText +
                (track.albumName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
            style = PixelTypography.bodySm,
            color = dimColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    failureHint?.let { hint ->
        Spacer(Modifier.height(6.dp))
        PixelText(
            text = if (item.failedReason != null) {
                "播放失败：${failedReasonLabel(hint)}"
            } else {
                hint
            },
            style = PixelTypography.caption,
            color = if (item.failedReason != null) PixelColors.pxError else PixelColors.pxWarn,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun PlayerTransportRow(
    queue: QueueState,
    playback: PlaybackUiState,
    onToggleShuffle: () -> Unit,
    onPrev: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onToggleLoop: () -> Unit,
) {
    val decor = LocalPixelDecor.current
    val prevPainter = rememberReadyDecorPainter(decor.playerPrevPath)
    val playPainter = rememberReadyDecorPainter(decor.playerPlayPath)
    val pausePainter = rememberReadyDecorPainter(decor.playerPausePath)
    val nextPainter = rememberReadyDecorPainter(decor.playerNextPath)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PixelIconButton(
            icon = PixelIcons.Shuffle,
            onClick = onToggleShuffle,
            contentDescription = "乱序",
            size = 40.dp,
            boxed = false,
            active = queue.order == PlaybackOrder.SHUFFLED,
        )
        if (prevPainter != null) {
            DecorTransportButton(
                painter = prevPainter,
                imageSize = 40.dp,
                boxSize = 52.dp,
                onClick = onPrev,
                contentDescription = "上一首",
            )
        } else {
            PixelIconButton(
                icon = PixelIcons.SkipPrevious,
                onClick = onPrev,
                contentDescription = "上一首",
                size = 52.dp,
                boxed = false,
            )
        }
        PlayTransportButton(
            playingIntent = playback.playingIntent,
            buffering = playback.buffering && playback.playingIntent,
            playPainter = playPainter,
            pausePainter = pausePainter,
            onClick = onTogglePlayPause,
        )
        if (nextPainter != null) {
            DecorTransportButton(
                painter = nextPainter,
                imageSize = 40.dp,
                boxSize = 52.dp,
                onClick = onNext,
                contentDescription = "下一首",
            )
        } else {
            PixelIconButton(
                icon = PixelIcons.SkipNext,
                onClick = onNext,
                contentDescription = "下一首",
                size = 52.dp,
                boxed = false,
            )
        }
        PixelIconButton(
            icon = when (queue.loopMode) {
                LoopMode.ONE -> PixelIcons.RepeatOne
                else -> PixelIcons.Repeat
            },
            onClick = onToggleLoop,
            contentDescription = when (queue.loopMode) {
                LoopMode.NONE -> "循环：关"
                LoopMode.ALL -> "循环：全部"
                LoopMode.ONE -> "循环：单曲"
            },
            size = 40.dp,
            boxed = false,
            active = queue.loopMode != LoopMode.NONE,
        )
    }
}

@Composable
internal fun PlayerSecondaryActions(
    downloadState: DownloadState?,
    onQueueClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onDownloadedClick: () -> Unit,
    onMoreClick: () -> Unit,
    dimColor: Color = PixelColors.pxTextDim,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerAction(
            icon = PixelIcons.BulletList,
            label = "队列",
            onClick = onQueueClick,
            contentDescription = "播放队列",
            dimColor = dimColor,
        )
        PlayerAction(
            icon = PixelIcons.BadgeCaptions,
            label = "歌词",
            onClick = onLyricsClick,
            dimColor = dimColor,
        )
        when {
            isDownloading(downloadState) -> PlayerAction(
                icon = PixelIcons.Loader,
                label = "下载中",
                onClick = {},
                enabled = false,
                iconTint = PixelColors.pxInfo,
                dimColor = dimColor,
            )
            isDownloaded(downloadState) -> PlayerAction(
                icon = PixelIcons.Check,
                label = "已下载",
                onClick = onDownloadedClick,
                iconTint = PixelColors.pxPrimary,
                contentDescription = "已下载，点击查看下载管理",
                dimColor = dimColor,
            )
            else -> PlayerAction(
                icon = PixelIcons.Download,
                label = "下载到本机",
                onClick = onDownloadClick,
                dimColor = dimColor,
            )
        }
        PlayerAction(
            icon = PixelIcons.MoreVertical,
            label = "更多",
            onClick = onMoreClick,
            dimColor = dimColor,
        )
    }
}

@Composable
internal fun PlayerCover(
    trackId: String,
    coverUrls: List<String>,
    size: Dp,
    onClick: (() -> Unit)? = null,
) {
    val shape = PixelCornerShape(steps = 3, step = 2.dp)
    val coverDefault = rememberReadyDecorPainter(LocalPixelDecor.current.playerCoverDefaultPath)
    Box(
        modifier = Modifier
            .size(size)
            .pixelShadow(offset = 4.dp, color = PixelColors.pxShadow, shape = shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "查看歌词",
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Crossfade(
            targetState = trackId to coverUrls,
            animationSpec = tween(150, easing = LinearEasing),
            label = "cover",
        ) { (_, frameUrls) ->
            var frameIndex by remember(frameUrls) { mutableIntStateOf(0) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(PixelColors.pxSurfaceHi),
                contentAlignment = Alignment.Center,
            ) {
                val frameUrl = frameUrls.getOrNull(frameIndex)
                if (frameUrl == null) {
                    PlayerCoverPlaceholder(coverDefault)
                } else {
                    SubcomposeAsyncImage(
                        model = frameUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        onState = {
                            if (it is AsyncImagePainter.State.Error &&
                                frameIndex < frameUrls.lastIndex
                            ) {
                                frameIndex++
                            }
                        },
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.None,
                    ) {
                        val state by painter.state.collectAsState()
                        if (state is AsyncImagePainter.State.Success) {
                            SubcomposeAsyncImageContent()
                        } else {
                            PlayerCoverPlaceholder(coverDefault)
                        }
                    }
                }
            }
        }
        Spacer(
            Modifier
                .matchParentSize()
                .pixelBorder(2.dp, PixelColors.pxBorder, shape),
        )
    }
}

@Composable
private fun PlayerCoverPlaceholder(coverDefault: AsyncImagePainter?) {
    if (coverDefault != null) {
        Image(
            painter = coverDefault,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    } else {
        Icon(
            PixelIcons.Music,
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = PixelColors.pxBorder.copy(alpha = 0.4f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeatureChipsRow(
    item: QueueItem,
    playback: PlaybackUiState,
    quality: Int,
    onQualityClick: () -> Unit,
    onSpeedClick: () -> Unit,
    dimColor: Color = PixelColors.pxTextDim,
) {
    val track = item.track
    val sourceLabel = when (track.sourceKind()) {
        SourceKind.BILIBILI -> "B站"
        SourceKind.YOUTUBE -> "YouTube"
        SourceKind.QQ -> "QQ"
        SourceKind.FILE -> "上传"
        SourceKind.NETEASE -> null
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (track.isVip) {
            FeatureTag(
                "VIP",
                color = PixelColors.pxWarn,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
        sourceLabel?.let {
            FeatureTag(
                it,
                color = dimColor,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
        PixelChip(
            label = qualityLabel(quality),
            icon = PixelIcons.BadgeHd,
            onClick = onQualityClick,
        )
        PixelChip(
            label = speedLabel(playback.speed),
            icon = when {
                playback.speed < 1.0f -> PixelIcons.SpeedSlow
                playback.speed <= 1.5f -> PixelIcons.SpeedMedium
                else -> PixelIcons.SpeedFast
            },
            onClick = onSpeedClick,
        )
    }
}

@Composable
private fun FeatureTag(label: String, color: Color, modifier: Modifier = Modifier) {
    PixelTag(label = label, color = color, modifier = modifier.height(24.dp))
}

@Composable
private fun PlayTransportButton(
    playingIntent: Boolean,
    buffering: Boolean,
    onClick: () -> Unit,
    playPainter: AsyncImagePainter? = null,
    pausePainter: AsyncImagePainter? = null,
) {
    val decorPainter = if (playingIntent) pausePainter else playPainter
    if (!buffering && decorPainter != null) {
        DecorTransportButton(
            painter = decorPainter,
            imageSize = 60.dp,
            boxSize = 68.dp,
            onClick = onClick,
            contentDescription = if (playingIntent) "暂停" else "播放",
        )
        return
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val softChrome = LocalPixelDecor.current.softChrome
    val translatePx = with(LocalDensity.current) { (if (softChrome) 2.dp else 4.dp).toPx() }
    Box(
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = when {
                    buffering -> "缓冲中"
                    playingIntent -> "暂停"
                    else -> "播放"
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    if (pressed) {
                        translationX = translatePx
                        translationY = translatePx
                    }
                }
                .size(68.dp)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 3, step = 2.dp),
                    backgroundColor = PixelColors.pxPrimary,
                    borderColor = PixelColors.pxBorderHi,
                    borderWidth = 2.dp,
                    shadowColor = if (pressed) null else PixelColors.pxShadow,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (buffering) {
                val degrees = rememberSpinDegrees()
                Icon(
                    imageVector = PixelIcons.Loader,
                    contentDescription = null,
                    tint = PixelColors.pxOnPrimary,
                    modifier = Modifier
                        .size(32.dp)
                        .graphicsLayer { rotationZ = degrees },
                )
            } else {
                Icon(
                    imageVector = if (playingIntent) PixelIcons.Pause else PixelIcons.Play,
                    contentDescription = null,
                    tint = PixelColors.pxOnPrimary,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
    }
}

@Composable
private fun DecorTransportButton(
    painter: AsyncImagePainter,
    imageSize: Dp,
    boxSize: Dp,
    onClick: () -> Unit,
    contentDescription: String,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        Modifier
            .size(boxSize)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(imageSize)
                .graphicsLayer { alpha = if (pressed) 0.65f else 1f },
        )
    }
}

@Composable
private fun PlayerAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconTint: Color = Color.Unspecified,
    contentDescription: String = label,
    dimColor: Color = PixelColors.pxTextDim,
) {
    Column(
        modifier = modifier
            .sizeIn(minWidth = 56.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = chromeIcon(icon),
            contentDescription = null,
            tint = when {
                iconTint != Color.Unspecified -> chromeColor(iconTint)
                enabled -> chromeColor(PixelColors.pxText)
                else -> chromeColor(PixelColors.pxTextDim)
            },
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.height(4.dp))
        PixelText(
            text = label,
            style = PixelTypography.caption,
            color = if (enabled) dimColor else dimColor.copy(alpha = 0.6f),
            maxLines = 1,
        )
    }
}
