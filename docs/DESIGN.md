# MeowSync Android — Pixel Retro Design System (DESIGN.md)

权威设计系统规格。目标：把全部现有界面翻译为 8-bit 像素复古视觉语言，**结构与交互对齐 Finamp**
（`C:\Users\laevatain\finamp-ref`），外观全部自绘。纯视觉层变更——ViewModel / 仓库 / 播放 /
下载 / 导航逻辑零改动。

术语：`px` 在本文件指**设计像素单位（dp/sp）**，非物理像素；物理像素一律写 `px(物理)`。

---

## 1. 设计原则

1. **硬边一切**：无圆角、无渐变羽化阴影、无模糊边框。转角一律阶梯切角。
   **例外（iPod chrome）**：`ui_chrome=ipod` 时，机身、LCD 选中行与进度条可使用垂直/水平渐变，且仅限 `ui/ipod/` 与共享控件的 iPod 分支。像素复古 chrome 仍禁止渐变。选中行是 tannerv 两停 `#3CB8FF` → `#347AB5`（白字，见 §12）。LCD `error` 令牌独立于 `selectedBottom`，对 `background` ≥ 4.5:1。
2. **有限调色板**：深底 + 荧光绿主色，状态色仅 4 个（info/warn/error/playing）。
3. **像素字体双轨**：正文走 CJK 像素体（Fusion Pixel 12px），拉丁数字展示走街机体
   （Silkscreen——§7 已锁定）。一个 `FontFamily` 内按字形自动回退。
4. **像素渲染**：封面位图 `FilterQuality.None`，可放大呈马赛克；装饰纹理用有序抖动 +
   扫描线，不用高斯模糊当主要质感。
5. **Finamp 结构骨架**：信息层级、控件分区、交互模式对照 Finamp 逐屏映射（§5 逐屏表）。
6. **中文优先 + 小屏可用**：所有规格在 372×428dp 视口复核；正文下限 11sp。
7. **动效复古**：无弹性曲线；瞬切 / 线性步进 / 闪烁 / 逐格填充。

---

## 2. 调色板

### 2.1 暗色主调色板（默认，10 语义槽 + 状态色）

命名形如 `pxBg`，Compose 中放 `PixelColors`。

| Token | Hex | 用途 | 现值映射 |
|---|---|---|---|
| `pxBg` | `#0B0F0B` | 屏幕底色 | `DarkBackground` |
| `pxSurface` | `#111511` | 面板/卡片底 | `DarkSurface` |
| `pxSurfaceHi` | `#1C241C` | 抬升块：chip 底、条带、sheet 底 | `DarkSurfaceVariant` |
| `pxPrimary` | `#7CFC4E` | 品牌荧光绿：主按钮底、选中、播放中指示 | `MeowGreen` |
| `pxPrimaryDim` | `#3E8F2A` | 主色弱化：禁用描边、次要强调 | `MeowGreenDim` |
| `pxOnPrimary` | `#06240A` | 压在 pxPrimary 上的文字/图标（深墨绿近黑） | 新增 |
| `pxText` | `#E2E8DD` | 正文主文字 | `DarkOnBackground` |
| `pxTextDim` | `#B9C6B2` | 次要文字 | `DarkOnSurfaceVariant` |
| `pxBorder` | `#4C5A48` | 默认描边/切角线 | `DarkOutline` |
| `pxBorderHi` | `#7A8F74` | 亮描边：悬浮面板、选中框上边光 | 新增 |
| `pxError` | `#FF5D5D` | 错误（替换 M3 粉 #FFB4AB，更"街机"） | `DarkError`→改 |
| `pxWarn` | `#FFC93B` | 警告/VIP/无损等黄标签 | 新增 |
| `pxInfo` | `#4ECDC4` | 下载中/进行中（沿用 tertiary 青） | `DarkTertiary` 近似 |
| `pxScrim` | `#000000` 62% | 遮罩/对话框底色 | — |
| `pxShadow` | `#000000` | 硬投影色（100%，不用半透明） | 新增 |

**状态语义**：

| 状态 | 颜色 |
|---|---|
| 正在播放指示（行内图标/标题着色） | `pxPrimary` |
| 下载排队/暂停 | `pxTextDim` |
| 下载进行中 | `pxInfo` |
| 下载完成 | `pxPrimary` |
| 下载失败 | `pxError` |
| HTTP 警告徽标 | `pxWarn`（描边+字） |
| VIP 徽标 | `pxWarn` |

### 2.2 亮色次调色板（保留 system 跟随，视觉次要维护）

| Token | Hex |
|---|---|
| `pxBg` | `#EDF2E4` |
| `pxSurface` | `#F7FAF0` |
| `pxSurfaceHi` | `#E1E9D3` |
| `pxPrimary` | `#2E7D18`（压暗版 MeowGreen，保证对比） |
| `pxOnPrimary` | `#F4FCEB` |
| `pxText` | `#1A2415` |
| `pxTextDim` | `#4C5A48` |
| `pxBorder` | `#8FA184` |
| `pxBorderHi` | `#5C6E54` |
| `pxError` | `#B3261E` |
| `pxWarn` | `#8F6A00` |
| `pxInfo` | `#00696B` |
| `pxShadow` | `#1A2415` 30%（亮色下允许 30% 透明度，仍无模糊） |

### 2.3 对比度要求

- `pxText` on `pxBg`/`pxSurface` ≥ 7:1（#E2E8DD/#0B0F0B ≈ 14:1 ✅）
- `pxTextDim` on `pxSurface` ≥ 4.5:1（#B9C6B2/#111511 ≈ 9:1 ✅）
- `pxOnPrimary` on `pxPrimary` ≥ 4.5:1（#06240A/#7CFC4E ≈ 10:1 ✅）
- `pxError` on `pxBg` ≥ 4.5:1（#FF5D5D/#0B0F0B ≈ 7:1 ✅）
- 图标/描边等非文字元素 ≥ 3:1。CJK 笔画复杂，**正文一律取 `pxText`/`pxTextDim`，
  不用 60% 透明度叠色**（像素字体笔画 1-2px，半透明会糊）。

---

## 3. 字体系统

### 3.1 字族（详见 §7 资产清单）

| 字族常量 | 组成 | 用途 |
|---|---|---|
| `PixelBody` | `[fusion-pixel-12px-mono]` → 系统回退 | 正文、按钮、CJK 标题、歌词、表单 |
| `PixelDisplay` | `[press-start-2p]` → `[fusion-pixel-12px-mono]` → 系统回退 | 展示数字/拉丁大字：播放器时间、大标题、CTA、徽标。CJK 字形自动落到 Fusion Pixel |

Fusion Pixel 12px 等宽版覆盖 GB2312+全角标点+Latin，单一字体即可撑全部中文 UI；
Silkscreen 只含拉丁字形，**必须排 FontFamily 链回退**，禁止单独裸用（否则中文变豆腐块）。

### 3.2 字级（sp；像素体按 4 的倍数对齐最锐利，标注 ◆）

| Style | 字族 | size | lineHeight | weight | 用途 |
|---|---|---|---|---|---|
| `display` | PixelDisplay | 24 ◆ | 32 | normal | 空态大标、Onboarding 大标题（仅限短拉丁/数字；长句用 title） |
| `title` | PixelBody | 16 ◆ | 24 | normal（用色块表达强调，不加粗） | TopBar 标题、区块标题、对话框标题 |
| `titleSm` | PixelDisplay | 12 ◆ | 16 | normal | 播放器曲名（Latin 曲名走 Silkscreen 街机字；CJK 落 Fusion） |
| `body` | PixelBody | 12 ◆ | 18 | normal | 全部正文、列表主行、按钮文字 |
| `bodySm` | PixelBody | 11 | 16 | normal | 次级行、说明文字（**小屏正文下限**） |
| `caption` | PixelBody | 10 | 14 | normal | 徽标、时间戳、meta（**绝对下限，CJK 不再缩**） |
| `mono` | PixelDisplay | 10 | 14 | normal | 进度时间 `0:00/3:45`、比特率、计数等数字串 |
| `chip` | PixelDisplay | 8 ◆ | 12 | normal | 特性 chip、VIP/HTTP 徽标（拉丁短词：VIP、HQ、1.0x） |
| `lyric` | PixelBody | 16 ◆ | 26 | normal | 歌词行 |
| `lyricCurrent` | PixelBody | 16 ◆ | 26 | normal | 当前歌词行（不换号，换色+描边底块） |

规则：

- **不加粗**：像素字体无可靠粗体字重；强调用 反色块 / 主色 / 外框，不用 `FontWeight.Bold`。
  （Fusion Pixel 自带 bold 但为算法加粗，观感糊，禁用。）
- `letterSpacing = 0`；像素字体自带完整字宽，加 letterspacing 会破像素网格。
- CJK 正文最小 11sp（bodySm）；caption 10sp 只用于 ≤8 字的 meta。372dp 视口**不缩字号**，
  靠 §5 的紧凑布局腾空间。
- 数字时长/进度一律 `mono`（Silkscreen）：`formatDurationMs` 输出 `m:ss` 不改函数只换字体。
- marquee：长标题 `Modifier.basicMarquee(iterations=Int.MAX_VALUE, velocity=28.dp,
  initialDelayMillis=1200)`；Finamp `one_line_marquee_helper.dart` 同款语义。
- RTL/非中文 locale：Fusion Pixel 拉丁等宽同样像素风，无需特殊处理；系统回退兜住罕见字。

---

## 4. 形状语言

### 4.1 基本语汇

| 语汇 | 规格 |
|---|---|
| 圆角 | **全局禁止**。`RectangleShape` 为唯一允许的形状；切角用 §4.2 阶梯角 |
| 阶梯切角 `PixelCorner` | `steps=2, step=2dp`（即 4dp×4dp 的 2 阶阶梯）。小件（chip/徽标）`steps=2, step=1dp`；大件（sheet/dialog/封面）`steps=3, step=2dp` |
| 描边 | 细线 `1dp`（分割线/内部框）；标准 `2dp`（卡片/按钮/输入框）；强调 `3dp`（当前曲目、主 CTA、focus） |
| 硬投影 `PixelShadow` | 纯色块向右下偏移 `4dp`，零模糊零透明度（暗色 `pxShadow=#000`，亮色 30% 黑）。仅用于：按钮、sheet、dialog、悬浮面板、迷你条 |
| 按压 | 方案 A（默认）：内容整体平移 `4dp,4dp` 落到投影位置，投影消失 = "按下"。方案 B（toggle/选中）：前景背景反色。二选一按控件定死，不混用 |
| 像素网格 | 组件高度取 `8dp` 倍数；内边距取 `4dp` 倍数；描边宽度 `1/2/3dp`；图标画布 `24dp`（glyph 为 24×24 方格路径） |

### 4.2 切角路径（实现约定）

`PixelCornerShape(steps, step)` 生成 `GenericShape`：每角从直角削去 `steps×step` 的
阶梯——每个转角做 `steps` 次「沿边走 step、向内走 step」交替，形成 45° 像素斜切。
方向约定（顺时钟看）：右上=右→下，右下=下→左，左下=左→上，左上=上→右。
每段均为纯水平/垂直步进，**禁对角线、禁出界**。

