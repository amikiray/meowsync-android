# 候选规格 B：主题包导入系统（QQ 音乐皮肤包 → PixelColorScheme）

状态：候选草案（与候选 A 并行评审用）。本文只定契约与规则，不落实现。
版本：v1 范围 = Android 导入 + 双端渲染；iOS 导入降级（§8.3）。

## 1. 目标与范围

支持用户导入 QQ 音乐主题包 zip（以下称"皮肤包"），解析出 `PixelColorScheme`
注入现有像素主题管线，并把包内装饰图经 `LocalPixelDecor` 通道提供给屏幕背景。
不动 `theme_mode` 三态语义；皮肤包是独立的 `theme_id` 维度。

非目标（v1 明确不做）：
- `.pag` 动画、`.mp4` 视频背景、`.9.png` 九宫格Insets（CMP 无渲染等价物）——
  解析期识别并计入 `skippedAssets`，不使用。
- 皮肤包双配色（一包一配色，`config_rule.txt` 只有一套值）。
- 在线皮肤商店/下载列表。

## 2. 素材事实（实测样本：`%TEMP%/qqmusic-theme/`）

包结构（实测 `10006048.zip` 640K / `10006190.zip` 1.1M）：

```text
{id}.zip                     # 外层，id 为纯数字（10006048/10006190）
└── skin.zip                 # 内层唯一工件
    ├── config_rule.txt      # key=value 逐行，UTF-8
    └── res/
        ├── color/*.xml      # Android ColorStateList 选择器——忽略（键值 config_rule 已含）
        ├── drawable/*.png   # 无密度限定件
        └── drawable-{hdpi,xhdpi,xxhdpi}/*.{png,9.png,pag,mp4,jpg}
```

`config_rule.txt` 两样本各 28 行、键集完全相同（仅色相不同：紫系 vs 粉系）。
键清单（以原文为准）：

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

实测要点（与先验假设的差异，规则据此定）：
- `theme_type` 是唯一**裸数字**键（`theme_type=2`，无 `#`）。两样本均为 2。
- `lightskin` 实测带 `#` 前缀（`lightskin=#000000`）——解析器必须容忍
  `#hex` 与裸数字两种形态，且 v1 **不消费** `theme_type`/`lightskin`
  做明暗判定（见 §3.4）。
- 大量"背景类"键实际为全透明（`#00000000`）或低透明度（`#0d`/`#1f`/`#26`）——
  QQ 语义是"透明即透出主背景图"，直接取色会得到透明面板，故引入 α 门槛
  与派生兜底（§3.3/§3.5）。
- `res/drawable-xhdpi/main_bg.png` 是主背景装饰图；`main_bg_video.mp4`、
  `skin_tab_*_click.pag`、各类 `.9.png` 均存在但 v1 跳过。

## 3. config_rule → PixelColorScheme 15 槽映射

### 3.1 解析模型

`config_rule.txt` 逐行 `key=value`：trim 行；忽略空行与无 `=` 行；
`key` trim 后匹配，重复键取**最后一行**（与常见 ini 覆盖语义一致）。

颜色值语法（`Color` 解析，产出 ARGB Long → `androidx.compose.ui.graphics.Color`）：

| 输入形态 | 处理 |
|---|---|
| `#aarrggbb` / `#AARRGGBB` | 直取（α 保留） |
| `#rrggbb` | α=0xFF |
| 裸 `aarrggbb`/`rrggbb` 十六进制 | 同上（容忍，lightskin 实测仍带 `#`） |
| 裸十进制/其他（`theme_type=2`） | 不视作颜色——入 `rawConfig` 供元数据，不参与色值解析 |
| 解析失败 | 该键按"缺键"处理 |

### 3.2 派生工具函数（映射表的表达式语言）

- `opaque(c)`：`c.copy(alpha = 1f)`——背景族槽位强制不透明。
- `minA(c, a)`：`c.copy(alpha = max(c.alpha, a))`——抬透明度下限，rgb 不动。
- `mix(a, b, t)`：ARGB 各通道线性插值（t∈[0,1]，0→a）——派生色。
- `luma(c)`：YQS 亮度 `(299r + 587g + 114b) / 1000`（sRGB 字节域，
  输出 0..255）——明暗判定与对比度取色共用（Android `ColorUtils` 同式）。

### 3.3 透明度统一规则

