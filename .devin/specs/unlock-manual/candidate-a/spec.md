# 候选 A 规格：歌曲音源换源（手动媒体源绑定）—— meowsync-android KMP 实施规格

> 自足性声明：本规格独立成立，不依赖任何会话上下文；服务端契约与 Web 行为均以
> meowsync（参考仓）已核验事实为准（服务端 `2097546` 手动解锁绑定后端 +
> `93d8612` Web 源挑选器；关键文件 `src/server/routes/unlock-manual.js`、
> `src/server/repositories/unlockManual.js`、`src/server/services/netease-api.js`、
> `src/server/lib/protected-write.js`、`src/shared/predicates.js`、
> `src/shared/contracts.js`、`src/api/music.js`、`src/components/SourcePicker.vue`、
> `src/composables/usePlayer.js`）。本候选不引用兄弟候选目录的任何内容。

- 目标仓：`/Users/meow/Code/meowsync-android`（KMP：commonMain 共用 UI/逻辑，
  androidTarget=`app/src/main/java`，iOS=`app/src/iosMain`，commonTest=`app/src/commonTest`，
  JVM 单测=`app/src/test`）
- 目标：为**网易云数值曲**提供「换源」——当自动解锁错配时，用户可手动绑定一个
  YouTube 或 Bilibili 媒体源；绑定/解绑成功后，若该曲正在播放则**原地保位重取址**。
- 非目标：不改自动解锁链；不支持 av 号/b23.tv 短链；不动歌词/已下载文件/外部源曲。

---

## 1. 服务端契约（已核验事实）

### 1.1 端点表

| 方法 | 路径 | 语义 | 限流 | 超时预算 |
|---|---|---|---|---|
| GET | `/unlock/candidates?id=<id>&keyword=<可选>` | youtube+bilibili 两源并发扇出挑选池；单源失败进 `errors[]` 随包下发、他源照常；**双源全灭 → 502**；keyword 缺席走 `song_detail`+`baseUnlockInfo` 兜底派生并回显实际用掉的词 | `unlock-cand` 20/min | Web 45s |
| GET | `/unlock/manual?id=<id>` | 当前手选绑定 `{code:200,hit:{source,mediaId,title,owner,durationSec,updatedAt}}`；未绑 → **404** `{code:404,message:'未绑定手选媒体源'}` | `unlock-manual` 30/min | 廉价库读 |
| POST | `/unlock/manual` body `{id,source,mediaId,title?,owner?,durationSec?}` | 先 `resolveById` 真取流验证（**30s 子预算**与请求 signal 合流）通过才落库；只存指针不存签名回链；落库后 `forgetSongUnlock` 清 60s 解锁缓存/判定簿/死簿 | `unlock-manual:write` 15/min（POST/DELETE 共享桶） | Web 35s（必须 >30s 验流预算） |
| DELETE | `/unlock/manual?id=<id>` | 幂等 200（没绑过也 200——「目标态=无绑定」已达成）+ `forgetSongUnlock` | 同写桶 15/min | 廉价库写 |

### 1.2 校验与状态码

- songId 闸：`NETEASE_ID_BOUNDED_RE = /^\d{1,20}$/`（刻意不复用 lyric-manual 的宽集——
  `bv_/yt_/qq_/file_` 曲不进解锁链）；过闸后 `normSongId = String(Number(id))` 归一
  前导零。**非法 id → 400**。
- mediaId 严校（SSRF 口径，服务端**永不接 URL 串**——粘贴解析全在客户端）：
  `youtube → YT_ID_RE = /^[A-Za-z0-9_-]{11}$/`；
  `bilibili → BVID_RE = /^BV1[0-9A-Za-z]{9}$/i`。
  非法 → 400；provider 无 `resolveById` 能力 → 400「该源不支持手动绑定」。
- POST 业务结局：
  - 验流产物无 `proof.url` → **404** `{code:404,message:'该媒体源已失效或不可播'}`；
  - `e.authRejected`（风控墙/会员墙凭据拒）→ **502** `源站凭据被拒（风控）`；
  - 其余验流异常 → **502** `媒体源验证失败`；
  - 成功 → `200 {code:200, hit:<权威行>}`（hit 含 `updatedAt`，title/owner 按
    `str(v,300)/str(v,200)` 截断，`durationSec` `>0` 时 `Math.round` 落库否则 null）。
- CSRF：POST/DELETE 过 `csrfOriginOk`（Origin 校验），403。
- `/unlock` 首段同时登记在 `lib/api-path.js` PREFIXES 与
  `protected-write.js` `PROTECTED_WRITE_PREFIXES`——**DOWNLOAD_TOKEN 部署下写口
  必须带 `x-download-token`**；GET 不受影响。
- 429 体形：`{code:429, message:...}` + HTTP 429。
- 499：请求 signal 断连（abort）归一 `c.body(null,499)`——客户端 CE 链路自然落空，
  不当作错误展示。
- 解锁链消费位：`resolveOne` 在 pyncmd 之后、首个具 `resolveById` 能力的自动源
  之前插 `'manual'` 虚拟步（`netease-api.js` 的「手动绑定插队步」）；绑定只服务**网易数值曲**；
  `purpose=playback` 验流即覆盖 download 共享语义；绑定存指针，回链每次现解。
- 候选字段：`{source, mediaId, title, owner, durationSec(number|null), cover(https绝对形|''),
  publishedTimeText?, channelId?}`，源组序下发（youtube 块→bilibili 块），
  **时长贴近排序在客户端做**。
- 回显：`{code:200, keyword, candidates, ...(errors.length ? {errors:[{source,msg}]} : {})}`。

---

## 2. 传输层规格

### 2.1 新文件 `core/model/Unlock.kt`（commonMain）

```kotlin
@Serializable data class UnlockCandidatesResponse(
    val code: Int,
    val keyword: String? = null,
    val candidates: List<UnlockCandidate> = emptyList(),
    val errors: List<UnlockSourceError> = emptyList(),   // 单源故障部行；双灭走 502 不在此列
)
@Serializable data class UnlockCandidate(
    val source: String,               // "youtube" | "bilibili"
    val mediaId: String,
    val title: String = "",
    val owner: String = "",
    val durationSec: Double? = null,  // 服务端可下发小数/缺席→null（展示态）
    val cover: String = "",           // https 绝对形；''=无封面
    val publishedTimeText: String? = null,
    val channelId: String? = null,
)
@Serializable data class UnlockSourceError(
    val source: String? = null,
    val msg: String? = null,
)
@Serializable data class ManualUnlockHit(
    val source: String? = null,
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Double? = null,  // 落库 INT；读口 Double 防御漂移
    val updatedAt: Long? = null,
)
@Serializable data class UnlockManualHitResponse(
    val code: Int,
    val hit: ManualUnlockHit? = null,
    // 平铺兜底位：POST 契约漂移成 hit 字段直铺体顶层的防御（web pickManualUnlock
    // 同款 `data.hit ?: data` 兜底）
    val source: String? = null, val mediaId: String? = null,
    val title: String? = null, val owner: String? = null,
    val durationSec: Double? = null, val updatedAt: Long? = null,
) {
    /** hit 对象优先、平铺兜底组 hit；source/mediaId 缺一即残行 → null（web 同口径） */
    val resolvedHit: ManualUnlockHit? get() = /* hit ?: flat-fields → ManualUnlockHit */
}
@Serializable data class UnlockManualPickBody(
    val id: String,                 // 网易数值串（服务端 Number 归一去前导零，客户端原样传）
    val source: String,             // "youtube" | "bilibili"
    val mediaId: String,
    val title: String? = null,      // 服务端 str(300) 权威截断——客户端不预截
    val owner: String? = null,      // 服务端 str(200)
    val durationSec: Int? = null,   // **zod .int() 闸**——客户端必须整秒归一（见 §3.4）
)
```

