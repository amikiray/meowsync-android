# spec：歌曲音源换源（手动媒体源绑定）—— KMP 客户端实现规格

> 目标仓库：`/Users/meow/Code/meowsync-android`（Kotlin Multiplatform：androidMain + iosMain + commonMain/commonTest）。
> 契约依据（已逐字段核实，非转述）：
> - 服务端提交 `2097546`（`src/server/routes/unlock-manual.js`、`src/server/repositories/unlockManual.js`、`src/shared/contracts.js` `unlockManualPickBody`、`src/shared/predicates.js`、`src/server/services/netease-api.js` `buildUnlockInfo`/`baseUnlockInfo`/`forgetSongUnlock`）。
> - Web UI 提交 `93d8612`（`src/components/SourcePicker.vue`、`src/components/WatchView.vue`、`src/composables/usePlayer.js` `notifyUnlockManualChange`/`onUnlockManualChange`、`src/api/music.js` `getUnlockCandidates`/`getManualUnlock`/`pickManualUnlock`/`clearManualUnlock`、`src/lib/url.js`/`src/shared/predicates.js` 链接解析）。
>
> 本稿自足：实现者无需再读服务端/web 仓，亦无需读其他候选稿。所有外部事实只以本文件引用的提交为锚。

---

## 0. 功能目标与总览

网易云数值曲的自动解锁链（服务端 `song_url` → pyncmd → 自动搜索 provider）可能错配翻唱/剪辑。「换源」让用户从 YouTube/Bilibili 候选池手动点名一条媒体源绑定到该曲：

- **绑定消费完全在服务端**：`POST /unlock/manual` 落库一条指针行（`source` + `mediaId` + 展示快照），下次 `song_url` 解析在 pyncmd 之后、自动搜索之前命中该行。客户端**不**保存绑定、**不**拼媒体 URL。
- **客户端职责**：候选池拉取与展示、关键词派生/编辑、直绑链接解析（纯本地正则）、绑定读口展示、写口（绑/解绑）、写成功后的**当前曲保位保态重取址**（清 60s 解析正缓存 + 平台媒体项重物化）。
- **自动回退保留**：绑定行失效（媒体下架）时服务端解析自动落回自动搜索链，绑定仍保留——客户端不删行。
- **下载/歌词不动**：下载经同一 `StreamUrlResolver`/`song_url` 解析链，绑定自然生效；已下载文件不变；歌词链路完全无关。

与 `LyricPickerSheet`/`LyricsViewModel`/`LyricsRepository` 属同构特征（「级联是系统判官，错配时用户是终审」），本 spec 逐组件给出镜像关系与偏差理由。

---

## 1. 服务端契约（已核实）

### 1.1 `GET /unlock/candidates?id=<数字>&keyword=<可选>`

- 限流：`unlock-cand` 桶 **20/min**；`id` 不满足 `NETEASE_ID_BOUNDED_RE` → **400**。
- 服务端对 `id` 做 `normSongId`（`String(Number(id))`）——`'000123'` 归一为 `'123'`（落库/消费键一致）。
- `keyword` 缺省/空白时服务端走 `song_detail + baseUnlockInfo` 兜底派生，并**回显实际用掉的词**；显式传词则跳过 `song_detail`（零多一跳）。
- 成功 **200**：`{code:200, keyword, candidates:[…], errors?:[…]}`。
  - `keyword`：回显实际用掉的词——「恢复默认」判定与预填以它为锚。
  - `candidates[]` 字段：`source`（`"youtube"`|`"bilibili"`）、`mediaId`（源内 id：yt=videoId 11 位、bili=bvid）、`title`、`owner`、`durationSec`（秒，可 null）、`cover`（https 绝对形，可空串）、可选 `publishedTimeText`、可选 `channelId`。
  - `candidates` 为**源组序**（youtube 块 → bilibili 块）；时长贴近排序是客户端展示职责（服务端不收 duration 参）。
  - `errors[]`：`{source, msg}`——**键名是 `msg` 不是 `message`**；仅单源失败时在场。
- 单源失败：`errors` 下发 + 他源照常（故障隔离）；双源全灭 → **HTTP 502** `{code:502}`。
- 请求中断（aborted）→ 499 空体。

### 1.2 `GET /unlock/manual?id=<数字>`

- 限流：`unlock-manual` 桶 **30/min**；id 非法 → 400。
- 命中：**200** `{code:200, hit:{source, mediaId, title, owner, durationSec, updatedAt}}`。
  - `updatedAt` = SQLite `CURRENT_TIMESTAMP` 串；`title`/`owner` 服务端以空串落库（可能为 `""`）；`durationSec` 为整数或 null。
- 未绑：**HTTP 404** `{code:404, message:"未绑定手选媒体源"}`——「没绑过」是常态结局不是错误。

### 1.3 `POST /unlock/manual`

- 保护写：`csrfOriginOk`（**Origin 缺席放行**——非浏览器客户端天然不带 Origin，`Sec-Fetch-Site: cross-site` 才拒；KMP 客户端零额外动作）；`unlock-manual:write` 桶 **15/min**（POST/DELETE 共享）；部署 `DOWNLOAD_TOKEN` 时要求 `x-download-token`。
- Body（zod `unlockManualPickBody`）：`{id, source: "youtube"|"bilibili", mediaId: string, title?≤300, owner?≤200, durationSec?: int>0 ≤7200}`。`id` 收 string|number；`mediaId` 服务端严校 `YT_ID_RE`/`BVID_RE`——**服务端永不接 URL**，链接解析纯客户端职责。
- **先验证后落库**：`provider.resolveById(mediaId, {purpose:'playback', signal: 30s 子预算 ∪ 请求 signal})` 真取流；`!proof?.url` → **404** `{code:404, message:"该媒体源已失效或不可播"}`。
- `authRejected`（风控/会员墙凭据级证据）→ **502** `源站凭据被拒（风控）`；其余验证异常 → **502** `媒体源验证失败`。
- 成功：只存指针/展示快照（签名链不落库）→ `forgetSongUnlock(id)` 清 60s unlockCache/verdict 簿/死候选记忆 → **200** `{code:200, hit}`（权威行含 updatedAt）。
- 目的语义：`purpose=playback` 验证足以覆盖 download（同一 mediaId 仅选档偏好不同）。

### 1.4 `DELETE /unlock/manual?id=<数字>`

- CSRF + 共享写桶 15/min；id 非法 → 400。
- **幂等 200** `{code:200}`——没绑过也达成「目标态=无绑定」；成功后 `forgetSongUnlock(id)`。

### 1.5 路径登记

- 服务端 `/unlock` 已登记 `api-path.js PREFIXES`（API 语义/SPA 404）与 `protected-write.js PROTECTED_WRITE_PREFIXES`（写闸）。客户端只需在 `PROTECTED_SEGMENTS` 加 `"unlock"` 段即对齐写保护。

---

## 2. Kotlin 网络层

### 2.1 模型——新文件 `core/model/Unlock.kt`

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/model/Unlock.kt`。复用 `OkResponse`（`DELETE` 出参）。`explicitNulls=false` 的全局 Json 配置下，`title`/`owner`/`durationSec` 为 null 不进 body。

```kotlin
@Serializable
data class UnlockCandidatesResponse(
    val code: Int,
    val keyword: String? = null,
    val candidates: List<UnlockCandidate> = emptyList(),
    val errors: List<UnlockSourceError> = emptyList(),
)

@Serializable
data class UnlockCandidate(
    val source: String? = null,      // "youtube"|"bilibili"——松 String 与 LyricCandidate.source 同口径（契约漂移容忍）
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Double? = null, // Double 容忍上游小数秒；POST 回传前归一 Int（§4.3 摘出）
    val cover: String? = null,       // 空串视为缺席（展示层 takeIf{isNotBlank}）
    val publishedTimeText: String? = null,
    val channelId: String? = null,
)

@Serializable
data class UnlockSourceError(
    val source: String? = null,
    val msg: String? = null,          // 服务端键名恒为 msg
)

@Serializable
data class UnlockManualHit(
    val source: String? = null,
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,
    val updatedAt: String? = null,
)

/** 三级形态兼容（与 LyricManualHitResponse 同型防御）：hit 块 / data 块 / 体顶层平铺 */
@Serializable
data class UnlockManualHitResponse(
    val code: Int,
    val hit: UnlockManualHit? = null,
    val data: UnlockManualHit? = null,
    // 平铺兜底位
    val source: String? = null,
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,
    val updatedAt: String? = null,
) {
    val resolvedHit: UnlockManualHit?
        get() = hit ?: data ?: UnlockManualHit(
            source = source, mediaId = mediaId, title = title,
            owner = owner, durationSec = durationSec, updatedAt = updatedAt,
        ).takeIf { it.source != null || it.mediaId != null }
}

@Serializable
data class UnlockManualPickBody(
    val id: String,
    val source: String,               // "youtube"|"bilibili"（UnlockSource.wire 填——见 §3.3）
    val mediaId: String,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,     // zod 要求 int>0 ≤7200；源为 Double 时调用侧 roundToInt
)

