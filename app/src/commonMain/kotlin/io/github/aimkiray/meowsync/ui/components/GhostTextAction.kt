package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * Ghost 文字钮（§5.1 Ghost 语义）：无框文字，pressed 变 `pxPrimary`，
 * disabled 压 `pxTextDim`，危险项传 `pxError`。
 *
 * 归一 DownloadsScreen/SettingsScreen 两份逐字相同的私有实现（F-06）；
 * 与 `PixelButton(variant=Ghost)` 是不同几何件（40dp 帧高 + 16dp 横垫 +
 * 无自定义色），不互换。
 */
@Composable
fun GhostTextAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = PixelColors.pxText,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val base = io.github.aimkiray.meowsync.ui.pixel.chromeColor(color)
    val dim = io.github.aimkiray.meowsync.ui.pixel.chromeColor(PixelColors.pxTextDim)
    val accent = io.github.aimkiray.meowsync.ui.pixel.chromeColor(PixelColors.pxPrimary)
    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        PixelText(
            text = label,
            style = PixelTypography.body,
            color = ghostActionTextColor(
                enabled = enabled,
                pressed = pressed,
                base = base,
                disabledColor = dim,
                pressedColor = accent,
            ),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/**
 * Ghost 文字钮文案色优先级（JVM 直测，原两处 `when` 归一）：disabled > pressed > base。
 */
internal fun ghostActionTextColor(
    enabled: Boolean,
    pressed: Boolean,
    base: Color,
    disabledColor: Color,
    pressedColor: Color,
): Color = when {
    !enabled -> disabledColor
    pressed -> pressedColor
    else -> base
}
