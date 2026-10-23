# spec（候选稿 B）：歌单已下载音源更新 + 歌单菜单删除已下载 —— KMP 客户端实现规格

> 目标仓库：`/Users/meow/Code/meowsync-android`（Kotlin Multiplatform：androidMain + iosMain + commonMain/commonTest）。
> 契约依据（父代理勘察 + 本稿逐文件复核，行号为当前工作树实测）：
> - 服务端 `GET /unlock/manual?id=<songId>`：命中 `{code:200, hit:{source,mediaId,title,owner,durationSec,updatedAt}}`，未绑定 404；限流桶 `unlock-manual` **30/min**（与 `manualUnlockBinding` 读口同桶——`SourcePickerViewModel` 开面板读绑定也烧该桶）；**无批量/列表端点**。
> - `hit.updatedAt` = SQLite `CURRENT_TIMESTAMP` 文本 `'YYYY-MM-DD HH:MM:SS'`（UTC，秒精度）；`DownloadEntity.downloadedAt` = 本端 `clock()` epoch ms（`Entities.kt:70`）。
>
> 本稿自足：实现者无需再读服务端仓或其他候选稿。

---

## 0. 功能目标与总览

用户原话：「如果服务端给歌曲换了源，在歌单列表增加更新功能，可以重新从服务端下载这些换了源的歌曲替换本地的旧音源，另外也要在歌单菜单里增加删除本地已下载歌曲的功能」。

拆为两个正交功能，均挂在**歌单详情屏顶部 ⋮ 菜单**（`PlaylistScreen.kt:182-294` 既有 DropdownMenu 壳）：

1. **「检查音源更新」**（歌单级批量扫描+重下）：对本歌单内「数值 id + 本地 COMPLETED 下载行」的曲目逐曲 `GET /unlock/manual`，`hit.updatedAt > downloadedAt` 判为旧音源 → **原子删行删件+重排队**。重下经既有 `ApiDownloadPlanResolver.resolveNetease → music.songUrl` 链（`ApiDownloadPlanResolver.kt:159-182`），服务端 `song_url` 在 pyncmd 后、自动搜索前命中新绑定行——**客户端零改动自然取新源**。
2. **「删除已下载」**（歌单级批量删除）：对本歌单内**任意状态**有 downloads 行的曲目，逐 id 走 `cancel` 同口径「删行 + 删三件工件 + .part/resume 残件」（`TrackDownloadManager.cancel` 语义，`DownloadArtifactSweeper.deleteFor:46-60`）。

两功能均**不动服务端、不加 Room 表/列、不引入新平台 expect/actual**（文件删除已收在 `PlatformFile.delete` common 抽象，`DownloadPlatform.android.kt` typealias / `DownloadPlatform.ios.kt:60` actual——双端对称由构造保证）。

### 候选稿 B 的核心主张（与同等勘察下的差异化取舍）

| 取舍点 | 本稿裁决 | 理由（详见 §2） |
|---|---|---|
| 扫描策略 | **逐曲 GET manual 扫描（a 案）**，节奏 2.5s/发 + 429 退避 | 「绑定存在即重下」会把未变更的绑定整批重下（带宽/时长浪费一个数量级）；「手动勾选」需要多选面且不解决「哪些曲换过源」的检测问题 |
| 执行模型 | **appScope 单例扫描器** `DownloadRefreshScanner`（全局单飞） | 30/min 限流桶是全局资源——两屏并发扫必然互踩 429；3.5 分钟级长任务不应随页面销毁 |
| 重下原语 | **新增 `suspend redownload()`**（删+排同一条纹锁事务） | `cancel()` 是 fire-and-forget（`TrackDownloadManager.kt:462` 内嵌 `scope.launch`）——`cancel(); enqueue()` 两步存在真竞态：enqueue 先拿到锁见 COMPLETED 幂等早退，cancel 后到删行删件 → **静默丢重下** |
| 删除原语 | **新增 `suspend removeDownloads(ids)`** 批量挂起口 | 与 `cancel` 共享提取出的 `deleteLocked`；挂起返回删除数供 notice 实报 |
| 读口 | **新增 `manualUnlockProbe()` 三态探针** | 既有 `manualUnlockBinding`（`UnlockRepository.kt:64-74`）把「未绑 404」与「读故障」同归 `null`——扫描器需要分得出「检查失败 N 首」并消费 429 的 `retryAfterMs`（`ApiException.kt:25`） |

---

## 1. 既有面盘点（本稿依赖的事实，逐文件钉行号）

### 1.1 下载引擎 `TrackDownloadManager`（`core/download/TrackDownloadManager.kt`）

