package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.Serializable

/** §5.5 歌词 / song-meta 模型 */
@Serializable
data class LyricResponse(
    val code: Int,
    val lrc: LrcBlock? = null,
    val tlyric: LrcBlock? = null,
    val romalrc: LrcBlock? = null,
    // 网易云「无词/未收录」旗标（web neteaseLyricBody 归一消费的字段；
    // 缺省 false 与不携带同义）
    val nolyric: Boolean = false,
    val uncollected: Boolean = false,
)

@Serializable
data class LrcBlock(val lyric: String? = null)

@Serializable
data class ExternalLyricResponse(
    val code: Int,
    val lrc: String? = null,
    val plain: String? = null,
    val source: String? = null,
    val extId: String? = null,
    val synced: Boolean? = null,
)

@Serializable
data class QqLyricResponse(val code: Int, val lyric: String? = null, val trans: String? = null)

@Serializable
data class SongMetaResponse(val code: Int, val songId: String? = null, val offsetMs: Int = 0)

@Serializable
data class SongMetaBody(val offsetMs: Int)

// ── /ai 歌词翻译（§10.3 后处理，对齐 web usePlayer.postProcessLyrics）──

/**
 * 只收消费字段（code/enabled、code/tlyric）：其余 key 靠 ignoreUnknownKeys 容忍。
 * 未消费字段收进类型是脆点——服务端若改发数组/串等异形值，反序列化即抛、全链静默死。
 */
@Serializable
data class AiStatusResponse(val code: Int, val enabled: Boolean = false)

@Serializable
data class AiLyricTranslateBody(val id: String)

/** tlyric = 已带原时间戳的译文 LRC 文本；null 为 skip 语义（无译文/already-zh/无词） */
@Serializable
data class AiLyricTranslateResponse(val code: Int, val tlyric: String? = null)

// ── 手选词源绑定（lyric-manual.js 契约——级联是「系统判官」，错配时用户是终审：
//    绑定行压过 file_ 工件/网易/QQ/外源级联全部自动词源）──

/**
 * `GET /lyric/candidates` 响应：三路外源宽检候选池（服务端摘尽标题/艺人/时长
 * 硬滤——人眼终审要看全池，含刻意可挑的异时长版；上限 12 条）。
 */
@Serializable
data class LyricCandidatesResponse(
    val code: Int,
    val candidates: List<LyricCandidate> = emptyList(),
)

/**
 * 单条手选候选（`searchLyricCandidates` 出参逐字段对账）：
 * - `extId`：源内稳定 id（`lrclib_<id>`/`kugou_<id>`/`ytm_<vid>`）——pick 指回凭据；
 *   服务端三条支路恒产出（id 缺席的条目已被滤掉），故收非空必需字段
 * - `token`：kugou accesskey——`POST /lyric/manual` 时须**原样回传**（kugou_
 *   词源无 refetch 通道，token 是 download 唯一取词凭证）；他源不携
 * - `preview`：词稿首 1-2 行（剥行首戳与 [tag:] 元行，≤80 字，列表人眼比对用）；
 *   kugou 候选逐条 download 才见词，候选池阶段恒 ''
 * - `durationSec`：候选条目时长秒（lrclib 上游秒、ytm 缺席、kugou ms→s 可携
 *   小数）——仅排序/展示参考，不是过滤口径
 * - `synced`：滚动词旗标；kugou 上游 search 回包无词型信息恒 false——
 *   诚实值而非「是纯文本」的断言（UI 标「未知」档，web syncTag 同口径）
 */
@Serializable
data class LyricCandidate(
    val extId: String,
    val source: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationSec: Double? = null,
    val synced: Boolean = false,
    val preview: String? = null,
    val token: String? = null,
)

/**
 * `GET/POST /lyric/manual` 的 `hit` 块——与 /lyric/external 级联 hit 同构
 * （{lrc,plain,source,extId,synced}，服务端取词后整行落库回传）。
 * 纯文本绑定 lrc 可缺席（正文在 plain）；`synced` 缺省归 true
 *（web `hit.synced !== false` 同口径）。
 */
@Serializable
data class ManualLyricHit(
    val lrc: String? = null,
    val plain: String? = null,
    val source: String? = null,
    val extId: String? = null,
    val synced: Boolean = true,
)

/**
 * `/lyric/manual` 读/写口响应：契约 `{code, hit}`；`data` 嵌套形与体顶层
 * 平铺形做兼容兜底（web `data.hit ?: data.data ?: data` 同口径——契约漂移
 * 防御，`music.js getManualLyric` 第三级把 body 本体当 hit 看）。
 * 未绑为 HTTP 404（「没挑过」是常态结局），不走本类型——由包装层归一。
 */
@Serializable
data class LyricManualHitResponse(
    val code: Int,
    val hit: ManualLyricHit? = null,
    val data: ManualLyricHit? = null,
    // ── 平铺兜底位（hit 直接长在体顶层的第三级形态，字段与 ManualLyricHit 同名）──
    val lrc: String? = null,
    val plain: String? = null,
    val source: String? = null,
    val extId: String? = null,
    val synced: Boolean? = null,
) {
    /**
     * web `data.hit ?: data.data ?: data` 三级归一——`hit`/`data` 对象位缺席
     * 时以体顶层平铺字段组 hit（`synced` 缺省归 true 同 ManualLyricHit 口径）。
     * 平铺位全空时落成两槽皆空 hit——消费侧「无绑」判定口径不变。
     */
    val resolvedHit: ManualLyricHit?
        get() = hit ?: data ?: ManualLyricHit(
            lrc = lrc,
            plain = plain,
            source = source,
            extId = extId,
            synced = synced ?: true,
        )
}

/**
 * `POST /lyric/manual` 请求体：`id` 是本站轨道/词源键（形态集合由路由层
 * SONG_ID_RES 把关——netease 数字/file_/qq_/bv_/yt_/ext 词源 id，本地不预判
 * 防双源漂移）；`token` 是词源私有取词凭证（kugou accesskey，上限 200），
 * null 不进 body（explicitNulls=false）。
 */
@Serializable
data class LyricManualPickBody(
    val id: String,
    val extId: String,
    val token: String? = null,
)
