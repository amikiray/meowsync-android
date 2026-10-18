# 规格：主题包视觉修复 v7 —— nav_bg 真九点分段渲染 + 整列带容器 —— 候选稿 B

状态：实施规格（候选稿 B）。输入权威 = `.devin/specs/themepack-visual-v7-audit.md`
（MIX Flip 1080×2340、density≈2.63；qq10006048 / qq10006190 实测）。与 v6 及更早
批次冲突处以本文为裁决。全部改动在 commonMain，iOS 零接线跟随。

基线：HEAD `71f7d2d`（v6 已落地：`fillBounds` 模式存在、nav_bg 已收敛 TabBar 带
容器）。本规格已将该资产实件 npTc 字节级复核（见 §0）。

**锚点约定**：落点以「文件 + 符号/注释锚 + 唯一性引文」定位；不预测行号。

**沿用纪律**（v4/v5/v6 教训，本批硬性约束）：
- 禁用 `Modifier.paint`；装饰绘制只走 `clip` / `clipToBounds().drawBehind` /
  `drawWithContent`。
- 所有皮肤资产消费恒 `AsyncImagePainter.State.Success` 门控；路径存在 ≠ 激活。
- nav_bg 订阅门控保持 `wantDeltaChrome.first` 暖缓存；`appliedDeltaChrome`
  动画/可见性语义不动。
- 非 TabBar 路由底槽恒透明零 nav_bg；sheet 路由（player/queue/lyrics/onboarding/
  login）整槽隐藏；`isBottomBarEmpty` 函数本体保留（AppScaffoldLogicTest 直接断言）。
- 触控目标 ≥48dp；Role/contentDescription 不丢；commonMain 不引 Android-only API。
- 九点解析必须纯 Kotlin/平台无关（commonTest 可跑），不依赖 Android
  `NinePatch`/`Bitmap.ninePatchChunk`（CMP commonMain 无此 API）。

---

## 0. 审计复核与补充取证（实现前必读）

规格工程师已对本机样本包 `10006048.zip`/`10006190.zip` 的 npTc 块逐字节复核，
审计结论全部成立，并有两条**审计未载/与审计表述不符的实测事实**必须进入本规格：

| # | 条目 | 实测值（两份包一致/分别注明） |
|---|---|---|
| 0-1 | `skin_minibar_bg.9.png`（=nav_bg 胜出件）IHDR | 750×253（6048、6190 同） |
| 0-2 | 其 npTc | numX=2 numY=2 numColors=2；**xDivs=[0,750]、yDivs=[251,253]**；pad=(L0,R0,T251,B0)；colors=[0x1,0x1]；块内偏移 xDivsOff=32/yDivsOff=40/colorsOff=48 |
| 0-3 | `navigation_bg.9.png`（链尾） | 750×140 全透明；xDivs=[748,750]、yDivs=[138,140]；numColors=4 |
| 0-4 | `skin_mini_player_bg.9.png`（胶囊） | 642×90；xDivs=[0,2]、yDivs=[0,90]；padRight=640；colors=[0xFFFFE2F0,0x1] |
| 0-5 | npTc 端序（与审计一致，规格句见 P-0） | wasDeserialized/counts=u8；**xDivsOffset/yDivsOffset/colorsOffset = u32 LE**；**padding 四元 + divs 数组 + colors 数组 = i32/u32 BE** |
| 0-6 | **审计未载**：三件 `.9.png` 均为 **aapt 编译成品**——位图引导环已剥除，divs 覆盖**全位图坐标**（xDivs 尾值 750 == 图宽即证；若带 1px 边框则内容宽 748 与 divs 750 矛盾） | → 现有「`.9.png` → 内容框内缩 1px 剥引导环」启发式对 QQ 成品件不适用（实际吃掉了 1px 真内容）；九点路径**不得**再套 1px 内缩（P-3） |
| 0-7 | **与审计表述不符**：审计称 padding「≈ 全 margin，无内容盒语义」——实测 paddingTop=251 / paddingRight=640 为非零值（QQ 内容盒语义残留）。本管线**不消费 padding**（背景绘制无内容盒），差异无影响，仅纠正记录 | — |

设计语义复核结论（与审计一致，规格以此为锚）：
- xDivs 全幅 → 横向恒拉伸铺满；yDivs 仅末 2 行 → **顶冠 251px 固定自然高、
  底缘 2px 源行拉伸吸收全部剩余高**。QQ 原生观感 = 蕾丝冠顶锚定 + 粉底灌底。
- 自然尺寸 = 源 px ×（屏 density ÷ 资产密度）。资产出自 `res/drawable-xhdpi`
  → densityScale=2.0；MIX Flip（2.63）下顶冠 = 251×(2.63/2.0) ≈ **330.2px**。
  整列底栏（MiniPlayer 槽 182 + TabBar 189 + 手势垫 52）≈ 423px：冠占顶 330px，
  底缘 93px 由拉伸行填粉——恰为「迷你条+底栏合带」QQ 原意。
- 无 MiniPlayer（空队列）时列 = TabBar+垫 = 241px < 330px：冠顶锚定、
  底缘拉伸段收缩为 0、冠下端超界被 clip——裁掉的是 251 行区下段的粉底渐层
  （蕾丝实纹集中在顶 ~40% ≈ 101 源 px），**蕾丝零腰斩零压缩**。