/** 媒体源枚举（wire 值恒定小写；POST body 与解析产物用，读侧字段仍用 String 容忍新增源） */
enum class UnlockSource(val wire: String) {
    YOUTUBE("youtube"), BILIBILI("bilibili");
    companion object { fun fromWire(s: String?): UnlockSource? = entries.firstOrNull { it.wire == s } }
}
```

### 2.2 `MeowSyncApi`（commonMain 接口）+ `KtorMeowSyncApi`

在 `MeowSyncApi.kt` 加四方法（命名镜像 lyric 系）：

```kotlin
suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse
suspend fun manualUnlock(id: String): UnlockManualHitResponse
suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse
suspend fun unbindManualUnlock(id: String): OkResponse
```

`KtorMeowSyncApi.kt` 实现（与 lyric 三件套逐字同构，`placeholder`/`jsonBody`/`body()` 既存助手）：

```kotlin
override suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse =
    client.get(placeholder("/unlock/candidates")) {
        parameter("id", id)
        // keyword 恒显式传（非空时）——服务端在场即跳过 song_detail 兜底派生零多跳
        keyword?.takeIf { it.isNotBlank() }?.let { parameter("keyword", it) }
    }.body()

override suspend fun manualUnlock(id: String): UnlockManualHitResponse =
    client.get(placeholder("/unlock/manual")) { parameter("id", id) }.body()

override suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse =
    client.post(placeholder("/unlock/manual")) { jsonBody(body) }.body()

override suspend fun unbindManualUnlock(id: String): OkResponse =
    client.delete(placeholder("/unlock/manual")) { parameter("id", id) }.body()
```

非 2xx → 传输层响应插件就地抛 `ApiException{code,message,httpStatus,retryAfterMs}`（`apiCall` 包装已归一，见 `ApiException.kt`）；`Retry-After` 秒→ms 已换算保留——429 消费面可读出冷却窗。

### 2.3 `UnlockRepository`——新文件 `core/unlock/UnlockRepository.kt`

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/unlock/UnlockRepository.kt`。

**新设而非扩 `LyricsRepository`/`MusicRepository`，理由**：
- 域不同：`LyricsRepository` 是词载链（bundle/ownerKey/UGC rematch/AI 译文），`MusicRepository` 是 neteaseApi 动态代理白名单封装；媒体源绑定是 `/unlock` 自有端点面，限流桶/超时常量/错误分诊都不同。塞进去会让三份正交职责共享同一份失败语义与缓存生命周期。
- 无本地缓存/持久化：绑定本体在服务端（sqlite `song_unlock_manual`），本仓只透传 + 发事件；单例即够，不挂 `clearSessionCaches` 链（无本地绑定镜像可清——切服后旧绑定留在旧服务端，天然随 base 切换失效）。

```kotlin
class UnlockRepository(private val api: MeowSyncApi, private val json: Json) {

    /** 手选媒体源绑定变更事件（trackId）——仅在 pick/unbind 写成功时发射 */
    private val _bindingEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val bindingEvents: SharedFlow<String> = _bindingEvents

    // ── 读口 ──
    suspend fun manualUnlockCandidates(trackId: String, keyword: String): UnlockCandidatePool?
    suspend fun manualUnlockBinding(trackId: String): UnlockManualHit?

    // ── 写口 ──
    suspend fun pickManualUnlock(trackId: String, feed: UnlockPickFeed): UnlockWriteResult
    suspend fun unbindManualUnlock(trackId: String): UnlockWriteResult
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
```

方法语义（逐条对应 `LyricsRepository` 同位方法的既有口径）：

| 方法 | 语义 |
|---|---|
| `manualUnlockCandidates` | `apiCall(json){api.unlockCandidates(id, keyword)}`；`code==200` → `UnlockCandidatePool(keyword ?: keyword参数, candidates, errors)`。**整体失败（网络/超时/非 200/502 双灭）→ `null`**——「整池挂」与「源败部行」须可分（`errors` 只在成功响应里透出）；CE 外抛 |
| `manualUnlockBinding` | `apiCall{api.manualUnlock(id)}`；HTTP 404 / 体 `code==404` → `null`（未绑常态）；`hit` 的 `source`/`mediaId` 缺一或空白 → `null`（残行按未绑，web `!hit?.source \|\| !hit?.mediaId` 同口径）；其余错误（含传输异常）→ `null`；CE 外抛 |
| `pickManualUnlock` | `apiCall{api.bindManualUnlock(body)}`：`code==200` → `Bound(resp.resolvedHit)` + `_bindingEvents.tryEmit(trackId)`；`ApiException` `httpStatus==404 \|\| code==404` → `MediaDead`；`==429` → `RateLimited`；其余 → `Failed(e.message)`；CE 外抛。`hit` 缺席不挡收口（服务端态已变，按 Bound 收） |
| `unbindManualUnlock` | `apiCall{api.unbindManualUnlock(id)}`：`code==200` → `Cleared` + emit；429 → `RateLimited`；其余 → `Failed`；CE 外抛 |

`bindingEvents` 通道决策：**新设于 `UnlockRepository`，不复用 `LyricsRepository.bindingEvents`**——两者语义域不同（词源绑定 vs 媒体源绑定），消费面也不同（歌词屏热重载 vs 播放重解析）；复用会让任一通道的监听者吃到无关事件且消不掉「哪类绑定变了」的歧义。**v1 播放重刷不由事件驱动**——写成功的 VM 在 applied 时点直接调用刷新链（§4.4→§5 链，与 web `applied emit → notifyUnlockManualChange` 一对一对应、单触发点无双击）；`bindingEvents` 作为解锁域专属事件通道保留给被动消费面（未来的「已手动换源」徽标/第二写入面），发射点只在写成功分支。

### 2.4 请求策略——`core/network/RequestPolicies.kt`（改）

1. **`timeoutForPath`（§6.4 socket 档）加两行**：
   ```kotlin
   last == "candidates" && prev == "unlock" -> 45_000   // web getUnlockCandidates timeout 45s——两源扇出最坏段 + 排队余量
   last == "manual" && prev == "unlock" -> 35_000       // web pick 35s——必须大过服务端 30s 验流子预算；GET/DELETE 为廉价库读同档无害
   ```
   插入位置：`/lyric/candidates` 行后、`/match/retry` 行前，注释照抄括号内语义。
2. **`requestTimeoutForPath`（§6.4b 总时限档）不加 `/unlock` 任何行**。显式决策记录：
   - `GET /unlock/manual` 是 UI 直等读口，但**矩阵按路径判定、不分 method**——同路径的 `POST /unlock/manual` 需要 35s（>20s 档硬顶）；给该路径挂 20s 总时限会把 POST 的验流窗口掐死在 20s（服务端 30s 子预算还没到客户端先断）。故 `GET /unlock/manual` 不享 20s 直等档——它走 35s socket 档（读口本身秒级返回，上限只是兜底，不是等待时长）。同理 `/unlock/candidates` 用 45s socket 档而非 20s 总时限（扇出合法长）。
   - **socket 档与 requestTimeout 档互斥**是不变式（`TimeoutInterceptorTest` 钉测）；两行新 socket 档须同时进互斥断言表且 `rt(path)==null`。
3. **`PROTECTED_SEGMENTS` += `"unlock"`**——POST/DELETE `/unlock/manual` 是写面（`needsToken` 非 GET/HEAD 分支按段命中即注 `x-download-token`）；GET `/unlock/candidates`、`GET /unlock/manual` 是只读不受影响（GET 分支只看 `qq/stream|bilibili/stream` 属主）。
4. **`API_DOMAIN_SEGMENTS` += `"unlock"`**——按表注释「新增 API 域段须同步」履行（防未来 `/unlock/search` 类撞名端点误吃 netease 20s 名单）。

---

## 3. 纯函数层

### 3.1 数值闸——`core/util/IdPrefixes.kt`（改）

```kotlin
/** §5.1 网易云数值 id（解锁链/手选媒体源绑定的 songId 形闸——与服务端 NETEASE_ID_BOUNDED_RE 逐字同口径，前导零形放行由服务端 normSongId 归一） */
val NETEASE_ID_BOUNDED_RE = Regex("^\\d{1,20}$")

/** 「换源」入口出场闸：bv_/yt_/qq_/file_ 曲走自有源不进解锁链（收下=存了永不消费的僵尸绑定） */
fun isNeteaseManualUnlockableId(id: String): Boolean = NETEASE_ID_BOUNDED_RE.matches(id)
```

注意：闸只看 id 形**不**看 `track.bilibili/youtube/qq` provider 块——数值 id 曲携带 provider 凭据是 `providerFallback` 的正常输入，不代表它不该走解锁链（与 web `isNeteaseSongId` 纯 id 判定同口径）。

### 3.2 检索词派生——`core/unlock/UnlockRepository.kt`（同文件内顶层 internal 纯函数）

[canonical KWFORM] 检索词公式：`artists` 在场 → `name - artists.join(' / ')`，`artists` 空 → 裸 `name`——与服务端 `baseUnlockInfo` 同一公式源（不另写拼接、不引 AI 规整）；`artists` 取 `Track.ar` 真实艺人表，`artistsText` 的「未知艺术家」显示哨兵不得入词。

