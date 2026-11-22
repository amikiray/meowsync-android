# iOS 发布作战手册（Phase-5 R2/R3/R4 → G5）

对应 `IOS-ADAPTATION-SPEC.md` Phase 5（§7.7/§7.8）。R1 已定案缩范围：
CI 只做编译检查（`.github/workflows/ios.yml`），签名/archive/上传全手动，
本文件即手动径操作手册。

**iOS 下载能力**：携带会话凭据（如 Cookie 或下载 token）的请求只走前台会话
（`dataTask`），不保证切到后台或进程挂起后续传。仅在已配置后台会话且请求
不携带会话凭据时，才走系统后台会话（`downloadTask`）；何时调度由 iOS 决定。

## 0. 前置清单

| 项 | 状态/位置 |
|---|---|
| Apple Developer Program 账号 | **$99/年个人账号**（Finamp 实证可上架 id1574922594）；TestFlight 内部测试与真机调试也依赖付费账号的 1 年期描述文件 |
| Bundle ID | `io.github.aimkiray.meowsync.ios`（pbxproj `PRODUCT_BUNDLE_IDENTIFIER`，Debug/Release 同值）；App Store Connect 建档时保持一致 |
| DEVELOPMENT_TEAM | **现值：未设置**（pbxproj 两处 buildSettings 无此键）。填位三选一：①Xcode → Signing & Capabilities → Team 下拉（自动写回 pbxproj）；②命令行 `xcodebuild ... DEVELOPMENT_TEAM=TEAM_ID -allowProvisioningUpdates`；③手动在 `A1B2C3D4E5F60718293A4B10`/`A1B2C3D4E5F60718293A4B11`（Debug/Release）buildSettings 加 `DEVELOPMENT_TEAM = <TEAM_ID>;` |
| exportOptions.plist | `iosApp/exportOptions.plist` 模板已落，`teamID` 为 `TEAM_ID` 占位；保留模板不动，按 §2 生成不跟踪的本地副本 |
| 版本号 | `MARKETING_VERSION=1.0` + `CURRENT_PROJECT_VERSION=1`（pbxproj），Info.plist `CFBundleShortVersionString=1.0`/`CFBundleVersion=1`；发版手工双升，`manageAppVersionAndBuildNumber=false` 已防 Xcode 改写 |

## 1. 签名

- **自动签名**（pbxproj `CODE_SIGN_STYLE=Automatic` 已是）：Xcode 登入开发者账号
  （Settings → Accounts）→ target Signing & Capabilities 选 Team，Xcode 自管证书+
  App ID+描述文件。
- 免费账号（Personal Team）也能跑真机：证书 **7 天**过期、设备注册限 3 台；
  付费账号描述文件 **1 年**——TestFlight/上架必须付费。
- **Capabilities**：`UIBackgroundModes=audio` 已在 Info.plist（纯 plist 声明，
  无需额外 entitlement 文件）；自动签名会把 Background Modes entitlement
  自动编进 App ID/描述文件，无需手工建 entitlements——若上架校验报
  entitlement 缺失，Xcode Capabilities 页点一次 Background Modes 勾选
  audio 即落盘。

## 2. Archive + 导出 + 上传

在 macOS 仓库根目录运行下方整段，先把调用行的 `TEAM_ID` 替换为 Apple Developer
Membership 中的实际 Team ID（10 位大写字母或数字）。脚本把同一个 Team 用于归档
和导出，并核对归档实际记录的 Team。导出配置只写入 `build/` 下 Git 忽略的模板副本；
沿用 `signingStyle=automatic`，由 Xcode 为该 Team 选择签名证书和描述文件，
不手工填 `provisioningProfiles`，不提交本地副本或签名材料。

