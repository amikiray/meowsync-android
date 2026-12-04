package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.pixelFrame

/**
 * 行内 caption 像素徽标（`PixelBadge` 的 CJK 姊妹档）：同款 1dp 同色描边 +
 * `color@12%` 底，字号走 `caption`——徽标文案含 CJK（排队中/已暂停/B站/上传），
 * 不走 8sp `chip`（§3.2 CJK 绝对下限 10sp）。
 *
 * 归一六处并行实现：TrackRow.SourceTag、DownloadsScreen.StateTag（icon + 5dp
 * 横垫走 `icon`/`contentPadding` 参数）、PlayerScreen.FeatureTag（24dp 高槽由
 * 调用方经 `modifier` 传入）、LyricsScreen.LyricSourceTag、
 * HomeScreen.DownloadedTag、ArchivesTab.ProvenanceTag。
 */
@Composable
fun PixelTag(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
) {
    val tagColor = io.github.aimkiray.meowsync.ui.pixel.chromeColor(color)
    if (io.github.aimkiray.meowsync.ui.ipod.isIpodChrome()) {
        Row(
            modifier = modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(icon),
                    contentDescription = null,
                    tint = tagColor,
                    modifier = Modifier.size(10.dp),
                )
                Spacer(Modifier.width(3.dp))
            }
            PixelText(
                text = label,
                style = PixelTypography.caption,
                color = tagColor,
                maxLines = 1,
            )
        }
        return
    }
    Box(
        modifier.pixelFrame(
            shape = PixelCornerShape(steps = 2, step = 1.dp),
            backgroundColor = tagColor.copy(alpha = 0.12f),
            borderColor = tagColor,
            borderWidth = 1.dp,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tagColor,
                    modifier = Modifier.size(10.dp),
                )
                Spacer(Modifier.width(3.dp))
            }
            PixelText(
                text = label,
                style = PixelTypography.caption,
                color = tagColor,
                maxLines = 1,
            )
        }
    }
}