---

## 1. 缺陷→修复对照

| # | 缺陷（用户原话：蕾丝花边被压缩、没铺满底栏） | 修复决策 | 落点域 |
|---|---|---|---|
| 1 | nav_bg 双轴独立拉伸（sx≈1.44/sy≈0.96）→ 蕾丝纵向压扁 | 新增真九点分段渲染：npTc divs 分片、`drawImage` 逐段绘制，固定段按 `densityScale` 折算自然尺寸零压缩、拉伸段吸收余量 | N / R |
| 2 | nav_bg 仅铺 TabBar 带（241px），胶囊区透壁纸、胶囊底-带顶间 ~20px 壁纸缝 | 带容器几何改**整列**（MiniPlayer 槽 + TabBar + 手势垫）：内层 Column 承载 nav_bg 绘制，胶囊浮于粉底带内（QQ 原生） | B |
| 3 | 九点拉伸区无数据来源（v6 仅按 `.9.png` 后缀剥 1px 环） | npTc 导入期解析 → manifest `decorNinePatch` 持久化 → load 期对存量包覆盖式补齐；密度限定值随解析期 entry 路径记录 | N / S / T |

---

## 2. 开放点裁决

### a) npTc 解析落点 → **导入期解析 + manifest 持久化 + load 期覆盖补齐（混合）**

- **方案**：`ThemePackParser` 发射环在 decor 字节已在内存时同步解析 npTc（零
  额外 IO），产物挂 `ThemePackDecorAsset.ninePatch` 并物化进
  `ThemePackManifest.decorNinePatch`（新字段，Map；`JsonUtil.json`
  `ignoreUnknownKeys=true` + `encodeDefaults=false` → 新旧 reader 双向兼容，
  空图不落键）。`ThemePackStore.load()` 对「decor 含 `.9.png` 但 manifest 缺
  meta」的存量包读落盘件补解析并 best-effort 原子回写（复用 mig 暂存件
  +`atomicMove` 模式）。
- **理由**：(i) 导入期解析是零成本点——字节在手、密度限定词（entry 路径
  `drawable-xhdpi`）尚未丢失，**这是密度信息的唯一存续点**；(ii) 纯导入期方案
  不覆盖已装机包——用户的 qq10006190 已在设备上，无补齐则本次修复对其不生效；
  (iii) manifest 物化让 `load()` 稳态零解析 IO（D3 快照语义延续）。
- **落选**：绘制期读存储文件头——组合期同步文件 IO 违反本仓 UI 层纪律（装饰
  一律 coil 异步链），且密度限定词此时已不可考；「仅导入期无补齐」——存量包
  永久走回落路径，修复目标落空。

### b) 分段渲染实现 → **`AsyncImagePainter.State.Success.painter` → `BitmapPainter.image` 切片 + `drawImage` 逐段**

- **方案**：`State.Success.painter` 在 coil3 3.2.0 下对位图结果恒为
  `androidx.compose.ui.graphics.painter.BitmapPainter`（coil `Image.asPainter()`
  对 `BitmapImage` 的 actual 实现，Android/iOS 同型——已核 coil 源）。
  `.image` 得 `ImageBitmap`，逐段 `DrawScope.drawImage(image, srcOffset,
  srcSize, dstOffset, dstSize)` 绘制（commonMain 全可用，filterQuality 用
  `DefaultFilterQuality` 默认档=Low，与 Painter 默认同档）。
- **位图尺寸≠源尺寸的防御**：coil 可能按约束 inSample 抽样——divs 按
  `bmp.width/spec.srcWidth`、`bmp.height/spec.srcHeight` 双轴重标定（非 1:1
  时等比缩放 divs 坐标仍语义正确）。
- **回落**：painter 非 Success / 非 BitmapPainter / spec==null / spec 校验失败
  → `drawDecorCover(fillBounds=true)`（v6 已验证观感，见 P-3）。
- **落选**：反射/Android `NinePatch` API——commonMain 不可用、iOS 断链；
  「重组期取 ImageBitmap 传参」——把 Success 提取逻辑散到调用点，painter
  链门控形状变形，不如在 draw 闭包内 `painter.state.value` 就地解析干净。

### c) 带容器几何 → **内层 Column（MiniPlayer 槽+TabBar+手势垫）整列重画**

- **方案**：`AnimatedVisibility(!sheetActive)` 内容 lambda 的内层 `Column`
  承载 `paintDecorNinePatch`；TabBar 带容器退回「navBg==null → pxSurface」
  纯底色兜底。MiniPlayer 槽在上、冠顶即整列顶——胶囊浮于粉底带内。
- **几何封闭性**（两退化形态均自动正确，无分支几何代码）：
  - 无当前曲：MiniPlayer 槽高 0 → 列 = TabBar+垫 241px，冠顶锚定满铺，
    溢出段 clip（§0 量化）；
  - 差量 chrome 过渡：列高随 expandVertically 逐帧变，固定段恒自然高、
    拉伸段逐帧吸收——冠不抖不缩；
  - Expanded/NavRail：`wantDeltaChrome.first=false` → `navBg==null` →
    整列恒透明，零 nav_bg（v6 裁定不动）。
