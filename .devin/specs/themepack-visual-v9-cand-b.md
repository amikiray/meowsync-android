# themepack-visual-v9-cand-b：胶囊 MiniPlayer 封面—左帽同心定位规格

基线：HEAD `73c00a5`（v8 圆封面已推送）。审计输入：`.devin/specs/themepack-visual-v9-audit.md`。
诉求：胶囊态 MiniPlayer 正圆封面左半圆与胶囊外框左圆帽弧度**等距**——环缝全局恒定。
参照设备：MIX Flip 1080×2340（density ≈3.25，屏宽 ≈332dp < `AdaptiveWidths.List`）。
本规格自足：实施者按 [canonical] 契约执行单点修改即可，无需追问。

---

## 1. 现状核对（独立几何复算——全部自源码逐参数推出，非转述审计）

### 1.1 槽与胶囊几何（`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/components/MiniPlayerSlot.kt`）

- 槽外壳：`Box(Modifier.fillMaxWidth().then(三态分支).drawWithContent{…})`——链上**无高度约束、无 padding**，槽尺寸 = (W, 最高子节点高)。
- 胶囊底图（仅 `capsule != null` 时挂）：`Spacer(Modifier.matchParentSize().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(percent = 50)).paintDecorBackground(capsule.second, anchor = Alignment.CenterEnd, ninePatch = …))`。
  - `matchParentSize` 为 BoxScope 非测量修饰——Spacer 取槽实测尺寸 W×H，不贡献测量。
  - `padding` 后绘制/裁剪区 = x∈[8, W−8]、y∈[4, H−4]。
  - `clip(RoundedCornerShape(percent = 50))` 把该区裁成**药丸**：两端为正半圆帽，帽半径 = 区高/2。
- `paintDecorBackground`（`ui/pixel/PixelEffects.kt`）= `clipToBounds().drawBehind{ drawDecorCover(…) }`——**纯绘制、零测量贡献**；Cover 保纵横比裁剪 + `CenterEnd` 锚。推论：胶囊可见轮廓 = clip 药丸边，**与主题包资产内禀尺寸/是否自带圆帽无关**；资产只填内部，左帽弧即 clip 边。
- 内容高度 H：由 `MiniPlayerContent` → common `MiniPlayer` 外层 `Box(Modifier.fillMaxWidth())` 诸子取 max——进度线（3dp+胶囊态 top 4dp=7dp / 非胶囊 3dp）、内容 Box `height(56.dp)`、seek 带 16dp、挂件 20dp → **H=56**。
- **∴ 胶囊区** = x∈[8, W−8]、y∈[4,52]，高 48dp；**左帽 = 圆心 O=(32,28)、R=24 的正半圆**（帽心 = 内缩 8 + 半径 24）。右帽对称圆心 (W−32,28)。

### 1.2 内容行与封面几何（`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayer.kt`）

- 内容层：`Box(Modifier.align(Alignment.Center).fillMaxWidth().height(56.dp).combinedClickable(…), contentAlignment = Alignment.Center)`——56dp 满槽高、子节点居中。
- 行：`Row(Modifier.centeredMaxWidth(AdaptiveWidths.List).padding(start = if (capsuleActive) 20.dp else 12.dp, end = 12.dp), verticalAlignment = CenterVertically)`。
  - `centeredMaxWidth(cap)`（`ui/adaptive/AdaptiveLayout.kt`）= `fillMaxWidth → wrapContentWidth(Center) → widthIn(max=cap) → fillMaxWidth` ⇒ 行宽 = min(W, 720dp) 水平居中；记行左缘 rowLeft = max(0, (W−720)/2)。
  - 行内容起点 = rowLeft + start。
- 行子项：`TrackCover(Modifier.size(40.dp), steps = if (capsuleActive) 0 else 2, shape = miniCoverShape(capsuleActive))`（胶囊态 = `CircleShape`）→ `Spacer(12dp)` → `Column(weight(1f))`（marquee 曲名 + caption 艺人）→ `PixelIconButton`（play）→ `PixelIconButton`（next）。
  - `PixelIconButton`（`ui/pixel/PixelButton.kt`）：外层 `sizeIn(minWidth=48.dp, minHeight=48.dp)`、内层默认 `size(48.dp)` → 每钮占 **48×48dp**。
  - 行高 = max(封面 40, 文本列 ~30, 钮 48, 钮 48) = **48dp** → 在 56 盒内居中 → 行 y∈[4,52]；封面 40 在行内 CenterVertically → **封面 y∈[8,48]，圆心 y=28**——与帽心纵坐标原已相等（双重居中：行对盒居中 + 封面对行居中，行高 ≥40 时结论对行高不敏感）。
  - **封面圆心 Cx = rowLeft + start + 20**（40dp 正圆，r=20）。
