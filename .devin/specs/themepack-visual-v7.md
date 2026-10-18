# 规格：主题包视觉修复 v7 —— nav_bg npTc 九点分段渲染 + 底栏整列带容器（定稿）

状态：实施规格（定稿——cand-a 为基，并入 cand-b 的 densityScale 与偏移自洽闸；候选稿作废）。
输入权威 = `.devin/specs/themepack-visual-v7-audit.md`（MIX Flip 1080×2340、density≈2.63；
qq10006048 / qq10006190 实件逐字节复核）。与 v6 及更早批次冲突处以本文为裁决。
全部改动在 commonMain，iOS 零接线跟随。

基线：HEAD `71f7d2d`。

**锚点约定**：落点以「文件 + 符号/注释锚 + 唯一性引文」定位；不预测行号。

**沿用纪律**（硬性约束）：
- 禁用 `Modifier.paint`；装饰绘制只走 `clip`/`clipToBounds().drawBehind`/`drawWithContent`
  （分段渲染在其内叠加 `clipRect`+`translate`，同族零测量路径）。
- 皮肤资产消费恒 `AsyncImagePainter.State.Success` 门控；路径存在 ≠ 激活。
- nav_bg **订阅**门控保持 `wantDeltaChrome.first` 暖缓存；`appliedDeltaChrome`
  动画/可见性语义不动（本批新增**绘制**门亦取 `appliedDeltaChrome.first`，见 §2-c）。
- 非 TabBar 路由底槽恒透明零 nav_bg；sheet 路由（player/queue/lyrics/onboarding/login）
  整槽隐藏；`isBottomBarEmpty` 函数本体保留（AppScaffoldLogicTest 直接断言）。
- 触控目标 ≥48dp；Role/contentDescription 不丢；commonMain 不引 Android-only API。
- 九点解析纯 Kotlin/平台无关（commonTest 可跑）；渲染侧不取 `ImageBitmap`（见 §2-b）。

---

## 0. 实件复核（逐字节+逐像素，实现前必读）

| # | 条目 | 实测值 |
|---|---|---|
| 0-1 | `skin_minibar_bg.9.png`（=nav_bg 胜出件） | 6190: 95443B；6048: 21708B。IHDR 750×253、colortype=2（RGB 无 alpha）。块序 `IHDR | npOl(24) | npTc | IDAT×n | IEND` |
| 0-2 | 其 npTc | numX=2/numY=2/numColors=2；偏移字段 **LE**（xDivsOff=32/yDivsOff=40/colorsOff=48）；divs/padding/colors **BE**：xDivs=[0,750]、yDivs=[251,253]、padding=(0,0,251,0)、colors=[0x1,0x1] |
| 0-3 | `npOl` 共存 | 24B 光学边界块；本管线不消费 |
| 0-4 | **位图无引导环**（逐像素验证） | 四缘全是粉系内容像素；xDivs 尾值 750 == 图宽 → divs 覆盖**全位图坐标**。现有「`.9.png`→contentInset=1 剥环」启发式对该件每缘吃 1px 真内容；**分段路径零内缩**（剥环仅保留在回落支路） |
| 0-5 | 固定区精确高度 | yDivs=[251,253] → 固定区 y∈[0,251) = **251px**；拉伸区 = 末 2 行 |
| 0-6 | `navigation_bg.9.png`（链尾兜底） | 750×140 全透明；divs=[748,750]×[138,140] |
| 0-7 | `mini_player_bg.9.png`（胶囊） | 642×90；divs=[0,2]×[0,90]、paddingRight=640。meta 随管线落盘但**渲染层不消费**（裁决 e） |
| 0-8 | 密度语义 | 资产目录 `drawable-xhdpi` → densityScale=2.0；MIX Flip 屏 2.63 → fixedScale=1.315，冠高 251×1.315≈330px；整列底栏 ≈423px（MiniPlayer 槽 182 + TabBar 189 + 手势垫 52）≈ QQ「迷你条+底栏合带」设计尺寸 |

