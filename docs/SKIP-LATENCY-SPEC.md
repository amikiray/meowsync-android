# SKIP-LATENCY-SPEC — 上一曲/下一曲切换延迟修复规格

## 0. 实测根因（真机 <DEVICE_ID>，<LAN_HOST>:31001，久遠千歳 yt_ 队列）

| 测量 | 结果 |
|---|---|
| tap「下一首」→ media_session item id 切换 | ~100ms（命令链无延迟） |
| tap → PLAYING(3)（热路径，下一曲已被 ExoPlayer 预载 129s） | 140ms |
| tap → PLAYING(3)（冷路径，下一曲未预载） | **7168ms**，其中 ~6900ms 停 BUFFERING、buffered=0；落地后 ~250ms 即缓冲 6.9s 音频 |

**结论**：
1. 按钮→`PlaybackController.next()`→`QueueManager.skipToNext()`→`player.seekToIndex()` 全链主线程同步、<100ms，**不是延迟源**。
2. 延迟 = 新曲 `DataSource.open` 的冷路径：`ResolvingDataSource` 把 `meowsync://resolve/<id>` 改写成 `/youtube/stream`（纯拼 URL，0ms）→ **HTTP GET 触发服务端「每次重解」：yt 重取 player+SABR 探测 ≈6.9s** → 302 → audio-proxy → googlevideo → `bufferForPlayback` 2.5s。
3. ExoPlayer 只在**当前 MediaPeriod 数据读完后**才载入下一 period——progressive 流缓冲封顶（minBuffer 50s/maxBuffer 120s）且按需续读，正常播放中下一曲的 resolve **从不提前发生**；只有当前曲文件全部下载完才会预载下一曲（第一跳 140ms 即此情形）。
4. 三端点同构冷解析：`/youtube/stream`（重解 player，签名~6h）、`/bilibili/stream`（重解 playurl，~2h）、`/qq/stream`（重取 vkey，~22h）——均只有 inflight 单飞、无结果缓存。网易云走 `song_url` 单曲请求（服务端限流 30/min，上游扇出 ≤20×4 源）一跳 RTT。
5. 客户端 `StreamUrlResolver` 注释明确「不缓存」——每次 open 重解析；netease 路径的 `song_url` RTT 在每次 open/重试都重复。

## 1. 方案取舍

| 方案 | 判定 |
|---|---|
| media3 `DefaultPreloadManager`（媒体期预载进内存） | 效果最优（≈0ms）但 @UnstableApi 集成面大、`PreloadMediaSourceFactory` 与队列整列重建语义耦合；**本轮不选**，留作后续升级 |
| **预热路径（选定）**：客户端在 transition 后后台预热下一曲 resolve+首个字节；服务端给三个流端点加短 TTL 正缓存使预热成果可被真实请求复用 | 7.2s → 预期 <1s，改动局部、跨 provider 统一、降级安全 |
| 仅服务端缓存（无预热） | 冷首跳仍全价——解决不了 |

## 2. 服务端改动（meowsync 仓）

### 2.1 `src/server/lib/` 新增 `stream-resolve-cache.js`

通用小工具：`createTtlCache({ max, ttlMs })` → `{ get(key), set(key, value), delete(key), size }`。
- 单调时钟用 `Date.now()`；命中过期即删返回 undefined；
- `set` 对已存在键先 delete 再 set（LRU 挪尾）；满容淘汰最旧；
- 值原样存放（调用方负责缓存「可复用产物」而非响应体）。

### 2.2 `/youtube/stream`（routes/youtube.js）

- 新增 `ytResolveCache = createTtlCache({ max: 256, ttlMs: 10 * 60_000 })`（签名 ~6h，10min 保守）。
- `resolveStreamsShared`：键现为 `${videoId}|${kind}|${prefer||''}|${retry}`——`retry=1`（skipCache）**绕过读、照常写**（与 gateCache「缓存仍照常写入新判定」同口径）；`retry=0` 命中即返回缓存 promise 等价产物（存 `{streams}` 普通对象，不是 promise——命中同步返回）。
- 仅缓存 resolve 成功结果；失败不缓存（保留重试自愈语义）。
- vault mint / cacheKey / 302 逻辑不动——缓存的是 `resolveYoutubeStreams` 的产物。

### 2.3 `/bilibili/stream`（routes/bilibili.js）

- `biliResolveCache`（max 256，TTL 10min）：键 = `${bvid}|${cidParam}|${pageWanted}|${kind}|${prefer}`（`prefer` 用令牌门**之后**的终值——best/常规字节实体不同，绝不能共键）。
- `resolveStreamSetShared` 返回的 `set` 整体缓存（usable/cacheTier/cacheMuxed/pagePart 等全在内）；`noAvc1`/空 usable 判 404 的结果**不缓存**（cid 自愈/上游抖动可重试）。
- 命中后 vault mint 照常新铸。

### 2.4 `/qq/stream`（routes/qq.js）

- `qqResolveCache`（max 256，TTL 10min）：键 = `${mid}|${mmid}|${prefer}`。
- 缓存 `pickStream` 命中的 `hit`（含 `hit.url`，vkey 22h 有效）；miss（null）不缓存。

### 2.5 测试（tests/stream-resolve-cache.test.mjs + 端点回归）