落地伪码（Canvas/Outline，`steps=2, s=2dp` 时右上角轨迹为
`(w-4,0) → (w-2,0) → (w-2,2) → (w,2) → (w,4)`）：

```kotlin
// steps=2, s=2dp 的右上角逐段： (w-4,0) -> (w-2,0) -> (w-2,2) -> (w,2) -> (w,4)
// 四角对称：右下 (w,h-4) -> (w,h-2) -> (w-2,h-2) -> (w-2,h) -> (w-4,h)；
// 左下 (4,h) -> (2,h) -> (2,h-2) -> (0,h-2) -> (0,h-4)；
// 左上 (0,4) -> (0,2) -> (2,2) -> (2,0) -> (4,0)。
fun pixelPath(size: Size, steps: Int, s: Float): Path = Path().apply {
    moveTo(steps * s, 0f)
    lineTo(size.width - steps * s, 0f)
    repeat(steps) { i ->                          // 右上：右走 s、下走 s
        lineTo(size.width - (steps - 1 - i) * s, i * s)
        lineTo(size.width - (steps - 1 - i) * s, (i + 1) * s)
    }
    lineTo(size.width, size.height - steps * s)
    repeat(steps) { i ->                          // 右下：下走 s、左走 s
        lineTo(size.width - i * s, size.height - steps * s + (i + 1) * s)
        lineTo(size.width - (i + 1) * s, size.height - steps * s + (i + 1) * s)
    }
    lineTo(steps * s, size.height)
    repeat(steps) { i ->                          // 左下：左走 s、上走 s
        lineTo((steps - 1 - i) * s, size.height - i * s)
        lineTo((steps - 1 - i) * s, size.height - (i + 1) * s)
    }
    lineTo(0f, steps * s)
    repeat(steps) { i ->                          // 左上：上走 s、右走 s
        lineTo(i * s, steps * s - (i + 1) * s)
        lineTo((i + 1) * s, steps * s - (i + 1) * s)
    }
    close()
}
```

（实现时直接换算成 `PixelCornerShape : Shape` + `drawWithCache` 描边路径，或
`Modifier.drawBehind` + `clip`；选其一，全局只用这一份。）

### 4.3 面板/弹层

- **卡片/列表项**：`pxSurface` 底 + `1dp pxBorder` 描边 + 可选 4dp 硬投影。
- **BottomSheet**：顶部两角做 `steps=3, step=2dp` 大切角（Finamp `themed_bottom_sheet.dart`
  的圆角顶 → 像素阶梯顶），顶边 `2dp pxBorderHi` 亮线，底衬 `pxSurfaceHi`，拖柄 =
  `24dp×4dp` 实心 `pxBorder` 色像素块。
- **Dialog**：`pxSurfaceHi` 底 + `2dp pxBorder` + `4dp` 硬投影 + 标题条用 `pxPrimary` 底
  `pxOnPrimary` 字（像 DOS 窗口标题栏）。
- **SnackBar**：`pxSurfaceHi` 底 `2dp pxBorder` + 左侧 `4dp` 宽 `pxPrimary` 竖条 +
  硬投影；动作文字 `pxPrimary`。

---

## 5. 组件清单（API 草图）

公共包建议 `ui/pixel/`（见 REDESIGN-SPEC）。所有组件保留 `modifier` 参数；凡交互控件
最小触控 **48dp**（可用 `Modifier.sizeIn(minWidth=48.dp, minHeight=48.dp)` 或
`minimumInteractiveComponentSize` 思路自实现——注意 M3 的该 modifier 即将弃用，
用 `sizeIn` 等价实现）。次级密度件可放宽——`PixelChip` `minHeight=24`（§5.3）、
`PixelStepper` 单元 28dp（§5.17）。

### 5.1 PixelButton —— Finamp CTA 阶梯对应

Finamp `cta_huge/large/medium/small.dart` 是同一按钮四档尺寸；映射：

```kotlin
enum class PixelButtonSize { Huge, Large, Medium, Small }
enum class PixelButtonVariant { Filled, Outline, Ghost }

@Composable fun PixelButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: PixelButtonSize = PixelButtonSize.Medium,
    variant: PixelButtonVariant = PixelButtonVariant.Filled,
    icon: ImageVector? = null,          // 24dp 槽位
    enabled: Boolean = true,
    contentDescription: String? = null, // 默认=label
    flat: Boolean = false,              // 去落影与按压平移
    fillWidth: Boolean = false,         // 帧撑满 modifier 宽（等宽按钮行）
)
```

| Size | 高 | 字号 | 横 padding | Finamp 对应 | 用途 |
|---|---|---|---|---|---|
| Huge | 56dp | body(12sp, PixelBody) | 24dp | CTAHuge | Onboarding「连接并继续」、登录「登录」 |
| Large | 48dp | body | 20dp | CTALarge | 表单次主操作 |
| Medium | 40dp | body | 16dp | CTAMedium | dialog 按钮、区块操作 |
| Small | 32dp(触控垫到48) | caption(10sp) | 12dp | CTASmall | 行内操作、chip 化按钮 |

状态：Filled idle = `pxPrimary` 底 `pxOnPrimary` 字 + 4dp 硬投影；pressed = 平移落影；
disabled = `pxSurfaceHi` 底 `pxTextDim` 描边无投影。Outline = `pxSurface` 底 `2dp pxBorder`
`pxText` 字；pressed 反色（`pxPrimary` 底 `pxOnPrimary`）。Ghost 仅文字，pressed 字变
`pxPrimary`。`icon` 恒 20dp 左置（Huge/Large）或不带（Small）。

### 5.2 PixelIconButton

```kotlin
@Composable fun PixelIconButton(
    icon: ImageVector, onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String,         // 必填，a11y
    size: Dp = 48.dp,                   // 触控即控件
    active: Boolean = false,            // toggle 态（shuffle/repeat/downloaded）
    boxed: Boolean = true,              // 无框幽灵图标=false
    enabled: Boolean = true,
)
```

boxed: `pxSurface` 底 `1dp pxBorder` 切角框；active = `pxPrimary` 描边+`pxPrimary` 图标+
`pxPrimary@18%` 底；pressed 平移 2dp。ghost 仅图标，pressed 图标 `pxPrimary`。播放器运输
键用 `size=56dp`（上一首/下一首）与 `72dp`（播放/暂停大键，2dp 描边+4dp 投影）。

### 5.3 PixelChip

```kotlin
@Composable fun PixelChip(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,      // null=纯展示徽标（VIP/HTTP）
    enabled: Boolean = true,
)
```

高 24dp（触控垫 48 仅在 onClick!=null），`steps=2,step=1dp` 小切角，`1dp pxBorder`，
`chip`(8sp) 字。展示态：`pxSurfaceHi` 底 `pxTextDim`。可点选中：`pxPrimary` 底 `pxOnPrimary`。
对应 Finamp `feature_chips.dart`（播放页曲名下方横向特性条）与热搜词 chip。

### 5.4 PixelCard / PixelListItem

```kotlin
@Composable fun PixelCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    elevated: Boolean = false,          // true 加 4dp 硬投影
    border: Dp = 1.dp,
    content: @Composable ColumnScope.() -> Unit,
)

@Composable fun PixelListItem(
    headline: String,                   // 主行
    modifier: Modifier = Modifier,
    supporting: String? = null,         // 次行
    leading: (@Composable () -> Unit)? = null,   // 封面/图标 48dp 槽
    trailing: (@Composable () -> Unit)? = null,  // 徽标/时长/more 槽
    selected: Boolean = false,          // 当前播放=3dp pxPrimary 左边条+pxPrimary 主行
    marqueeHeadline: Boolean = true,    // 长标题走马
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
)
```

布局对齐 Finamp `item_collection_list_tile.dart`：leading 48×48 方块图（`FilterQuality.None`）、
两行文本、trailing 元信息 + ⋮。TrackRow 直接改造为此。网格卡片对齐 Finamp `item_card.dart`：
方图 + 下两行 caption，`PixelCard` `elevated=true`。

### 5.5 PixelTextField

```kotlin
@Composable fun PixelTextField(
    value: String, onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,              // 盒子上方 caption 标签
    placeholder: String? = null,
    isError: Boolean = false,
    supporting: String? = null,         // 盒子下方错误/提示行
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
    dense: Boolean = false,             // 紧凑档：min 48→40dp、纵 padding 10→6dp
    trailing: (@Composable BoxScope.() -> Unit)? = null,  // 框内右端附件槽（eye 显隐）
    contentType: ContentType? = null,   // autofill 类型挂入输入语义节点
)
```

实现：`BasicTextField` + 自绘盒子：`pxSurface` 底 `2dp pxBorder`（error=`pxError`，
focused=`pxPrimary`），内 padding `12dp×10dp`，光标 = `2dp×16dp` 实心块 530ms 闪烁
（`cursorBrush` 给纯色 + 自定义 decorationBox 画块，或接受系统细线光标——**允许先用
系统 2dp 光标**，块光标列为增强项）。label 用上置 caption（不做 floating label）。
`.imePadding()`/`verticalScroll` 调用方原样保留（D-7/8）。

### 5.6 PixelCheckbox / PixelSwitch / PixelRadio

- `PixelCheckbox(checked, onCheckedChange, modifier, enabled)`：18dp 切角框 `2dp pxBorder`，
  勾选画 pixelarticons `check` 路径填充 `pxPrimary`。
- `PixelSwitch(checked, onCheckedChange, ...)`：36dp×20dp 轨道框（`pxSurfaceHi`+`1dp
  pxBorder`），thumb=12dp 方块 `pxPrimary`（关=`pxBorder`），位移用 `tween(80ms, LinearEasing)`
  4 帧步进，无弹性。
- `PixelRadio(selected, onClick, ...)`：像素世界用方形：18dp 框 + 内部 8dp 实心方块。
- 三者触控区均垫到 48dp；全部带 `Role` 语义（`Modifier.selectable/toggleable` 自带）。

### 5.7 PixelProgressBar（分段）

```kotlin
@Composable fun PixelProgressBar(
    progress: () -> Float,              // 0..1；负值=indeterminate
    modifier: Modifier = Modifier,
    segmentCount: Int = 0,              // 0=按宽自动（8dp/段）
    height: Dp = 8.dp,
    quantized: Boolean = true,          // 按整段跳变填充
    color: Color = PixelColors.pxPrimary,
    trackColor: Color = PixelColors.pxSurfaceHi,
)
```

每段 `6dp` 实 + `2dp` 隙；indeterminate = ≤4 段亮窗在自适应段列上往返扫描
（窄条收敛为 n−1 段保持位移可辨；`infiniteTransition` 步进，`LinearEasing`，
周期 1200ms）。下载进度、加载条（替换 `LinearProgressIndicator`）。

### 5.8 PixelSlider（块状）

```kotlin
@Composable fun PixelSlider(
    value: Float, onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
)
```

实现：**保留 M3 `Slider` 的 `thumb`/`track` 槽**（手势、无障碍、`sliderState` 全继承），
thumb=`10dp×22dp` 切角块（`pxPrimary` 底 `pxShadow` 2dp 描边），track=分段轨道——
已播段 `pxPrimary` 实段，未播 `pxBorder` 段，段 `6dp+2dp` 隙。拖动时 thumb 变 `pxBorderHi`
亮框。播放页进度条=它（`progressFraction` 值不变）。

