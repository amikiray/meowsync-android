# 规格：主题包视觉修复 v7 —— nav_bg npTc 九点分段渲染 + 底栏整列带容器 —— 候选稿 A

状态：实施规格（候选稿 A）。输入权威 = `.devin/specs/themepack-visual-v7-audit.md`
（MIX Flip 1080×2340、density≈2.63；qq10006048 / qq10006190 实测）。与 v6 及更早
批次冲突处以本文为裁决。全部改动在 commonMain，iOS 零接线跟随。

基线：HEAD `71f7d2d`（v6 已落地：`fillBounds` 模式存在、nav_bg 已收敛 TabBar 带
容器）。本规格已对实件 PNG 逐字节 + 逐像素复核（§0）——含一条审计未载、影响
渲染正确性的结论：QQ 成品 `.9.png` 位图**已无引导环**，npTc divs 为全位图坐标。

**锚点约定**：落点以「文件 + 符号/注释锚 + 唯一性引文」定位；不预测行号。

**沿用纪律**（v4/v5/v6 教训，本批硬性约束）：
- 禁用 `Modifier.paint`；装饰绘制只走 `clip` / `clipToBounds().drawBehind` /
  `drawWithContent`（分段渲染在其内叠加 `clipRect`+`translate`，同族零测量路径）。
- 所有皮肤资产消费恒 `AsyncImagePainter.State.Success` 门控；路径存在 ≠ 激活。
- nav_bg **订阅**门控保持 `wantDeltaChrome.first` 暖缓存；`appliedDeltaChrome`
  动画/可见性语义不动（本批新增的**绘制**门控亦取自该值，见 §2-c）。
- 非 TabBar 路由底槽恒透明零 nav_bg；sheet 路由（player/queue/lyrics/onboarding/
  login）整槽隐藏；`isBottomBarEmpty` 函数本体保留（AppScaffoldLogicTest 直接断言）。
- 触控目标 ≥48dp；Role/contentDescription 不丢；commonMain 不引 Android-only API。
- 九点解析纯 Kotlin/平台无关（commonTest 可跑），不依赖 Android `NinePatch`/
  `Bitmap.ninePatchChunk`（CMP commonMain 无此 API）、不依赖位图解码（渲染侧
  不取 `ImageBitmap`——见 §2-b）。

---

## 0. 实件复核（本机样本逐字节 + 逐像素，实现前必读）

规格工程师已对本机样本 `%TEMP%/qqmusic-theme/`（q6048/q6190 解包目录
`s6048|s6190/res/drawable-xhdpi/`）独立复核，审计结论全部成立，并补充以下
**审计未载 / 与审计表述不符**的实测事实：

| # | 条目 | 实测值 |
|---|---|---|
| 0-1 | `skin_minibar_bg.9.png`（=nav_bg 胜出件） | 6190: 95443 B；6048: 21708 B。块序 `IHDR | npOl(24) | npTc | IDAT×n | IEND`；IHDR 750×253、bitdepth=8、**colortype=2（RGB 无 alpha）**、非隔行 |
| 0-2 | 其 npTc（56 B） | wasDeserialized=0、numXDivs=2、numYDivs=2、numColors=2；偏移字段 **LE**（xDivsOff=32、yDivsOff=40、colorsOff=48）；**divs/padding/colors 均 BE**：xDivs=[0,750]、yDivs=[251,253]、padding=(L0,R0,T251,B0)、colors=[0x1,0x1]（6048 尾色 0xFFE5DFEC） |
| 0-3 | `npOl` 共存 | 24 B 光学边界块与 npTc 并存（Android 成品双块形态）；本管线**不消费** |
| 0-4 | **位图无引导环**（逐像素验证） | 顶行/左列/右列/底行像素全为粉系内容（顶行 x0=(255,220,237)、右列 x749=(255,219,236)、底行=(247,235,242)），无 1px 透明/黑引导像素。**xDivs 尾值 750 == 图宽**即坐标系证：divs 覆盖**全位图**，无内容框内缩语义 |
| 0-5 | 固定区精确高度 | yDivs=[251,253] → 固定区 = y∈[0,251) 即 **251 px**（审计「顶 ~250px」的精确化）；可拉伸区 = 末 2 行 y∈[251,253) |
| 0-6 | `navigation_bg.9.png`（链尾兜底件） | 750×140、colortype=6 全透明；divs=[748,750]×[138,140]、padding=(748,0,138,0)、colors 全 0 |
| 0-7 | `mini_player_bg.9.png`（胶囊） | 642×90、colortype=6；divs=[0,2]×[0,90]、padding=(0,640,0,0)、colors=[0xFFFFE2F0,0x1] |
| 0-8 | 审计表述修正 | 审计称 padding「≈全 margin 无内容盒语义」——实测 paddingTop=251 / paddingRight=640 为 QQ 内容盒残留实值。背景绘制无内容盒，**不消费**，仅纠正记录 |
| 0-9 | 审计推导注解的性质 | 「750×253px（xhdpi→375×126.5dp）」是**推导值**——QQ 实机渲染尺寸未在审计中截图实测；本规格的缩放裁决以验收条款量化句为准（§2-a） |

### 0.x 由复核直接推出的渲染规则

- **R-a**：npTc 在场 → 位图按全位图坐标处理，**不再套 1px 引导环内缩**
  （现有 `ninePatch=true→contentInset=1` 启发式对该件每缘吃掉 1px 真内容）。
  引导环内缩仅保留在回落路径（无 npTc 的 raw .9.png 可能仍带环——§4 域 R）。
