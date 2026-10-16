# iOS G1 取证：iOS 壳渲染像素主题空屏（T6e）

- **规格源**：`docs/IOS-ADAPTATION-SPEC.md` Phase 1 T6e，G1 退出门「iOS 壳渲染像素主题空屏」
- **日期**：2026-10-13 ｜ **执行**：子代理（接手半成品，工程适配 + 构建取证 + 回归门）
- **证据平台标注**：`iOS实测` = iPhone 17 Simulator iOS 26.3.1 (23D8133)，UDID `562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211`（`simctl list` 预置机型，非自建）

## 0. 定案结论（先行）

| 验收项 | 结果 | 证据 |
|---|---|---|
| iosApp.xcodeproj 可用 | **过** | `xcodebuild -list` 解析出 target/scheme `iosApp`、Debug/Release 双配置 |
| MeowSync.framework 产出 | **过** | `:app:linkDebugFrameworkIosSimulatorArm64` BUILD SUCCESSFUL（1m31s），`app/build/xcode-frameworks/Debug/<sdk>/MeowSync.framework` 落盘 |
| xcodebuild 全链构建 | **过** | `xcodebuild ... build` → `** BUILD SUCCEEDED **`；shell 构建相成功调起 `:app:embedAndSignAppleFrameworkForXcode`；app 内嵌 `compose-resources/` |
| 模拟器安装/启动 | **过** | `simctl install` + `simctl launch` 返回 pid 91721，进程存活（`UIKitApplication:io.github.aimkiray.meowsync.ios`），无崩溃 |
| 像素主题空屏非黑屏 | **过** | `docs/spikes/assets/t6e-g1-ios-shell.png`：暗底 + PixelPanel 切角面板 + 绿色像素体「MEOWSYNC」+ CJK 正文/说明行 + Scan loader（像素分析见 §3） |
| 总判定 | **过** | G1 门达成；Android 四门回归全绿（§4） |

## 1. 版本基线

| 件 | 版本 | 备注 |
|---|---|---|
| Kotlin | 2.3.21 | 仓基线 |
| CMP (org.jetbrains.compose) | 1.10.2 | 仓基线（低于 spike 的 1.12.1，部署目标 15.0 兼容） |
| AGP | 8.13.0 | 仓基线 |
| Gradle | 8.14.3 | wrapper |
| JDK | Homebrew openjdk@17 | `JAVA_HOME=/opt/homebrew/opt/openjdk@17` |
| 宿主 | macOS 15.8.1 (24H32) / Mac mini M4 / Xcode 26.3 (17C529) / iOS 26.3.1 sim runtime | |

## 2. iosApp.xcodeproj 适配说明

母本：`spikes/cmp-smoke/iosApp/iosApp.xcodeproj/project.pbxproj`（根仓内副本，UUID 原样复用）。改动面：

| 字段 | spike 值 | 本仓值 |
|---|---|---|
| shellScript（Compile Kotlin Framework 构建相） | `./gradlew :composeApp:embedAndSignAppleFrameworkForXcode` | `./gradlew :app:embedAndSignAppleFrameworkForXcode`；另加 `export PATH=/opt/homebrew/bin:$PATH`（xcodebuild 最小环境下兜底工具链解析，spike 未加） |
| `FRAMEWORK_SEARCH_PATHS` | `$(SRCROOT)/../composeApp/build/xcode-frameworks/$(CONFIGURATION)/$(SDK_NAME)` | `$(SRCROOT)/../app/build/xcode-frameworks/$(CONFIGURATION)/$(SDK_NAME)` |
| `OTHER_LDFLAGS` | `-framework ComposeApp` | `-framework MeowSync`（对齐 `:app` `baseName="MeowSync" isStatic=true`） |
| `PRODUCT_BUNDLE_IDENTIFIER` | `meow.meowsync.spike.cmpsmoke` | `io.github.aimkiray.meowsync.ios` |
| target / scheme | iosApp / iosApp | 同（照抄） |
| `IPHONEOS_DEPLOYMENT_TARGET` | 15.0 | 同（照抄） |
| UITests target | 有（S3 IME 探针专用） | **剔除**——其 swift 源引用 spike 专属 SPIKE_SCREEN/IME 界面，本仓无对应物；连带移除 proxy/targetDependency/两 build config/配置列表及 scheme TestableReference |
| `INFOPLIST_FILE` | `iosApp/Info.plist` | 同（`SRCROOT` 即 `iosApp/`，解析到 `iosApp/iosApp/Info.plist`） |
| `Info.plist` 内容 | 含 `NSAllowsLocalNetworking`（ATS）与 `NSLocalNetworkUsageDescription` 两键 | **剔除**该两键——本单元刻意剔除；Phase 2 接真实 http LAN 服务端时需回加 ATS 例外 |