### 5.9 PixelTopBar

```kotlin
@Composable fun PixelTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: ImageVector? = PixelIcons.ArrowLeft, // null=无返回
    onNavigation: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    windowInsets: WindowInsets = WindowInsets(0),   // 沿用 D-9 置空约定
)
```

高 56dp，`pxSurface` 底 + 底边 `2dp pxBorder`，标题 `title` 档居中或左对齐（对齐
Finamp `finamp_app_bar_back_button.dart`：返回图标方向感知——player 用 `chevron-down`
其他用 `arrow-left`）。**禁止用它改动现有 insets 语义**。

### 5.10 PixelBottomSheet / PixelDialog

```kotlin
@Composable fun PixelBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
)
```

内部仍用 `ModalBottomSheet`（保留 drag/手势/焦点行为），注入：`shape=顶部 steps=3`
切角、`containerColor=pxSurfaceHi`、自绘 dragHandle（24×4dp 像素块）、scrim 62%。
`PixelDialog(title, text, confirmLabel, onConfirm, dismissLabel?, onDismiss, icon?, confirmDestructive?)`：
`Dialog` + §4.3 DOS 标题栏面板，按钮区右对齐 `PixelButton(Medium, Filled)` + `Ghost`
（`confirmDestructive` → 确认钮 `Danger` + 标题条 `pxError` 底）。

### 5.11 PixelTab / PixelTabRow / PixelNavBar

- `PixelTabRow(selectedIndex, tabs: List<String>, onSelect)`：区块头内 tab（搜索结果
  「单曲/歌单」、历史两节用 section 头而非 tab）。选中 = 文字下 `3dp` 高 `pxPrimary`
  色块 + 文字 `pxPrimary`；未选 `pxTextDim`。无指示条动画（瞬切）。
- `PixelNavBar`（HomeTabBar 改造）：底栏 `pxSurface` 底 `2dp` 顶描边；每项 icon 20dp +
  caption 10sp；选中 icon/字 `pxPrimary` + 图标上方 `8dp×3dp` 小色块标记；未选 `pxTextDim`。

### 5.12 PixelBadge

`PixelBadge(label, color = pxWarn)`：`steps=2,step=1dp` 框 `1dp`、内 padding `4×2dp`、
`chip` 字、描边与字同色、底 `color@12%`。VIP/HTTP/来源徽标统一走它。

### 5.13 PixelMarquee

`PixelMarquee(text, style, color, modifier)`：`Text` + `basicMarquee(28.dp/s, 1200ms
delay, Int.MAX_VALUE)` + `maxLines=1`。长曲名/艺术家/歌单名全走它（Finamp
`one_line_marquee_helper.dart` 对应物）。

### 5.14 PixelLoader

`PixelLoader(label: String? = null)`：方案 A 闪烁块 `▮` 530ms on/off + 可选文案；
方案 B 96dp 宽分段扫描条——段数按宽自适应（~12 段），≤4 段移动亮窗在其上
往返平移（同 §5.7 indeterminate）。全屏 LoadingBox 用 B；行内小菊花
（下载中）用 `PixelIcons.Loader` 每 100ms 转 45°（8 向步进旋转）。

### 5.15 PixelDivider / PixelEmptyState / PixelScanline

- `PixelDivider`：`1dp` 高 `pxBorder` 横线；分段虚线版 `dashed=true`（4dp 实 4dp 空）。
- `PixelEmptyState(icon, title, supporting?, actionLabel?, onAction?)`：居中 48dp 像素图标
  `pxBorder` 色 + `title` 档标题 + `bodySm` 说明 + 可选 `PixelButton(Medium, Outline)`；
  大空态可加 `display` 档短标语（仅拉丁/数字）。
- `Modifier.pixelScanline(alpha=0.06f, period=4.dp, line=1.dp)`：`drawWithContent` 叠深色横线。
  默认**开**（微妙纹理），`LocalPixelEffects` 提供关闭口；外屏小字号文本区不叠（防糊字），
  只叠封面/底衬/大色块区。

### 5.16 PixelSnackbar / PixelSegmented

- `PixelSnackbarHost(hostState)`：替换所有 `SnackbarHost`，§4.3 样式。
- `PixelSegmented(options: List<String>, selected, onSelect)`：搜索结果 tab 备选——
  一整条 `2dp` 框内填色块切换（更"游戏机"）：视觉带 36dp、`body` 字、触控壳 ≥48dp。
  与 `PixelTabRow` 二选一，推荐它用于 SearchScreen，TabRow 留给顶部。

### 5.17 PixelStepper

```kotlin
@Composable fun PixelStepper(
    valueLabel: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    decreaseDesc: String,               // a11y 必填
    increaseDesc: String,
    modifier: Modifier = Modifier,
    decreaseLabel: String = "-",
    increaseLabel: String = "+",
    enabled: Boolean = true,
    valueDesc: String? = null,
    valueColor: Color = PixelColors.pxTextDim,
    resetLabel: String? = null,         // 非 null → 尾部再挂复位段
    onReset: (() -> Unit)? = null,
    resetDesc: String? = null,          // null 回落 resetLabel
)
```

28dp 单框分段步进器：`1dp pxBorder` `steps=2,step=1dp` 切角框，段间 `1dp`
竖分隔线（复刻 §5.16 一条框内分段结构）。减/值/加三段 + 可选复位段；单元
`caption` 字、值格 `mono` 字（`pxTextDim`，`valueColor` 可覆写异常态），
pressed 字变 `pxPrimary`（同 Ghost 钮口径），值格不可点。触控 28dp——次级
调校控件放宽 48dp 惯例，对齐 `PixelChip minHeight` 先例（§5.3）。

---

## 6. 逐屏规格

> 每屏结构参照列出的 Finamp 文件，再套本系统。所有现有 `contentDescription`、
> `onClick` 目标、`verticalScroll`/`imePadding`/insets/条件渲染契约**原样保留**。

### 6.1 Onboarding — `feature/onboarding/OnboardingScreen.kt`

- 参照：Finamp `login_screen.dart` 的信息层级（hero → 说明 → 表单 → 状态 → CTA）。
- 布局：保留 `Column.fillMaxSize().statusBarsPadding().verticalScroll().imePadding()
  .padding(28dp)`（D-7）。上 1/3 放品牌块：`display` 档 `MEOWSYNC`（Latin→Silkscreen 街机字，
  其下 `body` 档中文副题）；可加 `pixelScanline` 底纹。
- 表单：`PixelTextField`（label「服务器地址」，error 态描边红 + 下方错误行）。
- 状态行：测试连接结果用 `PixelBadge`（成功绿/失败红）+ `bodySm`。
- CTA：`PixelButton(Huge, Filled)` 全宽；下方 `bodySm` 提示文字。
- 小屏：hero 缩为 `title` 档 + 去扫描线，padding 28→16dp。

### 6.2 Login — `feature/login/LoginScreen.kt`

- 同 6.1 框架（D-8 同约束）。`setup=true` 模式：标题换「创建管理员」，多一个确认密码
  `PixelTextField`；双按钮改 `PixelButton(Large)`。
- 密码框 `PasswordVisualTransformation` 保留；可加 `PixelIcons.Eye/EyeOff` 幽灵
  IconButton 作可见切换（新增需 `contentDescription`，允许加）。

### 6.3 Home 壳 — `feature/home/HomeScreen.kt` + `HomeTabBar`

- 参照：Finamp `home_screen_content.dart`（分区横排/竖排 + quick actions）+
  `finamp_music_screen_header.dart`（大区块标题+查看全部）。
- 顶栏：`PixelTopBar(title="MeowSync")` + 右侧历史/设置 ghost IconButton。
- 底导航：`PixelNavBar` 两项（歌单库 `PixelIcons.ListBox` / 服务端歌单 `PixelIcons.Archive`）。
- 每 Tab 顶部一条 **quick action 条**（对齐 Finamp `quick_action_button.dart`）：
  「搜索」「下载」「历史」三个 `PixelButton(Small, Outline)` 或方形图标卡（48dp 图标格 +
  caption），横向排开占满宽。
- PullToRefreshBox 保留；下拉指示器视觉换 `PixelLoader`。

### 6.4 LibraryTab — `feature/home/LibraryTab.kt`

- 参照：Finamp `music_screen_tab_view.dart` + `item_card.dart`/`item_collection_list_tile.dart`。
- 结构保留：最近播放横排（或 2 行网格）→ 区块头「歌单库」→ 歌单条目 → 下载伪歌单 →
  曲目列表。
- 歌单条目：`PixelListItem`（leading 56dp 封面块）或网格 `PixelCard`；提供
  `viewMode` 网格/列表切换钮（`PixelIcons.Grid2x2`/`BulletList`）放在区块头右侧——
  对齐 Finamp 的 grid/list toggle（状态仅 remember 即可，不落 VM）。
- 最近播放：横排 `LazyRow` 每项 `PixelCard`(封面+两行 caption)。
- 下载伪歌单：`PixelListItem` leading=`PixelIcons.Download` 色块。
- 空/loading/error：`PixelEmptyState`/`PixelLoader`/`ErrorState`（§6.20）。

### 6.5 ArchivesTab — `feature/home/ArchivesTab.kt`

- 服务端歌单列表：`PixelListItem` 行（leading 图标块+歌单名+曲数 caption+trailing
  状态徽标/导入钮）。「导入」`PixelButton(Small)`；导入对话框 `PixelDialog` 表单
  （对齐现有 dialog 的输入+按钮逻辑，仅换皮）。

### 6.6 Playlist — `feature/playlist/PlaylistScreen.kt`

- 参照：Finamp `item_collection_list_tile.dart` 列表 + 头部专辑块。
- 头部：大封面块（`FilterQuality.None`，max 200dp）+ 歌单名 `title` + meta `bodySm` +
  操作行（播放/下载等 `PixelButton(Medium)`）。
- 曲目列表：`PixelListItem`（§6.20 TrackRow 化）；`PullToRefreshBox` 保留。
- 小屏：头封面缩 120dp，meta 并一行。

### 6.7 Search — `feature/search/SearchScreen.kt`

- 参照：Finamp `music_screen.dart` 搜索头 + `sort_and_filter_row.dart` 的筛选行布局。
- 顶栏内嵌 `PixelTextField`（无 label，placeholder=搜索提示，trailing 清除 icon）。
- 建议/热搜：`PixelChip` 流式横排（`FlowRow` 保留）。
- 结果：`PixelSegmented`「单曲|歌单」切换 → `LazyColumn` `PixelListItem` / 歌单卡。
- 行内 ⋮ → `TrackMenuSheet`；点击歌单行 → 导航 playlist（行为不变）。

### 6.8 Player（全屏）— `feature/player/PlayerScreen.kt`

- 参照：Finamp `player_screen.dart` + `blurred_player_screen_background.dart` +
  `control_area.dart` + `progress_slider.dart` + `player_buttons.dart` +
  `feature_chips.dart` + `player_screen_album_image.dart` + `player_screen_appbar_title.dart`。
- **底衬**（替换 Finamp 模糊背景）：封面按 `size(48)` 小图加载后 `FilterQuality.None`
  全屏放大 → 马赛克色块底；叠 `pxBg@78%` + `pixelScanline(0.05)` + 可选 4×4 Bayer
  抖动网点（§8.3）。换曲 150ms `LinearEasing` 交叉淡化。