- **落选**：「TabBar 带保持 + MiniPlayer 槽区另绘延伸」——同一 painter 两段
  绘制需手工对齐分段边界，几何协调点×2，且胶囊区与带区的分段缝在空曲/有曲
  翻转时跳变；整列单绘一次到位、无任何接缝面。

### d) `fillBounds` 参数去留 → **保留**

- 成为 `paintDecorNinePatch` 的唯一回落路径（spec 缺失/校验失败/非位图
  painter 时 = v6 观感兜底），也是非 npTc 资产（如 `skin_common_tab_img`
  平 png 链尾）的最优铺满策略。参数签名与现有两调用点（胶囊 CenterEnd、
  nav_bg 旧挂点）不冲突——nav_bg 挂点本批迁走，胶囊仍不传（false）。
- **落选**：移除——回落将退化为 Cover（横裁蕾丝节奏）或 fitWidth（带顶
  露缝），比 v6 现状更差。

### e) `MiniPlayerSlot.navBgActive` 透出语义 → **零改动**

- 槽内「capsule 缺席但 nav_bg 激活 → 不画 pxSurface/顶光」语义原样保留：
  透出物由「壳层 main_bg 壁纸」自然变为「列底 nav_bg 带」（胶囊浮粉带，
  正是本批目标观感）；非 TabBar 路由列底恒透明（navBg==null）→ 透出
  main_bg——v6 语义逐值保持。该订阅仅作透明门控、不牵几何。
- **落选**：槽侧加路由门控/槽内自绘——徒增订阅面，透出语义已由「下层画
  什么就透什么」自然收敛。

---

## 3. 跨域契约 `[canonical]`

### P-0 npTc 块格式与校验规则 [canonical]

PNG 结构：`8B 签名` + 块序列 `[len u32BE][type 4B][data][crc u32BE]`。
`npTc`（type 字节序列 `6E 70 54 63`）data 布局（自 data 起点，已两包实件
逐字节核验）：

| 偏移 | 字段 | 类型/端序 |
|---|---|---|
| 0 | wasDeserialized | u8（文件内恒 0） |
| 1 | numXDivs | u8 |
| 2 | numYDivs | u8 |
| 3 | numColors | u8 |
| 4 | xDivsOffset | u32 **LE** |
| 8 | yDivsOffset | u32 **LE** |
| 12 | paddingLeft / paddingRight / paddingTop / paddingBottom | i32 **BE** ×4 |
| 28 | colorsOffset | u32 **LE** |
| 32 | xDivs | numXDivs × u32 **BE** |
| 32+4·numX | yDivs | numYDivs × u32 **BE** |
| 40+4·(numX+numY) | colors | numColors × u32 **BE** |

校验（任一失败 → 返回 null，资产照常发射、渲染回落，**不影响导入成败**）：
1. PNG 签名 8B 前缀匹配；IHDR 为首块，取其 w/h 为 `srcWidth/srcHeight`；
2. `npTc` 块 `len ≥ 32+4·(numX+numY+numColors)`；`xDivsOffset==32`、
   `yDivsOffset==32+4·numX`、`colorsOffset==32+4·(numX+numY)`（头定长结构
   自洽闸——端序读错的损坏件在此被拦）；
3. `numX`/`numY` 均 **偶数且 ≥2**；divs 序列**严格递增**、每项 ∈ `[0, srcDim]`；
4. padding/colors 读取但不消费（padding 为 QQ 内容盒残留，非绘制输入）。

### P-1 数据模型与 manifest 键 [canonical]

```kotlin
/** npTc 九点元数据（aapt 成品 .9.png：位图已剥引导环，divs 覆盖全位图坐标）。 */
@Serializable
class DecorNinePatch(
    val srcWidth: Int,          // IHDR 宽（源 px）
    val srcHeight: Int,         // IHDR 高（源 px）
    val xDivs: List<Int>,       // 可拉伸区间对 [s0,e0, s1,e1, …]（源坐标）
    val yDivs: List<Int>,
    val densityScale: Float,    // 源 drawable 密度桶 px/dp（xhdpi=2，P-4）
)
```

- 型号落点：`ui/pixel/DecorNinePatch.kt`（新文件）。**依赖方向裁决**：现存
  约定为 `core.themepack → ui.pixel` 以纯数据叶类型传递（`PixelColorScheme`
  先例，见 ThemePack.kt 头注）——`DecorNinePatch` 入 ui.pixel 守住单向；
  反向（ui.pixel→core.themepack）将构成包级环。
- `ThemePackDecorAsset` 加 `val ninePatch: DecorNinePatch? = null`。
- `ThemePackManifest` 加 `val decorNinePatch: Map<String, DecorNinePatch> = emptyMap()`——
  **`decorNinePatch` 为 canonical 键名**，键 = decor 槽名（`nav_bg` 等，
  与 manifest.decor 键域同源）。空图因 `encodeDefaults=false` 不落键。
- `ThemePack` 加 `val decorNinePatch: Map<String, DecorNinePatch>`（装载侧
  已按 decorPaths 存活键过滤）。
- `PixelDecor` 加 `val navBgNinePatch: DecorNinePatch? = null`（消费侧仅
  nav_bg 一槽；`mini_player_bg` 的 meta 记录入 manifest 但渲染层不消费——
  见 §4 域 R 注）。

### P-2 轴分段算法 [canonical]

