package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelRadio
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import kotlin.math.abs

/**
 * §13.4 倍速弹出层（`PlaybackController.setSpeed` → 生效 + DataStore 持久化，§8.2）。
 * 档位见 [SPEED_OPTIONS]（SPEED_RANGE 0.5–3.0 内常用档）。
 *
 * §6.12 像素换皮：`PixelBottomSheet` 外壳；选项行 = `PixelListItem` +
 * `PixelIcons.Speed*` 档速图标 + `PixelRadio` 方勾，选中行 `pxPrimary` 主行；
 * 「默认」徽标保留为 supporting 文案（1.0x 档）。
 */
@OptIn(ExperimentalMaterial3Api::class)   // PixelBottomSheet 的默认 sheetState 参数在调用侧展开
@Composable
fun SpeedSheet(
    current: Float,
    onSelect: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val ipod = isIpodChrome()
    val lcd = if (ipod) LocalIpodColors.current else null
    PixelBottomSheet(onDismiss = onDismiss) {
        Column {
            PixelText(
                text = "播放速度",
                style = PixelTypography.title,
                color = PixelColors.pxText,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            PixelDivider(thickness = 1.dp)
            SPEED_OPTIONS.forEach { speed ->
                val selected = abs(speed - current) < 0.001f
                val select = { onSelect(speed); onDismiss() }
                PixelListItem(
                    headline = speedLabel(speed),
                    supporting = if (abs(speed - 1.0f) < 0.001f) "默认" else null,
                    selected = selected,
                    marqueeHeadline = false,
                    onClick = select,
                    leading = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = chromeIcon(speedIcon(speed)),
                                contentDescription = null,
                                tint = when {
                                    lcd != null && selected -> lcd.selectedForeground
                                    lcd != null -> lcd.textSecondary
                                    selected -> PixelColors.pxPrimary
                                    else -> PixelColors.pxTextDim
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(2.dp))
                            PixelRadio(selected = selected, onClick = select)
                        }
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** §6.12 档速图标：<1.0 慢、≤1.5 中、其余快。 */
private fun speedIcon(speed: Float) = when {
    speed < 1.0f -> PixelIcons.SpeedSlow
    speed <= 1.5f -> PixelIcons.SpeedMedium
    else -> PixelIcons.SpeedFast
}
