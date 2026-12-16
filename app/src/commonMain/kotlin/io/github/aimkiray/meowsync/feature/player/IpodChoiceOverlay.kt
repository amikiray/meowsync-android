package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdOverlay
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex

/**
 * 通用 iPod LCD 单选弹层：合并倍速与音质选择器的重复转盘/返回/列表样板。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun <T> IpodChoiceOverlay(
    title: String,
    options: List<T>,
    initialIndex: Int,
    keyOf: (T) -> Any,
    labelOf: (T) -> String,
    valueOf: (T) -> String?,
    isChecked: (T) -> Boolean,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    var highlight by remember(initialIndex) {
        mutableIntStateOf(initialIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0)))
    }
    val liveHighlight = rememberLiveSelectionIndex(highlight)
    val enabled = remember(options.size) { List(options.size) { true } }
    val listState = rememberLazyListState()

    IpodLcdOverlay {
        val lcd = LocalIpodColors.current
        LaunchedEffect(highlight) {
            listState.jumpToSelectedIfHidden(highlight)
        }
        BackHandler(enabled = LocalIpodDestinationActive.current) { onDismiss() }
        IpodMenuTarget(
            itemCount = options.size,
            onStep = { delta ->
                val next = liveHighlight.step(enabled, delta).coerceAtLeast(0)
                liveHighlight.sync(next)
                highlight = next
            },
            onActivate = {
                options.getOrNull(liveHighlight.current)?.let { item ->
                    onSelect(item)
                    onDismiss()
                }
            },
            onLocalBack = {
                onDismiss()
                true
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .background(lcd.background),
        ) {
            IpodStatusBar(
                title = title,
                playing = LocalIpodPlaying.current,
            )
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(options, key = { _, option -> keyOf(option) }) { index, option ->
                    IpodSettingsRow(
                        label = labelOf(option),
                        value = valueOf(option),
                        selected = index == highlight,
                        navigable = false,
                        checked = isChecked(option),
                        onClick = {
                            highlight = index
                            onSelect(option)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}
