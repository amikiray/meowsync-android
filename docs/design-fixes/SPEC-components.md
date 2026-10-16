# SPEC-components — 组件契约 + iOS 壳层规格（冻结稿，锚点 `b47a1fc`）

配套：`SPEC-screens.md`（屏级行为/文案不变量）。本文档是组件库与 iOS 壳层的**唯一权威
API 契约**——实施者按签名原样消费，不得擅自改签名；行号锚点以 commit `b47a1fc` 为准，
实施时若行号漂移以函数名为准。

每节固定小节：**现状（file:line）/ 契约或机制 / 调用方改动清单 / 验收 / 风险**。

## F-01 PixelPanel 切角几何修复（P1）

**现状（file:line）**：

- `PixelSurface.kt:42-63` `PixelPanel`：`Box(modifier.pixelFrame(shape, bg, border, bw, shadow)) { content }`——`pixelFrame` 是 `drawBehind`（`PixelShapes.kt:178-204`，投影→填充→内缩半幅描边），全部画在内容下层。
- `PixelOverlays.kt:157-205` `PixelDialogPanel`：`PixelPanel(steps=2, step=2.dp, borderWidth=2.dp)` 内首个子项是 `Row.background(pxPrimary)`（168-171）的直角 DOS 标题栏——直角矩形盖住顶部两阶切角，并吞掉顶部约 2dp 描边（描边在 drawBehind 下层，被贴边填充覆盖）。
- 同款正向参考：`CoverImage.kt:104-125`、`PlayerScreen.kt:1069-1124` 的「clip 内容 + 末位 Spacer `pixelBorder` 置顶」层序。

**契约或机制**：`PixelPanel` 签名逐字不变；内部重构为三层兄弟结构（外层 `Box(modifier)`）：

```kotlin
val shape = PixelCornerShape(steps = steps, step = step)
Box(modifier) {
    // ① 底层：投影 + 主体填充（描边移交顶层——防贴边内容吞线）
    Spacer(
        Modifier.matchParentSize().pixelFrame(
            shape = shape,
            backgroundColor = backgroundColor,
            borderColor = borderColor,
            borderWidth = 0.dp,            // pixelFrame 内 `borderWidth.toPx()>0f` 判定（PixelShapes.kt:192）会跳过描边
            shadowColor = if (elevated) shadowColor else null,
        ),
    )
    // ② 内容：裁进阶梯轮廓（标题栏等贴边矩形自动收角）
    Box(Modifier.clip(shape), content = content)
    // ③ 顶层：描边重描（与 pixelFrame 同一条内缩半幅路径——压过贴边填充，闭合边框）
    if (borderWidth > 0.dp) {
        Spacer(Modifier.matchParentSize().pixelBorder(borderWidth, borderColor, shape))
    }
}
```

- 尺寸不变量：`matchParentSize` 子节点不参与测量——外层 Box 尺寸仍由 ② 内容决定，与现状等价。
- 阴影不被裁：投影画在 ① 的 `drawBehind`（兄弟节点），`clip` 只作用于 ②——硬投影右下偏移完整保留。**禁止**把 `clip` 加在外层 Box 的 modifier 上（会连投影一起裁）。
- `PixelDialogPanel`（`PixelOverlays.kt:150-205`）**零改动**：标题栏矩形随 ② 的 `clip(shape)` 收进切角，③ 的描边置顶重描保证上描边不被标题栏覆盖。
- 新增 import：`PixelSurface.kt` 加 `androidx.compose.ui.draw.clip`；`matchParentSize`/`pixelFrame`/`pixelBorder` 均为 BoxScope 成员或同包，无需新 import。

**调用方改动清单**：无——`PixelPanel` 全部现有调用点（`PixelCard` `PixelSurface.kt:85`、`PixelDialogPanel` `PixelOverlays.kt:157`、`IosBootErrorScreen` `MainViewController.kt:248`、`PixelGallery` debug 页）零修改自动获益。

**验收**：

- 截图断言：`PixelDialog`（任一确认框，如设置「清除缓存」）四角阶梯切角可见、`2dp pxBorder` 描边整圈闭合无缺口、标题栏贴合切角且不再覆盖描边、4dp 硬投影完整不被裁。
- 回归截图：`PixelCard`/`PixelSnackbar` 宿主区域与现状像素级一致（它们内容本不贴边，视觉应零变化）。
- 源码检查：`PixelPanel` 公共签名逐字不变；`PixelDialogPanel` 未改动。

**风险**：内容裁剪为有意的行为变更——若有未发现的调用方依赖「内容溢出面板界外绘制」，会被裁；已核查全部 4 处调用点均不依赖溢出。双层描边路径同源（`toInsetPixelPath` 半幅内缩），无重影。

## F-02 destructive 语义面（P1）

**现状（file:line）**：`PixelButtonVariant { Filled, Outline, Ghost }`（`PixelButton.kt:43`）；`PixelDialog` 确认钮恒 `PixelButtonVariant.Filled`（`PixelOverlays.kt:124-132`）——删除/清空/登出确认与「确定」同色，破坏性与普通操作零区分（屏侧缺陷清单见 SPEC-screens S-03/S-09）。

**契约或机制**（签名写死）：

```kotlin
enum class PixelButtonVariant { Filled, Outline, Ghost, Danger }
```

`Danger` 配色（`PixelButton.kt:95-124` 状态表新增分支，位置在 `Filled` 分支之后）：

- `bg = PixelColors.pxError`；`fg = PixelColors.pxOnPrimary`（「on accent」语义：亮板 `#F4FCEB` 浅字压深红 `#B3261E`、暗板 `#06240A` 深墨压亮红 `#FF5D5D`，双板对比均成立）；`borderColor = PixelColors.pxOnPrimary`、`borderWidth = 0.dp`（与 Filled 同不占位绘制）；`shadow = !pressed && !flat`（同 Filled 落影语义）。
- `translate` 判定（`PixelButton.kt:126`）改为 `pressed && (variant == PixelButtonVariant.Filled || variant == PixelButtonVariant.Danger) && enabled && !flat`——按压平移同 Filled。
- disabled 分支（`!enabled`）优先级不变、位于最前——`Danger + !enabled` 落 disabled 配色。

`PixelDialog` 签名（`PixelOverlays.kt:97-146`，参数按现有序、新增参数插在 `properties` 之前）：

```kotlin
fun PixelDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    icon: ImageVector? = null,
    confirmLabel: String = "确定",
    onConfirm: (() -> Unit)? = null,
    dismissLabel: String? = null,
    onDismissClick: (() -> Unit)? = null,
    /** 破坏性确认：确认钮转 Danger（pxError），标题条同步 pxError 红底。 */
    confirmDestructive: Boolean = false,
    properties: DialogProperties = DialogProperties(),
    content: (@Composable ColumnScope.() -> Unit)? = null,
)
```

