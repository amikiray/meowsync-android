# 候选规格 A：主题包导入系统（QQ 音乐皮肤包 → PixelColorScheme）

状态：候选草案（与候选 B 并行评审用）。本文只定契约与规则，不落实现。
版本：v1 范围 = Android 导入 + 双端渲染；iOS 导入降级（§8.2）。

**A 案一句话**：以「渲染保真」为映射哲学——QQ 语义里半透明色是"叠在主背景
图上的染层"，A 案按 `composite-over` 还原其真实渲染色而非丢弃或原样保留；
落盘侧把解析成品物化为 `theme.json` 快照（load = 纯 JSON 解码，与解析器
版本漂移解耦）；注入侧沿用本仓 `LocalServerUrlStore` 服务定位形制，
`PixelTheme`/`MainViewController` 签名零改动。

## 0. 与候选 B 的分歧摘要（评审决策卡）

| # | 决策点 | A（本文） | B（对照） |
|---|---|---|---|
| D1 | 半透明色语义 | **composite-over**：α≥0x08 的 bg/border 族色值叠到该槽声明的基座上，还原 QQ 实际渲染色 | α<0x28 判缺、其余保留 α 或以 `minA` 抬底 |
| D2 | 明暗轴 | **双轴**：`isDark`（back_color 亮度→系统栏/M3/pxShadow）+ `panelIsDark`（pxSurface 亮度→builtin 兜底基板） | 单轴 isDark 通吃 |
| D3 | 落盘模型 | **物化快照**：`theme.json` 内含解算完成的 15 槽 ARGB；`load()` 不触解析器 | manifest + `config_rule.txt` 每次 load 重解析 |
| D4 | 解析输入 | `Path` 流式（SAF→暂存文件有界拷贝；整包不入内存） | `ByteString` 整包入参 + scratchDir |
| D5 | Store 可测性 | 构造注入 `okio.FileSystem` → commonTest 用 `okio-fakefilesystem` 全平台跑 | `PlatformFile` → JVM-only `TemporaryFolder` |
| D6 | 主题注入 | `LocalThemePackSource` 服务定位（对齐 `LocalServerUrlStore`）+ `MeowSyncTheme(themeId)`；`PixelTheme` 零签名改动；**iOS 装配零接线** | `ResolvedThemePack` 显式参数穿 MainActivity/MainViewController |
| D7 | packId | `qq<digits>` 优先（保留上游包身份），否则 `p<sha1:12>` | 恒 `pack-<sha1:10>` 内容寻址 |
| D8 | theme_id 白名单 | 精确钉形 `^pack:(qq\d{5,10}\|p[0-9a-f]{12})$`（脏值更严自愈） | 宽形 `^pack:[a-z0-9][a-z0-9-]{2,64}$` |
| D9 | 错误模型 | 含 `IO` 兜底（磁盘满/读坏可表达） | 无 IO 类错误 |

D1 是本规格的立论核心，§3.4 给出统一规则与走查；D2 的理由见 §3.3 末注
（库洛米样本：黑底亮面板，暗系 builtin 的 `#FF5D5D` 错误色落在 `#E9E4EF`
面板上对比度仅 ~2.8:1，亮系 `#B3261E` ~5:1——fallback 基板应随面板亮度）。

## 1. 目标与范围

支持用户导入 QQ 音乐主题包 zip（下称"皮肤包"），解析出 `PixelColorScheme`
注入现有像素主题管线；包内装饰图经 `LocalPixelDecor` 通道提供给屏幕背景。
不动 `theme_mode` 三态语义；皮肤包是独立的 `theme_id` 维度。

非目标（v1 明确不做）：
- `.pag` 动画、`.mp4` 视频背景、`.9.png` 九宫格 Insets——解析期识别并计入
  `skippedAssets`，不使用。
- 皮肤包双配色（一包一套 `config_rule.txt` 值）。
- 在线皮肤商店/包市场。

## 2. 素材事实（实测样本：`%TEMP%/qqmusic-theme/`）

包结构（实测 `10006048.zip`≈640K / `10006190.zip`≈1.1M）：

```text
{id}.zip                     # 外层，id 为纯数字（10006048/10006190）
└── skin.zip                 # 内层唯一工件
    ├── config_rule.txt      # key=value 逐行，UTF-8（实测 873B）
    └── res/
        ├── color/*.xml      # Android ColorStateList 选择器——忽略
        ├── drawable/*.png   # 无密度限定件
        └── drawable-{hdpi,xhdpi,xxhdpi}/*.{png,9.png,pag,mp4,jpg}
```

`config_rule.txt` 两样本各 28 行、键集完全相同（紫系 vs 粉系，原文照录，
行序即文件行序）：

```text
back_color=#000000           theme_type=2                   lightskin=#000000
skin_text_main_color=#5b3e77          skin_text_sub_color=#805b3e77
skin_text_gray_color=#295b3e77        skin_text_guide_color=#4d5b3e77
skin_highlight_color=#c498e0          skin_highlight_disabled_color=#80c498e0
skin_highlight_selected_color=#cba7e3 skin_divider_color=#0d5b3e77
skin_button_text_color=#e9e4ef        skin_mask_color=#1f5b3e77
skin_sub_mask_color=#1f5b3e77         skin_main_search_text_color=#4d5b3e77
skin_floor_color=#e9e4ef              skin_search_content_color=#1f5b3e77
skin_banner_tips_color=#c498e0        skin_button_border_color=#335b3e77
skin_text_songlistheader_color=#5b3e77
skin_progress_left_color=#ffffff      skin_progress_load_color=#ffffff
skin_progress_right_color=#1affffff
skin_mutil_minibg_color=#00000000     skin_topbar_bg_color=#00000000
skin_common_tab_color=#00000000       skin_common_listitem_bg_color=#005b3e77
skin_list_header_bg_color=#26000000
```

（6190 同键不同值：text `#962a71`、highlight `#fc71cf`、selected `#f05dc0`、
button_text/floor `#f7eaf3`、progress_left `#a34382`、load `#f8e1ed`、
right `#1af8e1ed`，余同形。）

