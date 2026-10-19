# IOS-G4 实跑取证报告（下载 / 续传 / 离线播放 / 存储隔离）

**目标**：在真 iPhone 模拟器上对「UI 触发下载 → 进度 → 落库 → 杀进程 → 冷启续传 → 离线播放 →
Files.app 可见性 → 备份排除」整链做可审计实跑取证——不是单测或代码走读。

**环境**：

- 模拟器：iPhone 17（UDID `562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211`，iOS 26，arm64）
- 构建：主检出 `/Users/meow/meowsync-android`（非 worktree，改动未提交）
  `./gradlew :app:linkDebugFrameworkIosSimulatorArm64` →
  `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug
  -destination 'platform=iOS Simulator,id=562FDC9E-…' test`
- 服务端：本机 `meowsync`（`/Users/meow/Code/meowsync`，`node server.js`，
  `DATA_DIR=/tmp/meowsync-g3-data API_PORT=32105`，LAN `http://<LAN_HOST>:32105`，
  账号 `spike/<REDACTED_PASSWORD>`）
- 取证：`xcodebuild test` 驱动 XCUITest（截图落 XCTAttachment → `xcresulttool export
  attachments`）；`simctl spawn … log show` 捞 `iosApp` / `iosAppUITests-Runner` 统一日志；
  `simctl get_app_container` + `sqlite3` 直读容器库表与文件系统；`xattr`/`ls -l@` 查备份排除。

## 〇、本轮代码改动（全部为取证性插桩 + 测试基建，无产品行为变更）

| 文件 | 改动 |
|---|---|
| `app/…/download/TrackDownloadManager.kt` | +`logInfo`：冷启动 `N 行 RUNNING→QUEUED`、孤儿 .part 清理数、`下载开始/完成`、中断原因（PAUSED/FAILED 同记）；`reapOrphanPartsGuarded` 改为返回清理数 |
| `app/…/download/DownloadTransport.kt` | G4 评审收口：新增共享 `redactUrlForLog`+`LOG_URL_TAIL`——命中 `/audio-proxy/` 的 URL 只记到 `t/`+token 前 6+`…`（vault token 32 字符原会随 `takeLast(72/96)` 全量落日志=凭证留痕）；引擎 `下载开始` 与传输 `GET` 两处同口径；未命中仍按尾 72 截 |
| `app/…/download/IosUrlSessionDownloadTransport.kt` | +`iosNsLog`：`GET resumeFrom=`（Range 发不发/从哪续）、`206 续传命中`/`206 错位`/`HTTP $code 全量重写`/`416（清档整下）`、`完成 bytes=/total=`；URL 经共享 `redactUrlForLog` 脱敏（G4 评审收口） |
| `iosApp/iosAppUITests/iosAppUITests.swift` | +371 行：`testDG4Enqueue`（UI 入队→等宿主杀）、`testEG4Resume`（冷启续传收尾）、`testFG4OfflinePlayback`（banner→未下载负样本→本地 file:// 播放）、`testHG4RebuildQueue`（重建 50 项搜索队列快照）+ 辅助函数（`enqueueRowAt`/`openDownloads`/`playFirstCompletedRow`/`inflightCount` 等）；全程 `G4TREE …` NSLog 标记 + `dump()` 无障碍树留痕 |

运行期产品缺陷：**零新增修复**。G3 阶段修的 `NSLog("%@")` 崩溃、嵌套 sealed `is` 塌缩、
ATS 明文等仍是前置条件（见 `IOS-G3-EVIDENCE.md`）。本轮仅测试侧反复修正了
Compose 无障碍树的查询脆弱点（动态树边枚举边变 → `if !e.exists { break }`；
`isHittable` 不可入 NSPredicate → Swift 侧过滤；队列行用 `label MATCHES '.*\d:\d\d.*'`
圈选以排除半渲染的「正在播放」行）。

## 一、场景纪年（2026-10-13 17:19–17:46，+0800）