- `downloads: StateFlow<List<DownloadEntity>>`（:118-119）——全表 Eagerly 共享流，gating/扫描候选快照的数据源。
- `suspend enqueue(track, playlistId): EnqueueResult`（:303）→ `enqueueInternal`（:330）在 `opLocks.mutex(track.id)` 条纹锁内：COMPLETED 且工件在 → `keepable` 早退 `ALREADY_DOWNLOADED`（:339-345）；`completedArtifactGone`（:336-338）D9 自愈分支仅挡「行在件亡」。
- `fun cancel(trackId)`（:462-486）——**非挂起 fire-and-forget**：`scope.launch` 内 `opLocks.mutex.withLock` → 取消并 join 在飞 worker（:469-472，`CANCEL_JOIN_TIMEOUT_MS=3s`）→ `dao.deleteById`（:474）→ `sweeper.deleteFor`（:475 删三件+.part/.resume）→ `trackRefs.remove`（:476）。
- `cancelAll()`（:488-508）、`purgeForServerSwitch()`（:522-545）——同口径删行+删件先例（withAllLocked/循环 deleteById+deleteFor）。
- 重排队写点（:377-403）：`hasPart` 续传判定 + `dao.upsert(DownloadEntity(state=QUEUED, …, trackJson, downloadedAt=null))`——`.part` 已删时 progress/bytes 归零。
- 条纹锁：`DownloadOpLocks(OP_LOCK_STRIPES=64)`，per-trackId 互斥——本稿两个新原语全部落在同一把锁内，与既有 enqueue/pause/resume/cancel 不互踩。

### 1.2 `DownloadEntity`（`core/data/Entities.kt:45-73`）

`trackId`(PK)、`playlistId?`、`trackJson?`（v4 整 Track 凭据快照——`hydrateTrackRef` 回填，`TrackDownloadManager.kt:282-292`）、`state`、`filePath?`、`coverPath?`、`lyricsPath?`、`downloadedAt?`（完成时刻 epoch ms）、`updatedAt`。

`completeIfRunning`（`Daos.kt:185-199`）收口写 `downloadedAt=:now`——COMPLETED 行 `downloadedAt` 恒非空（null 仅存于历史异常行，按 §3.4 防御口径处理）。

### 1.3 绑定读口（`core/unlock/UnlockRepository.kt`）

`manualUnlockBinding(trackId): UnlockManualHit?`（:64-74）：HTTP 404/体 code404/残行（source|mediaId 空白）/其余读故障 **同归 null**；CE 外抛。hit 含 `updatedAt: String?`（`Unlock.kt:47`）。**对扫描器不够用**——「没绑过」与「这曲没检查成」必须分开计数（§3.3 探针）。

### 1.4 网络面（无需改动）

`api.manualUnlock(id)` 已在 `MeowSyncApi`（`KtorMeowSyncApi.kt:142-143`）；`/unlock/manual` 已在 `RequestPolicies` 35s socket 档（GET 读口秒级返回，35s 只是兜底——`TimeoutInterceptorTest` 实测钉死）；GET 不吃 `PROTECTED_SEGMENTS` 写保护；`ApiException` 带 `httpStatus`/`code`/`retryAfterMs`（`ApiException.kt:17-26`）。

### 1.5 歌单屏现状（`feature/playlist/`）

- `PlaylistViewModel` 已注入 `downloads: TrackDownloadManager`、`appScope`、`json`（:88-100）；`downloadStates: StateFlow<Map<String, DownloadState>>`（:452-454，`downloads.downloads` 派生）——downloadAll 的状态感知先例；`notify`/`_notice`（:109-110）屏级 snackbar；`AppNotices`（:33 import）全局 snackbar 已在用（:552 等）。
- `PlaylistScreen` ⋮ 菜单（:182-294）：外壳条件 `scope ∈ {SRV,LIB,NC} && !isUploads`；SRV→「从网易云重新拉取」（`refreshable` 闸）+「删除歌单」，LIB→「从曲库移除」，NC→「导入到我的歌单」+「在网易云打开」（数字 nid 闸）。删除均走 `PixelDialog` + fire-once 确认（:394-433）。
- 行级 `TrackMenuButton`（`TrackRow.kt:171-198`）→ `TrackMenuSheet`（`TrackMenuSheet.kt:58-69`）——`onSwitchSource` 接插先例（:106-112 数值闸+回调双闸）；「下载到本机」恒挂无状态感知。

### 1.6 播放侧连锁（**本稿结论：两个功能都不需要触碰**）

`StreamUrlResolver.resolve`（:119-122）**本地完成件短路在正缓存检查之前**——`downloads.audioFile` 每次解析都实查 DAO+文件存在性，`file://` 结果不入缓存。故删本地文件后下一次解析自然落回网络链，**无需 invalidate**；重下完成后同路径工件自然再命中。`resolver.invalidate(trackId)` 只在「远程解析产物」换源（换源面板绑/解绑）时需要——下载域不消费该缓存。

---

## 2. 扫描策略取舍（本稿裁决：a 案逐曲扫描）

| 方案 | 语义 | 判定成本 | 缺点 | 裁决 |
|---|---|---|---|---|
| **a) 逐曲 GET manual + updatedAt 判据** | 只对「绑定更新晚于下载完成」的曲重下 | 每候选曲 1 发 GET；100 曲 ≈ 4.2min（2.5s/发） | 长任务需进度/取消/限流编排 | ✅ 采用 |
| b1) 「绑定存在即重下」 | 有绑定就重下，不解析时间 | 同 a 的请求量 | 未变更绑定也整批重下——100 曲歌单中 30 曲有绑定即 30 次重下（每曲 ~3-8MB 音频+副件），把「检测」退化成「盲删重下」；`updatedAt` 解析 ~30 行纯函数即可避免 | ❌ 拒绝 |
| b2) 用户勾选重下 | 列已下载曲让用户挑 | 0 请求（盲重下）或仍需 a 的检测才能标「已换源」 | 多选交互面整块新建；不勾就漏——把检测责任推给用户，与需求「服务端换源→客户端可发现」相悖 | ❌ 拒绝（可作后续增强：扫描结果确认页） |
| b3) 新增服务端批量端点 | `GET /unlock/manual?ids=` 或全量列表 | 1 发 | **本批不动服务端**；且限流/权限面要重设计 | ⏸ 演进路径（§2.1） |