`PixelDialogPanel` 签名（`PixelOverlays.kt:150`，`internal` 不变——`SettingsScreen.kt:564` TokenDialog 同模块跨包直连，internal 兼容）：

```kotlin
internal fun PixelDialogPanel(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
)
```

- `destructive = true` 时标题条底色 `background(PixelColors.pxError)`（原 `pxPrimary`，`PixelOverlays.kt:171`）；标题字与图标 tint 保持 `pxOnPrimary` 不变（双板均为 accent-on 适配色）。
- `PixelDialog` 内部接线：`PixelDialogPanel(destructive = confirmDestructive, …)`；确认钮 `variant = if (confirmDestructive) PixelButtonVariant.Danger else PixelButtonVariant.Filled`；`dismissLabel` Ghost 钮不变。
- `pxError` 落点定案：标题条底（仅 destructive 框）、确认钮填充（Danger）；图标 tint 恒 `pxOnPrimary` 不随 destructive 变。

`PixelButton` 追加 `active` 参数（S-06 歌词绑定态必需；参数表末尾追加）：

```kotlin
fun PixelButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: PixelButtonSize = PixelButtonSize.Medium,
    variant: PixelButtonVariant = PixelButtonVariant.Filled,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
    flat: Boolean = false,
    fillWidth: Boolean = false,
    /** 绑定/选中态：Ghost→fg=pxPrimary；Outline→idle 时 fg+borderColor=pxPrimary；Filled/Danger 忽略。 */
    active: Boolean = false,
)
```

- `active` 生效细则：Ghost 分支 `fg = if (active || pressed) PixelColors.pxPrimary else PixelColors.pxText`；Outline idle 分支 `fg = if (active) pxPrimary else pxText`、`borderColor = if (active) pxPrimary else pxBorder`（pressed 反色路径不变）；Filled/Danger 下 `active` 无语义；`!enabled` 分支优先级最高，`active` 不救 disabled。
- **否决项（写死）**：不新增 `loading` 参数——SPEC-screens S-01 明示「本规格不强依赖该 API」，屏侧 loading 语义由按钮 `enabled=false`+文案承担；本项记录为已否决，防止实施者顺手加槽。

**调用方改动清单**（屏侧落 `confirmDestructive = true`，组件单元只交付 API）：

- `PlaylistScreen.kt:375-389`「删除歌单」、`:390-404`「从曲库移除」。
- `ArchivesTab.kt:195-204`「删除歌单」。
- `DownloadsScreen.kt:174-184`「全部取消」、`:203-214`「删除下载任务」；`:186-200`「播放已下载曲目」**不加**（非破坏性）。
- `SettingsScreen.kt:298-308`「退出登录」、`:309-320`「清除缓存」；`TokenDialog`（`564-614`）的「清除」Ghost 钮不改变体（其 destructive 语义由 S-09 屏侧规格另行裁决）。
- 非破坏性框——`HomeScreen.kt:343` 导入、`SettingsScreen.kt:525` OptionDialog、`PixelGallery.kt:212`——零改动。
- `PixelButton.active` 屏侧消费点：LyricsScreen「换词」钮（SPEC-screens S-06）。

**验收**：

- 编译检查：枚举含 `Danger`；上述 7 处调用点编译通过且 `confirmDestructive = true` 落位。
- 截图断言：破坏性确认框标题条红底 + 确认钮红底深字；非破坏性框（导入歌单/播放已下载）与现状像素级一致。
- `PixelButton(active=true, variant=Ghost)` 截图：文字 `pxPrimary`；`enabled=false` 仍 disabled 色。

**风险**：`PixelDialogPanel` 增参影响 `SettingsScreen.kt:564` TokenDialog 直连（同模块 internal 可达，默认值兼容，零改动）；`Danger` 不加描边——若评审要求红色描边，属新增变更非本项。

## F-03 PixelTextField trailing 槽 + contentType 透传（P1）

**现状（file:line）**：`PixelControls.kt:62-146`——无 trailing 槽；外层 `Column(modifier.semantics(mergeDescendants=true){})`（88）整列合并；`decorationBox` 为单 `Box`（108-135）。密码显隐钮在 `LoginScreen.kt:185-228`/`232-267` 以外层 `Box`+`align(BottomEnd)` sibling 叠放；autofill `contentType` 由调用方外层 `semantics(mergeDescendants)` 承载（`LoginScreen.kt:171-172`/`191-192`/`238-239`）。

**契约或机制**（签名写死）：

```kotlin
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
    dense: Boolean = false,
    /** 帧内右端附件槽（eye 显隐等）：渲染在像素框内右端、字段合并语义域之外——独立可聚焦。 */
    trailing: (@Composable BoxScope.() -> Unit)? = null,
    /** autofill 类型（ContentType.Username/Password/NewPassword）——落 BasicTextField 自身语义节点。 */
    contentType: ContentType? = null,
)
```

结构定案（「视觉在框内、结构在 merge 域外」）：

```kotlin
Column(modifier) {                                   // ① 外层 merge 撤除——trailing 须出合并域
    label?.let { PixelText(caption, pxTextDim); Spacer(Modifier.height(4.dp)) }
    Box {                                            // ② 字段+trailing 锚定层（仅包 BasicTextField）
        BasicTextField(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {  // ③ 合并域收窄到字段节点：placeholder+inner 并入
                    if (isError) error("输入有误")
                    if (contentType != null) this.contentType = contentType
                },
            /* 其余参数原样 */,
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (dense) 40.dp else 48.dp)
                        .pixelFrame(
                            shape = PixelCornerShape(steps = 2, step = 2.dp),
                            backgroundColor = PixelColors.pxSurface,
                            borderColor = borderColor,
                            borderWidth = 2.dp,
                        )
                        .padding(
                            start = 12.dp,
                            end = if (trailing != null) 52.dp else 12.dp,  // 4+48 槽位让位——文本不拖到图标下
                            top = if (dense) 6.dp else 10.dp,
                            bottom = if (dense) 6.dp else 10.dp,
                        ),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && placeholder != null) {
                        PixelText(placeholder, PixelTypography.body, PixelColors.pxTextDim, maxLines = 1)
                    }
                    inner()
                }
            },
        )
        if (trailing != null) {
            Box(                                     // ④ trailing：字段兄弟节点——不被 ③ 的 merge 吞入
                Modifier
                    .align(Alignment.CenterEnd)      // 锚定层=字段行高（label/supporting 不计入）
                    .padding(end = 4.dp)
                    .sizeIn(minWidth = 40.dp, minHeight = 40.dp),
                contentAlignment = Alignment.Center,
            ) { trailing() }
        }
    }
    supporting?.let {
        Spacer(Modifier.height(4.dp))
        PixelText(it, style = PixelTypography.caption, color = if (isError) PixelColors.pxError else PixelColors.pxTextDim)
    }
}
```

