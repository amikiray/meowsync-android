# 规格（定稿）：themepack-visual-v9 —— 胶囊封面与左帽同心定位

状态：实施规格（定稿——cand-a 为规格源；cand-b 同构候选作废。
并入 cand-b 补充事实：`start` 为方向感知 padding——RTL 布局下封面
自动与右帽同心，本修复对 LTR/RTL 双向同愈；该语义并入注释草案）。

基线：HEAD `73c00a5`（v8 推送后）。输入：`themepack-visual-v9-audit.md`。
设备参照：MIX Flip 1080×2340（density ≈3.25，屏宽 ≈332dp < `AdaptiveWidths.List`=720dp →
`centeredMaxWidth` 不产生内列偏移，行缘 = 槽缘）。

用户诉求（原文）：「圆形的左半圆弧度没有和外框弧度等距，使用ctoflow的流程细致的修复」。
诉求裁决：胶囊态 MiniPlayer 的正圆封面（R20）左半圆与胶囊左圆帽（R24 正半圆）之间环缝须
**全局等距**——两圆环缝逐角恒定的唯一几何解是同心圆（内圆为外圆的全向内缩 ≡ 同心），
故本批把封面圆心挪至帽心 (32,28)；同心后环缝恒 `24−20 = 4dp`。仅胶囊态几何变化。

---

## 1. 现状核对（独立逐参数重算，引文唯一性命中）

### 1.1 胶囊几何（`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/components/MiniPlayerSlot.kt`）

- 槽 Box：`Modifier.fillMaxWidth()` 链上**零 padding**（v3 §1 评审增补：胶囊底图挂内层首子），
  三态分支 `capsule != null -> Modifier` / `navBgActive -> Modifier` / `else -> pxSurface 底`。
- 胶囊底图首子：
  `Spacer(Modifier.matchParentSize().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(percent = 50)).paintDecorBackground(capsule.second, anchor = Alignment.CenterEnd, ninePatch = capsule.first.endsWith(".9.png")))`。
- 槽高推导：槽 Box 无高度约束 → 由 `MiniPlayerContent`（→ `MiniPlayer`）实测撑高 = 内容
  Box `height(56.dp)` → `matchParentSize` Spacer = 56×W → 内缩后胶囊区 **x∈[8, W−8]、
  y∈[4, 52]，宽 W−16、高 48**。
- `RoundedCornerShape(percent = 50)` → 角半径 = min(宽, 高)×50% = **24dp**；左帽 = 正半圆，
  **帽心 (8+24, 4+24) = (32, 28)，R_cap = 24**。**复核属实**（审计同值）。

### 1.2 封面几何（`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayer.kt`）

- 外层 `Box(Modifier.fillMaxWidth())` → 内容 Box
  `Modifier.align(Alignment.Center).fillMaxWidth().height(56.dp).combinedClickable(…)`，
  `contentAlignment = Alignment.Center`。
- 内容 Row：
  `Modifier.centeredMaxWidth(AdaptiveWidths.List).padding(start = if (capsuleActive) 20.dp else 12.dp, end = 12.dp)`，
  `verticalAlignment = Alignment.CenterVertically`。
- `TrackCover(track = item.track, sizePx = MINI_COVER_PX, modifier = Modifier.size(40.dp), steps = if (capsuleActive) 0 else 2, shape = miniCoverShape(capsuleActive), …)`
  ——胶囊态 `CircleShape` 正圆、直径 40 → **R_cover = 20**；1dp `outlineBorder` 描边沿真实圆
  轮廓收在界内（v8 §3.2 通路）。
- **纵向复核（审计结论对，机制补充更精确）**：Row 无高度约束，行高 = 最高子——两个
  `PixelIconButton`（`PixelButton.kt` 内 `sizeIn(minWidth = 48.dp, minHeight = 48.dp)` +
  `size(size)`，默认 `size = 48.dp`）→ **行高 48dp**（非 40）。Row 在 56dp 内容 Box 内
  `contentAlignment = Center` → 行区 y∈[4, 52]；封面在行内 `CenterVertically` →
  封面 y∈[8, 48]，**圆心 y = 28 = 帽心 y**，纵向已同心（48 高行居中的净效应与「40 直接
  居中」数值相同，但推导链须经按钮行高过一道）。