**渲染规则推论**：
- R-a：npTc 在场 → 全位图坐标，**不再套 1px 引导环内缩**；
- R-b：divs 单位 = 源 px；固定段按 `fixedScale`（屏 density ÷ densityScale）折算设备 px；
- R-c：QQ 原生语义 = 横向全幅拉伸铺满、纵向顶冠（251px 固定）自然高、底缘 2 源行拉伸灌底。

---

## 1. 缺陷→修复对照

| # | 缺陷 | 修复决策 | 落点域 |
|---|---|---|---|
| 1 | nav_bg `fillBounds` 双轴独立拉伸（sx≈1.44/sy≈0.96）→ 蕾丝纵向压扁 | 新增 npTc 真九点分段渲染：divs 分片、固定段按 fixedScale 自然尺寸（**零压缩**）、拉伸段吸收余量 | R / N |
| 2 | nav_bg 仅铺 TabBar 带（241px），胶囊区透壁纸、胶囊底-带顶 ~20px 壁纸缝 | 带容器几何改**整列**（内层 Column：MiniPlayer 槽+TabBar+手势垫同一垫底），胶囊浮于粉底带内（QQ 原生） | B |
| 3 | 九点拉伸区无数据来源（v6 仅按 `.9.png` 后缀剥 1px 环） | npTc 导入期解析 → manifest `decorNinePatch` 物化 → load 期对存量包**内存补齐**（只读、不回写） | N / S / T |
| 4 | 裁边启发式对无环成品件吃真内容 | 分段路径全位图坐标、零内缩（R-a） | R |

---

## 2. 开放点裁决（已择定，落选方案备查）

### a) npTc 解析落点 → **导入期解析 + manifest 物化 + load 期内存补齐（只读不回写）**

- `ThemePackParser` 发射环在 decor 字节已在内存时同步解析 npTc（零 IO，
  且 entry 路径的密度限定词 `drawable-xhdpi` 在此唯一存续 → 记入
  `densityScale`），产物挂 `ThemePackDecorAsset.ninePatch` 并物化进
  `ThemePackManifest.decorNinePatch`（`ignoreUnknownKeys=true` +
  `encodeDefaults=false` → 新旧 reader 双向兼容，空图不落键）。
- `ThemePackStore.load()` 对「decor 键落盘名 `.9.png` 且 manifest 无 meta」的
  **存量包**读落盘件重解析补齐到运行时模型——**只在内存补齐，不回写
  theme.json、不动 schemaVersion**（缺席即待补齐，自描述）；补齐侧密度
  限定词已丢失，恒取 `2.0f`（审计语料 nav_bg/mini_player_bg 均为 xhdpi；
  偏离仅致冠高偏差，不破版）。
- 落选：纯绘制期读文件头（组合期同步 IO 违反 UI 层纪律）；不回补的纯导入期
  （存量包修复落空）；补齐+回写+schemaVersion=3（派生数据落盘无新信息，
  徒增原子写路径）。

### b) 分段渲染 → **逐格 `clipRect + translate + painter.draw(整图×该格缩放)`（Painter 类型不可知）**

- 每 cell 计算 `sx=dstW_i/srcW_i`、`sy=dstH_i/srcH_i`，`clipRect(dstCell)` 内
  `translate(left=dstStart−srcStart·sx, top=dstStart−srcStart·sy)` 后
  `with(painter){ draw(Size(iw·sx, ih·sy)) }`——格内被 clip 出的区域即所需
  分片。≤9 格、纯 DrawScope 原语。
- 理由：零 painter 类型探测（AsyncImagePainter/BitmapPainter/CrossfadePainter
  通吃，**转场 crossfade 中间帧也正确切片**）；不耦合 coil 内部类型；无
  `drawImage` 的 srcOffset/srcSize 像素对齐面；iOS 同型零分支。
- **inSample 防御**：coil 抽样解码致 intrinsic ≠ spec 源尺寸 → divs 按
  `iw/spec.srcWidth`、`ih/spec.srcHeight` 重标定到 painter 坐标后再分段。
