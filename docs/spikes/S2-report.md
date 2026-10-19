# S2 报告：AVPlayer 取流证伪（iOS Phase 0）

- **规格源**：`docs/IOS-ADAPTATION-SPEC.md` §6 Phase 0 S2（验收口径逐字执行）
- **日期**：2026-10-11 ｜ **执行**：子代理（机械执行，无产品代码改动）
- **证据平台标注**：`iOS实测` = iPhone 17 Simulator iOS 26.3.1 (23D8133) 内 spawn 运行的 arm64 iOS 二进制；`macOS实测` = `swift *.swift` 直跑；`HTTP层` = curl -v
- **最坏组合已构造**：登录态（users 非空）+ `DOWNLOAD_TOKEN` 配置 + IP 字面量 HTTP（`http://127.0.0.1:32102`）

## 0. 定案结论（先行）

| 播放链 | 定案路径 | 实测 |
|---|---|---|
| **provider 流**（youtube/netease/bilibili/qq） | **② resolver 追 302 → vault 终链裸喂 AVPlayer（免注入）** | ✅ iOS 实测播放+seek（youtube 426s 音频、netease 326s FLAC 均过） |
| **`file_` 与 token 门控路径** | **③ `AVURLAssetHTTPHeaderFieldsKey` 注入 —— 首选定案** | ✅ iOS 实测：`Cookie: ms_session=<REDACTED-TOKEN>` 与 `x-download-token` 两路均播放+seek 通过 |
| ④ `AVAssetResourceLoaderDelegate` | **官方兜底已跑通**——非纸面评估，最小实现 iOS 实测播放+seek 全过 | ✅ 可作为 ③ 失效时的替换件（~115 行核心，`resource-probe.swift:70-184`） |
| vault 失效恢复 | 重启后旧终链 404 `stream token expired` → AVPlayer `NSURLErrorDomain#-1100` → 重解析恢复 | ✅ iOS 实测全链 |

**① 结论**：`<provider>/stream` 裸喂在最坏组合下必死 401（门控在 302 之前，根本走不到重定向）；注入凭据后 AVPlayer **确实跟随 302**（yt_token 行 duration 与直喂 vault 逐秒一致）。故 ② 为 provider 流定案路径，① 仅作「302 跟随能力」登记——已登记为**成立**。
**额外发现（超矩阵）**：bilibili `kind=audio` 终链是 **DASH/fMP4 分片**（`ftyp iso5`+`dash` brand，无独立 moov 播放语义）→ AVPlayer `-11828 Cannot Open`——**与凭据无关的内容格式限制**；`kind=video` 走渐进 mp4（`ftyp isom`+moov，video/mp4）→ iOS 实测可播可 seek。qq 上游 404（无大会员 cookie 的常规降级）。二者均为**上游/容器可用性**，与门控语义分离记录。

## 1. 环境与夹具

| 项 | 值 |
|---|---|
| server | `/Users/meow/Code/meowsync` `node server.js`（只读使用）；`API_PORT=32102 HOST=0.0.0.0 DOWNLOAD_TOKEN=<REDACTED-TOKEN> DATA_DIR=/tmp/meowsync-s2-data` |
| 登录态 | `/auth/setup` 建 `spike2` → `/auth/login` 得 `ms_session=<REDACTED-TOKEN>`（会话持久化于 DATA_DIR SQLite，重启不失） |
| file_ 夹具 | `say`+`afconvert` 产 41.7s AAC/m4a 166635B → `POST /uploads?kind=audio` → `songId=file_mv3zdnyj46e86c2d`；终链 `/downloads/songs/<id>/file?playlistId=local_uploads&kind=audio` |
| provider 夹具 | youtube `v=dQw4w9WgXcQ`；bilibili `bvid=BV1GJ411x7h7`；netease `id=347230&level=exhigh`；qq `mid=0039SuNz07GpVl`（非 VIP） |
| iOS 复验 | `xcrun simctl create S2Probe "iPhone 17"` → UDID `21DDAE81-8976-42AC-892E-93EE5411D530`，`simctl spawn` 跑 `/tmp/s2/{probe,resource-probe}-ios`（`xcrun -sdk iphonesimulator swiftc -target arm64-apple-ios17.0-simulator` 编译） |
| 探针判定 | `AVPlayerItem.status==readyToPlay` → `play()` 至 currentTime≥1.5s → `seek(to: 0.6×duration, tolerance .zero)` → 完成后 currentTime≈目标（±1s）且续播 1.5s 内前进>0.3s |