`ninePatchAxisSegments(divs, srcLen, dstLen, fixedScale) -> List<NinePatchSeg>`，
`NinePatchSeg(srcStart:Int, srcEnd:Int, dstStart:Float, dstEnd:Float, stretch:Boolean)`：

1. 边界表 `b = [0] + divs + [srcLen]`；相邻界对成段 `[b_i, b_{i+1})`；
   **i 为奇数即 stretch 段**（divs 对定义的区间），偶数为固定段；
   `b_i==b_{i+1}` 零长段产出但绘制期跳过。
2. 固定段 dst 长 = `srcLen_i × fixedScale`；stretch 段共享
   `max(dstLen − Σ固定段dst长, 0)`、按各自 `srcLen_i` 比例分配。
3. **冠不压缩条款** [canonical]：`Σ固定 > dstLen` 时 stretch 段全 0、固定段
   仍取自然长——超界部分交 `clipToBounds` 裁掉（不压固定段）。本条款即
   「蕾丝冠纵向零压缩」的代码化身，测试逐值钉死。
4. 绘制落点：dst 边界取累计 float 的 `roundToInt()`（段间无缝无叠）。

`fixedScale` = `DrawScope.density / spec.densityScale`（屏 px/dp ÷ 资产密度）。
`densityScale` 非有限或 ≤0（手改 manifest 防御）→ 按 2.0 计。

6048/6190 实例展开（unit test 锚值）：x 轴 divs=[0,750] → 段列
`[(0,0,0,0,fixed), (0,750,0,dstW,stretch), (750,750,0,0,fixed)]`≡单拉伸全幅；
y 轴 divs=[251,253]、dstH=423、fixedScale=1.315 →
`[(0,251, 0,330.165, fixed), (251,253, 330.165,423, stretch)]`；
dstH=241 → `[(0,251, 0,330.165, fixed), (251,253, 330.165,330.165, stretch)]`
（拉伸段零高、冠下端越界靠 clip）。

### P-3 `paintDecorNinePatch` 修饰符语义 [canonical]

```kotlin
fun Modifier.paintDecorNinePatch(
    painter: AsyncImagePainter,
    spec: DecorNinePatch?,
    /** spec 缺失回落路径的 raw .9.png 引导环内缩信号（=1px contentInset） */
    ninePatch: Boolean = false,
): Modifier
```

- 实现：`clipToBounds().drawBehind {}`——与 `paintDecorBackground` 同族
  零测量路径，**`Modifier.paint` 禁令不破**。
- draw 闭包内：
  `val bmp = (painter.state.value as? AsyncImagePainter.State.Success)
    ?.painter as? BitmapPainter)?.image`；
  `spec != null && bmp != null && spec 通过 P-0-3 同源校验` → 分段路径：
  divs 按 `(bmp.width/srcWidth, bmp.height/srcHeight)` 重标定 → P-2 双轴
  分段 → 逐 cell `drawImage(image=bmp, srcOffset/srcSize/dstOffset/dstSize)`，
  filterQuality 用默认 `DefaultFilterQuality`。
- 否则 → `drawDecorCover(painter, Alignment.BottomCenter,
  contentInset = if (ninePatch) 1f else 0f, fitWidth = false, fillBounds = true)`
  （=v6 观感兜底）。
- **分段路径不再套 1px 内缩**——npTc 成品位图无引导环（§0-6），divs 即
  全位图坐标。

### P-4 密度表 [canonical]

`drawableDensityScale(normalized)`：按 entry 目录段取值——
`drawable-xxhdpi→3f`、`drawable-xhdpi→2f`、`drawable-hdpi→1.5f`、
`drawable→1f`（裸桶=mdpi 基准；`drawable-mdpi` 本就不被 `decorStem`/
`densityRank` 索引，不可达）。`ThemePackStore` 补齐路径（限定词已丢失）
恒取 **2.0f**（xhdpi 假设——审计语料两包 nav_bg/mini_player_bg 均为 xhdpi；
偏离仅致冠高偏差，不产生破版）。

---

## 4. 域划分与契约

| 域 | 文件 | 契约 |
|---|---|---|
| N | `core/themepack/NinePatch.kt`（新）、`core/themepack/ThemePack.kt`、`core/themepack/ThemePackParser.kt` | N-1..N-3 |
| S | `core/themepack/ThemePackStore.kt` | S-1..S-3 |
| T | `ui/theme/Theme.kt` | T-1 |
| R | `ui/pixel/DecorNinePatch.kt`（新）、`ui/pixel/PixelEffects.kt` | R-1..R-3 |
| B | `ui/components/AppScaffold.kt` | B-1 |
| — | `ui/components/MiniPlayerSlot.kt` | **零改动**（裁决 e） |
| 测 | commonTest `TestZipBuilder`/`ThemePackParserTest`/`ThemePackStoreTest` + 新 `ui/pixel/NinePatchSegmentsTest`；`src/test/RealPackSmokeTest` | §5 |

### 域 N：npTc 解析与模型

**N-1** 新文件 `core/themepack/NinePatch.kt`：
- `internal fun parsePngNinePatch(bytes: ByteString, densityScale: Float):
  DecorNinePatch?`——P-0 全规则纯 Kotlin 实现（okio Buffer/`readIntLe`/
  `readInt` 既有用法同族）；签名校验失败/异常一律 null 不抛。