要点：`UnlockManualHitResponse.resolvedHit` 逻辑 = `hit ?: (source!=null&&mediaId!=null
时按平铺字段组 hit)`，结果再 `source&&mediaId` 双键校验——残行归 null。

### 2.2 `MeowSyncApi.kt` / `KtorMeowSyncApi.kt` 增量（commonMain，既有文件修改）

```kotlin
// ── 手选媒体源绑定（unlock-manual.js 契约）──
suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse
suspend fun manualUnlock(id: String): UnlockManualHitResponse
suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse
suspend fun unbindManualUnlock(id: String): OkResponse
```

Ktor 实现（占位 host 重写 + `apiCall`/`unwrap200` 信封链同既有四口 lyric 手选）：

- `unlockCandidates` → `client.get(placeholder("/unlock/candidates")) { parameter("id", id); keyword?.takeIf { it.isNotBlank() }?.let { parameter("keyword", it) } }`——`keyword` 可空缺席即不捎键（服务端自派生并回显；**UI 首载恒显式传派生词**，可空签名只为保直调通道）。
- `manualUnlock` → `get("/unlock/manual") { parameter("id", id) }`。
- `bindManualUnlock` → `post("/unlock/manual") { jsonBody(body) }`——写口经
  `needsToken` 自动注入 `x-download-token`（见 §2.3）。
- `unbindManualUnlock` → `delete("/unlock/manual") { parameter("id", id) }`。

`OkResponse` 复用既有模型（`{code}`）。

### 2.3 `RequestPolicies.kt` 增量（commonMain，既有文件修改）

| 位置 | 增量 | 论证 |
|---|---|---|
| `API_DOMAIN_SEGMENTS` | `+= "unlock"` | 文件自约「新增 API 域段须同步本表」——防未来 `/unlock/search` 一类撞名端点误吃 `UI_NETEASE_NAMES` 20s 反锚 |
| `timeoutForPath` | `last=="candidates" && prev=="unlock" → 45_000` | Web `getUnlockCandidates` timeout 45s——两源扇出最坏段；与 `/lyric/candidates` 45s 同型 |
| `timeoutForPath` | `last=="manual" && prev=="unlock" → 35_000` | **POST 35s 必须 > 服务端 30s 验流子预算**（web pick 同值）——否则客户端先断、服务端白验一发。矩阵按路径不分 method，GET/DELETE 廉价库读顺带同档无害 |
| `PROTECTED_SEGMENTS` | `+= "unlock"` | `needsToken(POST/DELETE)` 路径含段即注入 `x-download-token`——对账服务端 `PROTECTED_WRITE_PREFIXES` 的 `/unlock`（DOWNLOAD_TOKEN 部署+无会话裸写恒 401 的同型缺口）；GET 分支只认 stream owners，不受影响 |
| `requestTimeoutForPath` | **不加任何 unlock 行（显式决策）** | 矩阵按路径判定、不分 method：给 `/unlock/manual` 挂 20s 会**误杀 POST 的 35s 验流档**（Send 后起算的协程级 killer 在验流中途掐断）；给 `/unlock/candidates` 挂 20s 会截死合法的 45s 扇出。GET manual 因此不享 UI 直等硬顶——取舍：绑定读是廉价库读、socket 30s 默认档已封顶，开屏等待由 45s 候选主导，加 20s 无可感知收益而风险面实存（与 `/lyric/manual` 三路动词无 requestTimeout 覆写同口径） |

`isMediaPath` 不动（`/unlock` 非媒体流）；GET `_t` 反缓存注入默认覆盖，服务端忽略无害。

### 2.4 异常归一化矩阵（传输层 → 仓库层）

| 情形 | 传输层表现 | 仓库/VM 分诊 |
|---|---|---|
| HTTP 404（GET manual） | `ApiException(code=404, httpStatus=404)` | → `null`（未绑常态） |
| 体 `code:404`（GET manual，200 体内） | 正常反序列化 | → `null`（契约漂移防御，web 同口径） |
| HTTP/体 404（POST） | ApiException / `resp.code==404` | → `MediaUnavailable`（内联留窗） |
| HTTP/体 502 | 同上 | → `VerifyRejected`（toast：验证失败/凭据被拒） |
| HTTP/体 429 | 同上（`retryAfterMs` 可选透传） | → `RateLimited`（toast：稍后再试） |
| 网络 IO/超时 | `IOException`/`HttpRequestTimeoutException` | 候选→`loadError`；写口→`Failed` toast |
| `CancellationException` | — | **恒外抛**（切歌/关窗取消不吞不误报） |

`ApiException` 既有 `{code, httpStatus, message, retryAfterMs}` 面直接消费——
HTTP 非 2xx 由 Ktor `apiCall` 抛 `ApiException(httpStatus=status)`；200 体内 `code!=200`
由 repo 判（unlock 三口均非 `unwrap200` 信封直连——POST/DELETE 体 code 由 repo 显式判，
因 404/429/502 需细分而非统一抛）。

---

## 3. `UnlockRepository`（**新设**，不并入既有 repo）