## 2. 矩阵逐行结论

| # | 请求形态 | 期望 | 实测 | 证据（平台） |
|---|---|---|---|---|
| 1a | `GET /youtube/stream?v=` 裸喂 AVPlayer | 最坏组合下门控拦截 | ❌ `NSURLErrorDomain#-1013`（HTTP 401；AVPlayer 栈把 401 映射为 -1013） | s2-probe-ios.log 1a（iOS实测）/ s2-probe-macos.log 1a（macOS） |
| 1b | 同上 + `x-download-token` 注入 | 过门→跟随 302→vault→播放 | ✅ readyToPlay duration=426.13s，seek 255.68s 准、续播+1.43s | s2-probe-ios.log 1b（iOS实测） |
| 1b' | 同上 + `Cookie: ms_session` 注入 | 同上 | ✅ 播放+seek（duration/seek 值逐秒一致） | iOS实测（补跑，见 `s2-probe-ios.log` L45-49） |
| 1c | `GET /bilibili/stream?bvid=` 裸喂 | 401 | ❌ -1013 | s2-probe-ios.log 1c（iOS实测） |
| 1d | 同上 + token | 过门 | ⚠️ 过门成功但内容 -11828（dash/fmp4 不可解析，非凭据问题） | s2-probe-ios.log 1d（iOS实测）+ s2-curl-vault.txt 字节嗅探 |
| 2a | youtube vault 终链裸喂（无凭据） | 免鉴权播放+Range seek | ✅ 播放+seek | s2-probe-ios.log 2 vault_youtube（iOS实测） |
| 2b | netease vault 终链裸喂 | 同上 | ✅ FLAC 原生播放+seek（duration=326.01s） | s2-probe-ios.log 2 vault_netease（iOS实测） |
| 2c | bilibili kind=audio vault 裸喂 | — | ❌ -11828 Cannot Open（DASH fmp4，内容格式限制） | s2-probe-ios.log 2 vault_bilibili + s2-curl-vault.txt |
| 2d | bilibili kind=video vault 裸喂 | — | ✅ 渐进 mp4 播放+seek（duration=212.26s） | s2-probe-ios.log 2 vault_bilivideo（iOS实测） |
| 3a | `file_` 终链裸喂（负对照） | 401→AVPlayer 失败 | ❌ -1013 | s2-probe-ios.log 3a（iOS实测）；HTTP 401+`x-ms-auth: required` 见 s2-curl-file-gated.txt A |
| 3b | `file_` + `Cookie: ms_session` | 播放+seek | ✅ 播放+seek（41.72s，seek 25.03 准） | s2-probe-ios.log 3b（iOS实测） |
| 3c | `file_` + `x-download-token` | 播放+seek | ✅ 播放+seek | s2-probe-ios.log 3c（iOS实测） |
| 4a | qq/bilibili stream GET 无凭据 | 401 | ✅ 全 401（含 song_url） | s2-curl-provider.txt（HTTP层） |
| 4b | 同端点 + `x-download-token` | 过门 | ✅ bilibili/youtube/qq 302、song_url 200 JSON | s2-curl-provider.txt（HTTP层）；qq 上游 404 单列 |
| 5a | ④ ResourceLoader `file_` 无凭据 | 失败 | ❌ -11800（delegate finishLoadingWithError(401) 上传） | s2-probe-ios.log 4a（iOS实测） |
| 5b | ④ ResourceLoader `file_` + Cookie | 播放+seek | ✅ | s2-probe-ios.log 4b（iOS实测） |
| 5c | ④ ResourceLoader `file_` + token | 播放+seek | ✅ | s2-probe-ios.log 4c（iOS实测） |
| 6 | vault 失效恢复 | 重启→旧链死→重解析恢复 | ✅ 旧链 404 `stream token expired` / AVPlayer -1100 → 新链播放+seek | s2-vault-expiry.txt（iOS实测+HTTP层） |