- `internal fun drawableDensityScale(normalized: String): Float`——P-4 表，
  按 `normalized.split('/')[1]` 取目录段。

**N-2** `ThemePack.kt`：
- `ThemePackDecorAsset`（锚：`class ThemePackDecorAsset(`）构造尾加
  `val ninePatch: DecorNinePatch? = null`；
- `ThemePackManifest`（锚：`val decor: Map<String, String> = emptyMap(),`）
  紧随其后加 `val decorNinePatch: Map<String, DecorNinePatch> = emptyMap(),`
  [canonical 键名]，KDoc 注明「v7：npTc 物化快照，encodeDefaults=false
  空图不落键」；
- `ThemePack`（锚：`val decorPaths: Map<String, String>,`）加
  `val decorNinePatch: Map<String, DecorNinePatch> = emptyMap()`；
- import 增 `io.github.aimkiray.meowsync.ui.pixel.DecorNinePatch`（P-1 依赖
  方向裁决）。
- `schemaVersion` 语义扩展注记：v3 = npTc 元数据已物化（见 S-2 注——
  触发实际由覆盖检查承担，版本号仅作时代标记）。

**N-3** `ThemePackParser.kt`：发射环装件点（锚：
`ThemePackDecorAsset(decorFileName(key, entry.normalized), bytes),`）改：

```kotlin
ThemePackDecorAsset(
    decorFileName(key, entry.normalized),
    bytes,
    ninePatch = if (isNinePatchName(entry.normalized)) {
        parsePngNinePatch(bytes, drawableDensityScale(entry.normalized))
    } else {
        null
    },
)
```

- 仅 `.9.png` 名件参与解析（平 png 不携带该语义）；npTc 缺席/校验失败 →
  `ninePatch=null` 资产照常发射（「伪 .9.png」回落策略在发射侧即闭环）。

### 域 S：ThemePackStore

**S-1** import 写清单（锚：`decor = decorRel,`）：manifest 构造加
`decorNinePatch = decorNinePatchRel,`——其值 = `draft.decor` 中
`ninePatch != null` 键的 `键 → meta` 图；`schemaVersion = 2` → `schemaVersion = 3`
（KDoc 注释更新：v3=npTc 物化）。

**S-2** load 补齐（锚：`val decorPaths = manifest.decor` 链尾 `.mapValues` 之后、
`ThemePack(` 构造之前）：
- `val ninePatch = manifest.decorNinePatch.filterKeys { it in decorPaths }` 起步；
- 对 `decorPaths` 中 `key` 满足「`manifest.decor[key]` 以 `.9.png` 结尾（小写
  判定）且 `key !in ninePatch`」者：读 `dir / rel` 字节 →
  `parsePngNinePatch(bytes, densityScale = 2.0f)`（P-4 补齐默认）→ 非 null
  才入图；读失败/解析 null → 该键缺席（渲染回落）。
- 图有增补 → best-effort 原子回写 manifest：`schemaVersion = 3` +
  `decorNinePatch = ninePatch`（其余字段原样保留），写路径复用
  `theme.json.mig-<rand>` 暂存 + `atomicMove` 同款纪律——将
  `migrateSnapshotToV2` 内暂存写块抽为共用 `writeManifestAtomic(dir, manifest)`
  私有函数（迁移路径同步换调，零行为差）；写失败不影响本次内存返回。
- `ThemePack(` 构造传入 `decorNinePatch = ninePatch`。
- 触发判据为**覆盖检查**（缺 meta 的 .9 键存在与否），非 schemaVersion 比较
  ——手改 manifest/任意 vintage 均自愈；`.9.png` 全无解析产物的包（罕见）
  每次 load 复读该小件，可接受（`lastLoaded` 会话内缓存兜底）。

**S-3** 不变项声明：`decorPaths` 三重过滤（前缀/`..`/exists + GENERIC_GATE
指纹闸）先于补齐运行——补齐只读「实际会被暴露」的键；指纹闸剔除的键不进
补齐（meta 不点检死键）。

### 域 T：Theme.kt 装配

**T-1** `PixelDecor` 构造（锚：`navBgPath = it.decorPaths["nav_bg"],`）加一行：
`navBgNinePatch = it.decorNinePatch["nav_bg"],`——`remember(pack)` 键完备性
不变（decorNinePatch 随 pack 快照同源进出）。

### 域 R：PixelEffects + DecorNinePatch

**R-1** 新文件 `ui/pixel/DecorNinePatch.kt`：P-1 模型（`@Serializable`，
`kotlinx.serialization` 已在 commonMain 依赖面）。

**R-2** `PixelEffects.kt`：
- `PixelDecor`（锚：`val navBgPath: String? = null,`）加
  `val navBgNinePatch: DecorNinePatch? = null`——KDoc「nav_bg 九点分段元
  数据；null → `paintDecorNinePatch` 走 fillBounds 回落」。
- 新增 `internal class NinePatchSeg(...)` 与 `internal fun
  ninePatchAxisSegments(divs: List<Int>, srcLen: Int, dstLen: Float,
  fixedScale: Float): List<NinePatchSeg>`（P-2 [canonical] 实现；internal
  供 commonTest 直测）。