- **横向复核**：紧凑屏 Row `fillMaxWidth` 占满槽宽 → start padding 相对槽左缘。胶囊态
  start=20 → **封面左缘 x=20，圆心 x=40**；帽心 x=32 → 横向偏心 **δ=8dp**。**复核属实**。
- 环缝逐角实算（帽心 C=(32,28)，封面心 O=(40,28)，δ=8）：方向 θ 上缝宽
  `g(θ) = R_cap − (δ·cosθ + √(R_cover² − δ²·sin²θ))`：
  - θ=180°（正左）：g = 24 − (−8+20) = **12dp**（封面左缘 20 vs 帽左缘 8）；
  - θ=135°（左上 45°）：g = 24 − (−8·0.707 + √(400−32)) ≈ 24 − (−5.66+19.18) ≈ **10.5dp**；
  - θ=90°（正上）：g = 24 − √(400−64) = 24−√336 ≈ **5.7dp**。
  → 「下宽上窄」喇叭缝成立，审计三值全部复算命中。

### 1.3 门控与自适应（复核）

- `capsuleActive = decor.miniPlayerBgPath?.let { rememberDecorPainter(it) }?.state?.collectAsState()?.value is AsyncImagePainter.State.Success`——与槽侧
  `capsule != null` 同源同帧（同 coil Path 模型缓存共享）。**零改**。
- `centeredMaxWidth`（`ui/adaptive/AdaptiveLayout.kt`）= `fillMaxWidth → wrapContentWidth(CenterHorizontally) → widthIn(max = cap) → fillMaxWidth`：容器宽 ≤720dp 时 Row 满宽（start 相对槽缘）；**容器宽 >720dp 时 Row 居中成 720 宽，
  左缘内移 (W−720)/2**——start padding 相对内列缘而非槽缘，同心定位在宽屏/折叠展开
  自然失效（封面心偏右 (W−720)/2）。此为 v4 起既有 caveat，审计判定非本批回归面，
  **本规格维持不修**（见 §3.1 落选方案）。

### 1.4 行内后续元素连锁影响（审计未覆盖的精化）

将胶囊态 start 20→12 后，Row 可用内容宽 +8dp：

- 封面、`Spacer(Modifier.width(12.dp))`、文本列起点**左移 8dp**；
- 文本列 `Column(Modifier.weight(1f))` **吸收全部 8dp** → 列宽 +8dp（marquee 可视区变宽，
  纯收益）；
- `PixelIconButton` play/next **位置不变**——审计「按钮随 Row 整体左移 8dp」**不成立**：
  按钮链由 `end = 12.dp`（不变）锚定右缘，weight 列膨胀不推右链；
- 封面右缘→文本列间距恒 12dp（Spacer 宽，不变）；
- `pendant` 挂件 Image（外层 Box 最末子、`align(TopEnd).padding(end = 14.dp).height(20.dp)`）
  与 seek 手势带（外层 Box 子、`align(TopCenter).fillMaxWidth().height(SEEK_BAND_HEIGHT)`）、
  `PixelProgressBar`（胶囊态 `padding(top = 4.dp).padding(start = 38.dp, end = 38.dp)`）
  均为 Row 的**叔辈/外层兄弟**，不随 Row padding 变化——零连锁。
- 进度线与封面圆无碰撞：胶囊态线段 y∈[4,7]、x≥38；同心后封面圆在 x=38 处顶缘
  y = 28−√(400−36) ≈ 8.9 > 7（修前圆心 40 处亦 ≈8.1>7）——前后均不碰。

### 1.5 包含性自检