| 时刻 | 动作 | 结果 |
|---|---|---|
| 17:20:4x | testD：登录→搜索「陶喆」→点首曲（建 50 项队列快照）→8 行「更多→下载」入队 | `G4TREE enqueued=8` |
| 17:20:52–17:21:11 | 引擎开泵：`下载开始` ×8，全部 `GET resumeFrom=0` | CFNetwork `status 206` 记录系播放链 AVPlayer Range（下载 GET 为 `resumeFrom=0` 不带 Range→200） |
| 17:21:2x | 宿主 `xcrun simctl terminate booted io.github.aimkiray.meowsync.ios` | 进程死；`.tmp/150633-f4ece9cf.part`=11,319,998B 留存 |
| 杀后 | 直读容器库 | `150633 RUNNING p=0.380 bytes=11319998/29773078`；`150619 RUNNING`；`150560 QUEUED` |
| 17:22:13 | testE：app.launch → | `TrackDownloadManager: 冷启动恢复：2 行 RUNNING→QUEUED` |
| 17:22:15–17:22:21 | 队列续跑 150560→150619→150633 | — |
| 17:22:21.327 | `DLTransport: GET resumeFrom=11319998 file=150633-f4ece9cf.part` | **带 Range 的续传请求实发** |
| 17:22:22.523 | `DLTransport: 416 resumeFrom=11319998（清档整下）` | 重解得的新 URL 是**另一表示**（m4a 4.08MB vs 杀时 29.77MB），offset 越界→416 合法；传输层清档 |
| 17:22:22.562 | `GET resumeFrom=0` → `完成 bytes=4083036` → `下载完成 id=150633 … .m4a` | 全量重下收口 |
| 17:44–17:45 | testH（在线重建队列：`items=50 src=SEARCH`）→ 停服 → testF | banner=1；队列点未下载曲；天天 file:// 播放 |

## 二、PASS / FAIL 对照表

| # | 校验项 | 结论 | 证据 |
|---|---|---|---|
| G4-1a | 真实 UI 入口触发下载（行菜单「更多→下载」×8） | **PASS** | `enqueued=8`；`下载开始 id=…` ×8；g4-04/05 |
| G4-1b | 下载屏在飞进度可见（进度条+大小 label） | **PASS** | g4-05-downloads-inflight |
| G4-1c | `COMPLETED` 行 + 物理文件 + 字节相等 | **PASS** | DB 8 行全 `COMPLETED bytes==totalBytes`；目录 8 音频+封面+歌词 |
| G4-2a | `simctl terminate` 中杀 | **PASS** | DB 残留 `RUNNING`；`.part` 11.3MB 在盘 |
| G4-2b | 冷启 stale `RUNNING→QUEUED` 恢复 | **PASS** | 日志「冷启动恢复：2 行 RUNNING→QUEUED」 |
| G4-2c | 续传请求带 Range/`resumeFrom=.part` 尺寸 | **PASS** | `GET resumeFrom=11319998`（恰为 .part 字节数） |
| G4-2d | Range/206 语义 | **PASS（正常路径）** | 播放链 AVPlayer 音频 GET 由 CFNetwork 记录 `status 206`（含 25.6MB 大响应——是播放链 Range 而非下载链：下载 `resumeFrom=0` 不发 Range）；下载侧续传请求实发 Range（`GET resumeFrom=11319998` 行）；服务端 Range 能力 curl 实证 `Range: bytes=0-1023` → `206 + content-range: bytes 0-1023/4083036` |
| G4-2e | 被杀那条的 **干净续传**（206 从 11319998 起） | **PASS（file_ 补取证转正，见 §七）** | 原轮 N/A：重解 URL 换表示（29.77MB→4.08MB m4a），旧 offset 越界，`416（清档整下）`→`resumeFrom=0`→完成，416 兜底本身符合预期。补轮：`file_` 固定表示曲杀后 `GET resumeFrom=81394144`→`206 续传命中 start=81394144`→追加 342MB→终件 sha256 与源逐字节一致 |
| G4-2f | 终件字节==DB==盘 | **PASS** | `150633` DB 4083036 == ls 4083036；8 行全等 |
| G4-3a | 停服后 banner「网络已断开——展示本地缓存内容」 | **PASS** | `banner=1`；`GET /ping?_t=…` → `-1004 Connection refused`（看门狗实探败）；g4-21 |
| G4-3b | 离线打开下载屏（本地缓存内容） | **PASS** | g4-22-offline-downloads |
| G4-3c | 已下载曲离线播放（LocalFileLocator→file://） | **PASS** | NowPlaying `天天 PlaybackRate 0→1`、CoreMedia `fpm durationAhead`、miniplayer「暂停」；播放 >10s 实走；g4-23/24/25 |
| G4-3d | 未下载曲离线不可播 | **PASS（不可播实证）/ 徽标 UNVERIFIED** | 队列点 `月亮代表谁的心` → current 切换、`song_url?id=150408` → `-1004`、rate=0 无音频；但 16s 内 a11y 树未见「失败：离线且未下载」徽标（`fail-labels=0`）。代码+单测口径：纯 OS 级断网才短路 `NO_NETWORK_LOCAL_ONLY`（`StreamUrlResolver.kt:109`）；服务器死≠NWPath 断，走 song_url 快败殊途同归「不可播」 |
| G4-4a | 产物在 `Documents/downloads/` | **PASS** | 容器 ls；g4-30 Files.app「我的 iPhone → iosApp → downloads」可见 |
| G4-4b | DB/prefs 在 `Library/Application Support/` | **PASS** | `meowsync.db(.shm/.wal/.lck)` + `settings.preferences_pb` |
| G4-5 | 备份排除 `NSURLIsExcludedFromBackupKey` | **PASS** | `xattr -l` / `ls -l@`：`com.apple.metadata:com_apple_backup_excludeItem: com.apple.MobileBackup`（downloads 与 .tmp 均带） |