- 落选：`Success.painter as? BitmapPainter` + `drawImage` 逐段——类型 cast
  在非位图/转场包装形态下退回 fillBounds（压缩观感回闪）。

### c) 带容器几何 → **内层 Column（MiniPlayer 槽+TabBar+手势垫）整列单绘；绘制门 = `appliedDeltaChrome.first`**

- `AnimatedVisibility(visible = !sheetActive)` 内容 lambda 的内层 `Column`
  承载 `paintDecorNinePatch`；TabBar 带容器退回「`navBg == null` → pxSurface」
  纯底色兜底；MiniPlayer 槽区不另绘底（其透出语义让列底图自然透上）。
- **绘制门取 `appliedDeltaChrome.first`**（闸后挂载态），与订阅门
  `wantDeltaChrome.first` 分工：订阅提前暖图、绘制与 TabBar 挂载同帧同闸。
  不变量：`nav_bg 可见 ⟺ TabBar 已挂载`——严格可逐帧核对；pop→home 转场
  窗口不提前画粉带；退出帧与 v6 逐帧一致。
- 几何封闭性：空队列（槽高 0，列=TabBar+垫 ≈241px）冠顶锚定、拉伸段 0 高、
  冠下端超界交 clipToBounds（裁渐层尾非蕾丝）；差量 chrome 过渡逐帧自适应；
  Expanded/NavRail `first=false` → 不绘且 want 级订阅不发——MiniPlayer 通栏
  维持 v6 壁纸透底。
- 落选：「TabBar 带保持 + 槽区另绘延伸」——两段绘制接缝协调点×2，槽高波动
  时分段缝跳变。

### d) `fillBounds` 参数 → **保留**（分段路径的唯一回落形态；非 npTc 资产最优铺满）

### e) `MiniPlayerSlot.navBgActive` 透出语义 → **零改动**（透出物自然由壁纸变列底粉带；非 home 透出壁纸逐值保持）；`mini_player_bg` meta 落盘但渲染层不消费（其 divs=[0,2] 微拉伸语义贴不齐通栏宽，胶囊维持 Cover+CenterEnd 药丸裁切已决路线）

---

## 3. 跨域契约 `[canonical]`

### P-0 npTc 块格式与校验 [canonical]

PNG 结构：`8B 签名` + 块序列 `[len u32BE][type 4B][data][crc u32BE]`（**不校验 CRC**）。
`npTc`（type 字节 `6E 70 54 63`）data 布局（自 data 起点；已对 6048/6190/
mini_player/navigation_bg 四件逐字节核验）：

| 偏移 | 字段 | 类型/端序 |
|---|---|---|
| 0 | wasDeserialized | u8 |
| 1 | numXDivs | u8 |
| 2 | numYDivs | u8 |
| 3 | numColors | u8 |
| 4 | xDivsOffset | u32 **LE** |
| 8 | yDivsOffset | u32 **LE** |
| 12 | padding L/R/T/B | i32 **BE** ×4（读而不消费） |
| 28 | colorsOffset | u32 **LE** |
| xDivsOffset | xDivs | numXDivs × u32 **BE** |
| yDivsOffset | yDivs | numYDivs × u32 **BE** |
| colorsOffset | colors | numColors × u32 **BE**（读而不消费） |

解析器：`internal fun parseNinePatchChunk(bytes: ByteString, densityScale: Float): NinePatchSpec?`
（新文件 `ui/pixel/NinePatchSpec.kt`；放 ui.pixel 守 `core.themepack → ui.pixel`
单向依赖，`PixelColorScheme` 先例——themepack 侧只做调用）。

校验（任一失败 → null，资产照常发射、渲染回落，**不影响导入成败**）：
1. PNG 签名 8B 前缀匹配；首块必须为 IHDR，取其 w/h 为 `srcWidth/srcHeight`（>0）；
2. 块走查只做表头跳读（len/type/skip data+crc），遇 `npTc` 取 data、遇 `IEND`
   或流尽为止；单块 len 越界即中止判 null；