```kotlin
// [canonical KWFORM] 检索词公式：`artists` 在场 → `name - artists.join(' / ')`，
// `artists` 空 → 裸 `name`——与服务端 `baseUnlockInfo` 同一公式源（不另写拼接、
// 不引 AI 规整）；`artists` 取 `Track.ar` 真实艺人表，`artistsText` 的
// 「未知艺术家」显示哨兵不得入词。
internal fun unlockKeywordOf(track: Track): String {
    val artists = track.ar.mapNotNull { it.name }.filter { it.isNotBlank() }
    return if (artists.isNotEmpty()) "${track.name} - ${artists.joinToString(" / ")}" else track.name
}
```

- 本句（`[canonical KWFORM]` 起的整条规则句）**逐字复制**到 `UnlockRepository.kt`（`unlockKeywordOf` KDoc）与 `SourcePickerViewModel.kt`（`openPicker` 默认喂词注释处）两处——唯一可搜索锚即 `[canonical KWFORM]`。
- 客户端首载**恒显式传**派生词（服务端 keyword 在场跳过 `song_detail` 兜底——零多一跳）；缺省时的服务端兜底只服务直调 API。

### 3.3 媒体链接解析——新文件 `core/util/MediaLinkParse.kt`

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/util/MediaLinkParse.kt`——纯本地正则解析（零出站），**B 站先于 YouTube**（`BVID_IN_TEXT_RE` 命中即定 bilibili，`av` 号/`b23.tv` 短链不解析——跳解需出站不在本批）。

```kotlin
/** 直绑解析产物：源 + 源内净 id（POST 喂料；URL 串永不上行——服务端只收源私有 id） */
data class MediaLinkRef(val source: UnlockSource, val mediaId: String)

/** 与服务端 BVID_IN_TEXT_RE 同形（/i）——任意文本里捕 BV 串 */
private val BVID_IN_TEXT_RE = Regex("BV1[0-9A-Za-z]{9}", RegexOption.IGNORE_CASE)

/** 与服务端 YT_ID_RE 同形——11 位净形（裸 id 判定另加「含非数字」闸，纯数字与网易云 id 撞型） */
private val YT_ID_RE = Regex("^[A-Za-z0-9_-]{11}$")

/** 与服务端 YT_URL_RES 同序同形（顺序敏感——第一条复合表、第二条短链、第三条 yt 参数） */
private val YT_URL_RES = listOf(
    Regex("(?:youtube(?:-nocookie)?\\.com|music\\.youtube\\.com)/(?:watch\\?[^ ]*?\\bv=|shorts/|embed/|live/|v/)([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
    Regex("youtu\\.be/([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
    Regex("[?&]yt=([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
)

fun mediaLinkParse(input: String): MediaLinkRef? {
    val s = input.trim()
    if (s.isEmpty()) return null
    // BVID_IN_TEXT_RE 是 /i 宽松形——小写 bv1xxx 原样 POST 过小写校验但 bvid
    // 对 B 站接口大小写敏感、resolveById 验流会 404；只正前缀（后 9 位是
    // 大小写敏感编码串，不动）
    BVID_IN_TEXT_RE.find(s)?.let { m ->
        return MediaLinkRef(UnlockSource.BILIBILI, "BV" + m.value.substring(2))
    }
    for (re in YT_URL_RES) {
        re.find(s)?.let { return MediaLinkRef(UnlockSource.YOUTUBE, it.groupValues[1]) }
    }
    // 裸 11 位：须含非数字（纯数字与网易云 id 撞型——服务端 YT_ID_RE 严校同口径）
    if (YT_ID_RE.matches(s) && s.any { !it.isDigit() }) {
        return MediaLinkRef(UnlockSource.YOUTUBE, s)
    }
    return null
}
```

验收样例（单测逐条钉）：
- `BV1xx411c7mD`（裸）、`bilibili.com/video/BV1xx411c7mD?p=2`、文本中嵌入 `bv1xx411c7md` → `{BILIBILI, "BV" + 原后9位}`（前缀归一、后 9 位原样）。
- `https://www.youtube.com/watch?v=dQw4w9WgXcQ`、`youtu.be/dQw4w9WgXcQ`、`youtube.com/shorts/<id>`、`/embed/<id>`、`/live/<id>`、`/v/<id>`、`?yt=<id>`、`&yt=<id>`、裸 `dQw4w9WgXcQ` → `{YOUTUBE, id}`。
- `av170001`、`b23.tv/abc123`、纯数字 11 位（`12345678901`）、`BV1xxx`（<12 位）、空串/空白 → `null`。
- 勘误（R-B 评审裁决）：`BV1xxxxxxxxxx`（>12 位）→ `{BILIBILI, 前 12 位}`——`BVID_IN_TEXT_RE` 非锚定（与服务端 predicates.js、web SourcePicker.vue 直绑支同形），超长串按前 12 位命中绑定，服务端 resolveById 验不存在的 bvid 自然 404→内联提示；上表原版「>12 位→null」为规格笔误，以本行为准。
- `qq:xxxx`/`qq.com` 域文本里的 BV 形 token：本解析器不消费（`isBilibiliInput` 的 qq 排除是给歌单导入链的；换源直绑输入极短，BVID 命中即绑——若实测有 qq 域误伤再补域排）。

### 3.4 候选时长贴近排序 + 时长差标——`feature/player/SourcePickerSheet.kt` 文件内 internal 纯函数（与 `lyricDurationDiffLabel` 同文件惯例）

```kotlin
/** 候选展示序：|c.durationSec − track.dt/1000| 升序——durationSec/trackDurationMs
 *  缺席殿后；平手保源组序（sortBy 稳定，服务端 youtube→bilibili 块序即输入序） */
internal fun sortUnlockCandidates(candidates: List<UnlockCandidate>, trackDurationMs: Long): List<UnlockCandidate> {
    if (trackDurationMs <= 0L) return candidates
    val baseSec = trackDurationMs / 1000.0
    return candidates.sortedBy { c -> c.durationSec?.takeIf { it > 0 }?.let { kotlin.math.abs(it - baseSec) } ?: Double.MAX_VALUE }
}

/** 时长差人读标「+3s / -12s / ±0s」：候选 durationSec 缺席/非正或曲目时长缺席 → null（不挂标） */
internal fun unlockDurationDiffLabel(trackDurationMs: Long, candidateSec: Double?): String? {
    if (candidateSec == null || candidateSec <= 0.0 || trackDurationMs <= 0L) return null
    val diff = (candidateSec - trackDurationMs / 1000.0).roundToInt()
    return when { diff > 0 -> "+${diff}s"; diff < 0 -> "${diff}s"; else -> "±0s" }
}

/** 源徽标（视觉缩写）：youtube→YT、bilibili→B站、未知源取前 3 位大写兜底 */
internal fun unlockSourceBadge(source: String?): String = when (source) {
    "youtube" -> "YT"; "bilibili" -> "B站"
    else -> source?.take(3)?.uppercase()?.ifBlank { null } ?: "SRC"
}

/** 源显示名（无障碍/文本语境全名）：youtube→YouTube、bilibili→B站、未知回落徽标口径 */
internal fun unlockSourceName(source: String?): String = when (source) {
    "youtube" -> "YouTube"; "bilibili" -> "B站"; else -> unlockSourceBadge(source)
}
```

`mediaId`+`source` 双键判「当前绑定」高亮（web `isCurrent` 同口径：同 mediaId 异源不亮）。

---

## 4. ViewModel——新文件 `feature/player/SourcePickerViewModel.kt`

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/SourcePickerViewModel.kt`。镜像 `LyricsViewModel` 的 picker 三态 + notice 通道 + viewModelScope 命令面；**本 VM 是曲参数化**（`openPicker(track)`——可绑任意曲，不限于正播曲），宿主屏各持实例（PlayerScreen/MiniPlayer/QueueScreen 的 `koinViewModel()` 天然 per-entry）。

```kotlin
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
            val trackArtistsText: String, // 展示行「曲名—艺人」副标（artistsText 哨兵在展示语境合法）
            val trackDurationMs: Long,
            val query: String,            // 检索框现值（VM 持——重启/重组不丢，测试直读）
            val defaultKeyword: String,   // 默认口径锚（首载回显可校正）
            val keyword: String,          // 上次实际提交口径（回显为锚）
            val manualFeed: Boolean,      // 上次口径是否手动词（幂等闸 + 空态文案分支）
            val candidates: List<UnlockCandidate>,
            val bound: UnlockManualHit?,
            val errors: List<UnlockSourceError>,   // 单源故障部行——横幅数据源
            val busy: Boolean,            // pick/unbind 写在途——行/钮禁点+关窗闸
            val refreshing: Boolean,      // 改词重检在途——列保显降透+检索行菊花
            val pickError: String?,       // 内联错（404 媒体失效/直绑不识）——留窗重挑
            val loadFailed: String?,      // 整池失败（双灭 502/网络）——错误态+重试
        ) : SourcePickerState
    }

    private val _pickerState = MutableStateFlow<SourcePickerState>(SourcePickerState.Closed)
    val pickerState: StateFlow<SourcePickerState> = _pickerState.asStateFlow()

    private val _notice = Channel<String>(Channel.BUFFERED)
    val notice: Flow<String> = _notice.receiveAsFlow()

    private var track0: Track? = null    // 开屏曲快照（web song0——绑定/解绑属主不随换曲漂）
    private var loadJob: Job? = null
}
```

### 4.1 `openPicker(track)`

- 闸：`isNeteaseManualUnlockableId(track.id)` 不满足 → 直接 return（UI 层菜单行同样隐藏；本闸兜底直接调用）。
- 重入语义：`track0 = track`；`loadJob?.cancel()`；`_pickerState = Loading`——**换曲重开/同曲重开都整重置**（快照、默认锚、lastFeed 全换新，候选池不跨曲挂载）。
- 装载体（viewModelScope.launch → coroutineScope）：
  ```kotlin
  val defaultKw = unlockKeywordOf(track)   // [canonical KWFORM] 句逐字注释于此
  val (pool, bound) = coroutineScope {
      val cand = async { unlock.manualUnlockCandidates(track.id, defaultKw) }
      val bind = async { unlock.manualUnlockBinding(track.id) }
      cand.await() to bind.await()
  }
  ```
  两腿互不阻塞（web `Promise.all` 同构）：候选失败归 `null`→`loadFailed="媒体源检索失败"`、绑定读口失败归 `null`——「读不到绑定」与「检索挂了」两种结局不混。
- 落屏守卫：仅当态仍 `Loading` 且 `track0?.id == track.id` 才写 `Ready`（竞关/换曲丢弃在途结果——`loadJob?.cancel` 之外的第二道闸，因 repo CE 已外抛、空跳帧也要防）。Ready 初值：`query=defaultKw`、`defaultKeyword=defaultKw`（若 `pool.keyword` 回显非空则以回显校正 `defaultKeyword`——`manualFeed=false` 口径的回显才回灌默认锚）、`keyword=pool.keyword ?: defaultKw`、`manualFeed=false`、`candidates=sortUnlockCandidates(pool?.candidates ?: emptyList(), track.durationMs)`、`bound`、`errors=pool?.errors ?: emptyList()`、`busy=false`、`refreshing=false`、`pickError=null`、`loadFailed=if (pool==null) "媒体源检索失败" else null`。

### 4.2 `submitKeyword()`（改词重检——web `runSearch` 逐字镜像）

```kotlin
val st = _pickerState.value as? SourcePickerState.Ready ?: return
if (st.busy) return
val kw = st.query.trim()
if (kw.isEmpty()) return                       // 空串无意义不提交
if (kw == st.defaultKeyword) {
    if (st.loadFailed == null && !st.manualFeed) return   // 默认口径幂等闸（失败态放行=重试通道）
    reload(defaultKeyword = st.defaultKeyword, manual = false)
} else {
    if (st.loadFailed == null && st.manualFeed && st.keyword == kw) return  // 手动同词幂等闸
    reload(keyword = kw, manual = true)
}
```

`reload(keyword, manual)`：`loadJob?.cancel()` 后 `loadJob = viewModelScope.launch { … }`（在飞期换词再提交允许——abort 前一发）；`_pickerState.update { it.copy(refreshing = true, pickError = null) }`（候选列/bound 行保显——`refreshing` 视觉=列表 dim + 检索行菊花，**不切 Loading**）；`unlock.manualUnlockCandidates(track.id, keyword)` 返回后仅当态仍 Ready 且 `track0?.id` 未易才落地：成功 → `copy(candidates=sortUnlockCandidates(...), errors=pool.errors, keyword=pool.keyword ?: keyword, manualFeed=manual, refreshing=false, loadFailed=null)`（`manual==false` 时回显一并校正 `defaultKeyword`）；失败(null) → `copy(candidates=emptyList(), errors=emptyList(), loadFailed="媒体源检索失败", refreshing=false)`。`query` 不回写（用户输入框不回灌——web `query` 只在 mount/restore 时动）。

`retry()`：busy 闸 + `reload(lastKeyword = st.keyword, lastManual = st.manualFeed)`（复打最后一次实际提交口径——手动词失败重试仍打手动词不回落默认）。

`restoreDefault()`：busy 闸 + `_pickerState.update { it.copy(query = it.defaultKeyword) }` + `reload(defaultKeyword, manual=false)`（显式默认口径重检，不是沿用 lastFeed）。

`updateQuery(text)`：`_pickerState.update { st -> (st as? Ready)?.copy(query = text) ?: st }`。

封面辅助（Sheet 行用——§6.2 候选列引 `vm.candidateCoverUrl(c.cover)`）：
```kotlin
fun candidateCoverUrl(cover: String?): String? =
    cover?.takeIf { it.isNotBlank() }?.let { proxiedCoverUrl(it, serverUrlStore) }