- **背景族**（pxBg/pxSurface/pxSurfaceHi）：候选值 α < 0x28（≈10%）视为
  "QQ 语义透明"= 不取，走下一候选；被取用时 `opaque()`（面板必须不透明，
  否则叠在 pxBg 上全家糊成一层）。
- **遮罩族**（pxScrim）：`minA(c, 0x60)`——实测 `skin_mask_color` α=0x1F
  是"叠在内容上"的轻染，当对话框 scrim 太浅，抬到 ≥0x60 保可读。
- **文字/描边族**：α 保留（QQ 本就靠 α 表达层级），但设下限：
  主文字 α<0x40 → `opaque()`；次文字 `minA(c, 0x50)`；描边 `minA(c, 0x40)`。
- `#00000000` 一律按"缺键"处理（实测多件）。

### 3.4 明暗归属判定（影响 M3 壳 + 系统栏图标亮度）

```kotlin
isDark = luma(rgb(back_color) ?: 0x000000) < 128
```

- 判定输入只取 `back_color` 的 RGB（α 不参与）；缺键/解析失败 → 按
  `#000000` 处理 = dark（MeowSync 默认即暗色）。
- `theme_type`/`lightskin` **不消费**：两样本 `theme_type=2` 恒为暗色包，
  腾讯私有编码的取值域未经证（可能还有 1/3/…），押注枚举语义不如直接量
  `back_color` 亮度——亮度判据对任意来源包都成立。两键保留在 `rawConfig`
  供排查。
- `isDark` 下游消费点（见 §5.4）：`pixelM3Colors` 的 dark/light 分支、
  `SystemBarAppearanceEffect(dark, schemeOverride)` 双参、
  15 槽终端兜底取 `PixelDarkColors` 还是 `PixelLightColors`、pxShadow 派生。

### 3.5 逐槽候选链（取第一个"存在且过 α 检"的候选；末位 = 内置色板兜底）

候选链记法：`key`（变换，α 检）→ `key` → 派生式 → `builtin`
（= `PixelDarkColors`/`PixelLightColors` 同槽，按 §3.4 isDark 选）。
全表保证：任意键缺/坏/全透明时色板仍完整有效。

| 槽位 | 候选链 |
|---|---|
| `pxBg` | `back_color`（opaque）→ `skin_floor_color`（opaque）→ builtin |
| `pxSurface` | `skin_floor_color`（opaque，α≥0x28）→ `skin_mutil_minibg_color`（opaque，α≥0x28）→ `skin_common_listitem_bg_color`（opaque，α≥0x28）→ `opaque(mix(pxBg, pxText, 0.06))` → builtin |
| `pxSurfaceHi` | `skin_list_header_bg_color`（原样，α≥0x28）→ `skin_search_content_color`（原样，α≥0x28）→ `opaque(mix(pxSurface, pxText, 0.08))` → builtin |
| `pxPrimary` | `skin_highlight_color`（原样）→ `skin_progress_left_color`（opaque）→ `skin_banner_tips_color`（原样）→ builtin |
| `pxPrimaryDim` | `skin_highlight_disabled_color`（minA 0x30）→ `skin_button_border_color`（原样）→ `minA(pxPrimary, 0.50)` → builtin |
| `pxOnPrimary` | `skin_button_text_color`（α≥0x40 否则 opaque）→ `luma(pxPrimary) ≥ 128 ? #FF000000 : #FFFFFFFF` → builtin |
| `pxText` | `skin_text_main_color`（α≥0x40 否则 opaque）→ `skin_text_songlistheader_color`（同检）→ builtin |
| `pxTextDim` | `skin_text_sub_color`（minA 0x50）→ `skin_text_guide_color`（minA 0x50）→ `skin_text_gray_color`（minA 0x50）→ `minA(pxText, 0.62)` → builtin |
| `pxBorder` | `skin_button_border_color`（minA 0x40）→ `skin_divider_color`（minA 0x40）→ `minA(pxText, 0.30)` → builtin |
| `pxBorderHi` | `skin_highlight_selected_color`（原样）→ `opaque(skin_button_border_color)` → `pxPrimary` → builtin |
| `pxError` | （无 QQ 源键，**不映射**——直接取 builtin，避免把皮肤色错当错误色） |
| `pxWarn` | `skin_banner_tips_color`（原样）→ builtin |
| `pxInfo` | `skin_progress_load_color`（原样）→ `skin_highlight_selected_color`（原样）→ builtin |
| `pxScrim` | `skin_mask_color`（minA 0x60）→ `skin_sub_mask_color`（minA 0x60）→ builtin |
| `pxShadow` | `isDark ? #FF000000 : builtin.pxShadow`（亮色内置 0x4D 软影，不派生硬黑） |

