package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdFontFamily
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * DESIGN.md §5.5–5.8/6.16 控件族：输入/选择/进度。
 */

/**
 * §5.5 输入框：`pxSurface` 底 `2dp` 描边（error=`pxError`、focused=`pxPrimary`）
 * + 上置 caption label + 下置 supporting。光标沿用系统 2dp（块光标为增强项）。
 * F-03：`trailing` 框内右端附件槽（eye 显隐等）；`contentType` 透传 autofill
 * 类型挂进输入语义节点。
 */
@Composable
fun PixelTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    isError: Boolean = false,
    supporting: String? = null,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
    /** 紧凑档：min 48→40dp、纵 padding 10→6dp（顶栏内嵌搜索框用）。 */
    dense: Boolean = false,
    /** 框内右端附件槽（eye 显隐等）：BoxScope 型槽位——视觉在像素框内右端、
     *  与输入行垂直居中；语义为字段兄弟节点、不入字段 merge 域。 */
    trailing: (@Composable BoxScope.() -> Unit)? = null,
    /** autofill 类型透传（ContentType.Username/Password/NewPassword…）——挂进
     *  输入语义节点，调用方不再自套外层 mergeDescendants。 */
    contentType: ContentType? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val ipod = isIpodChrome()
    val lcd = if (ipod) LocalIpodColors.current else null
    val borderColor = when {
        isError -> if (ipod) lcd!!.error else PixelColors.pxError
        focused -> if (ipod) lcd!!.selectedBottom else PixelColors.pxPrimary
        else -> if (ipod) lcd!!.divider else PixelColors.pxBorder
    }
    val fieldBg = lcd?.surface ?: PixelColors.pxSurface
    val fieldFg = lcd?.text ?: PixelColors.pxText
    val fieldDim = lcd?.textSecondary ?: PixelColors.pxTextDim
    val fieldStyle = if (ipod) {
        IpodTypography.body.copy(color = fieldFg)
    } else {
        PixelTypography.body.copy(color = PixelColors.pxText)
    }
    // 参数名与 SemanticsPropertyReceiver.contentType 撞名——semantics 域内
    // 裸名恒解析到接收域属性（读出为 null 的自赋值死码），出域捕获再写入
    val autofillType = contentType
    // F-03 merge 域收窄为输入行（「视觉在框内、结构在 merge 子树外」）：
    // BasicTextField 内部语义节点恒 mergeDescendants——trailing 若挂进
    // decorationBox 必被并入输入节点（TalkBack 失去独立焦点、误触显隐），
    // 故 trailing 以 Box 锚定层作字段兄弟：视觉仍在框内右端；label/
    // supporting 亦不再并入（外层 Column 不 merge）。
    Column(modifier) {
        label?.let {
            if (ipod) {
                Text(
                    text = it,
                    style = IpodTypography.caption,
                    color = fieldDim,
                    fontFamily = IpodLcdFontFamily,
                )
            } else {
                PixelText(it, style = PixelTypography.caption, color = PixelColors.pxTextDim)
            }
            Spacer(Modifier.height(4.dp))
        }
        // 字段 + trailing 锚定层（仅包 BasicTextField，label/supporting 不计入）
        Box {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                // merge 域=输入节点：placeholder/输入语义并入同节点；error 同入；
                // contentType 落其上保住 autofill 关联
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        if (isError) error("输入有误")
                        if (autofillType != null) this.contentType = autofillType
                    },
                enabled = enabled,
                textStyle = fieldStyle,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                singleLine = singleLine,
                visualTransformation = visualTransformation,
                interactionSource = interactionSource,
                cursorBrush = SolidColor(if (ipod) fieldFg else PixelColors.pxPrimary),
                decorationBox = { inner ->
                    // 像素帧+内边距留在 decorationBox：end 让位 52dp（trailing
                    // 4+40+8）——文本/光标不拖到图标底下
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(
                                min = when {
                                    ipod && dense -> 32.dp
                                    dense -> 40.dp
                                    else -> 48.dp
                                },
                            )
                            .then(
                                if (ipod) {
                                    Modifier
                                        .background(fieldBg)
                                        .drawBehind {
                                            drawRect(
                                                borderColor,
                                                topLeft = Offset(0f, size.height - 1.dp.toPx()),
                                                size = Size(size.width, 1.dp.toPx()),
                                            )
                                        }
                                } else {
                                    Modifier.pixelFrame(
                                        shape = PixelCornerShape(steps = 2, step = 2.dp),
                                        backgroundColor = PixelColors.pxSurface,
                                        borderColor = borderColor,
                                        borderWidth = 2.dp,
                                    )
                                },
                            )
                            .padding(
                                start = if (ipod && dense) 8.dp else 12.dp,
                                end = if (trailing != null) {
                                    if (ipod && dense) 36.dp else 52.dp
                                } else {
                                    if (ipod && dense) 8.dp else 12.dp
                                },
                                top = if (ipod && dense) 4.dp else if (dense) 6.dp else 10.dp,
                                bottom = if (ipod && dense) 4.dp else if (dense) 6.dp else 10.dp,
                            ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty() && placeholder != null) {
                            PixelText(
                                text = placeholder,
                                style = if (ipod) IpodTypography.body else PixelTypography.body,
                                color = fieldDim,
                                maxLines = 1,
                                // v5 §0#11-A：focused 时让位 2dp——光标（2dp 宽）落在
                                // 12dp 内垫起点，不劈占位首字
                                modifier = Modifier.padding(
                                    start = if (focused) 2.dp else 0.dp,
                                ),
                            )
                        }
                        inner()
                    }
                },
            )
            if (trailing != null) {
                // 字段兄弟节点——不被字段 merge 域吞入；≥40dp 命中区，end=4dp
                val trailingSize = if (ipod && dense) 32.dp else 40.dp
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 4.dp)
                        .sizeIn(minWidth = trailingSize, minHeight = trailingSize),
                    contentAlignment = Alignment.Center,
                ) {
                    trailing()
                }
            }
        }
        supporting?.let {
            Spacer(Modifier.height(4.dp))
            PixelText(
                text = it,
                style = if (ipod) IpodTypography.caption else PixelTypography.caption,
                color = if (isError) {
                    if (ipod) lcd!!.error else PixelColors.pxError
                } else {
                    fieldDim
                },
            )
        }
    }
}