- **R-b**：npTc divs 单位 = 位图像素（非 dp）；其密度语义只在「资产设计稿
  dp 尺寸」层面存在，渲染管线是否折算密度由 §2-a 显式裁决。
- **R-c**：QQ 原生语义 = 横向全幅拉伸铺满、纵向顶冠（251px，蕾丝冠+渐层）
  自然尺寸、底缘 2 源行拉伸灌底。「迷你条+底栏合带」= 一张图垫底整列。

---

## 1. 缺陷→修复对照

| # | 缺陷（用户原话：蕾丝花边被压缩、没铺满底栏） | 修复决策 | 落点域 |
|---|---|---|---|
| 1 | nav_bg `fillBounds` 双轴独立拉伸（sx≈1.44/sy≈0.96）→ 蕾丝纵向压扁 | 新增 npTc 真九点分段渲染：divs 分片、固定段按源像素 1:1 绘制（零压缩）、拉伸段吸收余量 | R / N |
| 2 | nav_bg 仅铺 TabBar 带（241px），胶囊区透壁纸、胶囊底-带顶 ~20px 壁纸缝 | 带容器几何改**整列**（MiniPlayer 槽 + TabBar + 手势垫同一内层 Column 垫底），胶囊浮于粉底带内（QQ 原生） | B |
| 3 | 九点拉伸区无数据来源（v6 仅按 `.9.png` 后缀剥 1px 环） | npTc 导入期解析 → manifest `decorNinePatch` 物化 → load 期对存量包内存补齐（只读、不回写） | N / S / T |
| 4 | （隐含）现有裁边启发式对无环成品件吃真内容 | 分段路径全位图坐标、零内缩（R-a） | R |

---

## 2. 开放点裁决

### a) npTc 解析落点 → **导入期解析 + manifest 物化 + load 期内存补齐（混合，只读补齐不回写）**

- **方案**：`ThemePackParser` 发射环在 decor 字节已在内存时同步解析 npTc
  （零额外 IO），产物挂 `ThemePackDecorAsset.ninePatch` 并物化进
  `ThemePackManifest.decorNinePatch`（新字段，Map；`JsonUtil.json`
  `ignoreUnknownKeys=true` + `encodeDefaults=false` → 新旧 reader 双向兼容，
  空图不落键）。`ThemePackStore.load()` 对「decor 键落盘名为 `.9.png` 但
  manifest 无 meta」的**存量包**读落盘件重解析补齐到运行时模型——
  **只在内存补齐，不回写 theme.json、不动 schemaVersion**。
- **理由**：(i) 导入期字节在手是零成本点；(ii) 已装机包（用户设备上的
  qq10006190）必须被补齐，否则修复对其不生效——补齐不可省；(iii) 补齐不
  回写：`decorNinePatch` 是**可由 decor 落盘件确定性重导的派生数据**而非
  快照权威，回写徒增 atomicMove/暂存件面与 schemaVersion 语义噪音；每次
  load 多一次 ≤ 单件体积的读（`lastLoaded` 会话内缓存兜底，成本≈0）。
  schemaVersion 不 bump：字段缺席本身就是补齐触发器，自描述、无需时代标记。
- **落选**：
  - *纯绘制期读文件头*——组合期同步文件 IO 违反本仓 UI 层纪律（装饰一律
    coil 异步链），且把解析成败挂在每帧重组路径上；
  - *仅导入期、无补齐*——存量包永久回落，修复目标落空；
  - *补齐+回写+schemaVersion=3*——回写路径需要抽共用原子写函数，而派生数据
    落盘无新信息；`theme.json` 保持「导入期产物」纯性更符合 D3 快照语义。

### b) 分段渲染实现 → **按格「整图缩放 + clip + translate」重绘 Painter（类型不可知），不取 ImageBitmap**

- **方案**：分段路径对每个 cell 计算「该格源矩形 → 目标矩形」的双轴缩放
  `(sx, sy)`，在 `clipRect(dstCell)` 内 `translate` 后用
  `with(painter) { draw(Size(iw * sx, ih * sy)) }` 把整图按该格缩放比绘制
  ——格内被 clip 出的区域恰为所需分片。≤9 格、纯 `DrawScope` 原语。
- **理由**：(i) **零 painter 类型探测**——`AsyncImagePainter`/`BitmapPainter`/
  `CrossfadePainter`/未来自绘 Painter 全兼容；转场 crossfade 期间的中间帧
  也被正确切片（绘制态即真实显示态）；(ii) 不依赖 coil 内部类型
  （`State.Success.painter as? BitmapPainter` 的 cast 是把渲染正确性挂在
  coil3 3.2.0 的实现细节上）；(iii) 无 `drawImage` 的 srcOffset/srcSize 像素
  对齐面；(iv) iOS 同型无任何分支。
- **inSample 防御**：coil 抽样解码时 intrinsic ≠ spec 源尺寸 → divs 按
  `iw/spec.srcWidth`、`ih/spec.srcHeight` 重标定后再分段（等比缩放语义不变）。
- **回落**：`spec == null` / intrinsic 非有限非正 / spec 校验在解析期未过
  → `drawDecorCover(fillBounds=true)`（v6 观感兜底，`ninePatch` 形参仅在该
  回落支路用作引导环内缩信号）。
- **落选**：`State.Success.painter → BitmapPainter.image → drawImage` 逐段
  ——可行但更脆：painter 类型 cast 在非位图 painter/转场包装下要回落链，
  且切片路径与 Painter 自绘的 alpha/colorFilter 语义需逐一复刻；「反射/
  Android `NinePatch` API」——commonMain 不可用、iOS 断链。

### c) 带容器几何 → **内层 Column（MiniPlayer 槽+TabBar+手势垫）整列单绘，绘制门 = `appliedDeltaChrome.first`**