### 3.1 文件与签名

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/unlock/UnlockRepository.kt`

```kotlin
class UnlockRepository(
    private val api: MeowSyncApi,
    private val json: Json,
) {
    private val _bindingEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /** 换绑事件（trackId）——仅写成功后 emit；播放刷新消费见 §8 */
    val bindingEvents: SharedFlow<String> = _bindingEvents.asSharedFlow()

    /** 候选池：整池失败（非 2xx / code!=200 / 网络 / 超时 / 双灭 502）外抛；CE 外抛 */
    suspend fun candidates(trackId: String, keyword: String): UnlockCandidatesOutcome

    /** 绑定读口：HTTP 404 与体 code:404 双查归 null；残行归 null；CE 外抛 */
    suspend fun manualBinding(trackId: String): ManualUnlockHit?

    /** 点名绑定：成功后 emit(trackId)；CE 外抛 */
    suspend fun pick(trackId: String, feed: UnlockPickFeed): UnlockPickOutcome

    /** 解绑：成功后 emit(trackId)；CE 外抛 */
    suspend fun unbind(trackId: String): UnlockUnbindOutcome
}
```

```kotlin
data class UnlockCandidatesOutcome(
    val keyword: String,                        // 服务端回显实际用掉的词
    val candidates: List<UnlockCandidate>,
    val errors: List<UnlockSourceError>,        // 单源故障部行（可空）
)
data class UnlockPickFeed(
    val source: String, val mediaId: String,
    val title: String? = null, val owner: String? = null,
    val durationSec: Double? = null,            // 展示态秒（可为小数）；写体 Int 归一
)
sealed interface UnlockPickOutcome {
    data class Bound(val hit: ManualUnlockHit) : UnlockPickOutcome
    data object MediaUnavailable : UnlockPickOutcome   // 404
    data object VerifyRejected : UnlockPickOutcome     // 502（验证失败/凭据被拒）
    data object RateLimited : UnlockPickOutcome        // 429
    data class Failed(val message: String? = null) : UnlockPickOutcome
}
sealed interface UnlockUnbindOutcome {
    data object Ok : UnlockUnbindOutcome
    data object RateLimited : UnlockUnbindOutcome
    data class Failed(val message: String? = null) : UnlockUnbindOutcome
}
```

### 3.2 新设论证（为什么不动 `LyricsRepository` / `MusicRepository`）

- `MusicRepository` 是 netease 动态代理**信封层**（白名单+`unwrap200`），无会话态、
  无事件流——unlock 需要写后簿记（`bindingEvents` emit）与 404/429/502 细分结果型，
  塞进去会把信封层拖成域层。
- `LyricsRepository` 是**词域**装订线：其 `bindingEvents` 消费者是词面热重载
  （`LyricsViewModel` 收 id → `load(track)` 重取词）。媒体源绑定与词绑定**属主键同空间
  （trackId）但链不同**——共用同一事件流会让「换源」误触歌词重载、「换词」误触
  取址重解析，双向假阳性。故新设 `UnlockRepository.bindingEvents`（同型 SharedFlow
  先例，trackId 载荷），两域事件通道物理隔离。
- 例外归类：`candidates` 整池失败外抛（与 lyric repo 归一空池**不同**——本 UI 有
  「检索失败重试」态，必须区分空池与故障）；`manualBinding` 404 双查归 null、其余
  非 CE 异常外抛（web api 层同语义；VM 侧 `runCatching` 归一 null，见 §5）；
  CE 恒外抛不吞。

### 3.3 写路径细节

- `pick`：`api.bindManualUnlock(UnlockManualPickBody(id=trackId, source, mediaId,
  title, owner, durationSec = feed.durationSec?.takeIf{it>0}?.roundToInt()))`——
  **客户端整秒归一**（zod `.int()` 闸：候选 `durationSec` 可能是小数，原样上会 400；
  `roundToInt` 与服务端 `Math.round` 同口径）。`resp.code==200 && resolvedHit!=null`
  → `_bindingEvents.emit(trackId)` → `Bound`；体 404/429/502 与 ApiException
  httpStatus 同码位双查 → 对应 outcome；其余 → `Failed`。
- `unbind`：`resp.code==200` → emit + `Ok`；429 → `RateLimited`；其余非 CE 异常/非 200
  → `Failed`。
- 双保险闸：三方法入参 `require(NETEASE_ID_BOUNDED_RE.matches(trackId))` →
  `IllegalArgumentException`（服务端本就 400——本地早拒省一跳；闸源见 §4.4）。

---

## 4. `MediaLinkParse.kt`（新文件，commonMain，纯函数零 IO，JVM 可测）

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/unlock/MediaLinkParse.kt`

### 4.1 `parseMediaLink(input: String): ParsedMediaLink?`

```kotlin
data class ParsedMediaLink(val source: String, val mediaId: String)

val BVID_IN_TEXT_RE = Regex("BV1[0-9A-Za-z]{9}", RegexOption.IGNORE_CASE)
val YT_ID_RE        = Regex("^[A-Za-z0-9_-]{11}$")
val YT_URL_RES = listOf(
    Regex("(?:youtube(?:-nocookie)?\\.com|music\\.youtube\\.com)/(?:watch\\?[^ ]*?\\bv=|shorts/|embed/|live/|v/)([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
    Regex("youtu\\.be/([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
    Regex("[?&]yt=([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
)
```

算法（与 web `SourcePicker.bindDirect` + `lib/url.js extractYouTubeId` 同口径）：

1. `s = input.trim()`，空 → null。
2. **BVID 优先**：`BVID_IN_TEXT_RE.find(s)` 命中 → `ParsedMediaLink("bilibili",
   hit.value.replaceFirst(Regex("^bv", IGNORE_CASE), "BV"))`——只正前缀
   （`/i` 宽松形收下小写 `bv1xxx`，但后 9 位是大小写敏感的编码串**不动**；
   服务端 BVID_RE 亦 `/i` 前缀宽松）。
3. YouTube 抽取（`extractYouTubeMediaId`）：依次扫 `YT_URL_RES`——
   `watch?v=`、`shorts/`、`embed/`、`live/`、`v/`、`youtu.be/`、`?yt=`/`&yt=`；
   命中 → `ParsedMediaLink("youtube", id)`。
4. 裸串：`YT_ID_RE.matches(s) && s.any { !it.isDigit() }` → youtube——
   **11 位纯数字拒收**（防数字串误判；BV 已在步骤 2 先行吃掉 BV 形态）。
5. 其余 → null。**不解析 av 号、b23.tv 短链**（跳解需出站，本批不做——同 web）。

### 4.2 `deriveUnlockKeyword(track: Track): String`

```kotlin
// [canonical] name - artists.join(' / ')，artists 空回落裸 name
fun deriveUnlockKeyword(track: Track): String {
    val artists = track.ar.mapNotNull { it.name?.takeIf(String::isNotBlank) }
    return if (artists.isEmpty()) track.name else "${track.name} - ${artists.joinToString(" / ")}"
}
```

- **[canonical] 行必须逐字节复制**到所有引用该规则的文件注释首行
  （`MediaLinkParse.kt`、`SourcePickerViewModel.kt` 调用处）——与服务端
  `baseUnlockInfo` 同一公式源，不复制不引 AI 规整。
- artists 源 = `track.ar` 的 `name` 列表滤空白；**绝不**消费 `artistsText`
  （其「未知艺术家」展示哨兵恒不喂词——服务端同样只用原始 ar 元数据）。
- 本闸只服务网易数值曲，`bilibili`/`youtube`/`qq`/`file` provider 元字段不参与派生。
- UI **首载与每次检索都显式传该词**（服务端 keyword 在场跳过 `song_detail`
  兜底派生，零多一跳；回包 `keyword` 回显校正展示锚）。

