# iOS Phase 0 Spike 执行手册（Mac 侧）

> 交接文档。唯一规格源：`docs/IOS-ADAPTATION-SPEC.md`（§6 Phase 0、§8 风险册为准，本文件只做操作编排，不重复规格内容）。
> 产出方：Windows 侧 CTO 会话（2026-09-02）。执行方：Mac 侧会话。

## 0. 基线状态（开工前核对）

- HEAD 应在 `0d88727` 之后：`690da6d`（S0 构建基线）→ `0d88727`（文档同步）
- **S0 已完成**：Kotlin 2.3.21 + KSP 2.3.12，Android 500 tests 全绿
- **存续期硬约束**：`app/build.gradle.kts` 内 `-Xmetadata-version=2.2.0` flag 存在期间，**全仓（含 spike/commonMain）禁用 Kotlin 2.3-only 语言特性**（嵌套 typealias、显式 backing field、return 表达式体等）——戳-内容错位会让 Hilt 旧 reader 静默误读
- Mac 侧 `local.properties` 不存在（已被排除）——若 `:app` 需要 sdk.dir 请自行创建，`spikes/` 独立目录不依赖

## 1. Mac 环境基线（实测，开工前复核）

| 项 | 实测 | 状态 |
|---|---|---|
| 机器 | Mac mini Apple Silicon，`meow@192.168.31.95` | ✓ |
| macOS | 15.8.1 | ✓ |
| 仓库 | `~/meowsync-android`（含 .git，`core.autocrlf=input` 已配） | ✓ |
| Homebrew | 7.0.9 `/opt/homebrew` | ✓（不在默认 PATH，ssh/脚本里先 `export PATH=/opt/homebrew/bin:$PATH`） |
| JDK | openjdk@17 **17.0.20.1**（keg-only） | ✓，Gradle 需 `org.gradle.java.home=/opt/homebrew/opt/openjdk@17` 或 `-Dorg.gradle.java.home=` |
| CLT | `/Library/Developer/CommandLineTools` | ✓ |
| **Xcode** | **未装** | ⏳ 用户 App Store 安装中 |
| iOS 真机 | 无 | 仅模拟器——S2 锁屏控制/后台音频真机语义留档为已知缺口 |

## 2. Xcode 装完后的前置清单（S1 之前必跑）

```bash
sudo xcode-select -s /Applications/Xcode.app/Contents/Developer
sudo xcodebuild -license accept
xcodebuild -runFirstLaunch
xcodebuild -version          # 记录版本号进报告
xcrun simctl list devices available | grep iPhone  # 记录可用模拟器
kdoctor                       # brew 可装，环境体检（可选但推荐）
```

缺 iPhone 模拟器运行时：`xcodebuild -downloadPlatform iOS`。**deployment target 定档 iOS 15**（规格 §7.x：iOS 14 底线但收敛测试面）。

## 3. 波次编排（文件域不重叠，可并行度标注）

规格 §6 Phase 0 表是唯一验收口径。依赖图：S3 依赖 S1 骨架（字体测试在 CMP app 内）；S2 独立 scratch；S4 可并入 S1 模块加探针。

**Track A（串行）**：S1 CMP 冒烟 → S3 字体（同一骨架内加测试屏）
**Track B（与 A 并行）**：S2 AVPlayer 取流——独立 scratch（建议 `spikes/avplayer/` 纯 Xcode/KMP 测试工程，不进 `:app`）
**Track C（A 的 S1 完成后并入）**：S4 DI/DB 探针——在 S1 骨架上叠 Koin + Room KMP

| Spike | 文件域（互不重叠） | 验收要点（详表见规格 §6） |
|---|---|---|
| S1 | `spikes/cmp-smoke/`（或独立 gradle 模块） | 单屏 CMP app 上模拟器；Ktor Darwin 打真服务端 `/ping`+`auth/login`+`song_url` 三通；cookie 跨进程重启存活 |
| S2 | `spikes/avplayer/` | **必测矩阵含 `file_`**（`/downloads/songs/<id>/file` 受门控直链、无 302/vault）与 token 门控端点；provider 流 vault 免注入路径只登记；`AVURLAssetHTTPHeaderFieldsKey` 首选实测、`AVAssetResourceLoaderDelegate` 兜底评估；可 seek + vault 过期/服务端重启后恢复路径 |
| S3 | 并入 S1 骨架字体屏 | 三选一定案：系统回退 / cascade / 构建期 fontTools 合并（`tools/subset_font.sh` 有先例）；含**日文「ー」缺字用例**（Android 已踩坑）+ CJK 输入法候选窗测试 |
| S4 | 并入 S1 骨架或 `spikes/di-db/` | Koin/kotlin-inject 装配最小图 + Room KMP 建表；含 cookie 同步读取语义验证（Keychain 不得引入异步到请求构造路径） |

## 4. 纪律（与主仓 CTO Flow 一致）

- 实现走 `subagent_general`、评审走只读 `subagent_explore`，每个 spike 至少 1:1 独立评审覆盖
- spike 代码**不进 `:app`**、不改 Android 源码；每 spike 一个独立 commit（scope `spike:`）
- 每 spike 结束写 `docs/spikes/Sx-report.md`：版本号全记录（Xcode/Kotlin/CMP/模拟器）、执行过的命令+原始输出、结论（过/不过/降级）、截图证据
- **禁止越权进入 Phase 1**（commonMain 迁移）——G0 门裁决归主会话
- 服务端联调可用测试实例（主会话在用 `http://192.168.31.83:32100`）；S2 需要 `file_` 曲 + DOWNLOAD_TOKEN 部署场景，必要时在 server 仓起临时实例

## 5. 回报格式

全部 spike 结束后汇总：`G0 裁决输入 = {S1 冒烟绿? | S2 路径定案 | S3 结论 | S4 探针结果}` + 各 `Sx-report.md` 路径 + 遗留风险。G0 三分支决策树见规格 §6 退出门。

## 6. 已知缺口（如实登记）

- 无 iOS 真机：S2 的 `AVAssetResourceLoaderDelegate` 后台行为、S1 cookie 跨重启等仅以模拟器验——真机语义标「待真机复验」
- Xcode 版本未定档——装完记录实际版本，若与 CMP 1.12.x 要求冲突（≥Xcode 16 推荐）以实测为准