矩阵 14 行 + 4 行补充 iOS/macOS 双平台一致（两份 probe log 逐行可对拍）。

## 3. 关键机制取证

### 3.1 门控语义（HTTP层，证据 s2-curl-file-gated.txt / s2-curl-provider.txt）

- `file_` 裸 GET → `401` + `x-ms-auth: required` + JSON 体——**无 302、不进 vault**（`/downloads` 在 `api-path` API 前缀、`PUBLIC_GET_PREFIXES` 仅 `/audio-proxy/t/`）。
- `file_` + `Cookie: ms_session=<REDACTED-TOKEN>` → `200 audio/mp4` + `accept-ranges: bytes`；+ `x-download-token` → `200`；Range `bytes=100000-150000` → `206` + `content-range`。
- provider `/stream`（bvid/mid/v 参数）与 `/song_url` 裸 GET → 全 `401`；+ token → bilibili/youtube/qq `302 Location: /audio-proxy/t/<token>`（相对 Location，AVPlayer 跟随无碍）、netease `200` JSON 内嵌 vault URL。
- vault `/audio-proxy/t/<token>` 裸 GET `Range` → `206`（PUBLIC_GET 免鉴权成立）。

### 3.2 ① provider 流裸喂/注入

- 裸喂：门控在 302 之前，AVPlayer 栈只见 401（-1013）——最坏组合下 ① 单独不可用，**与规格预期一致**。
- 注入后（token 或 Cookie 任一）：AVPlayer 栈跟随 `302 Location: /audio-proxy/t/…` → vault 200/206 → 播放+seek。duration=426.13s 与直喂 vault 终链逐秒一致，证明走了完整重定向链。

### 3.3 ② vault 终链（provider 流优选路径）

- 免注入：vault URL 裸喂即播（PUBLIC_GET）。
- seek：AVPlayer 的 Range 请求经代理透传上游，206 正常——`seekTo` 精确到目标 ±0.01s 级，续播正常。
- 注：file_/youtube 行 seek 前已全量缓冲（loadedSec≈duration），seek 可能由内存缓冲满足而非新发 Range 请求；Range 实证在 netease 行（36.0/326 缓冲、seek 195.60 成功）+ file_ 端点 curl 206。

### 3.4 ③ `AVURLAssetHTTPHeaderFieldsKey`（定案首选）

```swift
AVURLAsset(url: u, options: ["AVURLAssetHTTPHeaderFieldsKey": [
    "Cookie": "ms_session=<REDACTED-TOKEN>",          // 会话形态（运行时注入 token）
    "x-download-token": dlToken             // token 形态（二者按部署择一/并给）
]])
```

- `file_` 终链：Cookie 与 token 两路 iOS 实测播放+seek 全过；负对照不注入必失败（-1013）。
- token 门控 provider GET：同一 options 注入即过门并跟随 302（yt_token/yt_cookie/bili_token/bili_cookie 四组证据；bili 组过门后死于内容格式非凭据）。
- iOS 26.3.1 模拟器上该未文档化 key **仍生效**（业界沿用口径同）。
- 注意：注入头对 AVPlayer 媒体栈全部 HTTP 请求生效（含 302 后）；本部署 vault 免鉴权，重定向后是否继续带头不构成风险点。