### 4.3 `isUnlockEligible(trackId: String): Boolean`

```kotlin
fun isUnlockEligible(trackId: String): Boolean = NETEASE_ID_BOUNDED_RE.matches(trackId)
```

所有「换源」入口/VM 闸共用此口——`qq_`/`bv_`/`yt_`/`file_` 与超长数值（>20 位，
服务端必 400）一律不入流。

### 4.4 `IdPrefixes.kt` 增量（commonMain，既有文件）

`+= val NETEASE_ID_BOUNDED_RE = Regex("^\\d{1,20}$")`——服务端同名闸的客户端镜像
（`NETEASE_ID_RE=^\d+$` 宽松形保持不动——它服务播放解析等更宽场景）。

---

## 5. `SourcePickerViewModel`（新文件，commonMain）

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/SourcePickerViewModel.kt`

### 5.1 形态

```kotlin
class SourcePickerViewModel(
    private val unlock: UnlockRepository,
    private val queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val serverUrlStore: ServerUrlProvider,   // proxiedCoverUrl 用
    private val appScope: CoroutineScope,            // DI 域公共 scope（LyricsViewModel 同款）
) : ViewModel() {

    sealed interface SourcePickerState {
        data object Closed : SourcePickerState
        data object Loading : SourcePickerState      // 首开在途（候选+绑定并发）
        data class Ready(
            val trackId: String,
            val keyword: String,                           // 检索框现值
            val defaultKeyword: String,                    // 默认派生锚（服务端回显校正）
            val lastFeedManual: Boolean,                   // 末次检索是否手动词（空态分口径）
            val candidates: List<UnlockCandidate>,         // 原始扇出序；贴近排序在 UI 层做
            val bound: ManualUnlockHit?,
            val errors: List<UnlockSourceError> = emptyList(),
            val busy: Boolean = false,                     // pick/unbind 在飞
            val searching: Boolean = false,                // 重检索在飞（保窗不清屏）
            val loadError: Boolean = false,                // 候选整池失败 → 失败态+重试钮
            val pickError: String? = null,                 // 404 内联（role=alert 等价位）
        ) : SourcePickerState
    }
    val pickerState: StateFlow<SourcePickerState>
    val notice: Flow<String>          // Channel(BUFFERED).receiveAsFlow 同款 toast 通道
    fun coverUrl(c: UnlockCandidate): String? = proxiedCoverUrl(c.cover, serverUrlStore)
}
```

### 5.2 方法语义

- `openPicker(track: Track)`：非 `Closed` 直接拒（连点不双发）；
  `!isUnlockEligible(track.id)` → no-op（双保险闸）；否则记 `openTrackId/track 快照`
  → `Loading` → `viewModelScope.launch`：**并发** `async{candidates}` +
  `async{manualBinding}`（web `Promise.all` 同款）；keyword 初值 =
  `deriveUnlockKeyword(track)` 且显式传给 candidates。结果落地守卫：态仍 `Loading`
  且 `trackId` 匹配才写 `Ready`，迟到结果丢弃（关窗/切曲竞态）。
  - candidates 成功 → `Ready(trackId, keyword=derive, defaultKeyword=resp.keyword
    .ifBlank{derive}, lastFeedManual=false, candidates=resp.candidates,
    bound=<manual 结果>, errors=resp.errors)`；
  - candidates 失败（含 502 双灭/网络/超时）→ `Ready(..., candidates=[],
    bound=<manual 结果>, loadError=true)`（保窗给重试钮，web loadFailed 同型）；
  - manualBinding 任何非 CE 异常 → `bound=null`（「读不到绑定=未绑」不挡挑选）。
- `dismissPicker()` → `Closed`（取消在飞 load/search：持有 Job 句柄 cancel）。
- `onKeywordEdit(kw)`：`Ready` 下 `copy(keyword=kw)`（输入态单源化）。
- `runSearch()`：取 `Ready.keyword.trim()`；与 `lastFeed` 同口径（`keyword 同串 &&
  同 manual 形态 && !loadError`）幂等跳闸（web 同）；否则 `searching=true`、
  `pickError=null`，`candidates` 成功 → `copy(candidates, errors, searching=false,
  loadError=false, lastFeedManual=keyword!=defaultKeyword)`，**默认口径回包才校正
  `defaultKeyword`**（手动词回显不回灌默认锚——web 同口径）；失败 →
  `searching=false` + 保留旧候选 + notice「媒体源检索失败」。
- `resetKeyword()`：`copy(keyword=defaultKeyword)` **并立即**以默认词重检
  （回填+检索一体，非只填不搜——web `resetSearch` 同语义）。
- `pick(candidate: UnlockCandidate)`：`busy` 闸（连点第二发直接拒）→
  `copy(busy=true, pickError=null)` → repo `pick(trackId, UnlockPickFeed(source,
  mediaId, title, owner, durationSec))` →
  - `Bound` → notice `"已绑定 ${sourceBadge(source)} 媒体源"` → `Closed`
    （repo 已 emit → §8 刷新链）；
  - `MediaUnavailable` → `copy(busy=false, pickError="该媒体源已失效或不可播")`（内联留窗）；
  - `VerifyRejected` → `copy(busy=false)` + notice「媒体源验证失败或源站凭据被拒」；
  - `RateLimited` → `copy(busy=false)` + notice「请求太频繁，稍后再试」；
  - `Failed` → `copy(busy=false)` + notice（`message ?: "绑定媒体源失败，请稍后再试"`）。
- `bindDirect(input: String)`：`parseMediaLink(input)` → null →
  `copy(pickError="无法识别的链接或 ID")`（内联留窗，web 同文）；命中 → 走 `pick`
  同一通道但 `UnlockPickFeed(source, mediaId)` 不带 title/owner/durationSec
  （服务端存空串快照，读口 UI 回落 mediaId——web 同）。
- `unbind()`：`busy` 闸 → repo `unbind` →
  `Ok` → notice「已恢复自动匹配」+ `Closed`（web applied+close 同型——**与词选窗
  保窗不同，本窗绑/解都关**）；
  `RateLimited` → busy 复位 + notice「请求太频繁，稍后再试」；
  `Failed` → busy 复位 + notice「操作失败，请稍后再试」。
- 切曲清态：`init` 内 collect `queueManager.queueState` 的 `current?.track?.id`
  去重流——**picker 绑定曲恰是上一首正播曲**（`openTrackId == 旧 current.id &&
  旧 != 新`）→ `Closed`。非正播曲上开的窗不切（「提前修未播曲」是合法流——
  与 lyric picker 恒关的差集刻意保留：本窗绑的是菜单快照曲不是正播曲）。
- `init` 内 collect `unlock.bindingEvents`：`queueState.value.current?.track?.id
  == id` → `resolver.invalidate(id)` → `queueManager.refreshTrackSource(id)`
  （§8 完整链）。

---

## 6. `SourcePickerSheet` UI（新文件，commonMain）

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/SourcePickerSheet.kt`

