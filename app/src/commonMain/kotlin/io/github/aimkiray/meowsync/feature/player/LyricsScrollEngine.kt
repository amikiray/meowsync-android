package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// ── §13.4 滚动跟随引擎（自 LyricsScreen.kt 拆分）：SyncedLyrics 隐式状态机 ──
// （跟随/抑制/程序滚动令牌/首落位/lines 重建世代）+ centerLyricLine 两阶段居中
// + 居中数学纯函数。渲染件在 LyricListItems.kt。

/**
 * synced=true 滚动词表：
 * - `currentLine = lines.lastIndexWhere { timeMs <= pos+offsetMs }`（§13.4）
 * - 位置流在本层 collect + `derivedStateOf` 计算高亮行——8.3Hz 内插发射只失效
 *   高亮判等行，不再重组整屏
 * - 换行 → 高亮行滚到视口垂直居中（NetEase/Finamp 惯例）；`contentPadding =
 *   vertical vpH/2` 让首行/末行也能居中（替代原固定 spacer item）
 * - 列表态按曲目键控（换曲丢弃残留滚动态）；首次组合直跳落位
 * - 用户拖动列表 → 自**滚动结束**起暂停跟随 USER_SCROLL_PAUSE_MS
 */
@Composable
internal fun SyncedLyrics(
    trackId: String?,
    lines: List<LyricLine>,
    positionFlow: StateFlow<LyricPosition>,
    /**
     * 所呈词表属主的队列条目身份（`ui.queueId`——R4-01 终配对锚）：位置流
     * 与 `ui`（lines/标题）分属两条独立发布流，样本属主 != 所呈词表属主时
     * 显 0（双双 null 亦算匹配——该位置本就 0）
     */
    linesOwnerQueueId: Long?,
    offsetMs: Int,
    fontScale: Float,
    onLineClick: (LyricLine) -> Unit,
    modifier: Modifier = Modifier,
    /** 词文色地板参考底——LyricsScreen 透传 adaptiveDecorWash 的 effBg；默认 pxBg 与旧行为等价 */
    legibleRef: Color = PixelColors.pxBg,
) {
    // 以条目实例身份 linesOwnerQueueId 为键（缺省回退 trackId），同曲连播两遍不继承上遍滚位与抑制窗
    val scrollKey: Any? = linesOwnerQueueId ?: trackId
    val listState = remember(scrollKey) { LazyListState() }
    // 不做 `by` 解包——把 State.value 读取推迟到 derivedStateOf 内部，避免 8.3Hz
    // 内插发射在 SyncedLyrics 组合体直接触发全列表重组（D-H4）
    val sampleState = positionFlow.collectAsStateWithLifecycle()
    // lines/offsetMs/linesOwnerQueueId 变化须重建 derived；
    // sampleState.value 仅在 derivedStateOf 内部读取，仅高亮行号翻转才失效组合
    val currentLine by remember(lines, offsetMs, linesOwnerQueueId) {
        derivedStateOf {
            val posMs = pairedLyricPosition(sampleState.value, linesOwnerQueueId)
            currentLyricIndex(lines, posMs, offsetMs.toLong())
        }
    }

    var autoScrollSuppressedUntil by remember(scrollKey) { mutableLongStateOf(0L) }
    var programmaticScroll by remember(scrollKey) { mutableStateOf(false) }
    var userScrollSeen by remember(scrollKey) { mutableStateOf(false) }
    var firstPositioned by remember(scrollKey) { mutableStateOf(false) }
    var scrollGeneration by remember(scrollKey) { mutableIntStateOf(0) }
    var prevLines by remember(scrollKey) { mutableStateOf(lines) }
    var resumeFollowToken by remember(scrollKey) { mutableIntStateOf(0) }

    // 同时监听 DragInteraction 与 isScrollInProgress：即使手指在程序动画中途打断无缝接管滚动，
    // 也能捕获 DragInteraction.Start 准确挂上 4s 抑制窗
    LaunchedEffect(listState) {
        launch {
            listState.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) {
                    userScrollSeen = true
                }
            }
        }
        snapshotFlow { listState.isScrollInProgress }.collect { inProgress ->
            if (inProgress && !programmaticScroll) {
                userScrollSeen = true
            } else if (!inProgress && userScrollSeen) {
                userScrollSeen = false
                autoScrollSuppressedUntil = platformUptimeMillis() + USER_SCROLL_PAUSE_MS
            }
        }
    }

    // 4s 抑制窗自然到期后主动触发一次重居中（长句/间奏/暂停期间不卡在手动滚位）
    LaunchedEffect(autoScrollSuppressedUntil) {
        if (autoScrollSuppressedUntil <= 0L) return@LaunchedEffect
        val wait = autoScrollSuppressedUntil - platformUptimeMillis()
        if (wait > 0L) delay(wait)
        if (platformUptimeMillis() >= autoScrollSuppressedUntil && !listState.isScrollInProgress) {
            resumeFollowToken++
        }
    }

    // BoxWithConstraints 取歌词视口高 vpH(px)：LazyColumn 上下
    // contentPadding=vpH/2——首行/末行也能滚到视口中央（居中余量由 padding 提供）
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val vpH = constraints.maxHeight
        val density = LocalDensity.current
        val vpHalf = with(density) { (vpH / 2).toDp() }
        // 冷启行高估算随字号缩放（真实行高由四档 scaledLyricStyle 决定）
        val fallbackRowPx = with(density) { (AVG_ROW_HEIGHT_DP * fontScale).dp.roundToPx() }

        LaunchedEffect(scrollKey, currentLine, vpH, lines, fontScale, resumeFollowToken) {
            if (vpH <= 0 || currentLine < 0 ||
                platformUptimeMillis() < autoScrollSuppressedUntil ||
                listState.isScrollInProgress
            ) {
                return@LaunchedEffect
            }
            val linesRebuilt = prevLines !== lines
            prevLines = lines
            val farJump = abs(currentLine - listState.firstVisibleItemIndex) > FAR_JUMP_LINES
            programmaticScroll = true
            val gen = ++scrollGeneration
            try {
                listState.centerLyricLine(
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
            // v5 §0#4：边缘渐隐挂列表自身（DstIn alpha 遮罩，非叠加色带）
            modifier = Modifier.fillMaxSize().lyricsEdgeFade(),
            contentPadding = PaddingValues(vertical = vpHalf),
        ) {
            // R6-02 纵深防御：key 含所呈词表属主戳——条目翻转（含同曲异
            // 条目）整列重挂，残留行的旧 onLineClick 闭包随组合销毁，
            // 不可被重绑到新条目名下
            itemsIndexed(lines, key = { i, _ -> "$linesOwnerQueueId#$i" }) { i, line ->
                LyricRow(
                    line = line,
                    highlighted = i == currentLine,
                    fontScale = fontScale,
                    onLineClick = { targetMs ->
                        // 点击歌词行跳播立即解除手动滚动抑制并触发居中
                        autoScrollSuppressedUntil = 0L
                        userScrollSeen = false
                        resumeFollowToken++
                        onLineClick(targetMs)
                    },
                    legibleRef = legibleRef,
                )
            }
        }
    }
}