同心后封面圆任意点距帽心 ≤ R_cover=20 < R_cap=24 → **整圆含于左帽圆内**，亦含于胶囊矩形
（左缘 12 > 8、顶缘 8 > 4）。v4 方形封面弦约束 `x_min≈18.73`（角点探出判据）对圆形不再
适用——圆的包含判据退化为「圆心距 + r ≤ R」，同心即最优。

---

## 2. 缺陷 → 修复对照

| # | 缺陷（现状） | 根因 | 修复（本规格） |
|---|---|---|---|
| D-1 | 胶囊态封面心 (40,28) 与帽心 (32,28) 偏心 8dp，左半圆环缝 12→10.5→5.7dp 逐角收窄呈喇叭形 | v4–v6 的 `20.dp` 是**方形封面**弦约束值（防方角探出左帽）；v8 封面正圆化后该值失去几何依据却残留 | Row start padding 胶囊支改由 `miniCoverLeftInset(8,24,20)` 算同心左缘 **12dp**——封面心 = (32,28) 与帽心重合，环缝恒 4dp |
| D-2 | 同心几何式（帽心 x − 封面半径 = 槽内缩 + 帽半径 − 封面半径）若写成裸字面量 12，与「非胶囊基准 12」的巧合相等无从钉测、注释不可机检 | 数值巧合掩盖两源语义 | 抽 `internal fun miniCoverLeftInset` 纯函数进 commonTest 钉公式与数值（v8 `miniCoverShape` 先例） |
| D-3 | 现注释记的是 v5/v6 弦约束语义（`x_min≈18.73`），与正圆现状过期不符 | v8 改圆未同步注释 | 注释整段改写为同心语义 + 保留 v4–v6 溯源行（审计硬约束） |

---

## 3. 开放点裁决（含落选方案备查）

### 3.1 同心解实现面 —— 裁决：方案 (a) Row start padding 胶囊支改值（modifier 级）

**几何证明**：对两圆环缝逐角等距 `g(θ) ≡ 常数` ⟺ 内圆为外圆的全向等距内缩 ⟺ 同心圆
（等距曲线族即同心圆族；非同心时 `g(θ)=R−(δcosθ+√(r²−δ²sin²θ))` 随 θ 变，§1.2 已证）。
故唯一解 = 封面心 x 挪至 32 ⟺ 封面左缘 = 32−20 = 12 ⟺ start padding = 12dp（紧凑屏
Row 原点 = 槽左缘）。改 padding 是实现该 x 位移的最小面：不动 Row 结构、不动 z 序、
不动点击区（padding 在行内、外层 combinedClickable Box 满宽不变）。

**落选备查**：
- **方案 (b) 封面 `Modifier.offset`** —— 落选。draw 位 ≠ layout 位：布局仍占 x=20，
  文本列起点不动 → 画出的封面右缘至文本实距变 20dp（非胶囊态为 12），行内节奏两态
  不一；且 offset 对语义/命中测试不透明，为纯视觉补丁。
- **方案 (c) 封面迁出 Row、外层 Box `align(CenterStart)` 叠层 + 槽缘相对 padding** ——
  落选。结构改法（封面脱 Row 流）须给 Row 永久补 52dp 占位防叠字、重构点击区归属与
  z 序，收益仅是宽屏下同心仍成立——而宽屏失效是 v4 起明示 caveat（`centeredMaxWidth`
  内列偏移下一切行缘定位均相对内列），审计定为非本批回归面，不值得结构手术。
- **方案 (d) 改槽侧几何迁就封面** —— 落选。`MiniPlayerSlot` 的 8/4 内缩 + 50% clip 上
  挂着右帽、进度线 38dp 内缩、挂件 end=14dp 的既有校准（审计硬约束：槽几何不动）。

### 3.2 分支去留 —— 裁决：保留 `capsuleActive` 分支，胶囊支换函数调用