a 案的真实成本不是请求量而是**执行模型**——§3 的扫描器把节奏/429/取消/进度收口在单例内，UI 只消费 `StateFlow`。

### 2.1 演进路径（规格外注释，本批不实现）

若后续服务端补 `GET /unlock/manual` 批量（`ids=a,b,c`）或全量列表端点：`DownloadRefreshScanner` 的 `probe` 依赖面整体平替（§3.3 `ManualBindingProbe` 接口就是为这个替换缝预留的），判据/重下/UI 零改动。规格中显式留缝，避免扫描器长成「只能逐曲」的形状。

---

## 3. 执行模型——新文件 `core/download/DownloadRefreshScanner.kt`

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/download/DownloadRefreshScanner.kt`。**DI 单例**（android `downloadModule` + iOS 镜像同键），构造注入：

```kotlin
class DownloadRefreshScanner(
    private val probe: ManualBindingProbe,        // §3.3 窄口——UnlockRepository 实现
    private val downloads: TrackDownloadManager,
    private val scope: CoroutineScope,            // applicationScopeQualifier——离页扫描续跑
    private val clock: () -> Long,
    private val intervalMs: Long = SCAN_INTERVAL_MS,   // 测试可注 0
) {
    /** 扫描进度（StateFlow；null=空闲）。ownerKey=发起方路由 id（PlaylistViewModel ref.encoded），
     *  屏侧据此过滤「本屏发起的扫描才挂横幅」——换屏后新屏不显示他人进度。 */
    sealed interface ScanState {
        data class Running(
            val ownerKey: String?,
            val total: Int,          // 候选曲数（§3.2 过滤后）
            val checked: Int,        // 已完成探测数（含失败）
            val requeued: Int,       // 已重下数
            val failed: Int,         // 探测失败数（含 429 重试败/解析失败）
        ) : ScanState
        data class Done(
            val ownerKey: String?,
            val total: Int, val requeued: Int, val failed: Int,
            val cancelled: Boolean,
        ) : ScanState
    }

    private val _state = MutableStateFlow<ScanState?>(null)
    val state: StateFlow<ScanState?> = _state.asStateFlow()

    private var job: Job? = null

    /**
     * 发起扫描。返回 false = 已有扫描在飞（全局单飞——限流桶全局，
     * 并发扫描必互踩 429）；调用方报「已有检查任务进行中」。
     * 快照语义：候选集在起跑时一次算定（扫中完成的下载不补进本轮）。
     */
    fun start(ownerKey: String?, tracks: List<Track>, playlistId: String?): Boolean

    /** 取消在飞扫描：job.cancel——在途 GET abort（CE 沿链路传播）；
     *  已重排队的下载保留在队列（用户意图已发生，不回滚）。 */
    fun cancel()
}
```

### 3.1 `ManualBindingProbe` 窄口（`core/unlock/UnlockRepository.kt` 改）

```kotlin
/** 扫描器对绑定读口的窄依赖面——`UnlockRepository` 实现；§2.1 批量端点平替缝 */
fun interface ManualBindingProbe {
    suspend fun probe(trackId: String): ManualProbe
}

/** GET /unlock/manual 三态探测：Bound=有效绑定行；NotBound=未绑（404/残行同归）；
 *  Failed=读故障（rateLimited 区分 429——retryAfterMs 原样透传退避） */
sealed interface ManualProbe {
    data class Bound(val hit: UnlockManualHit) : ManualProbe
    data object NotBound : ManualProbe
    data class Failed(val rateLimited: Boolean, val retryAfterMs: Long? = null) : ManualProbe
}
```

`UnlockRepository : ManualBindingProbe`，实现 `probe` = `manualUnlockBinding` 的未坍缩版：404（httpStatus|code）/残行 → `NotBound`；`ApiException` 429 → `Failed(true, e.retryAfterMs)`；其余异常/非 200 体 → `Failed(false)`；CE 外抛。`manualUnlockBinding` 改为内部调用 `probe` 再坍缩（`probe(...)?.let{it as? Bound}?.hit`）——**单源判定，两口径不漂**。

### 3.2 候选集与过期判据（起跑快照，纯函数——JVM 可测）

```kotlin
// DownloadRefreshScanner.kt 内 internal 顶层
internal fun scanCandidates(
    tracks: List<Track>,
    rows: Map<String, DownloadEntity>,
): List<Track> = tracks
    .distinctBy { it.id }                              // 同曲多入列只扫一次
    .filter { isNeteaseManualUnlockableId(it.id) }     // 数值闸（IdPrefixes.kt:36）——qq_/bv_/yt_/file_ 自有源无绑定概念
    .filter { rows[it.id]?.state == DownloadState.COMPLETED }

