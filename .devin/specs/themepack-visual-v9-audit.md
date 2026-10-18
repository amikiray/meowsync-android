# 审计输入：themepack-visual-v9 —— 胶囊封面圆心与左帽同心定位

基线：HEAD `73c00a5`（v8 推送后）。设备：MIX Flip 1080×2340（density 520dpi≈3.25）。
用户诉求（原文）：「圆形的左半圆弧度没有和外框弧度等距，使用ctoflow的流程细致的修复」。

## 几何取证（逐行源码 + 实机像素核对，均已核实）

**胶囊（`ui/components/MiniPlayerSlot.kt`）**：
- `Spacer(matchParentSize).padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(percent = 50)).paintDecorBackground(...)` 挂槽 Box 首子
- 槽高 = 内容 Box 56dp → 胶囊区 x∈[8, W−8]、y∈[4,52]，高 48dp
- 左帽 = 正半圆：**圆心 (32, 28) 槽坐标、半径 R=24**（帽心 = 左内缩 8 + 半径 24）

**封面（`feature/player/MiniPlayer.kt`）**：
- 内容 Box `align(Center).height(56.dp)` → 行垂直居中，封面 40dp → y∈[8,48]、圆心 y=28（**纵向已与帽心同心**）
- Row `padding(start = if (capsuleActive) 20.dp else 12.dp)` → 胶囊态封面左缘 x=20、圆心 **x=40**
- → 封面圆心 (40,28) 与帽心 (32,28) 横向错开 **8dp**——左半圆环缝逐角不等距：
  - 水平向左方向：封面左缘 x=20、帽左缘 x=8 → 缝 **12dp**
  - 左上 45° 方向：~10.5dp
  - 正上方：~5.7dp（帽上缘 y=4、封面上缘 y=8 → 径向缝 24−|Δ(0,20)+…|≈5.7）

## 修复方向（裁决空间留给候选规格细证）

- **同心定位**：封面圆心 x 挪至 32（=帽心 x）→ 封面左缘 x=12、环缝全局恒定 **R_cap−R_cover=4dp**；等距弧为同心圆的唯一几何解。Row start padding 由 20→12（同时与非胶囊态 12 收敛，条件分支可消或保留注释化）
- 包含性自检：同心后封面圆任意点距帽心 ≤20 < 24 → 全圆含于左帽圆内 ✓（v4 §0#13 的方形弦约束 x_min≈18.73 仅针对方角，圆形以同心判据更简）
- **progress 线零影响**：seek 线 y∈[4,7] 位于封面上缘（x=38 处封面圆顶 y≈8.9）之上，不碰
- **宽屏既有 caveat 不动**：`centeredMaxWidth(AdaptiveWidths.List)` 内列偏移下 start 相对行缘而非屏缘（v4 起即有，非本批回归面）
- 文本列/按钮随 Row 整体左移 8dp（相对封面右缘间距 12dp 不变）

## 沿用纪律（硬约束）

- 禁用 `Modifier.paint`；不新增依赖；commonMain 双端同型
- 仅胶囊态几何变化：非胶囊 MiniPlayer（像素态）行缘恒 12dp 不变；`capsuleActive` 门控表达式零改
- 触控/语义/手势带/挂件/pendant/描边/v8 圆封面通路零改
- MiniPlayerSlot.kt 胶囊底图几何（8/4 内缩 + 50% clip）**不动**——右帽/进度线/挂件的既有校准值全部成立
- 若规格定稿判定 start 双支皆 12dp：注释须改写为同心圆语义（保留 v4 弦约束溯源行说明方形旧因），不得留过期注释

## 实机对照（v8 后截图）

胶囊态封面为正圆但明显偏右：封面左缘至帽左缘缝 ~12dp（≈39px@3.25），封面圆顶至帽顶缝 ~5.7dp（≈18px）——左上半圆环缝呈「下宽上窄」喇叭形，即用户所报。