/** §5.6 勾选框：18dp 切角框 `2dp pxBorder`，勾选画 `check` 路径 `pxPrimary`。 */
@Composable
fun PixelCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Box(
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Checkbox,
                    onValueChange = onCheckedChange,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(18.dp)
                    .border(
                        width = 1.dp,
                        color = when {
                            !enabled -> lcd.textSecondary
                            checked -> lcd.selectedBottom
                            else -> lcd.divider
                        },
                    )
                    .then(
                        if (checked) Modifier.background(lcd.selectedBrush) else Modifier,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        imageVector = chromeIcon(PixelIcons.Check),
                        contentDescription = null,
                        tint = lcd.selectedForeground,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        return
    }
    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(18.dp)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 2, step = 1.dp),
                    backgroundColor = PixelColors.pxSurface,
                    borderColor = when {
                        !enabled -> PixelColors.pxTextDim
                        checked -> PixelColors.pxPrimary
                        else -> PixelColors.pxBorder
                    },
                    borderWidth = 2.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = PixelIcons.Check,
                    contentDescription = null,
                    tint = PixelColors.pxPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/**
 * §5.6 开关：36×20 轨道（`pxSurfaceHi`+`1dp pxBorder`），
 * thumb=12dp 方块（开=`pxPrimary`、关=`pxBorder`），80ms 线性步进位移。
 */
