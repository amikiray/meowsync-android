# 规格：主题包视觉修复 v3（12 项审计缺陷收口）

状态：实施规格。与 `themepack-decor-v2`/`themepack-candidate-A` 冲突处以本文为裁决。
范围：Parser 色槽链/明暗轴/快照迁移（schemaVersion 1→2）+ 渲染层全部 12 项
视觉缺陷修复。iOS 无导入入口不变——全部改动在 commonMain，iOS 零接线跟随。

## 0. 缺陷→修复对照（审计编号 = 用户清单）

| # | 缺陷 | 修复决策 | 落点 |
|---|---|---|---|
| 1 | `back_color=#000000` 哨兵被直取为 pxBg → isDark 误判、子页纯黑、死影 | pxBg 链改 **skin_floor_color 优先**（floor 即内容地板色；壁纸包 back_color 恒哨兵）；isDark 公式不变随新输入自愈 | Parser |
| 2 | 壁纸被 pxBg@0.45 黑罩压脏 + 扫描线切碎立绘 | 染层 α 0.45→**0.16**（pxBg 已=壁纸基色，薄纱即够）；**main_bg Success 时不画扫描线**（主题底图=完成稿，替掉 CRT 质感） | PixelEffects+AppScaffold |
| 3 | 子页纯黑割裂 | **无需改码**——pxBg 修复后子页 Scaffold 自动变地板色（与壁纸同色调） | — |
| 4 | pxSurfaceHi 被 #26000000 叠成脏灰紫 | 链改 **skin_search_content_color**（叠 floor 得浅紫面板）→ skin_list_header_bg_color → shade | Parser |
| 5 | 浅底配白状态栏图标 | **自动随 isDark 修复**（SystemBarAppearanceEffect 已接 isDark） | — |
| 6 | pxInfo=#FFFFFF 浅底隐形 | **对比度闸**：链命中后 `contrastRatio(pxInfo,pxSurface)<1.8` → 试 skin_highlight_color → 仍败 `mix(pxPrimary,pxText,0.5)` | Parser |
| 7 | nav_bg 链把全透明 navigation_bg 排在蕾丝带前 | 链改 **skin_minibar_bg → navigation_bg → skin_common_tab_img**（750×253 蕾丝合带=QQ 原生"迷你条+底栏"整带底图） | Parser |
| 8 | 胶囊 FillBounds 压扁+贴边+进度条越界 | **画法统一改 Cover（保纵横比裁剪）**：胶囊锚 `CenterEnd`（右帽恒正圆、左平边裁掉）；槽内缩 horizontal 8dp + vertical 4dp 成浮丸；进度条在胶囊态水平内缩 34dp（8 边距+~26 帽半径）；新增 `mini_pendant` 槽（6190 音符星兔条，右上缘探出） | PixelEffects+MiniPlayerSlot+MiniPlayer |
| 9 | 立绘头顶叠 8×3 像素块+2dp 硬分割线+28dp 偏小 | 装饰槽激活时：**藏 8×3 选中块**（立绘双态已表态）、**藏顶部分割线**（蕾丝自带缘）、立绘 **28→36dp**、标签色 selected=pxText/unselected=pxTextDim（#C498E0 浅紫在蕾丝上对比不足，改深紫族） | PixelBars |
| 10 | 实色顶栏挡壁纸/4dp 死黑影/扫描线 | 顶栏：`mainBgPath!=null` → **透明底+藏分割线**（QQ skin_topbar_bg_color=#00000000 语义）；死黑影自动随 isDark 修复（亮包走软影分支）；扫描线见 #2 | PixelBars+PixelEffects |
| 11 | player_theme_bg/lyric_bg 抽取后无人消费 | `PixelDecor` 增 `lyricsBgPath`（链 player_theme_lyric_bg→player_theme_bg）；PlayerScreen 背景：playerBg Success → 主题图 Crop 替马赛克 + `pxBg@(luma<0.35 ? 0.55 : 0.72)` 染层、**免扫描线/抖动**；LyricsScreen 同式用 lyricsBg | Theme.kt+PlayerScreen+LyricsScreen |
| 12 | mini_cover 无 Success 门控透出底下像素音符 | `CoverPlaceholder`：painter Success → Image 替 Music 图标；Loading/Error → 原状（pxSurfaceHi 底+描边保留） | CoverImage |