- 顶栏：ghost `chevron-down`（Finamp 方向感知返回）+ 居中标题（沿用「正在播放」，
  或升级为 Finamp 的 `playingFromType` 两行来源标题——**若现有 QueueItem 有 source
  名称则做两行：caption「正在播放」+ `bodySm` 来源名，点击不导航**）。
- 封面：居中 `1:1` `PixelCard`（`steps=3` 大切角 `2dp` 描边 + 4dp 硬投影），
  `FilterQuality.None`；占位=`PixelIcons.Music` 于 `pxSurfaceHi`。
- 曲名：`titleSm` 居中 `PixelMarquee`；艺术家 `bodySm` `pxTextDim` 单行。
- **特性 chips 行**（Finamp `feature_chips.dart` 对应）：VIP/来源/音质/速度/已下载 等
  `PixelChip`/`PixelBadge` 横排居中，`FlowRow` 可折行。
- 进度：`PixelSlider`（§5.8）+ 两端 `mono` 时间（`formatDurationMs` 不换）。
- 运输键：Finamp `player_buttons.dart` 布局——`[shuffle 40][prev 56][play/pause 72][next 56]
  [repeat 40]` 水平居中排；play 键 Filled 大切角块。
- 次级行（Finamp bottomActions 对应）：`[queue][lyrics][download][more]` ghost
  IconButton + caption 标签（48dp 触控）。
- **D-6**：整列 `verticalScroll` 保留；封面在小高度时按可用高度收缩（
  `Modifier.aspectRatio(1f).heightIn(max = …)`），外屏封面 ~180dp。
- 禁止弹性/惯性物理；slider 拖动手感沿用 M3 底层。

### 6.9 MiniPlayer — `feature/player/MiniPlayer.kt`（槽 `MiniPlayerSlot.kt`）

- 参照：Finamp `now_playing_bar.dart`（顶部细进度线 + 图+文+运输键 + 背景进度填充——
  本设计取顶线版：顶部 `3dp` 分段进度条，当前进度 `pxPrimary`）。
- 结构保留：56dp 条、封面 40dp、`PixelMarquee` 曲名+艺术家 caption、play/next
  ghost IconButton；底 `2dp pxBorder` 顶边改为 `pxBorderHi` 上光 + `4dp` 上投影。
- 显隐契约不变（`MINI_PLAYER_HIDDEN_ROUTES` + `current!=null`）；长按出
  TrackMenu 保留；点击进入 player 保留。

### 6.10 Lyrics — `feature/player/LyricsScreen.kt`

- 参照：Finamp `lyrics_screen.dart`（当前行高亮居中跟随 + 点击 seek + offset 校准）。
- 列表保留 `LazyColumn` + 手动滚动暂停跟随逻辑；每行 `lyric` 档，当前行 =
  `pxPrimary` 字 + 左 `4dp` 实心色块（像素"指针"）+ `pxPrimary@10%` 行底；翻译/罗马音
  副行 `caption` `pxTextDim`。无词 `PixelEmptyState`。
- 底部调整条 = 双 `PixelStepper`（§5.17，28dp 单框分段步进器）单行两端
  排布，单行恒在、无宽窄分档：左 offset 校准器 `-0.5s [mono 值] +0.5s`
  （仅 synced 词挂载，offset≠0 尾部附复位段）+ `weight` 间隔 + 右字号器
  `A- [mono %] A+`（恒挂——纯文本词同样可调；`lyric_font_scale` 持久化
  0.8–1.6、±0.1 步进，整词块四档样式 fontSize/lineHeight 等比缩放）。
  28dp 触控高为次级调校控件放宽（`PixelChip minHeight` 先例）。取舍留痕：
  0.8× 下限会使 caption/bodySm 副行低于 §3.2 字号下限——属用户主动缩放，豁免。
- 顶栏右端显示模式钮 `PixelButton(Small, Ghost)`：词含译文/罗马音时可见，
  label = 当前态（双语/原文/译文），点按三态循环，选择经 `SettingsRepository` 持久化。
- 点击行 seek 保留；`pixelScanline` 不叠文本区。

### 6.11 Queue — `feature/player/QueueScreen.kt`

- 参照：Finamp `queue_list.dart` + `queue_button.dart`（previous/current/next-up/queue
  四区段 + 当前项高亮 + 拖拽排序 + 跳回当前）。
- 四区段 `stickyHeader` 保留：节头 `caption` 字 `pxTextDim` + 全宽 `1dp` 下线。
- 行：紧凑像素行（20dp 前置指示槽 + 40dp `TrackCover` + 曲名 marquee + 艺术家
  caption；trailing = `mono` 时长 + ⋮ `MoreVertical` ghost——无拖拽柄图标）；
  current 行 `3dp` 左 `pxPrimary` 条 + 曲名 `pxPrimary` + `pxPrimary@8%` 行底 +
  `PixelIcons.Waveform` 前置闪烁（530ms 步进，仅播放中闪、暂停恒暗）。
- 长按整行拖拽排序（previous/current 禁拖，落点限 `index > currentIndex`；拖中行
  `pxSurfaceHi`）+ 左滑删（`SwipeToDismissBox` 仅 EndToStart）保留；当前行手势
  源头禁滑（`enableDismissFromEndToStart = !isCurrent`）且 dismiss 底衬空壳化
  ——`pxPrimary@8%` 半透明行底会透出红底/Trash 叠在同位 ⋮ 上，当前行移除走
  ⋯ 菜单；⋯ 菜单「上移/下移」为拖拽 a11y 保底（移除项同在）。
- 「滚动到当前」`PixelIconButton` 悬浮右下（48dp，`elevated`）。
- 小屏：行高 52dp，节头 24dp。

### 6.12 QualitySheet / SpeedSheet — `feature/player/QualitySheet.kt` / `SpeedSheet.kt`

- `PixelBottomSheet` 换皮：选项行 = `PixelListItem`（单选，选中 `PixelRadio` 方勾 +
  `pxPrimary` 主行），速度项可加 `PixelIcons.Speed*` 图标族；确认即关（行为不变）。

### 6.13 TrackMenuSheet — `ui/components/TrackMenuSheet.kt`

- `PixelBottomSheet`；头部 `PixelListItem`（封面+曲名+艺术家，不可点）+ `PixelDivider`；
  动作行 = `PixelListItem` leading 20dp 图标（下载/队列/详情等），destructive 项
  用 `pxError`。行为/条目顺序不变。

### 6.14 Downloads — `feature/downloads/DownloadsScreen.kt`

- 参照：Finamp `downloads_overview.dart` + `downloaded_items_list.dart`（顶部汇总块 +
  分组列表）。顶部加汇总块：`PixelCard` 内「已下载 N 首 · X MB」`bodySm`。
- 行：`PixelListItem` + 状态图标（`Loader` 步进旋转 / `Check` 绿 / `SquareAlert` 红）
  + 进度 `PixelProgressBar`（行底 6dp）+ ⋮。
- 通知落地返回行为（系统返回键 → `navigate_to` 处理）不动；`PixelTopBar` 返回照旧。

### 6.15 History — `feature/history/HistoryScreen.kt`

- 参照：Finamp `playback_history_screen.dart` 分节列表。
- 两节：`最近歌单`/`最近曲目` 节头（§6.11 同款 sticky caption 头）→ `PixelListItem`；
  行点击行为不变。

### 6.16 Settings — `feature/settings/SettingsScreen.kt` + `AboutSheet.kt`

- 参照：Finamp `settings_screen.dart` + `toggleable_list_tile.dart` +
  `finamp_settings_dropdown.dart`。
- 分节：`账户`（服务器 URL+测试、账号、登出）/`播放`（音质下拉、倍速）/`下载`
  （仅 Wi-Fi switch、清除缓存、下载 token）/`外观`（主题下拉）/`关于`。
- 行样式：`PixelListItem` 变体 `PixelSettingTile`（headline+supporting+trailing
  `PixelSwitch`/值文本/`chevron`）；开关全换 `PixelSwitch`；选择项 `PixelDialog`/
  `PixelBottomSheet` 单选列表（对齐 Finamp dropdown 行为）。
- 危险项（登出/清缓存）`pxError` 字 + `PixelDialog` 确认。
- AboutSheet：`PixelBottomSheet` 列出版本 + 开源许可条目（OFL×2 / MIT，见 §7.4）。

### 6.17 AppScaffold — `ui/components/AppScaffold.kt`

- `MeowSyncAppScaffold`：容器 `pxBg`；`miniPlayer` 槽位置保留（底部 nav 上方）；
  `PixelSnackbarHost` 替换默认；D-10 的 `pendingRoute`/`LaunchedEffect` 处理不动。
- `AppScaffold`（带 TopBar 版）→ `PixelTopBar` 直替。
- `ui/components/AppNotices.kt`（snackbar 宿主/通知组件）→ 视觉挂
  `PixelSnackbarHost`（§5.16）；hostState/触发链不变。

### 6.18 TrackRow — `ui/components/TrackRow.kt`

- 换皮为 `PixelListItem` 实例（leading 封面 48 → `CoverImage`，主行 `PixelMarquee`，
  次行艺术家+来源徽标 `PixelBadge`，trailing 时长 `mono` + ⋮ ghost）。`selected`
  （当前播放）= 左 3dp `pxPrimary` 条 + 主行 `pxPrimary` + 前置闪烁 `Waveform`。
- `formatDurationMs` 等私有 helpers 保留。

### 6.19 CoverImage — `ui/components/CoverImage.kt`

- `AsyncImage` 加 `filterQuality = FilterQuality.None`；占位/错误 =
  `pxSurfaceHi` 底 + `PixelIcons.Music` 40% `pxBorder` 色 + `steps=2` 描边；
  圆角参数移除（接 `steps` 参数，默认 2）。

### 6.20 EmptyState / ErrorState / LoadingBox — `ui/components/*State.kt`

- `EmptyState`→`PixelEmptyState`；`ErrorState(icon=SquareAlert, message, onRetry)`：
  图标 `pxError` + `PixelButton(Medium, Outline, "重试")`；`LoadingBox` → `PixelLoader`
  扫描条 + 可选文案。三态容器 `ScreenState` 契约不动。

### 6.21 NavHost / 导航壳 — `ui/nav/*`

- **不改行为文件**（Routes/PendingNavigation/NavTrampoline/NavHost）：转场动画可统一
  声明为 `fadeIn/out(tween(120, LinearEasing))`（瞬切感），仅视觉，可选。
- Splash/启动：系统启动页沿用；App 内品牌首帧 = 深底 + 绿像素 logo 块。

---

## 7. 资产清单（精确可下载）

### 7.1 字体