实测要点（规则据此定）：
- `theme_type` 是唯一**裸数字**键（`theme_type=2`）；`lightskin` 带 `#`。
- **全部"背景类"键实测为全透明或微透明**（`#00000000`/`#00`/`#0d`/`#1f`/
  `#26`）：QQ 语义是"α 即叠在主背景图上的染层浓度"。直接取用 → 透明面板
  全家糊一层；阈值丢弃（B 案）→ 丢失色相信息。A 案按渲染语义叠色（§3.4）。
- `res/drawable-xhdpi/main_bg.png` 是主背景装饰图，`player_theme_bg.jpg`
  是播放器底衬；`main_bg_video.mp4`/`skin_tab_*.pag`/`*.9.png` 存在但跳过。
- 库洛米包（6048）实测观感：黑色底 + **浅薰衣草面板** + 深紫文字——
  "暗底亮面板"构型，是 D2 双轴判定的实证来源。

## 3. config_rule → PixelColorScheme 15 槽映射

### 3.1 解析模型

逐行 `key=value`：trim 行；忽略空行与无 `=` 行；key trim 后匹配；
重复键取最后一行（ini 覆盖语义）。

颜色值语法（产出 ARGB → `androidx.compose.ui.graphics.Color`）：

| 输入形态 | 处理 |
|---|---|
| `#aarrggbb` / `#AARRGGBB` | 直取（α 保留） |
| `#rrggbb` | α=0xFF |
| 裸 `aarrggbb`/`rrggbb` 十六进制 | 同上（容忍） |
| 裸十进制/其他（`theme_type=2`） | 不视作颜色——入 `rawConfig` 元数据 |
| 解析失败 | 该键按"缺键"处理 |

`#00000000` 与 α<0x08 的值一律按"缺键"处理（α 过低，叠色后与原基座
无可辨差异，且实测多件为占位）。

### 3.2 派生工具函数（候选链表达式语言）

- `over(fg, bg)`：**composite-over 合成**——`out.rgb = fg.rgb*fg.a +
  bg.rgb*(1-fg.a)`，`out.a = 1f`（sRGB 逐通道，premultiplied 语义与
  Android `ColorUtils.compositeColors` 一致）。本规格的立论函数：
  把"染层"还原为"渲染结果"。
- `opaque(c)`：`c.copy(alpha = 1f)`。
- `minA(c, a)`：`c.copy(alpha = max(c.alpha, a))`，rgb 不动。
- `mix(a, b, t)`：ARGB 逐通道线性插值（t=0→a）——仅用于**无源槽的
  派生兜底**（A 案不用它"修复"低 α 源色——那是 over 的职责）。
- `luma(c)`：`(299r + 587g + 114b) / 1000`（sRGB 字节域，0..255）。
- `contrastOn(c)`：`luma(c) ≥ 140 ? #FF1A2415 : #FFF4FCEB`（借内置
  亮/暗文字色，阈值 140 偏亮侧：中亮度 accent 上默认深色字更安全）。
- `shade(c, t)`：`luma(c) ≥ 128 ? mix(c, #000000, t) : mix(c, #FFFFFF, t)`
  ——沿面板明度方向微调（surfaceHi/border 的无源派生）。

### 3.3 双轴明暗判定

```kotlin
isDark      = luma(pxBg 解算结果的 rgb) < 128   // 底景轴（pxBg 链末位是常量，必可解）
panelIsDark = luma(pxSurface 解算结果的 rgb) < 128  // 面板轴
```

- `isDark` 消费点：`SystemBarAppearanceEffect(dark, schemeOverride)`、
  `pixelM3Colors` dark/light 分支、pxShadow 派生、iOS trait 覆写。判定
  输入是**解算后 pxBg** 而非裸 `back_color`——pxBg 候选链含 `lightskin`
  兜底（§3.5），back_color 缺键时栏图标亮度须与实际底景一致（亮底景
  配深色图标），取解算值消此失配；常态下 back_color 即 pxBg 源，两样本
  `#000000` → dark（MeowSync 默认即暗色）。
- `theme_type`/`lightskin` **不参与判定语义**：腾讯私有编码取值域未经证，
  亮度判据对任意来源包成立；`lightskin` 仅作为 pxBg 的颜色候选被消费，
  两键原文留 `rawConfig`。
- `panelIsDark` 消费点**仅一个**：§3.5 各候选链末位 `builtin` 取
  `PixelDarkColors` 还是 `PixelLightColors`。实证理由（库洛米）：
  面板 `#E9E4EF` 为亮色，若 builtin 用暗系则 `pxError=#FF5D5D` 落在
  亮面板上对比度 ~2.8:1，而亮系 `#B3261E` ~5:1。面板色是文字/状态色
  的实际载体——兜底基板随面板而非底景。evaluate 顺序见 §3.5 依赖序
  （pxSurface 先于 panelIsDark，panelIsDark 先于其余槽）。

### 3.4 α 统一规则（A 案核心：渲染保真）

| 族 | 规则 |
|---|---|
| 底景/面板/描边族（pxBg/pxSurface/pxSurfaceHi/pxBorder） | α<0x08 → 缺键；0x08≤α<0xFF → `over(色, 槽位声明基座)`；α=0xFF → 直取 |
| 文字族（pxText/pxTextDim/pxOnPrimary） | α 保留；主文字 α<0x40 → `opaque()`；次文字 `minA(c, 0x60)`。不 composite——文字会落到多种基座（面板、scrim 上对话框、装饰图区），保 α 维持自适应；下限防隐形 |
| 强调弱化族（pxPrimaryDim） | α 保留，`minA(c, 0x30)` |
| 遮罩族（pxScrim） | `minA(c, 0x60)`——实测 `skin_mask_color` α=0x1F 是"叠内容上"的轻染，当对话框 scrim 太浅，抬底保可读；rgb 不动 |
| pxPrimary/pxBorderHi/pxWarn/pxInfo | `opaque()`（accent 槽输出不透明色——下游常做 fill/tint 基色，半透明 accent 在 M3 映射里语义含糊） |