```
`proxiedCoverUrl`（`core/util/CoverThumbs.kt`）既有管线：白名单图床经 `/img-proxy` 包装、i.ytimg/外部域按白名单规则直出——候选封面与曲封/`TrackCover` 同口径（含本地占位回落由 `CoverImage` 承担）。

### 4.3 `pick(candidate)` / `bindDirect(text)` / `unbind()`

- `pick(candidate: UnlockCandidate)`：Ready+busy 闸 → `busy=true, pickError=null` → `unlock.pickManualUnlock(track0.id, UnlockPickFeed(source = UnlockSource.fromWire(candidate.source) ?: run { pickError="该媒体源类型不支持"; busy=false; return }, mediaId = candidate.mediaId ?: return, title = candidate.title, owner = candidate.owner, durationSec = candidate.durationSec?.takeIf{it>0}?.roundToInt()?.takeIf{it<=7200}))`。
- `bindDirect(text)`：`mediaLinkParse(text)` → `null` → `pickError="无法识别的链接或 ID"`；命中 → 同一条 pick 链（`feed` 不带 title/owner/durationSec——服务端存空串/null，读口 UI 回落显示 mediaId）。
- 分诊（两入口共用 `submitPick` 通道，对齐 web `submitPick`）：
  - `Bound` → `notice("已绑定 ${unlockSourceBadge(feed.source.wire)} 媒体源")` + `Closed` + `notifyManualChange(track0.id)`；
  - `MediaDead` → `pickError="该媒体源已失效或不可播"` + `busy=false`（留窗重挑——**唯 404 走内联**）；
  - `RateLimited` → `notice("请求过于频繁，请稍后再试")` + `busy=false`；
  - `Failed` → `notice(e.message ?: "绑定媒体源失败，请稍后再试")` + `busy=false`。
- `unbind()`：Ready+busy 闸 → `unlock.unbindManualUnlock(track0.id)`：`Cleared` → `notice("已恢复自动匹配")` + `Closed` + `notifyManualChange`；`RateLimited` → notice 同 pick；`Failed` → `notice("操作失败，请稍后再试")`；`MediaDead` 对 DELETE 不可达（防御归 Failed 同支）。
- 全部写口分支落地时校验 `track0` 未易（竞关丢弃）；成功分支的 `Closed` 在事件发射/notice 之后置——顺序同 web `emit(applied) → emit(close)`。

### 4.4 `notifyManualChange(trackId)`（web `notifyUnlockManualChange` 的调用点等价物）

```kotlin
private suspend fun notifyManualChange(trackId: String) {
    resolver.invalidate(trackId)               // §5.1：60s 正缓存按 trackId 逐出（全 br/host 键）
    controller.refreshStreamFor(trackId)       // §5.2-5.4：正播同曲保位保态重物化
}
```

**事件 vs 直调决策**：web 经模块级单槽是因为 picker 的 `applied` emit 止于 WatchView 而处理器在 `usePlayer`——KMP VM 同时持有 repo 与 controller，**写成功回调即触发点**（与 web applied 点位一一对应），不需要再经 `bindingEvents` 中转一次（中转反而引入多 VM 实例重复消费的假命题）。`bindingEvents` 仍由 repo 发射作域内专属通道（§2.3），v1 无消费方是刻意留缝不是漏接线。

### 4.5 关窗与曲切换

- `dismiss()`：`loadJob?.cancel()` + `Closed` + `track0 = null`——无条件硬复位（语义层）；**UI 层对 sheet 的 `onDismiss` 挂 `!busy` 闸**（busy 期关窗通道全熄——绑定提交在飞关了也没有结果落点，web `requestClose` 同律）。
- **换曲不清态**：picker 绑定 `track0` 快照（web `song0`——绑/解绑是曲级写不是播级写）；队列 current 换了也不收面板（applied 的 `trackId` 与 QM 侧「items 内 `track.id==trackId` 下标逐个 `refreshItem`」闸——正播支保位保态重物化、非正播同曲滞留副本仅清物化账）。这是对 `LyricsViewModel`「换曲清面板」的刻意偏差——词选面板是正播曲专属，媒体源面板是任意曲可开（QueueScreen 行菜单即可对非正播曲开面板，写库本身合法）。

### 4.6 离线/未配置服务器的显式行为

- **`serverUrl` 未配置**（`serverUrlStore.currentHttpUrlString()==null`）：面板照常开（不闸入口——读口失败语义已归一），两腿 repo 调用各自归一：candidates→`null`→`loadFailed="媒体源检索失败"`+重试钮；binding→`null`；写口→`Failed`→notice。与 `StreamUrlResolver` 的 `SERVER_NOT_CONFIGURED` 路径同口径——未配置是全链路一致的失败，不特判文案。
- **无网络**：candidates 传输异常→`null`→`loadFailed`；写口→`Failed`（message 取 `ApiException`/IO 异常的 `message`，兜底「请稍后再试」）。**不预查 `ConnectivityObserver`**——repo 归一与既有 lyric 读口同口径（网回来重试即好）；picker 内不断言「现在一定有网」。
- **超时**：候选 45s / 写口 35s / GET manual 35s socket 档（§2.4）——超时落入同一路径归一（无独立 timeout 态）；picker `Loading`/`refreshing` 期间无自身 deadline，依赖传输层超时收尾。

---

## 5. 播放重解析链（绑/解绑后当前曲保位保态重取址）

web `onUnlockManualChange`：`currentSong.id===trackId` 才 `playSong({preserveContext:true, seekTime:currentTime, autoplay:isPlaying})`；非正播曲留下次自然消费。KMP 等价链拆四段：

### 5.1 `StreamUrlResolver.invalidate(trackId)`——`core/playback/StreamUrlResolver.kt`（改）

```kotlin
/** 换源绑定变更逐出口：`trackId|br|host` 全键逐出 60s 正缓存——br（音质档）
 *  与 host（base）任意变体都不该再喂旧解析产物；负结果本就不入缓存无连锁。 */