- **方案**：`AnimatedVisibility(visible = !sheetActive)` 内容 lambda 的
  内层 `Column` 承载 `paintDecorNinePatch`；TabBar 带容器退回
  「`navBg == null` → `pxSurface`」纯底色兜底；MiniPlayer 槽区不另绘底
  （其透出语义让列底图自然透上）。**绘制门取 `appliedDeltaChrome.first`**
  （闸后挂载态），与订阅门 `wantDeltaChrome.first`（暖缓存）分工：
  订阅照旧提前暖图，绘制与 TabBar 挂载同帧同闸。
- **不变量**：`nav_bg 可见 ⟺ TabBar 已挂载`——严格、可逐帧核对、可写进
  回归清单的单一判据；无「粉带先于 TabBar 出现」的中间态。
- **几何封闭性**（两退化形态自动正确，无分支几何代码）：
  - 无当前曲：MiniPlayer 槽高 0 → 列 = TabBar+垫 ≈241px——顶冠 251px 顶锚
    定，**固定段绝不压缩**，超出 10px（渐层尾，实测已近纯粉）交
    `clipToBounds` 裁掉，拉伸段高度 0——「蕾丝不腰斩不压缩」（§6-A3）；
  - 差量 chrome 过渡：列高随 expandVertically 逐帧变——固定段恒自然高
    贴列顶，拉伸段逐帧吸收，冠不抖不缩；
  - Expanded/NavRail：`appliedDeltaChrome.first=false` → 不绘（且 want 级
    订阅也不发）→ MiniPlayer 通栏维持 v6 透底语义；
  - 退出转场：applied 在导航起点即翻转 false（与 want 同帧）→ 列图同帧
    收笔，TabBar 带容器因 `navBg`（want 闸）同帧失效而回落 `pxSurface`
    收缩消失——**与 v6 退出观感逐帧一致**。
- **落选**：「TabBar 带保持 + MiniPlayer 槽区另绘延伸区」——同一底图两段
  绘制需手工对齐分段边界，几何协调点×2，且槽高随内容波动时两段分段缝
  跳变；整列单绘一次到位、无接缝面。
- **与候选稿取向差异说明**：本稿选闸后 `applied` 而非路由意愿 `want` 作
  绘制门——want 口径在 pop→home 转场窗口（RESUMED 未至，可长达数百 ms）
  会把粉底画在尚无 TabBar 的列上（MiniPlayer 悬于无 chrome 的粉带之上），
  applied 口径让粉底与 chrome 严格同框出现，契约更紧且退出帧与 v6 全同。

### d) `fillBounds` 参数去留 → **保留（作为分段路径的唯一回落形态）**

- 理由：`paintDecorNinePatch` 的 spec 缺席/不可用回落 = `drawDecorCover`
  的 `fillBounds=true` 支路（v6 实测观感兜底）；非 npTc 资产（如
  `skin_common_tab_img` 平 png 链尾胜出、或「伪 .9.png」无 npTc 块）的最优
  铺满策略仍是它。移除则回落退化为 Cover（横裁蕾丝节奏）或 fitWidth
  （带顶露缝），比 v6 现状更差。
- 签名/实现零改动；nav_bg 旧调用点迁走后该参数无生产调用点，仅活在
  新修饰符内部回落路径——KDoc 注记补一句归位说明。

### e) `MiniPlayerSlot.navBgActive` 透出语义 → **零改动**

- 槽内「capsule 缺席但 nav_bg 激活 → 不画 pxSurface 底与 2dp 顶光」语义
  原样保留：透出物由「壳层 main_bg 壁纸」自然变为「列底 nav_bg 粉带」
  （胶囊浮于带内、无胶囊时内容直接落粉带——恰为 skin_minibar_bg 的 QQ
  原生承载语义）；非 TabBar 路由列底恒透明（不绘）→ 透出 main_bg，
  v6 语义逐值保持。该订阅仅作透明门控、不牵几何。
- **落选**：槽侧加路由/挂载门控或槽内自绘底图——徒增订阅面与双绘接缝；
  「下层画什么就透什么」已自然收敛。
- `mini_player_bg` 的 npTc（xDivs=[0,2]，2px 拉伸段为 640px 自然宽胶囊
  设计）随 meta 管线落盘但**渲染层本批不消费**——胶囊维持 v3/v4 定稿的
  Cover+CenterEnd+50% 药丸裁切路线（其九点语义贴不齐通栏宽，重开会拖回
  胶囊几何已决项）。

---

## 3. 跨域契约 `[canonical]`

### P-0 npTc 块格式与校验 [canonical]

PNG 结构：`8B 签名（89 50 4E 47 0D 0A 1A 0A）` + 块序列
`[len u32BE][type 4B][data][crc u32BE]`（**不校验 CRC**）。
`npTc`（type 字节 `6E 70 54 63`）data 布局（自 data 起点；已对
6048/6190/mini_player/navigation_bg 四件逐字节核验）：

| 偏移 | 字段 | 类型/端序 |
|---|---|---|
| 0 | wasDeserialized | u8 |
| 1 | numXDivs | u8 |
| 2 | numYDivs | u8 |
| 3 | numColors | u8 |
| 4 | xDivsOffset | u32 **LE** |
| 8 | yDivsOffset | u32 **LE** |
| 12 | paddingLeft/Right/Top/Bottom | i32 **BE** ×4（读而不消费） |
| 28 | colorsOffset | u32 **LE** |
| xDivsOffset | xDivs | numXDivs × i32 **BE** |
| yDivsOffset | yDivs | numYDivs × i32 **BE** |
| colorsOffset | colors | numColors × u32 **BE**（读而不消费） |