为什么不是 B 案的阈值丢弃：QQ 的 α 不是噪声而是**浓度参数**——
`skin_divider_color=#0D5B3E77` 叠在 `#E9E4EF` 面板上就是那条真实
分隔线（≈`#E2DCE9`）；丢弃后走 `mix(pxText,pxSurface)` 派生也能得到
一条线，但染的是文字色相而非源包 divider 色相。composite-over 用
同一数学还原渲染结果，对任意 α 值连续正确，无需阈值-派生两段规则。

### 3.5 逐槽候选链（取第一个"存在且 α≥0x08"的候选；末位 = builtin）

记法：`key` = 直取色值；`key @base` = `over(色, base)`；`key~` = 保 α
+族下限；`key!` = opaque。`builtin` = 按 §3.3 `panelIsDark` 选
`PixelDarkColors`/`PixelLightColors` 同槽。

**依赖序**：`pxBg` → `pxSurface` →（`panelIsDark` 定）→ `pxSurfaceHi` →
`pxText` → `pxPrimary` → 其余。链内前向引用仅限已解槽位。

| 槽位 | 候选链（基座标注） |
|---|---|
| `pxBg` | `back_color!` → `lightskin!`（语义未证，仅作底景兜底候选）→ `#FF000000`（不借 builtin：底景必须是不透明锚） |
| `pxSurface` | `skin_floor_color!` → `skin_common_listitem_bg_color @pxBg` → `skin_mutil_minibg_color @pxBg` → `shade(pxBg, 0.06)` → builtin |
| `pxSurfaceHi` | `skin_list_header_bg_color @pxSurface` → `skin_search_content_color @pxSurface` → `shade(pxSurface, 0.08)` → builtin |
| `pxPrimary` | `skin_highlight_color!` → `skin_highlight_selected_color!` → `skin_banner_tips_color!` → builtin |
| `pxPrimaryDim` | `skin_highlight_disabled_color~`(minA 0x30) → `skin_button_border_color~`(minA 0x30) → `minA(pxPrimary, 0.45)` → builtin |
| `pxOnPrimary` | `skin_button_text_color`（α≥0x40 否则 opaque）→ `contrastOn(pxPrimary)` → builtin |
| `pxText` | `skin_text_main_color`（α≥0x40 否则 opaque）→ `skin_text_songlistheader_color`（同检）→ `contrastOn(pxSurface)` → builtin |
| `pxTextDim` | `skin_text_sub_color~`(minA 0x60) → `skin_text_guide_color~`(minA 0x60) → `skin_text_gray_color~`(minA 0x60) → `mix(pxText, pxSurface, 0.45)` → builtin |
| `pxBorder` | `skin_divider_color @pxSurface` → `skin_button_border_color @pxSurface` → `shade(pxSurface, 0.18)` → builtin |
| `pxBorderHi` | `skin_highlight_selected_color!` → `opaque(skin_button_border_color)` → `pxPrimary` → builtin |
| `pxError` | （无 QQ 源键，**不映射**——直接取 builtin；panelIsDark 轴保证亮面板上拿到 `#B3261E` 而非 `#FF5D5D`） |
| `pxWarn` | `skin_banner_tips_color!` → builtin |
| `pxInfo` | `skin_progress_left_color!` → `skin_progress_load_color!` → `skin_highlight_selected_color!` → builtin |
| `pxScrim` | `skin_mask_color`（minA 0x60）→ `skin_sub_mask_color`（minA 0x60）→ `#9E000000` → builtin |
| `pxShadow` | `isDark ? #FF000000 : mix(#000000, pxText, 0.30).copy(alpha=0.30)`（亮包取文字色相软影，不派生硬黑） |

**未消费键**（v1 不映射，入 `rawConfig` 存档）：
`theme_type`、`skin_main_search_text_color`、`skin_progress_right_color`、
`skin_topbar_bg_color`、`skin_common_tab_color`。

### 3.6 样例走查（10006048 库洛米 / 10006190，均 isDark=true / panelIsDark=false）

| 槽 | 6048 结果 | 6190 结果 | 来源（6048） |
|---|---|---|---|
| pxBg | `#FF000000` | `#FF000000` | back_color→opaque |
| pxSurface | `#FFE9E4EF` | `#FFF7EAF3` | floor |
| pxSurfaceHi | `#FFC6C2CB` | `#FFD2C7CF` | `over(#26000000, surface)`——列表头染层真实渲染色（B 案因 α=0x26<0x28 丢弃走 mix 派生） |
| pxPrimary | `#FFC498E0` | `#FFFC71CF` | highlight |
| pxPrimaryDim | `#80C498E0` | `#80FC71CF` | highlight_disabled |
| pxOnPrimary | `#FFE9E4EF` | `#FFF7EAF3` | button_text |
| pxText | `#FF5B3E77` | `#FF962A71` | text_main |
| pxTextDim | `#805B3E77` | `#80962A71` | text_sub |
| pxBorder | `#FFE2DCE9` | `#FFF2E0EC` | `over(#0D5B3E77, surface)`——5% 紫染的实测分隔线色 |
| pxBorderHi | `#FFCBA7E3` | `#FFF05DC0` | highlight_selected |
| pxError | `#FFB3261E` | `#FFB3261E` | builtin **亮系**（panelIsDark=false；B 案给 `#FF5D5D`） |
| pxWarn | `#FFC498E0` | `#FFFC71CF` | banner_tips |
| pxInfo | `#FFFFFFFF` | `#FFA34382` | progress_left |
| pxScrim | `#605B3E77` | `#60962A71` | mask→minA 0x60 |
| pxShadow | `#FF000000` | `#FF000000` | isDark 派生 |

`matchedKeyCount` = 非 builtin 槽数：两样本均为 14/15（仅 pxError 走
builtin）。

## 4. 存储布局

```text
<filesDir>/themes/                       # 平台缝：Android filesDir / iOS NSDocumentDirectory
├── <packId>/                            # packId = "qq<digits>" | "p<sha1:12>"（§4.1）
│   ├── theme.json                       # manifest + 物化色板快照（权威件，§4.2）
│   ├── config_rule.txt                  # 原始 config 归档（排查/迁移用，非权威）
│   └── decor/                           # 白名单抽出的装饰图
│       ├── main_bg.<ext>
│       └── player_theme_bg.<ext>
└── .wip-<rand>/                         # 导入暂存——全部写完校验后 atomicMove 更名
```