## 三、数据库与文件系统硬证

杀时快照（app 已死直读）：

```
150633|天天|RUNNING|0.38020920753479|11319998|29773078|        ← .part 同字节数在盘
150619|小镇姑娘|RUNNING|0.0|0||
150560|讨厌红楼梦|QUEUED|0.0|0||
（其余 5 行 COMPLETED）
```

终态（容器 `…/Data/Application/2923BC7E-D245-4855-A67A-0FFCF388FFF6`）：

```
Documents/downloads/   [xattr: com_apple_backup_excludeItem]
  150623-98163264.mp3   26,189,986   普通朋友   (FLAC payload in .mp3)
  150432-26fb7768.mp3   29,694,633   爱我还是他 (FLAC)
  150520-a648e54f.mp3   27,211,467   Melody    (FLAC)
  150561-d5ad491f.mp3   33,929,426   蝴蝶      (FLAC)
  209615-814e1010.mp3   10,868,027   今天你要嫁给我 (ID3 MP3, 271.7s)
  150560-dd120ac8.mp3   28,289,217   讨厌红楼梦 (FLAC)
  150619-bb58e012.mp3   32,918,001   小镇姑娘   (FLAC)
  150633-f4ece9cf.m4a    4,083,036   天天      (ftyp DASH-M4A, ~252s)
  *.cover / *.lrc 副工件；.tmp/ 空
Library/Application Support/  meowsync.db + settings.preferences_pb   ← 不进 Files.app
```

FLAC 时长按 STREAMINFO 解码与库内 `dt` 逐曲吻合（如 150432 292.67s==292666ms），
150633 afinfo 252.19s ≈ dt 255.2s——终件真实可解码，非字节凑数。

## 四、关键日志链（`log show` 原样摘录，UTF-8 在导出中呈 mojibake 属终端显示问题）

```
17:22:13.732 TrackDownloadManager: 冷启动恢复：2 行 RUNNING→QUEUED
17:22:21.327 DLTransport: GET resumeFrom=11319998 file=150633-f4ece9cf.part url=…audio-proxy/t/pRo0R…
17:22:22.523 DLTransport: 416 resumeFrom=11319998（清档整下）
17:22:22.562 DLTransport: GET resumeFrom=0 file=150633-f4ece9cf.part
17:22:25.039 DLTransport: 完成 file=150633-f4ece9cf.part bytes=4083036 total=4083036
17:22:25.103 TrackDownloadManager: 下载完成 id=150633 bytes=4083036 file=downloads/150633-f4ece9cf.m4a
```

离线段（17:45 窗口）：

```
Task … url=http://<LAN_HOST>:32105/ping?_t=… finished with error [-1004] Could not connect
NowPlayingItem: 普通朋友(rate 0) → 月亮代表谁的心(rate 0)   ← 未下载曲点按：切了 current，播不起来
Task … song_url?id=150408&purpose=playback … error -1004   ← 解析层快败
FigAudioQueueTimingShimStop / AudioQueueStop              ← 原播放停
（稍后）NowPlayingItem: 天天 CalculatedPlaybackPosition 0.000330 / PlaybackRate 1.000000  ← file:// 真播
```

## 五、截图清单（`docs/spikes/assets/`）

