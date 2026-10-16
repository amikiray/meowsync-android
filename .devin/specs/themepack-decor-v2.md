# 规格：主题包装饰资产扩展 v2（tab 图标 / 底栏背景 / MiniPlayer 皮肤化）

状态：实施规格（themepack-candidate-A §4.4 白名单扩展——A 已落地为 v1，本文以
**兼容演进**为准；与 A 冲突处以本文裁决为准）。
范围：Android 导入链路 + 双端渲染层；iOS 仍无导入入口（A §8.2 不变），渲染层
改动全部落在 commonMain 组件，iOS 装配零接线自动跟随。

**一句话**：QQ 皮肤包的底栏立绘图标（`skin_tab_*_{normal,selected}`）、底栏带
背景（`navigation_bg` 族）、MiniPlayer 胶囊背景（`skin_mini_player_bg`）与默认
封面（`minibar_album_default`）进入白名单；manifest `decor` 槽位扩容但
**schemaVersion 不 bump**（Map 键集天然前向兼容）；渲染侧 `PixelNavItem` 加
`decorSlot` 声明槽、`PixelNavBar/PixelNavRail` 内部经 `LocalPixelDecor` 解算
装饰图——与本仓「组件内读主题 Local」惯例同构。

## 0. 决策卡（裁定摘要，理由在对应节）

| # | 决策点 | 裁定 | 备查 |
|---|---|---|---|
| E1 | tab 键命名 | **MeowSync 槽位名**（`tab_library`/`tab_archive`），Parser 持 QQ→槽位候选链；不用 QQ 语义名直传 | §3.2 |
| E2 | `*.9.png` | **收取 + 落盘保留双后缀 + 渲染侧统一源裁 1px**（B 案改良）；npTc 拉伸区不还原（FillBounds 近似） | §6 |
| E3 | schemaVersion | **保持 1**：`decor` 是开 Map，新键双向兼容，无迁移 | §4.2 |
| E4 | 渲染接线 | `PixelNavItem.decorSlot` + 组件内读 `LocalPixelDecor`；底栏列底图挂 AppScaffold bottomBar Column | §5 |
| E5 | 顶栏换肤 | **不纳入 v2**（范围控制 + 两包资产实测全透明无收益） | §2.4/§11 |
| E6 | 像素风一致性 | **原图直出**——不做 coverDither/像素化后处理 | §7 |
| E7 | 装饰件护栏 | `MAX_DECOR_FILES` 4→**16**；单件 8MiB 不变 | §9 |
| E8 | 「已下载」无 QQ 对应物 | 走 `skin_tab_2/3/4/…` 立绘链；`my_music_downloaded.png`（44px 扁平小图标）**不入链**（风格断层） | §3.3 |

## 1. 目标与范围

**目标**（用户诉状：主题包"只换色"）：

- 底栏 `PixelNavBar`/`PixelNavRail` 两 tab 图标 → 皮肤包立绘双态图对；
- 底栏带背景（MiniPlayer + TabBar 所在 Column）→ `navigation_bg` 族图像
  （两样本实测**全透明**→透出主背景壁纸，恰是 QQ 观感）；
- MiniPlayer 条 → `skin_mini_player_bg` 淡色胶囊底图；
- MiniPlayer 封面占位 → `minibar_album_default`（QQ 迷你条默认封面语义）。

**非目标（v2 明确不做）**：

- 顶栏换肤（`skin_topbar_bg_img`/`skin_topbar_bg_color` 两样本均为透明占位，
  无收益；顶栏`pxSurface`+`pxBorder` 底边是像素壳结构件）——E5；
- npTc 拉伸区/内容 padding 的九宫格真渲染（v2 用 FillBounds 近似，§6.4）；
- `*.pag` 动效、`skin_mini_player_pendant` 挂件层、PlayerScreen 的
  `player_theme_bg` 接线（v1 已抽取落盘，渲染挂载留后续单元）、
  `skin_user_card_bg_img`（无对应界面元素）；
- `theme_mode`/主题包选择 UI 的任何改动。

## 2. 素材事实（两包实测复核，`%TEMP%/qqmusic-theme/{id}-skin/res/`）

### 2.1 尺寸/通道/透明统计（PIL 实测）