- 胶囊态现状（W≤720 → rowLeft=0）：start=20 → **C=(40,28)** 对 O=(32,28)，Δx=8dp、Δy=0。

### 1.3 错距定量（沿帽心 O 射线求环缝 g(θ) = R − |O→封面圆交点|）

- θ=180°（正左）：封面左缘 x=20、帽左缘 x=8 → g=**12dp**。
- θ=135°（左上 45°）：射线参数化与圆 (x−40)²+(y−28)²=400 求交，距帽心 t≈13.53 → g≈**10.5dp**。
- θ=90°（正上）：x=32 与封面圆交于 y=28−√(400−64)≈9.67 → g=24−18.33≈**5.7dp**。
- 环缝在左半圆扫描 5.7→10.5→12dp「上窄下宽」喇叭形——即用户所报，与审计数一致（本规格独立复算命中）。

### 1.4 「等距」语义的几何裁决

- 两曲线逐向等距 ⟺ 封面左半圆是帽圆的**等距平行曲线**。圆的等距线（offset curve）仍是圆且**必同心**——这是古典微分几何事实：半径 r 圆的法向 d-偏移 = 半径 r+d 同心圆。
- 等价射线表述：g(θ) 对左半圆全部 θ 恒定 ⟺ 封面圆上每点到 O 距离恒为 r ⟺ **封面圆心 C=O**。
- **∴ 同心圆是唯一解**。半径钉死（v8 契约：封面 r=20 与帽 R=24 同族、环缝 4dp），故唯一自由量是圆心：C 须 =(32,28)。纵向已等（28=28）；横向 Cx = rowLeft + start + 20 = 32 ⇒ **start = 12 − rowLeft**，W≤720 时 **start=12**。
- 唯一性排除「半量修补」（start=16：g 仍 4.4→8dp 不等）与「调尺寸补位置」（等距与半径无关，偏心如故）。

### 1.5 宽屏（rowLeft>0）判定

- 同心条件要求 start = 12 − rowLeft；W>720 时右端为负——**行内 padding 无法表达**。
- 可行补救只有「封面脱离居中列、锚回槽缘」或「行不限宽」——前者令封面与文本列在 Expanded 窗距持续拉大（封面贴屏缘、文本在 720 列内），后者违反 `AdaptiveWidths.List` 明示的「MiniPlayer 内容行」契约。
- 边界事实：W=720 时 rowLeft=0 → 同心仍成立；缺陷仅现于 W>720（Expanded/平板横屏），且 v4 起即有（旧 20dp 同受此 caveat）。
- **裁决：分析在范围内、修复不在本批**——记录为既有 caveat，本批代码零改宽屏路径。

### 1.6 连锁面评估（封面左移 8dp 的波及推导）

- **文本列**：起点 = rowLeft+start+52 → 72→64（Compact）；列宽 = weight(1f) 分配 = 行宽 − start − 12 − 40 − 12 − 96 → **start−8 ⇒ 列宽 +8dp**（marquee 略增可视宽，纯受益）。
- **play/next 钮**：两钮在行右端、由 `end=12dp` 与自身 48dp 锚定——**坐标逐位不变**（审计「文本列/按钮随 Row 整体左移 8dp」对按钮不成立；weight 列吸收全部位移）。
- **进度线**：胶囊态 `padding(top = 4.dp).padding(start = 38.dp, end = 38.dp)`——槽缘锚定、与行 padding 零耦合。同心后其与封面弧最近距：x=38 处封面圆顶 y=28−√(400−36)≈8.92，带底 y=7 → **净隙 ≈1.9dp（原偏心态该点净隙 ≈1.1dp——非但不碰反而加宽）**。
- **seek 手势带**：`align(TopCenter).fillMaxWidth().height(16.dp)` 挂外层 Box——fraction = x/外盒宽，与行 padding 零耦合 → 映射不变；带区与封面上缘（y∈[8,16]）的重叠窗随封面平移 8dp，但「点按 seek vs 行内 tap/长按」语义逐位照旧。
- **pendant 挂件**：`align(TopEnd).padding(end = 14.dp).height(20.dp)` 挂外层 Box → 零影响；封面反而更远。
- **点击/语义**：`combinedClickable` 挂 56dp 内容 Box → 行 gutter 区本就可点，封面位移不改可点域；`contentDescription`/`progressBarRangeInfo`/`setProgress` 语义零改。
- **`capsuleActive` 门控表达式**：零改；修改后仍被进度线 padding、`steps`、`shape` 三处消费 → 无未使用告警。
- **RTL 对称性（勘察新得）**：帽心对称为 (32,28)/(W−32,28)，start 方向感知——RTL 下封面落 end 侧、圆心 W−32 = 右帽心 → **同心不变量双向成立**（旧 20dp 在 RTL 同样偏 8dp，本修复两向同愈）；`CenterEnd` 锚与 progress/pendant 均走 start/end 一致 API，镜像自洽。