/** 过期判定：绑定更新晚于下载完成 = 旧音源 */
internal fun isStaleBinding(hit: UnlockManualHit, row: DownloadEntity, nowMs: Long): Boolean {
    val boundAtMs = sqliteUtcMs(hit.updatedAt) ?: return false   // 解析失败→跳过（计 failed/undetermined）
    // 未来戳防御：服务端时钟疯快会让全曲假过期——超本地 now+5min 的戳按不可判定跳过
    if (boundAtMs > nowMs + FUTURE_SKEW_MS) return false
    return boundAtMs > (row.downloadedAt ?: 0L)
}
```

- **`downloadedAt` null → 按 0 比**——COMPLETED 行该列恒非空（§1.2），null 即异常行，有绑定即重下自愈。
- **解析失败/未来戳 → 不算过期**：误报重下的代价比漏报大（见 §8 残余风险——漏报留给下轮扫描兜底）。
- 判据**不比对 mediaId**：行上没记下载时用的哪条绑定，无从比；同 mediaId 重绑（updatedAt 撞新）会重下同源——幂等无害假阳性，§8 记录。

### 3.3 UTC 文本解析——新文件 `core/util/SqliteUtcTime.kt`

仓内**无 kotlinx.datetime 依赖**（全树 grep 无命中），common 无 `java.time`——最小纯 Kotlin 实现（~30 行）：

```kotlin
private val SQLITE_UTC_RE = Regex("^(\\d{4})-(\\d{2})-(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2})$")

/** SQLite CURRENT_TIMESTAMP 串 'YYYY-MM-DD HH:MM:SS'(UTC) → epoch ms；非法形 → null。
 *  days-from-civil（Hinnant）换算——K/N 兼容（kotlin.math.floorDiv），无平台调用。 */