| 资产（xhdpi 除非另注） | 6048 | 6190 | 关键事实 |
|---|---|---|---|
| `skin_tab_mine_{n,s}.png` | 120×100 RGBA | 120×100 | 立绘，normal=灰调 / selected=彩色白高光 |
| `skin_tab_{1..5}_{n,s}.png` | 120×100 ×5 对 | 同 | 编号 tab 立绘（不同姿势） |
| `skin_tab_{home,live,radio,video,putoo}_{n,s}.png` | 120×100 ×5 对 | 同 | 命名 tab 立绘 |
| `skin_tab_*_click.pag` | 存在 | 存在 | **PAG 不支持——恒 skipped** |
| `skin_mini_player_bg.9.png` | 642×90 RGBA | 642×90 | 胶囊形（左平直右圆端）；6048=#D8CEE2 / 6190=#FFE2F0 |
| `minibar_bg.9.png` | 750×90 RGB | 750×90 | 平直渐变条（无 alpha） |
| `skin_minibar_bg.9.png` | 750×253 RGB | 750×253 | 高渐变带——253px@xhdpi≈126dp，几何恰覆盖"迷你条+tab 条"合带 |
| `navigation_bg.9.png` | 750×140 RGBA | 750×140 | **两包均全透明**（103224/105000 像素 α=0） |
| `skin_common_tab_img.png` | 4×4 全透明 | 4×4 全透明 | drawable/ 无密度限定 |
| `skin_topbar_bg_img.png` | 4×4 全透明 | 4×4 全透明 | 同上 |
| `minibar_album_default.png` | 80×80（hdpi） | 80×80 | 半透明像素装饰占位（星形件） |
| `player_albumcover_default.png` | 540×540 | 540×540 | 播放器默认封面 |
| `skin_mini_player_pendant.png` | 无 | 260×40 | 仅 6190——不入 v2 |
| `my_music_downloaded.png` | 44×44 | 44×44 | 扁平小图标——不入链（E8） |
| `mini_player_backgreen_bg.png` | 4×4 | 4×4 | QQ 默认绿迷你条——非皮肤件，不入链 |

### 2.2 `*.9.png` 实为 aapt 编译态（裁定 E2 的实据）

逐件核验 PNG chunk 链：两包全部 4 件 `.9.png` 均含 **`npOl` + `npTc` 辅助
chunk**（aapt 编译产物签名；`npTc` 内嵌 xDivs/yDivs/颜色表，`npOl` 存光学
边界）。像素层实测佐证：

- `skin_mini_player_bg`（642×90）：四边 1px **无黑色引导线**——顶行
  597/642 为胶囊紫、左列全不透明、右列全透明（圆端收边）；即边框位已是
  内容像素，引导线信息只活在 npTc chunk 里。
- `navigation_bg`：全图 α=0——"底导航背景"在这两包里就是透明画布
  （QQ 语义 = tab 条透明压壁纸）。
- `skin_common_tab_img`/`skin_topbar_bg_img`：4×4 全透明 tile，与
  config `skin_common_tab_color=#00000000`/`skin_topbar_bg_color=#00000000`
  互相印证——"用图不用色"的配置在两包里等价于全透明。

**结论修正侦察结论**：全部目标背景件只有 `.9.png` 形态、无平替 PNG
（`mini_player_backgreen_bg.png` 是 QQ 默认绿条而非皮肤件）——
候选 c（拒收 .9.png）= 放弃全部背景件，否决。

### 2.3 QQ→MeowSync 语义错位（E1 输入）

QQ 底 tab 语义集（`mine`=我的、`home`=首页、`live`=直播、`radio`=电台、
`video`=视频、`putoo`=扑通、`1..5`=编号主 tab）与 MeowSync 双 tab
（`LIBRARY`=我的歌单、`ARCHIVES`=已下载）**无 1:1 映射**：「已下载」在 QQ
是"我的"页内功能而非 tab。立绘是纯装饰资产（QQ 自己拿库洛米立绘当"直播"
图标用）——**语义对齐不可达，姿态对齐即可达**。

### 2.4 顶栏：无源可换

`skin_topbar_bg_img.png` 4×4 全透明 + `skin_topbar_bg_color=#00000000`——
两包顶栏资产=空。纳入则唯一行为是"顶栏底图=透明"（现状已是透明上叠
pxSurface）——零差异改动，E5 出范围。

## 3. 白名单终表（decor 键 → 源 glob → 链）

记法：源 stem 均在 `res/drawable{,-hdpi,-xhdpi,-xxhdpi}/` 下；
密度择优沿用 v1 `densityRank`（xxhdpi>xhdpi>hdpi>drawable，同名多件取最高
密度一件）；`→` 为候选链顺序（首个命中即取，未取件记 skippedAssets）。
扩展名白名单：`png|jpg|jpeg|webp` + **`9.png`**（`.9.png` 视作一个扩展名
单元参与 stem 匹配）。

| decor 键 | 源候选链（stem） | 成对 | 落盘文件名 |
|---|---|---|---|
| `main_bg` | `main_bg` | 单 | `main_bg.<ext>`（v1 不变） |
| `player_theme_bg` | `player_theme_bg` | 单 | `player_theme_bg.<ext>`（v1 不变，渲染仍留后续单元） |
| `nav_bg` | `navigation_bg` → `skin_minibar_bg` → `skin_common_tab_img` | 单 | `nav_bg.<ext>` |
| `mini_player_bg` | `skin_mini_player_bg` → `minibar_bg` | 单 | `mini_player_bg.<ext>` |
| `mini_cover` | `minibar_album_default` → `player_albumcover_default` | 单 | `mini_cover.<ext>` |
| `tab_library` | `skin_tab_mine` → `skin_tab_home` → `skin_tab_5` → `skin_tab_1` | **成对** | `tab_library_normal.<ext>` / `tab_library_selected.<ext>` |
| `tab_archive` | `skin_tab_2` → `skin_tab_3` → `skin_tab_4` → `skin_tab_putoo` → `skin_tab_live` → `skin_tab_radio` → `skin_tab_video` | **成对** | `tab_archive_normal.<ext>` / `tab_archive_selected.<ext>` |