- 合并域归属（不变量）：字段节点 = 输入框 + placeholder + `error` + `contentType`（③）；`trailing` 是锚定 Box 内字段的**兄弟**，在合并域外——独立 TalkBack 节点。label/supporting 拆出为独立节点（原并入合并节点的粒度变化，属预期：label 先于字段朗读、supporting 殿后）。
- `dense` 共存：槽容器下限 `40dp`；非 dense 字段塞 `PixelIconButton`（48 触控地板）时槽容器随内容 48dp、字段行高仍为 `max(48, 48)=48dp` 不撑高；**dense 字段禁止塞 ≥48dp 触控件**（会撑破 40 视觉高）——dense+trailing 场景须用 ≤40 触控垫的自绘 `Icon`+`clickable`。
- 触控目标：槽容器 ≥40×40dp（`sizeIn`），承载 `PixelIconButton` 时按其 48dp。
- autofill：`contentType` 落 BasicTextField 节点本体（比原「外层 merge 节点」更精确——autofill 锚定可编辑节点）；调用方外层 `mergeDescendants` 必须撤除，否则外层 merge 会把 trailing 重新并入字段节点。
- 新增 import：`PixelControls.kt` 加 `androidx.compose.ui.autofill.ContentType`、`androidx.compose.ui.semantics.contentType`（`semantics`/`error`/`mergeDescendants` 既有 import 复用；`sizeIn`/`padding`/`Alignment` 已在）。列尾 `padding` 参数写法：用 `PaddingValues` 具名四参（`start/end/top/bottom`）——当前文件用的是 `horizontal/vertical` 两参版，trailing 使左右不等，改四参。

**调用方改动清单**：

- `LoginScreen.kt:163-182` 用户名框：`modifier` 的 `.semantics(mergeDescendants){contentType=Username}` 撤除，改传 `contentType = ContentType.Username`；`modifier = Modifier.fillMaxWidth()` 保留。
- `LoginScreen.kt:185-228` 密码框：外层 `Box` 与 eye sibling 删除；改 `contentType = if (isSetup) ContentType.NewPassword else ContentType.Password` + `trailing = { PixelIconButton(icon = if (passwordVisible) PixelIcons.EyeOff else PixelIcons.Eye, onClick = { passwordVisible = !passwordVisible }, contentDescription = if (passwordVisible) "隐藏密码" else "显示密码", boxed = false) }`；外层 merge 撤除。
- `LoginScreen.kt:232-267` 确认框：同构迁入，`contentType = ContentType.NewPassword`，eye cd 同文。
- `SettingsScreen.kt:598-610` TokenDialog 令牌框：新增 `var tokenVisible by rememberSaveable { mutableStateOf(false) }`（与 `value` 状态同列），`visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation()`，`trailing = { PixelIconButton(Eye/EyeOff, contentDescription = "显示令牌"/"隐藏令牌", boxed = false, onClick = 切换) }`。
- `SearchScreen.kt:203-228`：**不迁移**——清空钮是搜索行级成员（`dense` 字段 + 48 触控件会撑破 40 视觉高），保持外置不动。
- `OnboardingScreen.kt:165`、`HomeScreen.kt:352`、`PixelGallery.kt:136/143`：无 trailing/merge 需求，零改动（签名默认值源码兼容）。

**验收**：

- 编译检查：`PixelTextField` 全部调用点编译通过；`LoginScreen` 三处 `mergeDescendants` 撤净。
- 截图断言：长密码输入不遮挡 eye 图标（文本区 end 52dp）；eye 垂直居中于输入框（label 行高不入算）；dense 搜索框视觉不变。
- 语义断言（`composeTestRule`/`UIKit` a11y）：eye 钮为独立节点（cd=「显示密码」）、字段节点含 `contentType`；TalkBack 遍历顺序 label → 字段 → eye → supporting。
- autofill 回归：登录页密码管理器弹窗仍触发（ContentType 关联不丢）。

**风险**：合并域粒度变更影响所有 PixelTextField 屏的 TalkBack 遍历顺序（预期变化，逐屏过一遍）；调用方漏撤外层 merge 会回退成 trailing 被吞——PR 必须 grep 验证；`end=52.dp` 在 trailing 为窄件（<48 触控）时留白略大，为常量简化接受的取舍。

## F-04 PixelSlider 亮色对比度 + thumb 描边语义（P1）

**现状（file:line）**：`PixelControls.kt:424-427`——`thumbBorder = if (dragging) pxBorderHi else pxOnPrimary`（亮板 `pxOnPrimary`=#F4FCEB 近白 → 拇指块白边、在主色底上发灰）；`trackColor = pxSurfaceHi`（亮板 #E1E9D3 贴近 pxBg #EDF2E4 → 未播段几乎隐形）。同族缺陷：`PlayerScreen.kt:1259` `PlayTransportButton` 静止描边也是 `pxOnPrimary`。

**契约或机制**：签名不变（`PixelControls.kt:414-421`），仅内部色值改两行：

```kotlin
val thumbBorder = if (dragging) PixelColors.pxBorderHi else PixelColors.pxShadow
val thumbBg = if (enabled) PixelColors.pxPrimary else PixelColors.pxSurfaceHi
val trackColor = PixelColors.pxBorder                       // 原 pxSurfaceHi
val fillColor = if (enabled) PixelColors.pxPrimary else PixelColors.pxTextDim
```

- `trackColor = pxBorder`（不掺 alpha、不新增 token）：亮板 `#8FA184` 对 `pxBg`/`pxSurface` 有明确区分、暗板 `#4C5A48` 同步可读；双色板均经人工调校，首选写死（评审嫌亮板过重时的唯一备选 `pxTextDim.copy(alpha=0.45f)`——非首选不得先行替换）。
- `thumbBorder` 静止态 `pxOnPrimary → pxShadow`：双色板均为深缘（亮板 `#4D1A2415` 半透明深墨、暗板纯黑），消白框且与落影同族；拖动态 `pxBorderHi` 亮框不变。
- M3 `Slider` 手势/`SliderState`/`progressBarRangeInfo` 语义全继承，不动 `track`/`thumb` 槽结构。