## 1. Parser 链终表（`parseConfigLayer` 槽位）

```
pxBg        = skin_floor_color(opaque) → back_color → lightskin → #FF000000
pxSurface   = skin_floor_color → skin_common_listitem_bg(over) → skin_mutil_minibg(over) → shade(pxBg,.06)
pxSurfaceHi = skin_search_content_color(over pxSurface) → skin_list_header_bg_color(over) → shade(±0.08)
pxInfo      = progress_left → progress_load → highlight_selected →
              对比度闸(<1.8 vs pxSurface) → skin_highlight_color → 再败 mix(pxPrimary,pxText,0.5)
isDark      = luma(pxBg) < 128                    # 公式不动
```

其余 11 槽链不变。新增 `contrastRatio(a,b)` WCAG 相对亮度助手（commonMain 纯算）。

6048 走查（评审 A 勘误后）：pxBg=#E9E4EF（isDark=false）·pxSurface=#E9E4EF·
pxSurfaceHi=#D8D0E0（over(#1F5B3E77,#E9E4EF) 精确值）·
pxInfo=#C498E0（vs pxSurface=1.885 ≥1.8 **过闸**，mix 分支不可达）·
pxShadow=mix(#000,#5B3E77,.3)@0.30 软紫影·pxBg 染层=#E9E4EF@16%。

**评审增补裁决（修复轮）**：
- floor 半透明防御：pxBg 槽 floor 候选要求 α≥0xC0（近不透明才配作基板），
  否则跳 back_color；pxSurface 槽 floor 无门槛、半透明按 over(pxBg) 合成
  （叠染即面板色）。防 `#08FFFFFF` 类半透明 floor 把好包轴翻转。
- 迁移回写原子化：`theme.json.mig-<rand>` + `atomicMove`（同 import 纪律）。
- 胶囊几何定稿：槽 Box 零 padding（空内容回 0 高旧契约），胶囊底图挂内层
  `Spacer(matchParentSize).padding(8,4).paintDecorBackground(CenterEnd)`——
  clipToBounds 只圈 Spacer；pendant 迁入 `MiniPlayer` 内容 Box 最末子节点
  （`TopEnd`+end 14dp+height 20dp，骑跨胶囊上缘、随内容早退消亡）；
  进度条胶囊态 `padding(top=4.dp, horizontal=38.dp)`（Success 门控）。
- `decorated` 门控补 `!Error`：立绘永久解码失败时完整像素回落（marker+pxPrimary）。
- 歌词壁纸镜像 PlayerScreen：外层 Box 满幅 `Image+染层`，Scaffold
  `containerColor=Transparent`（Success 时）；`SearchBarRow` 同 PixelTopBar
  口径透明化（mainBgPath!=null → 透底+藏分割线）。

## 2. 装饰白名单扩展（decor 键 +2，上限 16 不变）

| 键 | 源链 | 备注 |
|---|---|---|
| `lyrics_bg` | `player_theme_lyric_bg` → `player_theme_bg` | 歌词屏底图 |
| `mini_pendant` | `skin_mini_player_pendant` | 260×40 挂件条（6190） |
| `nav_bg` | **skin_minibar_bg** → navigation_bg → skin_common_tab_img | 链序修正（蕾丝优先） |

## 3. 快照迁移（schemaVersion 1→2）

- `ThemePackManifest.schemaVersion` 写 2；`load()` 见 v1 快照 → 读归档
  `config_rule.txt` 走 `ThemePackParser.resolveColorSlots(rawConfig)` 重算
  15 槽+isDark+panelIsDark → 回写 theme.json（best-effort，写失败不影响本次
  内存返回）；config 不可读 → 保旧色不退包。
- **decor 不迁移**（旧包没抽的件无从恢复）——sheet 文案补「重导得全部装饰」。
- 需重构：15 槽链块抽成 `internal fun resolveColorSlots(rawConfig): ColorResolution?`
  （slots+isDark+panelIsDark+matchedKeyCount），parse 与迁移共用。

## 4. 渲染契约（跨单元签名，按此并行）

```kotlin
// PixelEffects.kt（B 域）
fun Modifier.paintDecorBackground(
    painter: Painter,
    anchor: Alignment = Alignment.Center,   // 胶囊传 CenterEnd
): Modifier                                // 语义改：Cover 保纵横比裁剪；
                                           // .9.png 源先按内容框内缩 1px 再裁
fun Modifier.pixelDecorBackdrop(            // 签名变：染层/图内收，Success 门控
    painter: AsyncImagePainter,             //   由调用方持有（AppScaffold 要拿 state）
): Modifier

// PixelDecor（B 域，Theme.kt 装配）
val lyricsBgPath: String?      // decor["lyrics_bg"]
val miniPendantPath: String?   // decor["mini_pendant"]
```

- `paintDecorBackground` 内部仍是 `clipToBounds().drawBehind{}`（零测量，
  a61aab0 教训保留）；Cover 数学：`s=max(dstW/srcW,dstH/srcH)`，
  `drawSize=src×s`，`off=anchor.align(dst−drawSize)`。
- MiniPlayer 胶囊语义（C）：区域 = 槽内缩 `8dp×4dp`；锚 `CenterEnd`；
  Success 门控、`navBgActive` 透出、回落矩阵全保留。
- 进度条（MiniPlayer.kt）：`miniPlayerBgPath!=null` → `PixelProgressBar` 水平
  padding `34dp`（≈8 边距+26 帽半径），胶囊缘不再越界。
- 挂件（MiniPlayerSlot）：pendant Success → `Image` 高 20dp、`TopEnd`、
  `offset(y=-2.dp)`、end padding 12dp（探出胶囊上缘，QQ 语义）。

## 5. 文件域（互不重叠，三单元并行）

- **A 核心**：`core/themepack/{ThemePackParser.kt, ThemePack.kt, ThemePackStore.kt}`
  + `commonTest/.../themepack/*Test.kt`（含迁移用例）
- **B 像素壳+装配**：`ui/pixel/{PixelEffects.kt, PixelBars.kt, PixelText.kt}`
  + `ui/theme/Theme.kt` + `ui/components/AppScaffold.kt`
  （backdrop painter 上提+scanline 门控；bottomBar 列 nav_bg 现状保留）
- **C 屏面**：`ui/components/{MiniPlayerSlot.kt, CoverImage.kt}`
  + `feature/player/{MiniPlayer.kt, PlayerScreen.kt, LyricsScreen.kt}`
  + `feature/settings/ThemePackSheet.kt`（文案：配色与装饰/重导提示）

`PixelEmptyState` 图标 tint pxBorder→pxTextDim（B，PixelText.kt:209——
空态爱心在壁纸上不可见）。

## 6. 测试清单（A）

1. pxBg：config 含 floor+back=#000000 → pxBg=floor、isDark=false；无 floor 有
   back → back 兜底；全缺 → #000000。
2. pxSurfaceHi：search_content 命中优先；缺则 list_header。
3. pxInfo 对比度闸：白字+浅 floor → 落 mix(pxPrimary,pxText,.5)（非白非 primary）。
4. nav_bg 新链：三件齐备 → 取 skin_minibar_bg；无则 navigation_bg。
5. `lyrics_bg`/`mini_pendant` 抽取与落盘名。
6. Store 迁移：v1 manifest（colors 黑 pxBg+isDark=true + config_rule 归档件）
   → load 返回新色板 pxBg=#E9E4EF/isDark=false 且 theme.json 回写 v2；
   config 缺 → 保旧快照不崩。
7. 回归：既有 33+ 用例全绿。

## 7. 验收（Flip 真机）

- 主页：清透浅紫星空壁纸（无黑罩/无扫描线）、蕾丝心形底栏带、
  浮丸胶囊右端正圆、库洛米立绘 36dp 双态、深紫标签可读。
- 设置/搜索/歌单/历史：浅紫地板色（非纯黑），状态栏深图标。
- 播放页：幽灵底图+浅紫薄纱、控件可读、无扫描线。
- 歌词页：lyric_bg 同式；主题包弹层浅紫面板+可读徽标。
- 6190 包：pendant 挂件探出胶囊右上缘。