**依赖序**：pxBg → pxText → pxSurface → pxSurfaceHi → pxPrimary →
pxPrimaryDim/pxOnPrimary → 其余。解析按此序求值（链内前向引用仅限已解槽位）。

**未消费键**（v1 不映射，入 `rawConfig` 存档）：
`theme_type`、`lightskin`、`skin_main_search_text_color`、
`skin_progress_right_color`、`skin_topbar_bg_color`、`skin_common_tab_color`。

### 3.6 样例走查（10006048，紫系，isDark=true）

| 槽 | 结果 | 来源 |
|---|---|---|
| pxBg | `#FF000000` | back_color→opaque |
| pxSurface | `#FFE9E4EF` | skin_floor_color |
| pxSurfaceHi | `≈#FFDED7E5` | 派生 mix(floor,text,0.08)（两候选 α=0x26/0x1F 均未过 0x28 检） |
| pxPrimary | `#FFC498E0` | skin_highlight_color |
| pxPrimaryDim | `#80C498E0` | highlight_disabled（α=0x80≥0x30 原样） |
| pxOnPrimary | `#FFE9E4EF` | button_text |
| pxText | `#FF5B3E77` | text_main |
| pxTextDim | `#805B3E77` | text_sub |
| pxBorder | `#405B3E77` | button_border（α=0x33<0x40 → minA 抬到 0x40） |
| pxBorderHi | `#FFCBA7E3` | highlight_selected |
| pxError | `#FFFF5D5D` | builtin dark |
| pxWarn | `#FFC498E0` | banner_tips |
| pxInfo | `#FFFFFFFF` | progress_load |
| pxScrim | `#605B3E77` | mask（α=0x1F → minA 0x60） |
| pxShadow | `#FF000000` | isDark 派生 |

## 4. 存储布局

```text
<filesDir>/themes/                       # 平台缝：Android filesDir / iOS NSDocumentDirectory
├── <packId>/                            # packId = "pack-" + sha1(外层zip字节).hex().take(10)
│   ├── pack.json                        # manifest（下表）
│   ├── config_rule.txt                  # 原始 config 存档（重解析/排查用）
│   └── decor/                           # 白名单抽出的装饰图（原文件名）
│       ├── main_bg.png
│       └── player_theme_bg.jpg
└── .import-<rand>/                      # 导入暂存——全部写完校验后 atomicMove 更名
```

`pack.json`（kotlinx-serialization 落盘）：

```kotlin
@Serializable
class ThemePackManifest(
    val packId: String,                 // 同目录名
    val displayName: String,            // §4.1 fallback 链产物
    val sourceFileName: String?,        // 导入时文件名（可空）
    val qqPackId: String? = null,       // 文件名纯数字时记入（展示用 "#10006048"）
    val isDark: Boolean,
    val matchedKeyCount: Int,           // 15 槽中非 builtin 兜底的槽数（质量指标）
    val skippedAssets: List<String>,    # .pag/.mp4/.9.png 等跳过清单
    val importedAtEpochMs: Long,
    val totalBytes: Long,
)
```

### 4.1 packId 与显示名

- `packId` = `"pack-" + sha1(outerZipBytes).hex().take(10)`——内容寻址：
  同包重导天然幂等（覆盖同目录）；同文件名不同内容不互踩。sha1 跨平台
  稳定（okio `ByteString.sha1()`，`DownloadLayout.safeName` 同款用法）。
- `displayName` fallback 链：
  1. `fileNameHint` 去扩展名 stem，sanitized（非文件名字符→`_`）后非空
     且非 `"skin"`/`"download"` → 用之（≤24 字符截断）；
  2. 否则 `主题包 {packId.takeLast(6)}`。
- `qqPackId`：stem 全数字时填（列表可渲染 "QQ皮肤 #10006048" 样式）。

### 4.2 容量护栏（解析期硬上限，超限即 `Err`）