@Composable
fun PixelSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        val fraction by animateFloatAsState(
            targetValue = if (checked) 1f else 0f,
            animationSpec = tween(durationMillis = 80, easing = LinearEasing),
            label = "ipodSwitch",
        )
        val thumb = if (!enabled) lcd.textSecondary else if (checked) lcd.selectedBottom else lcd.divider
        val trackMaxOffset = with(LocalDensity.current) { (36 - 4 - 12).dp.toPx() }
        Box(
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(36.dp, 20.dp)
                    .background(lcd.surface)
                    .drawBehind {
                        drawRect(lcd.divider, size = Size(size.width, 1.dp.toPx()))
                        drawRect(
                            lcd.divider,
                            topLeft = Offset(0f, size.height - 1.dp.toPx()),
                            size = Size(size.width, 1.dp.toPx()),
                        )
                    },
            ) {
                Canvas(Modifier.fillMaxWidth().fillMaxHeight()) {
                    val t = 12.dp.toPx()
                    val x = 2.dp.toPx() + trackMaxOffset * fraction
                    val y = (size.height - t) / 2f
                    drawRect(thumb, topLeft = Offset(x, y), size = Size(t, t))
                }
            }
        }
        return
    }
    val fraction by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = tween(durationMillis = 80, easing = LinearEasing),
        label = "pixelSwitch",
    )
    // S4.5a：disabled 态 thumb+track 一并压暗（pxTextDim）。
    val thumbColor = when {
        !enabled -> PixelColors.pxTextDim
        checked -> PixelColors.pxPrimary
        else -> PixelColors.pxBorder
    }
    val trackBorderColor = if (enabled) PixelColors.pxBorder else PixelColors.pxTextDim
    val trackMaxOffset = with(LocalDensity.current) { (36 - 4 - 12).dp.toPx() }
    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(36.dp, 20.dp)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 2, step = 1.dp),
                    backgroundColor = if (enabled) {
                        PixelColors.pxSurfaceHi
                    } else {
                        PixelColors.pxSurface
                    },
                    borderColor = trackBorderColor,
                    borderWidth = 1.dp,
                ),
        ) {
            Canvas(Modifier.fillMaxWidth().fillMaxHeight()) {
                val thumb = 12.dp.toPx()
                val x = 2.dp.toPx() + trackMaxOffset * fraction
                val y = (size.height - thumb) / 2f
                drawRect(thumbColor, topLeft = Offset(x, y), size = Size(thumb, thumb))
            }
        }
    }
}

/** §5.6 单选：像素世界用方形——18dp 框 + 内部 8dp 实心方块。 */
@Composable
fun PixelRadio(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        val accent = if (enabled) LocalContentColor.current else lcd.textSecondary
        Box(
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(18.dp)
                    .border(2.dp, if (selected) accent else lcd.divider),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(8.dp).background(accent))
                }
            }
        }
        return
    }
    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(18.dp)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 2, step = 1.dp),
                    backgroundColor = PixelColors.pxSurface,
                    borderColor = if (selected) PixelColors.pxPrimary else PixelColors.pxBorder,
                    borderWidth = 2.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                val dot = PixelColors.pxPrimary
                Spacer(
                    Modifier
                        .size(8.dp)
                        .drawBehind { drawRect(dot, size = Size(size.width, size.height)) },
                )
            }
        }
    }
}

/**
 * §5.7 分段进度条：6dp 实 + 2dp 隙；`quantized` 按整段跳变；
 * `progress() < 0` = indeterminate（至多 [SCAN_WINDOW_SEGMENTS] 段亮窗在
 * 自适应段列上往返平移——窗口数学见 [scanLitRange]，窄条收敛为 n-1
 * 段保持位移可辨；一个完整往返周期 = 1200ms；reduced-motion 静态化）。
 */
