package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelSlider
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import kotlin.math.abs
import kotlinx.coroutines.delay

/** seek 后轮询追平判定窗口：|positionMs - target| ≤ 750ms 即视为到位 */
private const val PENDING_SEEK_TOLERANCE_MS = 750L

/** pending 兜底超时：seek 未生效/轮询停滞时 1.5s 归还实时进度 */
private const val PENDING_SEEK_TIMEOUT_MS = 1500L

/**
 * pending 归还判定（JVM 直测）：落入容差窗即归还；否则按发起侧（pendingFromMs）
 * 与目标侧方向分判——前向须轮询越过目标，后向以发起侧水位判落地。
 */
internal fun pendingSeekSettled(positionMs: Long, pendingMs: Long, pendingFromMs: Long): Boolean =
    abs(positionMs - pendingMs) <= PENDING_SEEK_TOLERANCE_MS ||
        if (pendingFromMs <= pendingMs) positionMs >= pendingMs else positionMs < pendingFromMs

/**
 * `SeekBar.onValueChangeFinished` 的提交目标解算：NaN 拒，否则 `dragValue * durationMs`。
 */
internal fun finishSeekTarget(dragValue: Float, durationMs: Long): Long? =
    dragValue.takeUnless { it.isNaN() }?.let { (it * durationMs).toLong() }

/**
 * 可拖进度条 + 双端 `mono` 时间标签（拖动/pending 值按条目 `queueId` 键控，
 * 消松手回跳与跨曲串 seek）。
 */
@Composable
internal fun SeekBar(
    queueId: Long,
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long, Long) -> Unit,
    dimColor: Color = PixelColors.pxTextDim,
) {
    var dragValue by remember(queueId) { mutableFloatStateOf(Float.NaN) }
    var pendingSeekMs by remember(queueId) { mutableStateOf<Long?>(null) }
    var pendingSeekFromMs by remember(queueId) { mutableStateOf<Long?>(null) }
    val dragging = !dragValue.isNaN()
    val effectivePosition = if (dragging) {
        (dragValue * durationMs).toLong()
    } else {
        pendingSeekMs ?: positionMs
    }
    val currentDurationMs by rememberUpdatedState(durationMs)
    val currentPositionMs by rememberUpdatedState(positionMs)
    val currentOnSeek by rememberUpdatedState(onSeek)

    LaunchedEffect(positionMs, pendingSeekMs) {
        val pending = pendingSeekMs ?: return@LaunchedEffect
        if (pendingSeekSettled(positionMs, pending, pendingSeekFromMs ?: positionMs)) {
            pendingSeekMs = null
            pendingSeekFromMs = null
        }
    }
    LaunchedEffect(pendingSeekMs) {
        if (pendingSeekMs == null) return@LaunchedEffect
        delay(PENDING_SEEK_TIMEOUT_MS)
        pendingSeekMs = null
        pendingSeekFromMs = null
    }

    Column(Modifier.fillMaxWidth()) {
        key(queueId) {
            PixelSlider(
                value = progressFraction(effectivePosition, durationMs),
                onValueChange = {
                    dragValue = it
                    pendingSeekMs = null
                    pendingSeekFromMs = null
                },
                onValueChangeFinished = {
                    finishSeekTarget(dragValue, durationMs)?.let { target ->
                        pendingSeekMs = target
                        pendingSeekFromMs = positionMs
                        onSeek(target, queueId)
                    }
                    dragValue = Float.NaN
                },
                enabled = durationMs > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(queueId) {
                        awaitEachGesture {
                            awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            val up = waitForUpOrCancellation(PointerEventPass.Initial)
                            val duration = currentDurationMs
                            if (up != null && duration > 0 && size.width > 0) {
                                up.consume()
                                val fraction = (up.position.x / size.width).coerceIn(0f, 1f)
                                val target = (fraction * duration).toLong()
                                pendingSeekMs = target
                                pendingSeekFromMs = currentPositionMs
                                currentOnSeek(target, queueId)
                            }
                        }
                    },
            )
        }
        Row(Modifier.fillMaxWidth()) {
            PixelText(
                formatDurationMs(effectivePosition),
                style = PixelTypography.mono,
                color = dimColor,
            )
            Spacer(Modifier.weight(1f))
            PixelText(
                if (isIpodChrome() && durationMs > 0) {
                    "−${formatDurationMs((durationMs - effectivePosition).coerceAtLeast(0))}"
                } else {
                    formatDurationMs(durationMs)
                },
                style = PixelTypography.mono,
                color = dimColor,
            )
        }
    }
}