### 4.1 packId 与显示名

- `packId` 规则：**QQ 包身份优先**——
  `fileNameHint` 去扩展名 stem 匹配 `^\d{5,10}$` → `qq<stem>`
  （`10006048.zip` → `qq10006048`，与上游包号同形、可读可检索）；
  否则 `p` + `sha1(外层zip字节).hex().take(12)`。sha1 在流式拷贝
  外层包时顺带累计（`sha1` 跨平台稳定，`DownloadLayout.safeName`
  同款用法）。
  取舍记录（vs B）：数字 stem 撞名不同内容（用户手动改名）→ 后到包
  覆盖先到包（last-import-wins，目录即身份）；同内容经非数字名重导
  会产生第二份拷贝——接受为可忽略损耗（8 包容量护栏兜底），换
  包号可读性与上游对齐。
- `displayName` fallback 链：
  1. `fileNameHint` stem sanitized（非文件名字符→`_`）后非空、
     **非全数字**（纯数字 stem 当显示名无可读性，放行下一级）、非
     `skin`/`download`/`theme` → 用之（≤24 字符截断）；
  2. `qqPackId` 非空 → `QQ 皮肤 #<qqPackId>`；
  3. 否则 `主题包 <packId.takeLast(6)>`。
  （`10006048.zip` → stem 全数字 → `QQ 皮肤 #10006048`。）
- `qqPackId`：packId 为 `qq*` 形时填数字段（列表可渲染包号徽标）。

### 4.2 theme.json

kotlinx-serialization 落盘，复用 `JsonUtil.json`（`ignoreUnknownKeys`
已开——旧版本读到新字段不炸，前向兼容免费）：

```kotlin
@Serializable
class ThemePackManifest(
    val schemaVersion: Int = 1,          // 快照格式版本；解析器映射调优时 bump
    val packId: String,
    val displayName: String,
    val qqPackId: String? = null,
    val sourceFileName: String? = null,
    val isDark: Boolean,                 // §3.3 底景轴（冻结）
    val panelIsDark: Boolean,            // §3.3 面板轴（冻结）
    val colors: Map<String, Long>,       // 15 槽名 → ARGB Long（权威快照）
    val decor: Map<String, String> = emptyMap(),  // "main_bg" → "decor/main_bg.png" 相对路径
    val matchedKeyCount: Int,
    val skippedAssets: List<String> = emptyList(),
    val importedAtEpochMs: Long,
    val totalBytes: Long,
)
```

**快照语义（D3）**：`load()` 只读 theme.json——15 槽键齐且值域合法
（`0x00000000..0xFFFFFFFF`）即还原 `PixelColorScheme`；不触 config
再解析。推论：映射算法后续版本调优**不影响已导入包渲染**（确定性
优先）；需要升级路径时 bump `schemaVersion`，load 识别陈旧快照可
走"归档 config_rule.txt 重解析后覆写"迁移（v1 只定义版本字段，
迁移留 v2 钩子）。`config_rule.txt` 归档件即为此钩子与人工排查留。

### 4.3 容量护栏（超限即 `Err`；流式计数，不整件入内存）

| 护栏 | 阈值 | 超限错误 |
|---|---|---|
| 外层 zip 字节 | ≤ 32 MiB（拷贝期计数中断） | `OVERSIZE` |
| 内层 skin.zip 解压后字节 | ≤ 32 MiB | `OVERSIZE` |
| 解压抽取总字节（config+decor 候选） | ≤ 64 MiB | `OVERSIZE` |
| 每层 zip entry 数 | ≤ 2048 | `ENTRY_OVERFLOW` |
| entry 名 | ≤240 字符；禁 `..`/绝对路径/反斜杠起始 | `UNSAFE_ENTRY_PATH` |
| config_rule.txt | ≤ 64 KiB | `OVERSIZE` |
| 装饰图单件 | ≤ 8 MiB | 跳过该件（记 skipped，非致命） |
| 装饰图总数 | ≤ 4 件 | 同上 |
| 已存包数 | ≤ 8 | `PACK_LIMIT`（UI 提示先删旧包） |
| 单包落盘总字节 | ≤ 24 MiB | `OVERSIZE` |
| 嵌套深度 | 仅 外层→skin.zip→文件；更深 zip 不展开 | （自然忽略） |

zip slip 防护：entry 名 normalize（`\`→`/`、去 `./`、折叠重复 `/`）
后再判 `..` 与前导 `/`。

### 4.4 装饰资产白名单（解析期抽取）

```text
res/drawable*/{name}.{ext}，命中：
  main_bg.png|jpg|jpeg|webp          → decor/main_bg.<ext>       （主屏背景）
  player_theme_bg.jpg|png|jpeg|webp  → decor/player_theme_bg.<ext>（播放器底衬）
密度优先级：drawable-xxhdpi > drawable-xhdpi > drawable-hdpi > drawable
（同名多件只取最高密度一件）
跳过：*.9.png、*.pag、*.mp4、其余未列名件 —— 记 skippedAssets
```

## 5. API 契约（签名级）

新包：`io.github.aimkiray.meowsync.core.themepack`（commonMain）。
依赖：okio + compose-ui graphics（`Color`）+ kotlinx-serialization；
不引 UI 组件。所有挂起 API 内部 `withContext(platformIoDispatcher)`
保证 main-safe（复用 `core/util/PlatformDispatchers.kt` 既有窄口）。

依赖方向说明：契约以 `ui.pixel.PixelColorScheme` 为传递币种——
core.themepack → ui.pixel 存在类型引用（同仓单模块，`PixelColorScheme`
是纯数据叶类型，direction 例外成立；若评审要求严格分层，可在
themepack 内以 `colorSlots` 为准、装配处再构 `PixelColorScheme`——
代价是 load 路径多一步键名校验，v1 不取）。

### 5.1 ThemePackParser（zip 文件 → 模型，不落盘）

```kotlin
/** 解析产物（未持久化）——decor 为白名单内图字节，Store 负责写盘 */
class ThemePackDraft(
    val packId: String,                      // §4.1 规则在此派生（文件名+hash 均已知）
    val displayName: String,
    val qqPackId: String?,
    val isDark: Boolean,
    val panelIsDark: Boolean,
    val colors: PixelColorScheme,                // 已解算完成的 15 槽
    val colorSlots: Map<String, Long>,           // 槽名 → ARGB Long（manifest 序列化用）
    val decor: Map<String, ByteString>,          // "main_bg.png" → 图字节
    val rawConfig: Map<String, String>,          // config_rule 全量原文键值
    val contentHashHex: String,                  // 外层 zip sha1 hex（packId 派生输入）
    val matchedKeyCount: Int,
    val skippedAssets: List<String>,
    val totalBytes: Long,                        // 外层 zip 字节数
)

