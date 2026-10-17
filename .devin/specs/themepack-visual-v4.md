# 规格：主题包视觉修复 v4（13 项 post-v3 审计缺陷收口）

状态：实施规格。与 `themepack-visual-v3` 冲突处以本文为裁决。
范围：v3 修复后真机审计发现的 13 项残留/新引入问题。全部改动在 commonMain，iOS 零接线跟随。
所有装饰资产**沿用既有 Success 门控纪律**：painter `AsyncImagePainter.State.Success` 才激活，
Loading/Error 一律回落到现行像素形态，无半成品空帧。

## 0. 缺陷→修复对照（审计编号 = 用户清单）

| # | 缺陷 | 修复决策 | 落点 |
|---|---|---|---|
| 1 | 胶囊左端 `x=8dp` 垂直断头直角（资产左平右圆 + CenterEnd 裁切暴露出平边），且与对称内缩 38dp 的进度条左突 30dp | 胶囊 Spacer 在 `paintDecorBackground` 前加 **`clip(RoundedCornerShape(percent = 50))`** ——把整条胶囊裁成对称药丸：左帽半径 = 槽高/2 = 右帽半径（图内右帽即半圆），左平边消失，视觉对称。进度条保持两端 38dp 内缩（两端帽径已对称） | MiniPlayerSlot |
| 2 | `mini_pendant`（260×40 → 高 20dp/宽 ~130dp，end 14dp）与顶部分段进度条（top 4dp,h 3dp）在右上区 y=4..7 直接叠穿 | 挂件保持原位（骑胶囊上缘）；**胶囊态进度条右内缩条件化**：pendant Success → `end = 14 + pendantW + 8`（pendantW 由 painter 内禀纵横比按 20dp 高折算，6190≈130 → end≈152dp），无挂件 → 38dp 对称不变 | MiniPlayer |
| 3 | `nav_bg`（750×253 蕾丝合带）`Center` 锚：上蕾丝带压在胶囊下、下心形波带低位低对比——列高 ~380px 与绘高 ~382 近等，锚位几乎无裁切余量，上下带位由资产几何决定 | 锚 `Center` → **`BottomCenter`**：下心形波带锚定屏底缘（资产设计语义=合带底缘波）；上带保持现状（胶囊下透出为 QQ 原生观感）。真机验收以「tab 区可辨心形波带」为准 | AppScaffold |
| 4 | player/lyrics 壁纸染层亮包 0.72/暗包 0.55 → 完成稿插画被洗成纯色雾面 | 染层降档：**亮包 0.72→0.50，暗包 0.55→0.45**（保留文字对比底线的最大透出度；真机核小字可读性，不足则回调 ≤0.58） | PlayerScreen+LyricsScreen |
| 5 | 子页（Settings/Downloads/History/Playlist/Search/Queue）内层 Scaffold 不透明 pxBg 实底，挡死 `main_bg` 壁纸并产生状态栏/页体接缝；转场 700ms 双页文字叠影 | 六屏 Scaffold 一律 **`containerColor = Color.Transparent`**（与 HomeScreen 同口径——壁纸在场透壁纸，无壁纸透 pxBg+扫描线）；NavHost 全局 enter/exit/popEnter/popExit 默认 `fadeIn/Out(700)` → **240ms**；queue/lyrics 目的地级 enter=`slideInVertically(260, LinearOutSlowInEasing){it/6}+fadeIn(220)`、popExit=`slideOutVertically(260){it/6}+fadeOut(220)`（弹层家族上覆盖下、消叠影窗） | 六屏 Scaffold + MeowSyncNavHost |
| 6 | 歌词页 700ms fadeIn 叠在保层（alpha=1）播放页封面上 | 由 #5 的目的地级 slide+短 fade 消解（进入件以滑动覆盖为主，淡出仅 220ms 辅助） | MeowSyncNavHost |
| 7 | 主页空态副标题折行孤字「步」+「立即同步」钮底缘逼近胶囊进度线 | 文案缩短为 **`Web 端收藏的歌单会同步到这里`**；空态 `fillParentMaxHeight(0.5f)` → **0.46f** | LibraryTab |
| 8 | 歌词页顶部首行被透明顶栏下沿硬切 1/3 | 内容区顶缘加 **36dp 纵向渐隐带**（`Brush.verticalGradient(pxBg → transparent)`，壁纸下呈柔化湮灭、pxBg 平底下隐形）；底缘对称加 24dp 渐隐（transparent→pxBg，非壁纸态同样隐形）。恒挂、不门控 | LyricsScreen |
| 9 | 歌词页底栏 pxSurface 实块 + 2dp 硬线切碎壁纸；时间 `3:45 / 3:45` 被等权槽椭圆化 | 底栏门控同顶栏（`lyricsBg` painter Success）：**透明底 + 藏两条 PixelDivider**，控件浮于壁纸；`lyricsTimeLabel` 分隔符 `" / "` → `"/"` 省宽 | LyricsScreen |
| 10 | 进度条未播轨道 `pxBorder` 隐形；thumb 非拖描边 `pxShadow` 脏灰；皮肤运输件/滑块件未接入 | 轨道色 `pxBorder` → **`pxPrimaryDim`**（语义=弱化主色轨道，包内=30α 主色半透明轨）；thumb 非拖边 `pxShadow` → **`pxBorderHi`**；新增 decor 键 `seek_thumb`（链 `player_seekbar_playback_thumb`）→ PixelSlider thumb 槽 Success 时 `Image` 替 10×22 像素块；新增 `player_play/pause/prev/next`（链 `player_btn_*`/`player_btn_*_normal`）→ PlayerTransportRow 中三键 Success 时以 `Image(Fit)` 替像素图标（play 64dp/键区 72dp，prev·next 44dp/键区 56dp，保 48dp 触控+语义+按压 alpha 0.65；buffering 态回落现有 Loader 分支）；新增 `player_cover_default`（链 `player_albumcover_default`→`player_albumcover_bg`）→ PlayerCover 占位/失败态 Success 时 `Image(Crop)` 替 Music 图标 | PixelControls+PlayerScreen+Parser |
| 11 | 4dp 阶梯硬影在柔美壁纸下拖脏灰带（最近播放卡片/大封面/按钮） | `PixelDecor` 增 **`softChrome: Boolean`**（Theme.kt 装配 = `pack != null && !pack.isDark`）；`pixelShadow`/`pixelFrame`/`pixelPressable` 改 `Modifier.composed` 读取该位 → **有效位移/影偏移 softChrome 时 `min(offset, 2.dp)`**（按压平移同步收 2dp 保落影语义）；无包/暗包不变 | PixelShapes+PixelEffects+Theme.kt |
| 12 | `skin_divider_color=#0d…`（5% α）→ pxBorder≈pxSurface（对比 ~1.06）→ 未选 Radio/关态 Switch/卡边隐形 | pxBorder 链末端加**对比度地板**：`contrastRatio(pxBorder, pxSurface) < 1.15` → `mix(pxText, pxSurface, 0.35f)`（keyHit 取两源或） | Parser |
| 13 | 空态孤字（并入 #7）；胶囊内 TrackCover steps=2 阶梯切角与圆胶囊冲突 | MiniPlayer 封面 `steps = if (capsuleActive) 0 else 2`（steps=0 → PixelCornerShape 退化为矩形，胶囊内去阶梯感） | MiniPlayer |