结构镜像 `LyricPickerSheet.kt`（`PixelBottomSheet` 纸面底 + Column 分槽），
构件全部复用 `ui/pixel` 件（**不新增像素资产**）：

| 槽位 | 构件 | 规格 |
|---|---|---|
| 标题 | `PixelText` | 「手动选择播放源 · `{track.name}`」 |
| 检索行 | `PixelTextField`(value=state.keyword, IME=Search→`runSearch`，placeholder「搜索 YouTube / B 站…」) + `PixelButton`「检索」 | busy/searching 期 `enabled=false`；`keyword != defaultKeyword` 时同行右侧露小号文本钮「恢复默认」→ `resetKeyword` |
| 部分源失败横幅 | `PixelTag`/`PixelText`(icon `PixelIcons.WarningDiamond`) | `errors.isNotEmpty()` → 「部分源检索失败：{errors 的 source 列表顿号连}」；`contentDescription` 带 msg 明细 |
| 列表区 | `LazyColumn`/`Column` | `Loading`/`searching` → `PixelLoader`；`loadError` → 「媒体源候选查询失败」+ `PixelButton`「重试」→ `runSearch`；空池 → `PixelEmptyState`（文案分口径：手动词→「`{kw}`没有候选媒体源」，默认→「YouTube / B 站都没有这首歌的候选媒体源」） |
| 候选行 | `PixelListItem` 同盒 | 封面 `AsyncImage`(vm.coverUrl(c)，48dp，contentDescription="源封面"；空/裂图 → `PixelIcons.Note` 占位块) + 源徽标 `PixelTag`（`YT`/`B站`，未知源取前三位大写） + 标题 `title ?: （无标题）` + ` — owner` + `当前绑定` 小标（source+mediaId 双键全中 bound 才亮） + meta 行：`formatTime(durationSec)` mm:ss + `publishedTimeText` + **时长差徽标**（见下） |
| 时长差 | `PixelTag` | `diff=|durationSec - track.durationMs/1000|`；缺失不显示；`diff≤3s` → 「时长相近」强调色，否则 `±{roundToInt}s` |
| 候选排序 | UI 纯函数 `sortByDurationProximity(cands, trackDurationSec)` | `|c.durationSec - base|` 升序；`durationSec`/`base` 缺席殿后；平手保扇出源序（`sortedBy` 稳定）。放 `SourcePickerSheet.kt` 顶层 `internal`——JVM 可测 |
| 直粘行 | `PixelTextField`(placeholder「粘贴 B 站 BV 号 / YouTube 链接…」) + `PixelButton`「直绑」 | → `bindDirect`；busy 期禁用 |
| 内联错误 | `PixelText` | `pickError != null` 时显示（`Modifier.semantics{ liveRegion }` 等价物），列表下方 |
| 当前绑定行 | 区块 | `bound != null` → 「当前绑定：{badge} {sourceName} · {title ?: mediaId}{owner 在场 ` — owner`}{title&&mediaId 在场 `（mediaId）`}」+ `PixelButton`「恢复自动匹配（解除手动绑定）」→ `unbind` |
| busy 覆盖 | 全窗 | `busy` 期所有动作 `enabled=false` + 列表 alpha 0.38（web `dialog-lock` 同型）；**busy 期 onDismiss 拒收**（`PixelBottomSheet` dismiss 回调包闸） |

a11y `contentDescription` 清单：候选行自报「{sourceName} 候选：{title} — {owner}」
（当前绑定加标）、封面「源封面」、检索/重试/直绑/恢复自动匹配/关闭各钮具名。
`sourceBadge`：youtube→`YT`、bilibili→`B站`、未知→前三位大写；
`sourceName`：youtube→`YouTube`、bilibili→`B站`、未知→badge 兜底（web
`SOURCE_BADGE`/`SOURCE_NAME` 同表）。

宿主装配（Compose）：`SourcePickerSheet(track, state=vm.pickerState.collectAsState().value,
onKeywordEdit, onSearch, onReset, onPick, onDirect, onUnbind, onDismiss=vm::dismissPicker)`；
`notice` 经宿主 `PixelSnackbarHost` 收集（LyricsViewModel.notice 同款收口）。

---

## 7. 入口接线（`TrackMenuSheet` + 宿主集决策）

### 7.1 `TrackMenuSheet.kt` 增量（ui/components，既有文件）

- 形参尾加 `onSwitchSource: (() -> Unit)? = null`；非 null 时渲染菜单行
  `PixelIcons.Refresh` + 「换源」（行位：「下载」之后、destructive 行之前）；
  点击 = 先 `onDismiss()` 再 `onSwitchSource()`（菜单收口才弹 picker）。
- 可见性判定**不**内嵌正则闸——宿主决定传不传（`onRemove`/`onMoveUp` 同款
  nullable-callback 惯例）；宿主侧统一 `isUnlockEligible(track.id)` 判。

### 7.2 宿主集（本批接 3 处，TrackRow 论证不挂）

| 宿主 | 文件 | 接线 |
|---|---|---|
| PlayerScreen（**必选**） | `feature/player/PlayerScreen.kt` | 曲菜单 `TrackMenuSheet` 增 `onSwitchSource = if (isUnlockEligible(track.id)) ({ sourceTarget = track }) else null`；挂 `koinViewModel<SourcePickerViewModel>()` + `sourceTarget?.let { SourcePickerSheet(track=it,…) }` |
| MiniPlayer | `feature/player/MiniPlayer.kt` | 同上（长按菜单曲恒=正播曲） |
| QueueScreen | `feature/player/QueueScreen.kt` | 同上（队列表菜单可对**非正播**曲开窗——提前修未播曲合法流） |
| **TrackRow/TrackMenuButton（不挂）** | `ui/components/TrackRow.kt` | `onSwitchSource` 走默认 null 不接线。论证：①该菜单散落在歌单/搜索/历史/资料库等**多宿主屏**，每处都要挂 VM+sheet+快照态，改动面远超入口收益；②换源的真实痛点是「正在放的声音不对」——发现错配的时刻曲已在队/在播，三处接线已全覆盖该路径；③对既未入队又非正播的库曲手动绑定**无消费场景**（绑定消费点在解锁链=播放/下载时）；④接口形参预留 null 默认，未来加挂零签名变更 |

VM 实例归属：各宿主 `koinViewModel<SourcePickerViewModel>()` 各持一份
（picker 态天然 per-screen；track 是 open 入参不是 VM 态——跨屏复用无脏态）。

---

## 8. 播放重解析链（bind/unbind → 正播同曲保位重取址）

### 8.1 `StreamUrlResolver.kt` 增量（既有文件）

```kotlin
/** 手动换绑失效口：逐出本曲全部正缓存键（br/host 两维全清——"trackId|br|host"
 *  前缀匹配）。写成功后才该调（失败调用无害但白逐）。suspend（cacheMutex）。 */
suspend fun invalidate(trackId: String) {
    cacheMutex.withLock {
        resolveCache.keys.toList()
            .filter { it.startsWith("$trackId|") }
            .forEach(resolveCache::remove)
    }
}
```