enum class ThemePackError {
    NOT_ZIP,               // 外层不是 zip / EOCD 缺失
    MISSING_INNER_SKIN,    // 外层既无 skin.zip 也无根级 config_rule.txt
    MISSING_CONFIG,        // skin.zip 内无 config_rule.txt
    CONFIG_UNREADABLE,     // config 存在但无可解析行
    NO_MAPPABLE_KEYS,      // matchedKeyCount==0——拒绝白板换肤
    OVERSIZE,
    ENTRY_OVERFLOW,
    UNSAFE_ENTRY_PATH,
    PACK_LIMIT,
    IO,                    // 磁盘满/读失败等未分类 IO（detail 带平台消息）
}

sealed interface ThemePackParseResult {
    data class Ok(val draft: ThemePackDraft) : ThemePackParseResult
    data class Err(val error: ThemePackError, val detail: String = "") : ThemePackParseResult
}

object ThemePackParser {
    /**
     * 外层包文件 → 解析产物。Path 输入（D4）：调用方先把来源字节
     * 有界拷到暂存文件（SAF/测试夹具统一走 Path），解析全程流式，
     * 内存驻留上界 = config 64KiB + 单件 decor 8MiB。
     * - 主路径：外层 zip 根含 `skin.zip` → 解到 `scratchDir` 再 openZip；
     * - 容忍路径：外层直含 `config_rule.txt`（平铺包）→ 直接解析该层；
     * - zip 读用 okio `FileSystem.openZip`（okio 3.10.2 多平台 zip 读，
     *   iosMain FileSystem.SYSTEM 已在仓内日用）；
     * - `contentHashHex` 在读取外层流时累计 sha1。
     */
    fun parse(
        fs: FileSystem,
        outerZip: Path,
        scratchDir: Path,
        fileNameHint: String? = null,
    ): ThemePackParseResult
}
```

### 5.2 ThemePackStore（import/delete/list/load，平台缝）

```kotlin
class ThemePackStore(
    private val fs: FileSystem,                  // D5：FakeFileSystem 可测
    private val themesDir: Path,                 // 由 themePacksRoot(context) 供给
    private val scratchDir: Path,                // <cache>/themepack-scratch
    private val json: Json = JsonUtil.json,
    private val maxPacks: Int = MAX_PACKS,       // 8
) {
    /**
     * 解析→暂存→原子落盘（FileSystem.atomicMove，iosMain 已有同款调用）。
     * packId 随 draft 到达（§4.1 规则在 Parser 内派生——文件名与 content
     * hash 都是解析期已知量）；同 packId 重导 = 幂等覆盖（先写 .wip 再换名）。
     * 导入前顺手 sweepWip() 清上次中断残留。
     */
    suspend fun import(outerZip: Path, fileNameHint: String? = null): ThemePackImportResult

    /** 删包目录整棵（回收失败返 false 不抛——调用方据返回值决定是否提示） */
    suspend fun delete(packId: String): Boolean

    /** 清单式枚举（读各包 theme.json；坏目录/.wip-* 跳过） */
    suspend fun list(): List<ThemePackManifest>

    /**
     * 快照装载：theme.json → ThemePack（D3——纯 JSON 解码，不触解析器；
     * decor 以绝对路径串暴露，渲染层自取）。
     * 文件缺失/json 坏/色板键缺 → null（读口防御，配合 theme_id 回落）。
     * 带单元素内存缓存（lastLoaded）——换肤后旋转屏幕等重组路径零 IO。
     */
    suspend fun load(packId: String): ThemePack?

    /** `.wip-*` 暂存目录清扫（init 与 import 前置调用） */
    suspend fun sweepWip()

    companion object { const val MAX_PACKS = 8 }
}

/** 渲染层用模型——与 ThemePackDraft 解耦（decor 换路径串） */
class ThemePack(
    val packId: String,
    val displayName: String,
    val isDark: Boolean,
    val colors: PixelColorScheme,
    val decorPaths: Map<String, String>,   // "main_bg" → 绝对路径
    val source: ThemePackManifest,         // 全量 manifest（UI 徽标/提示用）
)

sealed interface ThemePackImportResult {
    data class Ok(val manifest: ThemePackManifest) : ThemePackImportResult
    data class Err(val error: ThemePackError, val detail: String = "") : ThemePackImportResult
}
```

平台缝（对齐 `settingsDataStorePath`/`PlatformFile` 形制）：

```kotlin
// core/themepack/ThemePackPlatform.kt（commonMain expect）
/** themes 根目录：androidMain = `context.filesDir/themes`；iosMain = NSDocumentDirectory/themes（context 忽略） */
internal expect fun themePacksRoot(context: Any?): Path

/** 暂存目录：androidMain = `context.cacheDir/themepack-scratch`；iosMain = NSCachesDirectory/themepack-scratch */
internal expect fun themePacksScratch(context: Any?): Path

/** packId 取值域（SettingsRepository 白名单共用此正则——单一事实源） */
val PACK_ID_PATTERN = Regex("qq\\d{5,10}|p[0-9a-f]{12}")

/** 皮肤包导入能力：androidMain = true；iosMain v1 = false（导入入口不渲染，§8.2） */
internal expect val themePackImportSupported: Boolean
```

DI（`di/AppModule.kt` 追加，与 `DownloadLayout(context.filesDir)` 装配同位）：

```kotlin
single { ThemePackStore(FileSystem.SYSTEM, themePacksRoot(androidContext()),
                        themePacksScratch(androidContext())) }
