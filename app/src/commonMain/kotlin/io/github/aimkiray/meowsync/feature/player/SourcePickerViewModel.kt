package io.github.aimkiray.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockCandidate
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.model.UnlockSource
import io.github.aimkiray.meowsync.core.model.UnlockSourceError
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.unlock.UnlockPickFeed
import io.github.aimkiray.meowsync.core.unlock.UnlockRepository
import io.github.aimkiray.meowsync.core.unlock.UnlockWriteResult
import io.github.aimkiray.meowsync.core.unlock.unlockKeywordOf
import io.github.aimkiray.meowsync.core.util.isNeteaseManualUnlockableId
import io.github.aimkiray.meowsync.core.util.mediaLinkParse
import io.github.aimkiray.meowsync.core.util.proxiedCoverUrl
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * §4 换源（手选媒体源绑定）面板 VM——镜像 `LyricsViewModel` 的 picker 三态 +
 * notice 通道 + viewModelScope 命令面。**本 VM 是曲参数化**（`openPicker(track)`
 * 可绑任意曲，不限正播曲）；宿主屏各持实例（PlayerScreen/MiniPlayer/
 * QueueScreen 的 `koinViewModel()` 天然 per-entry）。
 *
 * 与词选面板的刻意偏差（§4.5/§12.3）：picker 绑定 `track0` 开屏曲快照——
 * 绑/解绑是曲级写不是播级写，队列 current 换了也不收面板（词选面板是
 * 正播曲专属才换曲清态）。
 *
 * 状态机：
 * - `Closed`：面板关（初态/dismiss/写成功归宿）；
 * - `Loading`：开屏在途——候选池与当前绑定并发取；
 * - `Ready`：落地态——`track0` 快照字段 + `query`（VM 持——重组/重启不丢，
 *   测试直读）+ `busy`（写在途防连点，UI 侧关窗闸也挂它）+ `refreshing`
 *  （改词重检在途——列保显降透不切 Loading）+ `pickError`（内联错留窗重挑）
 *   + `loadFailed`（整池挂——错误态 + 重试钮）。
 * 读口失败语义在 repo 侧已归一（候选整池挂→null、绑定读故障→null），
 * 不再单设 Error 态；写口失败按 `UnlockWriteResult` 分诊（404 内联、
 * 429/其余 notice toast）。
 */