不复用 `forceRefresh`：它是**单键**逐出（本 br/本 host），换绑后别的档/别的服
键同样陈——必须曲级全清。

### 8.2 `QueuePlayer.kt` 增量（接口，commonMain）

```kotlin
/** 重建 index 槽位物化媒体项（队列结构/邻位不变）——换源/自愈「保位重解析」原语。
 *  index==currentIndex 触发重新解析：android replaceMediaItem 重建 MediaSource
 * →DataSource.open 走 resolve 链；iOS 清槽物化+activate(forceRefresh)。
 *  positionMs 为调用方捕获的保位锚——本原语不承诺保位，位置/意图恢复见
 *  QueueManager.refreshTrackSource。 */
fun replaceItem(index: Int, item: QueueItem, positionMs: Long)
```

### 8.3 `QueueManager.kt` 增量

```kotlin
/** 换绑后同曲正播刷新：仅当 trackId==current.track.id——捕获位与意图→
 *  重建当前项→seek 回位→意图复写。非正播曲不动（下次播放自然消费）；
 *  player 缺席零成本（缓存已逐出，attach 后解析即吃新绑定）。 */
suspend fun refreshTrackSource(trackId: String) = mutex.withLock {
    val s = store.state
    val cur = s.current ?: return@withLock
    if (cur.track.id != trackId) return@withLock
    val p = player ?: return@withLock
    val pos = p.positionMs
    val intent = shouldBePlaying
    p.replaceItem(s.currentIndex, cur, pos)
    p.seekToPosition(pos)
    if (intent) p.play() else p.pause()
    refreshPlayback()
}
```

### 8.4 平台实现

- **Android `ExoQueuePlayer`**（`app/src/main/java/.../core/playback/ExoQueuePlayer.kt`）：
  `player.replaceMediaItem(index, mediaItemMapper.toMediaItem(item.track))`
  （media3 `replaceMediaItem` 重建当前 MediaSource→`ResolvingDataSource.open`→
  `resolver.resolve` 正常腿——**这就是必须先 `invalidate()` 的原因**：缓存命中会
  直接喂回旧链）；`positionMs` 形参本端不消费（保位由 QM 的 `seekToPosition` 收口，
  不押 media3 版本的位保持行为）；播放意图/pWR 本就连续。
- **iOS `IosQueuePlayer`**：
  - `Slot.queueItem` `val→var` 化；
  - `activate(index, positionMs, forceRefresh: Boolean = false)` 增参透传到
    `resolveSlot(slot, gen, forceRefresh)`（复用 P6 自愈同款刷新腿）；
  - `replaceItem`：`slot.queueItem=item`；`slot.playerItem=null`、`terminalUri=null`、
    `failed=false`、`linkHealed=false`、`healInFlight=false`；`index!=logicalIndex` →
    仅清物化（下次激活自然消费新绑定）；`index==logicalIndex` →
    `unloadCurrentItem()` + `activate(index, positionMs, forceRefresh=true)`——
    走「未物化支」：BUFFERING→`resolveSlot`（resolver 缓存已逐出+forceRefresh 双保险）→
    `loadSlot` 按 `pendingSeekMs` 续位+`applyPlayWhenReady` 复意图。
- **FakeQueuePlayer**（commonTest `PlaybackFakes.kt`）：记
  `replaceItem(i,pos)` 进 ops/rec、镜像 `items[i]=item`；`i==currentIndex` →
  `positionMs=0`、ENDED 出 ENDED 且 `endedIsFailure=false`（复位语义——QM 的
  seekToPosition/意图复写随后落，钉测断言序）。

### 8.5 触发序与边界

```
VM pick/unbind 成功 → repo._bindingEvents.emit(trackId)     （写后簿记）
  → VM bindingEvents collect（viewModelScope/Main）
  → 闸：queueState.value.current?.track?.id == trackId      （正播同曲才动）
  → resolver.invalidate(trackId)                            （曲级缓存全清，先序）
  → queueManager.refreshTrackSource(trackId)                （mutex；保位重解）
```

- **非正播曲**：emit 后闸不过 → 零播放面动作；`invalidate` 也不调（曲级缓存里
  若有该曲旧链仍可在 60s TTL 内被下次播放吃到——**可接受**：web 同语义，
  下次 resolve 时服务端绑定已生效，60s 窗口只是自然收敛；若想严格，
  可在 collect 里先 invalidate 再判 current——本规格采「先 invalidate 再判」：
  `resolver.invalidate(id)` 恒执行、`refreshTrackSource` 仅 current 命中——
  成本=一次 map 过滤，语义更干净）。
- 边界：ENDED 位上换绑 → replace 出新 item→seek 近尾→意图 false 保停（与 web
  `seekTime=currentTime, autoplay=isPlaying` 同型，不特殊化）。
- **歌词/下载不受影响**：bindingEvents 只喂取址链——`LyricsRepository` 事件隔离；
  已下载文件/任务零动作（本地完成件短路在 resolve 缓存之前，绑不绑不碰盘；
  未来新下载走服务端 `purpose=download` 共享解锁链自然吃绑定，本端下载链
  `ApiDownloadPlanResolver` 零改动）。
- Web 对照：usePlayer `notifyUnlockManualChange` → `playSong(song,
  preserveContext, seekTime=currentTime, autoplay=isPlaying)`——本链等价物。

---

## 9. DI 接线清单

| 位置 | 增量 |
|---|---|
| `app/src/main/java/.../di/PlaybackModule.kt` | `single { UnlockRepository(api = get(), json = get()) }`（挂 `LyricsRepository` 同侧——域单体归 playback 模块） |
| `app/src/main/java/.../di/ViewModelModule.kt` | `viewModel { SourcePickerViewModel(unlock = get(), queueManager = get(), resolver = get(), serverUrlStore = get(), appScope = get(applicationScopeQualifier)) }`（参数名按 LyricsViewModel 现有注册口径对齐） |
| `app/src/iosMain/.../di/IosModules.kt` | 两处同型镜像（`LyricsRepository` 注册行同款邻位） |

`StreamUrlResolver`/`QueueManager`/`ServerUrlProvider`/`applicationScopeQualifier`
均为既有 single——零新构造面。

---

## 10. 错误与边角矩阵

