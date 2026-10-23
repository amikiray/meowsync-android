package io.github.aimkiray.meowsync.core.unlock

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockCandidate
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.model.UnlockManualPickBody
import io.github.aimkiray.meowsync.core.model.UnlockSource
import io.github.aimkiray.meowsync.core.model.UnlockSourceError
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.apiCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.json.Json

/**
 * §2.3 手选媒体源绑定仓库（`/unlock`——服务端 unlock-manual.js 契约）。
 *
 * 绑定本体在服务端（sqlite `song_unlock_manual`）：本仓只透传 + 发事件，
 * 无本地缓存/持久化——切服后旧绑定留在旧服务端，天然随 base 切换失效
 *（不挂 `clearSessionCaches` 链——无本地绑定镜像可清）。新设而不扩
 * `LyricsRepository`/`MusicRepository`：词载链/网易代理白名单与 `/unlock`
 * 自有端点面（限流桶/超时常量/错误分诊）三份正交，混居会共享同一份失败
 * 语义与缓存生命周期。四口与 `LyricsRepository` 手选词源系同型镜像
 *（候选池读口/绑定读口/pick/unbind 写口），分诊枚举改挂媒体源语义。
 */
class UnlockRepository(private val api: MeowSyncApi, private val json: Json) {

    /** 手选媒体源绑定变更事件（trackId）——仅在 pick/unbind 写成功时发射 */
    private val _bindingEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val bindingEvents: SharedFlow<String> = _bindingEvents

    // ── 读口 ──