@Composable
fun PixelProgressBar(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    segmentCount: Int = 0,
    height: Dp = 8.dp,
    quantized: Boolean = true,
    color: Color = PixelColors.pxPrimary,
    trackColor: Color = PixelColors.pxSurfaceHi,
) {
    val progressProvider by rememberUpdatedState(progress)
    // Only recompose when crossing the determinate/indeterminate boundary;
    // determinate progress updates are read inside Canvas DrawScope directly.
    val indeterminate by remember { derivedStateOf { progressProvider() < 0f } }
    val reduced = LocalPixelEffects.current.reducedMotion
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        val phaseState = if (!indeterminate || reduced) {
            null
        } else {
            val t = rememberInfiniteTransition(label = "ipodProgressIndeterminate")
            t.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(600, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "phase",
            )
        }
        Canvas(modifier.fillMaxWidth().height(height)) {
            drawRect(lcd.progressTrack)
            val p = progressProvider()
            if (p < 0f) {
                val w = size.width * 0.35f
                val x = (size.width - w) * (phaseState?.value ?: 0f)
                drawRect(lcd.progressBrush, topLeft = Offset(x, 0f), size = Size(w, size.height))
            } else {
                val w = size.width * p.coerceIn(0f, 1f)
                if (w > 0f) {
                    drawRect(lcd.progressBrush, size = Size(w, size.height))
                }
            }
        }
        return
    }
    if (indeterminate) {
        val phaseState = if (reduced) {
            null
        } else {
            val t = rememberInfiniteTransition(label = "pixelProgressIndeterminate")
            t.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    // 去程 600ms + 回程 600ms = 完整周期 1200ms（§5.7）。
                    animation = tween(600, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "phase",
            )
        }
        Canvas(modifier.fillMaxWidth().height(height)) {
            val pitch = 8.dp.toPx()
            val segW = 6.dp.toPx()
            val n = resolveSegments(size.width, pitch, segmentCount)
            val lit = scanLitRange(n, phaseState?.value ?: 0f)
            drawSegments(n, segW, pitch, size.height, trackColor) { i, w ->
                if (i in lit) drawRect(color, Offset(i * pitch, 0f), Size(w, size.height))
            }
        }
        return
    }
    Canvas(modifier.fillMaxWidth().height(height)) {
        val pitch = 8.dp.toPx()
        val segW = 6.dp.toPx()
        val n = resolveSegments(size.width, pitch, segmentCount)
        val filled = progressProvider().coerceIn(0f, 1f) * n
        drawSegments(n, segW, pitch, size.height, trackColor) { i, w ->
            val segFill = if (quantized) {
                if (i < filled.toInt()) 1f else 0f
            } else {
                (filled - i).coerceIn(0f, 1f)
            }
            if (segFill > 0f) {
                drawRect(
                    color,
                    Offset(i * pitch, 0f),
                    Size(w * segFill, size.height),
                )
            }
        }
    }
}

// v5 C-8：floor→ceil——余量不足一整段时补出窄末段（配 drawSegments 右缘
// clamp 不越界），轨道右端不再缺尾段（§0#6）
internal fun resolveSegments(widthPx: Float, pitchPx: Float, explicit: Int): Int {
    if (explicit > 0) return explicit
    if (!widthPx.isFinite() || !pitchPx.isFinite() || widthPx <= 0f || pitchPx <= 0f) return 1
    return ceil((widthPx + 2f) / pitchPx).toInt().coerceAtLeast(1)
}

/** §5.7 indeterminate 亮窗段数上限。 */
private const val SCAN_WINDOW_SEGMENTS = 4

/**
 * §5.7 indeterminate 扫描亮窗：`phase`∈[0,1] 映到整数起点
 * ∈[0, n-window]，返回本帧亮段区间 `[first, first+size)`。
 *
 * 映射取 `floor(phase * (travel + 1)).coerceAtMost(travel)`（travel =
 * n-window）：travel+1 个起点位置各占相位的 1/(travel+1)，两端驻留与
 * 中间等分，`RepeatMode.Reverse` 往返拼出对称弹跳。旧式
 * `floor(phase * travel)` 下最右端仅占相位=1 一帧、左端驻留 ~2×，
 * 扫到右端一触即回；`coerceAtMost` 把相位=1 的越界值收编进右端驻留份。
 *
 * `window` = min([SCAN_WINDOW_SEGMENTS], n-1)——n>1 时恒小于总段数：
 * 若取 min(4, n)，n≤4 会重现「亮窗=总段数」的静态退化；收敛为 n-1 段
 * 后窄条不越界且往返两端帧仍可辨（n=4：{0,1,2}↔{1,2,3}）。n=1 无位
 * 可移，退化为单段恒亮。`n - window` ≥ 0 由构造保证，无需 coerceAtLeast(1)。
 */