单包最多抽取 2+1+1+1+4=**9 件**；单件 ≤8MiB 不变（§9）。

### 3.1 `nav_bg` 链注

`navigation_bg` 是 QQ 底导航条底图（权威语义）；`skin_minibar_bg`（750×253
≈126dp 高）按实测几何是"迷你条+tab 条"合带底图——恰好覆盖
AppScaffold bottomBar Column 的纵向范围，作为无 navigation_bg 包的次选；
`skin_common_tab_img` 是通用 tab 条底图兜底（4×4 tile 拉伸=平色，或透明）。

**两样本行为**：navigation_bg 命中但全透明 → 底栏带透明透出主背景
（§5.4 实现：列底不画 pxSurface）。这就是"换底栏背景"在两包上的实际表现
——透明即皮肤意图，不是退化。

### 3.2 键名裁定（E1）：槽位名而非 QQ 语义名

manifest `decor` 键 = **MeowSync 槽位名**（`tab_library`/`tab_archive`，
与 `HomeTab.LIBRARY/ARCHIVES` 同名同语义），非 `tab_mine`/`tab_2` 等 QQ
词表。理由：

1. **渲染层零 QQ 知识**——`PixelNavItem.decorSlot` 声明自己是什么槽，
   `Theme.kt` 装配时按槽名取路径；包词表差异（未来非 mine/编号命名的包、
   非 QQ 来源包）只在 Parser 候选链一处吸收，manifest/渲染层纹丝不动——
   与 §3.5 色槽"候选链→固定槽"的 A 案惯用形制一致。
2. **QQ 语义对不齐**（§2.3）：`tab_mine` 对"我的歌单"是近似而非同义；
   把 QQ 词表写进 manifest 会造成"语义准确"的假契约。
3. **幂等可读**：`decor/tab_library_normal.png` 落盘名自解释。

链排序理由：`tab_library` 先 `skin_tab_mine`（"我的"≈我的歌单，库洛米
读书立绘贴库页语义），`home`/`5`/`1` 依次递降保覆盖；`tab_archive` 从
编号 2 起（编号链与 library 链**互斥不重叠**——两槽各自取用，避免一图
两用错位；putoo/live/radio/video 为纯覆盖兜底）。

### 3.3 「已下载」回落（E8）

QQ 资产里语义最近的 `my_music_downloaded.png` 是 44×44 扁平单色小图标
（310B）——与 120×100 立绘并排是肉眼可见的风格断层，**不入链**。已下载
tab 走 `skin_tab_2/3/4/…` 立绘链——QQ 对装饰图本就是无语义使用
（"直播"也用库洛米），姿态差异足以区分两个 tab。装饰全缺席时回落像素
图标染主题色（§8 回落矩阵）。

### 3.4 成对门控（pair gating）

tab 槽**双态齐备才成对发出**：槽位链上首个 `_normal` 与 `_selected` 均存在
（各自独立密度择优）的 stem 胜出 → 同发两键；只有单态的 stem 不入成品，
其文件照常记 skippedAssets（孤件留档排查），槽位继续探下一 stem。
理由：QQ 语义 normal=灰调、selected=彩色——normal 孤件渲染在选中态=
"选中显示未选图"，比纯像素图标更误导；成对或全无是确定性规则。

渲染层侧 Theme.kt 装配再做一次双键齐查（§5.2）——对手工改过的
manifest/半删文件是第二道闸。

## 4. theme.json schema 演进

### 4.1 manifest 字段

`ThemePackManifest` **零字段变更**——`decor: Map<String, String>` 是开 Map，
新键直接进表：

```jsonc
"decor": {
  "main_bg": "decor/main_bg.png",
  "player_theme_bg": "decor/player_theme_bg.jpg",
  "nav_bg": "decor/nav_bg.9.png",
  "mini_player_bg": "decor/mini_player_bg.9.png",
  "mini_cover": "decor/mini_cover.png",
  "tab_library_normal": "decor/tab_library_normal.png",
  "tab_library_selected": "decor/tab_library_selected.png",
  "tab_archive_normal": "decor/tab_archive_normal.png",
  "tab_archive_selected": "decor/tab_archive_selected.png"
}
```

落盘文件名规则变更：**输出名 = `<decor键>.<源扩展名>`**（不再是源文件名
直存）——`skin_tab_mine_normal.png` 落盘为 `tab_library_normal.png`；
`.9.png` 双后缀保留（`nav_bg.9.png`）作渲染侧裁边信号与来源标记（§6.3）。
v1 键（`main_bg`/`player_theme_bg`）文件名形态逐字不变，存量 manifest
逐字兼容。

### 4.2 schemaVersion：保持 1（E3）

- 旧 v1 store 读 v2 manifest：`decorPaths` 多出陌生键 → v1 `PixelDecor`
  两参构造按名取 `main_bg`/`player_theme_bg`，新键自然不读——不炸；