```

### 5.3 SettingsRepository `theme_id`

```kotlin
// companion object 追加
val KEY_THEME_ID = stringPreferencesKey("theme_id")
const val THEME_ID_PIXEL = "pixel"                    // 内置色板
const val THEME_ID_PACK_PREFIX = "pack:"              // "pack:qq10006048" / "pack:p<12hex>"
const val DEFAULT_THEME_ID = THEME_ID_PIXEL
val THEME_ID_PATTERN = Regex("^pack:(${PACK_ID_PATTERN.pattern})$")

// 读口（同 themeMode 白名单自愈口径 + distinctUntilChanged）
val themeId: Flow<String> = dataStore.data.map {
    it[KEY_THEME_ID]?.takeIf { v ->
        v == THEME_ID_PIXEL || THEME_ID_PATTERN.matches(v)
    } ?: DEFAULT_THEME_ID
}.distinctUntilChanged()

// 写口（格式白名单 require，同 setThemeMode 形制）
suspend fun setThemeId(id: String) {
    require(id == THEME_ID_PIXEL || THEME_ID_PATTERN.matches(id)) {
        "unsupported themeId: $id"
    }
    dataStore.edit { it[KEY_THEME_ID] = id }
}
```

**删包回落**（双层双保险，与 B 案同构）：
1. 写侧卫生：删当前激活包时调用方先 `setThemeId(THEME_ID_PIXEL)` 再
   `store.delete(id)`——先切走再删，避免渲染帧读半删状态。
2. 读侧防御：解析层对 `load()==null` 的 `pack:*` 一律按 `pixel`
   渲染——残留脏值/并发删除/跨端同步全自愈。

### 5.4 主题注入点（D6：服务定位 + themeId 参数）

`ui/pixel/PixelEffects.kt` **只追加声明，不改 `PixelTheme` 签名**：

```kotlin
/** 主题包装饰资产句柄——绝对路径串，渲染层经 coil/平台解码 */
@Immutable
class PixelDecor(
    val mainBgPath: String? = null,
    val playerBgPath: String? = null,
) {
    companion object { val None = PixelDecor() }
}

val LocalPixelDecor = staticCompositionLocalOf { PixelDecor.None }

/**
 * 主背景装饰底衬：读 LocalPixelDecor，None 时返回原 Modifier（零开销）。
 * v1 实现：coil `AsyncImage(File)` ContentScale.Crop 画在底层 +
 * `pxBg.copy(alpha=0.45)` 染层压暗保对比（与 QQ "图+染"同构）。
 */
fun Modifier.pixelDecorBackdrop(): Modifier
```

`ui/theme/Theme.kt` 追加服务定位 Local（沿用 `LocalServerUrlStore`
形制——MainActivity 已存在的 provider 块加一行）：

```kotlin
/** ThemePackStore 的 CompositionLocal 面——null = 无包能力（iOS 默认态），theme_id 包值自动退化为 pixel */
val LocalThemePackSource = staticCompositionLocalOf<ThemePackStore?> { null }
```

`MeowSyncTheme` 加单参 `themeId`（`PixelTheme`/`MainViewController` 零改动）：

```kotlin
@Composable
fun MeowSyncTheme(
    themeMode: String = "system",
    themeId: String = "pixel",            // THEME_ID_PIXEL | "pack:<id>"
    scanlinesEnabled: Boolean = true,
    ditherEnabled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val source = LocalThemePackSource.current
    val packId = themeId.removePrefix(SettingsRepository.THEME_ID_PACK_PREFIX)
        .takeIf { themeId != SettingsRepository.THEME_ID_PIXEL }
    // id 变化沿重载；source==null（iOS/未装配）→ 恒 null → pixel（D6 零接线降级）
    val pack by produceState<ThemePack?>(null, packId, source) {
        value = packId?.let { runCatching { source?.load(it) }.getOrNull() }
    }
    // 包激活时明暗轴 = 包自带 isDark（theme_mode 休眠，值留着——切回 pixel 即恢复）；
    // schemeOverride 非 null 等同强制模式（iOS trait 覆写语义正确）
    val dark = pack?.isDark ?: when (themeMode) {
        "dark" -> true; "light" -> false; else -> isSystemInDarkTheme()
    }
    val schemeOverride = pack?.isDark ?: when (themeMode) {
        "dark" -> true; "light" -> false; else -> null
    }
    SystemBarAppearanceEffect(dark, schemeOverride)
    val pixelColors = pack?.colors ?: if (dark) PixelDarkColors else PixelLightColors
    val decor = pack?.let {
        PixelDecor(it.decorPaths["main_bg"], it.decorPaths["player_theme_bg"])
    } ?: PixelDecor.None
    val m3 = pixelM3Colors(pixelColors, dark)
    PixelTheme(
        darkTheme = dark,
        scanlinesEnabled = scanlinesEnabled,
        ditherEnabled = ditherEnabled,
    ) {
        // 包激活时内层覆写两 Local（PixelTheme 签名零改动的关键）；
        // pixel 态不覆写——PixelTheme 自供的 LocalPixelColors 即所需值
        if (pack == null) {
            MaterialTheme(colorScheme = m3, typography = MeowTypography, content = content)
        } else {
            CompositionLocalProvider(
                LocalPixelColors provides pixelColors,
                LocalPixelDecor provides decor,
            ) {
                MaterialTheme(colorScheme = m3, typography = MeowTypography, content = content)
            }
        }
    }
}
```

`MainActivity` 装配（`MainActivity.kt:147` 区块，+3 行级改动）：

```kotlin
val themeId by settings.themeId
    .collectAsState(initial = SettingsRepository.DEFAULT_THEME_ID)