internal fun scanLitRange(n: Int, phase: Float): IntRange {
    val window = minOf(SCAN_WINDOW_SEGMENTS, (n - 1).coerceAtLeast(1))
    val travel = n - window
    val start = floor(phase.coerceIn(0f, 1f) * (travel + 1))
        .toInt()
        .coerceAtMost(travel)
    return start until start + window
}

private inline fun DrawScope.drawSegments(
    n: Int,
    segW: Float,
    pitch: Float,
    height: Float,
    trackColor: Color,
    /** (段序, 段实宽)：v5 C-8 右缘 clamp——`min(segW, width − i·pitch)`，≤0 跳过 */
    fillSegment: (Int, Float) -> Unit,
) {
    for (i in 0 until n) {
        val w = minOf(segW, size.width - i * pitch)
        if (w <= 0f) continue
        drawRect(trackColor, Offset(i * pitch, 0f), Size(w, height))
    }
    for (i in 0 until n) {
        val w = minOf(segW, size.width - i * pitch)
        if (w <= 0f) continue
        fillSegment(i, w)
    }
}

/**
 * §5.8 块状滑杆：保留 M3 `Slider` 本体的手势+无障碍语义，thumb/track 槽按
 * v5 C-7 重构——M3 thumb 槽把轨道两端各内缩 `thumbW/2` 是 §0#6「轨道比时间
 * 标签短 ~20dp」的根因：thumb 槽改发 1dp `Spacer` 占位 → 轨道通栏满宽、
 * 与标签行端点对齐；可视 thumb 移交 `matchParentSize` 覆盖层，按
 * `f·(w−thumbW)` 定位（与 M3 内部 `thumbCenter = f·(w−t)+t/2` 同公式）。
 * thumb=10×22 切角块（`pxPrimary` 底 `pxBorderHi` 2dp 描边——F-04 曾改
 * pxShadow 消亮板白框，v4 §0#10 再改 pxBorderHi：pxShadow 脏灰、拖动/非拖
 * 双态统一）；track=分段轨道 `pxPrimaryDim`（v4 §0#10：pxBorder 在亮板/
 * 壁纸下隐形，弱化主色半透明轨可辨）。
 * `LocalPixelDecor.seekThumbPath`（v4 §0#10）：coil `Success` →
 * `Image(22dp, Fit)` 替像素块；Loading/Error/无包回落现行 10×22 块
 *（§3 恒 Success 门控——路径存在≠激活，无半成品空帧）。覆盖层纯视觉
 *（`contentDescription=null`），外层 `heightIn(min = 48.dp)` 触控兜底
 *（M3 minInteractive 防御双保险）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PixelSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val ipod = isIpodChrome()
    val lcd = if (ipod) LocalIpodColors.current else null
    // v4 §0#10：非拖描边 pxShadow（脏灰）→ pxBorderHi，与拖动态并轨为常量
    val thumbBorder = PixelColors.pxBorderHi
    val thumbBg = if (enabled) PixelColors.pxPrimary else PixelColors.pxSurfaceHi
    // v4 §0#10：未播轨道 pxBorder（亮板/壁纸下隐形）→ pxPrimaryDim 弱化主色轨
    val trackColor = PixelColors.pxPrimaryDim
    val fillColor = if (enabled) PixelColors.pxPrimary else PixelColors.pxTextDim
    // v5 C-7：`seek_thumb` 预筛自原 thumb 槽上提（门控判定原样搬入）——
    // Success → 22dp 装饰图 thumb；Loading/Error/无包 → 10×22 像素回落块
    // iPod 不用包装饰：LCD 细轨 + 实心指示条，Slider 手势/语义不变
    val thumbPainter = if (lcd == null) {
        LocalPixelDecor.current.seekThumbPath?.let { rememberDecorPainter(it) }
    } else {
        null
    }
    val thumbActive = thumbPainter != null &&
        thumbPainter.state.collectAsState().value is AsyncImagePainter.State.Success
    val thumbW = when {
        lcd != null -> 4.dp
        thumbActive -> 22.dp
        else -> 10.dp
    }
    val thumbH = if (lcd != null) 12.dp else 22.dp
    // 与 track lambda 内同口径的填充分数——覆盖层 thumb 定位用
    val span = valueRange.endInclusive - valueRange.start
    val fraction = if (span > 0f) {
        ((value - valueRange.start) / span).coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            onValueChangeFinished = onValueChangeFinished,
            interactionSource = interactionSource,
            thumb = {
                // v5 C-7：1dp 零宽占位——thumb 槽不再内缩轨道；可视 thumb 在覆盖层
                Spacer(Modifier.size(1.dp))
            },
            track = { state: SliderState ->
                if (lcd != null) {
                    Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                        val range = state.valueRange.endInclusive - state.valueRange.start
                        val f = if (range > 0f) {
                            ((state.value - state.valueRange.start) / range).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        drawRect(lcd.progressTrack)
                        if (f > 0f) {
                            drawRect(
                                lcd.progressBrush,
                                size = Size(size.width * f, size.height),
                            )
                        }
                    }
                } else {
                    Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                        val pitch = 8.dp.toPx()
                        val segW = 6.dp.toPx()
                        val n = resolveSegments(size.width, pitch, 0)
                        val range = state.valueRange.endInclusive - state.valueRange.start
                        val f = if (range > 0f) {
                            ((state.value - state.valueRange.start) / range).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val filled = f * n
                        drawSegments(n, segW, pitch, size.height, trackColor) { i, w ->
                            val segFill = (filled - i).coerceIn(0f, 1f)
                            if (segFill > 0f) {
                                drawRect(
                                    fillColor,
                                    Offset(i * pitch, 0f),
                                    Size(w * segFill, size.height),
                                )
                            }
                        }
                    }
                }
            },
            valueRange = valueRange,
        )
        // v5 C-7 覆盖层可视 thumb：左缘 x = f·(w−thumbW)；CenterStart 与
        // Slider 轨道同中线。纯视觉叠加——无障碍语义由 Slider 本体承载
        BoxWithConstraints(
            Modifier.matchParentSize(),
            contentAlignment = Alignment.CenterStart,
        ) {
            val x = with(LocalDensity.current) {
                ((maxWidth - thumbW).coerceAtLeast(0.dp).toPx() * fraction).roundToInt()
            }
            Box(
                Modifier
                    .offset { IntOffset(x, 0) }
                    .size(thumbW, thumbH),
            ) {
                if (lcd != null) {
                    Box(
                        Modifier
                            .size(thumbW, thumbH)
                            .background(if (enabled) lcd.text else lcd.textSecondary),
                    )
                } else {
                    val activePainter = if (thumbActive) thumbPainter else null
                    if (activePainter != null) {
                        Image(
                            painter = activePainter,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        Box(
                            Modifier
                                .size(10.dp, 22.dp)
                                .pixelFrame(
                                    shape = PixelCornerShape(steps = 2, step = 1.dp),
                                    backgroundColor = thumbBg,
                                    borderColor = thumbBorder,
                                    borderWidth = 2.dp,
                                ),
                        )
                    }
                }
            }
        }
    }
}

/** §6.16 设置行：headline + supporting + 值文本/trailing 槽/chevron。 */
@Composable
fun PixelSettingTile(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    /** 透传 `PixelListItem.supportingMaxLines`（默认 1；长错误文案传 3） */
    supportingMaxLines: Int = 1,
    value: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val dim = if (isIpodChrome()) LocalIpodColors.current.textSecondary else PixelColors.pxTextDim
    PixelListItem(
        headline = headline,
        modifier = modifier,
        supporting = supporting,
        supportingMaxLines = supportingMaxLines,
        leading = leading,
        marqueeHeadline = false,
        onClick = onClick,
        trailing = {
            if (value != null) {
                if (isIpodChrome()) {
                    Text(
                        text = value,
                        style = IpodTypography.bodySm,
                        color = dim,
                        fontFamily = IpodLcdFontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 160.dp),
                    )
                } else {
                    PixelText(
                        text = value,
                        style = PixelTypography.bodySm,
                        color = dim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 160.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
            }
            when {
                trailing != null -> trailing()
                onClick != null -> Icon(
                    imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(PixelIcons.ChevronRight),
                    contentDescription = null,
                    tint = dim,
                    modifier = Modifier.size(16.dp),
                )
            }
        },
    )
}