- 新 v2 store 读 v1 manifest：新键缺席 → `decorPaths` 无键 →
  `PixelDecor` 新槽 null → 像素回落——不炸；
- `colors`/`matchedKeyCount` 语义不变，快照解码路径零 diff；
- `skippedAssets` 仅条目数变多（链落选件/双态孤件按既有口径记账）。

schemaVersion 的语义是"快照格式版本"——格式未变不 bump；候选链调优
属解析器演进（v1 既定规则：存量包快照不随解析器漂移，重导即取新链）。

### 4.3 模型改动（签名级）

```kotlin
/** draft.decor 由"文件名→字节"升级为"decor键→带名资产"，键稳定隔离源名漂移 */
class ThemePackDecorAsset(
    val fileName: String,        // "<decor键>.<ext>"——.9.png 双后缀保留
    val bytes: ByteString,
)

class ThemePackDraft(
    ...,
    val decor: Map<String, ThemePackDecorAsset>,   // "tab_library_normal" → asset
    ...,
)
```

Store 落盘：`fs.write(wip/"decor"/asset.fileName)`；manifest
`decor[key] = "decor/${asset.fileName}"`。`ThemePack.decorPaths`、
`ThemePackManifest` 形状不变。

## 5. 渲染接线面（签名级）

### 5.1 `PixelDecor` v2（ui/pixel/PixelEffects.kt 追加槽位）

```kotlin
@Immutable
class PixelDecor(
    val mainBgPath: String? = null,
    val playerBgPath: String? = null,
    /** 底栏带（MiniPlayer+TabBar 合带 Column）底图——*.9.png 走裁边绘制 */
    val navBgPath: String? = null,
    /** MiniPlayer 槽底图（胶囊）；present 时槽不画 pxSurface 底与 2dp 顶光 */
    val miniPlayerBgPath: String? = null,
    /** MiniPlayer 封面占位图（TrackCover 无封面时） */
    val miniCoverPath: String? = null,
    /** 底栏 tab 装饰图对：槽名 → 双态路径对（"tab_library"/"tab_archive"） */
    val tabIcons: Map<String, PixelTabIcons> = emptyMap(),
) {
    companion object {
        val None = PixelDecor()
        const val SLOT_TAB_LIBRARY = "tab_library"
        const val SLOT_TAB_ARCHIVE = "tab_archive"
    }
}

/** tab 双态装饰图对——成对语义见 §3.4（单态不得入槽） */
@Immutable
class PixelTabIcons(val normalPath: String, val selectedPath: String)
```

`LocalPixelDecor`/`PixelTheme`/`MeowSyncTheme` 签名不变；
`pixelDecorBackdrop()` 不变。

### 5.2 Theme.kt 装配（`remember(pack)` 块内扩展，+~10 行）

```kotlin
val decor = remember(pack) {
    pack?.let {
        PixelDecor(
            mainBgPath = it.decorPaths["main_bg"],
            playerBgPath = it.decorPaths["player_theme_bg"],
            navBgPath = it.decorPaths["nav_bg"],
            miniPlayerBgPath = it.decorPaths["mini_player_bg"],
            miniCoverPath = it.decorPaths["mini_cover"],
            tabIcons = buildMap {
                tabPairOf(it.decorPaths, PixelDecor.SLOT_TAB_LIBRARY)?.let { p -> put(PixelDecor.SLOT_TAB_LIBRARY, p) }
                tabPairOf(it.decorPaths, PixelDecor.SLOT_TAB_ARCHIVE)?.let { p -> put(PixelDecor.SLOT_TAB_ARCHIVE, p) }
            },
        )
    } ?: PixelDecor.None
}

/** 双键齐才成对——manifest 缺一键即整槽回落（§3.4 第二道闸） */
private fun tabPairOf(paths: Map<String, String>, slot: String): PixelTabIcons? =
    paths["${slot}_normal"]?.let { n ->
        paths["${slot}_selected"]?.let { s -> PixelTabIcons(n, s) }
    }
```

### 5.3 装饰图绘制辅助（PixelEffects.kt 追加，v2 统一入口）

```kotlin
/**
 * 装饰资产 Painter：okio Path 模型（与 pixelDecorBackdrop 同族 coil 链）。
 * 消费方拿 `painter.state` 做回落（非 Success → 像素回落件）。
 */
@Composable
fun rememberDecorPainter(path: String): AsyncImagePainter =
    rememberAsyncImagePainter(remember(path) { path.toPath() })

/**
 * 装饰底图绘制：FillBounds 拉伸铺底；`ninePatch=true`（按路径 .9.png 后缀判定）
 * 时把绘制源内缩 1px——剥 raw 9patch 引导线/compiled 9patch 边缘安全余量（§6）。
 * paint 挂在元素背景位，clipToBounds 裁掉出界环。
 */
fun Modifier.paintDecorBackground(
    painter: Painter,
    ninePatch: Boolean = false,
): Modifier = this
    .clipToBounds()
    .paint(
        if (ninePatch) NinePatchCropPainter(painter) else painter,
        contentScale = ContentScale.FillBounds,
    )
```