## 1. Parser 链终表（`ThemePackParser.kt`）

```
pxBorder    = skin_divider_color(over pxSurface) → skin_button_border_color(over) → shade(pxSurface,.18)
              ── 新增地板 ── contrastRatio(pxBorder, pxSurface) < 1.15
                           → mix(pxText, pxSurface, 0.35f)  (keyHit = pxText||pxSurface)
```

### 新增单件装饰槽（`DECOR_SLOT_SINGLE`，均 `allowNinePatch = false`）

| decor 键 | 候选链（首命中） |
|---|---|
| `player_play` | `player_btn_play` → `player_btn_play_normal` |
| `player_pause` | `player_btn_pause` → `player_btn_pause_normal` |
| `player_prev` | `player_btn_pre` → `player_btn_pre_normal` → `player_btn_prev` → `player_btn_prev_normal` |
| `player_next` | `player_btn_next` → `player_btn_next_normal` |
| `seek_thumb` | `player_seekbar_playback_thumb` → `player_seekbar_thumb` |
| `player_cover_default` | `player_albumcover_default` → `player_albumcover_bg` |

`MAX_DECOR_FILES` 16 → **24**（单件 13 + 成对 4 = 满配 17 键留余量）。
manifest schemaVersion 不变（decor 键集纯增量，v2 快照兼容——缺新键仅不渲染对应装饰）。

### `PixelDecor` 新字段（`PixelEffects.kt`）与 Theme.kt 装配

```kotlin
val playerPlayPath: String? = null,        // decorPaths["player_play"]
val playerPausePath: String? = null,       // decorPaths["player_pause"]
val playerPrevPath: String? = null,        // decorPaths["player_prev"]
val playerNextPath: String? = null,        // decorPaths["player_next"]
val seekThumbPath: String? = null,         // decorPaths["seek_thumb"]
val playerCoverDefaultPath: String? = null,// decorPaths["player_cover_default"]
val softChrome: Boolean = false,           // pack != null && !pack.isDark（亮包软 chrome）
```

## 2. 文件域划分（互不重叠，可并行）