| 资产 | 版本钉 | 下载 | 安装 |
|---|---|---|---|
| Fusion Pixel 12px monospaced TTF | release `2026.02.27`（命名 `fusion-pixel-font-12px-monospaced-ttf-v<ver>.zip`，已验证命名规则；也可用 `2025.07.15`） | `https://github.com/TakWolf/fusion-pixel-font/releases/download/2026.02.27/fusion-pixel-font-12px-monospaced-ttf-v2026.02.27.zip` | 解出 TTF → `pyftsubset`（下）→ `app/src/main/res/font/fusion_pixel_12.ttf` → `app/src/commonMain/composeResources/font/` |
| Silkscreen Regular+Bold | google/fonts | `ofl/silkscreen/Silkscreen-{Regular,Bold}.ttf` | `app/src/main/res/font/silkscreen_{regular,bold}.ttf` → `app/src/commonMain/composeResources/font/`（合并入 `silkfusion_merged_{regular,bold}.ttf`） |
| OFL 文本 ×2 | — | `https://github.com/TakWolf/fusion-pixel-font/blob/master/LICENSE-OFL`、`https://raw.githubusercontent.com/google/fonts/main/ofl/silkscreen/OFL.txt` | `app/src/main/assets/licenses/{fusion_pixel_ofl.txt,silkscreen_ofl.txt}` |

**必须子集化**（整字体 ~30MB+）：只留 GB2312 + ASCII + 全角标点：

```bash
python - <<'PY' > /tmp/gb2312.txt
import sys
chars = [chr(c) for c in range(0x20, 0x7F)]          # ASCII
chars += [chr(c) for c in range(0x3000, 0x303F)]     # CJK 标点
chars += [chr(c) for c in range(0xFF00, 0xFFEF)]     # 全角
chars += '—…·€""''《》【】、。，！？：；（）〈〉「」『』'  # 常用标点兜底
seen = set()
for hi in range(0xA1, 0xF8):
    for lo in range(0xA1, 0xFF):
        try:
            ch = bytes([hi, lo]).decode('gb2312')
            if ch not in seen: seen.add(ch); chars.append(ch)
        except Exception: pass
sys.stdout.write(''.join(chars))
PY
pip install fonttools
pyftsubset fusion-pixel-font-12px-monospaced.ttf \
  --text-file=/tmp/gb2312.txt --output-file=app/src/main/res/font/fusion_pixel_12.ttf \
  --layout-features='*' --glyph-names --no-hinting
# 预期产物 ~2–4MB。若失败：退回整 TTF（接受包体膨胀，仅 plan B）。
```

备用方案：`ark-pixel-font`（同作者 12px，OFL）或 `fusion-pixel-10px`（更小号）；
商用字体 Zpix 许可不自由，**不采用**。**不使用 Google Fonts downloadable provider**
（离线/构建确定性要求）——全部本地 TTF。

### 7.2 图标（pixelarticons，MIT © Gerrit Halfmann）

来源 `https://unpkg.com/pixelarticons@2.4.2/svg/<name>.svg`（24×24、单/双 path、
`fill=currentColor`）；转 Compose `ImageVector`（`materialPath` 可直接吃 `M/h/v/z` 路径串），
集中放 `ui/pixel/PixelIcons.kt`，**不引 vector drawable 资源**。取用子集（~45 枚）：

| 语义 | 文件名 |
|---|---|
| 播放/暂停/停 | `play` `pause` `pause-solid` `stop` |
| 上/下一首 | 自绘：play 路径 + 右侧 2px 竖条（`skip-next`），镜像得 `skip-prev`（库内 `forward` 是弧形箭头不语义） |
| 乱序/循环/单曲 | `shuffle` `repeat` `repeat-1` |
| 队列 | `bulletlist` |
| 歌词 | `badge-captions` |
| 下载/已下载/下载中 | `download` `check` `loader` |
| 搜索 | `search` |
| 设置 | `sliders` |
| 历史 | `clock` |
| 返回/向下收起 | `arrow-left` `chevron-down` |
| 更多/关闭/清除 | `more-vertical` `close` |
| 对勾/双勾 | `check` `check-double` |
| 拖拽柄 | `drag-and-drop` |
| 加/减 | `plus` `minus` |
| 警告/错误/信息 | `warning-diamond` `square-alert` `info-box` |
| 用户/登出/登录 | `user` `logout` `login` |
| 服务器/Wi-Fi/离线 | `server` `wifi` `cloud` |
| 倍速 | `speed-slow` `speed-medium` `speed-fast` |
| 音质 | `badge-hd` |
| 歌单库/归档 | `list-box` `archive` |
| 音符/占位 | `music` `note` `image` |
| 播放中 EQ | `audio-waveform` |
| 首页/网格/列表 | `home` `grid-2x2-2` `bulletlist` |
| 排序/筛选 | `sort-horizontal` `filter` |
| 刷新/撤销/删除/编辑 | `refresh` `undo` `trash` `pencil` |
| 眼睛/锁/链接 | `eye` `eye-off` `lock` `external-link` |
| 右箭头/展开 | `chevron-right` |
| 收藏预留 | `heart` |

License：`https://unpkg.com/pixelarticons@2.4.2/LICENSE` →
`app/src/main/assets/licenses/pixelarticons_mit.txt`（MIT 要求副本保留版权声明）。

### 7.3 转换方式

SVG path `d` 串（如 `M15 11h-2V9h2z…`）与 Compose `PathParser` 语法一致：

```kotlin
val PixelIcons.Play: ImageVector = ImageVector.Builder(
    "Play", 24.dp, 24.dp, 24f, 24f,
).materialPath { // pathData 直接抄 svg d
    moveTo(15f, 11f); horizontalLineToRelative(-2f) … 
}.build()
// 更省事：materialPath 有接受 raw string 的重载? —— 用 PathParser:
val path = PathParser().parsePathString("M15 11h-2V9h2z…").toPath()
```

实现直接 `ImageVector.Builder(...).addPath(pathData = PathParser().parsePathString(d)…)`
或写个小脚本 svg→kotlin 批量生成（推荐，45 枚手转易错；`svg2compose` 工具亦可，
但产物为 drawable——统一走 ImageVector）。

### 7.4 许可落位

- `assets/licenses/` 三文件（OFL×2 + MIT）。
- `AboutSheet` 增「开源许可」区：三行静态文本（字体 OFL-1.1 两条 + 图标 MIT 一条）——
  纯 UI 文案追加，不动 VM。
- `docs/` 不必放 license 副本（以 assets 为准）。

---

## 8. 像素渲染技法（Compose 实现约定）

| 技法 | 做法 |
|---|---|
| 封面马赛克 | Coil `AsyncImage(model = …, modifier, contentScale = Crop, filterQuality = FilterQuality.None)`；底衬版先 `size(48)` 缩小图再放大 |
| 阶梯切角/描边 | §4.2 `PixelCornerShape` + `Modifier.drawBehind` 画 path；一次实现全局复用 |
| 硬投影 | 容器 `Box`：底层 `Spacer(MatchParentSize).offset(4,4).background(pxShadow, shape)` + 内容层；无 blur |
| 按压落影 | `interactionSource.collectIsPressedAsState()` → `graphicsLayer{translationX/Y=4dp}` + 隐藏影层 |
| 有序抖动 | 4×4 Bayer 阈值矩阵预生成 4×4 Bitmap，`BitmapShader`+`ShaderBrush` 叠在底衬渐变上（可选开关 `PixelEffects.dither=false` 默认关） |
| 扫描线 | `Modifier.pixelScanline`（§5.15）；`drawWithContent` 循环 `drawRect` |
| 分段进度 | `Canvas` 画 `segmentCount` 个 rect；`quantized` 时 `progress = floor(p*n)/n` |
| 块光标 | TextField 增强项（§5.5），系统光标为可接受基线 |
| 闪烁 | `rememberInfiniteTransition` `animateValue(Int, 0,1, tween(530, LinearEasing), RepeatMode.Reverse)` → 离散布尔 |
| 步进旋转 | loader 图标 `animateFloat(0,315, steps…)` 用 `keyframes` 8 帧或 `tween`+`snap()` 手动推进 |

---

## 9. 动效规格

| 场景 | 规格 |
|---|---|
| 屏幕切换 | 默认导航转场；如定制则 `fade(tween(120ms, Linear))`，禁 slide 弹性 |
| 按压 | 瞬切（平移落影 0ms） |
| 光标/徽标闪烁 | 530ms 方波（硬切，无渐变） |
| marquee | 28dp/s 线性、首延迟 1200ms、首尾停顿 2000ms（basicMarquee 内置停顿） |
| 进度条 | 分段按块跳变（quantized）；indeterminate 扫描 1200ms 循环 |
| cover 切换 | 150ms 线性交叉淡化 |
| switch | 80ms 线性位移（4 帧步进感） |
| sheet/dialog | 沿用 ModalBottomSheet 内建（不自定义物理） |
| reduced-motion | 系统 `AccessibilityManager` 动画关时：marquee 停、闪烁改常显 50% 灰、扫描条改静态进度 |
| 禁止 | spring/回弹、阴影羽化、模糊半径动画、缩放弹跳 |

---

## 10. 不可破坏清单（Do-Not-Break）

| # | 项 | 位置/依据 |
|---|---|---|
| D-6 | PlayerScreen 整列 `verticalScroll` 与内边距结构 | `PlayerScreen.kt:284` |
| D-7/8 | Onboarding/Login `imePadding`+`verticalScroll` | `OnboardingScreen.kt:86`、`LoginScreen.kt:77` |
| D-9 | 各 `TopAppBar(windowInsets = WindowInsets())` 置空约定 | 各屏文件 |
| D-10 | 通知→`PendingNavigation`/`NavTrampolineActivity`/`navigate_to` 链路 | `ui/nav/*`、`MainActivity.kt` |
| — | 全部 ViewModel / StateFlow / 仓库 / 下载播放逻辑零改动 | 全局 |
| — | 路由表与 `routeBase()` 显隐判断 | `ui/nav/Routes.kt` |
| — | 通知权限请求时机/文案 | onboarding/settings 现有逻辑 |
| — | 认证门（未登录→login）与登出清态 | App 层 |
| — | 下载语义（Wi-Fi only、token、降档、离线优先） | core/download |
| — | `contentDescription` 全量保留+新增图标必填 | a11y |
| — | ≥48dp 触控 | §5 |
| — | 列表 `key()`、LazyColumn 虚拟化 | 现有实现 |
| — | 长菜单/曲目动作全集与顺序 | TrackMenuSheet 等 |
| — | 离线已下载内容可见可播 | core |
| — | `theme_mode` system/dark/light 三态 | SettingsRepository 调用不动 |
| — | ScreenState loading/error/ready 语义 | `ui/components/ScreenState.kt` |
| — | 空/错误/加载文案 | 现有字符串 |
| — | QueueScreen 拖拽/滑删 + 区段语义 | core QueueManager |
| — | Lyrics 手动滚动暂停跟随 + offset 持久化 | LyricsScreen/VM |
| — | 小屏 legibility（§3.2 字号下限） | 372×428dp 验收 |

---

## 11. 待用户确认的开放项

1. **字体方案**：主推 Fusion Pixel 12px 等宽（需子集化）。备选：比例版
   `fusion-pixel-12px-proportional`（更紧凑）、10px 版（小号字更锐利）、Ark Pixel。
   §7 已锁定 Silkscreen 为拉丁展示字（VT323 备选）。
2. **亮主题优先级**：§2.2 给了一套，若只做深色首发可将亮主题标 P2。
3. **CRT/扫描线默认**：现规格默认开（低透明）且仅叠非文本区；若担心糊字可默认关。
4. **网格/列表切换**：LibraryTab 新增 viewMode 属"新增小交互"（remember 态，不动 VM），
   若严格零新功能可砍。