`NinePatchCropPainter`（~25 行 private Painter 包装）：`onDraw` 内
`withTransform({ scale(iw/(iw-2f), ih/(ih-2f), pivot=center) })`
后 `delegate.draw(size)`——源四周 1px 环被推至裁界外；`iw/ih ≤ 2`
直接放行（§6.2 公式与退化）。

### 5.4 AppScaffold bottomBar 列底（AppScaffold.kt ~L253 区）

```kotlin
val navBgPath = LocalPixelDecor.current.navBgPath
val navPainter = navBgPath?.let { rememberDecorPainter(it) }
val navBgActive = navPainter != null &&
    navPainter.state is AsyncImagePainter.State.Success
Column(
    Modifier
        .fillMaxWidth()
        .then(
            when {
                bottomBarEmpty -> Modifier          // 空壳恒透底（现有语义不动）
                navBgActive -> Modifier.paintDecorBackground(
                    navPainter!!, ninePatch = navBgPath!!.endsWith(".9.png"))
                else -> Modifier.background(PixelColors.pxSurface)
            },
        )
        .navigationBarsPadding(),
) { /* MiniPlayerSlot + HomeTabBar 不动 */ }
```

- nav_bg 激活时列底**不画 pxSurface**——透明图透出主背景壁纸
  （QQ 观感，§3.1）；Loading/Error → pxSurface 回落（确定态不闪烁）；
- image 覆盖 `navigationBarsPadding` 区——皮肤底图延伸到手势条（QQ 同款）。

### 5.5 PixelNavItem + PixelNavBar/PixelNavRail（PixelBars.kt）

```kotlin
data class PixelNavItem(
    val icon: ImageVector,
    val label: String,
    val contentDescription: String? = null,
    /** v2 装饰槽名——非 null 且 LocalPixelDecor.tabIcons 含此键时立绘替换像素图标 */
    val decorSlot: String? = null,
)
```

两处 item 体内共用私有件 `NavItemIcon(item, isSel)`（替换现有两段
`Icon(...)` 20dp 块）：

```kotlin
@Composable
private fun NavItemIcon(item: PixelNavItem, isSel: Boolean) {
    val icons = item.decorSlot?.let { LocalPixelDecor.current.tabIcons[it] }
    if (icons == null) {
        Icon(item.icon, null, tint = if (isSel) pxPrimary else pxTextDim,
             modifier = Modifier.size(20.dp))
        return
    }
    val path = if (isSel) icons.selectedPath else icons.normalPath
    val painter = rememberDecorPainter(path)
    if (painter.state is AsyncImagePainter.State.Success) {
        Image(painter, null, Modifier.size(DECOR_TAB_ICON_SIZE),
              contentScale = ContentScale.Fit)   // 28dp：120×100 立绘的可视下限
    } else {
        Icon(item.icon, null, tint = if (isSel) pxPrimary else pxTextDim,
             modifier = Modifier.size(20.dp))    // 加载中/失败 → 像素图标，无空帧
    }
}
```

- `DECOR_TAB_ICON_SIZE = 28.dp`（私有常量，可评审微调）——icon cell 高由
  20→28dp，底栏 ~+8dp；8×3 选中色块与 caption label **保留不动**
  （像素壳 motif + 选中可读性双保）；item 触控热区（整列 clickable）不变；
- `PixelNavBar` 底：nav_bg 激活时 `.background(Color.Transparent)` 替代
  `.background(pxSurface)`——否则 Column 上的皮肤图被 NavBar 自带底盖住；
  `PixelDivider(2dp)` 顶描边保留（像素壳边界感）。
- `PixelNavRail`：侧栏几何与 QQ 横带图不匹配——**底图不换**（恒 pxSurface），
  仅 icon 立绘经同一 `NavItemIcon` 生效。
- `HomeScreen.kt`：`HomeNavItems` 两项补 `decorSlot = PixelDecor.SLOT_TAB_LIBRARY`
  /`SLOT_TAB_ARCHIVE`——list 静态常量保留（slot 名是编译期常量）。

### 5.6 MiniPlayerSlot（ui/components/MiniPlayerSlot.kt）

```kotlin
val miniBg = LocalPixelDecor.current.miniPlayerBgPath
val miniPainter = miniBg?.let { rememberDecorPainter(it) }
val capsule = miniPainter?.takeIf { it.state is AsyncImagePainter.State.Success }
Box(
    Modifier.fillMaxWidth().then(
        if (capsule != null) {
            Modifier.paintDecorBackground(
                capsule, ninePatch = miniBg!!.endsWith(".9.png"))
        } else {
            Modifier.background(PixelColors.pxSurface)
        },
    ).drawWithContent {
        drawContent()
        if (capsule == null && size.height > 0f) {
            drawRect(borderHi, size = Size(size.width, 2.dp.toPx()))  // 顶光仅像素壳态
        }
    },
) { MiniPlayerContent(...) }
```