```bash
bash -s -- 'TEAM_ID' <<'BASH'
set -e
export LC_ALL=C
team=${1:-}
if [[ $# -ne 1 || ! $team =~ ^[A-Z0-9]{10}$ ]]; then
  echo '请传入实际的 10 位 Team ID，不能使用 TEAM_ID 占位。' >&2
  exit 1
fi

export PATH=/opt/homebrew/bin:$PATH
export JAVA_HOME=/opt/homebrew/opt/openjdk@17

archive=build/iosApp.xcarchive
mkdir -p build
options_dir=$(mktemp -d build/export-options.XXXXXX)
options="$options_dir/exportOptions.plist"
cp iosApp/exportOptions.plist "$options"
plutil -replace teamID -string "$team" "$options"
plutil -lint "$options"
export_team=$(plutil -extract teamID raw -o - "$options")
if [[ "$export_team" != "$team" ]]; then
  echo '导出配置的 teamID 仍为占位或与指定 Team 不一致。' >&2
  exit 1
fi

# 1) archive（真机设备目标；脚本相会先跑 K/N framework 编译）
#    注意 destination 用 generic/platform=iOS——勿用模拟器 generic
#    目标跑 build（generic 模拟器目标下脚本相缺平台 env，CMP
#    syncComposeResourcesForIos 报 "provider has no value"；
#    模拟器冒烟要钉具体 UDID，CI ios.yml 有现成取法）
xcodebuild -project iosApp/iosApp.xcodeproj \
  -scheme iosApp \
  -configuration Release \
  -destination 'generic/platform=iOS' \
  -archivePath "$archive" \
  archive \
  -allowProvisioningUpdates \
  "DEVELOPMENT_TEAM=$team"

# 2) 仅当归档 Team 与本地导出配置一致时导出 IPA
archive_team=$(plutil -extract ApplicationProperties.Team raw -o - "$archive/Info.plist")
if [[ "$archive_team" != "$export_team" ]]; then
  echo '归档 Team 与导出配置不一致，停止导出。' >&2
  exit 1
fi
xcodebuild -exportArchive \
  -archivePath "$archive" \
  -exportPath build/ipa \
  -exportOptionsPlist "$options" \
  -allowProvisioningUpdates
BASH
```

上传前解包 IPA，对 `Payload/iosApp.app` 运行 `codesign --verify --deep --strict`，
并用 `codesign -dv --verbose=4` 核对 `TeamIdentifier` 与归档一致。

```bash
# 3) 上传 App Store Connect（二选一，确认签名后单独执行）
xcrun altool --upload-app --type ios \
  --file build/ipa/iosApp.ipa \
  --apiKey "${ASC_API_KEY_ID:?请先设置 ASC_API_KEY_ID}" \
  --apiIssuer "${ASC_ISSUER_UUID:?请先设置 ASC_ISSUER_UUID}"
#   —— API key 在 App Store Connect → Users and Access → Keys 生成，
#      私钥 .p8 放 ~/.appstoreconnect/private_keys/AuthKey_<ID>.p8
# 或：Transporter.app 拖 ipa 上传（GUI，免 key 管理）
```

fastlane 替代径：`fastlane pilot upload`/`gym` 可串以上全部；个人项目手动径
够用，自动化先不引依赖——后续要接留 `ios.yml` 扩展点。

## 3. TestFlight 节奏（R3）

- **内部测试**：App Store Connect 用户（≤100 名 Apple 账号成员）——免 Beta 审核，
  上传完立即可装。
- **外部测试**：任意邮箱邀请（上限 10,000），首构需 **Beta 审核**（轻量，通常
  <24h，不查功能完整性）。
- **90 天过期**（Finamp 教训直录）：TestFlight 构建 90 天自动失效——**定月度
  发版节奏**（每月至少一版新 build，哪怕仅 bump build number），避免用户手中
  构建集体过期。
- spec 内部上限口径：邀请制内测免审通路即「内部测试员」路——走外部测试请
  预算 Beta 审核一天。

## 4. App Store 审核包（R4，§7.8 直录）

**Guideline 2.1 Information Needed 风险真实存在**：审核员连不到自托管
NAS/服务端，app 首屏即服务器地址输入页 → 经典拒因。预案三选一：

| 预案 | 内容 | 定位 |
|---|---|---|
| ① demo 模式 | 内置只读演示数据，无服务器可进主界面 | 备选（工作量在代码侧） |
| ② 公网测试实例 | 部署一份可公网访问的 meowsync 演示实例 + 只读测试账号，审核备注直给地址/账号 | **推荐**（§7.8；运维事项非代码，见 spec §7.9-3） |
| ③ 录屏+说明 | 随附录屏演示 + Review Notes 解释自托管性质 | 备选兜底 |

**审核备注模板**（预案②，App Review Information → Notes 可拷）：

```
This app is a client for a self-hosted music server (meowsync). It has no
account system of its own — it connects to a server instance the user
deploys themselves.

For review purposes we run a public demo instance:
  Server URL: https://demo.example.com
  Username:   reviewer
  Password:   <one-time-password>

Enter the server URL on the onboarding screen; playback, library browsing
and download features are fully exercised against this instance.
No personal data is collected; see the attached privacy manifest.
```