MeowSyncTheme(themeMode = themeMode, themeId = themeId, ...) {
    CompositionLocalProvider(
        LocalThemePackSource provides themePackStore,   // 并入既有 provider 块
        LocalServerUrlProvider provides serverUrlStore, ...
    ) { ... }
}
```

iOS：`MainViewController` **不动**——未提供 `LocalThemePackSource` →
`source==null` → pack 恒 null → pixel 渲染；`theme_id` 键在 iOS 端
无任何 UI 可写包值（导入入口受 `themePackImportSupported` 门控）。

### 5.5 设置 UI 面（签名概要，细节留给实现）

- 「主题」`OptionDialog`（SettingsScreen.kt:304）不变（管 theme_mode）。
- 外观节新增「主题包」`PixelSettingTile`（`themePackImportSupported`
  才渲染）→ `ThemePackSheet`：`store.list()` 渲染包行
  （displayName + qqPackId 徽标 + `matchedKeyCount`<5 时"近似配色"
  提示）+ 选中态 `themeId == "pack:${m.packId}"` + 行内删除 +
  「导入主题包」按钮。
- 文件选择缝（SettingsPlatform.kt 同款 expect 形制）：

```kotlin
/** Android = SAF OpenDocument（*/* + zip mime）→ contentResolver 有界拷贝
 *  到 themePacksScratch 后回调 Path；iOS = null（入口不渲染） */
@Composable
expect fun rememberThemePackPicker(
    onPicked: (path: Path, fileNameHint: String?) -> Unit,
): (() -> Unit)?
```

- `SettingsViewModel` 追加：`themePacks: StateFlow<List<ThemePackManifest>>`、
  `importThemePack(path, hint)`（拷入→`store.import`→结果映射用户文案）、
  `deleteThemePack(id)`（激活包先 `setThemeId(pixel)` 再 delete）、
  `setThemeId(id)`。

## 6. 验收要点（逐条可验）

1. 导入 `10006048.zip`：列表显示名 `QQ 皮肤 #10006048`（全数字 stem
   落入 fallback 第二级），
   `packId=="qq10006048"`，`isDark==true`，`panelIsDark==false`，
   `colors.pxPrimary==Color(0xFFC498E0)`，
   `colors.pxSurfaceHi==Color(0xFFC6C2CB)`（composite 值非 builtin 非 mix），
   `colors.pxError==Color(0xFFB3261E)`（亮系 builtin——D2 判定证据）。
2. 激活后全屏换色：`PixelColors.*` 全部读包值；M3 壳走 dark 分支；
   状态栏/导航栏浅色图标；`theme_mode` 三态切换对显示无影响（休眠）。
3. `decor/main_bg.png` 落盘，`LocalPixelDecor.mainBgPath` 非空，
   AppScaffold 根渲染主背景图 + 压暗染层。
4. 删激活包：`theme_id` 先回 `pixel`，UI 回内置色板，包目录整棵消失。
5. 删非激活包：`theme_id` 不变。
6. 重复导入同一 zip（同数字名）→ 幂等覆盖不增列；同内容改名
   `foo.zip` 导入 → 产生 `p<hash>` 第二包（D7 取舍的可见行为，文案可提示）。
7. 第 9 个包导入 → `PACK_LIMIT`，UI 有对应提示。
8. 错误面逐个可触：非 zip→`NOT_ZIP`；外层无 skin.zip/config→
   `MISSING_INNER_SKIN`；内层无 config→`MISSING_CONFIG`；config 全行
   非法→`CONFIG_UNREADABLE`；全键 unmapped→`NO_MAPPABLE_KEYS`；
   `../x` entry→`UNSAFE_ENTRY_PATH`；伪造超限→`OVERSIZE`/`ENTRY_OVERFLOW`；
   暂存目录不可写→`IO`。
9. 平铺包（外层直含 config_rule.txt）可导入。
10. 手写脏 theme_id（`pack:不存在`/`pack:bogus!!`/`bogus`）→ 渲染回落
    内置，不崩不白板（D8 严形白名单证据：`pack:bogus!!` 过不了钉形正则）。
11. iOS 构建：`themePackImportSupported==false`、无导入入口、
    `MainViewController` 零 diff、`theme_id` 读口行为不变。
12. 进程重启后激活包持久生效；`load()` 路径只读 `theme.json`
    （可断点验证不触 `ThemePackParser`——D3 证据）。
13. 仓库内**零皮肤包资产**（`git status` 无 png/zip——夹具全程序生成，§9）。
14. `theme_mode` 存量回归不破：pixel 态 system/dark/light、
    `SystemBarAppearanceEffect` schemeOverride 语义逐字一致。
15. 冷启激活包：首帧 pixel → load 完成换包（可感知闪烁记录为已知项，
    §8.6）；旋转/config-change 走 store 内存缓存无二次闪。

## 7. 实现足迹（文件域预估）

| 文件 | 改动 |
|---|---|
| `core/themepack/ThemePackModel.kt` | 新建：Draft/Manifest/Result/Error/ThemePack/PACK_ID_PATTERN |
| `core/themepack/ThemePackParser.kt` | 新建：§3 映射 + §4.3 护栏 + §4.4 白名单（Path 流式） |
| `core/themepack/ThemePackStore.kt` | 新建：§5.2（FileSystem 注入） |
| `core/themepack/ThemePackPlatform.kt` | 新建 expect；androidMain/iosMain 各一 actual |
| `core/data/SettingsRepository.kt` | theme_id 键+读写口（§5.3） |
| `ui/pixel/PixelEffects.kt` | PixelDecor + LocalPixelDecor + pixelDecorBackdrop（纯追加） |
| `ui/theme/Theme.kt` | LocalThemePackSource + MeowSyncTheme themeId 参 + 内层覆写 |
| `MainActivity.kt` | themeId collect + provider 行 |
| `feature/settings/` | ThemePackSheet + VM 口 + rememberThemePackPicker 缝（Android actual） |
| `di/AppModule.kt` | ThemePackStore single |
| `app/build.gradle.kts` + `libs.versions.toml` | commonTest 增 `okio-fakefilesystem` |
| `commonTest/.../themepack/` | TestZipBuilder + ParserTest + StoreTest（FakeFileSystem） |
| `commonTest` PlaybackFakes 邻 | themeId 读写用例（testSettingsRepository 复用） |

## 8. 风险边界