**调用方改动清单**：

- `PlayerScreen.kt:1410-1453` `PixelSlider` 调用：零改动（`progressFraction`/seek/`pointerInput` Initial-pass 点按 seek 逻辑原样）。
- `PlayerScreen.kt:1259` `PlayTransportButton` `borderColor = pxOnPrimary → pxShadow`（屏单元落，同口径消白边；1271/1280 的 `tint = pxOnPrimary` 不动——前景文字正确语义）。

**验收**：亮/暗主题截图各一——未播轨道段与底色清晰可辨、thumb 无白边；拖动中 thumb 亮框照旧；`PlayerScreen` 拖动/点按 seek 行为回归（位置、pendingSeek 语义）不变。

**风险**：亮板下 `pxBorder` 轨道与 `pxBorderHi` 选中态 thumb 同框时层级接近——接受（thumb 描边语义本就是层级提示）；`PixelProgressBar.trackColor` 默认参同为 `pxSurfaceHi`（`PixelControls.kt:309`）**不在本项**（进度条是装饰轨、滑杆是交互轨，分开定案；若评审要求统一再议）。

## F-05 PixelSegmented 比例（P1）

**现状（file:line）**：`PixelButton.kt:379-434`——外 Row `height(IntrinsicSize.Min).heightIn(min = 48.dp)`，文字 `PixelTypography.caption`（10sp）：色块巨型、字过小、与 `PixelTabRow`（body）并列时比例失衡。

**契约或机制**：签名不变（`(options, selected, onSelect, modifier)`）；几何重写为「触控壳 ≥48dp + 视觉带 36dp」三层结构：

```kotlin
val borderColor = PixelColors.pxBorder
val selColor = PixelColors.pxPrimary
val shape = PixelCornerShape(steps = 2, step = 2.dp)
Box(
    modifier.fillMaxWidth().heightIn(min = 48.dp),   // 触控壳（48 下限 = PixelButton 同口径，含 ≥40 要求）
    contentAlignment = Alignment.Center,
) {
    // ① 视觉带 36dp：帧底 + 段间分隔 + 选中色块（clip 收切角）
    Row(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .pixelFrame(shape, PixelColors.pxSurface, borderColor, 2.dp)
            .clip(shape),
    ) {
        options.forEachIndexed { index, option ->
            if (index > 0) {
                Spacer(Modifier.width(2.dp).fillMaxHeight().drawBehind { drawRect(borderColor, size = size) })
            }
            val isSel = index == selected
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .drawBehind { if (isSel) drawRect(selColor, size = size) },
                contentAlignment = Alignment.Center,
            ) {
                PixelText(
                    text = option,
                    style = PixelTypography.body,        // caption 10sp → body 12sp
                    color = if (isSel) PixelColors.pxOnPrimary else PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
        }
    }
    // ② 描边置顶：同 inset 半幅路径重描（贴边色块不吞线，与 F-01 同手法）
    Spacer(Modifier.fillMaxWidth().height(36.dp).pixelBorder(2.dp, borderColor, shape))
    // ③ 触控层：满 48dp 透明命中区；weight(1f) 与视觉段对齐
    Row(Modifier.matchParentSize()) {
        options.forEachIndexed { index, option ->
            val isSel = index == selected
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    )
                    .semantics {
                        contentDescription = option
                        this.selected = isSel
                    },
            )
        }
    }
}
```

- 边界对齐误差：触控层等分 `w/n`，视觉段 = `(w − 2·(n−1))/n` + 2dp 分隔——段界偏差 ≤2dp，命中落在相邻段边沿的概率可视忽略（写死为接受项）。
- `selected`/`contentDescription` 语义为顺带补齐（原实现无）——仍归本项范围（重写段节点的正当成本）。
- import 变更：`PixelButton.kt` 增 `androidx.compose.ui.draw.clip`、`androidx.compose.ui.semantics.selected`；删 `androidx.compose.foundation.layout.IntrinsicSize`（本文件唯一用点 397 行移除后成无用 import）。

**调用方改动清单**：`SearchScreen.kt:349-356`、`PixelGallery.kt:108` 零改动（签名不变）。

**验收**：截图断言——视觉带高 36dp、文字 12sp（body）、选中段 `pxPrimary` 底 `pxOnPrimary` 字、2dp 框+段间线闭合无毛边；命中测试：点击视觉带上下 ±6dp 区域仍切段（触控壳 48）。

**风险**：触控层与视觉带分离——后续维护者若在视觉段加 hover/press 态须记「③层先拿事件」；`remember` 在 `forEachIndexed` 内的 interactionSource 实例与原实现同构（per-segment remember，重组安全）。

实现注记：触控层含 2dp 分隔占位，达成逐段零偏差对齐。

## F-06 TrackRow 菜单升级——迁入 TrackMenuSheet（P1）

**现状（file:line）**：`TrackRow.kt:172-208` `TrackMenuButton` = M3 `DropdownMenu` + `BorderStroke(1.dp)` + `shadowElevation=0` + 无图标——三死项（转角毛刺、无投影语言、无图标）。`TrackMenuSheet`（`feature/player/TrackMenuSheet.kt:52-123`）已具备曲目头+图标动作行+`PixelBottomSheet` 全套，且 `DESIGN.md:545` 明文「行内 ⋮ → `TrackMenuSheet`」。

**取舍定案——选 (b)，弃 (a)（行内 DropdownMenu 原地升级）**：

- `DESIGN.md:545` 既定方向即 sheet；行内 dropdown 与其冲突，原地升级反而固化与设计不符的双菜单形态。
- 「`ui/components → feature/player` 反向依赖」顾虑由**文件平移**消解：`TrackMenuSheet` 的 import 只有 `core.model.Track` + `ui.components.TrackCover` + `ui.pixel.*`（`TrackMenuSheet.kt:27-35`）——本就不依赖 `feature.player` 任何成员，迁入 `ui/components` 反而消除一处跨层 import。
- 统一实现单源：Player/MiniPlayer/Queue 三屏已用 `TrackMenuSheet`（`PlayerScreen.kt:363`、`MiniPlayer.kt:341`、`QueueScreen.kt:220`），行内 ⋮ 与其行为一致是「同操作不同入口」的预期对齐。

**契约或机制**：

1. 文件平移：`feature/player/TrackMenuSheet.kt` → `ui/components/TrackMenuSheet.kt`；`package` 改 `io.github.aimkiray.meowsync.ui.components`；删 `import io.github.aimkiray.meowsync.ui.components.TrackCover`（同包）；`@OptIn(ExperimentalMaterial3Api::class)` 与全部实现逐字保留；KDoc 出处行补「行内 ⋮（TrackMenuButton）共用」。
2. `TrackMenuButton` 重写（`TrackRow.kt:171-208`）：