解析器：`internal fun parseNinePatchChunk(bytes: ByteString): NinePatchSpec?`
（新文件 `ui/pixel/NinePatchSpec.kt`；放 ui.pixel 而非 core.themepack 的理由 =
守 `core.themepack → ui.pixel` 既有单向依赖，`PixelColorScheme` 先例——
themepack 侧只做调用）。

校验（任一失败 → 返回 null，资产照常发射、渲染回落，**不影响导入成败**）：
1. PNG 签名 8B 前缀匹配；首块必须为 IHDR，取其 w/h 为 `srcWidth/srcHeight`，
   要求 >0；
2. 块走查只做表头跳读（len/type/skip data+crc），遇 `npTc` 取 data、遇
   `IEND` 或流尽为止；单块 len 越界即中止判 null；
3. `npTc` data `len ≥ 32`；偏移三字段按 LE 读，要求
   `off ≥ 32 && off + 4·num ≤ data.size`（num 为对应数组项数）；
4. `numXDivs`/`numYDivs` 均为**偶数**（含 0——0 除轴视为「无拉伸段」由
   分段算法兜底，P-2-3）；divs 序列**严格递增**、成对语义
   `[s0,e0, s1,e1, …]` 满足 `s_i < e_i`、每项 ∈ `[0, srcDim]`；
5. padding/colors 读而不消费（QQ 内容盒/布局色残留，背景绘制无此输入）。

端序按上表唯一解释（实测四件全同构），**不做多端序探测**——校验失败的
异构件走 null→回落，不猜数据（落选：BE 偏移/LE divs 等组合探测——无实件
语料支撑，探测矩阵只会引入假阳性）。`npOl`/`npLb` 块忽略。

### P-1 数据模型与 manifest 键 [canonical]

```kotlin
/**
 * npTc 九点元数据（aapt 成品 .9.png：位图无引导环，divs 为全位图坐标）。
 * 渲染语义：固定段 1 源 px = 1 设备 px，不随目标区伸缩（v7 裁决 §2-a）。
 */
@Serializable
data class NinePatchSpec(
    val srcWidth: Int,          // IHDR 宽（源 px）
    val srcHeight: Int,         // IHDR 高（源 px）
    val xDivs: List<Int>,       // 可拉伸区间对 [s0,e0, s1,e1, …]（全位图源坐标）
    val yDivs: List<Int>,
)
```

- 落点：`ui/pixel/NinePatchSpec.kt`（新文件，与解析器/分段算法同文件——
  「渲染侧所需的一切 .9.png 知识」单文件收口）。
- `ThemePackDecorAsset` 加 `val ninePatch: NinePatchSpec? = null`。
- `ThemePackManifest` 加 `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap()`
  —— **`decorNinePatch` 为 canonical 键名**，键 = decor 槽名（`nav_bg` 等，
  与 manifest.decor 键域同源）。空图因 `encodeDefaults=false` 不落键；
  `schemaVersion` 保持 2（缺席即待补齐，自描述）。
- `ThemePack` 加 `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap()`
  （装载侧键集已按 decorPaths 存活键过滤）。
- `PixelDecor` 加 `val navBgNinePatch: NinePatchSpec? = null`（消费侧仅
  nav_bg 一槽）。

### P-2 轴分段算法 [canonical]

```kotlin
internal class NinePatchSeg(
    val srcStart: Int, val srcEnd: Int,       // painter 像素坐标
    val dstStart: Float, val dstEnd: Float,   // 目标像素坐标
    val stretch: Boolean,
)

internal fun ninePatchAxisSegments(
    divs: List<Int>,     // 已重标定到 painter 像素坐标
    srcLen: Int,         // painter 该轴全长
    dstLen: Float,
): List<NinePatchSeg>
```

1. 边界表 `b = [0] + (divs 排序、钳位 [0,srcLen]、去重) + [srcLen]`；
   相邻界对成段 `[b_i, b_{i+1})`，**i 奇数 = stretch 段**、偶数 = 固定段；
   `b_i == b_{i+1}` 零长段产出、绘制期跳过。
2. **固定段 dst 长 = 源段长**（1 文件 px = 1 设备 px，不随 dstLen 伸缩——
   即验收条款「divs 固定区按原生 px 绘制」的代码化身）；stretch 段共享
   `max(dstLen − Σ固定段长, 0)`，按各自源段长比例分配。
3. **冠不压缩条款** [canonical]：`Σ固定 > dstLen` 时拉伸段全取 0、固定段
   **仍取自然长**——超出部分交外层 `clipToBounds` 裁掉（裁的是渐层尾/
   底缘收边，非蕾丝实纹：6048/6190 蕾丝点阵集中在顶 ~40% ≈ 101 源 px 内）。
   固定段永不缩放。
4. 某轴无任何 stretch 段（0 除/divs 退化钳成空）→ 该轴退化为单段
   `[0, srcLen, 0, dstLen, stretch=true]`（底图槽位语义：铺满优于空洞）。
5. dst 边界取累计 float（相邻段共享同一边界值 → 段间无缝无叠；
   不做 roundToInt——整像素舍入会引入半像素缝）。

实例展开（unit test 锚值）：750×253、divs=[0,750]×[251,253]——
- x 轴：段列 `[(0,0,0,0,F),(0,750,0,dstW,S),(750,750,0,0,F)]` ≡ 单拉伸全幅；
- y 轴 dstLen=423：`[(0,251, 0,251, F),(251,253, 251,423, S)]`（冠 251 自然高，
  拉伸 2 源行灌 172px 粉底）；