5. **播放器来源两行标题**：若 `QueueItem` 无来源名则保持单行「正在播放」。

---

## 12. iPod chrome device shell

`ui_chrome=ipod` wraps every route, including onboarding and login, in one
full-bleed device column (`IpodDeviceFrame`). Metrics follow tannerv.com/ipod
(`ipod-classic-js` `e91d2b6`), not a 370 px desktop widget. App-owned LCD
content uses LCD styles (`FontFamily.Default` = tannerv `-apple-system, Segoe UI, Roboto, sans-serif`; no Helvetica). Finish is
`device_color` `silver` | `black`, independent of theme packs.

### Column and compact rule

Usable viewport is measured **after system insets, before device padding**.
Padding is upstream mobile `L16 / T16 / R16 / B0` dp after system insets
(body paint still extends behind system bars). The inner content column is
capped at `450×960` dp.

```
columnW = min(usableW - 32, 450)
columnH = min(usableH - 16, 960)
wheelDiameter = usableW ≤ 300 ? 176 : 220
showWheel = wheelDiameter ≤ usableW && columnH - 260 ≥ wheelDiameter
selectDiameter = 90
lcdHeight = showWheel ? 260 : min(260, columnH)
```

Compact ≡ `!showWheel`, a physical-fit fallback rather than continuous wheel
scaling. The wheel is fixed `220` dp (`176` dp only at viewport width ≤ `300`)
and center is fixed `90` dp; ratios are exactly `90/220` and `90/176`. MIX Flip
inner `332×720` is full (LCD `260`, wheel `220`, center `90`). Fold cover
`372×428` is compact because the fixed wheel cannot fit vertically. Width below
`176` dp also falls back to compact. Non-positive space is no-draw.

Full layout: LCD is a **fixed `260` dp** window (includes `4` dp black bezel,
`8` dp outer corners, `3` dp inner corners), no `weight`. It fades from black
once (`500` ms) when the frame is enabled. Remaining height around the wheel is split equally above and below, matching
upstream `margin: auto`; there is no bottom LCD margin. Compact: no wheel/gaps; LCD stays `260` when it fits, else `columnH`,
centered in the column. MiniPlayer ticker is shown only while compact (or
Pixel); the click wheel replaces it in full iPod mode.

### LCD menus

When `ui_chrome=ipod`, the LCD is hierarchical menus, not a restyle of Pixel
Home. Status bar is **20 dp** (`#FEFFFF` → `#B1B6B9`, bottom border `#7995A3`,
title **13 sp / 700**, cyan play/pause `#3DC4F1` at 12 dp, battery **24×12** with
a **2×4** cap). Menu and settings rows are intrinsic browser rows, measured about **26.67 dp**
(label **14 sp / 700**, browser-normal line height, 4 dp vertical pad). Track/playlist media rows are **48 dp** with a **48 dp** square
cover and a 4 dp gap; subtitle is **12 sp / 400** `#646464`. Android extra
font padding is off so 13/14/16 match the web LCD. Selected row is exactly `rgb(60,184,255)` → `rgb(52,122,181)` (`#3CB8FF` →
`#347AB5`) with no extra selection border. A selected row always shows the
chevron; otherwise the currently-playing row shows the volume marker. Menu
labels ellipsize; selection never enables marquee. In media rows, only the
selected row's title marquees when overflowing (calm iPod clock with `DstIn`
edge fade); unselected titles and all subtitles stay static with ellipsis. Selection reveal is nearest-edge
(`scrollIntoView({block:"nearest"})`), not jump-to-top.
主菜单 / 音乐 / 设置 use fixed independent split layers and a Ken
Burns or settings preview. The menu and preview are each fixed at exactly **50%**
width; layer transitions animate `translationX`/alpha only, never width,
max-width, weight, or fraction, so rows and text do not squash. The menu pane sits **on top** of the preview
with tannerv `box-shadow: 0 0 24px black` (24 dp outward onto the cover, half-plane
0.50 edge alpha), fading smoothly to 0 over the final 25% of hide progress so it
never pops off in one frame. Hiding the split menu
translates it left by its own width over **350 ms** after a **50 ms** delay;
unhiding uses **350 ms** with no delay (both CSS default ease). Cover Flow also
hides the fixed preview independently by translating it right by its own width
and fading it out over **350 ms**. Settings uses the same fixed layer statically
with no hide/show animation. Preview changes are debounced **750 ms** and options
without previews leave the previous preview in place. Ken
Burns is a height-filling square, `right: 0`, overflowing under the menu.
Artwork cycles every **5 s**; outgoing art fades for **2 s** while incoming art
pans `translateX(0 → 10%)` over **20 s** and does not snap back to origin. No 1 dp cover stroke on that square.

Home has three independent view-manager layers rather than one width-morphing
pane: Cover Flow is a full-size bottom layer at z0 with a **300 ms** manager
fade; the fixed half-width split menu is z2; 我的歌单 and 已下载 are opaque
full-width z3 layers sliding horizontally to/from `+100%` over **350 ms**. Exit
content remains composed until its animation finishes, but hidden/exit layers do
not own wheel input. Inside the fixed split half, only 主菜单 ↔ 音乐 use the
horizontal child-stack `AnimatedContent` (**300 ms**): depth Main `0`, Music `1`.
The underlying split page remains Music while Cover Flow/full-screen local pages
are open. Player, playlist songs, and search remain separate full-width routes.
Selecting a song (or 播放 / 随机播放) on an iPod playlist, search, history, or
downloads list starts that queue and navigates to the Player route
(`launchSingleTop`); MENU/Back pops to the list. Cover Flow backside play stays
embedded and does not take the Player route. Pixel list-play still uses MiniPlayer.

**Spec switch (supersession):** the Cover Flow visual spec is now **Classipod**
(`cover_flow_carousel.dart`, `cover_flow_motion.dart`, `album_reflective_art.dart`
from github.com/adeeteya/Classipod), deliberately replacing the tannerv.com/ipod
web geometry documented in the struck-through paragraph at the end of this
section. The wheel-driven functionality, backside flip, and embedded playing
mode are unchanged; only carousel geometry/motion/reflection rendering moved.

Cover Flow covers are dynamic squares: edge `size = min(carouselWidth * 0.34,
carouselHeight / 1.3)`. The reflection strip is `size * 0.25` tall, directly
below the cover with zero gap and **in-bounds** — the measured assembly is
`size x size * 1.25`, vertically centered in the carousel. The visible window is
`|pos| < 4` where `pos = index - page` and `page` is a continuous position
animating to the selected index over **400 ms** with easeOutSine
(`sin(x * pi/2)`). Covers draw farthest-first so the active cover is on top.
Horizontal offset from center is proportional to carousel WIDTH:
`sign(pos) * width * (0.25 * min(d,1) + 0.085 * clamp(d-1, 0, 3))`. Opacity is
`(4 - d).clamp(0, 1)` on the whole assembly, uniform scale is
`1 - 0.22 * min(d,1)`, and rotationY is `clamp(pos, -1, 1) * 0.95 rad`
(±54.431°, sign-mirrored into the established Compose convention). Perspective
matches Flutter's `setEntry(3, 2, 0.35 / sizePx)`: because Android's RenderNode
camera math treats the Compose `cameraDistance` value as inches and multiplies
by 72 into points while positions stay raw pixels, the effective pixel depth is
`72 * cameraDistance` (which is why `DefaultCameraDistance = 8` reproduces the
framework default z = -576 pt camera), so the layer uses
`cameraDistance = sizePx / 25.2` (`= sizePx / (0.35 * 72)`).
Reflections use the shared `IpodReflectedCover` primitive rewritten to the
Classipod strip: a vertically flipped copy of the same artwork visual
mirror-aligned so the cover bottom edge sits at the strip top (the mirror
of the cover's bottom 25%), with a vertical gradient overlay painted ON TOP —
40% active LCD background at the seam to 100% opaque LCD background at the strip
bottom (`#66FFFFFF`→`#FFFFFFFF` on Light LCD, `#66121418`→`#FF121418` on Dark
LCD) — instead of the old offscreen `DstIn` alpha mask. The strip fades in over **300 ms** with Flutter's
easeIn cubic (0.42, 0, 1, 1) when a cover first enters composition. Covers carry
no border. Artwork fit is `ContentScale.Fit` aligned bottom-center so non-square
art is contained without cropping or stretching, stays flush against the bottom
reflection seam, and small covers scale smoothly up with `FilterQuality.Medium`;
the placeholder is hidden once the image has loaded so non-square art never
bleeds a gray backdrop or placeholder icon.
The flipped copy is cover-sized inside a strip-height clip window, so its
measurement violates the incoming height constraint; it is measured and placed
through a custom `Modifier.layout` (exact square constraints, strip-conforming
reported size, explicit top-edge placement) because the framework auto-centers
constraint-violating children regardless of `align` — `requiredSize` +
`align(TopCenter)` rendered the copy half an overflow too high and the strip
mirrored the artwork's upper middle instead of its bottom edge (device-verified
regression, fixed in the reflection-occlusion pass).
Cover Flow and Ken Burns playlist artwork is density-aware: the measured dynamic
cover edge is reported upward once laid out (falling back to the former 128 dp
edge until then), converted to physical px,
scaled by **1.25×** magnification headroom, clamped to **320..1024 px**, and
shared by both surfaces so they hit the same CDN URL/Coil cache key. Large iPod
artwork uses `FilterQuality.Medium` because upstream relies on normal smooth
browser scaling and has no `image-rendering` hint; Pixel mosaic filtering stays
Pixel-only. The small 48 dp media rows keep their fixed 160 px thumbnails,
resolved through the canonical `trackCoverUrls` chain (downloaded `file://`
head, `file_` artifact, `picUrl ?: al.picUrl`, ytimg degradation) — picUrl-only
resolution never displays anything for netease tracks, whose artwork lives
exclusively in `al.picUrl`. The Ken Burns recent-track preview branches use
the same chain.
The caption (Browse mode only) sits centered directly beneath the assembly: playlist name in bold
black **16 sp / 700** over the count in smaller regular **14 sp / 400**.

Superseded tannerv record (kept for history, no longer implemented): covers were
fixed **128 dp** squares; inactive covers used `scale(1.1)`,
`translateZ(-65px)` equivalence, `rotateY(±70°)`; camera distance `500/128x`
cover width; active transform `translate3d(midpoint.x - 60px, 4px, 20px)`;
inactive x `midpoint - 46 + offset*48` plus `-48`/`+24`; window ±14; reflections
were full-height out-of-bounds replicas masked in unflipped coordinates through
an offscreen `DstIn` layer (transparent at 0/70%, ending `rgba(240,240,240,0.2)`),
with fractional alpha applied only inside exact-bounds leaf layers because
ancestor offscreen buffers clipped the out-of-bounds replica.

Menu tree (Chinese labels, display order):

- 主菜单: 音乐 | 设置 | 随机播放 | 正在播放
- 音乐: Cover Flow | 我的歌单 | 已下载 | 播放历史 | 本机下载 | 搜索