| 护栏 | 阈值 | 超限错误 |
|---|---|---|
| 外层 zip 字节 | ≤ 32 MiB | `OVERSIZE` |
| 内层 skin.zip 字节 | ≤ 32 MiB | `OVERSIZE` |
| 解压后总字节 | ≤ 64 MiB | `OVERSIZE` |
| 每层 entry 数 | ≤ 2048 | `ENTRY_OVERFLOW` |
| entry 名 | ≤240 字符；禁 `..`/绝对路径/反斜杠 | `UNSAFE_ENTRY_PATH` |
| 嵌套深度 | 仅外层→skin.zip→文件；再嵌套 zip 不展开 | （非 zip 工件自然忽略） |
| 装饰图单件 | ≤ 8 MiB | 跳过该件（非致命，记 skipped） |
| 装饰图总数 | ≤ 8 件 | 同上 |
| 已存包数 | ≤ 8 | `PACK_LIMIT`（UI 提示先删旧包） |
| 单包落盘 | ≤ 24 MiB | `OVERSIZE` |

解压流式计数（边读边累计，超限即中止）——不整件读入内存。
zip slip 防护：entry 名 normalize（`/` 归一、去 `./`）后再判 `..`。

### 4.3 装饰资产白名单（解析期抽取）

```text
res/drawable*/{name}.{ext}，命中：
  main_bg.png|jpg|jpeg|webp          → decor/main_bg.<ext>      （主屏背景）
  player_theme_bg.jpg|png|jpeg|webp  → decor/player_theme_bg.<ext>（播放器底衬）
密度优先级：drawable-xxhdpi > drawable-xhdpi > drawable-hdpi > drawable
（同名多件取最高密度一件；低密度件不抽取）
跳过：*.9.png（九宫格无 CMP 渲染）、*.pag、*.mp4、其余未列名件 —— 记 skippedAssets
```

## 5. API 契约（签名级）

新包：`io.github.aimkiray.meowsync.core.themepack`（commonMain）。
依赖仅 okio + compose-ui graphics（`Color`），不引 UI 组件。

### 5.1 ThemePackParser（zip 字节 → 模型，不落盘）

```kotlin
/** 解析产物（未持久化）——decor 为白名单内图字节，Store 负责写盘 */
class ThemePackDraft(
    val packId: String,
    val displayName: String,
    val qqPackId: String?,
    val isDark: Boolean,
    val colors: PixelColorScheme,                 // 已解算完成的 15 槽
    val decor: Map<String, ByteString>,           // "main_bg.png" → 图字节
    val rawConfig: Map<String, String>,           // config_rule 全量原文键值
    val matchedKeyCount: Int,
    val skippedAssets: List<String>,
)

enum class ThemePackError {
    NOT_ZIP,               // 外层不是 zip
    MISSING_INNER_SKIN,    // 外层既无 skin.zip 也无根级 config_rule.txt
    MISSING_CONFIG,        // skin.zip 内无 config_rule.txt
    CONFIG_UNREADABLE,     // config 存在但无可解析行
    NO_MAPPABLE_KEYS,      // 全部走 builtin 兜底（matchedKeyCount==0）——拒绝白板换肤
    OVERSIZE,
    ENTRY_OVERFLOW,
    UNSAFE_ENTRY_PATH,
    PACK_LIMIT,
}

sealed interface ThemePackParseResult {
    data class Ok(val draft: ThemePackDraft) : ThemePackParseResult
    data class Err(val error: ThemePackError, val detail: String = "") : ThemePackParseResult
}

object ThemePackParser {
    /**
     * 外层包字节 → 解析产物。
     * - 主路径：外层 zip 根含 `skin.zip` → 解内层；
     * - 容忍路径：外层 zip 根直含 `config_rule.txt`（平铺包）→ 直接解析该层；
     * - 读 zip 用 okio `FileSystem.openZip`（okio 3.10.2，多平台 zip 读，
     *   含 K/N 端 inflate）——bytes 先写临时文件或以 `FileSystem` 抽象注入；
     *   测试经 `TestZipBuilder` 产字节（§9）。
     */
    fun parse(
        outerZipBytes: ByteString,
        fileNameHint: String? = null,
        fs: FileSystem = FileSystem.SYSTEM,
        scratchDir: Path? = null,       // zip 落盘目录（openZip 需 Path）
    ): ThemePackParseResult
}
```

设计说明：`openZip` 入参是 `Path`，故 parser 需要暂存目录；androidUnitTest
传 `TemporaryFolder`，调用方（Store）传 `<filesDir>/themes/.tmp`。若后续
okio 提供 Source→zip 口可改纯内存解析，签名不变。