3. `npTc` data `len ≥ 32`；偏移自洽闸：`xDivsOffset == 32`、
   `yDivsOffset == 32 + 4·numXDivs`、`colorsOffset == 32 + 4·(numXDivs+numYDivs)`
   且各 `off + 4·num ≤ data.size`（端序读错的损坏件在此被拦）；
4. `numXDivs`/`numYDivs` 均**偶数**（允许 0——该轴无拉伸段，P-2-4 兜底）；
   divs 序列**严格递增**、`s_i < e_i`、每项 ∈ `[0, srcDim]`；
5. padding/colors 读而不消费；`npOl`/`npLb` 块忽略；
6. `densityScale` 非有限或 ≤0 → 按 `2.0f` 计（防御手改 manifest/调用方传错）。

端序按上表唯一解释（四件实料全同构），不做多端序探测组合。

### P-1 数据模型与 manifest 键 [canonical]

```kotlin
/**
 * npTc 九点元数据（aapt 成品 .9.png：位图无引导环，divs 为全位图坐标）。
 * 固定段渲染语义：源段长 × fixedScale（屏 density ÷ densityScale），不随目标区伸缩。
 */
@Serializable
data class NinePatchSpec(
    val srcWidth: Int,
    val srcHeight: Int,
    val xDivs: List<Int>,       // 可拉伸区间对 [s0,e0, s1,e1, …]（全位图源坐标）
    val yDivs: List<Int>,
    val densityScale: Float,    // 源 drawable 密度桶 px/dp（xhdpi=2f，P-4）
)
```

