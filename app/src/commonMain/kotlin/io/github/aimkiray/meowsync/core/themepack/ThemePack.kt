package io.github.aimkiray.meowsync.core.themepack

import io.github.aimkiray.meowsync.ui.pixel.NinePatchSpec
import io.github.aimkiray.meowsync.ui.pixel.PixelColorScheme
import kotlinx.serialization.Serializable
import okio.ByteString

/**
 * 主题包导入系统模型（themepack-candidate-A 规格 §4.2/§5.1/§5.2）。
 *
 * 映射哲学 = 渲染保真（A 案立论）：QQ 语义里半透明色是「叠在主背景图上的
 * 染层浓度」，解析期按 composite-over 还原真实渲染色（§3.4），产物物化为
 * `theme.json` 快照——`load()` = 纯 JSON 解码，与解析器版本漂移解耦（D3）。
 *
 * 依赖方向：core.themepack → ui.pixel 以 `PixelColorScheme` 为传递币种
 * （纯数据叶类型，规格 §5 例外条款成立）。
 */

/**
 * §5.1 解析产物（未持久化）——decor 为 decor 键 → 带名资产，Store 负责写盘。
 * decor v2（themepack-decor-v2 §3/§4.3）：键 = MeowSync 槽位名
 * （`main_bg`/`nav_bg`/`tab_library_normal`/…），与源文件名解耦——QQ 词表
 * 差异只活在 Parser 候选链一处。
 */
class ThemePackDraft(
    val packId: String,                       // §4.1 规则在此派生（文件名+hash 均已知）
    val displayName: String,
    val qqPackId: String?,
    val isDark: Boolean,
    val panelIsDark: Boolean,
    val colors: PixelColorScheme,             // 已解算完成的 15 槽
    val colorSlots: Map<String, Long>,        // 槽名 → ARGB Long（manifest 序列化用）
    val decor: Map<String, ThemePackDecorAsset>, // "tab_library_normal" → 带名资产
    val rawConfig: Map<String, String>,       // config_rule 全量原文键值
    val contentHashHex: String,               // 外层 zip sha1 hex（packId 派生输入）
    val matchedKeyCount: Int,
    val skippedAssets: List<String>,
    val totalBytes: Long,                     // 外层 zip 字节数
) {
    /**
     * §4 `config_rule.txt` 归档件原文（last-wins 前的逐行文本，排查/迁移钩子用）——
     * 非构造参：Parser 建稿后回填，不进 §5.1 公共签名。
     */
    internal var rawConfigText: String = ""
}

/**
 * decor v2 白名单抽件（themepack-decor-v2 §4.3）——`fileName` 为规范化落盘名
 * `<decor键>.<源扩展名>`（`*.9.png` 双后缀保留，作渲染侧裁边信号与来源标记），
 * 键名隔离源文件名漂移（`skin_tab_mine_normal.png` → `tab_library_normal.png`）。
 */
class ThemePackDecorAsset(
    val fileName: String,        // "<decor键>.<ext>"
    val bytes: ByteString,
    /** v7：npTc 九点元数据（仅 `.9.png` 名件参与解析；解析失败/缺席 → null） */
    val ninePatch: NinePatchSpec? = null,
)

/** §4.2 theme.json——manifest + 物化色板快照（权威件；复用 `JsonUtil.json`） */
@Serializable
class ThemePackManifest(
    // 快照格式版本；解析器映射调优时 bump。v2 = visual-v3 §3 视觉修正链
    // 重算（pxBg floor 优先/pxInfo 对比度闸）——load() 见 <2 快照以归档
    // config_rule.txt 重算色板并回写。
    // ⚠ 声明默认恒 1：JsonUtil.json encodeDefaults=false → v1 时代的真快照
    // JSON 本无此键，「缺席即 v1」是迁移唯一可靠判据；v2 由构造方显式传
    // 2（≠默认照常落盘）。若默认改 2，新解码会把无键旧包误当 v2 永不迁移。
    val schemaVersion: Int = 1,
    val packId: String,
    val displayName: String,
    val qqPackId: String? = null,
    val sourceFileName: String? = null,
    val isDark: Boolean,                      // §3.3 底景轴（冻结）
    val panelIsDark: Boolean,                 // §3.3 面板轴（冻结）
    val colors: Map<String, Long>,            // 15 槽名 → ARGB Long（权威快照）
    // 开 Map 天然前向兼容（themepack-decor-v2 §4.2）——visual-v3 §2 键域扩为
    // 11 键，v4 §0#10 再增 player 运输组 6 件至 17 键：main_bg/player_theme_bg/
    // lyrics_bg/nav_bg/mini_player_bg/mini_cover/mini_pendant/
    // tab_{library,archive}_{normal,selected}/player_play/player_pause/
    // player_prev/player_next/seek_thumb/player_cover_default
    val decor: Map<String, String> = emptyMap(), // "tab_library_normal" → "decor/tab_library_normal.png" 相对路径
    // v7：npTc 元数据物化快照（键 = decor 槽名，与 manifest.decor 键域同源）；
    // encodeDefaults=false 空图不落键；缺席键由 load 期内存补齐（只读不回写），
    // schemaVersion 不升
    val decorNinePatch: Map<String, NinePatchSpec> = emptyMap(),
    val matchedKeyCount: Int,
    val skippedAssets: List<String> = emptyList(),
    val importedAtEpochMs: Long,
    val totalBytes: Long,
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

/** §5.2 渲染层用模型——与 ThemePackDraft 解耦（decor 换路径串） */
class ThemePack(
    val packId: String,
    val displayName: String,
    val isDark: Boolean,
    val colors: PixelColorScheme,
    val decorPaths: Map<String, String>,      // decor 键（17 键域）→ 绝对路径
    val decorNinePatch: Map<String, NinePatchSpec> = emptyMap(), // v7：npTc 元数据（键集与 decorPaths 存活键一致）
    val source: ThemePackManifest,            // 全量 manifest（UI 徽标/提示用）
)

sealed interface ThemePackImportResult {
    data class Ok(val manifest: ThemePackManifest) : ThemePackImportResult
    data class Err(val error: ThemePackError, val detail: String = "") : ThemePackImportResult
}

/**
 * 15 槽名（`PixelColorScheme` 构造序）——Parser 产出 `colorSlots` 与 Store
 * `load()` 快照还原共用的单一事实源。
 */
internal val THEME_PACK_SLOT_NAMES = listOf(
    "pxBg", "pxSurface", "pxSurfaceHi",
    "pxPrimary", "pxPrimaryDim", "pxOnPrimary",
    "pxText", "pxTextDim",
    "pxBorder", "pxBorderHi",
    "pxError", "pxWarn", "pxInfo",
    "pxScrim", "pxShadow",
)