- y 轴 dstLen=241：`[(0,251, 0,251, F),(251,253, 251,251, S)]`（拉伸段零高，
  冠下端 10px 越界靠 clip）。

### P-3 `paintDecorNinePatch` 修饰符语义 [canonical]

```kotlin
fun Modifier.paintDecorNinePatch(
    painter: Painter,
    spec: NinePatchSpec?,
    /** spec 缺席/不可用回落路径的 raw .9.png 引导环内缩信号（=1px contentInset） */
    ninePatch: Boolean = false,
): Modifier
```

- 实现：`clipToBounds().drawBehind {}`——与 `paintDecorBackground` 同族
  零测量路径，`Modifier.paint` 禁令不破。
- draw 闭包内：
  1. `iw/ih = painter.intrinsicSize` 非有限或 ≤0、或 `spec == null` →
     `drawDecorCover(painter, Alignment.BottomCenter,
     contentInset = if (ninePatch) 1f else 0f, fitWidth = false,
     fillBounds = true)` 返回（=v6 观感兜底；`ninePatch` 形参仅喂回落支路）；
  2. divs 重标定：`rx = iw/spec.srcWidth`、`ry = ih/spec.srcHeight`，
     `divsP = divs.map { (it * r).roundToInt() }`（coil inSample 防御；
     `rx/ry` 非有限或 ≤0 → 同回落）；
  3. `xSegs/ySegs = ninePatchAxisSegments(divsP, painterLen, dstLen)`；
  4. 逐 cell（`for (ys in ySegs) for (xs in xSegs)`，零长 src/dst 格跳过）：
     `sx = dstW_i/srcW_i`、`sy = dstH_i/srcH_i`；
     `clipRect(xs.dstStart, ys.dstStart, xs.dstEnd, ys.dstEnd) {`
     `translate(left = xs.dstStart − xs.srcStart*sx,
     top = ys.dstStart − ys.srcStart*sy) {`
     `with(painter) { draw(Size(iw*sx, ih*sy)) } } }`。
- **分段路径零 contentInset**——npTc 成品位图无引导环（§0-4），divs 即
  全位图坐标；引导环内缩只属于回落支路（raw .9.png 才可能带环）。
- painter 类型不做任何探测/解包（裁决 b）：`Painter.draw(size)` 委托链
  内禀处理一切包装形态（含转场 CrossfadePainter——切片的是显示态本身）。
- `internal` 直测单元：`ninePatchAxisSegments`（P-2）、`parseNinePatchChunk`
  （P-0）均在 commonTest 断言面内。

---

## 4. 域划分与契约

| 域 | 文件 | 契约 |
|---|---|---|
| N | `core/themepack/ThemePack.kt`、`core/themepack/ThemePackParser.kt` | N-1..N-3 |
| S | `core/themepack/ThemePackStore.kt` | S-1..S-3 |
| T | `ui/theme/Theme.kt` | T-1 |
| R | `ui/pixel/NinePatchSpec.kt`（新）、`ui/pixel/PixelEffects.kt` | R-1..R-4 |
| B | `ui/components/AppScaffold.kt` | B-1 |
| — | `ui/components/MiniPlayerSlot.kt` | **零改动**（裁决 e） |
| 测 | commonTest `TestZipBuilder`/`ThemePackParserTest`/`ThemePackStoreTest` + 新 `ui/pixel/NinePatchSpecTest.kt`；`src/test/RealPackSmokeTest` | §5 |

### 域 N：模型与 npTc 解析挂接

**N-1** `ThemePack.kt`：
- `ThemePackDecorAsset`（锚：`class ThemePackDecorAsset(`）构造尾加
  `val ninePatch: NinePatchSpec? = null`；
- `ThemePackManifest`（锚：`val decor: Map<String, String> = emptyMap(),`）
  紧随其后加
  `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap(),`
  [canonical 键名]，KDoc 注「v7：npTc 元数据物化快照；encodeDefaults=false
  空图不落键；缺席键由 load 期补齐，schemaVersion 不升」；
- `ThemePack`（锚：`val decorPaths: Map<String, String>,`）加
  `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap()`；
- import 增 `io.github.aimkiray.meowsync.ui.pixel.NinePatchSpec`（单向依赖
  与 `PixelColorScheme` 先例同向）。

**N-2** `ThemePackParser.kt`：发射环装件点（唯一性引文锚：
`ThemePackDecorAsset(decorFileName(key, entry.normalized), bytes),`）改：

```kotlin
ThemePackDecorAsset(
    decorFileName(key, entry.normalized),
    bytes,
    ninePatch = if (isNinePatchName(entry.normalized)) {
        parseNinePatchChunk(bytes)
    } else {
        null
    },
)
```

- 仅 `.9.png` 名件参与解析（准入已被 NINE_PATCH_STEMS 收口为
  nav_bg/mini_player_bg 两链）；npTc 缺席/校验失败 → `ninePatch=null`，
  资产照常发射——「伪 .9.png」回落策略在发射侧即闭环。
- `MAX_DECOR_BYTES` 可见性 `private` → `internal`（S-2 补齐尺寸闸复用同一
  阈值，单一事实源）。

**N-3** 语义注记：`mini_player_bg` 亦会带 meta 落盘（不消费，裁决 e）——
`decorNinePatch` 键域 = 「发射件中带 npTc 者」的全集，非仅 nav_bg。

### 域 S：ThemePackStore

**S-1** import 写清单（锚：`decor = decorRel,`）：manifest 构造加
`decorNinePatch = decorNinePatchMap,`——其值 = `draft.decor` 中
`ninePatch != null` 键的 `键 → meta` 图（`LinkedHashMap` 与 decorRel 同序）。
`schemaVersion = 2` 不动（字段自描述，缺席即待补齐）。

