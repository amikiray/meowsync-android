package io.github.aimkiray.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockCandidate
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.model.UnlockResolveKind
import io.github.aimkiray.meowsync.core.model.UnlockSource
import io.github.aimkiray.meowsync.core.model.UnlockSourceError
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.unlock.UnlockPickFeed
import io.github.aimkiray.meowsync.core.unlock.UnlockRepository
import io.github.aimkiray.meowsync.core.unlock.UnlockWriteResult
import io.github.aimkiray.meowsync.core.unlock.unlockKeywordOf
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.core.util.isNeteaseManualUnlockableId
import io.github.aimkiray.meowsync.core.util.isUnlockManualTrackId
import io.github.aimkiray.meowsync.core.util.mediaLinkParse
import io.github.aimkiray.meowsync.core.util.proxiedCoverUrl
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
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
    // 直绑远端解析只读口（/unlock/resolve-media——D7 二级流；PlaylistViewModel
    // 等持裸 api 同口径，不经 repo 转发——UnlockRepository 只载写口四件）
    private val api: MeowSyncApi,
    private val appScope: kotlinx.coroutines.CoroutineScope? = null,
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
    /** 已成功落屏的候选词口径——在途 reload 被写口取消时回滚，避免幂等闸误吞重搜 */
    private var committedKeyword: String? = null
    private var committedManualFeed: Boolean = false
    /** 面板会话世代：dismiss/重开同曲递增，防旧会话迟到响应污染新会话 */
    private var sessionGen: Long = 0L

    // ── §4.1 开屏装载 ──

    /**
     * 开换源面板：不在服务端「换源收单集」（`isUnlockManualTrackId`——网易数值
     * + qq_/bv_/yt_ 自有源形，D5 闸换口）直接 return（UI 菜单行同闸——本闸兜底
     * 直接调用）。重入整重置：`track0` 快照换绑、`loadJob` 取消、`Loading`
     * 重立——换曲重开/同曲重开候选池不跨曲挂载（loading 期在途结果被
     * 「态仍 Loading 且世代/属主未易」双闸丢弃）。
     */
    fun openPicker(track: Track) {
        if (!isUnlockManualTrackId(track.id)) return
        val gen = ++sessionGen
        track0 = track
        loadJob?.cancel()
        committedKeyword = null
        committedManualFeed = false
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
            // 落屏守卫：仅当态仍 Loading 且属主/世代未易才写 Ready
            val resolvedKw = pool?.keyword?.takeIf { it.isNotBlank() } ?: defaultKw
            if (pool != null && isOwner(track.id, gen)) {
                committedKeyword = resolvedKw
                committedManualFeed = false
            }
            _pickerState.update { st ->
                if (st is SourcePickerState.Loading && isOwner(track.id, gen)) {
                    SourcePickerState.Ready(
                        trackId = track.id,
                        trackName = track.name,
                        trackArtistsText = track.artistsText,
                        trackDurationMs = track.durationMs,
                        query = defaultKw,
                        // manualFeed=false 口径的回显才回灌默认锚——服务端回显
                        // 实际用掉的词是「恢复默认」判定基准
                        defaultKeyword = resolvedKw,
                        keyword = resolvedKw,
                        manualFeed = false,
                        // C1 落地过滤：空白 mediaId 行不可绑不渲染（契约内服务端
                        // 恒发 mediaId，空白=契约漂移——渲染出来必死点）
                        candidates = sortUnlockCandidates(
                            (pool?.candidates ?: emptyList()).filter { !it.mediaId.isNullOrBlank() },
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
        val gen = sessionGen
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
                    isOwner(track.id, gen)
                ) {
                    if (pool != null) {
                        val echo = pool.keyword.takeIf { it.isNotBlank() }
                        val resolved = echo ?: keyword
                        committedKeyword = resolved
                        committedManualFeed = manual
                        st.copy(
                            // C1 落地过滤同 openPicker——空白 mediaId 行不渲染
                            candidates = sortUnlockCandidates(
                                pool.candidates.filter { !it.mediaId.isNullOrBlank() },
                                st.trackDurationMs,
                            ),
                            errors = pool.errors,
                            keyword = resolved,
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
     * 点名候选绑定：Ready+busy 闸 → 空白 `mediaId` 内联 pickError（C1——
     * 落地过滤之外的防御支，行可点即须反馈不静默）→ 源枚举收窄
     *（`UnlockSource.fromWire`——读侧 String 容忍新增源，写侧严枚举，未知
     * 源前置拦截 pickError）→ `durationSec` Double→Int 归一（舍入后
     * `1..7200` 域闸，C2——(0,0.5) 舍入出 0 不挂键：zod `positive()` 拒 0，
     * 发出去注定 400）。
     */
    fun pick(candidate: UnlockCandidate) {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        val mediaId = candidate.mediaId?.takeIf { it.isNotBlank() }
        if (mediaId == null) {
            _pickerState.update { s ->
                (s as? SourcePickerState.Ready)?.copy(pickError = "该媒体源信息缺失") ?: s
            }
            return
        }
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
                    ?.roundToInt()
                    ?.takeIf { it in 1..7200 },
            ),
        )
    }

    /**
     * 直绑：本地纯正则零出站先解（`mediaLinkParse` 命中 BV/YT 形态→同一条
     * POST，URL 串永不上行）；本地 miss 的 B 站形态（`isBiliDirectBindInput`
     * ——av 号/b23·bili2233 短链/包裹分享文本）交 `GET /unlock/resolve-media`
     * 远端归一成净形 mediaId+展示快照再走同一 POST（D7 二级流，web
     * `resolveAndBind` 同构）；谓词不收的输入照旧内联提示零出站。
     * 本地直绑不带 title/owner/durationSec 快照键（服务端存空串/null，
     * 读口 UI 回落显示 mediaId）；远端解析回包快照原样透传。
     */
    fun bindDirect(text: String) {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        val input = text.trim()
        if (input.isEmpty()) return
        val ref = mediaLinkParse(input)
        if (ref != null) {
            submitPick(UnlockPickFeed(source = ref.source, mediaId = ref.mediaId))
            return
        }
        if (isBiliDirectBindInput(input)) {
            resolveAndBind(input)
            return
        }
        _pickerState.update { s ->
            (s as? SourcePickerState.Ready)?.copy(pickError = "无法识别的链接或 ID") ?: s
        }
    }

    /**
     * 直绑远端支（web `resolveAndBind` 同构）：resolve+提交视作一次绑定——
     * busy 闸全包（resolve 端级预算 30s 的静默期关窗/输入/按钮全熄，UI 层
     * `!busy` 关窗闸同律）；只读 GET 出净形 mediaId，URL 串永不进写口。
     * 回包 mediaId+快照原样喂 [submitPick]（degraded 回包快照键缺席可容忍——
     * POST schema 三键 optional，resolveById 再验存在性）；失败按服务端
     * kind/message 分诊出内联文案（kind 不过 ApiException 边界——服务端
     * message 即按 kind 定死的分诊文案，原样透传），429 走 notice 同写口
     * 口径；窗已拆/属主已易时产物不喂 POST（web aborted 判同口径）。
     */
    private fun enterWriteBusy() {
        val wasLoading = loadJob?.isActive == true
        loadJob?.cancel()
        val prevKw = committedKeyword
        val prevManual = committedManualFeed
        _pickerState.update { st ->
            if (st is SourcePickerState.Ready) {
                val rollback = wasLoading && st.loadFailed == null && prevKw != null
                st.copy(
                    busy = true,
                    refreshing = false,
                    pickError = null,
                    keyword = if (rollback) prevKw else st.keyword,
                    manualFeed = if (rollback) prevManual else st.manualFeed,
                )
            } else {
                st
            }
        }
    }

    private fun resolveAndBind(input: String) {
        val track = track0 ?: return
        val gen = sessionGen
        enterWriteBusy()
        viewModelScope.launch {
            val resp = try {
                apiCall(JsonUtil.json) { api.unlockResolveMedia(input) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 429 → notice（读桶限流同写口 toast 口径）；其余异常内联——
                // ApiException.message 载服务端分诊文案（kind 各自定死），
                // 网络/超时等无文案异常给通用兜底，均不谎报「无法识别」。
                // 失败支无服务端落账——notice/内联同为属主效果随闸丢弃（与
                // submitPick 失败分支同口径，竞关不再场外弹 toast）
                if (e is ApiException && (e.httpStatus == 429 || e.code == 429)) {
                    if (isOwner(track.id, gen)) _notice.trySend("请求过于频繁，请稍后再试")
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false) }
                } else {
                    val msg = (e as? ApiException)?.message?.takeIf { it.isNotBlank() }
                        ?: "解析失败，请重试"
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false, pickError = msg) }
                }
                return@launch
            }
            val mediaId = resp.mediaId?.takeIf { it.isNotBlank() }
            when {
                resp.code == 200 && mediaId != null -> {
                    // 解析落地时窗已拆/属主已易——产物不喂 POST（web signal
                    // aborted 判同口径；POST 未发即无曲级副作用可兑现）
                    if (!isOwner(track.id, gen)) return@launch
                    submitPick(
                        UnlockPickFeed(
                            // 契约恒 bilibili——漂移源形仍走严枚举兜底（web 同 `|| 'bilibili'`）
                            source = UnlockSource.fromWire(resp.source) ?: UnlockSource.BILIBILI,
                            mediaId = mediaId,
                            title = resp.title,
                            owner = resp.owner,
                            durationSec = resp.durationSec?.takeIf { it in 1..7200 },
                        ),
                    )
                }
                // 契约漂移 fail-fast：200 回包缺 mediaId 时照常 POST 只换回
                // 400 通用提示——按解析失败内联留窗，不发空 mediaId（web 同判）
                resp.code == 200 -> updateReadyIfOwner(track.id, gen) {
                    it.copy(busy = false, pickError = "解析结果异常，请重试")
                }
                resp.code == 429 -> {
                    if (isOwner(track.id, gen)) _notice.trySend("请求过于频繁，请稍后再试")
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false) }
                }
                // 200 体裹业务错误（契约漂移防御）：kind 表优先、message 兜底
                else -> updateReadyIfOwner(track.id, gen) {
                    it.copy(
                        busy = false,
                        pickError = resolveKindMessage(resp.kind)
                            ?: resp.message?.takeIf { m -> m.isNotBlank() }
                            ?: "解析失败，请重试",
                    )
                }
            }
        }
    }

    /**
     * 远端解析收单谓词——服务端 `isBiliDirectBindInput`（predicates.js L185-191）
     * 逐字镜像，比顶栏 `isBilibiliInput` 更紧：qq 系前置排除（'qq:av1' 不误送）；
     * av 只收裸锚形 `^av\d+$`（'example.com/av123' 非 B 站语境不误送——错绑比
     * 拒绑代价大）；域支带边界类防 'notbilibili.com'/'xb23.tv' 误捕；裸 BVID
     * 支收入（本流程内不可达——`mediaLinkParse` 文本内捕先行拦截，保留为与
     * 服务端谓词同集完备性）。
     */
    private fun isBiliDirectBindInput(s: String): Boolean {
        if (s.isEmpty()) return false
        if (RESOLVE_MEDIA_QQ_RE.containsMatchIn(s)) return false
        return RESOLVE_MEDIA_BVID_RE.matches(s) || RESOLVE_MEDIA_AV_RE.matches(s) ||
            RESOLVE_MEDIA_SHORT_RE.containsMatchIn(s) || RESOLVE_MEDIA_DOMAIN_RE.containsMatchIn(s)
    }

    /**
     * 解绑回落原链（服务端幂等——没绑过也达成目标态）：数值曲恢复自动匹配、
     * 外源曲恢复自有源（CTO-2 文案分岔）。成功关面板 + 重物化（媒体源面板
     * 语义是「恢复自动」终态——非词选面板的留窗续挑口径）。
     */
    fun unbind() {
        val st = _pickerState.value as? SourcePickerState.Ready ?: return
        if (st.busy) return
        val track = track0 ?: return
        val gen = sessionGen
        enterWriteBusy()
        viewModelScope.launch {
            when (unlock.unbindManualUnlock(track.id)) {
                is UnlockWriteResult.Cleared -> {
                    // C4：UI 效果（notice/Closed）仍闸内——竞关丢弃合理；
                    // 曲级副作用 notifyManualChange 出闸——服务端已落账的
                    // 解绑必须兑现换源，不论面板归属（Bound 支同构）
                    if (isOwner(track.id, gen)) {
                        // CTO-2：数值网易 id 解绑回落自动匹配链；qq_/bv_/yt_
                        // 外源曲回落自有源腿——无「自动匹配」可恢复，文案不
                        // 谎报回落面（web clearManual 的 isExtTrack 分岔同义）
                        _notice.trySend(
                            if (isExtManualTrack(track.id)) "已解除手动绑定" else "已恢复自动匹配",
                        )
                        _pickerState.value = SourcePickerState.Closed
                    }
                    notifyManualChangeAsync(track.id)
                }
                is UnlockWriteResult.RateLimited -> {
                    if (!isOwner(track.id, gen)) return@launch
                    _notice.trySend("请求过于频繁，请稍后再试")
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false) }
                }
                // DELETE 无「源已失效」语义——MediaDead 对本口不可达；
                // Bound 同不可达——防御归 Failed 同支
                else -> {
                    if (!isOwner(track.id, gen)) return@launch
                    _notice.trySend("操作失败，请稍后再试")
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false) }
                }
            }
        }
    }

    /**
     * pick/bindDirect/resolveAndBind 共用写通道（对齐 web `submitPick`）：
     * busy 置位 → `POST /unlock/manual` → 分诊——Bound→属主闸内 notice+
     * Closed，闸外 notifyManualChange（C4——重物化链是曲级事实不是面板
     * 效果，写已上服务端必须兑现，dismiss 竞窗内不可弃）；MediaDead→唯
     * 404 走内联留窗重挑；RateLimited/Failed→notice + 解除 busy。各分支
     * 落地时校验 `track0` 与会话世代未易（竞关/重开丢弃面板效果）。
     */
    private fun submitPick(feed: UnlockPickFeed) {
        val track = track0 ?: return
        val gen = sessionGen
        enterWriteBusy()
        viewModelScope.launch {
            when (val res = unlock.pickManualUnlock(track.id, feed)) {
                is UnlockWriteResult.Bound -> {
                    // C4：UI 效果仍闸内（notice/Closed 是面板属主效果，竞关
                    // 丢弃合理）；曲级副作用 notifyManualChange 出闸——服务端
                    // 已落账的绑定必须兑现换源，不论面板归属。失败支（MediaDead/
                    // RateLimited/Failed/防御支）无绑定变更不需要 notify，闸内原样
                    if (isOwner(track.id, gen)) {
                        _notice.trySend("已绑定 ${unlockSourceBadge(feed.source.wire)} 媒体源")
                        _pickerState.value = SourcePickerState.Closed
                    }
                    notifyManualChangeAsync(track.id)
                }
                is UnlockWriteResult.MediaDead -> {
                    if (!isOwner(track.id, gen)) return@launch
                    updateReadyIfOwner(track.id, gen) {
                        it.copy(busy = false, pickError = "该媒体源已失效或不可播")
                    }
                }
                is UnlockWriteResult.RateLimited -> {
                    if (!isOwner(track.id, gen)) return@launch
                    _notice.trySend("请求过于频繁，请稍后再试")
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false) }
                }
                is UnlockWriteResult.Failed -> {
                    if (!isOwner(track.id, gen)) return@launch
                    _notice.trySend(res.message ?: "绑定媒体源失败，请稍后再试")
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false) }
                }
                // Cleared 对 POST 不可达——防御同 Failed 支
                is UnlockWriteResult.Cleared -> {
                    if (!isOwner(track.id, gen)) return@launch
                    _notice.trySend("绑定媒体源失败，请稍后再试")
                    updateReadyIfOwner(track.id, gen) { it.copy(busy = false) }
                }
            }
        }
    }

    /** 写口落地属主闸：`track0` 与会话世代均未易（竞关/同曲重开丢弃在途结果） */
    private fun isOwner(trackId: String, gen: Long): Boolean =
        sessionGen == gen && track0?.id == trackId

    /** qq_/bv_/yt_ 外源轨道形：在换源收单集内且非网易数值形（unbind 文案分岔用） */
    private fun isExtManualTrack(id: String): Boolean =
        isUnlockManualTrackId(id) && !isNeteaseManualUnlockableId(id)

    private fun updateReadyIfOwner(
        trackId: String,
        gen: Long,
        transform: (SourcePickerState.Ready) -> SourcePickerState.Ready,
    ) {
        _pickerState.update { st ->
            if (st is SourcePickerState.Ready && st.trackId == trackId && isOwner(trackId, gen)) {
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
    private fun notifyManualChangeAsync(trackId: String) {
        val scope = appScope
        if (scope != null) {
            scope.launch { notifyManualChange(trackId) }
        } else {
            viewModelScope.launch { notifyManualChange(trackId) }
        }
    }

    private suspend fun notifyManualChange(trackId: String) {
        resolver.invalidate(trackId)
        controller.refreshStreamFor(trackId)
    }

    /** 语义层无条件硬复位（UI 层对 sheet 的 onDismiss 另挂 `!busy` 关窗闸） */
    fun dismiss() {
        sessionGen++
        loadJob?.cancel()
        committedKeyword = null
        committedManualFeed = false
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

// ── D7 直绑远端解析：isBiliDirectBindInput 谓词与 kind 分诊文案表 ──
//（服务端 predicates.js L185-191 / unlock-manual.js:206-312 逐字镜像锚）

/** 服务端 `^https?://[^/]*qq\.com | ^qqmusic:// | ^qq:` 三支合一（各支均锚定头） */
private val RESOLVE_MEDIA_QQ_RE =
    Regex("^https?://[^/]*qq\\.com|^qqmusic://|^qq:", RegexOption.IGNORE_CASE)

/** 服务端 BVID_RE 同形（/^BV1[0-9A-Za-z]{9}$/i） */
private val RESOLVE_MEDIA_BVID_RE = Regex("^BV1[0-9A-Za-z]{9}$", RegexOption.IGNORE_CASE)

/** 服务端 `/^av\d+$/i` 同形——只收裸锚形 */
private val RESOLVE_MEDIA_AV_RE = Regex("^av\\d+$", RegexOption.IGNORE_CASE)

/** 服务端 `/(?:^|[^a-zA-Z0-9-])(?:b23\.tv|bili2233\.cn)\//i` 同形——短链域支带边界类 */
private val RESOLVE_MEDIA_SHORT_RE =
    Regex("(?:^|[^a-zA-Z0-9-])(?:b23\\.tv|bili2233\\.cn)/", RegexOption.IGNORE_CASE)

/** 服务端 `/(?:^|[^a-zA-Z0-9-])bilibili\.com\//i` 同形 */
private val RESOLVE_MEDIA_DOMAIN_RE =
    Regex("(?:^|[^a-zA-Z0-9-])bilibili\\.com/", RegexOption.IGNORE_CASE)

/**
 * 远端解析 kind → 内联文案表（web `RESOLVE_KIND_MSG` 逐字镜像）。消费面：
 * HTTP 200 裹业务错误体的契约漂移防御支——HTTP 层错误走 ApiException 时
 * kind 不过边界（ApiErrorBody 只载 code/message），服务端 message 即按
 * kind 定死的文案原样透传，两路归宿同一语义。
 */
private fun resolveKindMessage(kind: String?): String? = when (UnlockResolveKind.fromWire(kind)) {
    UnlockResolveKind.INVALID -> "无法识别的链接或 ID"
    UnlockResolveKind.FAVLIST -> "这是收藏夹链接，请到顶部搜索框粘贴导入"
    UnlockResolveKind.LIVE -> "直播间链接不支持绑定媒体源"
    UnlockResolveKind.BANGUMI -> "番剧链接不支持绑定媒体源"
    UnlockResolveKind.OTHER -> "链接指向的内容不支持绑定为媒体源"
    UnlockResolveKind.UNRESOLVED -> "无法解析该链接（短链失效或内容不可读）"
    UnlockResolveKind.GONE -> "该视频不存在或已失效"
    null -> null
}