### 5.2 ThemePackStore（import/delete/list/load，平台缝）

```kotlin
class ThemePackStore(
    private val filesDir: PlatformFile,          // 与 DownloadLayout 同款构造注入口径
    private val fs: FileSystem = FileSystem.SYSTEM,
    private val maxPacks: Int = 8,
) {
    val rootDir: PlatformFile                    // <filesDir>/themes

    /** 解析→暂存→原子落盘。重复导入同内容 = 幂等覆盖（packId 相同）。 */
    suspend fun import(
        outerZipBytes: ByteString,
        fileNameHint: String? = null,
    ): ThemePackImportResult

    /** 删包目录整棵（回收失败也返 false 而非抛——调用方据返回值决定是否提示） */
    suspend fun delete(packId: String): Boolean

    /** 清单式枚举（读各包 pack.json；坏目录跳过并记录） */
    suspend fun list(): List<ThemePackManifest>

    /**
     * 全量装载：manifest + config_rule 重解析 → ThemePackDraft 同形
     * （decor 以绝对路径串而非字节暴露——渲染层自取）。
     * 目录缺失/manifest 坏/config 再解析失败 → null（读口防御，
     * 配合 theme_id 读侧回落 pixel）。
     */
    suspend fun load(packId: String): ThemePack?
}

/** 渲染层用模型——与 ThemePackDraft 解耦（decor 换路径串） */
class ThemePack(
    val packId: String,
    val displayName: String,
    val isDark: Boolean,
    val colors: PixelColorScheme,
    val decorPaths: Map<String, String>,   // "main_bg" → 绝对路径
)

sealed interface ThemePackImportResult {
    data class Ok(val manifest: ThemePackManifest) : ThemePackImportResult
    data class Err(val error: ThemePackError, val detail: String = "") : ThemePackImportResult
}
```

平台缝（对齐 `settingsDataStorePath`/`PlatformFile` 既有形制）：

```kotlin
// core/themepack/ThemePackPlatform.kt（commonMain expect）
/**
 * themes 根目录：androidMain = `context.filesDir`（Cast Context）；
 * iosMain = NSDocumentDirectory（context 忽略）。
 */
internal expect fun themePacksBaseDir(context: Any?): PlatformFile
```

文件选择缝（v1 仅 Android 提供真实现）：

```kotlin
/**
 * 皮肤包导入能力：androidMain = true（SAF OpenDocument 字节→Store）；
 * iosMain v1 = false（导入入口隐藏，§8.3）。
 */
internal expect val themePackImportSupported: Boolean
```

DI：Android 侧 `di/AppModule.kt` 追加 `single { ThemePackStore(context.filesDir... ) }`
——实际形如 `ThemePackStore(PlatformFile(context.filesDir))`，与
`DownloadLayout(context.filesDir)` 装配同位。

### 5.3 SettingsRepository `theme_id`

```kotlin
// companion object 追加
val KEY_THEME_ID = stringPreferencesKey("theme_id")
const val THEME_ID_PIXEL = "pixel"                    // 内置色板
const val THEME_ID_PACK_PREFIX = "pack:"              // "pack:pack-<10hex>"
const val DEFAULT_THEME_ID = THEME_ID_PIXEL
val THEME_ID_PATTERN = Regex("^pack:[a-z0-9][a-z0-9-]{2,64}$")

// 读口（紧跟 themeMode 同款白名单自愈口径 + distinctUntilChanged）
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

**删包回落**（双保险，两个层次都要求）：
1. 写侧卫生：删除当前激活包时，调用方（SettingsViewModel）先
   `settings.setThemeId("pixel")` 再 `store.delete(id)`——先切走再删，
   避免渲染帧读到半删状态。
2. 读侧防御：主题解析层（§5.4 resolver）对 `store.load(packId)==null`
   的 `pack:*` 一律按 `pixel` 渲染——残留脏值/并发删除/跨端同步
   场景全部自愈，不崩不白板。

### 5.4 主题注入点

`ui/pixel/PixelEffects.kt` 追加装饰通道（与 LocalPixelEffects 同文件，
@Immutable 数据类形制）：

```kotlin
/** 主题包装饰资产句柄——v1 两个槽；绝对路径串，渲染层经 coil/平台解码 */
@Immutable
class PixelDecor(
    val mainBackgroundPath: String? = null,     // decor/main_bg.*
    val playerBackgroundPath: String? = null,   // decor/player_theme_bg.*
) {
    companion object { val None = PixelDecor() }
}