suspend fun invalidate(trackId: String) {
    cacheMutex.withLock {
        resolveCache.keys.toSet().forEach { if (it.startsWith("$trackId|")) resolveCache.remove(it) }
    }
}
```

**显式 `invalidate` 而非复用 `forceRefresh` 的理由**：`resolve(trackId, forceRefresh=true)` 只逐出**当次调用算的单一键**（`trackId|br|host`——br 读当前音质档、host 读当前 base）；预热器/旧档可能在本曲名下留了别的 br/host 键——绑定是曲级事实，必须按 `trackId|` 前缀全逐出（`notePrefetchedStream` 写入的 302 终链同键域同清）。服务端 `forgetSongUnlock` 已清服务端侧 unlockCache/verdict/死候选簿，本方法清的是**客户端侧**正缓存——两侧职责不重叠。

### 5.2 `QueuePlayer.refreshItem(index)`——`core/playback/QueuePlayer.kt`（改，接口加一法）

```kotlin
/**
 * 重物化 index 项的终链（换源绑定变更触发——懒解析重走 open/resolve 吃新绑定）。
 * 契约（R-D F-01 修复后语义）：index==currentIndex → 保位保 playWhenReady 重物化；
 * index!=currentIndex 但槽已物化（iOS 曾激活槽滞留旧终链）→ 仅清物化账
 * （playerItem/terminalUri/linkHealed），不 activate、零播放扰动、不得对异下标
 * 发 transition——下次激活自然重解吃新绑；槽未物化/不存在 → no-op。
 * 同步非挂起（平台物化序列，解析仍在既有异步边界内）。
 */
fun refreshItem(index: Int)
```

三实现落点：
- `FakeQueuePlayer`（`commonTest/.../PlaybackFakes.kt`）：`ops += "refreshItem($index)"` + `rec("refreshItem")`；`index != currentIndex` → no-op；ENDED → READY 转写（重物化语义=新生命周期，`setQueue`/`seekTo*` 的 ENDED 出清同口径）+ `listener?.onStateChanged()`。
- `ExoQueuePlayer`（androidMain）：`index != player.currentMediaItemIndex || index !in 0 until player.mediaItemCount` → return；取 `player.getMediaItemAt(index)`（同 mediaId/`meowsync://resolve/<id>` URI——物化产物换的是底层 MediaSource 不是 MediaItem）；`val pos = player.currentPosition.coerceAtLeast(0L)`、`val pwr = player.playWhenReady`；**间隙断声** `player.playWhenReady = false`（remove/replace 触发自动晋位前先掐灭意图——晋位间隙不发声、意图在序列尾还原）；`player.replaceMediaItem(index, mediaItem)`（media3 单步 timeline 变更=remove+insert 等价序列——新 MediaSource 重建→`ResolvingDataSource.open`→`resolver.resolve` 重打；replace 对 current 项位置归默认位，故需下一步归位）；`player.seekTo(index, pos)`；`player.playWhenReady = pwr`。`replaceMediaItem` 不可用时以 `removeMediaItem(index); addMediaItem(index, mediaItem)` 等价两步入替（语义同注）。
- `IosQueuePlayer`（iosMain）：`index != logicalIndex` → 非 current 支：槽存在且 `playerItem != null`（曾激活滞留物化账）→ 清 `slot.playerItem/terminalUri/linkHealed/failed` 后 return（不 activate）；槽未物化 → return。`index == logicalIndex` 支：`val pos = positionMs`（`pendingResolve`/`currentItem==null` 时读 `pendingSeekMs`——getter 已收该口径）；作废槽内物化产物与终链记账（`slot.playerItem=null; slot.terminalUri=null; slot.linkHealed=false`——新绑定链是全新的自愈预算，`linkHealed` 残留会让新链死时跳过 P6① 自愈）；`activate(index, pos, forceRefresh = true)`——**`activate` 需加 `forceRefresh: Boolean = false` 参**，在「已物化支」判定改为 `item != null && !slot.failed && !forceRefresh`，未物化支把参数透传 `resolveSlot(slot, gen, forceRefresh)`（既有 forceRefresh 链=P6 自愈口，语义同源：逐出正缓存重打）。`activate` 自带 `activationGen++`+`cancelAllResolves` 序——在途旧 resolve 落地权天然作废（世代闸）；`loadSlot` 落地走 `pendingSeekMs` 续位 + `applyPlayWhenReady` 保播停态（`playWhenReadyFlag` 全程未动）。

### 5.3 `QueueManager.refreshCurrentStream(trackId)`——`core/playback/QueueManager.kt`（改）

```kotlin
/**
 * 换源绑定变更后的原位重物化：对 items 内所有 track.id==trackId 的下标逐个
 * refreshItem——current 项保位保态重物化，非 current 项仅清滞留物化账
 *（iOS 曾激活槽——R-D F-01 修复语义；同曲双份入队全覆）。未挂接一律 no-op。
 * 意图记账（shouldBePlaying）在物化序列间隙可能被事件沿改写——序列尾重断言。
 */
suspend fun refreshCurrentStream(trackId: String) = mutex.withLock {
    val s = store.state
    val indices = s.items.mapIndexedNotNull { i, item ->
        if (item.track.id == trackId) i else null
    }
    if (indices.isEmpty()) return@withLock
    val p = player ?: return@withLock      // 未挂接——无物化产物可清，attach 回放自会走新链
    val onCurrent = s.currentIndex in indices
    val wantPlay = shouldBePlaying
    if (onCurrent) {
        lastPositionMs = p.positionMs      // 与 seekTo 记账惯例同——重物化前把实时位入簿
    }
    indices.forEach { i ->
        // F-04：平台层异常（非 looper 调用/released player/IllegalSeek）
        // 逐条吞——单槽异常不阻其余槽清账，意图重断言/refreshPlayback/
        // schedulePersist 尾步也不再被跳过
        runCatching { p.refreshItem(i) }
    }
    if (onCurrent) {
        shouldBePlaying = wantPlay         // pWR 边沿/ENDED 检出在间隙可能已改写——重断言意图
    }
    refreshPlayback()
    schedulePersist()
}
```

### 5.4 `PlaybackControllerCore.refreshStreamFor` + expect 面——`PlaybackControllerCore.kt`/`PlaybackController.kt`（改）

```kotlin
/** 换源绑定变更→正播同曲重物化（门面收口：线程收口→委派 QueueManager）。
 *  无 ensureServiceUp——未拉起=无物化产物，attach 回放自会走新链；
 *  不为一次可能的 no-op 白拉起 service。 */
suspend fun refreshStreamFor(trackId: String) = onPlayerThread {
    queueManager.refreshCurrentStream(trackId)
}
```

`expect class PlaybackController`（commonMain）加 `suspend fun refreshStreamFor(trackId: String)` 声明——无默认参数 → 两端 actual 经继承的 fake-override 落地（同 `next()`/`seekTo()` 惯例，**actual 类无需新增显式 override**）。

### 5.5 序列保障小结

- **陈旧 resolve 不落新槽**：iOS `activationGen` bump + 槽同一性守卫；Android 旧 MediaSource 随 replace 释放，`ResolvingDataSource.open` 结果绑不回已释放 source。
- **意图/位置保真**：player 层（pwr+pos 捕获→序列内恢复）与 QM 层（shouldBePlaying 捕获→重断言）双闸——对齐 web `seekTime=currentTime, autoplay=isPlaying`。
- **触发点**：只在 POST/DELETE **写成功**回调（`Bound`/`Cleared` 分支）执行——开/关面板本身、失败分支均不触发（web 同点位）。