- 胶囊激活：槽体画皮肤图，**省 pxSurface 底与 2dp pxBorderHi 顶光**——
  胶囊自带圆角边界，再叠像素硬光=双层 chrome（§2.1 形态：胶囊透明圆端
  会露出列底 nav_bg/壁纸，浮丸观感即 QQ 语义）；
- 胶囊 Loading/Error → 原状回落（pxSurface+顶光），无中间态。

### 5.7 MiniPlayer 默认封面（MiniPlayer.kt + CoverImage.kt）

`MiniPlayerBody` 内 `TrackCover` 调用点加参：

```kotlin
TrackCover(track = item.track, sizePx = MINI_COVER_PX,
           placeholderPath = LocalPixelDecor.current.miniCoverPath, ...)
```

`CoverImage`/`TrackCover` 增可选参 `placeholderPath: String? = null`
（默认 null=现状零改动，仅 MiniPlayer 传——`minibar_album_default` 语义是
**迷你条**默认封面，不外溢到列表/播放器封面位）；实现 = `CoverPlaceholder`
层内：path 非空 → AsyncImage(Crop) 取代 Music 图标（pxSurfaceHi 底与 1dp
描边保留——占位仍是像素壳件，立绘只换图标位）。

### 5.8 PlayerScreen / 顶栏 / ThemePackSheet

不动。`player_theme_bg` 维持"已抽取落盘未接线"现状（v1 注释口径延续）。

## 6. `*.9.png` 处理裁定（E2）

### 6.1 三案对照

| 案 | 结论 | 理由 |
|---|---|---|
| a 解析期剥边重编码 | **否决** | commonMain 需 PNG 解码+编码（skiko `Image.makeFromEncoded`+encode），themepack 层新增图像管线与双端 actual 面；收益仅为省渲染侧一个 ~25 行 Painter |
| b 渲染侧裁边 | **采纳（改良版）** | 见 §6.2——对编译态 .9.png 等效零损，对 raw .9.png 剥引导线，一条路径通吃 |
| c 拒收 .9.png | **否决** | 两包全部目标背景件（nav/minibar/mini_player）只有 .9 形态无平替（§2.2 实证），拒收=放弃全部背景件 |

### 6.2 采纳形态与实测依据

实测（§2.2）：QQ 包内 `.9.png` 是 **aapt 编译态**——`npOl`/`npTc` chunk
携带拉伸信息，位图四边 1px 已是内容像素（无黑引导线）。故：

- **Parser**：`*.9.png` 按 §3 白名单收取（文件名尾 `.9.png` 匹配 stem），
  字节原样落盘，文件名保留双后缀；
- **渲染**：所有 `*.9.png` 路径统一走 §5.3 `paintDecorBackground(ninePatch=true)`：
  Painter 包装把源四周内缩 1px（`scale = iw/(iw-2)` 居中放大，出界环被
  `clipToBounds` 裁掉）——
  - 对编译态件：牺牲 1px 内容边（胶囊 AA 边缘，不可见）；
  - 对 raw 件（假设的未编译包）：剥掉黑引导线，免于黑框事故；
  - 唯一路径，无需解析期判 chunk（PNG chunk 走查留给需要 npTc 的未来版本）。

### 6.3 拉伸区失真边界（明示取舍）

npTc 的 xDivs/yDivs（九宫格拉伸区）**v2 不还原**——`FillBounds` 全图拉伸：

- `mini_player_bg` 胶囊（642×90→~370×59dp）：右圆端横压 ~15%——胶囊仍是
  胶囊，视觉可辨差异小；QQ 原版拉伸区中段平铺、两端保形。
- `nav_bg` 平色/透明件、`minibar_bg` 渐变条：FillBounds 无损。
- 升级钩子：若后续要真九宫格，Parser 加 PNG chunk 走查（npTc 头 32B +
  数组段，~80 行纯字节解析）+ 3×3 srcRect 绘制——v2 存储/manifest 不必变。

## 7. 像素风一致性裁定（E6）：原图直出

库洛米立绘是平滑卡通 PNG（120×100，α 通道抗锯齿），非像素风。裁定
**不加 coverDither/像素化后处理**：

1. QQ 原版即直出——皮肤意图是展示角色，像素化 120px 源在 28dp 目标框
   等于再降 4 倍分辨率，立绘糊成色团（负收益）；
2. 仓内无图像处理管线——`pixelScanline`/`rememberBayerBrush` 都是屏幕空间
   叠层，不是内容变换；为装饰件引入滤波链是新依赖面；
3. 底栏/迷你条本就不挂扫描线/抖动叠层（叠层只作用于 AppScaffold 底衬），
   直出与现状视觉秩序一致——"壳像素、肤原图"的分层正是 QQ 皮肤在像素壳
   下的合理落点。

文案不改动，不额外提示"非像素风"（设置面板 v1 已有"近似配色"质量兜底
语义覆盖）。

## 8. 回落矩阵（渲染态逐格）

