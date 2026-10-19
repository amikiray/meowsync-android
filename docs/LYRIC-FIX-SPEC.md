# LYRIC-FIX-SPEC — 歌词加载/译文/高亮居中修复

实机证据（<DEVICE_ID>, <LAN_HOST>:31001）：

- netease 曲 `/lyric` → lrc+tlyric+romalrc 正常，译文/罗马音渲染正常；
  但 `animateScrollToItem` 把当前行钉在列表**顶缘**而非视口中央（截图 lyr_ne2.png）。
- yt_ 曲 `/lyric?id=yt_*` → HTTP 400「非法 lyric id」（必败白跳）；`/lyric/external`
  级联实测 8–45s（服务端 45s deadline）；设备上 ~35s 后落「暂无歌词」。
- Web 端 `usePlayer.js` 已有 `/ai/lyric-translate`（POST {id}，id 支持数字/
  `qq_<mid>`/`(ytm|lrclib|kugou)_*` extId）+ `/ai/status` 探针 + 会话缓存；
  Android 端零调用 —— 译文缺失的系统根因。
- `csrfOriginOk`：无 Origin 头即放行（非浏览器客户端豁免）→ Retrofit POST 天然合法。

## A. 数据链（LyricsRepository/Api/Model/Interceptor/ViewModel/LyricLine）

### A1. 跳过必败的 `/lyric`
`neteaseBundle`：仅 `NETEASE_ID_RE.matches(track.id)`（`^\d+$`，已存在于
`core/util/IdPrefixes.kt`）才调 `music.lyric`；yt_/bv_/其他直走 external。
qq/file_ 链不变。

### A2. Bundle 级缓存 + 在途去重
- `bundle(track)` 结果（`LyricsResult`+`raw`）按 `track.id` 入
  `LinkedHashMap` LRU（access-order，cap 48 逐最旧，synchronized 访问）。
- **不缓存 Empty**——外部级联截断 miss 可自愈；重查时服务端自带
  pos 6h/neg 10min 缓存，代价一跳。
- 在途去重：`ConcurrentHashMap<String, CompletableDeferred<Bundle>>`
  putIfAbsent 模式，后入者 await 首个结果。`fetch`/`rawLrc` 同享。

### A3. AI 译文接入（对齐 web usePlayer.postProcessLyrics ②号步）
- `Lyrics.kt` 模型：`AiStatusResponse{code,enabled,model?}`、
  `AiLyricTranslateBody{id}`、`AiLyricTranslateResponse{code,tlyric?,source?,skipped?,lines?,cached?}`。
- `MeowSyncApi`：`@GET("/ai/status") aiStatus()`、
  `@POST("/ai/lyric-translate") aiLyricTranslate(@Body)`。
- `Interceptors.timeoutForPath`：`last=="lyric-translate" && prev=="ai" -> 240_000`
  （服务端翻译 deadline ~150s，web 给 300s）。
- Repository：
  - `aiEnabled()`：会话级探针（成功才记忆，失败下轮重探）。
  - `lyricTranslation(lyricId)`：POST→tlyric LRC 文本|null；会话 Map
    记忆含 null（skip/already-zh/无词不重打）；请求异常不缓存。
  - `translatableLyricId(track, result)`：`result.extId`（^(ytm|lrclib|kugou)_）
    优先；否则 track.id 为 `NETEASE_ID_RE`/`QQ_TRACK_ID_RE` 时用之；其余 null。
- `LyricLine.kt`：`attachTranslations(lines, trans: List<LrcParser.Line>)`
  —— 复用 `nearestText` 双指针窗附着；`timeMs<0` 行与已有 translation 行不动。
- `LyricsViewModel`：load() 落词后后台异步 `postProcessTranslation`：
  条件 = `result.synced && lines.any{timeMs>=0} && lines.none{translation!=null}`
  `&& translatableLyricId != null && aiEnabled()`；注入 `@ApplicationScope`
  `CoroutineScope`（di/AppModule 已有）跑 translate —— 切歌不中止服务端
  翻译（落库后下次零成本命中，web 同策略）；回写 `_ui.lines` 前查
  `trackId` 属主。译文异步后贴 = 首屏词先出（web 同 UX）。

### A4. 测试（app/src/test）
- `LyricsRepositoryTest` 增补：yt_ 曲不打 `neteaseApi`（handler 断言）；
  缓存命中零请求；Empty 不缓存；`attachTranslations` 窗附着/同文压制/
  -1 行跳过；`translatableLyricId` 各 id 形态。
- Fake `MeowSyncApi` 补两个新方法（默认 `error("unused")` + handler 槽）。

## B. 高亮居中（LyricsScreen.kt）

- `BoxWithConstraints` 取 lyric 视口高 `vpH`；LazyColumn
  `contentPadding = PaddingValues(vertical = vpH/2)`；删固定 spacer item，
  item index = 行 index。
- 滚动目标：`scrollOffset = (itemH - vpH)/2`（= 行顶探出视口顶缘的负值 → 居中）。
  行高不固定（译文/罗马音/折行）：先以估算 `AVG_ROW_PX`（~96dp 转 px）发
  `animateScrollToItem`/`scrollToItem`，落位后读
  `layoutInfo.visibleItemsInfo` 实测 `info.offset/size` 做**增量修正**
  `scrollToItem(index, applied + (info.offset - (vpH-info.size)/2))`，
  |偏差|>8px 才修——约定无关的自我校正。
- currentLine=-1（首行前间奏）不滚动；用户滚动抑制窗口逻辑不变；
  `listState` 仍 `remember(trackId)` 键控。
- 保留：行点击 seek、闪烁指针、微缩放、±0.5s OffsetBar、StaticLyrics。

## 验收
- 构建+lint+单测绿（JDK17，`:app:assembleDebug`/`:app:lintDebug`/`:app:testDebugUnitTest`）。
- 真机 <DEVICE_ID>：netease 曲当前行视觉居中（截图取证）；译文三行态保持；
  yt_ 曲二次进屏词秒出（缓存）；外语曲无译文时 AI 译文后贴出现（若服务端 AI 开）。