**S-2** load 期内存补齐（锚：`val decorPaths = manifest.decor` 过滤链尾
`.mapValues { (dir / it.value).toString() }` 之后、`ThemePack(` 构造之前）：

```kotlin
// v7：npTc 元数据 = manifest 物化 + 存量包内存补齐（派生数据不回写 theme.json）。
// 只读补齐：字段缺席本身即触发器——手改 manifest/任意 vintage 快照均自愈；
// 读败/解析 null → 键缺席（渲染回落），不阻断装载。
val decorNinePatch = manifest.decorNinePatch
    .filterKeys { it in decorPaths }
    .toMutableMap()
for ((key, rel) in manifest.decor) {
    if (key in decorNinePatch || key !in decorPaths) continue
    if (!rel.lowercase().endsWith(".9.png")) continue
    val size = fs.metadataOrNull(dir / rel)?.size ?: continue
    if (size > ThemePackParser.MAX_DECOR_BYTES) continue
    val spec = runCatching {
        parseNinePatchChunk(fs.read(dir / rel) { readByteString() })
    }.getOrNull() ?: continue
    decorNinePatch[key] = spec
}
```

- `ThemePack(` 构造传入 `decorNinePatch = decorNinePatch`。
- 触发判据 = **meta 键覆盖检查**（非 schemaVersion 比较）；`.9.png` 全无
  解析产物的包每次 load 复读该小件，可接受（`lastLoaded` 会话内缓存兜底）。
- 不回写、不升版本（裁决 a）。

**S-3** 不变项：`decorPaths` 三重过滤（`decor/` 前缀 / `..` / exists）与
GENERIC_GATE 指纹闸**先于**补齐运行——补齐只读「实际会被暴露」的键。

### 域 T：Theme.kt 装配

**T-1** `PixelDecor` 构造（唯一性引文锚：`navBgPath = it.decorPaths["nav_bg"],`）
紧随其后加一行：`navBgNinePatch = it.decorNinePatch["nav_bg"],`
——`remember(pack)` 键完备性不变（decorNinePatch 随 pack 快照同源进出；
键集已被装载侧过滤，meta 不会超过资产存活键）。

### 域 R：ui/pixel

**R-1** 新文件 `ui/pixel/NinePatchSpec.kt`：`NinePatchSpec`（P-1
[canonical]）+ `parseNinePatchChunk`（P-0 [canonical]）+ `NinePatchSeg` /
`ninePatchAxisSegments`（P-2 [canonical]）。纯 Kotlin + okio ByteString/
Buffer（该包 `PixelEffects.kt` 已引 `okio.Path`——okio 在 commonMain 依赖面）。

**R-2** `PixelEffects.kt`：
- `PixelDecor`（唯一性引文锚：`val navBgPath: String? = null,`）加
  `val navBgNinePatch: NinePatchSpec? = null`——KDoc「nav_bg 九点分段元
  数据（npTc）；null → `paintDecorNinePatch` 走 fillBounds 回落」。
- 新增 `fun Modifier.paintDecorNinePatch(...)`（P-3 [canonical] 签名/回落
  语义）；插点建议：`drawDecorCover` 私有函数之后、`pixelDecorBackdrop`
  之前（同族绘制函数聚簇）。
- 新增 import：`androidx.compose.ui.unit.IntSize` 已在则免、
  `androidx.compose.ui.graphics.drawscope.clipRect`（`translate`/`Size`/
  `roundToInt` 已在）。
- `paintDecorBackground`/`drawDecorCover` 签名与实现**零改动**；`fillBounds`
  保留（裁决 d）——其 KDoc 尾注补「v7 起生产调用点迁至
  `paintDecorNinePatch` 回落支路」一句，不删不改逻辑。
- `PixelDecor` KDoc 中 `navBgPath` 行注更新为「底栏整列带底图——npTc
  九点分段铺满 MiniPlayer 槽+TabBar+手势垫」。

**R-3** 不做项声明：不把 `mini_player_bg` 接入九点路径（裁决 e）；
不改 `pixelDecorBackdrop`/`pixelScanline`/胶囊 Cover 路线。

**R-4** `NinePatchSpec.kt` 与 `PixelEffects.kt` 的拆分边界：凡不依赖
Compose 运行时的纯件（模型/块解析/分段几何）全部归前者——commonTest
可脱离 UI 初始化单测；`paintDecorNinePatch` 作为唯一 Compose 挂点留后者。

### 域 B：AppScaffold.kt 带容器几何

**B-1** bottomBar lambda 内：

1. `navBg` 订阅链**逐字不动**（`wantDeltaChrome.first` 暖缓存 + Success
   门控 + `?.let` 进出组语义 [硬约束]）。其后新增纯数据读取：
   `val navBgSpec = LocalPixelDecor.current.navBgNinePatch`
   （不入订阅链、无解码成本）。

2. 内层 `Column` 承载带图（唯一性引文锚：`exit = ExitTransition.None,`
   之后的内容 lambda 内 `Column {` + `MiniPlayerSlot(` 两行邻接块）：