```kotlin
/**
 * 曲目行尾三点菜单——锚点 ghost ⋮ + `TrackMenuSheet`（下一首播放/加入队列/
 * 下载到本机）。行内上下文无队列语义：`isCurrent=false`、`onRemove=null`。
 */
@Composable
fun TrackMenuButton(
    track: Track,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        PixelIconButton(
            icon = PixelIcons.MoreVertical,
            onClick = { expanded = true },
            contentDescription = "更多",
            boxed = false,
        )
    }
    if (expanded) {
        TrackMenuSheet(
            track = track,
            isCurrent = false,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onDownload = onDownload,
            onRemove = null,
            onDismiss = { expanded = false },
        )
    }
}
```

3. `TrackRow.kt` 移除 import：`BorderStroke`（3）、`DropdownMenu`（11）、`DropdownMenuItem`（12）；`Track`（23）/`mutableStateOf` 等既有 import 复用。`expanded` 状态与 dismiss 后回调语义不变（sheet 内部 `onClick = { action(); onDismiss() }` 已含同序）。

**调用方改动清单**：

- `SearchScreen.kt:371-375`、`HistoryScreen.kt:120-124`、`PlaylistScreen.kt:634-638`：补首参 `track = track`，三回调原样。
- `PlayerScreen.kt:363`、`MiniPlayer.kt:341`、`QueueScreen.kt:220`：同包调用→新增 `import io.github.aimkiray.meowsync.ui.components.TrackMenuSheet`（三文件均属 `io.github.aimkiray.meowsync.feature.player` 包，原同包免 import，迁移后须显式导入）。
- 文档同步：`DESIGN.md:620`（`§6.13` 文件路径）、`docs/SPEC.md:1843`（feature/player 文件清单）改为 `ui/components/TrackMenuSheet.kt`。

**验收**：

- 编译检查：三处 `TrackMenuButton` 调用点 `track=` 落位；`TrackMenuSheet` 三处调用点 import 修正；`TrackRow.kt` 不再含 `androidx.compose.material3.DropdownMenu`。
- 截图断言：点行内 ⋮ 弹 `PixelBottomSheet`——曲目头（封面+曲名+艺人）+「下一首播放 ▶ / 加入队列 ☰ / 下载到本机 ⬇」三条图标行 + `navigationBarsPadding`（组件统一处理）。
- 行为回归：三动作回调与 dismiss 顺序与现状一致（回调在 sheet 内部先于 dismiss 触发）。

**风险**：交互形态从锚点 dropdown 变底部 sheet——动作路程变长（预期内，与 Player/Queue 一致）；sheet 出现/退场动画首接 ~180ms；行内 `onRemove`/`onMoveUp`/`onMoveDown` 不暴露（行菜单上下文无队列语义——若未来需要，按当时屏规格另议，**本项不加参**）。

## F-07 EmptyState action 槽（P2）

**现状（file:line）**：`PixelEmptyState`（`ui/pixel/PixelText.kt:183-237`）已具备 `actionLabel`/`onAction` 并在双非空时渲染 `PixelButton(Medium, Outline)`（228-236）；包装器 `ui/components/EmptyState.kt:15-26` 未透传——`ArchivesTab.kt:151-160` 被迫直调 `PixelEmptyState`。

**契约或机制**（签名写死）：

```kotlin
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    PixelEmptyState(
        icon = icon,
        title = title,
        supporting = subtitle,
        actionLabel = actionLabel,
        onAction = onAction,
        modifier = modifier.fillMaxSize(),
    )
}
```

- 显示规则：仅当 `actionLabel != null && onAction != null` 双非空渲染按钮（`PixelEmptyState` 既有 `&&` 判定承担）；单传一侧静默不渲染、不崩。
- 按钮形态恒 `PixelButtonSize.Medium` + `PixelButtonVariant.Outline`（底层既有实现，不在包装层开放变体）。
- `modifier.fillMaxSize()` 现有行为保留（包装层既有语义）。

**调用方改动清单**：`ArchivesTab.kt:151-160` 保持直调 `PixelEmptyState`（不改）；SPEC-screens S-02 决定 `LibraryTab.kt:196/275` 空态走直调或包装层皆可——本项只交付参数；其余 `EmptyState` 调用点（`SearchScreen.kt:310/363/385`、`HistoryScreen.kt:82`、`PlaylistScreen.kt:617`）零改动兼容。

**验收**：`EmptyState(icon, title, actionLabel="导入", onAction=…)` 截图出现 Outline 按钮且点击触发回调；只传 `actionLabel` 不传 `onAction` 时不渲染按钮（编译运行均不崩）。

**风险**：无——纯增参透传；按钮语义合并进空态节点（`PixelEmptyState` 内 PixelButton 自带 `contentDescription=label`）朗读顺序与既有实现一致。

## F-08 iOS 壳层：edge-to-edge + 状态栏主题同步（P1）

**现状（file:line）**：

- `iosApp/iosApp/iOSApp.swift:43-47` `WindowGroup { ContentView() }`——SwiftUI 默认把 `UIViewControllerRepresentable` 约束进 safeArea → Compose 视窗顶底白条（iOS 独有；Android `enableEdgeToEdge` 已全出血）。
- `iosApp/iosApp/Theme.ios.kt` 等价物：`app/src/iosMain/kotlin/io/github/aimkiray/meowsync/ui/theme/Theme.ios.kt:11` `internal actual fun SystemBarAppearanceEffect(dark) = Unit`——no-op；`Theme.kt:124-129` 解析 `dark` 后调用；Android 对照 `Theme.android.kt:11-22`（`SideEffect`+`WindowCompat` 覆写 `isAppearanceLight*`）。
- `iosApp/iosApp/Info.plist`：无 `UIViewControllerBasedStatusBarAppearance`/`UIStatusBarStyle` 键。
- `AppScaffold.kt:223-292`：`Scaffold(containerColor = Transparent)`（默认 `contentWindowInsets = systemBars` 已消费顶 inset）+ `Spacer(matchParentSize().background(pxBg).pixelScanline())` 底衬（194-199）+ `bottomBar` Column `background(…).navigationBarsPadding()`（248-253）——**inset 管线本身完好，白边纯因 SwiftUI 裁窗**；`IosAppRoot` 根部 `Box(fillMaxSize().background(pxBg))`（`MainViewController.kt:164`）已保证 Compose 首帧起铺底。

**契约或机制**：

