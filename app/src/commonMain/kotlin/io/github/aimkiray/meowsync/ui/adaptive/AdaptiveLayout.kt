package io.github.aimkiray.meowsync.ui.adaptive

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * U-LAYOUT 自适应基础设施（零依赖）。
 *
 * 窗口宽度档按 Material 断点：<600 Compact / <840 Medium / ≥840 Expanded。
 * 来源 = `LocalWindowInfo.containerSize`（跟随窗口，折叠/分屏/旋转均实时——
 * MainActivity 声明 configChanges 不重建，故只能读 Compose 响应式源，
 * 先例 LoadingBox/LoginScreen）。
 */
enum class WindowWidthClass { Compact, Medium, Expanded }

/** 断点纯函数（JVM 直测）。 */
fun windowWidthClassOf(width: Dp): WindowWidthClass = when {
    width < 600.dp -> WindowWidthClass.Compact
    width < 840.dp -> WindowWidthClass.Medium
    else -> WindowWidthClass.Expanded
}

/** 读当前窗口宽度档（每次组合重读 containerSize，非首帧快照）。仅 AppScaffold 调用并注入。 */
@Composable
fun currentWindowWidthClass(): WindowWidthClass {
    val widthPx = LocalWindowInfo.current.containerSize.width
    return windowWidthClassOf(with(LocalDensity.current) { widthPx.toDp() })
}

/** 由 AppScaffold 最外层注入；页面只读本 Local，不各自再算。默认 Compact（预览/未注入兜底）。 */
val LocalWindowWidthClass: ProvidableCompositionLocal<WindowWidthClass> =
    compositionLocalOf { WindowWidthClass.Compact }

/** 宽度 token（裁决稿 §A）。 */
object AdaptiveWidths {
    /** 浏览型列表：我的歌单/已下载/歌单曲目/历史/下载/搜索/队列；MiniPlayer 内容行 */
    val List: Dp = 720.dp
    val Settings: Dp = 640.dp
    val Form: Dp = 480.dp
    /** 歌词文字列 */
    val Text: Dp = 640.dp
    val Snackbar: Dp = 560.dp
    val NavBarItems: Dp = 480.dp
    val QuickActions: Dp = 560.dp
    /** PlayerScreen 单列内容宽（数值与原 CONTENT_MAX_WIDTH_DP 一致） */
    val Player: Dp = 560.dp
}

/**
 * 列表居中单侧留白：`max((containerWidth - cap) / 2, 0)`。
 * containerWidth 必须是**当前容器**宽（BoxWithConstraints.maxWidth），不是窗口宽。
 * 非有限值（无界约束 Dp.Infinity / Unspecified）返回 0。
 */
fun centeredSideInset(containerWidth: Dp, cap: Dp): Dp =
    if (!containerWidth.value.isFinite()) 0.dp
    else ((containerWidth - cap) / 2).coerceAtLeast(0.dp)

/**
 * Lazy 列表 contentPadding：水平 = 居中留白 + 原有横向内边距 [horizontal]，
 * 纵向原样透传。列表本体保持 fillMaxSize（整屏可滚、下拉刷新手势区不缩）。
 */
fun centeredContentPadding(
    containerWidth: Dp,
    cap: Dp,
    horizontal: Dp = 0.dp,
    top: Dp = 0.dp,
    bottom: Dp = 0.dp,
): PaddingValues {
    val side = centeredSideInset(containerWidth, cap) + horizontal
    return PaddingValues(start = side, top = top, end = side, bottom = bottom)
}

/**
 * 非 Lazy 列限宽居中：`fillMaxWidth → wrapContentWidth(Center) → widthIn(max) → fillMaxWidth`。
 * 末尾 fillMaxWidth 让内容恒取 min(可用宽, cap)（否则无 weight/fill 子项的列会缩成内容宽）。
 * 顺序陷阱同 PlayerScreen 注释：widthIn 必须先于其后的 fillMaxWidth。
 * 只改宽度约束，纵向 min/max 原样透传（verticalScroll 内 Arrangement.Center 仍成立）。
 */
fun Modifier.centeredMaxWidth(cap: Dp): Modifier =
    this
        .fillMaxWidth()
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = cap)
        .fillMaxWidth()