    /**
     * `GET /unlock/candidates`：候选池 + 服务端回显实际用掉的检索词（「恢复
     * 默认」判定与预填以它为锚）。`errors`（单源故障部行 `{source,msg}`——
     * 键名恒为 msg）只在成功响应里原样透出；整体失败（网络/超时/非 200/
     * 双源全灭 502）归一 `null`——「整池挂」与「源败部行」两种结局须可分
     *（picker 败态重试 vs 横幅提示）。CE 照常外抛（取消语义不吞）。
     */
    suspend fun manualUnlockCandidates(trackId: String, keyword: String): UnlockCandidatePool? {
        val resp = runCatching {
            apiCall(json) { api.unlockCandidates(trackId, keyword) }
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            ?: return null
        if (resp.code != 200) return null
        return UnlockCandidatePool(
            keyword = resp.keyword ?: keyword,
            candidates = resp.candidates,
            errors = resp.errors,
        )
    }

    /**
     * `GET /unlock/manual` 归一读口（web `getManualUnlock` 同口径）：「没绑过」
     * 是常态结局不是错误——HTTP 404（传输层已归一 `ApiException`）与体
     * `code==404` 双查归 `null`；hit 的 `source`/`mediaId` 缺一或空白按未绑
     *（残行防御，web `!hit?.source || !hit?.mediaId` 同口径）；其余读故障
     *（含传输异常）同归 `null`——「读不到绑定」与「检索挂了」两种结局不混。
     * CE 照常外抛。
     */
    suspend fun manualUnlockBinding(trackId: String): UnlockManualHit? {
        val resp = runCatching {
            apiCall(json) { api.manualUnlock(trackId) }
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            ?: return null                    // HTTP 404（ApiException）与其余故障同归 null
        if (resp.code == 404) return null     // 体 code 404（契约漂移防御，web 读口同查）
        val hit = resp.takeIf { it.code == 200 }?.resolvedHit ?: return null
        // 残行按未绑——source/mediaId 缺一或空白不构成有效绑定指针
        if (hit.source.isNullOrBlank() || hit.mediaId.isNullOrBlank()) return null
        return hit
    }

    // ── 写口 ──

    /**
     * `POST /unlock/manual`：点名绑定（服务端先 `resolveById` 验流后落库指针
     * 行，`forgetSongUnlock` 清服务端解析簿）。成功（code 200）→
     * `Bound(resp.resolvedHit)` + `bindingEvents` 发射——hit 缺席（契约漂移）
     * 不挡收口（服务端态已变，按 Bound 收）。
     * 分诊：`ApiException` httpStatus/code 任一 404 → `MediaDead`（「该媒体源
     * 已失效或不可播」内联提示——唯 404 走内联留窗重挑）；任一 429 →
     * `RateLimited`（写桶 15/min 与 DELETE 共享，`retryAfterMs` 已在异常面
     * 透传——本三态枚举不带冷却窗槽，VM toast「请稍后再试」不消费）；
     * 其余 → `Failed(e.message)`；CE 外抛。失败不发射事件。
     */
    suspend fun pickManualUnlock(trackId: String, feed: UnlockPickFeed): UnlockWriteResult {
        val resp = try {
            apiCall(json) {
                api.bindManualUnlock(
                    UnlockManualPickBody(
                        id = trackId,
                        source = feed.source.wire,
                        mediaId = feed.mediaId,
                        title = feed.title,
                        owner = feed.owner,
                        durationSec = feed.durationSec,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return when {
                e is ApiException && (e.httpStatus == 404 || e.code == 404) ->
                    UnlockWriteResult.MediaDead
                e.isRateLimited() -> UnlockWriteResult.RateLimited
                else -> UnlockWriteResult.Failed(e.message)
            }
        }
        // 体 code 双查（契约漂移防御——传输层只对非 2xx 抛 ApiException，
        // 200 体裹非 200 码按同分诊表收口；契约里 POST 404/502 均走 HTTP 状态）
        if (resp.code != 200) {
            return when (resp.code) {
                404 -> UnlockWriteResult.MediaDead
                429 -> UnlockWriteResult.RateLimited
                else -> UnlockWriteResult.Failed("code=${resp.code}")
            }
        }
        _bindingEvents.tryEmit(trackId)
        return UnlockWriteResult.Bound(resp.resolvedHit)
    }

    /**
     * `DELETE /unlock/manual`：解绑恢复自动匹配链（服务端幂等 200——没绑过也
     * 达成「目标态=无绑定」）。成功 → `Cleared` + `bindingEvents` 发射；
     * 429 → `RateLimited`；其余（含 404——DELETE 无「源已失效」语义，`MediaDead`
     * 对本口不可达，防御归 Failed 同支）→ `Failed`；CE 外抛。失败不发射事件。
     */
    suspend fun unbindManualUnlock(trackId: String): UnlockWriteResult {
        val resp = try {
            apiCall(json) { api.unbindManualUnlock(trackId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return when {
                e.isRateLimited() -> UnlockWriteResult.RateLimited
                else -> UnlockWriteResult.Failed(e.message)
            }
        }
        if (resp.code != 200) {
            return if (resp.code == 429) {
                UnlockWriteResult.RateLimited
            } else {
                UnlockWriteResult.Failed("code=${resp.code}")
            }
        }
        _bindingEvents.tryEmit(trackId)
        return UnlockWriteResult.Cleared
    }

    /** httpStatus 与业务 code 任一 429 即写桶限流（`LyricsRepository` 同位 helper 同口径） */
    private fun Throwable.isRateLimited(): Boolean =
        this is ApiException && (httpStatus == 429 || code == 429)
}

/** 候选池读口出参：keyword=服务端回显实际用掉的词；errors=单源故障部行（原样透出） */
data class UnlockCandidatePool(
    val keyword: String,
    val candidates: List<UnlockCandidate>,
    val errors: List<UnlockSourceError>,
)

/** pick/unbind 共用喂料形（直绑不带 title/owner/durationSec 快照键——服务端存空串/null） */
data class UnlockPickFeed(
    val source: UnlockSource,
    val mediaId: String,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,
)

/** 写口三态分诊：Bound=绑定落库；Cleared=幂等解绑；MediaDead=源已失效（内联提示）；
 *  RateLimited=写桶限流（toast 稍后再试）；Failed=其余失败 */
sealed interface UnlockWriteResult {
    data class Bound(val hit: UnlockManualHit?) : UnlockWriteResult
    data object Cleared : UnlockWriteResult
    data object MediaDead : UnlockWriteResult
    data object RateLimited : UnlockWriteResult
    data class Failed(val message: String?) : UnlockWriteResult
}

/**
 * [canonical KWFORM] 检索词公式：`artists` 在场 → `name - artists.join(' / ')`，`artists` 空 → 裸 `name`——与服务端 `baseUnlockInfo` 同一公式源（不另写拼接、不引 AI 规整）；`artists` 取 `Track.ar` 真实艺人表，`artistsText` 的「未知艺术家」显示哨兵不得入词。
 *
 * 客户端首载恒显式传本词——服务端 keyword 在场即跳过 `song_detail` 兜底
 * 派生（零多一跳）；缺省时的服务端兜底只服务直调 API。
 */
internal fun unlockKeywordOf(track: Track): String {
    val artists = track.ar.mapNotNull { it.name }.filter { it.isNotBlank() }
    return if (artists.isNotEmpty()) "${track.name} - ${artists.joinToString(" / ")}" else track.name
}