Wheel rotate emits raw direction plus upstream velocity through the frame owner
pipeline. Row/list selection owners convert `>=0/6/10/14` ticks/s to
`1/3/5/8` row skips on long lists (`> 8` items) while clamping short menus
(`<= 8` items) to `±1` via `ipodMenuStepDelta` so casual flicks never overshoot;
Cover Flow consumes one raw tick as exactly one album and scrub consumes raw
direction as one second. Center activates the selected row and center long press
is a first-class owner action (playlist, search results, history, and downloads
tracks long-press to `下载`/`删除已下载` or task options). MENU unwinds a local
child page then pops the route; long MENU (≥ **500 ms**) returns to 主菜单 only
outside login/onboarding when the normal auth/session gate allows Home, and does
not also tap. IME and dialog overlays keep the wheel owner registered: center
and rotate no-op while the overlay owns input; MENU/Back dismisses the overlay.
Search LCD tap still activates a suggestion or hot keyword while IME is up.
Menu and settings rows lock uniformly to `IpodMenuRowHeight` (`26.67 dp`) so
selection never jumps row height; non-selectable LCD section headers (`18 dp`)
separate groups in history, search hot keywords, queue, and settings About.
Settings root keeps a 50/50 split with 7 concise category rows (`服务器` / `账号` /
`播放` / `下载` / `外观` / `清除缓存` / `关于`) and immediate right-pane previews;
category sub-pages, full-width `ChoicePage`s (with an independent `✓` on the
saved option, returning to their parent category), and the native LCD `关于` page
slide horizontally over 100% LCD width. Queue in iPod chrome uses `IpodStatusBar`
and Click Wheel selection/activation across sections. Home local pages live in
one saveable frame holder; long MENU writes 主菜单 synchronously. Compact omits
the wheel and keeps tap, Back, and selection visuals. Pixel chrome is unchanged.
已下载 is a `26.67 dp` 导入 row (with a divider) plus 48 dp media rows bound to
the highlight; center opens a left-aligned options child (打开/刷新/下载/删除).
本机下载 in-flight rows open 暂停/继续/取消.

### Body, wheel, Now Playing

The outer surround is black. The body is a full-bleed phone column
(no desktop reflect, no descend animation). Silver body `#E3E3E3` → `#D6D6D6`;
black body `#7D7C7D` → `#1E1E1E`, with eased stops so a tall phone column
reads as a lit metal face. An inset vignette is CSS `inset 0 0 2.4em #555`
(black chrome: black): gaussian half-plane, edge α ≈ 0.5 (σ = blur/2), not
an opaque linear frame. `noiseAlpha` is `0` (the vendored bitmap is not drawn).
Body and center-wheel inset-shadow approximations are not retuned speculatively;
changes require matched Android+iOS screenshot profiles.

The click wheel is one fixed circular `220` dp surface (`176` dp below the width breakpoint) filled with
`chrome.wheel` and a `1` dp `controlBorder` (`#B9B9B9` silver / `#1A1A1A`
black). Glyphs are tannerv SVG `ImageVector`s at fixed upstream size, inset `12` dp: MENU CSS box `45×17` (not text; SVG viewBox `61×17`
with `meet` so letterforms keep their path proportion), Rewind and Fast Forward
`25×16` (viewBox `33×16`), PlayPause `27×15` (viewBox `39×18`) with the triangle
**and** both pause bars in every playback state. Icon color is `#AFAFAF` silver /
`#FFFFFF` black. The center disc is fixed `90` dp and centered in both wheel sizes with an inset shadow (`rgb(191,191,191)` silver,
`rgb(50,50,50)` black) on center `#FFFFFF` / `#7D7C7D`. One pointer owns the wheel root (rotation may begin anywhere, including center
or glyph areas): touch steps at **23°**, other pointers at **15°**. Angle deltas use exact shortest-arc circular normalization in `(-180°, 180°]` (`wheelNormalizedAngleDelta`) fed into a continuous angular accumulator (`WheelAngleAccumulator`) that preserves remainder across ticks and emits multi-tick bursts on brisk spins without direction inversion; a center dead-zone guard (`< 0.45 × centerRadius`, `wheelInAngleDeadZone`) prevents polar-singularity micro-jitters from firing phantom rotation ticks or swallowing center taps. Edge clicks
use padded rectangular glyph hitboxes (MENU about `69×41`, skip `49×40`,
play/pause `51×39`), not ring sectors. Pan click thresholds are `5 px` non-touch
/ `15 px` touch; a rotating gesture suppresses the up-click for **50 ms**.
Velocity is `(15*old + 1000/msSinceLastTick)/16`, reset on direction reversal
or gaps over **250 ms**. No hold-seek and no `positionMs` on the wheel.

iPod Now Playing is artwork-left / metadata-right. Artwork **max edge** is still
**up to 128 dp** / `ipodNowPlayingCoverSize`, capped on compact LCDs so the
in-bounds square-worst-case cover × 1.25 reflection assembly keeps **10 dp** of
vertical breathing room at both edges of the 70% row
(`cover = min(128dp, (rowHeight - 20dp)/1.25)`, measured via
`BoxWithConstraints`, clamped at zero). The painted NP surface matches the
decoded artwork aspect, contained in that max edge (landscape uses full width,
portrait uses full height; aspect clamped to `[1/3, 3]`). Non-square art is
contained, never cropped, never stretched. Cover Flow Browse remains square cards with
`ContentScale.Fit` bottom-center (placeholder hidden once loaded), while Cover Flow
embedded Playing caps the max cover edge via `coverFlowPlayingCoverSize` (preserving
`10 dp` symmetric vertical padding inside the 70% metadata row), centers the assembly
on that row (`coverFlowPlayingOffsetY`), fits the playing track's decoded aspect inside
that capped edge, and keeps its 25% reflection clear of the 30% control lane under
`+35°` perspective projection. The margin is symmetric, so the
artwork/metadata center line is unchanged while the cover edge shrinks; this
also keeps the rotateY perspective-projected visible edge clear of the header
divider and control-lane boundary. Rotation is `rotationY = 35°` with camera
perspective at the tannerv metadata depth ratio **1000 px camera for a 128 px cover = 7.8125×**
the **max artwork edge** (not the assembly including the strip): because the
effective pixel depth is `72 × cameraDistance`
(see the Cover Flow derivation), the density-invariant value is
`cameraDistance = maxEdgePx × 7.8125 / 72` — the retired `8 × density` produced a
fixed `(72×8×density)/(128×density) = 4.5×` depth ratio (shallower than the
upstream intent) that never scaled with the actual artwork size. No border (Classipod cover
borders are width 0), and the same shared Classipod strip-reflection primitive —
strip height is **25% of the painted height** in place of upstream's fixed 50 px
(`ipod_default_cover` if missing). Its candidate URLs already use the
density-aware `coverRequestPx` display-pixel policy (320..1600 px clamp), and it
also renders with `FilterQuality.Medium` for browser-like smooth scaling rather
than Pixel's deliberate mosaic. Title is **14.72 sp / 600** (`0.92rem`); artist/album are **12 sp / 600** (`0.75rem`)
secondary. Only the song title marquees when overflowing on a calm iPod Classic
clock (**22 dp/s**, **1.5 s** initial delay, **3 s** repeat pause, **36 dp**
spacing) with a soft horizontal `DstIn` alpha edge-fade mask (**6 dp** left
feather at `0.45→1.0` alpha, **16 dp** right fade to transparent) applied only
when the measured single-line text exceeds its container; short titles stay
static with zero offscreen layer overhead, and reduced-motion falls back to
ellipsis. Artist and album stay static single-line with ellipsis. Status-bar
titles, Cover Flow browse/backside titles, and MiniPlayer titles share the same
feathered title marquee (subtitles stay static with ellipsis); media lists
enable title marquee only on the selected row, keeping unselected rows and
subtitles static. Menu labels still ellipsize; selection never enables marquee. Each metadata line
is one line (no 2-line clamp). The 70% metadata row stays non-scrolling.
Settings preview is **16/14 sp / 500** over `#B1B5C0` → `#686E7A`. The page is
fixed/non-scrolling in a 70%/30% metadata/controls split. Its control lane is
two horizontal sliding layers that stay composed through `300 ms` CSS-ease
transitions: the **progress lane** (shared by normal playback and scrub mode,
sitting in place at `0%` for both and exiting left `-110%` only when volume is
active) and the **volume lane** (entering from and exiting to `+110%`). Progress
is a uniform `40 dp / flexible / 40 dp` elapsed/bar/negative-remaining row,
`16 dp` high, so timestamps never jump width or clip into the bar when toggling
scrub. MeowSync progress and volume bars remain thumb- and diamond-free
(product deviation from tannerv): normal and scrub both keep the glossy blue
fill + track + gloss overlay, and entering scrub morphs in place with a crisp
`1.5 dp` WCAG AA accent border (`#347AB5` Light / `#3CB8FF` Dark via
`ipodScrubAccentColor`), a `2 dp` vertical leading-edge highlight hairline drawn
strictly inside bar bounds, bold accent-tinted elapsed/remaining labels, and a
centered `"拖动进度"` caption (`11 sp / 600`, `150 ms` fade) `2 dp` above the
stationary bar. The glossy fill width animates on the upstream
`transition: width 0.1s` clock. Scrub interaction uses center click to toggle
scrub mode (two states only — no rating/artwork step), auto-exits after `4 s` of
inactivity (`IPOD_SCRUB_IDLE_TIMEOUT_MS`, refreshed by wheel rotation including
boundary ticks and touch-drag completion, paused during active touch drag, and
flushing any pending seek), and `MENU` exits scrub (flushing pending seek)
before popping Now Playing or unwinding Cover Flow Playing. Wheel scrub steps
exactly one second per raw wheel tick clamped `[0, duration]`, boundary ticks at
the clamp keep scrub alive without re-arming the commit, and the seek commits on
a `300 ms` trailing debounce (`leading: false`) while playback keeps running.
Label columns are layout slots only:
upstream CSS never clips them (no `overflow: hidden`), so wide digit combos
like `−3:23` overflow the column visually — replicated with single-line
`softWrap = false` text inside the fixed-width slot, start/end-aligned so the
overflow extends inward exactly like the grid cells. The scrubber position mirrors live
playback whenever no commit is in flight — even while scrub mode stays engaged
(upstream `isActive` semantics: cleared only after `await seekToTime`
resolves) — so continued rotation after a committed seek increments from the
advancing playback position; because our seek is fire-and-forget with a polled
position, the mirror instead holds at the commit target until the owned
position converges within `1.5 s` (`ipodScrubMirrorMs`). Scrubbing disables
and hides volume; exiting scrub re-enables it without resurrecting the lane.
Touch drag operates on the same in-place progress lane: finger down on the
progress bar enters scrub preview in place without any lane slide (`draggingLane`
pins `ipodVisibleControlLane`); horizontal drag moves the position linearly with
the exact bar width (`ipodBarFraction`/`ipodBarDragPositionMs`, clamped at
both edges) with the fill animation bypassed so the fill tracks 1:1; release
commits the seek immediately with no debounce, cancel commits nothing. The
gesture is self-contained: a drag that itself entered scrub mode exits it on
release, while a drag inside an already wheel-scrubbing session leaves scrub
engaged (refreshing the `4 s` idle timer). Wheel rotation and center presses
during a drag are ignored — the finger owns the scrub position (documented
arbitration) — and a starting drag cancels any pending wheel trailing commit. Non-scrub,
non-actions rotation is volume ownership. It uses normalized player-media
volume (never hardware stream volume), default/persisted `0.5`, and exactly
`±0.04` per raw tick: forward clamps at `1`, backward clamps at wheel floor
`0.01`, and velocity never multiplies a step. Even boundary rotations reveal
the transient volume lane; it hides exactly `3 s` after the latest interaction.
The volume row is mute icon / flexible glossy bar / full icon, `16 dp` high and
thumb-free. Center long press opens an iPod-native 选项 child exposing 队列 / 歌词 / 下载 / 更多 / 倍速 /
音质 in a scrollable `LazyColumn` of left-aligned `IpodSettingsRow`s showing live
speed/quality/download status and chevrons. That child temporarily replaces the
page while open, steps 1-by-1 via `ipodMenuStepDelta`, center activates, and
MENU/Back unwinds it before the route;
product sheets opened from it own input, so wheel center/rotate are gated and
MENU/Back dismisses the top sheet first. Tapping the Now Playing album cover
flushes any active scrub and opens Lyrics directly (long-pressing the cover or
metadata row still opens 选项; Pixel Now Playing likewise opens Lyrics on cover
tap). The default page remains fixed/non-scrolling
in the 70%/30% split with no action rows or transport buttons. Pixel artwork is unchanged.