胶囊态算得 12dp 与非胶囊基准 12dp **数值巧合相等但语义两源**（前者 = 槽几何推导值，
后者 = 全站行缘基准）。保留分支使「胶囊几何变更只改公式支实参、像素态行缘恒 12 不受
波及」成为可机检结构；若合并为常量 12，未来槽侧内缩/半径调整会被静默地同步进像素态
行缘——巧合耦合正是本次缺陷的同型根因（v4 方封面值残留进 v8 圆封面）。

**落选备查**：
- **合并为 `padding(start = 12.dp, end = 12.dp)` 常量** —— 落选。理由同上；且合并后
  同心公式在调用点彻底消失，注释成为唯一载体，几何不可钉测。
- **合并但保留 `miniCoverLeftInset` 无条件调用** —— 落选。非胶囊态下算「胶囊同心左缘」
  语义错位，且把像素态行缘绑死到槽几何常量上。

### 3.3 注释更新方案 —— 裁决：整段改写同心语义 + 溯源行并存

现注释块（`// v5 §0#1 + v6 §5#7：start 按 capsuleActive 门控——…x_min≈18.73…`）整段
替换为 v9 同心语义新块（契约见 §4），要点：(1) 首行挂 `v9` 标签并注明 v5/v6 沿革；
(2) 给同心推导链（帽心 (32,28) = 内缩 8 + R24；同心是唯一等距解；缝恒 4dp）；
(3) **保留溯源句**：`20dp` 原为 v4 方形封面弦约束 `x_min = 32−√(24²−20²) ≈ 18.73`
取整防角点探出，v8 正圆化后判据由弦约束切换为同心；(4) 保留宽屏 `centeredMaxWidth`
失效 caveat 句；(5) 注明槽侧几何常量（8 内缩/R24）由 `MiniPlayerSlot` Spacer 链持有，
变更须同步本调用实参。

**落选备查**：
- **只改注释不动代码留 20dp** —— 落选。几何缺陷本体未修。
- **删旧注释重写不提弦约束** —— 落选。违反审计硬约束「保留 v4 弦约束溯源」，后人将
  无法解释 20→12 的历史沉积。

### 3.4 internal 纯函数抽取 —— 裁决：抽 `miniCoverLeftInset`

`internal fun miniCoverLeftInset(capInset: Dp, capRadius: Dp, coverRadius: Dp): Dp`
置于 `MiniPlayer.kt` 文件底部 `miniCoverShape` 之后（与同文件 `miniSeekTargetMs`/
`miniCoverShape` 两先例同型：internal 纯函数 + commonTest 钉测）。参数化而非内联常量：
公式 `(内缩 + 帽半径 − 封面半径)` 显式表达「帽心 x − 封面半径」结构，测试可对任意
参数钉恒等式 `结果 − capInset ≡ capRadius − coverRadius`（环缝不变量），而非只钉一个
魔法数 12。

**落选备查**：
- **不抽函数、调用点内联 `12.dp`** —— 落选。见 §3.2：几何不可钉测、巧合不可见。
- **抽无参 `miniCoverLeftInset(): Dp` 内藏 8/24/20** —— 落选。常量藏在函数体内，测试
  只能钉结果值、不能钉公式结构；且函数名撒谎（像是纯 getter 实为几何式）。

### 3.5 测试策略 —— 裁决：commonTest 钉公式 + 真机目检收视觉面

**可测面**（纯函数、零 compose 运行时，commonTest JVM 直跑）：
- `miniCoverLeftInset` 公式钉测：槽常量 (8,24,20) → 12dp；环缝不变量
  `f(i,capR,coverR) − i = capR − coverR`；与非胶囊基准 12dp 巧合值固化（防回归漂离）。
- 既有 `MiniPlayerCoverShapeTest`/`MiniPlayerSeekTest` 不受影响（零改）。

**不可测、真机目检面**（composition/像素面）：
- 胶囊态截图环缝逐角均匀 ≈4dp（≈13px @3.25）：左向缝 4、左上 45° 缝 4、正上缝 4；
- Loading/Error 回落帧（path 在而 painter 未 Success）封面回像素矩形且行缘回 12——
  因两支数值同为 12，回落帧横向零跳动（天然无闪）；