---

## 6. UI

### 6.1 `TrackMenuSheet`——`ui/components/TrackMenuSheet.kt`（改）

- 签名加 `onSwitchSource: (() -> Unit)? = null`（`onRemove` 之后、默认参区）。
- 新增 `MenuActionRow(icon = PixelIcons.SortHorizontal, label = "换源", onClick = { onSwitchSource(); onDismiss() })`（图标库无 Broadcast 件——`SortHorizontal` 取「切换来源」语义最近形，视觉取舍可换），出场闸：**`onSwitchSource != null && isNeteaseManualUnlockableId(track.id)`**——callback 未接与数值闸不过都不渲染（`qq_`/`bv_`/`yt_`/`file_`/`>20 位数字` 天然不过闸）。
- 排序位：「下载到本机」行后、move/remove 行前（与 web more 菜单「换源」位次同向）。

### 6.2 `SourcePickerSheet`——新文件 `feature/player/SourcePickerSheet.kt`

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/SourcePickerSheet.kt`，`internal fun SourcePickerSheet(state, onQueryChange, onSearch, onRestoreDefault, onPick, onBindDirect, onUnbind, onRetry, onDismiss)` + `PixelBottomSheet` 外壳（镜像 `LyricPickerSheet` 骨架 + `SourcePicker.vue` 内容面）：

| 区块 | 规格 |
|---|---|
| 标题行 | `PixelText` title「更换媒体源」+ caption 行曲名—艺人（`track.artistsText`——**展示语境用哨兵是合法的**，禁的是哨兵进检索词） |
| 绑定态区 | `state.bound != null` → 「当前手选」+ 源徽标 + `mediaId` mono caption + 尾「恢复自动匹配」`PixelButton(Small, Outline, enabled=!busy)`；`bound==null` → caption「未绑定手选媒体源，当前为自动匹配结果」 |
| 检索行 | `PixelTextField(dense, enabled=!busy)` 绑 `state.query` + 检索钮（`enabled = !busy && !refreshing`）+「恢复默认」次钮（`visible = state.query != state.defaultKeyword`）；行尾 `refreshing` 时 `PixelLoader(Spin, small)` |
| 部源失败横幅 | `state.errors.isNotEmpty()` → caption 行 `部分源检索失败：${errors.mapNotNull{it.source}.joinToString("、")}` + 次行逐条 `source：msg`（`pxWarn` 色；移动端无 title 属性——详情直接铺行内） |
| 候选列 | `LazyColumn(weight(1f,fill=false))`，key=`"${c.source}:${c.mediaId}"`；行 = `CoverImage(url=vm.candidateCoverUrl(c.cover), size 44dp, corner 4dp)` + 源徽标 `PixelTag`（youtube→`pxPrimary`、bilibili→`pxInfo`、未知→`pxTextDim`）+ title/owner 两行截断 + 右列 mono 时长（`formatDurationMs((c.durationSec*1000).toLong())`，`formatTime` 等价）+ `unlockDurationDiffLabel` + 「当前绑定」小标（`bound.source==c.source && bound.mediaId==c.mediaId` 双键全中才亮）；行 `alpha(busy)`、`clickable(enabled=!busy)`、合并语义 `contentDescription = "<源名> 候选：<title> — <owner>，时长差 ±Ns（当前绑定）"` |
| 空态 | `candidates.isEmpty() && loadFailed==null` → `PixelEmptyState(icon=PixelIcons.Waveform, title=「"${keyword}"没有候选媒体源」)`——手动口径空态与默认口径空态同文案（web `emptyText` 用 lastFeed.keyword 同口径） |
| 失败态 | `loadFailed != null` → `PixelEmptyState(title=loadFailed)` + 「重试」`PixelButton`（`enabled=!busy`，走 `onRetry`） |
| 直绑行 | 列尾：`PixelTextField(dense, placeholder="粘贴 BV 号 / bilibili / YouTube 链接 / 视频 ID", enabled=!busy)` + 「直绑」钮 + supporting caption「支持 BV 号、bilibili.com 视频链接、youtube.com/youtu.be 链接、11 位 YouTube 视频 ID；av 号与 b23.tv 短链暂不解析」 |
| 内联错 | `state.pickError != null` → `pxError` caption 行（直绑/候选共用内联槽——web `pickError` 同位） |
| Loading | `PixelLoader(Spin, label="检索媒体源", loadingLabel="检索媒体源中")` 固定高 200dp 防跳动 |
| 关窗闸 | `onDismiss` 回调挂 `!(ready?.busy == true)`（busy 期全熄） |

### 6.3 入口接线

- **PlayerScreen**（mandatory，watch 页等价物）：`val sourceVm: SourcePickerViewModel = koinViewModel()`；`TrackMenuSheet(..., onSwitchSource = { sourceVm.openPicker(track) })`；`val pickerState by sourceVm.pickerState.collectAsStateWithLifecycle()`；`if (pickerState !is Closed) SourcePickerSheet(...)` 挂同屏 Scaffold；`sourceVm.notice` 收进既有 snackbar 管线。
- **MiniPlayer**（长按菜单已对正播曲开 TrackMenuSheet）：同法接 `onSwitchSource` + 挂 sheet；notice 走 MiniPlayer 既有 Toast 管线。
- **QueueScreen**（行菜单可对任意队列曲开）：同法接；`openPicker` 对非正播曲合法（写库≠重物化——§5.3 闸天然保证只对队内同曲项重物化/清账）。
- **TrackRow / 库列表**：`onSwitchSource` 参数存在但 v1 **故意不接**——理由是播放上下文（PlayerScreen/MiniPlayer/QueueScreen）内三个入口已覆盖「正播曲 + 队列曲」全场景；库行是 bulk 列表（搜索/歌单/历史），开面板后无正播语境提示且与批量操作场景混线，等真实诉求再接线（callback 槽位已备）。`TrackMenuSheet` 的 `onSwitchSource` 默认 null 保证现有 call site 零行为变化。

---

## 7. DI 装配

- `di/PlaybackModule.kt`（androidMain）：`single { UnlockRepository(api = get(), json = get()) }`——`LyricsRepository` 条目后追加（同 playback 域单体区）。
- `di/ViewModelModule.kt`（androidMain）：`viewModel { SourcePickerViewModel(unlock = get(), resolver = get(), controller = get(), serverUrlStore = get()) }`。
- `di/IosModules.kt`（iosMain `iosPlaybackModule` + `iosViewModelModule`）：同两条目镜像（构造签名逐字同——依赖全在 common 类型面，`resolver`/`controller`/`serverUrlStore`/`json`/`api` 双端同键）。

---

## 8. 测试策略

### 8.1 测试矩阵（目标 = 已验证的契约面逐条钉死）

| 域 | 用例 | 文件（源集） |
|---|---|---|
| 链接解析 | §3.3 验收样例全表：BV 裸/URL/小写前缀归一/后9位不动；yt 六形态 + 裸 11 位含非数字；av/b23.tv/纯数字11位/超长超短/空串 → null；B 先于 YT 判定（含 yt 形态串里有 BV 形子串的极端） | `commonTest/core/util/MediaLinkParseTest.kt`（新） |
| 数值闸 | `\d{1,20}` 边沿（20 位过/21 位拒/前导零过/非数字拒/`qq_`/`bv_`/`yt_`/`file_` 拒） | `app/src/test/.../IdPrefixesTest.kt`（改，追加用例） |
| 检索词 | `ar` 多艺人 → `name - a / b`；单艺人；空 `ar` → 裸 name；`ar` 里空白名滤除；`artistsText` 哨兵不入词（`ar` 空时检索词=裸 name 不是「未知艺术家」） | `commonTest/core/unlock/UnlockRepositoryTest.kt`（新——`unlockKeywordOf` 同包 internal 直测） |
| repo 归一 | candidates：`code!=200`/传输异常 → null；成功 → pool{keyword,candidates,errors} 逐字段；errors 原样透出；CE 外抛（handler 抛 `CancellationException` 直透）。manualUnlockBinding：HTTP 404→null、体 code 404→null、hit 缺 source/mediaId→null、故障→null、命中→hit。pick：200→Bound+emit；ApiException(404)→MediaDead；429→RateLimited；502→Failed；CE 外抛。unbind：200→Cleared+emit；429→RateLimited | 同上 |
| 超时矩阵 | `t("/unlock/candidates")==45_000`、`t("/unlock/manual")==35_000`、base-path 前缀两变体、`rt(...)` 对两路径均 `null`（互斥钉）、互斥断言表加入两新行；`needsToken`：POST/DELETE `/unlock/manual` → true、GET `/unlock/candidates`/`/unlock/manual` → false | `app/src/test/.../TimeoutInterceptorTest.kt`（改——socket 档与 requestTimeout 档互斥表同步扩） |
| 解析器失效 | `invalidate`：同 trackId 多 br/host 键全逐出、他 trackId 键不受影响、`resolve` 缓中条失效后重打 fake handler（计数+1）、`notePrefetchedStream` 写入条同逐出 | `app/src/test/.../StreamUrlResolverCacheTest.kt`（改） |
| QM 刷新 | `refreshCurrentStream`：trackId 不在 items → no player op；player==null → no-op；同曲命中（含非 current 副本）→ `refreshItem(i)` 逐个落 ops 且 `shouldBePlaying` 保持（fake flip pWR 模拟间隙改写后重断言）；`lastPositionMs`/persist 调度 | `commonTest/core/playback/QueueManagerTest.kt`（改）+ `PlaybackFakes.kt`（FakeQueuePlayer.refreshItem） |
| iOS player | `refreshItem`：非 current index → no-op；物化槽 → 走 activate(forceRefresh) 路径（resolve 重打、位置/pWR 复原、世代作废旧 resolve）；正播态保 playWhenReady | `iosTest/core/playback/IosQueuePlayerTest.kt`（改——iosSimulatorArm64Test 跑） |
| VM | `openPicker` 非数值 id → 恒 Closed；Closed→Loading→Ready 并发两腿（手动 binding + candidates 时序交错断言 `coroutineScope` 并发发出——fake handler 记录调用序）；`submitKeyword` 幂等闸/手动口径/恢复默认；`pick` busy 闸+分诊四支（Bound→Closed+invalidate+`refreshItem` 落 fake ops、404→pickError、429→notice、502→notice）；`bindDirect` 解析失败/成功两路；`unbind` 同支；`dismiss` 在 busy 时仍复位（UI 闸另测不到 VM 层——VM 语义是无条件 reset）；竞关丢弃在途（open 后立刻 dismiss → 不落地） | `app/src/test/.../feature/player/SourcePickerViewModelTest.kt`（新——Robolectric 装配法逐字对齐 `LyricsViewModelPickerTest`：controller 挂已取消 scope、`runVmTest` 杀 viewModelScope、fake api handler） |
| Sheet 纯函数 | `sortUnlockCandidates` 升序/缺席殿后/平手保序；`unlockDurationDiffLabel` 三态+缺席；`unlockSourceBadge`/`unlockSourceName` 映射 | `app/src/test/.../feature/player/SourcePickerSheetTest.kt`（新） |
| Fake 层 | `FakeMeowSyncApi`（commonTest `PlaybackFakes.kt` + `app/src/test/.../feature/TestFakes.kt` 两份）加 4 handler：`unlockCandidatesHandler`/`manualUnlockHandler`/`bindManualUnlockHandler`/`unbindManualUnlockHandler`——接口扩展编译必需 | 两份 fake 文件（改） |

### 8.2 iOS 验证路径

`iosTest` 源集在 `IosQueuePlayerTest` 已有实物化 AVPlayer 测试基座（模拟器 runner）：新增 `refreshItem` 用例直测物化/位/意图三元组；`iosSimulatorArm64Test` 在 macOS+simulator 环境跑（见 IOS-G2-EVIDENCE 既有约定）。JVM 侧 commonTest 全量（`testDebugUnitTest`）覆盖 QM/解析器/repo/VM 公共逻辑；iOS 特有缝（`activate(forceRefresh)`/`resolveSlot` forceRefresh 透传）由 iosTest 钉。

### 8.3 验收命令

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileKotlinIosSimulatorArm64 --console=plain
# 有 macOS simulator 环境时补：
./gradlew :app:iosSimulatorArm64Test --console=plain
# lint 与整库回归按仓惯例：
./gradlew :app:lintDebug --console=plain
```