| 条件 | 底栏图标 | 底栏带底 | MiniPlayer 底 | MiniPlayer 封面占位 |
|---|---|---|---|---|
| 无包/pixel 态 | 像素图标染色（现状） | pxSurface（现状） | pxSurface+顶光（现状） | Music 图标占位（现状） |
| 包无新 decor 键（v1 包） | 同上 | 同上 | 同上 | 同上 |
| tab 槽单态/双态皆缺 | 该槽像素图标 | — | — | — |
| tab 图 decode 中/失败 | 该槽像素图标（无空帧） | — | — | — |
| nav_bg 存在且透明 | — | 透明→主背景透出 | — | — |
| nav_bg decode 中/失败 | — | pxSurface 回落 | — | — |
| mini_player_bg decode 中/失败 | — | — | pxSurface+顶光回落 | — |
| nav_bg 有而 mini_player_bg 无 | — | 皮肤图 | 列底图透出（无槽底图） | — |
| mini_player_bg 有而 nav_bg 无 | — | pxSurface | 胶囊浮于 pxSurface | — |
| bottomBarEmpty | — | 恒透明（现有语义） | （槽高 0 不画） | — |

判定统一在消费点用 `painter.state is Success` 门控——Loading 期给回落态
而非半成品态，省一次重绘跳变。

## 9. 护栏更新

| 护栏 | v1 | v2 | 理由 |
|---|---|---|---|
| `MAX_DECOR_FILES` | 4 | **16** | 全键满配 9 件；16 留一倍余量抗未来扩槽 |
| `MAX_DECOR_BYTES` 单件 | 8MiB | 不变 | 实测最大件 ~22KB；8MiB 仍宽限 |
| `MAX_EXTRACTED_TOTAL` | 64MiB | 不变 | 双帽总量语义覆盖新件 |
| `MAX_PACK_BYTES` 单包 | 24MiB | 不变 | 新件典型增量 ~65KB |
| entry/名称/slip 防护 | — | 不变 | 白名单只扩名不放路径形态 |

skippedAssets 记账口径不变：未命中白名单的 `res/drawable*` 件、密度落选件、
链落选件、成对孤件、超帽件全部入列（值=normalized 路径串，与 v1 同形）。

## 10. 测试清单（夹具零资产入库——全程序生成字节）

### 10.1 Parser（ThemePackParserTest 追加）

1. **全键夹具**：config6048 + 全量 v2 源名 → 断言 9 个 decor 键齐、
   `tab_library_*` 取 mine 系、`tab_archive_*` 取 tab_2 系、
   `nav_bg` 取 navigation_bg、`mini_player_bg` 取 skin_mini_player_bg、
   `mini_cover` 取 minibar_album_default；skipped 含 pag/mp4/链落选件
   （tab_1/3/4/5、minibar_bg、skin_minibar_bg、skin_common_tab_img…）。
2. **链择优**：无 mine → library 落 home；无 mine/home/5 → 落 tab_1；
   archive 无 tab_2 → 落 tab_3。
3. **成对门控**：仅 `skin_tab_mine_normal`（缺 selected）→ tab_library
   两键皆无、孤件入 skipped、槽不发出。
4. **密度择优**：`tab_2_normal` 同时给 hdpi+xhdpi → 取 xhdpi，hdpi 记 skipped。
5. **`.9.png` 收取**：白名单键 `.9.png` 收；未列名 `.9.png`（如
   `foo.9.png`）仍 skipped——扩展名放开不等于全收。
6. **落盘名**：`decor["mini_player_bg"].fileName == "mini_player_bg.9.png"`、
   `decor["tab_library_normal"].fileName == "tab_library_normal.png"`——
   键名↔文件名规范化双向钉死。
7. **容量**：造 17 件白名单件 → 第 17 件 skipped（新帽生效）；单件 >8MiB
   白名单件跳过不致命（回归 v1 口径）。
8. **回归**：v1 `decor - 密度择优与 skippedAssets 记账` 用例按新
   `draft.decor` 形状改断言（值类型变 DecorAsset、键变 decor 键）。

### 10.2 Store（ThemePackStoreTest 追加）

1. import→load 全链：manifest `decor` 含 9 键、decor/ 下文件名如上表、
   `load()` 的 `decorPaths` 全键转绝对路径；
2. 缺件防御：删 `decor/tab_archive_selected.png` → `decorPaths` 无该键
   （load 过滤不暴露）；`tab_archive_normal` 键仍在（单键在表、装配侧双查
   再兜——见 10.3）；
3. v1 形态 manifest（仅 main_bg/player_theme_bg 两键）load 正常——
   旧包快照兼容；
4. 覆盖导入同 packId：decor 键集变化随新快照覆盖（幂等语义回归）。

### 10.3 装配/渲染面

- commonTest 无 compose runner——`Theme.kt` 的 `tabPairOf` 双查逻辑抽成
  纯函数直测（paths 缺 selected → null）；
- `PixelNavItem(decorSlot=…)`、`NavItemIcon` 分支、AppScaffold/MiniPlayerSlot
  背景分支：typecheck + 预览目检（PixelGallery debug 源集可加 decor 态行——
  可选增强）；
- 真机验证清单（§12.4）。

### 10.4 夹具要求

