package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.ipodDestructiveHeaderForeground

internal class IpodLcdOverlayEntry(
    val id: Any,
    content: @Composable () -> Unit,
) {
    val contentState = mutableStateOf(content)
}

internal class IpodLcdOverlayHost {
    private val _entries = mutableStateListOf<IpodLcdOverlayEntry>()
    val entries: List<IpodLcdOverlayEntry> get() = _entries

    fun register(id: Any, content: @Composable () -> Unit) {
        val existing = _entries.firstOrNull { it.id == id }
        if (existing != null) {
            existing.contentState.value = content
        } else {
            _entries.add(IpodLcdOverlayEntry(id, content))
        }
    }

    fun unregister(id: Any) {
        _entries.removeAll { it.id == id }
    }
}

internal val LocalIpodLcdOverlayHost = staticCompositionLocalOf<IpodLcdOverlayHost?> { null }

/**
 * Renders [content] inside the iPod LCD bezel via [LocalIpodLcdOverlayHost] so dialogs,
 * bottom sheets, and full-LCD pickers stay strictly clipped to the LCD screen and never
 * escape onto the chassis or click wheel.
 */
@Composable
internal fun IpodLcdOverlay(
    content: @Composable BoxScope.() -> Unit,
) {
    val host = LocalIpodLcdOverlayHost.current ?: return
    val destinationActive = LocalIpodDestinationActive.current
    val id = remember { Any() }
    val latestContent by rememberUpdatedState(content)
    val latestDestinationActive by rememberUpdatedState(destinationActive)
    val entryContent = remember {
        @Composable {
            CompositionLocalProvider(
                LocalIpodDestinationActive provides latestDestinationActive,
                LocalIpodInOverlay provides true,
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent()
                                }
                            }
                        },
                ) {
                    latestContent()
                }
            }
        }
    }
    DisposableEffect(host, id, destinationActive) {
        if (destinationActive) {
            host.register(id, entryContent)
        } else {
            host.unregister(id)
        }
        onDispose { host.unregister(id) }
    }
}

/**
 * Compact click-wheel-focusable action button for LCD-contained dialogs and form pages.
 */
@Composable
internal fun IpodOverlayActionButton(
    label: String,
    focused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    primary: Boolean = false,
) {
    val lcd = LocalIpodColors.current
    val shape = RoundedCornerShape(4.dp)
    val fg = when {
        !enabled -> lcd.textSecondary.copy(alpha = 0.5f)
        focused && destructive -> ipodDestructiveHeaderForeground(lcd)
        focused -> lcd.selectedForeground
        destructive -> lcd.error
        primary -> lcd.selectedBottom
        else -> lcd.text
    }
    val bgModifier = when {
        !enabled -> Modifier.background(lcd.surface, shape)
        focused && destructive -> Modifier.background(lcd.error, shape)
        focused -> Modifier.background(lcd.selectedBrush, shape)
        else -> Modifier.background(lcd.surface, shape)
    }
    val borderColor = when {
        !enabled -> lcd.divider
        focused && destructive -> lcd.text
        focused -> lcd.selectedBorderBottom
        destructive -> lcd.error
        primary -> lcd.selectedBottom
        else -> lcd.divider
    }
    val borderWidth = if (focused && enabled) 1.5.dp else 1.dp
    Box(
        modifier
            .heightIn(min = 32.dp)
            .clip(shape)
            .then(bgModifier)
            .border(borderWidth, borderColor, shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics {
                selected = focused && enabled
                if (!enabled) disabled()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = IpodTypography.bodySm.copy(
                fontWeight = if (focused || primary || destructive) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = fg,
            fontFamily = IpodLcdFontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