- 纯工具：TTL 过期、LRU 挪尾与满容淘汰、delete、未命中。
- 端点级（若现有测试基建支持 mock 上游）：同键二次请求不重解（断言上游调用次数 1 次）；`retry=1` 绕过读但写新值。基建不支持则至少覆盖工具单测并在规格注明。

## 3. Android 改动（meowsync-android 仓）

### 3.1 `StreamUrlResolver` 正缓存

- 私有 LRU：`LinkedHashMap` accessOrder，cap 32，`TTL_MS = 60_000`；键 = `trackId|br`（br 仅 netease/qq 路径与音质相关——取 `settings.audioQuality.first()`，其余 provider 置 0）。
- `resolve()` 在命中正缓存时直接返回（**仅成功结果入缓存**；Unplayable/IO 异常不写，重试自愈语义不变）。
- 命中本地 `file://`（`downloads.audioFile`）的路径**不进缓存**——本就走盘不走网，且下载中→完成的迁移不能被缓存钉死。
- 线程：resolve 可能并发进入（loader 线程 runBlocking + 预热协程）——用 `Mutex`/synchronized 保护 Map 读写；不在锁内做网络。

### 3.2 `StreamPrefetcher`（新文件，core/playback/）

- `@Singleton`，注入 `QueueManager`（取 `queueState`）、`StreamUrlResolver`、`OkHttpClient`、`@ApplicationScope scope`。
- `init` 或显式 `start()`：collect `queueState` → 每次 `currentIndex`/`items` 变化：
  - 目标 = `items.getOrNull(currentIndex + 1)` + `items.getOrNull(currentIndex - 1)`（下一位优先，上一位兜底——双向都可能是用户去向；loop NONE 越界自然 null）。
  - 世代令牌：每批 `++generation`，旧批 Job cancel。
  - 每目标协程：`resolver.resolve(track.id)`（走 3.1 缓存）→ URI `http(s)` 则 OkHttp `GET`，`Range: bytes=0-0`，callTimeout 15s。
  - **302 终链捕获（关键——不依赖服务端部署）**：该 GET `followRedirects(false)`；
    3xx 响应取 `Location` → `serverUrlStore.absoluteUrl()` 归一（含 basePath 前缀）→
    `resolver.notePrefetchedStream(trackId, absolute)` 写回 3.1 正缓存。
    这样播放器 open 时 resolve 命中的是 `/audio-proxy/t/<token>` 终链（vault token
    2h 滑动/24h 封顶 ≫ 60s TTL），**跳过整个服务端 resolve 一跳**——即使服务端未
    升级 2.x 缓存，预热收益也完整落袋。非 3xx（直返 200/失败）照常弃 body 收工。
    vault URL 仅 http(s) 前缀校验后入缓存。
  - 每目标 `supervisor` 独立失败隔离；全部异常 `runCatching` 吞掉（预热失败零副作用），`CancellationException` 重抛。
  - `file://`/`content:` URI 跳过 GET。
  - `StreamUrlResolver` 加 `internal suspend fun notePrefetchedStream(trackId, absoluteUrl)`：
    与 `resolve()` 同口径取 br/host 算键写缓存；非 http(s) 不入。
- **去重**：`inflight: MutableSet<trackId>`（synchronized），同曲在途不重复。
- 挂接时机：`PlaybackController.init` 中 `prefetcher.start()`（controller 单例、init 已拉起 service 链）——或 `MeowSyncPlaybackService.onCreate` 注入调用，二选一，避免双 start；`start()` 幂等。
- 不动 `LocalFileLocator`、不动 `ResolvingDataSource` 装配。

### 3.3 线程/语义红线

- 预热不碰 `QueuePlayer`/`QueueManager.mutex`——只读 `queueState.value`。
- 预热并发 ≤2 协程，无队列入队语义影响。
- `skipToNext/Previous`、`noteFailureAndSkip`、`QueueOps.skipTarget` 一行不改——语义已由既有单测钉死。
- 离线：`resolve` 抛 `NO_NETWORK_LOCAL_ONLY` → runCatching 吞掉，下一批 transition 自然重试。

### 3.4 测试（app/src/test/）

- `StreamUrlResolver`：正缓存命中不重复打 `song_url`（fake MusicRepository 计数）；TTL 过期重打；失败不缓存；`file://` 本地命中不入缓存。
- 预热器核心：目标计算（next/prev/边界/空队列）抽纯函数 `prefetchTargets(items, currentIndex)` JVM 可测；世代取消/在途去重用 fake resolver+fake client 覆盖（fake 无法注入 OkHttp 时可将 HTTP 预热段抽象为可替换 lambda/接口）。

## 4. 验收

- [ ] 服务端 tests 全绿；三端点缓存键/写入路径评审确认无跨实体混键
- [ ] `:app:testDebugUnitTest` / `lintDebug` / `assembleDebug` 绿（JDK17）
- [ ] 真机：冷跳（未预载场景）tap→PLAYING 目标 **<1.5s**（基线 7.2s）；热跳 ≤200ms 不回退
- [ ] 连点 5 次下一首：无 FATAL、无队列漂移、最终落点正确
- [ ] 乱序/循环模式下 skip 语义不变（既有单测 + 真机抽检）
- [ ] 已下载曲 next/prev 仍走 file://（不发起无谓 GET）
- [ ] 离线：skip 走既有错误面，预热不刷屏不崩溃