- 宽屏/分屏（容器 >720dp）封面偏右属既有 caveat，目检确认不比 v8 更差即可；
- 挂件/progress/seek 带/按钮位与 v8 截图逐像素比对无变化。

**落选备查**：
- **Compose UI 截图测试钉像素** —— 落选。仓内无 UI 测试基建（commonTest 全为纯逻辑），
  引入截图框架超本批范围；几何已由纯函数钉死，视觉面真机验收足够。
- **连 `capsuleActive` 门控表达式也抽函数测试** —— 落选。其值为
  `rememberDecorPainter` 状态链，非纯函数无法直测（v8 同判）。

---

## 4. [canonical] 契约（逐处唯一锚定）

改动全部在 `app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayer.kt`
一个文件内。`MiniPlayerSlot.kt` **逐字零改**。

### 4.1 新增 import

在现有行 `import androidx.compose.ui.unit.dp` **之前**插入（ASCII 序大写在前）：

```kotlin
import androidx.compose.ui.unit.Dp
```

### 4.2 Row padding 注释块 + padding 调用点替换

将现有**整段**（`// v5 §0#1 + v6 §5#7：start 按 capsuleActive 门控——` 起至
`.padding(start = if (capsuleActive) 20.dp else 12.dp, end = 12.dp),` 止，位于
`.centeredMaxWidth(AdaptiveWidths.List)` 之后、`verticalAlignment = Alignment.CenterVertically`
之前）替换为：

```kotlin
                    // v9 §0#1（v5 §0#1/v6 §5#7 沿革）：start 按 capsuleActive
                    // 门控——胶囊态封面正圆 R20 与左帽同心：帽心 = 槽内缩 8 +
                    // 帽半径 24 = (32,28)，环缝逐角等距的唯一几何解即两圆同心
                    //（缝恒 R_cap−R_cover = 4dp）→ 封面左缘 =
                    // miniCoverLeftInset(8+24−20) = 12dp；数值巧合收敛非胶囊
                    // 基准 12dp（全站行缘）但语义两源——槽侧胶囊几何（8/4
                    // 内缩、50% clip，MiniPlayerSlot Spacer 链持有）变更只
                    // 调公式支实参。溯源：旧值 20dp 为 v4 方形封面弦约束
                    // x_min = 32−√(24²−20²) ≈ 18.73 取整（防左角探出左帽），
                    // v8 正圆化后判据由弦约束切换为同心。`start` 方向感知——
                    // RTL 下自动与右帽同心（双向同愈）。宽屏随
                    // centeredMaxWidth 内列偏移自然失效（v4 起既有 caveat）
                    .padding(
                        start = if (capsuleActive) {
                            miniCoverLeftInset(capInset = 8.dp, capRadius = 24.dp, coverRadius = 20.dp)
                        } else {
                            12.dp
                        },
                        end = 12.dp,
                    ),
```

锚定说明：旧注释七行 + padding 一行在本文件内唯一（`capsuleActive` 出现于多处的只是
布尔读取，此段以 `start = if (capsuleActive) 20.dp else 12.dp` 为唯一命中）。

### 4.3 文件底部追加纯函数

在 `internal fun miniCoverShape(capsuleActive: Boolean): Shape? = if (capsuleActive) CircleShape else null`
（文件末位定义）**之后**追加：

```kotlin

/**
 * v9 §0#1：胶囊左帽同心封面左缘 = 帽心 x − 封面半径 = 槽内缩 [capInset] +
 * 帽半径 [capRadius] − 封面半径 [coverRadius]。同心时环缝全局恒
 * [capRadius]−[coverRadius]；槽常量 (8,24,20) → 12dp，缝 4dp——与非胶囊
 * 行缘基准 12dp 数值巧合相等，调用点保两支分语义。
 */
internal fun miniCoverLeftInset(capInset: Dp, capRadius: Dp, coverRadius: Dp): Dp =
    capInset + capRadius - coverRadius
```