| 情形 | 落点 |
|---|---|
| POST 404 | `pickError="该媒体源已失效或不可播"` 内联留窗 |
| POST 502 | notice「媒体源验证失败或源站凭据被拒」留窗 |
| POST/DELETE 429 | notice「请求太频繁，稍后再试」 |
| 候选 `errors[]` | 部分源失败横幅，不挡列表 |
| 候选双灭 502/网络/超时 | `loadError` 失败态 + 重试钮 |
| 裸粘 av 号 / b23.tv / 脏串 | `pickError="无法识别的链接或 ID"` 内联 |
| 11 位纯数字裸串 | 同上（拒作 YouTube id） |
| busy 连点 | 第二发在入口直接拒（VM 闸+UI disabled 双保险） |
| 开窗后切曲 | picker 绑旧正播曲 → `Closed`；绑非正播曲 → 不切 |
| 无 serverUrl / 离线 | 传输异常 → `loadError`（统一失败态+重试，不崩不白屏） |
| qq_ / bv_ / yt_ / file_ 曲 | `isUnlockEligible` 全闸——菜单行不渲染、VM no-op、repo require 早拒 |
| >20 位数值 id | 同上闸（服务端必 400，本地先拒） |
| 迟到异步结果 | `Loading` 态+trackId 双守卫丢弃；`Ready` 期 search 结果写前查 searching 标记位不串档 |
| CE 取消 | 全链外抛（切歌/关窗不打 toast 不误报） |
| 歌词行为 | 零影响（事件通道隔离，§3.2） |
| 已下载文件 | 零影响（本地短路在缓存前，不触发重下载） |

---

## 11. 测试规格

### 11.1 `app/src/test/.../core/unlock/MediaLinkParseTest.kt`（新，JUnit4）

- BV 优先：含 BV 与 yt= 双形态的串 → bilibili；小写 `bv1xxx` → 前缀归 `BV`，后 9 位原样。
- YouTube URL 形态：`watch?v=`（带多参）/ `shorts/` / `embed/` / `live/` / `v/` /
  `youtu.be/` / `?yt=`/`&yt=` / `music.youtube.com` / `youtube-nocookie.com` 全命中。
- 裸 YT id：合法 11 位含非数字 → youtube；**纯数字 11 位拒收**；10/12 位拒收；
  非法字符拒收。
- av 号 / `b23.tv` 短链 / 普通文本 / 空串 → null。
- `deriveUnlockKeyword`：ar 多名字 `joinToString(" / ")`；ar 空/全空名 → 裸 name；
  ar.name 为「未知艺术家」时**仍按真值派生**（哨兵来自 artistsText 不来自 ar——
  验证不传哨兵的口径用「ar 空但 artistsText='未知艺术家'」形 Track 断言裸 name）。
- `isUnlockEligible`：`"123"`→true、`"qq_x"`/`"bv_.."`/`"yt_.."`/`"file_.."`→false、
  21 位数值→false。

### 11.2 `app/src/test/.../core/unlock/UnlockRepositoryTest.kt`（新）

FakeMeowSyncApi 加 unlock 四 handler（见 11.6 测试基建）：

- `candidates`：code!=200 抛；成功回 `{keyword,candidates,errors}` 原样透传
  （errors 部行不翻整池）；CE 外抛。
- `manualBinding`：HTTP 404 ApiException→null；200 体 code:404→null；hit 缺
  source/mediaId→null；平铺形态组 hit；code!=200 非 404 抛；IO/CE 外抛。
- `pick`：code200+hit→`Bound`+`bindingEvents` 收到 id；404/502/429→对应 outcome
  **不 emit**；IO→`Failed`；`durationSec=225.6`→体 `durationSec=226`（断言 body 整秒）。
- `unbind`：200→`Ok`+emit；429→`RateLimited`；500/IO→`Failed`；均不 emit 于失败。
- 三方法 `require` 闸：非 bounded id → `IllegalArgumentException`。

### 11.3 `app/src/test/.../feature/player/SourcePickerViewModelTest.kt`（新，Robolectric）

装配法对齐 `LyricsViewModelPickerTest`（单 scheduler 三向共享、`runVmTest`
收尾杀 viewModelScope、`qm.playQueue` 直驱 current）：

- `openPicker`：双发并发拉（assert api.calls 两口齐）、bound 命中/404→null、
  Loading 同步可观测、非 Closed 重入闸、非数值曲 no-op 零调用。
- `runSearch`：词改动重检（keyword 透传）、同口径幂等跳闸、默认回包校正
  `defaultKeyword`（手动词回显不回灌）、失败保旧候选+notice。
- `resetKeyword`：回填+立即以默认词重检一体。
- `pick`：成功→`已绑定 X 媒体源`+Closed+bindingEvents 驱动（FakeQueuePlayer.ops
  含 `replaceItem`/`seekToPosition`——**仅当该曲正播**；非正播 ops 无刷新序）；
  404→pickError 内联留窗；502/429→notice 分诊；busy 连点单发。
- `bindDirect`：脏串→pickError「无法识别的链接或 ID」零 API 调用；
  BV 小写→`bindManualUnlock` 断言 `mediaId` 前缀 BV。
- `unbind`：Ok→「已恢复自动匹配」+Closed；失败保窗 busy 复位。
- 切曲：开窗绑正播曲→playQueue 换曲→`Closed`；开窗绑非正播曲→换曲不切。

### 11.4 传输/策略（既有文件增补）

- `app/src/test/.../core/network/TimeoutInterceptorTest.kt`：
  `/unlock/candidates`→45000、`/unlock/manual`→35000、无 requestTimeout 命中
  （`requestTimeoutForPath("…/unlock/manual")==null`、`…/unlock/candidates==null`）、
  `needsToken("POST",["unlock","manual"])==true`、`needsToken("GET",…)==false`、
  API_DOMAIN 反锚不漏（`/unlock/search` 等撞名末段不吃 20s）。
- `app/src/test/.../core/network/ApiContractTest.kt`（或 `MeowSyncTransportTest`）：
  四端点路径/query/体形状契约（`keyword` 空不捎键、POST body 键集、DELETE query id）。

### 11.5 播放面（commonTest + test 增补）

- `app/src/commonTest/.../core/playback/QueueManagerTest.kt` 增补（或新
  `TrackSourceRefreshTest.kt`）：`refreshTrackSource`——同曲才动（异曲零 ops）、
  `replaceItem`→`seekToPosition(pos)`→意图复写序（FakeQueuePlayer.ops 断言+pos 保持+
  `playWhenReady` 保持）、player 缺席零成本、空队零成本。
- `app/src/test/.../core/playback/StreamUrlResolverCacheTest.kt` 增补：
  `invalidate` 清本曲全键（同曲异 br/host 键齐清）不动他曲键；成功后 resolve 重打
  全链（handler 计数）。
- iOS 验证：无 iOS 专属 JVM runner——`iosSimulatorArm64Test` 跑 commonTest 同
  （`FakeQueuePlayer` 共用）；`IosQueuePlayer.replaceItem` 以 common 契约+静态平审
  收口，文档注「IosQueuePlayer 实机路径需真机冒烟」列入验收注意点。

### 11.6 测试基建变更