---

## 9. 文件清单（绝对路径）

### 新增（commonMain）

- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/model/Unlock.kt`
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/unlock/UnlockRepository.kt`
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/util/MediaLinkParse.kt`
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/SourcePickerViewModel.kt`
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/SourcePickerSheet.kt`

### 修改（commonMain）

- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/network/MeowSyncApi.kt`（+4 方法）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/network/KtorMeowSyncApi.kt`（+4 实现）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/network/RequestPolicies.kt`（+2 socket 档行、PROTECTED_SEGMENTS/API_DOMAIN_SEGMENTS 加段）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/util/IdPrefixes.kt`（+NETEASE_ID_BOUNDED_RE + isNeteaseManualUnlockableId）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/playback/StreamUrlResolver.kt`（+invalidate）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/playback/QueuePlayer.kt`（+refreshItem 接口方法）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/playback/QueueManager.kt`（+refreshCurrentStream）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/playback/PlaybackController.kt`（expect +refreshStreamFor）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/playback/PlaybackControllerCore.kt`（+refreshStreamFor 实现）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/components/TrackMenuSheet.kt`（+onSwitchSource 槽 + 换源行）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/PlayerScreen.kt`（入口接线 + 挂 sheet + notice 收进 snackbar 管线）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayer.kt`（同——notice 走 MiniPlayer Toast 管线）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/QueueScreen.kt`（同——可对非正播曲开面板）

### 修改（androidMain）

- `/Users/meow/Code/meowsync-android/app/src/main/java/io/github/aimkiray/meowsync/core/playback/ExoQueuePlayer.kt`（+refreshItem）
- `/Users/meow/Code/meowsync-android/app/src/main/java/io/github/aimkiray/meowsync/di/PlaybackModule.kt`（+UnlockRepository single）
- `/Users/meow/Code/meowsync-android/app/src/main/java/io/github/aimkiray/meowsync/di/ViewModelModule.kt`（+SourcePickerViewModel viewModel）

### 修改（iosMain）

- `/Users/meow/Code/meowsync-android/app/src/iosMain/kotlin/io/github/aimkiray/meowsync/core/playback/IosQueuePlayer.kt`（+refreshItem + activate forceRefresh 参）
- `/Users/meow/Code/meowsync-android/app/src/iosMain/kotlin/io/github/aimkiray/meowsync/di/IosModules.kt`（+UnlockRepository single + SourcePickerViewModel viewModel）

### 测试（新增/修改）

- `/Users/meow/Code/meowsync-android/app/src/commonTest/kotlin/io/github/aimkiray/meowsync/core/util/MediaLinkParseTest.kt`（新）
- `/Users/meow/Code/meowsync-android/app/src/commonTest/kotlin/io/github/aimkiray/meowsync/core/unlock/UnlockRepositoryTest.kt`（新）
- `/Users/meow/Code/meowsync-android/app/src/commonTest/kotlin/io/github/aimkiray/meowsync/core/playback/PlaybackFakes.kt`（改：FakeQueuePlayer.refreshItem + FakeMeowSyncApi 4 handler）
- `/Users/meow/Code/meowsync-android/app/src/commonTest/kotlin/io/github/aimkiray/meowsync/core/playback/QueueManagerTest.kt`（改：refreshCurrentStream 用例）
- `/Users/meow/Code/meowsync-android/app/src/test/java/io/github/aimkiray/meowsync/core/network/TimeoutInterceptorTest.kt`（改：新行+互斥表扩）
- `/Users/meow/Code/meowsync-android/app/src/test/java/io/github/aimkiray/meowsync/core/util/IdPrefixesTest.kt`（改：数值闸用例）
- `/Users/meow/Code/meowsync-android/app/src/test/java/io/github/aimkiray/meowsync/core/playback/StreamUrlResolverCacheTest.kt`（改：invalidate 用例）
- `/Users/meow/Code/meowsync-android/app/src/test/java/io/github/aimkiray/meowsync/feature/TestFakes.kt`（改：FakeMeowSyncApi 4 handler）
- `/Users/meow/Code/meowsync-android/app/src/test/java/io/github/aimkiray/meowsync/feature/player/SourcePickerViewModelTest.kt`（新）
- `/Users/meow/Code/meowsync-android/app/src/test/java/io/github/aimkiray/meowsync/feature/player/SourcePickerSheetTest.kt`（新）
- `/Users/meow/Code/meowsync-android/app/src/iosTest/kotlin/io/github/aimkiray/meowsync/core/playback/IosQueuePlayerTest.kt`（改：refreshItem 用例）

---

## 10. 实施单元切分（互不重叠文件域）