### 4.4 新增测试文件

新建 `app/src/commonTest/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayerCoverInsetTest.kt`：

```kotlin
package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * v9 §0#1：`miniCoverLeftInset` 同心几何钉测——封面左缘 = 槽内缩 + 帽半径
 * − 封面半径；槽常量 (8,24,20) → 12dp（= 非胶囊行缘基准，巧合相等钉住防
 * 回归漂离）；环缝不变量 结果−capInset ≡ capRadius−coverRadius。
 */
class MiniPlayerCoverInsetTest {

    @Test
    fun `miniCoverLeftInset - 槽胶囊常量算得同心左缘 12dp`() {
        assertEquals(
            12.dp,
            miniCoverLeftInset(capInset = 8.dp, capRadius = 24.dp, coverRadius = 20.dp),
        )
    }

    @Test
    fun `miniCoverLeftInset - 环缝恒等于帽半径减封面半径`() {
        // 同心判据：left − capInset ≡ capRadius − coverRadius，任意参数成立
        assertEquals(4.dp, miniCoverLeftInset(8.dp, 24.dp, 20.dp) - 8.dp)
        assertEquals(2.dp, miniCoverLeftInset(8.dp, 24.dp, 22.dp) - 8.dp)
        assertEquals(0.dp, miniCoverLeftInset(6.dp, 20.dp, 20.dp) - 6.dp)
    }

    @Test
    fun `miniCoverLeftInset - 封面半径等于帽半径时左缘贴内缩`() {
        // 退化情形钉底：coverRadius = capRadius → 左缘 = capInset（环缝 0）
        assertEquals(8.dp, miniCoverLeftInset(8.dp, 24.dp, 24.dp))
    }
}
```

### 4.5 零改清单（逐字不动）

`capsuleActive`/`pendant` 门控表达式、`PixelProgressBar` 门控与 38/4 内缩、`TrackCover`
全部实参（`size(40.dp)`、`steps = if (capsuleActive) 0 else 2`、`shape = miniCoverShape(capsuleActive)`、
`placeholderPath`）、`Spacer(12.dp)`/文本列/两 `PixelIconButton`、手势带 + semantics +
两 `pointerInput`、`pendant` Image 块、`MINI_COVER_PX`/`SEEK_BAND_HEIGHT`/
`PENDING_SEEK_TIMEOUT_MS`/`miniSeekTargetMs`/`miniCoverShape`、隐藏路由集与两
`MiniPlayer` 重载签名、`MiniPlayerSlot.kt` 全文、`CoverImage.kt` 全文。

---

## 5. 域划分

| 域 | 文件 | 改动 | 理由 |
|---|---|---|---|
| 迷你条内容层 | `feature/player/MiniPlayer.kt` | padding 注释块+调用点替换、新增 `Dp` import、文件底部追加 `miniCoverLeftInset` | 同心定位的唯一影响面 |
| 迷你条几何测试 | `commonTest/…/player/MiniPlayerCoverInsetTest.kt` | 新建 | 钉公式与巧合值 |
| 槽位外壳 | `ui/components/MiniPlayerSlot.kt` | **零改** | 8/4 内缩 + 50% clip + R24 帽几何为右帽/进度线/挂件既有校准的锚 |
| 封面组件 | `ui/components/CoverImage.kt` | **零改** | v8 `shape` 覆盖通路已就位 |
| 自适应基设 | `ui/adaptive/AdaptiveLayout.kt` | **零改** | 宽屏 caveat 不修（既有行为） |
| Android/iOS actual | `MiniPlayerContent` expect/actual | **零改** | 纯 common 修改，双端同型 |

---

## 6. 测试规格