被拒处置（§7.8/R-7）：按 Resolution Center 回复补料（录屏+更详细说明）；
仍拒则转 G5 败北径，不构成产品死刑。

## 5. 加密 / 隐私申报对照

- `ITSAppUsesNonExemptEncryption=false` 已入 `Info.plist`：仅用系统 TLS
  （HTTPS 到自建服务端）与平台能力，无自研/豁免外加密——App Store Connect
  Export Compliance 每次上传不再逐项问。
- `iosApp/iosApp/PrivacyInfo.xcprivacy`：`NSPrivacyTracking=false`、
  `NSPrivacyCollectedDataTypes=[]`（serverUrl/cookie 仅存设备端不属「收集」），
  已挂 Resources 构建相。声明类目↔iosMain 使用点：

| 声明类目 | reason | iosMain 使用点 |
|---|---|---|
| `...CategoryUserDefaults` | `CA92.1` | `DataPlatform.ios.kt` `KeyValueStore`→`NSUserDefaults.standardUserDefaults`；消费方 `IosKvStores.kt`（`server_url`/`session_cookies`） |
| `...CategoryFileTimestamp` | `C617.1` | `DownloadPlatform.ios.kt:66` `lastModified()`→okio `metadataOrNull`（commonMain `DownloadLayout.reapOrphanParts` 超龄 `.part` 清扫）；`IosUrlSessionDownloadTransport.kt` `metadataOrNull(...).size` 查续传暂存件 |
| `...CategoryDiskSpace` | `E174.1` | `DownloadPlatform.ios.kt:109` `platformAvailableBytes`→`attributesOfFileSystemForPath`+`NSFileSystemFreeSize`；`TrackDownloadManager` 下载前预检→不足置 `FAILED(INSUFFICIENT_STORAGE)`（用户可见行为差异，满足 E174.1 条件） |
| `...CategorySystemBootTime` | `35F9.1` | `PlatformClock.ios.kt`、`PlayerPlatform.ios.kt` `NSProcessInfo.systemUptime` 单调时钟（app 内间隔度量：reap/seek 节流/签发 URL 龄，见 `IosQueuePlayer.kt`） |

**新增 required-reason API 触面时同步两处**：清单数组 + 本表。审计法：
`grep -rn 'NSUserDefaults\|metadataOrNull\|lastModified\|attributesOfFileSystem\|systemUptime\|volumeAvailableCapacity\|statfs\|mach_absolute' app/src/iosMain`。

**上架前符号面预检**（isStatic=true 的盲区收口）：`isStatic` 意味着
okio/ktor-darwin/sqlite/coil3/Skiko 全链进 app 二进制，ASC 扫的是
**最终二进制符号面**——源码 grep 盖不到三方内部调用。FileTimestamp/
SystemBootTime/DiskSpace 已有声明兜底三方 stat/时钟族；唯一裸奔面是
**ActiveKeyboards**。archive 后跑一遍：

```bash
nm -m build/iosApp.xcarchive/Products/Applications/iosApp.app/iosApp \
  | grep -i 'activeInputModes\|UITextInputMode'
```

命中则按件补 `CategoryActiveKeyboards`+合适 reason；漏类目的实际后果
是先收 ITMS-91053 警告邮件再拒该 build（非封号级），可按件补声明。

## 6. G5 门检查表（退出门）

- [ ] TestFlight **外部测试链接可装**（非内部账号设备实测一次安装+首屏 onboarding）
- [ ] App Store **审核提交完成**（Waiting for Review 即算；被拒按 §7.8 处置并
      形成结论也算过门——spec 原口径）
- [ ] `PrivacyInfo.xcprivacy` 随包上架（`plutil -lint` 过 + archive 产物
      `Payload/iosApp.app/PrivacyInfo.xcprivacy` 存在）
- [ ] `ITSAppUsesNonExemptEncryption=false` 生效（上传无 Export Compliance 追问）

## 7. 败北径（spec G5 不过怎么办，直录）

- 审核因 LAN/自托管被拒且 demo 预案失效 → **转渠道**：TestFlight 长期分发
  （接受 90 天续期成本，配 §3 月度节奏）或 AltStore/sideload 文档化；
  不算产品失败，算分发降级。
- 签名/CI 成本不可承受 → **缩范围**：本地 archive + 手动上传（本文件 §2
  全命令链），CI 只做 K/N framework 编译检查（现 `ios.yml` 即此形态）。
