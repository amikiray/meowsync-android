# iOS Phase 0 — Spike S1：CMP 冒烟

单屏 Compose Multiplatform app 跑上 iOS 模拟器，Ktor Darwin 客户端打真实本地
meowsync 服务端 `/ping` + `/auth/login` + `/song_url`，并证明 `ms_session`
cookie 经 NSUserDefaults 持久化后跨进程重启存活（`GET /auth/me` 免重登 200）。

**结论：6/6 验收项全部通过，无降级项。**

---

## 1. 版本基线（全部实测）

| 项 | 值 |
|---|---|
| 机器 / macOS | Mac mini Apple M4 / macOS 15.8.1 |
| Xcode | 26.3 (Build 17C529)，`/Applications/Xcode.app` |
| Swift | 6.2.4 (swiftlang-6.2.4.1.4 clang-1700.6.4.2) |
| iOS Simulator runtime | iOS 26.3 (26.3.1 - 23D8133) `com.apple.CoreSimulator.SimRuntime.iOS-26-3` |
| 模拟器设备 | `S1-iPhone17`（devicetype `iPhone-17`）UDID `25FAC712-266F-4A00-8609-9AD8450DCAF9` |
| Gradle | 8.14.3（wrapper，复用根仓 distribution） |
| JDK | Homebrew openjdk 17.0.20.1 `/opt/homebrew/opt/openjdk@17` |
| Kotlin | 2.3.21（multiplatform + plugin.compose + plugin.serialization） |
| Compose Multiplatform | **1.12.1**（`org.jetbrains.compose`，当时最新 stable；与 Kotlin 2.3.21 实测兼容，一次解析通过未降档） |
| Ktor client | **3.6.0** `ktor-client-darwin` |
| kotlinx.serialization | 1.11.0 |
| kotlinx-coroutines | 1.11.0 |
| IPHONEOS_DEPLOYMENT_TARGET | **15.0**（xcodebuild 目标三元组 `arm64-apple-ios15.0-simulator`，编译链接全过，未触发更高下限） |

依赖解析过程中的两则实测事实：

- **`io.ktor:ktor-client-cookies` 在 Ktor 3.x 不存在**——`HttpCookies`/`CookiesStorage`
  自 3.0 起并入 `ktor-client-core`（`io.ktor.client.plugins.cookies.*` 包名不变）。
- CMP 1.12 的 `compose.runtime/foundation/material3/ui` 字符串访问器已 deprecated
  （`Specify dependency directly`），仍解析到插件内置版本；本 spike 沿用访问器，
  警告级不阻断。后续正式工程宜写直 `org.jetbrains.compose.*` 显式坐标。

## 2. 骨架形态与装配

```
spikes/cmp-smoke/               自包含 KMP+CMP 工程（自带 settings.gradle.kts）
├── settings.gradle.kts         rootProject.name="cmp-smoke"; include(":composeApp")
├── build.gradle.kts            插件 apply false 壳
├── gradle.properties           org.gradle.java.home=/opt/homebrew/opt/openjdk@17
├── gradlew + gradle/wrapper/   根仓 wrapper 副本（LF 化，自包含可执行）
├── gradle/libs.versions.toml   版本目录
├── composeApp/
│   ├── build.gradle.kts        仅 iosArm64()+iosSimulatorArm64()，static framework baseName="ComposeApp"
│   └── src/{commonMain,iosMain}/kotlin/meow/meowsync/spike/
│       ├── App.kt              单屏 UI + SPIKE_AUTO 自动序列 + 结果日志
│       ├── ApiClient.kt        Ktor 四动作封装（ping/login/songUrl/authMe）
│       ├── PersistentCookieStorage.kt   CookiesStorage 实现（见下）
│       ├── Platform.kt         expect object SpikePlatform + expect createSpikeHttpClient
│       ├── Platform.ios.kt     actual：NSUserDefaults/POSIX fputs/NSProcessInfo/Darwin engine
│       └── MainViewController.kt        ComposeUIViewController 入口
└── iosApp/
    ├── iosApp.xcodeproj/       手写最小工程（单 target + shared scheme）
    └── iosApp/{iOSApp.swift,Info.plist} SwiftUI 壳 + ATS 局域网豁免
```