### 3.5 ④ `AVAssetResourceLoaderDelegate`（官方兜底，已跑通）

实现：`spikes/avplayer/macos-probe/resource-probe.swift` 内 `MSResourceLoader`（~115 行核心，`resource-probe.swift:70-184`）：

- `AVURLAsset(url: msstream://…)` → `resourceLoader.setDelegate(loader, queue:)`
- `shouldWaitForLoadingOfRequestedResource`：`msstream→http` scheme 改写 + 注入凭据头 + `dataRequest.requestedOffset/requestedLength`→`Range` 头，一 loadingRequest 一 URLSession task
- `didReceive response`：`Accept-Ranges/206`→`isByteRangeAccessSupported`，`Content-Range /total`→`contentLength`，`Content-Type`→UTI 标识符喂 `contentType`（两平台签名同为 `String?`）
- `didReceive data`：流式 `dataRequest.respond(with:)`；`didCancel` 按 taskIdentifier 反查 cancel；`didComplete` finishLoading
- 实测：iOS 上 `file_`+Cookie/token 播放+seek 全过；无凭据负对照按预期 -1180x 失败。
- **成本结论**：比 ③ 贵（自管 session/Range/取消/并发窗），但无审核风险且凭据逻辑完全自控。**③ 失效时的直接替换件已就绪**，不需要二次 spike。

### 3.6 vault 失效恢复（证据 s2-vault-expiry.txt）

- 重启前：vault Range `206` + iOS probe 播放+seek。
- `kill` server → 端口 1s 释放 → 新实例（lsof 实录 pid）：旧终链 `404 {"code":404,"message":"stream token expired"}`；iOS probe → `NSURLErrorDomain#-1100`（404 映射）。
- 重解析 → 新终链 → iOS 播放+seek 恢复。
- Phase 2 P6 落点：`-1100`(404)/`-1013`(401)/`-11800` 系列即重解析触发信号；会话与 file_ 资产在 DATA_DIR SQLite 持久化，重启后 Cookie 仍有效（跨重启矩阵行可证）。

## 4. 超矩阵发现（单列，非阻塞）

1. **bilibili `kind=audio` 不可播**：终链字节 `ftyp iso5 + dash/msix`——DASH/fMP4 分片形态，AVPlayer -11828。`kind=video` 渐进 mp4 可播。iOS 端 bilibili 音频需：a) 改走 video 档渐进 mp4（音轨可播但带宽浪费）；b) 服务端转封装；或 c) 接受 bilibili 音频在 iOS 不可播并走不可播归因。→ 建议立项进 Phase 2 风险表（与 R-4 opus/webm 同族：容器/编码面）。
2. **qq 上游 404**：无 `QQ_COOKIE` 时 `/qq/stream` mint 成功但代理回源 404「上游返回 404」——大会员/签名链降级，按既有预期（门控语义本身已证）。
3. **netease FLAC**：`/song_url` 返回 `audio/mpeg` 头但实体是 fLaC——AVPlayer 原生可播，无适配负担。
4. **youtube 上游本机可达**（与先验「多半不可达」相反），证据在案。

## 5. 定案（回写 §6 S2 验收口径）

- **provider 流 = vault 免注入（②优选）**：成立。resolver 追 302 → `/audio-proxy/t/<token>` 裸喂 AVPlayer，播放+Range seek iOS 实测通过。
- **`file_` 与 token 门控路径 = 凭据注入（③首选实测 / ④官方兜底）**：成立且为**必需项**。③ `AVURLAssetHTTPHeaderFieldsKey` 在 iOS 26.3.1 实测生效（Cookie、x-download-token 两路，file_ 与 provider 门控 GET 均过）；④ ResourceLoader 最小实现已实跑通过（兜底就绪）。
- **① 裸喂 provider**：最坏组合下不可行（门控 401）；注入后 302 跟随能力已登记为成立——② 仍是优选（少一次 302 往返、无需凭据）。
- **恢复路径**：vault 失效→-1100→重解析→恢复播放，iOS 实测闭环。