```kotlin
Column(
    Modifier
        .fillMaxWidth()
        // v7 #1：nav_bg 九点带整列重画——冠顶=MiniPlayer 槽顶、粉底灌底至
        // 手势垫，胶囊浮于带内（QQ 原生合带语义）。绘制门=appliedDeltaChrome
        // .first：nav_bg 可见 ⟺ TabBar 已挂载；非 home/Expanded/未解码成功/
        // sheet 帧恒透明零 nav_bg（v6 语义不回归）
        .then(
            if (navBg != null && appliedDeltaChrome.first) {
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
                // 透出列底九点带（父级 drawBehind 先绘、天然垫底）
                .then(
                    if (navBg == null) {
                        Modifier.background(PixelColors.pxSurface)
                    } else {
                        Modifier
                    },
                )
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

3. TabBar 带容器原 `paintDecorBackground(...)` 整支删除（含
   `anchor`/`ninePatch`/`fillBounds=true` 实参与其注释块），按上式改为
   `navBg == null → pxSurface` 单向兜底。`navigationBarsPadding()` 原位
   保留（垫区在列内、被列图覆盖——父级 drawBehind 铺满全列，胶囊-带间
   与垫区均无壁纸缝）。
4. import：`paintDecorBackground` 本文件不再使用（删）；增
   `paintDecorNinePatch`、`LocalPixelDecor`/`Alignment`/`PixelColors` 已在
   则免。

- 语义不变量复核：
  - sheet 路由 → 外层 `AnimatedVisibility(!sheetActive)` 不组内容 →
    列图同帧消亡（exit=None 瞬时隐藏）；
  - 非 TabBar 路由 → `appliedDeltaChrome.first=false` → 列恒透明；
  - Expanded → `first=false`（NavRail 不占底槽）→ MiniPlayer 通栏维持
    v6 壁纸透底；
  - 转场窗口：pop→home 时 want 级订阅提前暖图（解码大概率在 RESUMED 前
    就位）、applied 落定帧带+图同框出现；反向退出时订阅与绘制门同帧
    失效、带容器回落 pxSurface 收缩——与 v6 退出逐帧一致；
  - `appliedDeltaChrome` 全部动画参数不动；`isBottomBarEmpty` 函数本体
    保留；HomeTabBar/触摸目标/语义不动。

---

## 5. 测试规格

**commonTest `TestZipBuilder.kt` 增**（canonical 签名）：

```kotlin
/**
 * 程序合成含 npTc 的 PNG 夹具（签名 + IHDR + npTc + IEND；npTc 按 P-0
 * 混合端序逐字段写；CRC 写占位——解析不校 CRC；无 IDAT 亦合法，
 * 解析不触及像素数据）。版权红线：夹具字节程序生成，不进真实包素材。
 */