- 落点：`ui/pixel/NinePatchSpec.kt`（模型+解析器+分段算法单文件收口）。
- `ThemePackDecorAsset` 加 `val ninePatch: NinePatchSpec? = null`；
  `ThemePackManifest` 加 `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap()`
  （**canonical 键名**，键 = decor 槽名，与 manifest.decor 键域同源；空图不落键；
  `schemaVersion` 恒 2）；
  `ThemePack` 加 `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap()`；
  `PixelDecor` 加 `val navBgNinePatch: NinePatchSpec? = null`（消费侧仅 nav_bg 一槽）。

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
    fixedScale: Float,   // 屏 density ÷ spec.densityScale
): List<NinePatchSeg>
```

1. 边界表 `b = [0] + (divs 排序、钳位 [0,srcLen]、去重) + [srcLen]`；相邻界对成段
   `[b_i, b_{i+1})`，**i 奇数 = stretch 段**、偶数 = 固定段；`b_i == b_{i+1}`
   零长段产出、绘制期跳过。
2. **固定段 dst 长 = 源段长 × fixedScale**；stretch 段共享
   `max(dstLen − Σ固定段dst长, 0)`，按各自源段长比例分配。
3. **冠不压缩条款** [canonical]：`Σ固定dst长 > dstLen` 时拉伸段全取 0、固定段
   **仍取自然长**——超出部分交外层 `clipToBounds` 裁掉（裁渐层尾/底缘收边，
   非蕾丝实纹：蕾丝点阵集中在顶 ~40%）。固定段**永不缩放**。
4. 某轴空 divs 或钳位去重后**有效拉伸段源长总和为 0**（奇数段无
   srcLen>0 者）→ 该轴退化为单段 `[0, srcLen, 0, dstLen, stretch=true]`
   （底图槽位语义：手改 manifest 全钳空形态不留未绘缝——铺满优于空洞）。
5. dst 边界取累计 float（相邻段共享同一边界值 → 无缝无叠；不做 roundToInt）。

实例展开（unit test 锚值）：750×253、divs=[0,750]×[251,253]、fixedScale=1.315f——
- x 轴：唯一有效段 `(0,750, 0,dstW, S)`（两端零长固定段产出但绘制期跳过）；
- y 轴 dstLen=423：`[(0,251, 0,330.065, F),(251,253, 330.065,423, S)]`；
- y 轴 dstLen=241：`[(0,251, 0,330.065, F),(251,253, 330.065,330.065, S)]`
  （拉伸段零高、冠下端越界靠 clip）。

### P-3 `paintDecorNinePatch` 修饰符语义 [canonical]

```kotlin
fun Modifier.paintDecorNinePatch(
    painter: Painter,
    spec: NinePatchSpec?,
    /** spec 缺席/不可用回落路径的 raw .9.png 引导环内缩信号（=1px contentInset） */
    ninePatch: Boolean = false,
): Modifier
```

- 实现：`clipToBounds().drawBehind {}`——零测量路径，`Modifier.paint` 禁令不破。
- draw 闭包内：
  1. `iw/ih = painter.intrinsicSize` 非有限或 ≤0、或 `spec == null` →
     `drawDecorCover(painter, Alignment.BottomCenter,
     contentInset = if (ninePatch) 1f else 0f, fitWidth = false,
     fillBounds = true)` 返回（=v6 观感兜底；`ninePatch` 形参仅喂回落支路）；
  2. divs 重标定：`rx = iw/spec.srcWidth`、`ry = ih/spec.srcHeight`
     （非有限或 ≤0 → 同回落）；`divsP = divs.map { (it·r).roundToInt() }`；
  3. `fixedScale = density / spec.densityScale`（density = DrawScope 本作用域
     `density`，px/dp）；
  4. `xSegs/ySegs = ninePatchAxisSegments(divsP, painterLen, dstLen, fixedScale)`；
  5. 逐 cell（`for (ys in ySegs) for (xs in xSegs)`，零长 src/dst 格跳过）：
     `clipRect { translate { with(painter) { draw(Size(iw·sx, ih·sy)) } } }`。
- **分段路径零 contentInset**；painter 类型不做探测（裁决 b）。
- `internal` 直测单元：`parseNinePatchChunk`（P-0）、`ninePatchAxisSegments`
  （P-2）均在 commonTest 断言面内。

### P-4 密度表 [canonical]

`internal fun drawableDensityScale(normalized: String): Float`——按 zip entry
规范化路径的目录段取值：`drawable-xxxhdpi→3f`、`drawable-xxhdpi→3f`、
`drawable-xhdpi→2f`、`drawable-hdpi→1.5f`、`drawable-mdpi→1f`、
`drawable`/未识别桶 → `1f`。Store 补齐路径（限定词已丢失）恒取 `2.0f`。

---

## 4. 域划分与契约

| 域 | 文件 | 契约 |
|---|---|---|
| A | `ui/pixel/NinePatchSpec.kt`（新）、`ui/pixel/PixelEffects.kt`、`ui/components/AppScaffold.kt` | A-1..A-4 |
| B | `core/themepack/ThemePack.kt`、`core/themepack/ThemePackParser.kt`、`core/themepack/ThemePackStore.kt`、`ui/theme/Theme.kt` | B-1..B-4 |
| — | `ui/components/MiniPlayerSlot.kt` | **零改动**（裁决 e） |
| 测 | `commonTest` 夹具+三测试类+新 `NinePatchSpecTest`；`src/test/RealPackSmokeTest` | §5 |

### 域 A：渲染与带容器

**A-1** `NinePatchSpec.kt`（新）：`NinePatchSpec`（P-1 [canonical]）+
`parseNinePatchChunk`（P-0 [canonical]）+ `drawableDensityScale`（P-4
[canonical]）+ `NinePatchSeg`/`ninePatchAxisSegments`（P-2 [canonical]）。
纯 Kotlin + okio（`PixelEffects.kt` 已引 okio，commonMain 依赖面在场）。

**A-2** `PixelEffects.kt`：
- `PixelDecor`（锚：`val navBgPath: String? = null,`）加
  `val navBgNinePatch: NinePatchSpec? = null`（KDoc「nav_bg 九点分段元数据；
  null → paintDecorNinePatch 走 fillBounds 回落」）；
- 新增 `paintDecorNinePatch`（P-3 [canonical] 签名/回落语义）；
- `paintDecorBackground`/`drawDecorCover`/`fillBounds` 签名与实现**零改动**
  （fillBounds KDoc 尾注补「v7 起生产调用点迁至 paintDecorNinePatch 回落支路」）；
- `navBgPath` KDoc 更新为「底栏整列带底图——npTc 九点分段铺满 MiniPlayer 槽
  +TabBar+手势垫」。

**A-3** `AppScaffold.kt` bottomBar lambda：
1. `navBg` 订阅链**逐字不动**（`wantDeltaChrome.first` + Success 门控 +
   `?.let` 进出组语义）。其后新增纯数据读取：
   `val navBgSpec = LocalPixelDecor.current.navBgNinePatch`（不入订阅链）。
2. 内层 `Column`（锚：`exit = ExitTransition.None,` 之后内容 lambda 内的
   `Column {` + `MiniPlayerSlot(` 邻接块）承载带图：

```kotlin
Column(
    Modifier
        .fillMaxWidth()
        // v7：nav_bg 九点带整列重画——冠顶=MiniPlayer 槽顶、粉底灌底至手势垫，
        // 胶囊浮于带内（QQ 原生合带语义）。绘制门=appliedDeltaChrome.first：
        // nav_bg 可见 ⟺ TabBar 已挂载；非 home/Expanded/未解码成功/sheet 帧
        // 恒透明零 nav_bg（v6 语义不回归）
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

3. TabBar 带容器原 `paintDecorBackground(...)` 整支删除（含 `anchor`/
   `ninePatch`/`fillBounds=true` 实参与其注释块），按上式改为
   `navBg == null → pxSurface` 单向兜底；`navigationBarsPadding()` 原位保留
   （垫区在列内、被列图覆盖）。
4. import：`paintDecorBackground` 本文件不再使用（删）；增
   `paintDecorNinePatch`；`LocalPixelDecor`/`Alignment`/`PixelColors` 已在则免。

**A-4** 不做项声明：不把 `mini_player_bg` 接入九点路径；不改
`pixelDecorBackdrop`/`pixelScanline`/胶囊 Cover 路线；`MiniPlayerSlot` 零改动。

### 域 B：模型与 npTc 管线

**B-1** `ThemePack.kt`：
- `ThemePackDecorAsset`（锚：`class ThemePackDecorAsset(`）构造尾加
  `val ninePatch: NinePatchSpec? = null`；
- `ThemePackManifest`（锚：`val decor: Map<String, String> = emptyMap(),`）
  紧随其后加 `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap(),`
  [canonical 键名]，KDoc 注「v7：npTc 元数据物化快照；encodeDefaults=false
  空图不落键；缺席键由 load 期补齐，schemaVersion 不升」；
- `ThemePack`（锚：`val decorPaths: Map<String, String>,`）加
  `val decorNinePatch: Map<String, NinePatchSpec> = emptyMap()`；
- import 增 `io.github.aimkiray.meowsync.ui.pixel.NinePatchSpec`（单向依赖
  与 `PixelColorScheme` 先例同向）。

**B-2** `ThemePackParser.kt`：发射环装件点（锚：
`ThemePackDecorAsset(decorFileName(key, entry.normalized), bytes),`）改：

```kotlin
ThemePackDecorAsset(
    decorFileName(key, entry.normalized),
    bytes,
    ninePatch = if (isNinePatchName(entry.normalized)) {
        parseNinePatchChunk(bytes, drawableDensityScale(entry.normalized))
    } else {
        null
    },
)
```

- 仅 `.9.png` 名件参与解析；npTc 缺席/校验失败 → `ninePatch=null`，资产
  照常发射（「伪 .9.png」回落策略在发射侧闭环）。
- `MAX_DECOR_BYTES` 可见性 `private` → `internal`（S-2 补齐尺寸闸复用同一
  阈值，单一事实源）。

**B-3** `ThemePackStore.kt`：
- import 写清单（锚：`decor = decorRel,`）：manifest 构造加
  `decorNinePatch = <draft.decor 中 ninePatch != null 键的 键→meta 图>`
  （LinkedHashMap 与 decorRel 同序）；`schemaVersion` 恒 2。
- load 期内存补齐（锚：`decorPaths` 过滤链 `.mapValues` 之后、`ThemePack(`
  构造之前）：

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
        parseNinePatchChunk(fs.read(dir / rel) { readByteString() }, 2.0f)
    }.getOrNull() ?: continue
    decorNinePatch[key] = spec
}
```

- `ThemePack(` 构造传入 `decorNinePatch = decorNinePatch`。
- 触发判据 = meta 键覆盖检查（非 schemaVersion）；`.9.png` 全无解析产物的
  包每次 load 复读该小件，`lastLoaded` 会话内缓存兜底。
- 不变项：`decorPaths` 三重过滤 + GENERIC_GATE 指纹闸**先于**补齐——补齐
  只读「实际会被暴露」的键。

**B-4** `Theme.kt`：`PixelDecor` 构造（锚：`navBgPath = it.decorPaths["nav_bg"],`）
紧随其后加 `navBgNinePatch = it.decorNinePatch["nav_bg"],`——`remember(pack)`
键完备性不变。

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

**commonTest 新文件 `ui/pixel/NinePatchSpecTest.kt`**：
1. `npTc 正解 - 6190 实参形态`：`pngNinePatch(750,253, intArrayOf(0,750),
   intArrayOf(251,253))` + densityScale=2f →
   `srcWidth=750/srcHeight=253/xDivs=[0,750]/yDivs=[251,253]/densityScale=2f`；
2. `npTc 校验负面`：纯 PNG（无 npTc）/numYDivs=3（奇数）/xDivs=[0,9999]越界/
   `"x".encodeUtf8()`/偏移不自洽（yDivsOffset≠32+4·numX）→ 均 null；
3. `npTc 边界 - 0 除轴与贴边`：`yDivs=intArrayOf()` 合法解析；
   `xDivs=[0,750]` 贴满宽不判越界；
4. `分段 - 整列形态`：divs=[251,253]、srcLen=253、dstLen=423f、
   fixedScale=1.315f → 固定段 `dst 0→330.065±0.01`、拉伸段 `330.065→423`；
5. `分段 - 矮带不压缩条款`：dstLen=241f → 固定段仍 `dst 0→330.065`、
   拉伸段 `dstStart==dstEnd==330.065`；
6. `分段 - 全幅拉伸轴`：divs=[0,750]、srcLen=750、dstLen=1080f → 唯一有效
   拉伸段 `0→1080`；
7. `分段 - 多对 divs 按源比分摊`：divs=[100,200,400,600]、srcLen=700、
   dstLen=800f、fixedScale=1f → 段序 F/S/F/S/F、拉伸余量 400 按 100:200
   分摊（133.33/266.67 ±0.01）；
8. `分段 - 无拉伸段轴退化铺满`：divs=空表 → 单段 `[0,srcLen,0,dstLen,S]`；
9. `分段 - 钳位与去重`：越界/倒挂项在分段层再被钳位 [0,srcLen] 与相邻
   等值去重（手改 manifest 防御路径）。

**commonTest `ThemePackParserTest.kt` 新增用例**：
10. `npTc 解析 - nav_bg 九点元数据随资产发射`：`skin_minibar_bg.9.png`=
    合成件 → `decor["nav_bg"].ninePatch` 非空逐字段断言，densityScale=2f；
11. `npTc 密度表 - hdpi 折 1.5`：同件挪 `drawable-hdpi/` → densityScale=1.5f；
12. `npTc 校验失败 - ninePatch=null 且资产照发`：坏 npTc 合成件 →
    `decor["nav_bg"]` 键在、`ninePatch==null`；
13. `npTc 非 .9 名件不解析`：`minibar_album_default.png` → `ninePatch==null`。

**commonTest `ThemePackStoreTest.kt` 新增用例**：
14. `npTc 物化全链`：import 后 `manifest.decorNinePatch["nav_bg"]` 就位且
    `manifest.schemaVersion==2`；load → `pack.decorNinePatch["nav_bg"]` 同值；
15. `npTc 存量包内存补齐`：手写「decor 持 `decor/nav_bg.9.png` 键、无
    `decorNinePatch` 字段」形态 + 落盘合成九点件 → load 后
    `pack.decorNinePatch["nav_bg"]` 就位（densityScale=2f）；读回 manifest
    仍无 `decorNinePatch` 键（**只读补齐钉死**）；
16. `npTc 补齐负路径`：落盘件非 PNG → 键缺席不崩、`decorPaths` 仍暴露路径；
17. `meta 与 decorPaths 一致`：删 decor 文件后 `decorNinePatch` 不持死键。

**`src/test/.../RealPackSmokeTest.kt` 增补断言**（assume 语义不动）：
18. `d.decor.getValue("nav_bg").ninePatch`：`srcWidth=750`/`srcHeight=253`/
    `xDivs=[0,750]`/`yDivs=[251,253]`/`densityScale=2f`；
19. `d.decor.getValue("mini_player_bg").ninePatch`：`srcWidth=642`/
    `srcHeight=90`/`xDivs=[0,2]`/`yDivs=[0,90]`（记录但不消费——钉 meta
    管线完整性）。

**`AppScaffoldLogicTest`：零改动**。

---

## 6. 验收标准（逐条可验证）

| # | 判据 | 量化/验证法 |
|---|---|---|
| A1 | 蕾丝冠纵向零压缩 | 固定段 dst 长 = 源段长 × fixedScale（6190 实参 251×1.315≈330px）；横向单拉伸段 sx=dstW/srcW。单测 §5-4/6 钉死；真机截屏蕾丝点阵比例=源图节奏×1.315 |
| A2 | 粉底带覆盖整列底栏 | nav_bg 承载于内层 Column：drawBehind 范围 = MiniPlayer 槽+TabBar+手势垫整列高；胶囊-带间无壁纸缝（胶囊圆端透出像素 = 粉底带） |
| A3 | 空队列带区铺满不腰斩不压缩 | 列=TabBar+垫（≈241px）：冠 330px 顶锚定、拉伸段 0 高、超界 clip（裁渐层尾）；单测 §5-5 钉死 |
| A4 | 非 home 路由与 sheet 路由不回归 | `appliedDeltaChrome.first=false` 列恒透明；sheet 外层 AV 不组内容；Expanded/NavRail 底部通栏维持 v6 壁纸透底 |
| A5 | 资产缺席/解码未成功回落不变 | `navBg==null` → 列透明 + TabBar 带 pxSurface 兜底；spec==null/解析失败/intrinsic 非法 → fillBounds 兜底（v6 观感）；像素主题零变化 |
| A6 | Success 门控与暖缓存语义不动 | `navBg` 订阅链逐字保留；路径存在≠激活 |
| A7 | 单测齐备 | §5 编号 1–19 全绿 |
| A8 | 硬约束 | 无 `Modifier.paint`；commonMain 无 Android-only API；触控 ≥48dp；iOS 同型零接线 |

---

## 7. 回归面清单（实现后逐条走查）

| # | 面 | 预期 |
|---|---|---|
| R1 | pop→home 转场窗口 | RESUMED 前底槽保持壁纸透底（applied 门不提前画粉带）；落定帧带+图同框展开 |
| R2 | home→子页转场 | 列图同帧收笔；TabBar 带 pxSurface 回落随 shrink 消失（v6 逐帧一致） |
| R3 | MiniPlayer 有无翻转 | 槽高 182↔0 随内容早退；分段逐帧自适应（冠恒顶锚、拉伸段吸收），无接缝跳变 |
| R4 | nav_bg=navigation_bg 兜底包 | 全透明件照常分段绘制（视觉同 v6），无破版 |
| R5 | 存量包首启 | load 期内存补齐一次（读 1–2 个小件）；`theme.json` 不被改写 |
| R6 | 手改 manifest | meta 坏值/死键不暴露路径、不崩；分段层钳位去重兜底 |
| R7 | Expanded 旋屏切换 | `first` 翻转 → 带图即灭即起，无残帧 |
| R8 | coil inSample/转场 | 抽样解码重标定正确；CrossfadePainter 中间帧分段照常 |