G0 所需 S2 可行路径：**存在且双保险**（③实测 + ④兜底）。

## 6. 文件清单（本 spike 新建）

| 文件 | 行数 | 字节 | 说明 |
|---|---:|---:|---|
| `spikes/avplayer/README.md` | 51 | 2560 | 工程说明+复跑手册 |
| `spikes/avplayer/macos-probe/probe.swift` | 130 | 5035 | ①②③ 探针（macOS/iOS 同源） |
| `spikes/avplayer/macos-probe/resource-probe.swift` | 243 | 10574 | ④ ResourceLoader 最小实现+探针 |
| `spikes/avplayer/macos-probe/run-matrix.sh` | 58 | 3155 | 矩阵复跑脚本 |
| `docs/spikes/S2-report.md` | 本文件 | — | 报告（SHA 见交付消息） |
| `docs/spikes/assets/s2-curl-file-gated.txt` | 140 | 5542 | file_ 门控 curl -v 全记录 |
| `docs/spikes/assets/s2-curl-provider.txt` | 39 | 1928 | provider 401/302/JSON 取证 |
| `docs/spikes/assets/s2-curl-vault.txt` | 54 | 2590 | vault 206/404 + 容器嗅探 xxd |
| `docs/spikes/assets/s2-probe-ios.log` | 49 | 3553 | iOS 全矩阵 RESULT 行（14+2 补充） |
| `docs/spikes/assets/s2-probe-macos.log` | 43 | 3143 | macOS 全矩阵 RESULT 行 |
| `docs/spikes/assets/s2-vault-expiry.txt` | 25 | 1511 | vault 失效恢复取证 |

SHA256 与精确度量见交付消息（写时点后补，免自指漂移）。

## 7. 清理

- server 实例（pid 以 lsof 实录取）报告交付前 kill；DATA_DIR=/tmp/meowsync-s2-data 系临时目录。
- S2Probe 模拟器（UDID 21DDAE81-…）：shutdown 后保留（无破坏性，复跑可直接 boot）。
- `/Users/meow/Code/meowsync` 零改动；本 spike 不做 git commit。

## 8. 未决/不确定项

1. `AVURLAssetHTTPHeaderFieldsKey` 未文档化——iOS 26.3.1 实测有效，但未来系统版本存在失效风险（R-1 已载）；④ 兜底实现已就绪可切换。
2. 注入头在 302 之后的传递性行为未在「重定向目标也要凭据」的形态下单独隔离（本部署 vault 免鉴权，无区分面）——对定案无影响。
3. bilibili 音频 DASH 形态是否普遍（本样本 1 个 bvid）；qq 有 `QQ_COOKIE` 时签名链是否可用未验（环境无 cookie）。
4. 真机（非模拟器）AVPlayer 行为未验——模拟器媒体栈与真机同源但硬件解码路径不同，建议 Phase 1 前做一次真机 smoke。
5. AVPlayer 对 vault 终链的并发 Range 窗口管理行为未压测（单 seek 验证充分；多并发 seek 压力面留给 Phase 2 P2 集成期）。
6. **ATS 语境漏记**：`simctl spawn` 直跑的探针进程无 app bundle，ATS 根本不生效——矩阵中 IP-literal `http://` 各腿均是在无 ATS 约束语境下验证的。真 app bundle 下 `http://<IP>` 请求会被 ATS 拦（-1022），需在 Info.plist 配 `NSAppTransportSecurity` 例外（`NSAllowsLocalNetworking`/`NSAllowsArbitraryLoads`，域名部署时另可按域例外）方可在 IP-literal HTTP 部署下取流；S2 未在 app-bundle 语境复验 ATS 行为。
