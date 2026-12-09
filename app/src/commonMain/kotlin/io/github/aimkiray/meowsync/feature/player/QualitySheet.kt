package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelRadio
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * 默认音质选择（§14：320000 高音质 / 192000 标准 → `br` 参数与 prefer=best 映射）。
 * 写 `SettingsRepository.setAudioQuality`（取值域已由仓库层约束）。
 *
 * §6.12 像素换皮：`PixelBottomSheet` 外壳（M3 手势/焦点行为全继承），
 * 选项行 = `PixelListItem` + 前置 `PixelRadio`（方勾），选中行 `pxPrimary` 主行
 * + 左 3dp 条；行与 radio 同一点击动作（选中即关）。
 */
@OptIn(ExperimentalMaterial3Api::class)   // PixelBottomSheet 的默认 sheetState 参数在调用侧展开
@Composable
fun QualitySheet(
    currentBr: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    PixelBottomSheet(onDismiss = onDismiss) {
        Column {
            PixelText(
                text = "默认音质",
                style = PixelTypography.title,
                color = PixelColors.pxText,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            PixelDivider(thickness = 1.dp)
            QUALITY_OPTIONS.forEach { (br, label, desc) ->
                val select = { onSelect(br); onDismiss() }
                PixelListItem(
                    headline = label,
                    supporting = desc,
                    selected = br == currentBr,
                    marqueeHeadline = false,
                    onClick = select,
                    leading = {
                        PixelRadio(
                            selected = br == currentBr,
                            onClick = select,
                        )
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** (br, 标题, 说明) — Pixel QualitySheet 与 iPod IpodQualityOverlay 共用单源 */
internal val QUALITY_OPTIONS = listOf(
    Triple(SettingsRepository.QUALITY_HIGH, "高音质", "320 kbps"),
    Triple(SettingsRepository.QUALITY_STANDARD, "标准", "192 kbps"),
)