- 新增 `fun Modifier.paintDecorNinePatch(...)`（P-3 [canonical] 签名/回落语义）；
  私有 `DrawScope.drawDecorNinePatch(bmp, spec)` 承载双轴循环：
  `for (y in ySegs) for (x in xSegs) { if (seg 零长) continue; drawImage(...) }`。
- 新增 import：`androidx.compose.ui.graphics.painter.BitmapPainter`、
  `androidx.compose.ui.unit.IntOffset`、`androidx.compose.ui.unit.IntSize`（已
  在则免）、`io.github.aimkiray.meowsync.core.themepack` 不引（DecorNinePatch
  同包）。
- **`fillBounds` 参数保留**（裁决 d）；`drawDecorCover` 签名不动，
  `paintDecorBackground` 签名不动（MiniPlayerSlot 胶囊调用点零改动）。
- 注：`mini_player_bg` 的 npTc（xDivs=[0,2] 微拉伸语义）已随 manifest 落
  盘但**渲染层不消费**——胶囊维持 Cover+CenterEnd 药丸裁切路线（其 npTc
  若真走九点反而贴不齐通栏宽：2px 拉伸段吃不掉 438px 余量，胶囊会缩成
  自然宽——QQ 胶囊几何本批不重议）。

### 域 B：AppScaffold.kt 带容器几何

**B-1** bottomBar lambda 内：

1. `navBg` 订阅链**逐字不动**（`wantDeltaChrome.first` 暖缓存 + Success 门控
   [硬约束]）。其后新增读取：
   `val navBgSpec = LocalPixelDecor.current.navBgNinePatch`（纯数据，不入订阅链）。

2. 内层 `Column` 承载带图（锚：`AnimatedVisibility(visible = !sheetActive,
   …exit = ExitTransition.None,` 内容 lambda 内的 `Column {`）：

```kotlin
Column(
    Modifier
        .fillMaxWidth()
        // v7 #2：nav_bg 九点带整列重画——冠顶=MiniPlayer 槽顶、粉底灌底至
        // 手势垫，胶囊浮于带内（QQ 原生）；navBg==null（非 home/Expanded/
        // 解码未成功）恒透明，v6 透底语义不回归
        .then(
            if (navBg != null) {
                Modifier.paintDecorNinePatch(
                    navBg.second,
                    spec = navBgSpec,
                    ninePatch = navBg.first.endsWith(".9.png"),
                )
            } else {
                Modifier
            },
        ),
) {
    MiniPlayerSlot(currentRoute = currentRoute, onExpand = { …原样… })
    AnimatedVisibility(visible = appliedDeltaChrome.first, …原参数不动…) {
        Column(
            Modifier
                .fillMaxWidth()
                // 带容器底色兜底收窄：仅 navBg 缺席时 pxSurface；在场时透明
                // 透出列底九点带（绘制在父级，先于子层，天然垫底）
                .then(if (navBg == null) Modifier.background(PixelColors.pxSurface) else Modifier)
                .navigationBarsPadding(),
        ) {
            HomeTabBar(selected = homeTab, onSelect = { homeTabName = it.name })
        }
    }
    if (!appliedDeltaChrome.first) {
        Spacer(Modifier.navigationBarsPadding())
    }
}
```

3. TabBar 带容器原 `paintDecorBackground(...)` 整支删除（含 `ninePatch=`/
   `fillBounds=true` 实参与其注释块），改按上式 `navBg==null → pxSurface`。
   `navigationBarsPadding()` 原位保留（带内垫区仍在列底被列图覆盖——
   父级 drawBehind 铺满全列，垫区不留壁纸缝）。
4. import：`paintDecorBackground` 本文件不再使用（删）、增
   `paintDecorNinePatch`；`androidx.compose.foundation.background` 仍在用。

- 语义不变量复核：sheet 路由 → 外层 `AnimatedVisibility(!sheetActive)` 不
  组内容 → 列图同帧消亡；非 TabBar 路由 → `navBg==null` → 列恒透明；
  `appliedDeltaChrome` 全部动画参数不动；`isBottomBarEmpty` 函数本体保留。
- 转场窗口透明态说明（记回归面，不新增逻辑）：`navBg` 门控取 want 级
  （RESUMED 前已 true），pop→home 转场中 TabBar 待挂载而列已画九点带
  ——冠随列高逐帧展开，较 v6「先透明后突现」更平滑；反向退出亦然。

---

## 5. 测试规格

**commonTest `TestZipBuilder.kt` 增** `pngNinePatch(width: Int, height: Int,
xDivs: IntArray, yDivs: IntArray, numColors: Int = 2)`：程序合成 PNG 字节
（签名 + IHDR + npTc + IEND；npTc 按 P-0 混合端序表逐字段写，CRC 可写
占位——解析器不校 CRC；无 IDAT 亦合法，解析不触及像素）。**版权红线遵守**
——夹具字节程序生成，不进任何真实包素材。

**commonTest `ThemePackParserTest.kt` 新增用例**（夹具走
`pngNinePatch(750,253,intArrayOf(0,750),intArrayOf(251,253))`）：
1. `npTc 解析 - nav_bg 九点元数据随资产发射`：inner 含
   `res/drawable-xhdpi/skin_minibar_bg.9.png`=合成件 →
   `d.decor["nav_bg"].ninePatch` 非空，断言 `srcWidth=750/srcHeight=253/
   xDivs=[0,750]/yDivs=[251,253]/densityScale=2f`；