| 文件 | 画面 |
|---|---|
| g4-00/01/02/03 | testD：冷启→home→搜索结果→点播中 |
| g4-04-enqueued | 8 曲入队后搜索结果页 |
| g4-05-downloads-inflight | 下载屏在飞（进度条+大小） |
| g4-10-relaunch / g4-11-resume-progress / g4-13-settled | testE：冷启→续传中→全收口 |
| g4-21-offline-banner / g4-22-offline-downloads | 离线 banner + 本地缓存列表 |
| g4-23/24/25 | 离线播放：miniplayer→全屏 player→进度推进对照帧 |
| g4-26-offline-queue / g4-27-offline-play-fail | 50 项队列（含未下载行）→点未下载行后 |
| g4-28-offline-final | 收尾回 home，banner 仍在 |
| g4-30-files-app | Files.app 中 downloads 目录可见 |
| g4-40-queue-rebuilt | testH 重建的 50 项队列 |
| g4-50-file-resume | §七补轮：file_ 206 续传收口后模拟器帧（DB/日志/shasum 为主证） |

（g4-06/12/14/20 为条件/循环截图，终轮未落帧，不影响上表结论。）

## 六、已知限制（明示，不外推）

1. ~~干净 206 续传未实测到~~ **（已由 §七补取证闭合）**：原轮被杀行的服务端表示在
   重解后变化（同曲换格式），命中 416→清档整下；「同表示下 offset 续传成功」经
   `file_` 固定表示曲复跑实证：`206 续传命中 start=81394144` + 追加写完 +
   终件 sha256 对源一致。
2. **未下载曲失败徽标未截获**：播放不可行已实证（切曲+song_url -1004+rate 0），但
   `失败：离线且未下载` 行徽标/「播放失败：」文案在观测窗内未出现（可能为瞬态 notice 已过期，
   或该失败态只记 player 层）。离线短路 `NO_NETWORK_LOCAL_ONLY` 需 **OS 级断网**才触发
   （`isOnlineNow` 为 NWPath，服务器被杀 ≠ 链路断）；本场景走的是「快败不可播」等价语义。
3. **后台 NSURLSession 休眠/唤醒续传未验**：杀的是前台进程，覆盖「冷启 stale 恢复+传输层
   Range 语义」；`NSURLSession` background-config 的系统级托管续传（app 挂起期间 OS 代管）
   未在本轮单独取证。
4. **仅模拟器**：真机（含 iCloud 备份实际排除、蜂窝门、低电/来电中断）未验。
   `NSURLIsExcludedFromBackupKey` 以 `xattr` 等价面取证，真机 MobileBackup 行为未验。
5. **内容表示注记**：6 个 `.mp3` 实载 FLAC、终件有 `.m4a`——服务端按重解结果定容器，
   扩展名是服务端语义不是 app bug；下载完成文件按真实容器解码均有效。
6. XCTest `TEST SUCCEEDED` ≠ 每个语义断言都过：测试以观察+留证为主（`banner=`/
   `fail-labels=` 打日志而非硬断言），上表结论均锚在日志/库/文件系统硬证而非测试退出码。
7. **Content-Range 只校验偏移、不校验表示身份（评审发现的共享技术债，见 §七）**：续传
   206 只核对 `Content-Range` 起始偏移==resumeFrom，不核对应答是否仍是同一
   表示——客户端不发 `If-Range`、不校验 `ETag`（android `OkHttpDownloader.kt:118-128`
   与 iOS classify 同口径）。服务端换表示且新表示恰好同长时，新旧字节会静默
   拼坏音频——本环境实跑的 416 是「不同长度」的幸运兜底，同长换表示无任何
   探测手段。服务端 `downloads.js` 已发 `ETag: W/"<size>-<mtimeMs>"` 并处理
   `If-Range`（不匹配即忽略 Range 回 200 全量），客户端接入点：存首响应
   ETag → 续传请求带 `If-Range` → 换表示自动落 200 全量重写。记为后续分片。

## 七、G4-2e 补取证：`file_` 固定表示的确定性 206 追加（2026-10-13 18:26–18:28，+0800）

**动机**：G4-2e 原轮 N/A——被杀曲重解 URL 换表示命中 416，「同表示 206 追加写」
未实证。`file_`/`local_uploads` 曲走 `/downloads/songs/<id>/file`——服务端固定
表示+完整 Range/416/ETag 语义（`downloads.js`），换表示变量被消去。

**曲目制备与方法披露（明示，不外推）**：

