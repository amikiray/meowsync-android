# 审计输入：themepack-visual-v8 —— 胶囊 MiniPlayer 封面正圆化

基线：HEAD `7a55f01`（v7 推送后）。设备：MIX Flip 1080×2340（density 520dpi≈3.25）。
用户诉求（原文）：「帮忙把椭圆播放控件的方形专辑封面也改成圆形的，弧度和左右边框相同，保持优雅，使用ctoflow」。

## 现状取证（代码+实机，均已核实）

| # | 条目 | 事实 |
|---|---|---|
| 1 | 胶囊 MiniPlayer 封面 | `feature/player/MiniPlayer.kt` `TrackCover(size=40dp, steps=if (capsuleActive) 0 else 2)`——胶囊态 steps=0 = `PixelCornerShape` 退化**直角矩形**（v4 §0#13 有意去阶梯切角：阶梯与圆帽轮廓冲突）；非胶囊像素态 steps=2 不变 |
| 2 | 形状通路 | `ui/components/CoverImage.kt`：`CoverImage(urls,...)` 内部硬建 `PixelCornerShape(steps, step=2.dp)`——clip 与 1dp `pxBorder` 描边共用此 shape；`TrackCover` 是薄转发层 |
| 3 | 描边约束（关键） | `ui/pixel/PixelShapes.kt` `pixelBorder` → `toPixelPath`：**非 PixelCornerShape/PixelTopCornerShape 一律回落 `pixelPath(size,2,2dp)` 阶梯切角**——若直接把 `CircleShape` 传入既有 `pixelBorder` 通路，会画出错的阶梯边框。`Modifier.border`（foundation）可按任意 Shape 轮廓描边；`Outline.Rounded/Ellipse/Generic` 均支持 |
| 4 | 胶囊端帽几何 | `ui/components/MiniPlayerSlot.kt`：胶囊底图 `clip(RoundedCornerShape(percent=50))`，槽内 vertical 4dp 内缩 → 胶囊高 48dp、左右端帽 = 半径 24dp 正半圆。「弧度与左右边框相同」= 全圆曲率（正圆封面，40dp→R=20） |
| 5 | 封面内容层 | `CoverPlaceholder`（pxSurfaceHi 底 + Music 图标 / `mini_cover` decor 图）+ `AsyncImage(Crop)` + `Spacer(pixelBorder)` 三层同 clip——形状改动一处 clip 全层生效 |
| 6 | 实机观感 | QQ 皮肤（6048）胶囊内封面为直角方形，与左右圆帽对比突兀；非胶囊（像素主题）MiniPlayer 封面为 2 阶切角，像素语言自洽 |

## 开放设计点（供候选规格裁决）

- **形状注入面**：(a) `CoverImage`/`TrackCover` 增 `shape: Shape?` 覆盖参数（默认 null=现行 PixelCornerShape 路径，改动最小、向后兼容）；(b) 扩 `toPixelPath` 支持通用 `Shape.createOutline`（动共享像素路径层，回归面大）
- **描边形态**：正圆封面下 1dp `pxBorder` 应走 foundation `Modifier.border(width,color,CircleShape)`（沿真实轮廓描边）而非 pixelBorder（只产阶梯路径）
- **门控范围**：仅 `capsuleActive` 时正圆（非胶囊像素态保持 steps=2 切角——像素语言不被圆化破坏）
- **优雅细节**：圆封面 + 胶囊圆帽 + 圆角 mini_cover 占位图同圆裁切；加载/占位/描边三层圆形一致

## 沿用纪律（硬约束）

- 禁用 `Modifier.paint`；不新增依赖；commonMain 可组合（Android+iOS 同型）
- 非胶囊 MiniPlayer / 所有其它封面位（Player 大封面 steps=3、列表 steps=2/3、TrackRow）**零变化**
- 触控/语义/a11y 不动；`coverRequestPx`/`trackCoverUrls` 候选链不动
- v7 nav_bg 九点管线不受影响（本批不动 themepack 数据面）