2. `npTc 密度表 - hdpi 限定词折 1.5`：同件挪 `drawable-hdpi` →
   `densityScale=1.5f`；
3. `npTc 校验 - 无块-奇数 divs-越界 divs 三形态均 ninePatch=null 且资产照发`：
   分别给「纯 PNG 无 npTc」「numYDivs 为奇数（3 项）」「xDivs 越界（9999>
   srcWidth）」合成件 → `ninePatch==null` 且 `decor["nav_bg"]` 键在；
4. `npTc 非 .9 名件不解析`：`res/drawable-xhdpi/minibar_album_default.png`
   （mini_cover 胜出件，平名 png）发射后 `ninePatch==null`——解析仅在
   `isNinePatchName` 为真时触发。

**commonTest `ThemePackStoreTest.kt` 新增用例**：
5. import → `manifest.decorNinePatch["nav_bg"]` 就位 + `manifest.schemaVersion
   ==3`；load → `pack.decorNinePatch` 含键；
6. 存量包补齐：复用 `writeV1Pack` 手写「manifest 持 `decor/nav_bg.9.png`
   键但无 `decorNinePatch` 字段」形态（v1 形态先经既有 v2 迁移链再过
   补齐——两迁移串行同测）+ `decor/nav_bg.9.png` 落盘合成九点件 → load 后
   `pack.decorNinePatch["nav_bg"]` 就位且回写文件升 schemaVersion=3、
   `densityScale=2f`（补齐默认）；
7. 补齐负路径：`nav_bg.9.png` 落盘为非 PNG 字节 → 键缺席不崩、`decorPaths`
   仍暴露路径（渲染回落）；
8. meta 与 decorPaths 一致性：删 decor 文件后 `decorNinePatch` 不持死键。

**commonTest 新文件 `ui/pixel/NinePatchSegmentsTest.kt`**（纯函数直测
`ninePatchAxisSegments`，P-2 [canonical] 逐值钉）：
9. 整列形态：divs=[251,253],srcLen=253,dstLen=423,scale=1.315 →
   固定段 `0→330.165±0.001`、拉伸段 `330.165→423`；
10. 矮带形态：dstLen=241 → 固定段仍 `330.165`（**冠零压缩条款**钉死），
    拉伸段 dstStart==dstEnd==330.165（零高）；
11. 全幅轴：divs=[0,750],srcLen=750,dstLen=1080 → 仅一有效拉伸段
    `0→1080`（两端零长固定段产出可被跳过）；
12. 多对 divs 交错：`divs=[100,200,400,500],srcLen=600` → 段序
    fixed/stretch/fixed/stretch/fixed 依序、stretch 余量按 srcLen 比分摊；
13. 零宽/边界退化：divs 贴边 `[0,600]` 等形态段表零长段跳过不崩。

**`src/test/.../RealPackSmokeTest.kt` 增补断言**（真包在场才跑，assume 语义
不动）：
14. `d.decor["nav_bg"].ninePatch` 非空且 `xDivs=[0,750]`、`yDivs=[251,253]`、
    `srcWidth=750`、`srcHeight=253`、`densityScale=2f`；
15. `d.decor["mini_player_bg"].ninePatch`：`xDivs=[0,2]`、`yDivs=[0,90]`、
    `srcWidth=642`、`srcHeight=90`（记录但不消费——断 meta 管线完整性）。

**`AppScaffoldLogicTest`：零改动**（`isBottomBarEmpty`/`showsHome*` 签名不动；
本批无新纯逻辑入壳层——列图存在性由结构与 navBg 门控共同保证，无可抽断言）。

---

## 6. 验收标准（逐条可验证）

| # | 判据 | 量化/验证法 |
|---|---|---|
| A1 | 蕾丝冠纵向零压缩 | 固定段 dst 高恒 = `251 × (屏density/2.0)` px（MIX Flip ≈330.2px），与带高无关；分段单测 #9/#10 逐值钉；截图复核蕾丝点阵纵向间距 = 源节奏 ×1.315（v6 的 sy≈0.96 压扁消除） |
| A2 | 横向全幅拉伸铺满 | x 轴单拉伸段 `0→dstW`；蕾丝点阵横向节奏 ×(dstW/750)（=QQ 同源行为）；截图左右缘无素色断头 |
| A3 | 粉底带覆盖整列、胶囊-带无缝 | home+有曲：y=1917..2340 区间内无壁纸像素（uiautomator 抽点：胶囊左右圆端外、胶囊底-TabBar 顶之间均为粉/蕾丝族色）；6048/6190 双包 |
| A4 | 空队列带区铺满、蕾丝不腰斩 | 无当前曲 home：带 = TabBar+垫 241px 全铺；冠顶锚定（顶 ~131px 蕾丝实纹完整），下端裁剪只吃粉底渐层（截图底缘为近纯色粉，无半截花） |
| A5 | 非 home/Expanded/sheet 路由零回归 | 子页（settings/playlist/search/history/downloads）底槽全透明零 nav_bg 像素；player/queue/lyrics/login/onboarding 整槽隐藏；Expanded+home 零 nav_bg 带（rail 无图为 v2 裁定） |
| A6 | 回落链完整 | 无 nav_bg 资产 / 解码未 Success / spec null / 非位图 painter → 分别=pxSurface（带容器兜底）/fillBounds 铺满（v6 观感）；像素主题默认路径零变化（PixelDecor.None 下 navBgNinePatch=null 不进分段分支） |
| A7 | 硬约束 | 无 `Modifier.paint` 新调用；nav_bg 订阅仍在 `wantDeltaChrome.first` 门内；Success 门控链原样；触控/语义零改动（本批不动交互面）；commonMain 零 Android 私有 API（分段全靠 drawImage/BitmapPainter 公共 API）；`isBottomBarEmpty` 本体在 |
| A8 | 存量包免重导 | 设备已导入 qq10006190/6048 不经重导即获得九点渲染（load 期补齐回写后稳态零 IO） |
| A9 | iOS 同效 | 全部新逻辑在 commonMain；npTc 解析纯 Kotlin（okio）；分段绘制走 Compose 公共 API——iOS 编译通过即达标（无双端分叉代码） |