- `POST /uploads?kind=audio` 直传两枚合成 WAV：`file_mv6j71no4b6c3f04`
  （42,336,044B）与 `file_mv6jdnine864313c`（423,360,044B）——服务端登记
  `download_tasks` completed 行+`uploads/audio/` 落盘，工件 ETag 形如
  `W/"423360044-<mtimeMs>"`。
- **本服务端构建下 UI 不可达 `file_` 曲**：`GET /playlists` 出现 `local_uploads`
  伪单行，但 `GET /playlists/:id` 恒 `tracks: []`——上传只写 `download_tasks`
  不写 `playlist_tracks` 镜像（服务端刻意口径），客户端无 `/downloads/tasks`
  列表 API。故入队以**直写 app 容器 DB** 替代 UI：app 终止态下
  `sqlite3 meowsync.db` 插 `state=QUEUED` 行——`file_` 的 `audioUrl` 仅凭 id
  前缀解析（`IosDownloadPlanResolver.audioUrl` 的 `FILE_TRACK_ID_RE` 分支，
  track 凭据非必需），pump 摘头→worker→`transport.download` 链与 UI 入队
  完全同构。
- 42MB 首曲 ~5s 即下完杀不及已 COMPLETED（顺带实证 `file_` 全量下载链，终件
  sha256 对源亦一致）；423MB 复曲 ~58s 全程给了宽在飞窗（LAN 实速 ~8MB/s）。

**纪年**：

| 时刻 | 动作 | 结果 |
|---|---|---|
| 18:26:16 | launch（新装 Debug 包含 `redactUrlForLog`） | `下载开始 id=file_mv6j71no4b6c3f04`→`GET resumeFrom=0`→`完成 bytes=42336044`→`下载完成 … .wav`（file_ 全量下载链顺带实证） |
| 18:27:06 | launch（423MB 曲 QUEUED 行已播种） | `GET resumeFrom=0 file=…-806436d2.part` 开下 |
| 18:27:16 | 宿主 `simctl terminate`（.part 80MB+ 后轮询触发） | `.part`=**81,394,144B** 留存；DB `RUNNING p=0.192 bytes=81394144/423360044` |
| 18:27:25 | 冷启 | `冷启动恢复：1 行 RUNNING→QUEUED` |
| 18:27:25.960 | 续传请求实发 | `DLTransport: GET resumeFrom=81394144 file=…-806436d2.part` |
| 18:27:25.975 | **同表示 206** | `DLTransport: 206 续传命中 start=81394144` |
| 18:28:05 | 追加 341,965,900B 收口 | `完成 bytes=423360044 total=423360044`→`下载完成 … .wav` |

**关键日志链**（`log show` 原样摘录）：

```
18:27:25.955 TrackDownloadManager: 冷启动恢复：1 行 RUNNING→QUEUED
18:27:25.960 TrackDownloadManager: 下载开始 id=file_mv6jdnine864313c url=ads/songs/file_mv6jdnine864313c/file?playlistId=local_uploads&kind=audio
18:27:25.960 DLTransport: GET resumeFrom=81394144 file=file_mv6jdnine864313c-806436d2.part url=ads/songs/file_mv6jdnine864313c/file?playlistId=local_uploads&kind=audio
18:27:25.975 DLTransport: 206 续传命中 start=81394144
18:28:05.215 DLTransport: 完成 file=file_mv6jdnine864313c-806436d2.part bytes=423360044 total=423360044
18:28:05.230 TrackDownloadManager: 下载完成 id=file_mv6jdnine864313c bytes=423360044 file=downloads/file_mv6jdnine864313c-806436d2.wav
```

（`url=` 尾 72 截为 `redactUrlForLog` 非 `/audio-proxy/` 分支——本段 URL 无
vault token；新代码在实跑中同步生效。歌词副件 `kind=lyrics` → 404 记 error
不置 FAILED，副工件缺席属预期。）

**字节级硬证**：

- `sha256(终件) == sha256(上传源)`：`.part` 81MB 前缀 + 206 追加 342MB
  拼接结果与源文件**逐字节一致**——「同表示 206 追加写」不止状态机收口，
  字节正确性实证（换表示同长拼接会坏的那类损坏此处不可能隐形发生）。
- DB 终态：`file_mv6jdnine864313c|COMPLETED|1.0|423360044|423360044|
  downloads/file_mv6jdnine864313c-806436d2.wav`；`.tmp/` 空。
- 截图 `g4-50-file-resume`（`docs/spikes/assets/`）。