| 单元 | 文件域（持有方独享，跨单元不可写） | 内容 |
|---|---|---|
| **A 网络契约** | `core/model/Unlock.kt`（新）、`core/network/MeowSyncApi.kt`、`core/network/KtorMeowSyncApi.kt`、`core/network/RequestPolicies.kt`、`app/src/test/.../network/TimeoutInterceptorTest.kt`、`app/src/test/.../feature/TestFakes.kt` | §2 全部 + §2.4；FakeMeowSyncApi（app/src/test 份）4 handler |
| **B 纯函数层** | `core/util/MediaLinkParse.kt`（新）、`core/util/IdPrefixes.kt`、`commonTest/.../MediaLinkParseTest.kt`（新）、`app/src/test/.../IdPrefixesTest.kt` | §3.1 + §3.3；正则由本单元自拟并钉死 |
| **C 仓库** | `core/unlock/UnlockRepository.kt`（新）、`commonTest/.../UnlockRepositoryTest.kt`（新） | §2.3 + §3.2（`unlockKeywordOf` 与 [canonical KWFORM] 句一处） |
| **D 播放链** | `core/playback/StreamUrlResolver.kt`、`core/playback/QueuePlayer.kt`、`core/playback/QueueManager.kt`、`core/playback/PlaybackController.kt`（expect）、`core/playback/PlaybackControllerCore.kt`、`app/src/main/.../ExoQueuePlayer.kt`、`iosMain/.../IosQueuePlayer.kt`、`commonTest/.../PlaybackFakes.kt`（FakeQueuePlayer.refreshItem + FakeMeowSyncApi 4 handler——commonTest 份归本单元）、`commonTest/.../QueueManagerTest.kt`、`app/src/test/.../StreamUrlResolverCacheTest.kt`、`iosTest/.../IosQueuePlayerTest.kt` | §5 全部 + Fake 扩面 |
| **E UI+装配** | `feature/player/SourcePickerViewModel.kt`（新）、`feature/player/SourcePickerSheet.kt`（新）、`ui/components/TrackMenuSheet.kt`、`feature/player/PlayerScreen.kt`、`feature/player/MiniPlayer.kt`、`feature/player/QueueScreen.kt`、`di/PlaybackModule.kt`、`di/ViewModelModule.kt`、`iosMain/.../di/IosModules.kt`、`app/src/test/.../feature/player/SourcePickerViewModelTest.kt`（新）、`app/src/test/.../feature/player/SourcePickerSheetTest.kt`（新） | §3.4 + §4 + §6 + §7；[canonical KWFORM] 句第二处复制点在 `SourcePickerViewModel.openPicker` 注释 |

跨单元接口冻结点：§2.2 接口签名、§2.3 repo 签名+`UnlockWriteResult`、`UnlockPickFeed`、`UnlockCandidatePool` 类型、§3.3 `mediaLinkParse`/`MediaLinkRef` 签名、`UnlockSource.wire/fromWire`、§4 state 字段集——任何单元不得改这些面；有疑问回 CTO 裁决，不跨单元写。

---

## 11. 风险与注意点

1. **双 `FakeMeowSyncApi` 契约耦合**：接口加 4 方法即编译断两份 fake——A 单元持 `app/src/test` 份、D 单元持 `commonTest` 份，集成时编译验证是唯一判官。
2. **`replaceMediaItem` 语义依赖**：media3 1.8 的 `Player.replaceMediaItem` 对 current 项位置归默认——spec 已强制 `seekTo(index,pos)` 恢复；若实现采用 `remove+insert` 等价序列，晋位间隙 `playWhenReady=false` 断声闸必须在先（spec 已钉）。
3. **限流写桶 15/min 共享**：POST+DELETE 同桶——UI 层 busy 闸只防连点，不防用户快速操作多个曲；429→RateLimited 文案已分诊。
4. **CSRF**：服务端 `csrfOriginOk` Origin 缺席放行——KMP 客户端无 Origin 天然过；若未来部署加 Origin 校验把 `Sec-Fetch-Site: cross-site` 头的请求拦掉，需要回评。
5. **前导零 id**：`"000123"` 过闸且服务端 normSongId 落库 `'123'`——消费键在 `song_url` 侧以数值对齐（绑定照吃），客户端 track.id 保留原形无碍。
6. **`refreshItem` 在非 current 项的语义（R-D F-01 修复后）**：player 层 `index!=current` 时对已物化槽清物化账（iOS——Android MediaItem 每次 open 自解析天然免疫），未物化则 no-op；QM 侧对 items 内全部同 id 下标逐个调用——「非正播曲留下次激活自然消费新绑」对曾激活滞留槽成立。
7. **candidate.source 松 String vs 枚举**：读侧容忍新增源（严枚举会让整池解码挂）；POST body 侧 `UnlockSource.wire` 严——VM 用 `UnlockSource.fromWire` 收窄，未知源 pick 前置拦截 `pickError`（§4.3）。
8. **`durationSec` 型别**：候选读侧 `Double?`（上游小数容忍）→ POST 写侧 `Int?`（zod `int()` 严校）——roundToInt 归一 + `>0 && ≤7200` 双闸在 VM 摘出（§4.3）。
9. **`bindingEvents` v1 无消费方**：刻意留缝（§2.3/§4.4 已论证）——实现评审时不得因此回改触发链。
10. **预览/挂面板的多宿主**：PlayerScreen/MiniPlayer/QueueScreen 各持 SourcePickerViewModel 实例+各挂 sheet——同屏不会出现两个 sheet（宿主屏各管各的组合域）；跨屏同时开两个 picker 理论上可能（PlayerScreen 与 MiniPlayer 同显）——web 无此场景，KMP 接受（各 picker 各绑各自 track0，写口幂等）。

---

## 12. 与参照实现的偏差（明示，非漏项）

1. **入口位置**：web 只挂 WatchView more 菜单；KMP 挂 PlayerScreen（等价）+ MiniPlayer + QueueScreen 三处 TrackMenuSheet 宿主（QueueScreen 支持非正播曲——web 无此面，但写库语义天然安全）；TrackRow/库列表不接（§6.3 论证）。
2. **解绑成功关面板**：web `clearManual` 成功后 emit close；本端同（非 lyric picker 的「留面板续挑」口径——媒体源面板语义是「恢复自动」终态）。
3. **picker 换曲不清态**：`track0` 快照绑定（web `song0`）——与 `LyricsViewModel` 换曲清面板偏差（§4.5 论证：词选面板正播专属、媒体源面板曲级）。
4. **`GET /unlock/manual` 不享 20s UI 直等总时限**：矩阵按路径判定不分 method——给该路径挂 20s 会把同路径 POST 的 35s 验流窗掐死（§2.4 决策记录）；它走 35s socket 档。
5. **`bindingEvents` 不参与触发刷新**：web 单槽是「emit 无法抵达 usePlayer」的产物——KMP VM 直持 controller 直调（§4.4）；`bindingEvents` 留缝作域内专属通道。
6. **iOS `activate` 新增 `forceRefresh` 参**：P6 自愈既有同型口的透传复用（`resolveSlot(forceRefresh)`），非新机制。
7. **服务端 `keyword` 兜底不依赖**：客户端首载恒显式传派生词（web 同口径——`getUnlockCandidates` 调用点恒喂 `eff.keyword`）；服务端兜底只服务直调 API。

### 12.1 排除项（v1 non-goals——不在本批范围）

- 客户端不持久化媒体源绑定：绑定真本只在服务端 `song_unlock_manual`；客户端无绑定镜像表、无 Room/UserDefaults 存储。
- 不向服务端发送 URL 串：直绑解析纯本地，POST 只收 `source`+`mediaId`（服务端 `unlockManualPickBody` 严校，无 URL 字段）。
- 不解析 `av` 号与 `b23.tv` 短链（需出站跳解）；不新增第三方 provider（QQ/Spotify 等不在服务端契约内）。
- 不动歌词链路（`LyricsRepository`/`LyricPickerSheet`/`bindingEvents` 完全无关）、不动下载状态机与已下载文件、不动 `providerFallback` 自动链。
- 无写口自动重试/退避（用户驱动操作；429 只出文案）；picker 不预查连通性、不拦截离线打开。
- 不处理「非正播曲」的即时重取址——非 current 项留下次激活自然消费新绑（web 同口径）。
- 不引入新的全局 picker 单例/共享 VM——三入口各持实例。

### 12.2 上线假设（rollout）

- 服务端已部署 `2097546`（路由/存储/契约全在）；本端实现只消费既有端点，无联调新面。
- `DOWNLOAD_TOKEN` 若启用，客户端 `PROTECTED_SEGMENTS+="unlock"` 后即走既有 token 注入口径，无新鉴权代码。
- 无灰度开关——功能只对数值 id 曲出场菜单行，回退路径=不点「换源」。

---

## 13. 验收标准

1. 全部既有测试不回归；新测试矩阵 §8.1 全绿。
2. `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileKotlinIosSimulatorArm64` BUILD SUCCESSFUL；有模拟器环境 `:app:iosSimulatorArm64Test` 同绿。
3. 手动验收（开发侧）：数值曲开面板→候选池含 YT/B站 双源徽标+封面+时长差；改词重检幂等闸；直绑 BV/yt 链；pick 成功 toast + 面板关 + 正播曲原位换源续播（位/意图不丢）；解绑 toast + 回落自动链；POST 404 内联「该媒体源已失效或不可播」；429「请稍后再试」；busy 期全禁点+关窗熄；非数值曲菜单无「换源」行。
4. `bindingEvents` 在 pick/unbind 成功时发射（commonTest 断言），失败不发射。
5. `RequestPolicies`：两行 socket 档生效且 requestTimeout 档不命中、`needsToken` 写面命中、矩阵互斥断言表更新后仍绿。
6. [canonical KWFORM] 规则句在 `UnlockRepository.kt` 与 `SourcePickerViewModel.kt` 两处逐字在位且唯一可搜。