1. **SwiftUI 全出血**：`iOSApp.swift` WindowGroup 内 `ContentView().ignoresSafeArea()`（默认 `.all` regions+`.all` edges）——Compose 视窗铺满全屏；`safeAreaInsets`→`WindowInsets.statusBars/navigationBars` 由 CMP 照常上报，AppScaffold Scaffold 单点消费。键盘区同属忽略集——`WindowInsets.ime` 经 CMP 键盘通知独立上报，屏侧 `imePadding`（`LoginScreen.kt:134`、`SearchScreen.kt:144`）照常工作，与 Android edge-to-edge 同口径。

2. **状态栏前景——双通道同源**（状态桥 + Swift 容器覆盖 + SwiftUI 色板覆写）：

   a. 新增 `app/src/iosMain/kotlin/io/github/aimkiray/meowsync/ui/theme/IosStatusBar.kt`：

   ```kotlin
   package io.github.aimkiray.meowsync.ui.theme

   /**
    * Compose 解析后主题 → iOS 系统栏外观桥（写入方：SystemBarAppearanceEffect；
    * 消费方：Swift 容器 preferredStatusBarStyle + SwiftUI preferredColorScheme）。
    * darkTheme = 解析后暗色（含 system 跟随）；schemeOverride = 应用强制色板
    * （theme_mode=dark/light → true/false，system → null——覆写 trait 只在强制
    * 模式下挂，否则 isSystemInDarkTheme() 读到的是覆写值而非系统值，system
    * 跟随将自锁失效——此门控是本设计正确性前提）。
    */
   object IosStatusBarAppearance {
       var darkTheme: Boolean = false
           private set
       var schemeOverride: Boolean? = null
           private set
       private val listeners = mutableListOf<() -> Unit>()

       fun addListener(block: () -> Unit) { listeners += block }

       internal fun update(dark: Boolean, schemeOverride: Boolean?) {
           if (darkTheme == dark && this.schemeOverride == schemeOverride) return
           darkTheme = dark
           this.schemeOverride = schemeOverride
           listeners.forEach { it() }
       }
   }
   ```

   b. `Theme.kt:21` expect 签名扩参（`schemeOverride` 只 iOS 消费）：

   ```kotlin
   @Composable
   internal expect fun SystemBarAppearanceEffect(dark: Boolean, schemeOverride: Boolean?)
   ```

   `Theme.kt:124-129` 调用点：

   ```kotlin
   val dark = when (themeMode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
   val schemeOverride = when (themeMode) { "dark" -> true; "light" -> false; else -> null }
   SystemBarAppearanceEffect(dark, schemeOverride)
   ```

   `Theme.android.kt:11` actual 增参忽略（`schemeOverride: Boolean?` 形参收下不用——Android 由 WindowCompat 全权处理）。

   c. `Theme.ios.kt` actual 实现（替换 no-op）：

   ```kotlin
   @Composable
   internal actual fun SystemBarAppearanceEffect(dark: Boolean, schemeOverride: Boolean?) {
       SideEffect { IosStatusBarAppearance.update(dark, schemeOverride) }
   }
   ```

   d. `iOSApp.swift` 新增 `HostingContainerViewController`（`ContentView` 的 representable 返回它，包住 `MainViewControllerKt.MainViewController()` 产物）：

   ```swift
   /// Compose 托管壳：全尺寸嵌入 ComposeUIViewController，以 VC 自身覆写
   /// preferredStatusBarStyle（darkTheme → lightContent）。JetBrains 对
   /// ComposeUIViewControllerDelegate 弃用后的官方路径（CMP-6864：用父 VC 覆写）。
   final class HostingContainerViewController: UIViewController {
       private let composeVC = MainViewControllerKt.MainViewController()

       override func viewDidLoad() {
           super.viewDidLoad()
           addChild(composeVC)
           composeVC.view.translatesAutoresizingMaskIntoConstraints = false
           view.addSubview(composeVC.view)
           NSLayoutConstraint.activate([
               composeVC.view.topAnchor.constraint(equalTo: view.topAnchor),
               composeVC.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
               composeVC.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
               composeVC.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
           ])
           composeVC.didMove(toParent: self)
           IosStatusBarAppearance.shared.addListener { [weak self] in
               self?.setNeedsStatusBarAppearanceUpdate()
           }
       }

       override var preferredStatusBarStyle: UIStatusBarStyle {
           IosStatusBarAppearance.shared.darkTheme ? .lightContent : .darkContent
       }
   }
   ```

   `ContentView.makeUIViewController` 改返 `HostingContainerViewController()`。VC 约束链（`UIViewControllerRepresentable` → 本容器）下 `childViewControllerForStatusBarStyle` 默认 nil——容器自答，是标准 VC 状态栏机制。

   e. `iOSApp.swift` 兜底通道（祖先链不转发时的保险——`UIHostingController` 对 representable 子 VC 的 `childViewControllerForStatusBarStyle` 转发非 API 承诺，双通道同源同值、永不互斥）：

   ```swift
   final class StatusBarTheme: ObservableObject {
       @Published var schemeOverride: ColorScheme? = nil
       @Published var dark: Bool = false
   }

   @main struct iOSApp: App {
       @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
       @StateObject private var statusBarTheme = StatusBarTheme()

       var body: some Scene {
           WindowGroup {
               ContentView()
                   .ignoresSafeArea()
                   .preferredColorScheme(statusBarTheme.schemeOverride)   // nil=随系统
                   .onAppear {
                       let bridge = IosStatusBarAppearance.shared
                       bridge.addListener {
                           DispatchQueue.main.async {
                               statusBarTheme.dark = bridge.darkTheme
                               statusBarTheme.schemeOverride =
                                   bridge.schemeOverride.map { $0.boolValue ? .dark : .light }
                           }
                       }
                       // 注册即读——兜「首次组合先于 onAppear」的首帧值
                       statusBarTheme.dark = bridge.darkTheme
                       statusBarTheme.schemeOverride =
                           bridge.schemeOverride.map { $0.boolValue ? .dark : .light }
                   }
           }
       }
   }
   ```

   - `preferredColorScheme` 的作用链：覆写宿主 VC `traitCollection.userInterfaceStyle` → 状态栏/键盘外观随应用主题（强制深色 → lightContent 白字、强制浅色 → darkContent 深字）；system 模式 `schemeOverride=nil` 不覆写 → 随系统（`isSystemInDarkTheme` 读真系统值，无自锁）。
   - `IosBootErrorScreen`（`MeowSyncTheme(themeMode="dark")`）同样走桥 → 降级屏状态栏白字正确。
   - Kotlin `object` 导出符号以生成头文件为准（`IosStatusBarAppearance.shared` 或等价形）；`Boolean?`→`KotlinBoolean?` 的 `.map { $0.boolValue }` 解包照抄。