val LocalPixelDecor = staticCompositionLocalOf { PixelDecor.None }
```

`PixelTheme` 追加两个默认参（既有三参签名向后兼容）：

```kotlin
@Composable
fun PixelTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    scanlinesEnabled: Boolean = true,
    ditherEnabled: Boolean = false,
    colorScheme: PixelColorScheme? = null,     // null → 按 darkTheme 取内置
    decor: PixelDecor = PixelDecor.None,        // → LocalPixelDecor
    content: @Composable () -> Unit,
) {
    ...
    CompositionLocalProvider(
        LocalPixelColors provides (colorScheme
            ?: if (darkTheme) PixelDarkColors else PixelLightColors),
        LocalPixelEffects provides PixelEffects(...),
        LocalPixelDecor provides decor,
        content = content,
    )
}
```

`MeowSyncTheme` 追加单参 `themePack`（`ui/theme/Theme.kt`）：

```kotlin
/** 解析后的激活皮肤包；null = 内置 pixel 色板走 theme_mode 三态 */
class ResolvedThemePack(
    val colors: PixelColorScheme,
    val isDark: Boolean,
    val decor: PixelDecor,
)

@Composable
fun MeowSyncTheme(
    themeMode: String = "system",
    scanlinesEnabled: Boolean = true,
    ditherEnabled: Boolean = false,
    themePack: ResolvedThemePack? = null,
    content: @Composable () -> Unit,
) {
    // 包激活时：明暗轴 = 包自带 isDark（theme_mode 休眠——值留着，
    // 切回 pixel 即恢复）；schemeOverride 非 null 等同强制模式
    //（iOS trait 覆写语义正确：包即"强制配色"）
    val dark = themePack?.isDark ?: when (themeMode) {
        "dark" -> true; "light" -> false; else -> isSystemInDarkTheme()
    }
    val schemeOverride = themePack?.isDark ?: when (themeMode) {
        "dark" -> true; "light" -> false; else -> null
    }
    SystemBarAppearanceEffect(dark, schemeOverride)
    val pixelColors = themePack?.colors
        ?: if (dark) PixelDarkColors else PixelLightColors
    PixelTheme(
        darkTheme = dark,
        scanlinesEnabled = scanlinesEnabled,
        ditherEnabled = ditherEnabled,
        colorScheme = pixelColors,
        decor = themePack?.decor ?: PixelDecor.None,
    ) { MaterialTheme(colorScheme = pixelM3Colors(pixelColors, dark), ...) }
}
```

`MainActivity` 装配（`app/src/main/.../MainActivity.kt:147` 区块）：

```kotlin
val themeId by settings.themeId.collectAsState(initial = SettingsRepository.DEFAULT_THEME_ID)
// packId → ThemePack?：id 变化沿重载；load null → null（读侧回落 pixel）
val themePack by produceState<ResolvedThemePack?>(null, themeId) {
    value = themeId.removePrefix(SettingsRepository.THEME_ID_PACK_PREFIX)
        .takeIf { themeId != SettingsRepository.THEME_ID_PIXEL }
        ?.let { themePackStore.load(it) }
        ?.let { ResolvedThemePack(it.colors, it.isDark,
                    PixelDecor(it.decorPaths["main_bg"], it.decorPaths["player_theme_bg"])) }
}
MeowSyncTheme(themeMode, scanlinesEnabled, ditherEnabled, themePack = themePack) { ... }
```

iOS 侧（`iosMain/MainViewController.kt`）同形 collect——`themePackImportSupported=false`
时 theme_id 恒为 `pixel`（无 UI 写包值），装配代码可先行布好零成本。

### 5.5 设置 UI 面（签名概要，细节留给实现）

- 「主题」现有 `OptionDialog`（SettingsScreen.kt:304）不变（管 theme_mode）。
- 外观节新增「主题包」`PixelSettingTile` → `ThemePackSheet`：
  `list()` 渲染包行（displayName + qqPackId + isDark 徽标 + matchedKeyCount
  低时"近似配色"提示）+ 行内删除 + 「导入主题包」按钮
  （`themePackImportSupported` 才渲染；Android 挂
  `rememberLauncherForActivityResult(OpenDocument)` 读字节→VM→Store）。
- `SettingsViewModel` 追加：`themePacks: StateFlow<List<ThemePackManifest>>`、
  `importThemePack(bytes, name)`、`deleteThemePack(id)`（含激活包先
  `setThemeId(pixel)` 再 delete）、`setThemeId(id)`。
- 激活态渲染：包列表项 `selected = themeId == "pack:${m.packId}"`；
  内置项即 `pixel`（label"像素原色"）。

## 6. 验收要点（逐条可验）

1. 导入 `10006048.zip`：列表出现显示名条目，`qqPackId=="10006048"`，
   `isDark==true`，`colors.pxPrimary==Color(0xFFC498E0)`，
   `colors.pxSurfaceHi` 为派生值（非 builtin）。
2. 激活后全屏换色：PixelColors.* 全部读包值；M3 壳 `pixelM3Colors` 走
   dark 分支；状态栏/导航栏图标为浅字（`isAppearanceLight*==false`）。
3. `decor/main_bg.png` 落盘存在，`LocalPixelDecor.mainBackgroundPath` 非空。
4. 删激活包：theme_id 先回 `pixel`，UI 回到内置色板，包目录整棵消失。
5. 删非激活包：theme_id 不变。
6. 重复导入同一 zip：幂等覆盖，列表不增。
7. 第 9 个包导入 → `PACK_LIMIT`；UI 有对应提示文案。
8. 错误面逐个可触：非 zip → `NOT_ZIP`；外层无 skin.zip/config →
   `MISSING_INNER_SKIN`；内层无 config → `MISSING_CONFIG`；
   config 全行非法 → `CONFIG_UNREADABLE`；全键 unmapped →
   `NO_MAPPABLE_KEYS`；`../x` entry → `UNSAFE_ENTRY_PATH`；
   伪造超限 → `OVERSIZE`/`ENTRY_OVERFLOW`。
9. 平铺包（外层直含 config_rule.txt）可导入（容忍路径）。
10. 手写脏 theme_id（如 `pack:不存在` / `bogus`）→ 渲染回落内置，不崩。
11. iOS 构建：`themePackImportSupported==false`，无导入入口，theme_id
    读口行为不变。
12. 进程重启后激活包持久生效（manifest+config 重解析路径）。
13. 仓库内**零皮肤包资产**（`git status` 无 png/zip 测试残留——夹具
    全部程序生成，§9）。
14. `theme_mode` 存量行为回归不破：pixel 态下 system/dark/light 三态、
    `SystemBarAppearanceEffect` schemeOverride 语义与现状逐字一致。

## 7. 实现足迹（文件域预估）

| 文件 | 改动 |
|---|---|
| `core/themepack/ThemePackParser.kt` | 新建：§3 映射 + §4.2 护栏 + §4.3 白名单 |
| `core/themepack/ThemePackStore.kt` | 新建：§5.2 |
| `core/themepack/ThemePackPlatform.kt` | 新建 expect；androidMain/iosMain 各一 actual |
| `core/themepack/ThemePackModel.kt` | 新建：Draft/Manifest/Result/Error/ThemePack |
| `core/data/SettingsRepository.kt` | theme_id 键+读写口（§5.3） |
| `ui/pixel/PixelEffects.kt` | PixelDecor + LocalPixelDecor + PixelTheme 两参 |
| `ui/theme/Theme.kt` | ResolvedThemePack + MeowSyncTheme 单参（§5.4） |
| `MainActivity.kt` | themeId collect + produceState + 透传 |
| `iosMain/MainViewController.kt` | 同形透传（支持 false 时恒 null） |
| `feature/settings/` | ThemePackSheet + VM 口 + SAF 入口（Android） |
| `di/AppModule.kt` | ThemePackStore single |
| `commonTest/.../themepack/` | TestZipBuilder + ParserTest |
| `test/.../themepack/` | StoreTest（JUnit4 temp dir） |
| `commonTest` PlaybackFakes 邻 | themeId 读写用例（testSettingsRepository 复用） |

## 8. 风险边界

1. **版权红线**：QQ 皮肤包内 png/pag/mp4 是腾讯版权资产——**任何样本件
   不进仓库**（含 `src/test`、`docs`、`tools`）。测试夹具一律代码生成
   （§9 `TestZipBuilder` + 合成色值）；`.gitignore` 可不加（无资产落盘路
   径），但 code review 要盯二进制文件混入。
2. **iOS 导入降级**：`UIDocumentPicker` + 文件落 NSDocumentDirectory 的
   链路未验证，v1 `themePackImportSupported=false`、导入入口不出现在 iOS
   设置页；store/parser 本体 KMP 干净（okio 双端可用），后续开导入只是
   平台缝 + UI 开关，不改契约。
3. **staticCompositionLocalOf 换板开销**：`LocalPixelColors` 是
   `staticCompositionLocalOf`（PixelColors.kt:85）——换肤触发全树
   **完整重组**（非局部失效）。可接受性论据：用户一次性操作 + 全屏换色
   本就要求全树重绘；`PixelColorScheme` @Immutable 稳定。风险记录：
   播放中切肤若卡帧可感知；不优化，真机验证项列入验收（播放器页
   换肤不崩、动画不残留旧色）。备选（v2）：换 `compositionLocalOf`+
   槽位级失效——改动面大，v1 不取。
4. **像素风语义稀释**：导入包色板不保证"像素感"（QQ 皮肤是渐变/写实
   向）。本规格只保证语义槽映射正确性，不负责审美裁决——matchedKeyCount
   低（<5）时 UI 显示"近似配色"提示即为边界兜底。
5. **半删/并发**：导入中杀进程残留 `.import-*` 暂存目录——下次启动
   store 初始化时清扫（`list()` 忽略 `.` 前缀目录 + init 时 delete
   递归）。删包与渲染读并发：读侧 `load()==null→pixel` 兜底已覆盖。
6. **平台缝 Context**：`themePacksBaseDir(context: Any?)` 沿袭
   `settingsDataStorePath` 的 Any? 注入口径——Android 忘传 Context 会
   拿不到 filesDir，DI 装配处注明必传（与 `createSettingsDataStore`
   相同约束）。
7. **`theme_type`/`lightskin` 未消费**：两样本不足以反推腾讯编码全集；
   若后续实证 `theme_type` 语义可靠，可在 isDark 判定前加一层 hint
   交叉校验（契约已把两键留存在 rawConfig，演进不破文件格式）。

## 9. 测试策略

### 9.1 zip 夹具（零资产入库）

commonTest 内置 `TestZipBuilder`：手写 STORED（不压缩）合法 zip 字节——
local file header + central directory + EOCD，约百行、确定性输出。
okio `FileSystem.openZip` 可直读。**不复制样本 zip/png 进仓**；
config_rule 内容用合成色值按键名手写（键名是事实数据、非版权资产）。

```kotlin
object TestZipBuilder {
    fun zip(vararg entries: Pair<String, ByteString>): ByteString
    fun configTxt(vararg kv: Pair<String, String>): ByteString   // "k=v\n" join
    // 便捷件：qqPack(config, decor: Map) → 外层 zip 含 skin.zip 内层
}
```

### 9.2 Parser 测试（commonTest，kotlin.test）

断言粒度 = **逐槽精确 ARGB Long**（映射逻辑的唯一正确性载体）：

- `fixture-full`：全 28 键合成紫系值 → 15 槽逐断言（对齐 §3.6 走查表
  预期值，含 minA/opaque/mix 运算结果）。
- 缺键矩阵：逐键缺席 → 断言该槽落到次级候选/builtin（参数化遍历
  可移除键）。
- α 边界：`#00000000`→缺键；α=0x27/0x28 门槛两侧；scrim minA 抬升；
  `theme_type=2` 裸数字不炸。
- isDark：`back_color` 黑→true、白→false、缺→true；luma 阈值
  `#808080` 边界。
- 错误面：§6.8 每个 ThemePackError 一条用例。
- 平铺容忍：外层直含 config_rule.txt 成功。

### 9.3 Store 测试（androidUnitTest，JUnit4 + TemporaryFolder）

import→list→load 全链、packId 幂等覆盖、delete 整删、PACK_LIMIT、
`.import-` 残留清扫、manifest 坏件→load null。

### 9.4 Repository/UI 回归

- commonTest 复用 `testSettingsRepository`（PlaybackFakes.kt:325 expect
  + FakePrefsDataStore 内存 DataStore）：themeId 白名单（`pixel`/`pack:*`/
  脏值回落）、setThemeId require 面、删包序列（先 setThemeId pixel）。
- MeowSyncTheme 注入：commonTest 无 compose runner，签名面靠 typecheck；
  行为断言走 androidUnitTest（若有 compose test 基建）或留真机验证项。