### Cover Flow flip, backside data, and embedded playing

Cover Flow has one saveable page state machine: active cover index, selected playlist id,
embedded-playing boolean, and backside row index. Browse wheel ownership consumes raw direction as
exactly one album (velocity never multiplies carousel travel). Center on the active cover selects it
into Backside and does not open the playlist-detail route. Backside blocks carousel movement and its
rows are ordinary list rows, so row movement uses the shared `wheelSelectionDelta` velocity ladder.
Center on a valid row asks `HomeViewModel` for `controller.playQueue`; only an accepted command enters
embedded Playing. Empty or unavailable playlist data shows the in-card fallback row, whose center opens
the existing full playlist route. MENU exits embedded scrub first (flushing any
pending seek), then unwinds Playing → Backside → Browse → Music, and the
physical BackHandler uses the same path. One `IpodRawMenuTarget` owns the entire Cover Flow page and
branches internally; carousel, backside, and embedded controls never register nested owners.

Backside data stays behind `feature/home/CoverFlowBacksideLoader.kt`. The loader observes only the
selected raw `synced_playlist` id through `PlaylistCacheRepository`, expands embedded documents through
`PlaylistDoc` (removed/added/override/order semantics unchanged), and uses the extracted shared
`feature/playlist/NeteasePlaylistTracks.kt` fetcher for stripped numeric Netease playlists: authoritative
`trackIds` order, `song_detail` batches of at most 500, malformed non-empty `trackIds` as an error,
`playlist_track_all` paging at 500/page with the 20,000-track cap. Results merge back through
`PlaylistDoc`. There is no browse-time prefetch; a tiny insertion-ordered in-memory map capped at eight
entries is keyed by playlist id + `updatedAt` + the exact raw document string (a 32-bit hash is not an
identity — colliding documents at one `updatedAt` would alias). Selection changes use `flatMapLatest`
cancellation, so superseded fetches cannot publish stale rows. `PlaylistViewModel` uses the same extracted
Netease fetcher rather than a divergent copy.

Compose has no CSS `preserve-3d`/backface model, so the flip is explicit: browse active rotation is `0°`;
selected active rotation is `-180°`; playing active rotation is `+35°` with the cover's left edge at
x `midpoint / 9`. These mode-driven corrections compose over the pure pos-driven Classipod
browse geometry: rotationY values about one axis add, and modes lock carousel scrolling so they only ever
engage at `pos == 0` where the browse terms are identity. The selected card's backface target carries the
proportional `translateY(25%)` term (`25%` of the dynamic cover edge — the tannerv `4 dp` lift is gone with
the spec switch because Classipod vertically centers every cover identically). Backside uses explicit
front-alpha `0` plus a counter-rotated
`+180°` panel, fade+scale in `500 ms` and out `300 ms`; reflection is hidden only in Backside
(the strip keeps occupying its in-bounds height so layouts never jump) and remains visible in
Browse and embedded Playing, where the active card caps its max edge via
`coverFlowPlayingCoverSize` (`10 dp` symmetric vertical breathing room inside the 70% metadata
row), aligns vertically to that row (`coverFlowPlayingOffsetY`), and fits the playing track's
decoded aspect ratio via `ipodFitCoverInMax` so the `+35°` projected cover + 25% reflection
never overlaps the 30% control lane. Embedded Now Playing title marquee activates only while
`mode == CoverFlowMode.Playing` (never hidden behind Backside). Non-active cards
fade out in Playing. The panel is meowsync's own feature with no Classipod spec and is sized
from the CAROUSEL, not the cover: width `0.85 × carouselWidth`, height `0.85 × carouselHeight` —
the retired cover-proportional geometry (`2x`/`1.66x` art, `256×212.48 dp` at 128 dp art) fit only
~4 rows at the dynamic ~102 dp cover sizes and clipped them at the panel bottom on device. The panel
keeps `1 dp #D3D3D3` border, white/LCD body,
`#6585AD → #789AB3` header and `#6D87A3` bottom border. Product data has no playlist artist, so the header
is playlist title plus `n 首`.
The panel size is real measured layout via `requiredSize` inside an overlay box exactly matching the cover
square (ordinary `size` is coerced back to the cover constraints); constraint auto-centering centers the
panel symmetrically on that square in both axes, so no manual offset correction exists. Compose hit testing
recurses into
overflow children whenever no ancestor clips — the
card layer is unclipped and the fade+scale enter/exit adds no clip — so backside rows are hit-testable at
their rendered positions through both counter-rotating layers. Sibling stacking keeps the established
z-order: carousel albums above embedded Now Playing above caption; the caption is a browse-mode element
visible ONLY in Browse — in Backside the flipped panel owns the visual focus (the caption bled through
beneath the panel bottom edge on device) and in Playing the embedded Now Playing panel replaces it.
Embedded controls are wheel-owned (no touch targets), so the
album-on-top stacking blocks no input. Browse geometry (offset/scale/rotation/opacity) is a pure function
of the continuous page position animating on the 400 ms easeOutSine clock, so no per-property tweens are
needed for carousel motion; mode corrections still animate on the 500/300 ms flip clock. Backside track
rows key by per-id occurrence (`"<ordinal>:<id>"`), which is
collision-free even when one playlist lists the same song twice. When a sync reorder keeps the selected
playlist alive, `activeIndex` follows `playlistIds.indexOf(selectedPlaylistId)` so the flipped/playing
cover never flips the wrong playlist. Natural queue-end completion unwinds Playing → Backside (upstream
`onHide` on `completed`): the trigger is the rising edge into a non-failure `STATE_ENDED` — repeat modes
never reach ENDED, mid-queue transitions stay READY/BUFFERING, and iOS failure-derived ENDED
(`endedIsFailure`, mirrored into `PlaybackUiState`) is an error surface, not completion.
Embedded Playing keeps the active card visible as artwork — but painted with the PLAYING TRACK's own
cover resolved through the canonical `trackCoverUrls` chain (downloaded `file://` head, `file_` server
artifact, `picUrl ?: al.picUrl`, ytimg degradation), resolution-matched to the same density-aware
large-cover policy. This is a deliberate product deviation from Classipod's album-centric spec driven
by user feedback: playback surfaces show per-track artwork, so the surface follows the actual song and
crossfades as tracks advance. Browse/Backside keep the playlist cover; empty track chains fall back to
the playlist cover rather than the placeholder (`coverFlowArtworkUrls`). It hides the duplicate artwork slot while
preserving the 70/30 Now Playing layout, changes the LCD title to 正在播放, and reuses
`ui/ipod/IpodNowPlayingControls.kt`: center toggles scrub, scrub is exactly one second per raw tick with
300 ms trailing seek, otherwise volume is exactly ±0.04 per raw tick with the 3 s serial timeout. Tapping the
active playing cover flushes any pending scrub and opens the Lyrics page directly (MENU/Back returns to
Cover Flow Playing via the saved page and Cover Flow selection state). Global
wheel play/pause/previous/next remains owned by `AppScaffold` and is not duplicated.

### iPod-native lyrics page

Under `UiChrome.Ipod` the lyrics route renders `feature/player/IpodLyricsPage.kt` instead of the
Pixel `LyricsScreen`; the branch happens at the top of `LyricsScreen` so Pixel scaffold/top/bottom
chrome can never leak into the LCD. The page is a full-LCD surface: `IpodStatusBar` titled with the
track name (content-scoped dynamic titles are the established playlist-screen convention; falls
back to `歌词` while the track is unknown) over the standard header gradient and border, then one
of four mutually exclusive content bodies selected by the pure `ipodLyricsContentKind` state machine
(Loading / Empty / Plain / Synced; hot reloads with previous lines still present never flash the
loader). Data comes from the shared `LyricsViewModel` verbatim — same repositories, display-mode
stripping, offset persistence, and owner-stamped line-click seek (`lyricLineClick` bound to the
composition-frame state snapshot per R7-01, row keys owner-stamped per R6-02); the LCD is
touch-capable, so tapping a synced line seeks exactly as on the Pixel screen. The iPod page adds
no data layer of its own.

Synced lyrics reuse the `LyricsScrollEngine` math unchanged: edge-padding
`LazyColumn`, `centerScrollOffset`/`centerError` centering, 8 px correction threshold, at most two
settle passes, and plain-text-safe `currentLyricIndex` driven by the owner-paired
`pairedLyricPosition` sample. The active line renders in the iPod selection gradient brush at `16 sp / Bold`
(never shrinking below inactive lines, which use `14 sp / Normal` secondary text); Non-synced lyrics render as a static wheel-scrollable
plain list with no follow logic; loading and empty states are centered LCD-typography text.

The wheel contract is LCD-native: one frame-scoped `IpodMenuTarget` owns the page, so rotation
arrives already velocity-expanded through `wheelSelectionDelta` like any row-selection menu, and
each expanded step scrolls `IPOD_LYRIC_WHEEL_STEP_DP` (`40 dp`, roughly one lyric row) — fast
flicks travel further, matching menu feel. While synced, any rotation arms the same 4 s
follow-suppression window the Pixel screen uses (`ipodLyricFollowSuppressed` pure predicate), and
touch drags arm it too, measured from scroll end. When the window lapses naturally a deadline
effect re-triggers centering even if `currentLine` has not moved (long lines, instrumental
breaks). While synced, center press re-engages follow immediately by zeroing the window and
snapping back to the active line — there is no tap-to-seek on the click wheel, so re-arming
follow is center's only lyric-local meaning; in plain/loading/empty bodies it is a no-op.
MENU unwinds through `localBack` first (nothing page-local to consume) and then pops
the route; the physical BackHandler shares that path. The programmatic-scroll flag carries the
Pixel engine's generation-token guard so a cancelled centering pass cannot clear the flag out
from under its successor and misclassify the ongoing animation as a user gesture.

Notices: `docs/THIRD_PARTY_IPODJS.md` (MIT, Tanner Villarete, `e91d2b6`) and
`docs/THIRD_PARTY_CLASSIPOD.md` (noise + default cover). Helvetica is not
bundled; LCD type is `FontFamily.Default` (tannerv system UI stack).