- `commonTest/.../core/playback/PlaybackFakes.kt`：`FakeMeowSyncApi` +4 handler
  （`unlockCandidates/manualUnlock/bindManualUnlock/unbindManualUnlock`，默认
  `error("unexpected …")`，calls 记账）+ `FakeQueuePlayer.replaceItem` 实现。
  **本文件为顺序接缝**（见 §13）。
- `app/src/test/.../core/network/Fakes.kt`（`StubMeowSyncApi`）与
  `app/src/test/.../feature/TestFakes.kt`（`FakeMeowSyncApi`）：+4 stub
  （`error("unused")`/`error("unexpected")`）——接口实现面同批补齐否则编译红。
- `feature/player` 既有测例装配面（`LyricsViewModelPickerTest` 等构造 VM/QueueManager
  处）若因 `FakeQueuePlayer`/QM 增量受影响，按同文件域归属 unit 顺带修。

---

## 12. 验收准则与命令

### 12.1 行为验收（逐条可验）

1. 四端点按 §1 契约可达：GET candidates（id+keyword）、GET manual、POST manual、
   DELETE manual；token 部署下 POST/DELETE 带 `x-download-token`。
2. 数值闸全链生效：仅 `^\d{1,20}$` 曲见「换源」行；其余 id 形态零入口。
3. 直粘解析零出站：脏串/av/b23.tv 不产 API 调用；BV 小写归前缀。
4. 部分源失败：`errors[]` 横幅+他源候选可点；双灭 → 失败态可重试。
5. 绑定写：服务端验流权威；指针落库不回链（本端无 URL 持久化面）。
6. 正播同曲绑/解 → 原地重取址：位置/播放意图保持；非正播曲下次播放消费。
7. 失败形态：404 内联/502·429 toast/busy 闸/加载-空-失败三态/a11y 名齐。
8. 回归零伤：歌词手选、下载链、`bv_/yt_/qq_/file_` 播放行为全同前。

### 12.2 命令

```bash
cd /Users/meow/Code/meowsync-android
./gradlew :app:testDebugUnitTest            # JVM 单测全绿（新增 3 测试类+增补面）
./gradlew :app:compileKotlinIosSimulatorArm64   # iOS common/iosMain 编译
./gradlew :app:assembleDebug :app:lintDebug     # Android 构建+lint
./gradlew :app:iosSimulatorArm64Test            # 具备 iOS runner 时跑（commonTest 面）
```

---

## 13. 实施单元切分（互不重叠文件域）

> 唯一例外：`PlaybackFakes.kt` 为**顺序接缝文件**——U1 先落 FakeMeowSyncApi
> 四口（随接口同批），U4 后落 FakeQueuePlayer.replaceItem（随接口同批）；
> 两批不并发改该文件。其余域严格互斥。

| 单元 | 域 | 文件（全部绝对路径） |
|---|---|---|
| **U1 传输契约** | 模型+API+策略+id 闸+契约 fakes | `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/model/Unlock.kt`(新) · `.../core/network/MeowSyncApi.kt` · `.../core/network/KtorMeowSyncApi.kt` · `.../core/network/RequestPolicies.kt` · `.../core/util/IdPrefixes.kt` · `.../app/src/test/java/.../core/network/Fakes.kt` · `.../app/src/test/java/.../feature/TestFakes.kt` · `.../app/src/test/java/.../core/network/TimeoutInterceptorTest.kt` · `.../app/src/test/java/.../core/network/ApiContractTest.kt`（按现有归属择一） |
| **U2 仓库+解析** | repo+纯函数 | `.../app/src/commonMain/kotlin/.../core/unlock/UnlockRepository.kt`(新) · `.../core/unlock/MediaLinkParse.kt`(新) · `.../app/src/test/java/.../core/unlock/UnlockRepositoryTest.kt`(新) · `.../core/unlock/MediaLinkParseTest.kt`(新) |
| **U3 VM+UI** | 状态机+sheet | `.../app/src/commonMain/kotlin/.../feature/player/SourcePickerViewModel.kt`(新) · `.../feature/player/SourcePickerSheet.kt`(新) · `.../app/src/test/java/.../feature/player/SourcePickerViewModelTest.kt`(新) |
| **U4 播放刷新** | 失效+队列原语+双端实现 | `.../core/playback/StreamUrlResolver.kt` · `.../core/playback/QueuePlayer.kt` · `.../core/playback/QueueManager.kt` · `.../app/src/main/java/.../core/playback/ExoQueuePlayer.kt` · `.../app/src/iosMain/.../core/playback/IosQueuePlayer.kt` · `.../app/src/commonTest/.../core/playback/PlaybackFakes.kt`（**接缝**：U1 先行落 api-fake 四口后移交） · `.../app/src/commonTest/.../core/playback/QueueManagerTest.kt` · `.../app/src/test/.../core/playback/StreamUrlResolverCacheTest.kt` |
| **U5 入口+DI** | 菜单/宿主/Koin | `.../app/src/commonMain/kotlin/.../ui/components/TrackMenuSheet.kt` · `.../feature/player/PlayerScreen.kt` · `.../feature/player/MiniPlayer.kt` · `.../feature/player/QueueScreen.kt` · `.../app/src/main/java/.../di/PlaybackModule.kt` · `.../di/ViewModelModule.kt` · `.../app/src/iosMain/.../di/IosModules.kt` |

依赖序：U1→U2/U4 可并行（fake 接缝按序）→U3→U5；每单元自带测试，集成后 §12.2
全量。`PlaybackFakesJvm.kt`/iOS 端 ThreadProbe actual 不动（FakeQueuePlayer 新法
在 common 文件内自洽）。

---

## 14. 风险 / 偏差 / 不做事清单

- **不做**：av 号、b23.tv 短链解析（跳解需出站——服务端同批不收）；
  服务端侧 URL 解析（契约即「mediaId 净形才收」）；歌词链任何变更；
  已下载文件失效/重下载（本地完成件短路天然免疫）；
  `qq_` 及一切非 bounded 数值曲入口；TrackRow 菜单挂点（§7.2 论证）。
- GET manual 不享 20s UI 硬顶（§2.3 论证——矩阵 method 盲，保 POST 35s 验流
  优先）。
- Android 保位不押 `replaceMediaItem` 的位保持行为——QM 显式 seekToPosition
  双端同构收口；iOS 走槽物化清+`resolveSlot(forceRefresh)` 自愈同款腿。
- `Slot.queueItem` 需 `val→var`——iOS 私有面微改，不影公共契约。
- 候选 `durationSec` 小数风险：写体 `roundToInt` 归一（zod int 闸）。
- `bindingEvents` 仅写成功 emit——**非正播曲的绑定在 60s 正缓存 TTL 内仍可被
  旧链命中**（web 同型收敛窗口，规格采 invalidate 恒执行缓解到零窗）。
- 首载显式传词——`keyword` 形参保留可空只为直调通道完备。
- 真机项：iOS AVPlayer 槽重建+续位与 Android ExoPlayer 替换后的首帧表现需
  各端冒烟（验收注意点）。
