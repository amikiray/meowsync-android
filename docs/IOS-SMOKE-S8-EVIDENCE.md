# IOS-SMOKE-S8 实跑取证报告（双真 QQ 主题包 iOS 导入→激活→渲染→回退端到端）

**目标**：两个真 QQ 音乐皮肤包（`10006048.zip` 库洛米 / `10006190.zip`，样本不进仓，
取自 `/Users/meow/Code/meowsync-android/themepacks/`）在 iOS 模拟器上走通
**解算 → 落盘 → 设置面板列出 → 点行激活 → 全屏渲染 → 切回像素主题** 全链。
判定口径沿用 S6/S7：PASS 必须有实跑证据；产品代码本轮零改动。

**环境**：

- 模拟器：iPhone 17（UDID `562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211`，iOS 26.3.1，
  arm64，booted）
- 应用包：`io.github.aimkiray.meowsync.ios`（Debug，HEAD `9077602` —— 含 iOS
  themepack 导入通道：`themePackImportSupported(ios)=true`、`iosDataModule`
  ThemePackStore 单件、picker actual）
- 服务端：g3 = `http://192.168.31.95:32105`（`/Users/meow/Code/meowsync`
  `node server.js`，已认证库，`spike` 账号在位）
- JVM 侧：`./gradlew :app:testDebugUnitTest --tests "*RealPackSmoke*"`（JAVA_HOME=
  openjdk@17；`TEMP=$TMPDIR` 注入供既有 6048 用例定位夹具）
- 容器落包：宿主 `simctl terminate` 后 `ditto` staging 产物
  `$TMPDIR/qqmusic-theme/staging/themes/qq{10006048,10006190}/` →
  `<data>/Documents/themes/`（= iOS `themePacksRoot`）
- UI 驱动：`xcodebuild … -only-testing:iosAppUITests/iosAppS8Tests test
  -resultBundlePath /tmp/s8-run/s8-a.xcresult`（凭据运行前注入、跑毕已还原占位符）
- 取证：27 张 `s8-NN-*.png`（xcresulttool export）+ `docs/smoke-s8/S8TREE.log`
  （718 行）+ PIL 像素级采样复核 + 宿主侧容器/prefs 对账 +
  `DiagnosticReports` 崩溃扫描 + sim log error 级过滤

## 〇、本轮改动（测试侧；产品代码零改动）

| 文件 | 性质 | 改动 |
|---|---|---|
| `app/src/test/.../RealPackSmokeTest.kt` | 测试 | +2 例：`真包 10006190-zip 解算`（parse Ok + packId + 15 槽齐 + decor/skip/np 留档打印）、`真包双zip经Store落盘staging`（`ThemePackStore.import` 双包 → `$TMPDIR/qqmusic-theme/staging/themes/` 保活产物，钉 §4 落盘布局 + `load()` 快照还原复核） |
| `iosApp/iosAppUITests/iosAppUITests.swift` | 测试 | +`iosAppS8Tests` 2 例 ~430 行：S8-01 双包在架断言 + 6048 激活 + 渲染遍历；S8-02 6190 激活 + 渲染遍历 + 切回像素主题。新增 helper：`openThemePackSheet`/`packRow`（QQ 数字段 CONTAINS + 剔除「删除」前缀 + 最宽件=行体）/`pixelRow`/`dismissSheet` |
| `docs/smoke-s8/` | 证据 | 27 张 PNG + S8TREE.log |
| 产品代码 | — | **零改动** |

## 一、场景纪年（2026-10-21 14:19–14:26，+0800）

| 时刻 | 事件 | 结果 |
|---|---|---|
| 14:19 | zips → `$TMPDIR/qqmusic-theme/`；`TEMP=$TMPDIR ./gradlew … RealPackSmoke*` | **3/3 PASS**（6048 既有断言实跑非 skip：tests=3 skipped=0 failures=0） |
| 14:19 | staging 产物 | `staging/themes/qq10006048/`（theme.json+config_rule.txt+decor×11）、`qq10006190/`（decor×12 含 `mini_pendant.png`）|
| 14:20 | `simctl terminate` + `ditto` 双树 → `<data>/Documents/themes/` | 落位；`theme.json` 回读 schema=2/packId/qqPackId/dark=false 正常 |
| 14:22–14:24 | `testS8_01Pack6048` | **PASS ~95s**——sheet `pixel=1 a6048=1 b6190=1 import=1`；点 6048 行 → `tile-value-6048=1`；陶喆点播「正在播放」；miniplayer `frame={{0,734},{402,48}}`；player/歌词/设置帧齐 |
| 14:24–14:26 | `testS8_02Pack6190AndRevert` | **PASS 102.6s**——6190 行点选 `tile-value-6190=1`；王菲点播；渲染帧齐；sheet 重开点「像素主题」→ `tile-value-pixel-back=1` |
| 全程 | 崩溃扫描 | `DiagnosticReports` 最新 iosApp `.ips` 为 2026-10-16，**本轮零新增** |
| 全程 | sim log error 级过滤 | 仅 `nw_socket_set_connection_idle` 模拟器噪声；无 themepack/decode/crash 行 |

> **容器迁移注记**：`xcodebuild test` 装新包时容器 UUID 由 `F0030D04…` 迁
> `8D0F71BD…`，`Documents/themes/` 随数据迁移无损（双包 sheet 在列即实证）；
> 跑毕 `settings.preferences_pb` 含 `theme_id=pixel`——回退写盘落账。
> 容器内 theme.json 与 staging 源逐字节一致。

## 二、逐项判定表