| # | 测试 | 断言 | 位置 |
|---|---|---|---|
| T-1 | `miniCoverLeftInset - 槽胶囊常量算得同心左缘 12dp` | `assertEquals(12.dp, miniCoverLeftInset(8.dp, 24.dp, 20.dp))` | commonTest |
| T-2 | `miniCoverLeftInset - 环缝恒等于帽半径减封面半径` | `f−capInset` 对 (8,24,20)/(8,24,22)/(6,20,20) 分别 = 4/2/0 dp | commonTest |
| T-3 | `miniCoverLeftInset - 封面半径等于帽半径时左缘贴内缩` | `f(8,24,24) = 8.dp` | commonTest |
| T-4 | 既有 `MiniPlayerCoverShapeTest` 两例、`MiniPlayerSeekTest` 两例 | 全绿（零改回归） | commonTest |

真机验收（MIX Flip 或同口径设备，装含 `mini_player_bg` 主题包）：
- 胶囊态 MiniPlayer 截图：封面圆至左帽圆环缝左向/左上/正上三方向均 ≈4dp（≈13px
  @3.25），目视「等距」成立；
- 非胶囊态（无主题包/胶囊解码失败）：行缘 12dp、封面像素切角矩形——与 v8 无差异；
- 封面/文本/按钮/挂件/进度线相对位置除「封面左移 8dp、文本列增宽 8dp」外与 v8 截图
  逐像素一致。

---

## 7. 验收标准（逐条可验证）

1. `MiniPlayer.kt` 中不再出现字面量 `20.dp` 作 start padding；胶囊支为
   `miniCoverLeftInset(capInset = 8.dp, capRadius = 24.dp, coverRadius = 20.dp)`，
   非胶囊支 `12.dp`，`end = 12.dp` 不变。
2. 新增 `internal fun miniCoverLeftInset(capInset: Dp, capRadius: Dp, coverRadius: Dp): Dp`
   = `capInset + capRadius − coverRadius`，位于 `miniCoverShape` 之后。
3. 新增 import `androidx.compose.ui.unit.Dp` 位于 `import androidx.compose.ui.unit.dp` 之前；
   无其它新依赖/新 import。
4. 旧弦约束注释块（含 `x_min≈18.73` 的五行语义）被替换为同心语义块，且新块含
   「v4 方形封面弦约束」溯源句与宽屏 caveat 句。
5. `MiniPlayerCoverInsetTest` 三例 + 既有 commonTest 全绿（`app:compileDebugKotlinAndroid`
   或等价 commonTest 任务通过）。
6. 真机：胶囊态封面圆心 (32,28) = 帽心，环缝恒 4dp；非胶囊态与隐藏路由/空队列早退
   行为与基线一致。
7. `MiniPlayerSlot.kt`、`CoverImage.kt`、`AdaptiveLayout.kt` git diff 为空。

---

## 8. 回归面清单

| 面 | 风险 | 缓解 |
|---|---|---|
| 行内布局 | 封面/Spacer/文本列起点左移 8dp、weight 列 +8dp 宽 | 预期内变化；marquee 可视区变宽纯收益；按钮 end=12 锚定不动 |
| 胶囊态回落帧 | `capsuleActive` false↔true 切换时 start 在 12↔12 间 | 两支同值 → 切换零横向跳动（天然无闪） |
| 宽屏/折叠展开 >720dp | 同心定位对内列偏移失效（v4 起既有 caveat） | 不修不劣化；注释保留 caveat 句 |
| seek/语义/挂件 | 外层 Box 兄弟层，不读 Row padding | 逐字零改 |
| iOS actual | `miniCoverLeftInset` 纯 common Kotlin + `Dp` | 同型直通，无 actual 改动 |
| 进度线碰撞 | 封面左移后圆顶距线段更近？ | x=38 处圆顶 y≈8.9 > 线底 7，余量 ≈1.9dp（修前 ≈1.1dp——反而增大） |
| 主题包缺席 | `capsuleActive=false` 走 `12.dp` 支 | 与基线逐值相等 |