---

## 2. 缺陷 → 修复对照

| # | 缺陷（现状） | 修复（目标态） |
|---|---|---|
| D1 | 封面圆心 (40,28) 与左帽心 (32,28) 横偏 8dp → 左半圆环缝 5.7–12dp 非等距 | start 20→12 → 圆心重合 (32,28)，环缝恒 R−r=**4dp** 全局等距 |
| D2 | 行内注释仍在辩护 v4 方形封面弦约束 x_min≈18.73——v8 `CircleShape` 起封面为正圆，该约束与 20dp 取值已失效过期 | 注释改写为同心圆语义，保留 v4 弦约束溯源说明（见 [canonical]） |
| D3 | `if (capsuleActive) 20.dp else 12.dp` 双支残留——修复目标下两支同为 12dp，条件成死码 | 收敛为无条件 `start = 12.dp`（非胶囊态本就 12dp=全站行缘基准，零行为差） |

含于性自检（同心目标态）：封面圆任意点距帽心 ≤ r=20 < R=24 → **整圆含于左帽圆内**；封面左缘 x=12 ≥ 胶囊左缘 8、上缘 y=8 ≥ 4 → 不出胶囊区。v4 弦约束本为方角服务，圆形以同心包含判据取代且更简。

---

## 3. 开放点裁决（含落选方案）

| 开放点 | 裁决 | 理由 |
|---|---|---|
| 「等距」是否同心圆唯一解 | **是** | 圆的等距平行曲线必为同心圆（§1.4）；任何 (Δx,Δy)≠0 都使 g(θ) 非常值 |
| start 收敛为无条件 12 还是保留条件分支 | **无条件 `start = 12.dp`** | 双支同值即死码；保留分支留「两态应有别」的错误暗示与漂移面；审计纪律同向 |
| 抽 `miniCoverStartPadding(capsuleActive)` 纯函数供单测 | **不抽** | 收敛后是常量 12dp——无可测变元，假测试钉不住几何；几何契约由注释承载（仓内 `miniCoverShape`/`miniSeekTargetMs` 先例均抽「有变元的门控」，常数不在此列） |
| 宽屏 rowLeft>0 同心 | **本批不修** | 需负 padding 或拆列，二者皆违约（§1.5）；v4 起既有 caveat，验收面限 W≤720 |

**落选方案**：

- **E-A 封面 `offset(x = −8.dp)`/graphicsLayer 平移、行 padding 保 20**：视觉等价但留 8dp 死 padding + 魔法负偏移；`offset` 虽随移触控/语义，布局流仍按 20 占位——同一结果、更差的可维护性与可推导性。落。
- **E-B 动帽不动图（槽内缩 8→16 使帽心追上封面 x=40）**：反转职责（内容迁就外壳才是本架构方向）；胶囊 8dp 呼吸边是全站浮丸边距基准，且进度线 38dp 内缩（≈8 边距+帽径校准）、pendant end=14 均钉在现帽几何上——动帽连锁面远大于本改。落；亦违审计硬约束「MiniPlayerSlot 胶囊底图几何不动」。
- **E-C 封面脱 Row、改挂内容 Box `align(CenterStart)+padding(start=12)`**：宽屏虽可保同心，但封面与文本列在 Expanded 彻底脱离（封面贴屏缘、文本在 720 居中列），破坏「封面—曲名」相邻性这一更深契约。落。
- **E-D 调封面尺寸替代调位置**：等距要求同心，与半径无关；任何偏心下改 r 只改缝宽不改非恒性。落（几何上不可行）。
- **E-E start=16 折中**：g 仍 4.4→8dp 渐变，非等距。落。

---

## 4. [canonical] 契约（逐字节）

**唯一编辑处**：`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayer.kt`，`MiniPlayerBody` 内 `Row(modifier = Modifier.centeredMaxWidth(AdaptiveWidths.List)` 之后的注释块与 padding 调用。