- **Ktor 装配**：`HttpClient(Darwin){ HttpCookies{storage=PersistentCookieStorage} ;
  ContentNegotiation(kotlinx.json) ; HttpTimeout(60s/15s) }`，engine 引用留在
  iosMain（`expect fun createSpikeHttpClient`）。
- **cookie 存储**：`PersistentCookieStorage : CookiesStorage` 只认 `ms_session`。
  `addCookie`（login 响应 Set-Cookie 经插件回调）→ 值落
  `NSUserDefaults["ms_session"]` + `synchronize()`（`simctl terminate` 等价
  杀进程，不等 cfprefsd 异步冲刷）；`get(requestUrl)` 用盘上值现场拼
  `Cookie(domain=requestUrl.host, path="/", encoding=RAW)` 供回——重启后新进程
  首请求即自动携带。`value.isBlank()` 视为登出清除。
- **免点按自动序列**：`NSProcessInfo.environment["SPIKE_AUTO"]`（经
  `simctl launch` 的 `SIMCTL_CHILD_SPIKE_AUTO=…` 注入）在冷启动 `LaunchedEffect`
  里按序执行动作；每行结果写 UI 日志 + `Documents/s1-run.log`（POSIX `fopen/"a"`
  追加，跨进程续写）——模拟器无法注入点击/键盘，这是可复现的验收通道；
  UI 按钮同样真实存在供手动使用。
- **iOS-only**：无 `androidTarget`，无 android 依赖。
- **Info.plist**：`NSAppTransportSecurity.NSAllowsLocalNetworking=YES`、
  `NSLocalNetworkUsageDescription`、`UILaunchScreen` 空壳；`TARGETED_DEVICE_FAMILY=1`
  在 pbxproj buildSettings。

## 3. 服务端（临时实例，已清理）

```bash
cd /Users/meow/Code/meowsync
mkdir -p /tmp/meowsync-s1-data
DATA_DIR=/tmp/meowsync-s1-data API_PORT=32101 HOST=0.0.0.0 node server.js   # 后台
```

- `/Users/meow/Code/meowsync` 全程只读，未改任何文件。
- 全新 DATA_DIR → `/auth/setup` 建号 `spike / spikes1pass`（密码 11 位 ≥8）。
- `GET /song_url?id=33894312&level=exhigh`：经服务端动态网易代理实测返回真实
  代理 URL（`audio-proxy/t/<vault>`，br=320000，exhigh）——上游在本机网络可用。
- 结束后 `kill` 实例；`lsof -iTCP:32101 -sTCP:LISTEN` 已确认端口释放。

curl 契约确认（原始输出节选）：

```
GET  /ping          -> 200 {"ok":true}
POST /auth/setup    -> 200 {"code":200,"data":{"username":"spike"}}
                       set-cookie: ms_session=VVF4posYg7cmCt1jasrGlQ005vmPm--4DdYGfQEbHvw; Max-Age=7776000; Path=/; HttpOnly; SameSite=Lax
POST /auth/login    -> 200 {"code":200,"data":{"username":"spike"}}
                       set-cookie: ms_session=k07kcuo9Hk4GiQV1My3hhMRHG9J4g8sweK6LnDJxVeA; Max-Age=7776000; Path=/; HttpOnly; SameSite=Lax
GET  /auth/me 无cookie -> 401 {"code":401,"message":"未登录"}
GET  /auth/me 带cookie -> 200 {"code":200,"data":{"username":"spike","role":"admin"}}
GET  /song_url 无cookie -> 401 {"code":401,"message":"未登录"}   # 门控确认
GET  /song_url 带cookie -> 200 {"code":200,"data":[{"id":33894312,"url":"http://127.0.0.1:32101/audio-proxy/t/IchFvBiOfNrCG8aKfbTjQvvkcRpwv7CN","br":320000,...}]}
```

## 4. 构建验证