1. **版权红线**：QQ 皮肤包 png/pag/mp4 是腾讯版权资产——**任何样本件
   不进仓库**（含 `src/test`/`docs`/`tools`）。测试夹具一律代码生成
   （§9 TestZipBuilder + 合成色值）；review 盯二进制混入。
2. **iOS 导入降级**：`themePackImportSupported=false` + 无 provider →
   导入入口不渲染、`theme_id` 包值不可达、`MainViewController` 零 diff。
   store/parser 本体 KMP 干净（okio 双端日用），后续开导入 =
   picker actual + DI + 开关，不改契约。
3. **staticCompositionLocalOf 换板开销**：`LocalPixelColors` 是
   `staticCompositionLocalOf`（PixelColors.kt:85）——换肤触发全树
   完整重组。用户一次性操作 + 全屏换色本就要求全树重绘，`@Immutable`
   色板稳定——可接受；播放中切肤卡帧列为真机验证项。`LocalPixelDecor`
   同款 static——装饰图句柄是 String 路径，变化率与色板同频，正确选择；
   若 v2 需要高频变 decor 才考虑 `compositionLocalOf`。
4. **快照-漂移取舍（D3 双面）**：物化快照使"解析器升级 ≠ 已导入包
   换色"（确定性）但也意味着映射 bug 修复不自动惠及存量包——
   `schemaVersion` 迁移钩子是缓解；`matchedKeyCount`<5 的"近似配色"
   UI 提示是质量兜底。
5. **qq packId 撞名（D7）**：手改文件名让两个不同包同数字 stem →
   后到覆盖先到。接受理由：覆盖语义对"同包重导"正确、对恶意撞名
   仅丢一包且激活态读侧自愈；UI 可在 displayName 旁渲染文件 hash
   尾六位供辨别。
6. **首帧闪色**：`produceState` 初值 null → 冷启激活包第一帧渲染
   pixel 再跳包色。缓解：`ThemePackStore.lastLoaded` 内存缓存覆盖
   config-change；冷启真闪留已知项（同 B）。
7. **SAF 拷贝窗口**：picker→Path 拷贝期进程被杀留 scratch 残件——
   `themePacksScratch` 在 cacheDir 下系统可回收 + `sweepWip()` 启动清。
8. **panelIsDark 极端值**：`pxSurface` 与 `pxBg` 同亮同暗的奇包
   （全黑包）→ 两轴同值退化为单轴，行为与 B 案一致——无病态分支。

## 9. 测试策略

### 9.1 zip 夹具（零资产入库）

commonTest `TestZipBuilder`：手写 STORED（不压缩）合法 zip 字节
（local header + central directory + EOCD，~百行确定性输出），写入
`FakeFileSystem` 路径供 parser 消费。**不复制样本 zip/png 进仓**；
config_rule 用合成色值按键名手写（键名是事实数据非版权资产）。

```kotlin
object TestZipBuilder {
    fun zip(vararg entries: Pair<String, ByteString>): ByteString
    fun configTxt(vararg kv: Pair<String, String>): ByteString   // "k=v\n" join
    fun qqPack(config: ByteString, decor: Map<String, ByteString> = emptyMap()): ByteString
    // 便捷件：外层 zip 含 skin.zip 内层
}
```

### 9.2 Parser 测试（commonTest，kotlin.test + FakeFileSystem）

断言粒度 = **逐槽精确 ARGB Long**（映射逻辑唯一正确性载体）：

- `fixture-full`：28 键合成紫系 → 15 槽逐断言，预期值与 §3.6 走查表
  同算法手算核对（over 合成值重点：pxSurfaceHi `#C6C2CB`、pxBorder
  `#E2DCE9`）。
- composite 边界矩阵：α=0x00/0x07/0x08/0x26/0x80/0xFF 六档覆盖
  缺键/叠色/直取三态。
- 缺键矩阵：逐键缺席 → 断言该槽落到次级候选/派生/builtin。
- 双轴判定：`back_color` 黑+floor 亮 → isDark=true && panelIsDark=false
  → pxError 取亮系 builtin；floor 亦暗 → 双轴同暗退化（§8.8）。
- `theme_type=2` 裸数字不炸、`lightskin` 作 pxBg 兜底候选生效。
- 错误面：§6.8 每个 ThemePackError 一条用例（含 IO——FakeFileSystem
  删文件/坏目录触发）。
- 平铺容忍：外层直含 config_rule.txt 成功。

### 9.3 Store 测试（commonTest，FakeFileSystem——D5 收益点）

import→list→load 全链；`theme.json` 快照读路径（断言 load 后改
config_rule.txt 归档件不影响渲染值——D3 钉死）；qq packId 幂等覆盖；
hash packId 派生；delete 整删；PACK_LIMIT；`.wip-` 残留清扫；
manifest 坏件→load null；`lastLoaded` 缓存命中。

### 9.4 Repository/UI 回归

- commonTest 复用 `testSettingsRepository`（PlaybackFakes.kt:325 expect
  + FakePrefsDataStore :309）：themeId 钉形白名单（`pack:qq10006048` 收 /
  `pack:bogus!!` 拒 / `pixel` 收 / 脏值回落）、setThemeId require 面、
  删包序列（先 setThemeId pixel）。
- MeowSyncTheme 注入：commonTest 无 compose runner，签名面靠 typecheck；
  `produceState` 装载与 Local 覆写行为留 androidUnitTest（若有 compose
  基建）或真机验证项。

## 10. A/B 取舍速查（给评审的一句话对照）

- 选 A 若认同：**α 是浓度参数**（渲染保真）、load 路径应与解析器解耦
  （快照确定性）、服务定位 Local 是本仓既有形制、iOS 应零接线。
- 选 B 若偏好：阈值-派生规则的直观性（规则表更短）、config 重解析带来
  的"解析器升级即全局升级"、显式参数穿线的可测性优于 Local 隐式依赖。
- 两案**兼容合并面**：D4(Path 输入)/D5(FileSystem)/D9(IO 错误) 可
  无损移植进 B；D2(panelIsDark) 也可作为 B 的补丁独立采纳；真正的
  二选一只有 D1（α 语义）与 D3（快照 vs 重解析）、D6（注入形制）。