`TestZipBuilder` 不变可用（decor 件任意字节——parser 不解图）；若装配层
测试需真 PNG，用程序生成的 1×1 PNG 常量字节串（非腾讯资产）。**任何
`%TEMP%` 样本件不进仓库**——含 spikes/、docs/、androidTest 资源目录（§12.1）。

## 11. 文件足迹（预估）

| 文件 | 改动 |
|---|---|
| `core/themepack/ThemePack.kt` | `ThemePackDecorAsset` 新建；`ThemePackDraft.decor` 类型升级 |
| `core/themepack/ThemePackParser.kt` | `decorKind` → 白名单表驱动（键→链表）+ 成对门控 + `.9.png` 扩展名单元 + `MAX_DECOR_FILES=16` |
| `core/themepack/ThemePackStore.kt` | decor 落盘按 `asset.fileName`、manifest 键=decor 键 |
| `ui/pixel/PixelEffects.kt` | `PixelDecor` v2 槽位 + `PixelTabIcons` + `rememberDecorPainter` + `paintDecorBackground` + `NinePatchCropPainter` |
| `ui/pixel/PixelBars.kt` | `PixelNavItem.decorSlot`、`NavItemIcon` 私有件、NavBar nav_bg 透明分支、NavRail 共用 |
| `ui/components/AppScaffold.kt` | bottomBar Column 底图分支（§5.4） |
| `ui/components/MiniPlayerSlot.kt` | 胶囊底图分支、顶光条件化（§5.6） |
| `feature/player/MiniPlayer.kt` | `TrackCover(placeholderPath=…)` 一行 |
| `ui/components/CoverImage.kt` | `placeholderPath` 可选参（CoverPlaceholder 内分支） |
| `feature/home/HomeScreen.kt` | `HomeNavItems` 两项补 `decorSlot` |
| `ui/theme/Theme.kt` | decor 装配扩展 + `tabPairOf`（§5.2） |
| `commonTest/…/ThemePackParserTest.kt` | §10.1（含 v1 用例断言形状更新） |
| `commonTest/…/ThemePackStoreTest.kt` | §10.2 |

不动：`SettingsRepository`（theme_id 无涉）、`ThemePackSheet`（UI 不加面）、
`PixelTopBar`（E5）、`MainViewController`/iOS DI（零接线）、`PixelTheme` 签名。

## 12. 风险与边界

### 12.1 版权红线（复述 v1 §8.1）

QQ 皮肤包 png/pag/mp4/9.png 均为腾讯版权资产——**任何样本件不进仓库**
（含 `src/test`、`docs/`、`tools/`、`spikes/`、`.devin/`）。测试夹具全程序
生成；本规格引用的尺寸/键名/色值为事实勘察数据而非资产。review 与 commit
阶段盯二进制混入。

### 12.2 透明 nav_bg 的可读性边界

两样本 nav_bg 全透明 → 底栏带文字/图标直压主背景壁纸。选库洛米这类
"下缘暗色"壁纸的包，pxTextDim 图标在壁纸上可读性依赖包自身设计——
QQ 同款观感即如此（皮肤作者对底图负责）；像素回落开关=切回 pixel 主题。

### 12.3 立绘双态的性能

每 tab 槽最多 2 个 `rememberAsyncImagePainter`（切态重组换新模型请求，
coil 磁盘/内存缓存命中即瞬时）；NavBar+NavRail 不同时挂载（宽窄互斥），
常态 2 槽位 4 painter——体量可忽略。`paintDecorBackground` 两处
（Column+MiniPlayerSlot）各一 painter，与 v1 背景同量级。

### 12.4 真机验证项

1. 导入 10006048：底栏两 tab 出库洛米立绘、切 tab 双态切换、底栏带透壁纸、
   MiniPlayer 淡紫胶囊、封面占位换 minibar_album_default；
2. 10006190 同上（粉系、胶囊 #FFE2F0）；
3. v1 存量包/无装饰包激活：全部回落态回归；
4. Compact/Expanded 双宽度类：NavBar/NavRail 立绘各自生效；
5. 换肤帧：立绘 painter 首次加载期像素图标闪帧可接受度确认；
6. sheet 抑制/导航转场窗口内底栏带底图与空壳判定无冲突（`isBottomBarEmpty`
   优先于 decor 分支）。

## 13. 与 v1 规格的对照修订记录

| 点 | v1（A 案） | v2 演进 |
|---|---|---|
| §1 非目标 `.9.png` | "不使用" | **改为收取+渲染侧裁边**——实测 QQ 背景件只有 .9 形态（§2.2），v1 假设不成立 |
| §4.4 白名单 | main_bg+player_theme_bg 两键 | §3 表扩至 9 键，引入链与成对门控 |
| §4.3 `MAX_DECOR_FILES` | 4 | 16（§9） |
| §5.1 `draft.decor` | `Map<String,ByteString>`（文件名键） | `Map<String,ThemePackDecorAsset>`（decor 键 + 规范化文件名） |
| §5.4 `PixelDecor` | 2 槽 | 7 槽（§5.1），`None`/Local/装配形制不变 |
| manifest schema | version=1 | 仍 1（§4.2 论证） |