```bash
cd spikes/cmp-smoke
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew :composeApp:linkDebugFrameworkIosSimulatorArm64
# > Task :composeApp:compileKotlinIosSimulatorArm64
# > Task :composeApp:linkDebugFrameworkIosSimulatorArm64
# BUILD SUCCESSFUL in 1m 25s

xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -destination 'platform=iOS Simulator,id=25FAC712-266F-4A00-8609-9AD8450DCAF9' \
  -configuration Debug build
# 脚本阶段「Compile Kotlin Framework」→ gradle embedAndSignAppleFrameworkForXcode
# 产物 composeApp/build/xcode-frameworks/Debug/iphonesimulator26.2/ComposeApp.framework
# CodeSign "Sign to Run Locally" → ** BUILD SUCCEEDED **
```

注：Xcode 26 的 `SDK_NAME` 展开为版本化 `iphonesimulator26.2`——
`FRAMEWORK_SEARCH_PATHS=$(CONFIGURATION)/$(SDK_NAME)` 与 embedAndSign 输出
目录两边同用该变量，天然一致。

## 5. 模拟器三连 + cookie 跨进程存活（原始输出）

安装与启动序列（设备 UDID 显式指定）：

```bash
xcrun simctl install 25FAC712-… iosApp.app                     # INSTALL OK
# ① 负向对照：全新安装、无 cookie，冷启动直打门控 → 401
SIMCTL_CHILD_SPIKE_AUTO=me  xcrun simctl launch 25FAC712-… meow.meowsync.spike.cmpsmoke   # → PID 72579
xcrun simctl terminate 25FAC712-… meow.meowsync.spike.cmpsmoke # TERMINATED
# ② 三端点：ping + login + song_url + auth_me
SIMCTL_CHILD_SPIKE_AUTO=all xcrun simctl launch 25FAC712-… meow.meowsync.spike.cmpsmoke   # → PID 72616
xcrun simctl terminate 25FAC712-… meow.meowsync.spike.cmpsmoke # TERMINATED
# ③ 杀进程后重开：不重登直打门控 → 200
SIMCTL_CHILD_SPIKE_AUTO=me  xcrun simctl launch 25FAC712-… meow.meowsync.spike.cmpsmoke   # → PID 72665
```

App 容器 `Documents/s1-run.log` 全量原文（三段冷启动追加在同一文件，
`#` 序号各自进程内递增——第三段 `#2` 明确显示**新进程冷启动即读回**持久化值）：

```
#1 === S1 CMP 冒烟冷启动 ===
#2 启动时持久化 ms_session: 无 | SPIKE_AUTO=me | runLog=…/0F66143F-…/Documents/s1-run.log
#3 GET /auth/me -> 401 body={"code":401,"message":"未登录"}
#1 === S1 CMP 冒烟冷启动 ===
#2 启动时持久化 ms_session: 无 | SPIKE_AUTO=all | runLog=…/0F66143F-…/Documents/s1-run.log
#3 GET /ping -> 200 body={"ok":true}
#4 POST /auth/login -> 200 body={"code":200,"data":{"username":"spike"}} | Set-Cookie: ms_session=pNhlG9Npzeny0oZiTxH8RW-xirjBfW1DdGU9_7UM1oM; Max-Age=7776000; Path=/; HttpOnly; SameSite=Lax | NSUserDefaults持久化=true
#5 GET /song_url -> 200 body={"code":200,"data":[{"id":33894312,"url":"http://192.168.31.95:32101/audio-proxy/t/duIdMgksz5SygPAYLwjxIgAekcp2p-p8","br":320000,"size":10691439,"md5":"a8772889f38dfcb91c04da915b301617","code":200,"ex
#6 GET /auth/me -> 200 body={"code":200,"data":{"username":"spike","role":"admin"}}
#1 === S1 CMP 冒烟冷启动 ===
#2 启动时持久化 ms_session: 存在(pNhlG9Npzeny…) | SPIKE_AUTO=me | runLog=…/0F66143F-…/Documents/s1-run.log
#3 GET /auth/me -> 200 body={"code":200,"data":{"username":"spike","role":"admin"}}
```

盘上佐证（NSUserDefaults plist 实体文件）：

```
$ plutil -p <container>/Library/Preferences/meow.meowsync.spike.cmpsmoke.plist
  "ms_session" => "pNhlG9Npzeny…"
```

截图证据（`xcrun simctl io <udid> screenshot`，iPhone 17 1206×2622）：