/**
 * 两阶段把第 [index] 行滚到视口垂直居中（animate/直跳共用）：
 * 1. 以估算行高发首次滚动：目标行已可见直接用其实测行高，否则取可见行均高，
 *    冷启动（无可见行）用 [fallbackRowPx]；scrollOffset 取实测
 *    `layoutInfo.beforeContentPadding` 的通用式（[centerScrollOffset]）；
 * 2. 落位后读 `layoutInfo.visibleItemsInfo` 实测 offset/size 做增量修正
 *    （[centerError]）：offset 原点 = 内容区起点（beforeContentPadding 处
 *    offset=0，非视口顶缘），行顶视口 y = beforePad + offset；
 *    scrollToItem(i, s) 落位后 offset = -s，与 scrollOffset 反向线性，故
 *    `applied += error` 单趟即精确落位；`|error| <= 8px` 收，最多两趟防
 *    奇异残差。
 */
private suspend fun LazyListState.centerLyricLine(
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
    repeat(CENTER_FIX_PASSES) {
        // scrollToItem 不保证返回时 layoutInfo 已反映新位置（未布过时挂起等帧）——
        // 先等一帧再量，确保读到落位后的实测 offset
        withFrameNanos { }
        val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
        val error = centerError(
            offset = info.offset,
            size = info.size,
            vpH = viewportH,
            beforePad = layoutInfo.beforeContentPadding,
        )
        if (abs(error) <= CENTER_FIX_THRESHOLD_PX) return
        applied += error
        scrollToItem(index, applied)
    }
}

/**
 * R4-01 终配对的**真决策**（`SyncedLyrics` 收集点原子判定）：位置流与 `ui`
 *（lines/标题）分属两条独立发布流——样本属主 `ownerQueueId` != 所呈词表属主
 * `linesOwnerQueueId`（`ui.queueId`）→ 0；双双 null 亦算匹配（该位置本就 0）。
 */
internal fun pairedLyricPosition(sample: LyricPosition, linesOwnerQueueId: Long?): Long =
    if (sample.ownerQueueId == linesOwnerQueueId) sample.positionMs else 0L

private const val AVG_ROW_HEIGHT_DP = 96
private const val CENTER_FIX_THRESHOLD_PX = 8
private const val CENTER_FIX_PASSES = 2
private const val USER_SCROLL_PAUSE_MS = 4_000L
private const val FAR_JUMP_LINES = 10

// ── 居中数学（纯函数，PlayerUiLogicTest 直测）─────────────────────────────
// LazyListItemInfo.offset 原点 = 内容区起点：行顶视口 y = beforePad + offset；
// scrollToItem(i, s) 落位后 info.offset = -s。居中目标 = 行中点贴视口中点，即
// 行顶 y* = (vpH - itemH)/2 → offset* = (vpH - itemH)/2 - beforePad。

/** scrollToItem 居中偏移 s* = -offset*；contentPadding(top = vpH/2) 时退化为 itemH/2。 */
internal fun centerScrollOffset(itemH: Int, vpH: Int, beforePad: Int): Int =
    beforePad - (vpH - itemH) / 2

/**
 * 实测偏移误差 = 行顶当前视口 y − 居中目标 y。>0 行偏低，因 offset = −s 线性，
 * `scrollOffset += error` 使其减小 error → 单趟精确落位；<0 行偏高反向同理。
 */
internal fun centerError(offset: Int, size: Int, vpH: Int, beforePad: Int): Int =
    (offset + beforePad) - (vpH - size) / 2