fun pngNinePatch(
    width: Int,
    height: Int,
    xDivs: IntArray,
    yDivs: IntArray,
    colorType: Int = 2,
): ByteString
```

**commonTest 新文件 `ui/pixel/NinePatchSpecTest.kt`**（纯函数直测
`parseNinePatchChunk`/`ninePatchAxisSegments`，P-0/P-2 [canonical] 逐值钉）：
1. `npTc 正解 - 6190 实参形态`：`pngNinePatch(750,253, intArrayOf(0,750),
   intArrayOf(251,253))` → `srcWidth=750/srcHeight=253/xDivs=[0,750]/
   yDivs=[251,253]`；
2. `npTc 校验负面 - 无块/奇数 divs/越界 divs/非 PNG`：分别给纯 PNG
   （无 npTc）、numYDivs=3（奇数）、xDivs=[0,9999]（越界）、`"x".encodeUtf8()`
   → 均返回 null；
3. `npTc 边界 - 0 除轴与贴边 divs`：`yDivs=intArrayOf()` 合法解析（0 除轴
   由分段兜底）；`xDivs=[0,750]` 贴满宽不判越界；
4. `分段 - 整列形态`：divs=[251,253]、srcLen=253、dstLen=423f → 固定段
   `dst 0→251f`（**1:1 自然高钉死**）、拉伸段 `src 251→253 / dst 251→423f`；
5. `分段 - 矮带不压缩条款`：dstLen=241f → 固定段仍 `dst 0→251f`
   （冠零压缩——越界靠 clip）、拉伸段 `dstStart==dstEnd==251f`；
6. `分段 - 全幅拉伸轴`：divs=[0,750]、srcLen=750、dstLen=1080f → 唯一有效
   段 `dst 0→1080`（两端零长固定段产出但绘制期跳过）；
7. `分段 - 多对 divs 按源比分摊`：divs=[100,200,400,500]、srcLen=600、
   dstLen=800f → 段序 F/S/F/S/F、Σ固定=400、拉伸余量 400 按 100:200
   分摊（133.33…/266.66…，±0.01）；
8. `分段 - 无拉伸段轴退化铺满`：divs=空表 → 单段 `[0,srcLen,0,dstLen,S]`；
9. `分段 - divs 钳位与去重`：越界/倒挂项在解析层已被拦，分段层再对
   钳位 [0,srcLen] 与相邻等值去重补一道（手改 manifest 防御路径）。

**commonTest `ThemePackParserTest.kt` 新增用例**（夹具走
`pngNinePatch(750,253,…)`）：
10. `npTc 解析 - nav_bg 九点元数据随资产发射`：inner 含
    `res/drawable-xhdpi/skin_minibar_bg.9.png`=合成件 →
    `d.decor.getValue("nav_bg").ninePatch` 非空，逐字段断言
    `srcWidth=750/srcHeight=253/xDivs=[0,750]/yDivs=[251,253]`；
11. `npTc 校验失败 - ninePatch=null 且资产照发`：`skin_minibar_bg.9.png`
    内容为坏 npTc 合成件 → `decor["nav_bg"]` 键在、`ninePatch==null`；
12. `npTc 非 .9 名件不解析`：`res/drawable-xhdpi/minibar_album_default.png`
    （mini_cover 胜出件）发射后 `ninePatch==null`——解析仅在
    `isNinePatchName` 为真时触发。

**commonTest `ThemePackStoreTest.kt` 新增用例**：
13. `npTc 物化 - import→manifest→load 全链`：import 后
    `manifest.decorNinePatch["nav_bg"]` 就位且 `manifest.schemaVersion==2`
    （不升）；load → `pack.decorNinePatch["nav_bg"]` 同值；
14. `npTc 存量包补齐 - 无 meta manifest 读落盘件重导`：复用 `writeV1Pack`
    手写「`decor` 持 `decor/nav_bg.9.png` 键、无 `decorNinePatch` 字段」
    形态 + 落盘合成九点件 → load 后 `pack.decorNinePatch["nav_bg"]` 就位
    （v1→v2 色板迁移与补齐同帧串行，两路径互不干扰）；
15. `npTc 补齐负面`：落盘 `nav_bg.9.png` 为非 PNG 字节 → 键缺席不崩、
    `decorPaths` 仍暴露路径（渲染回落）；theme.json 不被回写（读回
    manifest 仍无 `decorNinePatch` 键——只读补齐钉死）；
16. `npTc meta 与 decorPaths 一致`：删 decor 文件后
    `pack.decorNinePatch` 不持死键（键集按存活过滤）。

**`src/test/.../RealPackSmokeTest.kt` 增补断言**（assume 语义不动）：
17. `d.decor.getValue("nav_bg").ninePatch` 非空：`srcWidth=750`、
    `srcHeight=253`、`xDivs=[0,750]`、`yDivs=[251,253]`；
18. `d.decor.getValue("mini_player_bg").ninePatch`：`srcWidth=642`、
    `srcHeight=90`、`xDivs=[0,2]`、`yDivs=[0,90]`（记录但不消费——钉 meta
    管线完整性）。

**`AppScaffoldLogicTest`：零改动**（`isBottomBarEmpty`/`showsHome*` 签名
不动；本批无新纯逻辑入壳层——列图存在性由结构与双门控共同保证）。

---

## 6. 验收标准（逐条可验证）

| # | 判据 | 量化/验证法 |
|---|---|---|
| A1 | 蕾丝冠纵向零压缩 | 分段绘制：y 轴固定段 dst 长 == 源段长（251px 实参），sy=1.0 恒成立；横向单拉伸段 `sx=dstW/srcW`（MIX Flip ≈1.44 铺全幅）。单测 §5-4/6 钉死；真机截屏复核蕾丝点阵纵横比=源图节奏 |
| A2 | 粉底带覆盖整列底栏 | nav_bg 承载于内层 Column：`drawBehind` 范围 = MiniPlayer 槽+TabBar+手势垫整列实测高；胶囊-带间无壁纸缝（胶囊圆端透出的像素 = 粉底带，非 main_bg）。uiautomator/截屏复核 1917..2340 区间无壁纸色带 |
| A3 | 无 MiniPlayer（空队列）带区铺满且不腰斩不压缩 | 列=TabBar+垫（≈241px）：冠 251px 顶锚定、拉伸段高 0、下端 10px 越界靠 clip（裁渐层尾非蕾丝，§0-5/P-2-3）；单测 §5-5 钉死 |
| A4 | 非 home 路由与 sheet 路由不回归 | `appliedDeltaChrome.first=false` 列恒透明；`!sheetActive` 外层 AV 不组内容 → 底槽零 nav_bg 像素；Expanded/NavRail 底部通栏维持 v6 壁纸透底 |
| A5 | 资产缺席/解码未成功回落不变 | `navBg==null` → 列透明 + TabBar 带 pxSurface 兜底；spec==null/解析失败/intrinsic 非法 → fillBounds 兜底（=v6 观感）；像素主题默认路径（PixelDecor.None）零变化 |
| A6 | Success 门控与暖缓存语义不动 | `navBg` 订阅链逐字保留（`wantDeltaChrome.first`+`State.Success`）；路径存在≠激活；Loading 帧维持 pxSurface 兜底、Success 帧切皮肤 |
| A7 | 单测可断言单元齐备 | `parseNinePatchChunk`（P-0 校验正负面）、`ninePatchAxisSegments`（P-2 含不压缩条款）、Parser 发射挂接、Store 物化+补齐+负面、RealPack 实值钉——§5 编号 1–18 全绿 |
| A8 | 硬约束复核 | 无 `Modifier.paint`；commonMain 无 Android-only API（npTc 解析=okio 纯字节走查，渲染=纯 DrawScope）；触控 ≥48dp 与 contentDescription 不动；iOS 同型零接线 |

---

## 7. 回归面清单（实现后逐条走查）

| # | 面 | 预期 |
|---|---|---|
| R1 | pop→home 转场窗口 | RESUMED 前底槽保持壁纸透底（applied 门不提前画粉带）；落定帧带+图同框展开 |
| R2 | home→子页转场 | 列图同帧收笔；TabBar 带 pxSurface 回落随 shrink 消失（与 v6 逐帧一致） |
| R3 | MiniPlayer 有无翻转 | 槽高 182↔0 随内容早退；列图分段逐帧自适应（冠恒顶锚、拉伸段吸收），无接缝跳变 |
| R4 | nav_bg=navigation_bg 兜底包 | 全透明件照常分段绘制（像素全透明——视觉同 v6），无破版 |
| R5 | 存量包首启 | load 期补齐一次（读 1–2 个小件）；`theme.json` 不被改写 |
| R6 | 手改 manifest | meta 坏值/死键不暴露路径、不崩；分段层钳位去重兜底（§5-9） |
| R7 | Expanded 旋屏切换 | Compact↔Expanded 翻转时 `first` 翻转 → 带图即灭即起，无残帧 |