### qq10006048（库洛米，pxText `#5B3E77` / pxBg `#E9E4EF` / pxPrimary `#C498E0`）

| 面 | 判定 | 证据 |
|---|---|---|
| **导入**（parser + store，JVM 侧等价链） | **PASS** | `packId=qq10006048`、matched=14、decor=11 键、skipped 记账全列；store.import → Ok + theme.json/config_rule.txt/decor 三件套 + `load()` 快照还原（REALPACK/STAGING 打印行，test-results XML） |
| **激活** | **PASS** | sheet 行在列（`QQ 皮肤 #10006048, QQ 10006048` w=402 行体 +「删除」钮分离）；点行 → 设置瓷砖值 `主题包, QQ 皮肤 #10006048`（`tile-value-6048=1`）；radio 选中态像素级证实（s8-12 行心 `#C498E0`=包 pxPrimary 填充点） |
| **渲染** | **PASS** | home `s8-14`：appbar 区 `#E6E0EB` 29 色散（壁纸/染面 vs pixel 基线 `F3F6EB` 3 色）、navbar 区 `#E3DDEA` 243 色散（nav_bg.9 蕾丝件上屏）、libtab 108 色散（tab 双态图标上屏）；miniplayer `s8-15` 胶囊 `#D0C5CC` 282 色散；player `s8-16`/歌词 `s8-17`（pxSurfaceHi `#D8D0E0` 落面）/设置 `s8-13/s8-19` 帧齐，全程无双白条/错位/黑屏，播放链真实走通（AAC 解码日志在列） |
| **切换**（6048→6190 跨包） | **PASS** | S8-02 重开 sheet 点 6190 行即成，无残留需杀进程 |

### qq10006190（粉色族，pxText `#962A71` / pxBg `#F7EAF3` / pxPrimary `#FC71CF`）

| 面 | 判定 | 证据 |
|---|---|---|
| **导入** | **PASS** | `packId=qq10006190`、matched=14、decor=12 键（比 6048 多 `mini_pendant`）；15 槽齐 `pxPrimary=#FC71CF`；store.import Ok + 布局钉 + `load()` 还原；np 元数据：`nav_bg` 750×253/`mini_player_bg` 642×90 随清单物化 |
| **激活** | **PASS** | 行点选 → `tile-value-6190=1`；s8-22 行心 `#FC71CF`=包 pxPrimary 填充点 |
| **渲染** | **PASS** | home `s8-24`：navbar `#F9E3EF` 239 色散、appbar `#C7EDEA` 112 色散（main_bg 壁纸上屏——该包壁纸上部带青绿图案区）、libtab `#F2D9EA` 120 色散；miniplayer `s8-25` 胶囊 `#F9D6E1` 338 色散（`mini_pendant` 随槽件在架）；player `s8-26`/歌词 `s8-27`（`#EBD3E3` 面）/设置 `s8-23/s8-29` 帧齐；无崩无白条 |
| **切换回像素** | **PASS** | sheet 重开（`s8-30` 行集在列）→ 点「像素主题」→ `tile-value-pixel-back=1`；home `s8-33` 与 pixel 基线 `s8-02` 区域采样逐值相符（navbar `F2F6EB`/11 色、appbar `F3F6EC`/3 色、libtab `EDF3E5`/6 色）——**回退干净零残留**；prefs 落 `theme_id=pixel` |

### 贯穿面

- **sheet 在架枚举**（`store.list()` → `themePacks` → `ThemePackSheet`）：双包 + 像素
  行 +「导入主题包」钮全列，displayName/`QQ <id>` 徽标/删除钮 a11y 分离正确，
  s8-11 帧 + S8TREE dump 留档。
- **配色实时换装**：点行后 sheet 自身即按包色板重渲（s8-12 sheet 底 `#D8D0E0`=
  6048 pxSurfaceHi；s8-22 `#EBD3E3`=6190 pxSurfaceHi）——`theme_id` 写流 →
  `MeowSyncTheme` produceState 重组链当场生效，不依赖重启。
- **稳定性**：双包全遍历 0 崩溃、0 ANR；播放器在包主题下真实起播
  （`player-pos`、AAC decoder 日志）。

## 三、缺陷登记

| 级 | 项 | 位置 | 说明 |
|---|---|---|---|
| — | 无 must/should 缺陷 | — | 双包六面（导入/列出/激活/渲染/换包/回退）全绿 |
| nice | a11y 侧「近似配色」徽标、单选 selected 态文本化 | `ThemePackSheet.kt:91` | 行 label 合并「名, 徽标」，radio 选中态不进 label——UI 层断言只能靠像素采样（本轮已采，运行期无碍） |
| nice | `mini_pendant` 挂件渲染实证 | `Theme.kt:197` | 6190 唯一增量键；胶囊帧色散正常但挂件本体为视觉合成，a11y/采样不可逐键断言，止于截图目检 |

## 四、方法与边界

- **导入链覆盖口径**：本轮 zip→盘走的是 JVM `testDebugUnitTest` 路径（与 iOS
  同 parser/store 源码，okio `openZip` 双平台同声明），iOS 侧 picker→import 的
  UI 驱动未实跑（picker 打开文件选择器为系统面板、E2E 注入文件不可行——
  S7 同口径记边界）；**store.list/load/渲染激活链在 iOS 进程内全真**。
- **像素采样为宿主侧对账**，非 XCTest 断言；截图帧（27 张）为主证据。
- **网络面**：搜索/点播/歌词均实代理上行（g3 在线）；锁屏/Now Playing 仍 N-A
  （模拟器不可锁屏，S5–S7 同口径）。