3. **Info.plist 结论（写死）**：**不加** `UIViewControllerBasedStatusBarAppearance`——缺省即 VC 制（iOS 7+ 默认 true），正是所需；也不加 `UIStatusBarStyle`/`UIStatusBarHidden`（静态键与运行时覆写并存会首帧闪错色）。

4. **inset 消费唯一层**（不变量）：外层 `AppScaffold` Scaffold 消费 `systemBars`（顶部）+ `bottomBar` Column 自担 `navigationBarsPadding`（底部）；各内层屏 Scaffold `contentWindowInsets = WindowInsets(0,0,0,0)` 不重复消费；子组件只画背景、不重复 padding——**逐区域核验清单**：

   | 区域 | 锚点 | 结论 |
   |---|---|---|
   | `PixelTopBar` | `PixelBars.kt:61-91`（`Column.background(pxSurface)`，Row `windowInsetsPadding` 默认空） | 已覆盖不改——顶栏落外层 Scaffold 消费后位置；状态栏条带透 `pxBg`+扫描线底衬（Android 同口径）。`windowInsets` 参数保持默认空 |
   | `SearchBarRow` | `SearchScreen.kt:189-231`（`Column.background(pxSurface)`，内层 Scaffold topBar 槽，`contentWindowInsets=0` 于 137） | 已覆盖不改 |
   | `LyricsTopBar` | `LyricsScreen.kt:142-155`（内层 Scaffold topBar 槽，`contentWindowInsets=0` 于 248） | 已覆盖不改 |
   | `MiniPlayerSlot` | `MiniPlayerSlot.kt:25-43`（`pxSurface` 底 + `pxBorderHi` 上光，高 0 不画） | 已覆盖不改——在外层 bottomBar `navigationBarsPadding` Column 内 |
   | `HomeTabBar` | `HomeScreen.kt:307-316` → `PixelNavBar` `PixelBars.kt:160-214` | 已覆盖不改——同上 Column 内 |
   | `QueueScreen footer` | `QueueScreen.kt:163-166` + `QueueFooter` `776-800`（`pxSurface` 底） | 已覆盖不改——footer 落 NavHost 区底；nav 条带由外层底槽 transparent 分支透 `pxBg` 底衬（隐藏路由口径） |
   | `LyricsScreen bottomBar` | `LyricsScreen.kt:156-247`（内层 Scaffold bottomBar 槽，无显式底色） | 已覆盖不改——同上机制，底衬 `pxBg`（内层 `containerColor`）与外层底衬同色 |
   | `PlayerScreen` 马赛克底衬 | `PlayerScreen.kt:295-298` + `PixelPlayerBackdrop` `471-497`（`fillMaxSize` + `pxBg@78%`+Bayer+scanline） | 已覆盖不改——填 NavHost 区；状态栏条带透全局 `pxBg` 底衬，与 Android edge-to-edge 视觉同口径 |

**调用方改动清单**：

- `iosApp/iosApp/iOSApp.swift`：`WindowGroup` body 改写（ignoresSafeArea + preferredColorScheme + onAppear 桥注册）+ 新增 `StatusBarTheme`/`HostingContainerViewController` 两类；`ContentView.makeUIViewController` 改返容器。
- `app/src/iosMain/kotlin/io/github/aimkiray/meowsync/ui/theme/`：新增 `IosStatusBar.kt`；`Theme.ios.kt` actual 实装。
- `Theme.kt:21/129`（commonMain）：expect 签名扩参 + 调用点计算 `schemeOverride`。
- `Theme.android.kt:11`：actual 增形参（忽略）。
- `MainViewController.kt`：**零改动**（容器包壳在 Swift 侧——宿主 VC 层级与 representable 同属 Swift 域，Kotlin 侧只出状态桥；避免 K/N 侧 `UIViewController` 子类化与子 VC 装配的 ObjC 语法面）。
- `Info.plist`：**零改动**（结论见上）。

**验收**：

- iOS 模拟器截图（明/暗主题各一，含刘海+Home 指示条机型）：顶底无白条；状态栏条带显 `pxBg`+扫描线底衬（非 `pxSurface`）；状态栏文字暗主题白字、亮主题深字、对比可读。
- 主题实时切换：设置内切「深色/浅色/跟随系统」不重启即翻转状态栏字色；「跟随系统」+ 系统外观切换时 App 跟随（无自锁）。
- 机制核验：lldb `po <container>.preferredStatusBarStyle` 随主题返回 `.lightContent`/`.darkContent`；`schemeOverride` 在 system 模式为 nil（`preferredColorScheme` 不介入）。
- 键盘回归：登录页 IME 弹起时 `imePadding` 生效、字段不被遮。
- 真机手势条区：home 路由底槽 `pxSurface` 延入指示条区；隐藏路由（player/queue/lyrics）指示条区显 `pxBg` 底衬——与 Android 手势条观感一致。

**风险**：

- `UIHostingController` 是否向 representable 子 VC 转发 `childViewControllerForStatusBarStyle` 随 iOS 版本不稳——已用 `preferredColorScheme` 兜底覆盖，验收以可观察行为为准。
- `preferredColorScheme` 覆写 trait 波及 Compose 子树 `isSystemInDarkTheme()`——仅强制主题时介入（system 模式 nil），Theme.kt 只在 system 分支读系统值 → 无回授；`PixelEffects.kt:65` 的 `darkTheme` 默认参亦只在强制主题下被覆写值喂入——与解析后 `dark` 同值，语义自洽。
- 首帧竞态：组合期 `update` 可能先于 Swift 侧注册——「注册即读」兜底已含；极端残余为状态栏单帧错色（可接受，不可见级）。
- `MainViewController()` 从 `makeUIViewController` 移至容器属性初始化——执行时机等价（同一回调线程），DI 暖机不变。
- 单 Scene 假设（竖屏锁定、`UISupportedInterfaceOrientations` 仅 portrait）；iPad 多窗口/横屏属非目标。

## 跨单元 API 契约汇总

> 以下签名可原样复制消费；行号 = `b47a1fc` 锚点。