class SourcePickerViewModel(
    private val unlock: UnlockRepository,
    private val resolver: StreamUrlResolver,
    private val controller: PlaybackController,
    private val serverUrlStore: ServerUrlProvider,
) : ViewModel() {

    sealed interface SourcePickerState {
        data object Closed : SourcePickerState
        data object Loading : SourcePickerState

        data class Ready(
            val trackId: String,
            val trackName: String,
            /** 展示行「曲名—艺人」副标（artistsText 哨兵在展示语境合法——禁的是哨兵进检索词） */
            val trackArtistsText: String,
            val trackDurationMs: Long,
            /** 检索框现值（VM 持——重启/重组不丢，测试直读） */
            val query: String,
            /** 默认口径锚（首载/「恢复默认」重检可用服务端回显校正） */
            val defaultKeyword: String,
            /** 上次实际提交口径（空态文案/幂等闸以它为锚） */
            val keyword: String,
            /** 上次口径是否手动词（幂等闸 + 恢复默认分支） */
            val manualFeed: Boolean,
            val candidates: List<UnlockCandidate>,
            /** 当前手选绑定（未绑/读故障 → null——「恢复自动匹配」钮随其隐显） */
            val bound: UnlockManualHit?,
            /** 单源故障部行 `{source,msg}`——横幅数据源（整池挂走 loadFailed 不在此） */
            val errors: List<UnlockSourceError>,
            /** pick/unbind 写在途——行/钮禁点 + 关窗闸 */
            val busy: Boolean,
            /** 改词重检在途——列保显降透 + 检索行菊花（不切 Loading） */
            val refreshing: Boolean,
            /** 内联错（404 媒体失效/直绑不识/未知源类型）——留窗重挑 */
            val pickError: String?,
            /** 整池失败（双灭 502/网络）——错误态 + 重试 */
            val loadFailed: String?,
        ) : SourcePickerState
    }

    private val _pickerState = MutableStateFlow<SourcePickerState>(SourcePickerState.Closed)
    val pickerState: StateFlow<SourcePickerState> = _pickerState.asStateFlow()

    /** 一次性提示（QueueViewModel.notice 同款收口）：pick/unbind 成败 toast */
    private val _notice = Channel<String>(Channel.BUFFERED)
    val notice: Flow<String> = _notice.receiveAsFlow()

    /** 开屏曲快照（web song0——绑定/解绑属主不随换曲漂，§4.5） */
    private var track0: Track? = null
    private var loadJob: Job? = null

    // ── §4.1 开屏装载 ──

    /**
     * 开换源面板：非网易云数值 id（`isNeteaseManualUnlockableId`）直接 return
     *（UI 菜单行同闸——本闸兜底直接调用）。重入整重置：`track0` 快照换绑、
     * `loadJob` 取消、`Loading` 重立——换曲重开/同曲重开候选池不跨曲挂载
     *（loading 期在途结果被「态仍 Loading 且 track0 未易」双闸丢弃）。
     */
    fun openPicker(track: Track) {
        if (!isNeteaseManualUnlockableId(track.id)) return
        track0 = track
        loadJob?.cancel()
        _pickerState.value = SourcePickerState.Loading
        loadJob = viewModelScope.launch {
            // [canonical KWFORM] 检索词公式：`artists` 在场 → `name - artists.join(' / ')`，`artists` 空 → 裸 `name`——与服务端 `baseUnlockInfo` 同一公式源（不另写拼接、不引 AI 规整）；`artists` 取 `Track.ar` 真实艺人表，`artistsText` 的「未知艺术家」显示哨兵不得入词。
            // 首载恒显式传派生词——服务端 keyword 在场即跳过 song_detail
            // 兜底派生（零多一跳）；缺省兜底只服务直调 API。
            val defaultKw = unlockKeywordOf(track)
            val (pool, bound) = coroutineScope {
                val cand = async { unlock.manualUnlockCandidates(track.id, defaultKw) }
                val bind = async { unlock.manualUnlockBinding(track.id) }
                cand.await() to bind.await()
            }
            // 落屏守卫：仅当态仍 Loading 且属主未易才写 Ready——竞关/换曲
            // 重开丢弃在途结果（loadJob?.cancel 之外的第二道闸——repo CE 外抛
            // 之外，空跳帧也要防）。读口两路失败各归一：pool==null →
            // loadFailed；binding==null → bound=null（「读不到绑定」与
            // 「检索挂了」两种结局不混）。
            _pickerState.update { st ->
                if (st is SourcePickerState.Loading && track0?.id == track.id) {
                    SourcePickerState.Ready(
                        trackId = track.id,
                        trackName = track.name,
                        trackArtistsText = track.artistsText,
                        trackDurationMs = track.durationMs,
                        query = defaultKw,
                        // manualFeed=false 口径的回显才回灌默认锚——服务端回显
                        // 实际用掉的词是「恢复默认」判定基准
                        defaultKeyword = pool?.keyword?.takeIf { it.isNotBlank() } ?: defaultKw,
                        keyword = pool?.keyword?.takeIf { it.isNotBlank() } ?: defaultKw,
                        manualFeed = false,
                        candidates = sortUnlockCandidates(
                            pool?.candidates ?: emptyList(),
                            track.durationMs,
                        ),
                        bound = bound,
                        errors = pool?.errors ?: emptyList(),
                        busy = false,
                        refreshing = false,
                        pickError = null,
                        loadFailed = if (pool == null) "媒体源检索失败" else null,
                    )
                } else {
                    st
                }
            }
        }
    }

    // ── §4.2 改词重检（web runSearch 逐字镜像）──

    fun updateQuery(text: String) {
        _pickerState.update { st ->
            (st as? SourcePickerState.Ready)?.copy(query = text) ?: st
        }
    }

    /**
     * 检索提交：空串不提交；`query == defaultKeyword` 走默认口径幂等闸
     *（loadFailed 失败态放行 = 重试通道）；其余手动词——同词幂等闸
     *（手动口径已提交过同词不重发）。`query` 不回写 `keyword`——输入框
     * 只在 mount/restore 时动（web 同口径）。
     */
    fun submitKeyword() {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        val kw = st.query.trim()
        if (kw.isEmpty()) return
        if (kw == st.defaultKeyword) {
            if (st.loadFailed == null && !st.manualFeed) return   // 默认口径幂等闸
            reload(keyword = st.defaultKeyword, manual = false)
        } else {
            if (st.loadFailed == null && st.manualFeed && st.keyword == kw) return
            reload(keyword = kw, manual = true)
        }
    }

    /** 失败态重试——复打最后一次实际提交口径（手动词失败重试仍打手动词不回落默认） */
    fun retry() {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        reload(keyword = st.keyword, manual = st.manualFeed)
    }

    /** 「恢复默认」：query 回灌默认锚 + 显式默认口径重检（不是沿用 lastFeed） */
    fun restoreDefault() {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        _pickerState.update { s ->
            (s as? SourcePickerState.Ready)?.copy(query = s.defaultKeyword) ?: s
        }
        reload(keyword = st.defaultKeyword, manual = false)
    }

    /**
     * 重检体：`loadJob?.cancel()` 后发新一发（在飞期换词再提交允许——abort
     * 前一发）；`refreshing=true` 候选列/bound 行保显降透不切 Loading。
     * 落地守卫同 openPicker：态仍 Ready 且 `track0` 未易才写。
     */
    private fun reload(keyword: String, manual: Boolean) {
        val track = track0 ?: return
        loadJob?.cancel()
        // keyword/manualFeed 在发弹沿记账（web lastFeed=feed 同点位——提交即
        // 「上次实际提交口径」）：`retry()` 复打依赖此口径——手动词失败重试
        // 仍打手动词不回落默认；成功落地再以服务端回显校正 keyword
        _pickerState.update { st ->
            (st as? SourcePickerState.Ready)?.copy(
                refreshing = true,
                pickError = null,
                keyword = keyword,
                manualFeed = manual,
            ) ?: st
        }
        loadJob = viewModelScope.launch {
            val pool = unlock.manualUnlockCandidates(track.id, keyword)
            _pickerState.update { st ->
                if (st is SourcePickerState.Ready &&
                    st.trackId == track.id &&
                    track0?.id == track.id
                ) {
                    if (pool != null) {
                        val echo = pool.keyword.takeIf { it.isNotBlank() }
                        st.copy(
                            candidates = sortUnlockCandidates(pool.candidates, st.trackDurationMs),
                            errors = pool.errors,
                            keyword = echo ?: keyword,
                            // manual=false 口径的回显一并校正默认锚
                            defaultKeyword = if (!manual) echo ?: st.defaultKeyword else st.defaultKeyword,
                            manualFeed = manual,
                            refreshing = false,
                            loadFailed = null,
                        )
                    } else {
                        st.copy(
                            candidates = emptyList(),
                            errors = emptyList(),
                            loadFailed = "媒体源检索失败",
                            refreshing = false,
                        )
                    }
                } else {
                    st
                }
            }
        }
    }

    // ── §4.3 写口（pick/bindDirect/unbind——共用 submitPick 分诊通道）──

    /**
     * 点名候选绑定：Ready+busy 闸 → 源枚举收窄（`UnlockSource.fromWire`——
     * 读侧 String 容忍新增源，写侧严枚举，未知源前置拦截 pickError）→
     * `durationSec` Double→Int 归一（`>0 && ≤7200` 双闸，zod `int()` 严校）。
     */
    fun pick(candidate: UnlockCandidate) {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        val mediaId = candidate.mediaId?.takeIf { it.isNotBlank() } ?: return
        val source = UnlockSource.fromWire(candidate.source)
        if (source == null) {
            _pickerState.update { s ->
                (s as? SourcePickerState.Ready)?.copy(pickError = "该媒体源类型不支持") ?: s
            }
            return
        }
        submitPick(
            UnlockPickFeed(
                source = source,
                mediaId = mediaId,
                title = candidate.title,
                owner = candidate.owner,
                durationSec = candidate.durationSec
                    ?.takeIf { it > 0 }
                    ?.roundToInt()
                    ?.takeIf { it <= 7200 },
            ),
        )
    }

    /**
     * 直绑：`mediaLinkParse(text)` 解出 `{source, mediaId}` 才喂 POST——
     * URL 串永不上行（服务端严校源私有 id）；解不出给内联提示。
     * 直绑不带 title/owner/durationSec 快照键（服务端存空串/null，
     * 读口 UI 回落显示 mediaId）。
     */
    fun bindDirect(text: String) {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        val ref = mediaLinkParse(text)
        if (ref == null) {
            _pickerState.update { s ->
                (s as? SourcePickerState.Ready)?.copy(pickError = "无法识别的链接或 ID") ?: s
            }
            return
        }
        submitPick(UnlockPickFeed(source = ref.source, mediaId = ref.mediaId))
    }

    /**
     * 解绑恢复自动匹配（服务端幂等——没绑过也达成目标态）。成功关面板 +
     * 重物化（媒体源面板语义是「恢复自动」终态——非词选面板的留窗续挑口径）。
     */
    fun unbind() {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        val track = track0 ?: return
        _pickerState.update { s ->
            (s as? SourcePickerState.Ready)?.copy(busy = true, pickError = null) ?: s
        }
        viewModelScope.launch {
            when (unlock.unbindManualUnlock(track.id)) {
                is UnlockWriteResult.Cleared -> {
                    if (!isOwner(track.id)) return@launch     // 竞关丢弃
                    _notice.trySend("已恢复自动匹配")
                    _pickerState.value = SourcePickerState.Closed
                    notifyManualChange(track.id)
                }
                is UnlockWriteResult.RateLimited -> {
                    if (!isOwner(track.id)) return@launch
                    _notice.trySend("请求过于频繁，请稍后再试")
                    updateReadyIfOwner(track.id) { it.copy(busy = false) }
                }
                // DELETE 无「源已失效」语义——MediaDead 对本口不可达；
                // Bound 同不可达——防御归 Failed 同支
                else -> {
                    if (!isOwner(track.id)) return@launch
                    _notice.trySend("操作失败，请稍后再试")
                    updateReadyIfOwner(track.id) { it.copy(busy = false) }
                }
            }
        }
    }

    /**
     * pick/bindDirect 共用写通道（对齐 web `submitPick`）：busy 置位 →
     * `POST /unlock/manual` → 分诊——Bound→notice+Closed+notifyManualChange
     *（§4.3 bullet 字序即实际序：notice 先置、`Closed` 次之、重物化链
     * 殿后——web `emit(applied)→emit(close)` 是事件先广播后收面板，KMP
     * 直调触发点等价物在 `Closed` 后置，差异是 §4.4「事件 vs 直调」决策
     * 的落形不是失序）；MediaDead→唯 404 走内联留窗重挑；RateLimited/
     * Failed→notice + 解除 busy。各分支落地时校验 `track0` 未易
     *（竞关丢弃）。
     */
    private fun submitPick(feed: UnlockPickFeed) {
        val track = track0 ?: return
        _pickerState.update { st ->
            (st as? SourcePickerState.Ready)?.copy(busy = true, pickError = null) ?: st
        }
        viewModelScope.launch {
            when (val res = unlock.pickManualUnlock(track.id, feed)) {
                is UnlockWriteResult.Bound -> {
                    if (!isOwner(track.id)) return@launch
                    _notice.trySend("已绑定 ${unlockSourceBadge(feed.source.wire)} 媒体源")
                    _pickerState.value = SourcePickerState.Closed
                    notifyManualChange(track.id)
                }
                is UnlockWriteResult.MediaDead -> {
                    if (!isOwner(track.id)) return@launch
                    updateReadyIfOwner(track.id) {
                        it.copy(busy = false, pickError = "该媒体源已失效或不可播")
                    }
                }
                is UnlockWriteResult.RateLimited -> {
                    if (!isOwner(track.id)) return@launch
                    _notice.trySend("请求过于频繁，请稍后再试")
                    updateReadyIfOwner(track.id) { it.copy(busy = false) }
                }
                is UnlockWriteResult.Failed -> {
                    if (!isOwner(track.id)) return@launch
                    _notice.trySend(res.message ?: "绑定媒体源失败，请稍后再试")
                    updateReadyIfOwner(track.id) { it.copy(busy = false) }
                }
                // Cleared 对 POST 不可达——防御同 Failed 支
                is UnlockWriteResult.Cleared -> {
                    if (!isOwner(track.id)) return@launch
                    _notice.trySend("绑定媒体源失败，请稍后再试")
                    updateReadyIfOwner(track.id) { it.copy(busy = false) }
                }
            }
        }
    }

    /** 写口落地属主闸：`track0` 未易（竞关/换曲重开丢弃在途结果） */
    private fun isOwner(trackId: String): Boolean = track0?.id == trackId

    private fun updateReadyIfOwner(
        trackId: String,
        transform: (SourcePickerState.Ready) -> SourcePickerState.Ready,
    ) {
        _pickerState.update { st ->
            if (st is SourcePickerState.Ready && st.trackId == trackId && isOwner(trackId)) {
                transform(st)
            } else {
                st
            }
        }
    }

    // ── §4.4/§4.5 关窗与绑定变更重解析 ──

    /**
     * 写成功触发链（web `notifyUnlockManualChange` 调用点等价物——KMP VM
     * 同时持有 repo 与 controller，写成功回调即触发点，不经
     * `bindingEvents` 中转；bindingEvents 留作域内专属通道给被动消费面）：
     * 逐出 `trackId|br|host` 全键 60s 正缓存 + 正播同曲保位保态重物化
     *（非正播同曲/未挂接由 QM/player 双闸 no-op——留下次激活自然消费）。
     */
    private suspend fun notifyManualChange(trackId: String) {
        resolver.invalidate(trackId)
        controller.refreshStreamFor(trackId)
    }

    /** 语义层无条件硬复位（UI 层对 sheet 的 onDismiss 另挂 `!busy` 关窗闸） */
    fun dismiss() {
        loadJob?.cancel()
        _pickerState.value = SourcePickerState.Closed
        track0 = null
    }

    /**
     * 候选封面过代理（Sheet 行用——§6.2 引 `vm.candidateCoverUrl(c.cover)`）：
     * 空串视为缺席；白名单图床经 `/img-proxy` 包装、i.ytimg/外部域按白名单
     * 规则直出——与曲封/`TrackCover` 同口径（本地占位回落由 `CoverImage` 承担）。
     */
    fun candidateCoverUrl(cover: String?): String? =
        cover?.takeIf { it.isNotBlank() }?.let { proxiedCoverUrl(it, serverUrlStore) }
}