---

## 7. 回归面总表

| 改动 | 潜在影响 | 处置 |
|---|---|---|
| 列底九点带（B-1） | home 转场窗口内 `navBg` 先于 TabBar 挂载可见（want 级门控）——胶囊区先见蕾丝带、随列高展开 | 有意变更（比 v6 突变更平滑）；走查 #1 行复核 |
| MiniPlayer 区不再透壁纸（B-1） | 胶囊/pendant 由「浮于 main_bg」变「浮于粉底带」 | 修复目标本身（QQ 原生观感） |
| 带容器 pxSurface 兜底收窄至 navBg==null（B-1） | home→子页 push 首帧路由翻转即 navBg=null → 带区在退场动画中切回 pxSurface | 与 v6 同刻语义（want 门控原样），非新增面 |
| `fillBounds` 对外调用点归零（B-1 迁走） | 参数仅经 `paintDecorNinePatch` 内部回落路径消费 | 保留（裁决 d） |
| manifest `decorNinePatch` 新键（S-1） | 旧版 app 读新 manifest：unknown 键忽略；新版读旧 manifest：缺键→补齐路径 | `ignoreUnknownKeys`+`encodeDefaults=false` 双保险，已核 JsonUtil |
| load 期补齐读 .9.png 落盘件（S-2） | 每包每次冷载 ≤2 件小读（无 meta 时） | `lastLoaded` 会话缓存 + 回写后稳态零读 |
| npTc 解析失败件照常发射（N-3） | 「伪 .9.png」入 decor 但 ninePatch=null | 渲染 fillBounds 回落，语义完整 |
| navigation_bg 链尾胜出情形（全透明 .9.png） | 整列绘制全透明像素 → 底槽透壁纸 | 与 QQ 一致（其带即透明），且同 v6「透明带」观感 |
| `isBottomBarEmpty` | 仍死代码（v6 起语义留档） | 本体保留，测试直断言 |
| 列表/内容区 bottomSpace 与带高 | 列高不变（241/423 同 v6）——内容 padding 语义零变 | — |

## 8. 真机走查表（MIX Flip，1080×2340，density≈2.63）

| # | 屏/路由 | 主题 | 期望现象 |
|---|---|---|---|
| 1 | home（队列有曲） | 6190、6048 | 蕾丝冠完整不变形，顶缘=MiniPlayer 槽顶；胶囊浮于粉底带内、两端圆帽透出粉底；胶囊底-带顶无壁纸缝；手势垫区纯色粉 |
| 2 | home（空队列） | 6190、6048 | 带区铺满 TabBar+手势垫；蕾丝冠顶锚定完整，底缘近纯色粉无腰斩 |
| 3 | home→playlist/settings 等子页 | 6190、6048 | 全屏零 nav_bg 像素；胶囊浮于壁纸（v6 语义） |
| 4 | home→player/queue/lyrics | 任一 | 底槽整隐；进退场无带图残帧 |
| 5 | home | 像素主题 | TabBar+垫 pxSurface 实底原样；MiniPlayer 区 pxSurface+顶光原样 |
| 6 | home（无 nav_bg 的像素/伪 .9 包） | — | 回落 fillBounds 铺满整列（覆盖整列优先于变形；有 npTc 件不走此支） |
| 7 | Expanded 形态（平板/桌面宽窗） | 6190 | NavRail 在场、底槽零 nav_bg；MiniPlayer 胶囊浮壁纸 |
| 8 | 换入旧版导入的包（schemaVersion 2 存量包） | — | 首帧后即获九点带（补齐回写一次后稳态） |

## 9. 实施顺序建议

1. **域 N**（NinePatch.kt + ThemePack.kt + Parser 挂点）→ 可立刻跑 parser 单测
   验证 P-0 端序表；
2. **域 S**（manifest 字段 + 补齐回写）→ Store 测试 5–8；
3. **域 R**（DecorNinePatch.kt + PixelEffects 分段渲染）→ 分段单测 9–13；
4. **域 T + 域 B**（装配 + 壳层几何）→ 编译收口、真机走查表逐项；
5. **RealPackSmokeTest** 断言增补最后（真包锚值复核）。

依赖：N→S→T/R→B 严格前序；各域文件零重叠可分批提交。