**old_string**（逐字，含缩进与全角标点——引文唯一性命中）：

```kotlin
                    // v5 §0#1 + v6 §5#7：start 按 capsuleActive 门控——
                    // 胶囊态 20dp 守左帽弦约束 x_min≈18.73dp（槽 56dp 内
                    // 胶囊 y=4..52 → R=24、帽心 (32,28)；封面 y=8..48 →
                    // dy=20 → x_min=32−√(24²−20²)≈18.73——18 仍探出
                    // ~0.73dp），封面左角不探出左半圆；非胶囊态回落 12dp
                    // = 全站行缘基准；宽屏下随 centeredMaxWidth 内列偏移
                    // 自然失效
                    .padding(start = if (capsuleActive) 20.dp else 12.dp, end = 12.dp),
```

**new_string**（逐字替换为）：

```kotlin
                    // v9 §0：同心圆定位——胶囊 clip 药丸左帽 = 正半圆
                    //（槽内缩 h8/v4 → 帽心 (32,28)、R=24）；40dp 正圆
                    // 封面圆心 = (rowLeft+start+20, 28)，start=12 →
                    // 圆心 (32,28) 与帽心重合，左半圆环缝恒 R−r=4dp
                    // 全局等距（等距弧对圆族唯一解 = 同心圆；纵心本已
                    // 同为 y=28）。v4 的 20dp 是方形封面左角弦约束
                    // x_min=32−√(24²−20²)≈18.73 的取值——v8 CircleShape
                    // 起封面为正圆，包含判据改同心 r≤R，弦约束失效；
                    // 非胶囊态 12dp = 全站行缘基准，双支收敛门控消除。
                    // 宽屏 centeredMaxWidth 内列偏移下帽心在屏缘而封面
                    // 随行内列——同心失效为 v4 起既有 caveat（本批不修）
                    .padding(start = 12.dp, end = 12.dp),
```

**附随不变量（执行者自检清单）**：

- import 面零改：`padding`/`dp` 已 import；`capsuleActive` 仍被同文件进度线 padding、`steps = if (capsuleActive) 0 else 2`、`shape = miniCoverShape(capsuleActive)` 三处消费——无未使用告警。
- 除上述块外 `MiniPlayer.kt` 零字节改动；`MiniPlayerSlot.kt`、`CoverImage.kt`、双端 `ComponentsPlatform.*.kt`、构建脚本全部零改。
- 禁 `Modifier.paint`、禁新增依赖、禁 `graphicsLayer`/`offset` 类位移替代——修复只能落在 padding 字面值。

---

## 5. 域划分

| 域 | 文件 | 改动 |
|---|---|---|
| W5 MiniPlayer 内容行 | `app/…/feature/player/MiniPlayer.kt` | **唯一改动**：Row start padding 双支收敛 12dp + 注释重写为同心语义 |
| 槽外壳/胶囊底图 | `app/…/ui/components/MiniPlayerSlot.kt` | 零改——clip 药丸是同心参照系本体，动则全盘校准失效 |
| 封面绘制管线 | `app/…/ui/components/CoverImage.kt`（`TrackCover`/`CoverImage`/`outlineBorder`） | 零改——`shape=CircleShape`、`steps` 门控、1dp 描边已在位 |
| 平台转发 | `app/src/main/…/ui/components/ComponentsPlatform.android.kt`、`app/src/iosMain/…/ComponentsPlatform.ios.kt` | 零改——双 actual 同形转发 common `MiniPlayer`，common 单点即双端同型 |
| 自适应设施 | `app/…/ui/adaptive/AdaptiveLayout.kt` | 零改——`centeredMaxWidth`/`AdaptiveWidths.List=720` 是既有契约 |
| 测试 | `app/src/commonTest/…` | 零新增（§6 述理）；既有用例全绿为准入 |

---

## 6. 测试规格

### 6.1 可单测面（JVM/commonTest 直跑）

本改不引入新纯逻辑（改动 = 字面量 + 注释），**无新增用例义务**；以下为回归钉，必须全绿：