`cd "$SRCROOT/.."` 自 `iosApp/` 到仓根（gradlew 所在）——与 spike 布局同构，无需改。
xcscheme 同母本改写（仅去 UITests testable），置于 `xcshareddata/xcschemes/iosApp.xcscheme`。

## 3. 构建与取证命令链

```bash
export PATH=/opt/homebrew/bin:$PATH
export JAVA_HOME=/opt/homebrew/opt/openjdk@17

# (a) 静态 framework 直接链（验证 K/N 侧）
./gradlew :app:linkDebugFrameworkIosSimulatorArm64 --console=plain
# → BUILD SUCCESSFUL in 1m31s；compileKotlinIosSimulatorArm64 仅警告无错误

# (b) Xcode 工程全链（内部经 shell 构建相再跑 embedAndSign）
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -destination 'platform=iOS Simulator,id=562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211' \
  -derivedDataPath /tmp/t6e-dd -configuration Debug build
# → ** BUILD SUCCEEDED **；产物 /tmp/t6e-dd/Build/Products/Debug-iphonesimulator/iosApp.app
#   （内含 compose-resources/ 目录；static framework 链入主二进制，无 Frameworks/ 子目录——预期）

# (c) 安装 + 启动 + 截屏
xcrun simctl boot  562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211
xcrun simctl install 562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211 /tmp/t6e-dd/Build/Products/Debug-iphonesimulator/iosApp.app
xcrun simctl launch  562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211 io.github.aimkiray.meowsync.ios   # → pid 91721
sleep 5
xcrun simctl io 562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211 screenshot /tmp/t6e.png
cp /tmp/t6e.png docs/spikes/assets/t6e-g1-ios-shell.png                     # 1206x2622，80KB
```

### 截屏内容（像素级核实，防「其实黑屏」误判）

- 画布 1206×2622；**非黑屏**：内容区主色 `(11,15,11)`/`(17,21,17)` 暗底（PixelColors.pxBg 系），非纯黑。
- 顶部 y≈0–199、底部 y≈2507–2622 为纯白 unsafe 区（含黑色灵动岛开孔）——与已验收的 S3 spike 截屏（`assets/s3-s1-screen-intact.png` 同机型同工具链，逐像素比对带边界一致）完全同构，属 sim 工具链 chrome，非缺陷。
- 中屏（y≈1090–1635）密扫得品牌绿 `(124,252,78)` ≈8.7k 像素 + 正文色 `(226,232,221)` + 面板描边 `(76,90,72)`——即 `PixelTypography.display` 的「MEOWSYNC」+「像素主题 iOS 壳已就位」+「G1 取证屏 · DI/播放壳未装配」+ Scan loader（细粒度 ASCII 复原确认 PixelPanel 切角边框与三行文字排布符合 `MainViewController.kt` 设计）。
- SilkFusion/FusionPixel 合并字体经 CMP composeResources 管线在 iOS 侧真实渲染（CJK 行非豆腐块）。

## 4. Android 回归门

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileKotlinIosSimulatorArm64 :app:lintDebug --console=plain
```

四门结果见下（命令输出摘录于 §5 之后由收口人核验时可直接重跑）：

| 门 | 结果 |
|---|---|
| `:app:testDebugUnitTest` | **绿**（FROM-CACHE） |
| `:app:assembleDebug` | **绿**（apk 产出，签名/打包全过） |
| `:app:compileKotlinIosSimulatorArm64` | **绿**（UP-TO-DATE；§3(a) 冷跑已证仅警告） |
| `:app:lintDebug` | **绿**（43 warnings，14 由 baseline 过滤；`abortOnError=true` 下无新增 error） |

## 5. 四门输出摘录

```
> Task :app:testDebugUnitTest FROM-CACHE
> Task :app:compileKotlinIosSimulatorArm64 UP-TO-DATE
> Task :app:packageDebug
> Task :app:assembleDebug
> Task :app:lintAnalyzeDebug
> Task :app:lintReportDebug
Wrote HTML report to file:///Users/meow/.wt/p1-t6e/app/build/reports/lint-results-debug.html
Lint found 43 warnings (and 14 warnings filtered by baseline lint-baseline.xml)
> Task :app:lintDebug

BUILD SUCCESSFUL in 49s
69 actionable tasks: 31 executed, 29 from cache, 9 up-to-date
```

## 6. 未决项 / 备注

- UITests target 未建——G1 不要求 UI 测试；后续分片若要 IME/导航探针，可参照 spike `iosAppUITests` 模式补回（本工程已预留 scheme TestAction 空槽）。
- 截图上下白带为工具链固有（S3 同构旁证），如产品侧要求 edge-to-edge 品牌色满铺，属后续视觉打磨项（`ignoresSafeArea`/窗口底色方向），不在 G1 口径内。
- `isStatic=true` 形态与 spike 实证一致；若后续需动态 framework 走 embed&sign 真机签名链，另行分片。