| 单元 | API（原样复制） | 落点 / 变更性质 |
|---|---|---|
| `PixelPanel` | `fun PixelPanel(modifier: Modifier = Modifier, backgroundColor: Color = PixelColors.pxSurface, borderColor: Color = PixelColors.pxBorder, borderWidth: Dp = 2.dp, steps: Int = 2, step: Dp = 2.dp, elevated: Boolean = false, shadowColor: Color = PixelColors.pxShadow, content: @Composable BoxScope.() -> Unit)` | `PixelSurface.kt:42`——签名不变，内部改三层（F-01） |
| `PixelButtonVariant` | `enum class PixelButtonVariant { Filled, Outline, Ghost, Danger }` | `PixelButton.kt:43`——追加 `Danger`（F-02） |
| `PixelButton` | `fun PixelButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: PixelButtonSize = PixelButtonSize.Medium, variant: PixelButtonVariant = PixelButtonVariant.Filled, icon: ImageVector? = null, enabled: Boolean = true, contentDescription: String? = null, flat: Boolean = false, fillWidth: Boolean = false, active: Boolean = false)` | `PixelButton.kt:60`——末尾增参（F-02） |
| `PixelDialog` | `fun PixelDialog(title: String, onDismiss: () -> Unit, modifier: Modifier = Modifier, text: String? = null, icon: ImageVector? = null, confirmLabel: String = "确定", onConfirm: (() -> Unit)? = null, dismissLabel: String? = null, onDismissClick: (() -> Unit)? = null, confirmDestructive: Boolean = false, properties: DialogProperties = DialogProperties(), content: (@Composable ColumnScope.() -> Unit)? = null)` | `PixelOverlays.kt:97`——增参（F-02） |
| `PixelDialogPanel` | `internal fun PixelDialogPanel(title: String, modifier: Modifier = Modifier, icon: ImageVector? = null, destructive: Boolean = false, actions: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit)` | `PixelOverlays.kt:150`——增参（F-02） |
| `PixelTextField` | `fun PixelTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, label: String? = null, placeholder: String? = null, isError: Boolean = false, supporting: String? = null, singleLine: Boolean = true, keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default, visualTransformation: VisualTransformation = VisualTransformation.None, enabled: Boolean = true, dense: Boolean = false, trailing: (@Composable BoxScope.() -> Unit)? = null, contentType: ContentType? = null)` | `PixelControls.kt:63`——末尾增参×2（F-03） |
| `PixelSlider` | `fun PixelSlider(value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, onValueChangeFinished: (() -> Unit)? = null, valueRange: ClosedFloatingPointRange<Float> = 0f..1f, enabled: Boolean = true)` | `PixelControls.kt:414`——签名不变，内部色值（F-04） |
| `PixelSegmented` | `fun PixelSegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier)` | `PixelButton.kt:379`——签名不变，几何重写（F-05） |
| `TrackMenuButton` | `fun TrackMenuButton(track: Track, onPlayNext: () -> Unit, onAddToQueue: () -> Unit, onDownload: () -> Unit, modifier: Modifier = Modifier)` | `TrackRow.kt:172`——破坏性增首参 `track` + 实现换 sheet（F-06） |
| `TrackMenuSheet` | `fun TrackMenuSheet(track: Track, isCurrent: Boolean, onPlayNext: () -> Unit, onAddToQueue: () -> Unit, onDownload: () -> Unit, onRemove: (() -> Unit)?, onDismiss: () -> Unit, onMoveUp: (() -> Unit)? = null, onMoveDown: (() -> Unit)? = null)` | `feature/player/TrackMenuSheet.kt:52` → 迁至 `ui/components/TrackMenuSheet.kt`，package 改 `io.github.aimkiray.meowsync.ui.components`（F-06） |
| `EmptyState` | `fun EmptyState(icon: ImageVector, title: String, subtitle: String? = null, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null)` | `ui/components/EmptyState.kt:15`——末尾增参×2（F-07） |
| `SystemBarAppearanceEffect` | `internal expect fun SystemBarAppearanceEffect(dark: Boolean, schemeOverride: Boolean?)` | `Theme.kt:21`——expect 扩参；android actual 忽略第二参（F-08） |
| `IosStatusBarAppearance` | `object IosStatusBarAppearance { var darkTheme: Boolean; private set; var schemeOverride: Boolean?; private set; fun addListener(block: () -> Unit); internal fun update(dark: Boolean, schemeOverride: Boolean?) }` | 新文件 `app/src/iosMain/kotlin/io/github/aimkiray/meowsync/ui/theme/IosStatusBar.kt`（F-08） |

## 文档同步项（随实现一并落，仅文字修订）

- `DESIGN.md:371-373`（§5.8）：「`pxOnPrimary` 2dp 描边」→「`pxShadow` 2dp 描边（拖动 `pxBorderHi`）」；「未播 `pxSurfaceHi` 段」→「未播 `pxBorder` 段」。
- `DESIGN.md:404-405`（§5.10）：`PixelDialog` 签名补 `confirmDestructive`（`Danger` 确认钮 + destructive 标题条 `pxError`）。
- `DESIGN.md:309-321`（§5.5）：`PixelTextField` 签名补 `trailing`/`contentType` 两参。
- `DESIGN.md:446-448`（§5.16）：`PixelSegmented` 补注「视觉带 36dp、`body` 字、触控壳 ≥48dp」。
- `DESIGN.md:620`（§6.13）与 `docs/SPEC.md:1843`：`TrackMenuSheet.kt` 路径 `feature/player/` → `ui/components/`。
- `Theme.kt:13-19` KDoc：iOS「T6b 落地时再接线」表述更新为双通道机制一句。

## 非目标（全单元通用，写死）

- 不改业务 ViewModel、数据层、网络、播放、下载语义；不改导航路由/NavHost/返回栈。
- 不改 `pixelFrame`/`pixelBorder`/`pixelShadow`/`PixelCornerShape`/`pixelPath` 底层几何；不改 `PixelColors` 色板、不新增色 token。
- 不重构 `PixelSurface`/`PixelBottomSheet`/`PixelListItem` 公共形状与签名（F-01 仅限 `PixelPanel` 内部层序）。
- `PixelButton` 不加 `loading` 参数（S-01 明示非强依赖，已否决）；`TrackMenuButton` 不加 `onRemove`/`onMoveUp`/`onMoveDown`。
- 不把 `PixelProgressBar.trackColor`、`PixelSwitch` 等未点名组件的配色顺手统一（F-04 只动 `PixelSlider`）。
- 不引入国际化/资源迁移；不动 `ModalBottomSheet`/`Scaffold`/`DropdownMenu`/`Slider` 外部库版本。
- iOS 不处理：LaunchScreen 首帧闪色、多 Scene/iPad 多窗口、横屏、`UIScene` 生命周期管理。
- 未在「调用方改动清单」出现的屏幕与组件一律不改；屏侧文案/布局以 `SPEC-screens.md` 为准。