- `assets/s1-01-coldstart-nocookie-401.png` — 冷启动无 cookie、/auth/me 401
- `assets/s1-02-three-endpoints-ok.png` — ping/login/song_url/auth_me 四行全 200
- `assets/s1-03-restart-cookie-alive.png` — terminate→relaunch 后 cookie 存在、/auth/me 200

## 6. 验收逐条

| # | 验收标准 | 结论 |
|---|---|---|
| 1 | `spikes/cmp-smoke/` 自包含（自带 settings.gradle.kts，不被根 include，不依赖根模块） | **过** — 独立 settings/`cmp-smoke`；根 `settings.gradle.kts` 未动；模块零根依赖；wrapper 自带副本 |
| 2 | iOS-only 目标声明 | **过** — 仅 `iosArm64()`+`iosSimulatorArm64()`，无 androidTarget/无 android 依赖 |
| 3 | 单屏 UI：baseURL 预填 + 三按钮 + 结果区 + 冷启动门控动作 | **过** — 预填 `http://192.168.31.95:32101`；Ping/Login/SongUrl/AuthMe门控/RunAll/ClearSession 六按钮 + 等宽日志区 |
| 4 | 三端点实测全成功 | **过** — `/ping` 200；`/auth/login` 200 且 `Set-Cookie: ms_session=…; HttpOnly`；`/song_url` 200 且返回真实代理 URL |
| 5 | cookie 跨进程重启存活 | **过** — login 持久化→`simctl terminate`→relaunch→`存在(pNhlG9Npzeny…)`→`/auth/me` 200 免重登；含①负向对照（无 cookie→401）与 plist 盘上证 |
| 6 | 本报告 + 截图 + 命令输出 | **过** — 本文档；assets/s1-0*.png 三张 |

## 7. 过程事件记录（对后续 spike 有参考价值）

1. **根仓 `gradlew` 全文件 CRLF**（248 行 `\r`，shebang `/bin/sh^M` 无法执行）——
   spike 内放置 LF 化副本 + wrapper jar/properties，顺带让工程真正自包含；
   调用改为 `./gradlew`（Xcode 脚本阶段同）。根文件未动。
2. **`io.ktor:ktor-client-cookies` Ktor 3.x 无此 artifact**（并入 core）——首跑
   依赖解析失败后修正。
3. `NSString.create`/`stringWithContentsOfFile` 在当前 interop 下不可用——
   runLog 改 POSIX `fopen(path,"a")+fputs`（顺带获得跨进程追加语义）。
4. **`simctl … booted` 多实例歧义**：并行会话的 `S2Probe` 设备当时同为
   Booted，首轮 install/launch 落到了错误设备（且随后被对端 shutdown，
   造成 terminate/launch 报错的假象）。本报告全部正式结果均用
   **显式 UDID `25FAC712-…`** 取得。
5. `xcodebuild` 产物在 DerivedData（不入库）；`composeApp/build/`、`.gradle/`
   均被根 `.gitignore`（`**/build/`、`.gradle/`）覆盖，`git status --porcelain`
   仅见 `?? spikes/`、`?? docs/spikes/`（含并行会话 S2 资产，本报告不涉）。

## 8. 未解决/遗留说明

- `compose.*` 访问器 deprecated 警告未消（功能正常）——Phase 1 正式工程建议
  改 `org.jetbrains.compose.*` 显式坐标并定档版本。
- `NSUserDefaults.synchronize()` 官方 deprecated 但此处刻意使用（杀进程前
  同步落盘），保留作为 spike 语义。
- `PersistentCookieStorage` 仅持久化 `ms_session` 单值（无 expires/domain 建模）——
  足够本端契约（Path=/、90 天 Max-Age）；正式 `SessionCookieJar` 迁移时需
  按 `docs/SPEC.md` 补全多 cookie/过期语义。
- `iosArm64`（真机）仅编译未跑——无真机签名环境，模拟器路径已覆盖 spike 目的。
- K/N framework 二进制内嵌 minos 未验——Phase 1 定档前 `otool -l` 核
  `LC_VERSION_MIN_IPHONEOS`，若高于 15.0 真机 iOS 15 会被拦。
- 本阶段未做 git commit（按任务约定）。