- `MiniPlayerCoverShapeTest`——`miniCoverShape(true)=CircleShape`/`(false)=null`：确认圆封面通路未动。
- `MiniPlayerSeekTest`——`miniSeekTargetMs` 换算/禁用口径：seek 数学与行布局解耦的旁证。
- `AdaptiveLayoutTest`——`centeredSideInset`/`AdaptiveWidths.List=720.dp`：本规格几何依赖的两个常量钉（rowLeft 公式与 720 边界）。
- 执行：`./gradlew :app:testDebugUnitTest`（commonTest 经 android 宿主 JUnit）；编译门 `:app:compileDebugKotlinAndroid`。iOS 侧有工具链时 `:app:compileKotlinIosSimulatorArm64`（或 framework link）验证同型——改动在 commonMain，无双端分叉面。

### 6.2 真机目检面（device/emulator，主题包装载态）

- **胶囊态环缝**：`mini_player_bg` 解码 Success 下，封面左半圆↔胶囊左帽环缝在正左、左上 45°、正上三采样向均应 ≈4dp（MIX Flip ≈13px）——目测应呈均匀细环而非喇叭口；封面不得探出胶囊左缘（左缘 x=12 ≥ 8）。
- **非胶囊态**：无 `mini_player_bg` 或 Loading/Error 回落——封面左缘 = 行缘 12dp、`steps=2` 像素切角照旧，与基线截图**逐像素一致**（本改对该态是零行为差）。
- **右半锚定回归**：play/next 钮与右缘间距、进度线骑胶囊上缘、pendant TopEnd 位——与基线截图叠图应零差。
- **seek 回归**：胶囊态在带区点按/横拖 → `dragValue`/pending 钉位与松手落点正常；封面顶区点按仍 seek（带区覆盖语义不变）、封面下区点击仍展开 player。
- **宽屏记录项**（非验收阻断）：窗口 >720dp 时封面随内列右移、不再贴左帽——v4 起既有 caveat，截图存档即可。
- **RTL 抽查**（如可切语言）：镜像下封面应与右帽同心（本修复方向对称，双向同愈）。

---

## 7. 验收标准

1. W≤720dp 窗口、胶囊激活：封面圆心与左帽心同为 (32,28) 槽坐标——环缝三向采样均等 ≈4dp（±1px 渲染容差），封面全圆含于胶囊内。
2. 非胶囊态行缘 12dp 与基线零差；胶囊态 play/next 钮坐标与基线零差；文本列左端起 64（原 72）且列宽 +8dp。
3. `grep "20.dp else 12.dp"`、`grep "18.73"` 于 `app/src` 内零残留（溯源叙述除外——new_string 内保留的一行为有意溯源）；`if (capsuleActive) 20.dp` 死码消除。
4. `:app:testDebugUnitTest` 全绿；`:app:compileDebugKotlinAndroid` 通过；无新增 import/依赖；未用 `Modifier.paint`/`offset`/`graphicsLayer` 位移路径。
5. `MiniPlayerSlot.kt` 零字节差——胶囊内缩/clip/锚定/九图判定原样。

## 8. 回归面清单（逐项核对无差或差异已批准）

| 面 | 预期 |
|---|---|
| 胶囊底图（8/4 内缩 + 50% clip + CenterEnd + ninePatch 旗标） | 零改 |
| 进度线胶囊内缩 top4/start=end=38、非胶囊通栏 | 零改；与封面弧净隙反增至 ≈1.9dp |
| seek 手势带（通栏 16dp 顶对齐、fraction=外盒宽比、点按/横拖/长按放行三态机、semantics `setProgress`） | 零改 |
| pendant 挂件（TopEnd、end14、高 20、Success 门控、随早退消亡） | 零改 |
| play/next PixelIconButton（48dp×2、end=12 锚右缘、Loader 自旋 graphicsLayer） | 坐标逐位不变 |
| 文本列（marquee+caption、weight(1f)） | 起点 72→64、宽 +8dp——已批准差异（纯受益） |
| `combinedClickable` 展开/长按 `TrackMenuSheet` | 零改 |
| `capsuleActive` 门控（Success 判定、steps/shape/进度线三消费点） | 表达式零改、无未使用告警 |
| `miniCoverShape`/`steps`/`placeholderPath`/`MINI_COVER_PX` | 零改 |
| 显隐链（`MINI_PLAYER_HIDDEN_ROUTES`、`queueState.current==null` 早退、空槽高 0、nav_bg 透出三态） | 零改 |
| 像素态 MiniPlayer 全链 | 逐位零差（start 本就 12） |
| 宽屏 `centeredMaxWidth` 行为 | 既有 caveat 照旧，文档化不修 |
| iOS actual/双端同型 | 经 common 单点自动同愈 |
| 既有测试（CoverShape/Seek/AdaptiveLayout/PlayerLayoutLogic 等） | 全绿 |