internal fun sqliteUtcMs(text: String?): Long? {
    val m = SQLITE_UTC_RE.matchEntire(text?.trim() ?: return null) ?: return null
    val (y, mo, d) = Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
    val (h, mi, s) = Triple(m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt())
    if (mo !in 1..12 || d !in 1..31 || h > 23 || mi > 59 || s > 60) return null
    val yy = if (mo <= 2) y - 1 else y
    val era = yy.floorDiv(400)
    val yoe = yy - era * 400
    val mp = (mo + 9) % 12
    val doy = (153 * mp + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    val days = era * 146097L + doe - 719468L          // 1970-01-01 偏移
    return days * 86_400_000L + h * 3_600_000L + mi * 60_000L + s * 1_000L
}
```

测试钉：`"1970-01-01 00:00:00"`→0、`"2024-02-29 00:00:00"`→闰日验证、`"2026-04-01 00:00:00"`→与已知 epoch 对拍、`"2026/04/01"`/`"2026-04-01T00:00:00Z"`/空串→null、月日越界→null。

### 3.4 扫描循环（节奏/429/取消/进度上报）

```kotlin
// start() 内部（挂 appScope 的 launch 体）：
val rows = downloads.downloads.value.associateBy { it.trackId }
val candidates = scanCandidates(tracks, rows)
_state.value = ScanState.Running(ownerKey, total = candidates.size, 0, 0, 0)
candidates.forEachIndexed { i, track ->
    ensureActive()                                     // CE 点——取消即时断
    val t0 = clock()
    when (val p = probeWithRateLimitRetry(track.id)) { // §3.5
        is ManualProbe.Bound -> {
            val row = rows[track.id]                   // 起跑快照行
            if (row != null && isStaleBinding(p.hit, row, clock())) {
                downloads.redownload(track, playlistId) // §4.1 原子删+排
                _state.update { it.copyRunning(requeued = it.requeued + 1, checked = i + 1) }
            } else {
                _state.update { it.copyRunning(checked = i + 1) }
            }
        }
        ManualProbe.NotBound -> _state.update { it.copyRunning(checked = i + 1) }
        is ManualProbe.Failed -> _state.update { it.copyRunning(checked = i + 1, failed = it.failed + 1) }
    }
    // 节奏闸：每发起间隔 ≥ intervalMs——30/min 桶留余量给用户侧读口并发
    delay(maxOf(0L, intervalMs - (clock() - t0)))
}
_state.value = ScanState.Done(ownerKey, candidates.size, requeued, failed, cancelled = false)
```

- **`SCAN_INTERVAL_MS = 2_500`**（≈24/min 自占）——桶 30/min 与 picker/换源面板读口共享，留 ~20% 余量。
- **串行不并发**：天然自限流；并发需要令牌桶编排，复杂度不值（扫的是「可能已换源」的小集合）。
- **进度上报**：`checked` 每曲 +1——UI 「正在检查 i/total · 已重下 r」；`failed` 进终态文案。
- **Done 态驻留**：`_state` 保留 Done 直到下次 start/cancel-to-null——屏侧 collect 时序不敏感（后打开的屏仍能读到刚结束的终态，由 ownerKey 过滤）。

### 3.5 `probeWithRateLimitRetry`（429 单重试）

```kotlin
private suspend fun probeWithRateLimitRetry(trackId: String): ManualProbe {
    val first = probe.probe(trackId)
    if (first is ManualProbe.Failed && first.rateLimited) {
        delay(first.retryAfterMs ?: RATE_LIMIT_BACKOFF_MS)   // CE 照常——取消不吃退避
        return probe.probe(trackId)                          // 第二发结果原样返回
    }
    return first
}
```

`RATE_LIMIT_BACKOFF_MS = 15_000`。只重试一次（退避后仍 429 → 计 failed 继续下一曲——扫完全程的失败汇总由终态文案承担，不为单曲无限等）。**退避期间 `checked` 不前进**——进度行如实停住。

---

## 4. `TrackDownloadManager` 新原语（`core/download/TrackDownloadManager.kt` 改）

### 4.1 `suspend redownload(track, playlistId): EnqueueResult` —— 过期曲重下唯一正确路径

**为什么必须新增而不能 `cancel()+enqueue()`**：`cancel` 是 fire-and-forget（其体内 `scope.launch` 才拿锁），`enqueue` 挂起在当前协程排队拿锁——两步无次序保证：enqueue 先拿锁 → 见 COMPLETED keepable → `ALREADY_DOWNLOADED` 早退；cancel 后拿锁 → 删行删件。净结果：文件没了、队列没进——**静默丢重下**。反过来序也一样不受控（cancel 先到则正常）。新原语把「删」与「排」收进同一条纹锁事务：

```kotlin
/**
 * 换源重下（§下载更新）：同一 per-id 条纹锁事务内「删行删件 → 全新 QUEUED 行」——
 * 无窗期：不存在 enqueue 幂等早退后文件被删的竞态，也不存在在飞 worker
 * 尾段写复活已删行（join 先于删行，与 cancel 同口径）。
 * trackJson/凭据随新行重写（playlistId 缺省承旧行）；.part 已删 → 进度归零重下。
 */
suspend fun redownload(track: Track, playlistId: String?): EnqueueResult =
    try {
        opLocks.mutex(track.id).withLock {
            deleteLocked(track.id)                 // §4.3 提取的 cancel 删除段
            queueFreshLocked(track, playlistId)    // §4.3 提取的 enqueue 重排队段
            EnqueueResult.ENQUEUED
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logWarn("redownload(${track.id}) 失败", e)
        EnqueueResult.FAILED
    } finally {
        wake.trySend(Unit)
    }
```

### 4.2 `suspend removeDownloads(trackIds): Int` —— 歌单批量删除唯一正确路径

```kotlin
/**
 * 批量删除（歌单「删除已下载」）：逐 id 条纹锁内删行删件（与 cancel 同口径，
 * 在飞 worker 先 cancel+join）。返回实际删除行数（调用方 notice 实报）。
 * 挂起 API——调用方 await 后提示，Room 流同步驱动列表行消失。
 */
suspend fun removeDownloads(trackIds: Collection<String>): Int {
    var deleted = 0
    try {
        trackIds.forEach { id ->
            opLocks.mutex(id).withLock {
                if (dao.byTrackId(id) != null) {   // 行在才计——并发他删幂等
                    deleteLocked(id)
                    deleted++
                }
            }
        }
    } finally {
        wake.trySend(Unit)
    }
    return deleted
}
```

串行 join 上限分析：在飞 worker 仅 ≤2 个（MAX_PARALLEL=2），每个 join ≤3s——最坏 ~6s 壁钟，歌单级删除可接受；不 withAllLocked（那会冻住全部下载 op 与 enqueue 通道）。

### 4.3 私有段提取（改动面最小化）

- `deleteLocked(trackId)` = `cancel` 体内 :469-476 段原样平移（job cancel+join → byTrackId → deleteById → sweeper.deleteFor → trackRefs.remove）；`cancel` 改为 `opLocks.mutex.withLock { deleteLocked(trackId) }`——行为逐字不变。
- `queueFreshLocked(track, playlistId)` = `enqueueInternal` else 分支 :376-406 原样平移（trackRefs 写 + hasPart + upsert 新行 + ENQUEUED）；`enqueueInternal` else 支改调之。`redownload` 中 `playlistId ?: priorRow?.playlistId`——priorRow 已在 deleteLocked 前由调用点读（deleteLocked 返回 row 或直接传入保留列；规格实现细节：**`deleteLocked` 返回被删行**，`redownload` 用其 `playlistId` 兜底）。

---

## 5. VM 与 UI

### 5.1 `PlaylistViewModel`（`feature/playlist/PlaylistViewModel.kt` 改）

构造 += `refresher: DownloadRefreshScanner`。

```kotlin
/** 歌单成员的下载行视图（菜单 gating + 删除域的单一事实源） */
private val memberRows: StateFlow<Map<String, DownloadEntity>> = combine(
    state, downloads.downloads,
) { st, rows ->
    val ids = ((st as? ScreenState.Ready)?.data?.tracks ?: return@combine emptyMap())
        .mapTo(HashSet()) { it.id }
    rows.asSequence().filter { it.trackId in ids }.associateBy { it.trackId }
}.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

/** ⋮ 菜单下载域 gating（屏侧两个 item 各取一值） */
val downloadMenu: StateFlow<DownloadMenuFacts> = memberRows.map { rows ->
    DownloadMenuFacts(
        updatable = rows.values.count {
            it.state == DownloadState.COMPLETED && isNeteaseManualUnlockableId(it.trackId)
        },
        downloaded = rows.size,      // 任意状态行都算「本歌单有下载」
    )
}.stateIn(viewModelScope, SharingStarted.Eagerly, DownloadMenuFacts(0, 0))

val scanState: StateFlow<DownloadRefreshScanner.ScanState?> = refresher.state
```

`data class DownloadMenuFacts(val updatable: Int, val downloaded: Int)`（文件尾 internal——JVM 可测）。

**`checkDownloadUpdates()`**（「检查音源更新」点击）：
- `refresher.state.value is Running` → `notify("已有检查任务进行中")` 早退（双闸：start 也返回 false——本闸先给文案）。
- `updatable == 0`（点击时重读 `downloadMenu.value`）→ `notify("没有可检查的已下载曲目")`。
- `refresher.start(ownerKey = ref?.encoded, tracks = currentTracks(), playlistId = ref?.encoded)` 返回 false → 同上 notice；true → 不报（进度横幅自显）。

**终态消费**：`viewModelScope.launch { refresher.state.collect { s -> if (s is Done && s.ownerKey == ref?.encoded) notify(summaryText(s)) } }`——文案映射（纯函数）：

```kotlin
internal fun scanSummaryText(s: Done): String = when {
    s.cancelled ->
        "已取消检查" + if (s.requeued > 0) "，已重下 ${s.requeued} 首" else ""
    s.requeued > 0 ->
        "发现 ${s.requeued} 首音源更新，已重新加入下载" +
            if (s.failed > 0) "（${s.failed} 首检查失败）" else ""
    s.failed > 0 -> "检查完成：音源均为最新（${s.failed} 首未能检查）"
    else -> "已下载歌曲音源均为最新"
}
```

**`cancelScan()`** → `refresher.cancel()`。
**`deleteDownloaded()`**（确认框 onConfirm）：`memberRows.value.keys` 空 → `notify("没有已下载的曲目")`；否则 `viewModelScope.launch { val n = downloads.removeDownloads(ids); notify("已删除 $n 首本地下载") }`。

### 5.2 `PlaylistScreen`（`feature/playlist/PlaylistScreen.kt` 改）

1. **菜单外壳条件放宽**：`(scope == SRV || LIB || NC) && !isUploads` → `scope == SRV || LIB || NC`（去掉 `!isUploads`——下载域两项对 uploads 伪单同样有效：`file_` 下载可删；update 项天然被 `updatable==0` 闸藏）。SRV/LIB/NC 管理项原闸不动。
2. **新菜单段**（管理项之后，加 `PixelDivider` 或顺序垫底——对齐 DropdownMenu 观感）：
   - 「检查音源更新」：`downloadMenu.updatable > 0` 时挂载；扫描在飞时 disable（`scanState is Running` → 文案「检查中（i/total）」或直接 enabled=false——取 enabled=false+原 label）。
   - 「删除已下载（$downloaded）」：`downloaded > 0` 时挂载，`pxError` tint（destructive 同「删除歌单」），点击 → `confirmDeleteDownloads = true`。
3. **删除确认框**（`confirmDeleteDownloads` state，fire-once 同 :397 先例）：
   `PixelDialog(title="删除已下载", text="将删除本歌单 $n 首已下载歌曲与下载文件（进行中的下载任务一并取消），确定继续？", icon=WarningDiamond, confirmLabel="删除", confirmDestructive=true)`。
4. **扫描横幅**：`Column(padding)` 内 `state.Render` 之上、TopBar 之下固定槽——`scanState is Running && ownerKey == detail?.routeId` 时挂：左 `PixelText(caption)`「正在检查音源更新 $checked/$total${requeued>0?" · 已重下 $requeued":""}」+ 右 `GhostTextAction("取消")` → `viewModel.cancelScan()`。固定槽不滚走（长歌单进度恒可见），高度 ~36dp 防跳变（不在 Running 时槽整行不渲——Done 态不占槽，终态由 notice 承担）。

### 5.3 取消/离开语义（显式决策）

- 离页 = VM 销毁但扫描在 **appScope** 续跑——回屏经 `scanState`（Eagerly 单例流）直接续显进度；ownerKey 匹配才挂横幅。
- 取消只断探测循环；**已 redownload 入队的不回滚**（用户已触发重下意图）。
- 扫描中切服/断网：probe 全 Failed 汇总终态——不特判（与 picker「不预查网」同口径）；wifiOnly 下重下的歌入队等网——既有引擎语义。

### 5.4 （可选扩展，同批可裁）TrackMenuSheet 单曲「删除已下载」行

需求字面只要求歌单菜单批量删；若评审要曲级颗粒，契约已备——`TrackMenuSheet` 签名 += `downloadState: DownloadState? = null, onDeleteDownload: (() -> Unit)? = null`；渲染闸 `downloadState != null && onDeleteDownload != null`；行 = `MenuActionRow(PixelIcons.Trash/Close, "删除已下载", tint=pxError)`，位次「下载到本机」后、「换源」前；点击 `onDeleteDownload(); onDismiss()`。`TrackMenuButton`（`TrackRow.kt:171`）同两参默认 null（Search/History 既有调用零改动）。接线：`PlaylistScreen:655` 传 `downloadState = vm 侧 per-track map[track.id]` + `onDeleteDownload = { vm.deleteTrackDownload(track) }`（VM 新增一行调 `downloads.removeDownloads(listOf(track.id))`）。PlayerScreen(:403)/MiniPlayer(:490)/QueueScreen(:278) 的 `downloadStates`（`PlayerViewModel.kt:63` / QueueViewModel）同款可接，v1 不接亦可（默认 null 零行为变化）。

---

## 6. DI 装配

- `di/DownloadModule.kt`（androidMain）：`single { DownloadRefreshScanner(probe = get<UnlockRepository>(), downloads = get(), scope = get(applicationScopeQualifier), clock = System::currentTimeMillis) }`——`UnlockRepository` 已 `single`（`PlaybackModule.kt:129`）天然实现 `ManualBindingProbe`。
- `di/ViewModelModule.kt`（androidMain）：`PlaylistViewModel(...)` += `refresher = get()`。
- `iosMain/.../di/IosModules.kt`：同两条目镜像（:443 UnlockRepository 已注册；:464 下载模块区 + :678 PlaylistViewModel）。
- 无新 fake 接口面：`ManualBindingProbe` 是 fun interface——测试直接传 lambda；`redownload`/`removeDownloads` 是 manager 类方法非接口，fakes 无编译面变化（`FakeMeowSyncApi`/`TestFakes` 零改动——probe 走既有 `api.manualUnlock`）。

---

## 7. 测试矩阵

| 域 | 用例 | 文件（源集） |
|---|---|---|
| 时间解析 | §3.3 样例全表：epoch 锚点/闰日/非法形/越界/null/trim | `commonTest/core/util/SqliteUtcTimeTest.kt`（新） |
| 过期判据 | `isStaleBinding`：updatedAt>downloadedAt→true、≤→false、解析失败→false、未来戳>now+5min→false、downloadedAt=null+有效戳→true | `commonTest/core/download/DownloadRefreshScannerTest.kt`（新，同文件 internal 直测） |
| 候选过滤 | `scanCandidates`：数值闸排除 qq_/bv_/yt_/file_；仅 COMPLETED（QUEUED/PAUSED/FAILED 排除）；distinctBy 去重；无行排除 | 同上 |
| 探针三态 | `probe`：404→NotBound、残行→NotBound、200 全字段→Bound(hit)、429→Failed(true, retryAfter)、500/IO→Failed(false)、CE 外抛；`manualUnlockBinding` 坍缩口径回归（Bound→hit、余→null） | `commonTest/core/unlock/UnlockRepositoryTest.kt`（改） |
| 扫描循环 | 节奏 delay（intervalMs 注 0 时无 delay；注入假 clock 验证间隔）；429→retryAfterMs 退避+重试一次、再败计 failed；取消在 delay/probe 中即断（已 requeued 不回滚）；Done 计数三值；重复 start 返 false；ownerKey 透传 | `commonTest/core/download/DownloadRefreshScannerTest.kt`（probe=lambda、manager=DownloadTestFakes 装配的 manager 或 fake 面） |
| redownload | COMPLETED→锁内删+新 QUEUED（trackJson 更新/playlistId 兜底/文件三件删）；在飞 worker join 后删；无行→纯入队；与 cancel/enqueue 并发不互踩（锁序） | `app/src/test/.../core/download/DownloadStateMachineTest.kt`（改）或新 `RedownloadTest.kt`——`DownloadTestFakes` 装配 |
| removeDownloads | 多 id 混合态计数；缺行跳过；worker join；返回 deleted 数 | 同上 |
| VM | `downloadMenu` gating 计数（combine 映射纯段）；`checkDownloadUpdates` 三分支 notice；`scanSummaryText` 四态文案；`deleteDownloaded` 空调用早退 | `app/src/test/.../feature/playlist/` 新测或并入 `PlaylistUxLogicTest.kt` |
| Sheet/屏纯函数 | （若做 §5.4）`TrackMenuButton` 新参默认零行为——编译面即可 | `app/src/test/.../ui/` 按需 |

验收命令同 unlock-manual §8.3：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileKotlinIosSimulatorArm64 --console=plain`（+`:app:iosSimulatorArm64Test`、`:app:lintDebug`）。

---

## 8. 边界 / 残余风险（显式登记，不修）

1. **解绑不可检测**：下载后被服务端解绑（404）的曲——本地文件是旧绑定源，probe=NotBound 跳过不重下。行上无「下载时绑定快照」可比。**声明为已知漏检**（解绑=回自动匹配链，源变化方向不可判）。
2. **秒精度截断边**：`updatedAt` 秒级 vs `downloadedAt` ms 级——绑定与下载完成同秒时 `boundAt floor < downloadedAt` 假阴性（窗口 ≤1s）。不做 +1s 上界补偿（会把「绑完即下」常态误报成 stale）。
3. **时钟漂移**：`updatedAt` 服务端钟 vs `downloadedAt` 本端钟——服务端慢钟漏报、快钟误报；`FUTURE_SKEW_MS=5min` 只挡疯快钟。常规 NTP 环境下量级秒级，归入 §8.2 同类。
4. **同 mediaId 重绑**（`updatedAt` 撞新但源未变）→ 假阳性重下——幂等无害（重下的是同一媒体源）。
5. **正播曲删文件**：下载完成件被删时正在本地播放——`resolve` 步骤 0 每次实查文件存在性，已打开的流不受删影响（POSIX fd 语义；Android ExoPlayer 对删中文件读尾部可能 IO 异常）。与既有下载屏行删同款风险，不特判。
6. **扫描-删除交错**：扫描已判 stale 排队后用户「删除已下载」同 id 后拿到锁 → 新 QUEUED 行被删——串序合理（后操作赢），per-id 锁保证不撕裂。
7. **限流共享**：扫描期间用户在换源面板开/搜——同桶 30/min，扫描 24/min 自占余量 ~6/min 可撞 429；双方各自退避兜底，文案已覆盖。
8. **`local_uploads`/镜像单**：update 对 file_ 全过滤（闸天然）；删除有效——菜单外壳放宽后 uploads 也露下载段（管理项仍全藏）。

---

## 9. 文件清单（绝对路径）与文件域切分

### 新增（commonMain）

- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/download/DownloadRefreshScanner.kt`（扫描器 + `ScanState` + `scanCandidates`/`isStaleBinding` 纯函数）
- `/Users/meow/Code/meowsync-android/app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/util/SqliteUtcTime.kt`（`sqliteUtcMs`）

### 修改（commonMain）

- `…/core/unlock/UnlockRepository.kt`（+ `ManualBindingProbe`/`ManualProbe` + `probe` 实现 + `manualUnlockBinding` 坍缩为 probe 单源）
- `…/core/download/TrackDownloadManager.kt`（+ `redownload`/`removeDownloads`；提取 `deleteLocked`/`queueFreshLocked`；`cancel`/`enqueueInternal` 改调）
- `…/feature/playlist/PlaylistViewModel.kt`（+ `refresher` 参、`memberRows`/`downloadMenu`/`scanState`、`checkDownloadUpdates`/`cancelScan`/`deleteDownloaded`、终态 collect、`DownloadMenuFacts`/`scanSummaryText`）
- `…/feature/playlist/PlaylistScreen.kt`（菜单外壳去 `!isUploads`、两新 DropdownMenuItem、删除确认框、扫描横幅槽、collect `downloadMenu`/`scanState`）

### 修改（DI）

- `…/app/src/main/java/io/github/aimkiray/meowsync/di/DownloadModule.kt`、`…/di/ViewModelModule.kt`、`…/iosMain/kotlin/io/github/aimkiray/meowsync/di/IosModules.kt`

### 测试

- `…/commonTest/core/util/SqliteUtcTimeTest.kt`（新）、`…/commonTest/core/download/DownloadRefreshScannerTest.kt`（新）
- `…/commonTest/core/unlock/UnlockRepositoryTest.kt`（改）
- `…/app/src/test/.../core/download/`（manager 新原语，改或新）、`…/app/src/test/.../feature/playlist/`（VM/文案）

### 文件域切分建议（互不重叠 → 可并行两代理 + DI/测试收口）

- **代理 A（core 域）**：`UnlockRepository.kt`、`DownloadRefreshScanner.kt`、`SqliteUtcTime.kt`、`TrackDownloadManager.kt` + 对应 commonTest 三件。
- **代理 B（UI 域）**：`PlaylistViewModel.kt`、`PlaylistScreen.kt` + app/src/test 下 playlist 侧测试。
- **DI 三件**：文件小且独立，随代理 A 顺手（`IosModules.kt` 仅镜像条目）。
- 两代理文件域零交集；VM 对 `DownloadRefreshScanner`/`ManualBindingProbe` 的依赖以本稿 §3/§5 签名为契约——代理 B 可凭规格先行，集成时编译收口。

---

# CTO 合并裁注（本批唯一有效修订，覆盖冲突条款）

1. **「删除已下载」双落地**：§主文的歌单 ⋮ 菜单批量删为必选；§5.4 TrackMenuSheet 曲级变体**升格为必选**——`downloadState: DownloadState?`（默认 null）+ `onDeleteDownload`（默认 null）双闸缺一不可显行；确认用宿主域 `PixelDialog` 轻确认（对齐 DownloadsScreen 行删除惯例），行点击= dismiss sheet + 宿主置确认态。五宿主全接线（Playlist/Search/History 经 TrackMenuButton；Queue/MiniPlayer/Player 直挂）。
2. **重下前现值复检（强制）**：`redownload` 生效前以 `downloads.downloads.value` 现值复检行仍 COMPLETED——候选集是启动快照，扫描期间被用户删的曲不得复活入队。
3. **节奏定值 2.5s/发**（≈24/min 自占），429 时按 `retryAfterMs`（封顶 60s）退避一次后跳过该曲计失败桶。
4. **DI 归属**：`DownloadModule`/`ViewModelModule`/`IosModules` 三件归 UI 单元代理一并改；core 单元不动 DI。