### 单元 A — core/themepack（Parser + 测试）
- `app/src/commonMain/.../core/themepack/ThemePackParser.kt`：pxBorder 地板闸 + 6 新单件槽 + `MAX_DECOR_FILES` 24
- `app/src/commonTest/.../ThemePackParser*Test.kt`（本域内全部测试文件）：
  pxBorder 5%α → 地板触发断言（6048/6190 走查值）；新槽链表存在性与密度择优；键数走查更新（11→17）

### 单元 B — pixel 构件 + 主题装配
- `ui/pixel/PixelEffects.kt`：`PixelDecor` 增 7 字段（§1 终表签名）
- `ui/pixel/PixelShapes.kt`：`pixelShadow`/`pixelFrame`/`pixelPressable` 三者改 `Modifier.composed` 读 `LocalPixelDecor.current.softChrome` → soft 时有效 offset `min(offset, 2.dp)`
- `ui/pixel/PixelControls.kt`：`PixelSlider` — `trackColor` `pxBorder`→`pxPrimaryDim`；`thumbBorder` 非拖 `pxShadow`→`pxBorderHi`；thumb 槽读 `LocalPixelDecor.current.seekThumbPath`（`rememberDecorPainter`）→ Success 时 `Image(22dp, Fit)` 替像素块
- `ui/theme/Theme.kt`：`PixelDecor` 装配增 6 路径字段 + `softChrome = !it.isDark`

### 单元 C — 外壳/导航/迷你条/主页列表
- `ui/components/MiniPlayerSlot.kt`：胶囊 Spacer 在 padding 后、`paintDecorBackground` 前插 `clip(RoundedCornerShape(percent = 50))`（import `androidx.compose.foundation.shape.RoundedCornerShape`/`androidx.compose.ui.draw.clip`）
- `feature/player/MiniPlayer.kt`：进度条 `padding(start=38.dp, end = if (pendant!=null) 14.dp+pendantW+8.dp else 38.dp)`（pendantW = `20dp * intrinsicW/intrinsicH`，由内禀比折算；fallback 152dp）；`TrackCover(steps = if (capsuleActive) 0 else 2)`
- `ui/components/CoverImage.kt`：仅当 steps=0 路径有缺漏时顺手收口（`PixelCornerShape(steps=0)` 应已退化为矩形——先验证后动）
- `ui/components/AppScaffold.kt`：nav_bg `paintDecorBackground` 的 `anchor` `Center`→`BottomCenter`
- `ui/nav/MeowSyncNavHost.kt`：NavHost 级 `enterTransition=fadeIn(240)`、`exitTransition=fadeOut(240)`、`popEnter=player?None:fadeIn(240)`、`popExit=fadeOut(240)`；`Routes.Queue`/`Routes.Lyrics` 目的地级 enter/popExit 见 §0#5；player 四段专写不变
- `feature/home/LibraryTab.kt`：空态副标题改 `Web 端收藏的歌单会同步到这里`；`fillParentMaxHeight(0.5f)`→`0.46f`

### 单元 D — 屏面（player/lyrics/queue/子页）
- `feature/player/PlayerScreen.kt`：playerBg 染层 `0.55→0.45 / 0.72→0.50`（luma 分支不动）；`PlayerTransportRow` 中 prev/play/next 三键接 decor（§0#10 口径）；`PlayerCover` 占位接 `playerCoverDefaultPath`（Success → `Image(Crop, fillMaxSize)` 替 72dp Music 图标）
- `feature/player/LyricsScreen.kt`：lyricsBg 染层同降档；内容区顶/底渐隐带（§0#8）；底栏 `lyricsBg != null` → 透明 + 藏两条 PixelDivider；`lyricsTimeLabel` `" / "`→`"/"`
- `feature/player/QueueScreen.kt`：`containerColor = Color.Transparent`（行 179 pxBg → 透明）
- `feature/settings/SettingsScreen.kt`、`feature/search/SearchScreen.kt`、`feature/history/HistoryScreen.kt`、`feature/downloads/DownloadsScreen.kt`、`feature/playlist/PlaylistScreen.kt`：Scaffold 补 `containerColor = Color.Transparent`

## 3. 纪律

- 装饰资产**全部 Success 门控**，Loading/Error 回落现行像素形态；`LocalPixelDecor` 路径存在≠激活。
- 不改 `Modifier.paint`、不引入测量参与型修饰——装饰绘制只走 `clipToBounds().drawBehind`/`clip` 路径。
- 子页透明化后**不追加**壁纸 Image——`main_bg` 由 AppScaffold 底层 Spacer 统一垫底，NavHost 容器透明自然透出。
- 挂件/进度条碰撞修在进度条侧（右内缩），挂件位置不动。
- 各单元只改本域文件；跨域契约以 §1 字段/键名终表为准（B 出签名、A 出键名、C/D 消费）。
- 验证：`./gradlew :app:testDebugUnitTest`（或仓内既定 test task）+ `lintDebug` 全绿；新测试随 A 域落地。
