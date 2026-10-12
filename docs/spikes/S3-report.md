# iOS Phase 0 — Spike S3：CMP 字体证伪（Silkscreen + Fusion Pixel 回退链）

在 S1 验收过的 CMP 骨架 `spikes/cmp-smoke/` 上加「S3 字体测试屏」（加屏不替换，
S1 网络冒烟区原样可用），对 CJK 字体回退三选一定案：
① 接受系统回退 ② CTFontDescriptor 级联 ③ 构建期 fontTools 合并单 ttf。

**结论：定案 ③（合并字体）。实测 CMP/Skia 的 `FontFamily(listOf(...))` 在 iOS
不做缺字码点级联——缺字直接落 Skia font-manager 系统回退而非列表后续成员。
严格 Silk→Fusion 链无法经 Compose API 表达；CoreText 层能表达但 CMP 渲染栈
不经过它。合并 ttf 在标准 `Font(Res.font.…)` 路径上产出 silk 拉丁 + fusion
CJK 的确定链，已实机渲染验证。**

---

## 1. 版本基线（全部实测）

| 项 | 值 |
|---|---|
| 机器 / macOS | Mac mini Apple M4 / macOS 15.8.1 |
| Xcode | 26.3 (Build 17C529) |
| iOS Simulator runtime | iOS 26.3 (26.3.1) |
| 模拟器设备 | `S3-iPhone17` UDID `A1A4F1D7-2D56-4F4C-90EC-ADD07E2EA9A6`（新建） |
| Gradle / JDK | 8.14.3 wrapper / Homebrew openjdk 17（`JAVA_HOME=/opt/homebrew/opt/openjdk@17`） |
| Kotlin / CMP | 2.3.21 / **1.12.1** |
| Python / fontTools | python3 3.9.6 / fontTools 4.60.2 |
| IPHONEOS_DEPLOYMENT_TARGET | 15.0 |

## 2. 字体资产（复制自 `app/src/main/res/font/`，非引用）

| 资源 | 字节 | SHA-256 |
|---|---|---|
| `fusion_pixel_12.ttf` | 1,452,412 | `808faa9eefdfc830ab5c6cd797dce1cf42c751313598cad5087dd4f772890a01` |
| `silkscreen_regular.ttf` | 32,220 | `c845473330b94c2079ce9af01c51ac8ba2d99c24f14c039843bbb8e642ebd8` |
| `silkscreen_bold.ttf` | 30,632 | `768476aa712d4f5c3e18d3bce80f980a8bd3f72b7094d22ec5e768df3acfed61` |
| `silkfusion_merged_regular.ttf`（探针产物） | 1,348,552 | `6c17eae107d730f94e1aa42eecfb941d2072bc86d18f08c0795e2e1bdc7bbb49` |
| `silkfusion_merged_bold.ttf`（探针产物） | 1,346,984 | `064fb56626c27d823abc3f7cbf35c8b32748426425b7788fed85a76be46302df` |

路径：`composeApp/src/commonMain/composeResources/font/`。CMP 资源管线需在
`composeApp/build.gradle.kts` 加 `implementation(compose.components.resources)`
与 `compose.resources { packageOfResClass = "meow.meowsync.spike.generated.resources" }`
（否则 `Res.font.*` 访问器不生成）。

## 3. 静态 cmap 检查（fontTools，原始输出）

命令：`python3` + `fontTools.ttLib.TTFont.getBestCmap()`，样本码点 =
拉丁样例 24 字 / CJK 样例 8 字 / 假名样例 10 字 / U+30FC「ー」。

```
== silkscreen_regular.ttf (upm=1000 cmap=226 glyphs=228)
   U+30FC choon「ー」: covered=0/1 missing=['0x30fc']
   latin sample: covered=24/24 missing=[]
   CJK sample: covered=0/8 missing=['0x97f3','0x4e50','0x540c','0x6b65','0x6bcf','0x65e5','0x63a8','0x8350']
   kana sample: covered=0/10 missing=['0x30df','0x30e5','0x30fc','0x30b8','0x30c3','0x30af','0x30b5','0x30fc','0x30d3','0x30b9']
== silkscreen_bold.ttf (upm=1000 cmap=226 glyphs=228)        —— 同上，全缺
== fusion_pixel_12.ttf (upm=1200 cmap=7477 glyphs=7478)
   U+30FC choon「ー」: covered=0/1 missing=['0x30fc']
   latin sample: covered=24/24 missing=[]
   CJK sample: covered=8/8 missing=[]
   kana sample: covered=8/10 missing=['0x30fc','0x30fc']
== silkfusion_merged_regular.ttf (upm=1000 cmap=7581 glyphs=7583)
   U+30FC choon「ー」: covered=0/1 missing=['0x30fc']
   latin/CJK 全覆盖；kana covered=8/10 missing=['0x30fc','0x30fc']
== silkfusion_merged_bold.ttf  —— 同 regular
```

事实：**U+30FC 长音符在 Silkscreen 双字重与 Fusion Pixel 中均无 cmap 条目**，
属「诚实缺字」——任何方案下它都只能落系统回退（Android 现状同此）。
合并体把 Fusion 独有 7,355 码点合入 Silk 基座后仍缺 U+30FC，符合预期。

合并探针脚本 `tools/merge_font.py`（fontTools 4.60.2；以 Silkscreen UPM1000
为基座，Fusion UPM1200 轮廓/度量按 5/6 缩放、adv 重算，只收基座缺失码点，
保留 Silk 原生拉丁字形与 hmtx/name/OS2；产物 name 表 subfamily 自基座
nameID 2 推导——bold 基座写 `Bold`/`{family}-Bold`）实测输出：

```
$ python3 tools/merge_font.py <silk.ttf> <fusion.ttf> <out.ttf> "SilkFusion S3"
merged: /tmp/s3-merge-check-regular.ttf
  base=.../silkscreen_regular.ttf upm=1000
  added 7355 fusion-only cps (missing-after-save=[])
  total cmap=7581 glyphs=7583
  sanity 'A' glyph -> 'A' (base kept)
```

## 4. 渲染实验：FontFamily(listOf) 不级联（定案核心证据）

### 4.1 探针屏

`FontScreen.kt`：6 个渲染组（G0 系统默认 / G1 Silkscreen only / G2 FusionPixel
only / G3 `FontFamily(silk,silkB,fusion)` / G4 `FontFamily(fusion,silk)` 反序 /
G5 合并体），样本行 28sp 白底黑字，`SPIKE_FONT_PROBE=N` 单组渲染固定布局
供跨组像素对拍；`SPIKE_FONT_PROBE` 经 `simctl launch` 的
`SIMCTL_CHILD_SPIKE_FONT_PROBE` 注入。

样本串：

```
MeowSync ABCabc 0123456789     ← 拉丁
音乐同步·每日推荐              ← CJK
ミュージックー サービスー       ← 假名+长音
abc音乐ミュー123               ← 混排
ーーーーー                     ← U+30FC 缺字探针
AーBーCー12                   ← 缺字混排
Bold MeowSync 0123456789      ← Bold（验证 silk bold 真加载）
```

### 4.2 逐组像素对拍（截图 `docs/spikes/assets/s3-probe-g*.png`）

对每对探针图做逐像素 diff，结果（单位：每 40px 带的差异像素数）：

| 对比 | 结果 |
|---|---|
| **g3（级联 listOf）vs g1（Silk only）** | **完全一致**——所有 diff 带数值逐一相等 |
| **g4（反序级联）vs g2（Fusion only）** | **完全一致** |
| g5（合并体）vs g1 | 拉丁行逐字节相等（md5 同 `8d7b9af3a1`）；CJK/假名行为 fusion 字形（像素风格同 g2、度量为 UPM1000 缩放值） |

逐行 md5 对拍（行高 46dp 白底黑字）：

| 行 | g0 系统 | g1 Silk | g2 Fusion | g3 级联 | g4 反序 | g5 合并 |
|---|---|---|---|---|---|---|
| 拉丁行 | 系统细体 | **silk 像素体** | fusion 像素体 | ==g1 | ==g2 | ==g1 |
| CJK 行 | PingFang 常规 | **系统回退粗体 CJK**（非豆腐） | fusion 像素 CJK | ==g1 | ==g2 | fusion 像素 CJK |
| 假名行 | PingFang | 系统回退（silk 无假名） | fusion 假名 | ==g1 | ==g2 | fusion 假名 |
| ーーーーー 行 | PingFang 细横 | **系统回退 ー** | 系统回退 ー | ==g1 | ==g2 | 系统回退 ー |
| bold 行 | 系统粗体 | **silk bold 像素体**（非伪粗） | fusion 粗化 | ==g1 | ==g2 | 合并体 bold |

### 4.3 判读

- `FontFamily(listOf(A,B))` 在 CMP-iOS：**列表成员不做缺字码点级联**——
  只用首字体 A；A 缺的字直接走
  Skia font-manager 系统回退（落点为一款比默认 PingFang 笔画更重的系统
  CJK 面，非豆腐块、非 B）。正序/反序对拍证明列表第二项在任何码点上
  都未被命中 → **成员间级联不存在**。
- Silkscreen 真加载：G1 拉丁行为逐行三份像素化块字形（Silk 特征），
  bold 行为 Silk bold 字形而非伪粗；Fusion 同理。资源管线无静默回退。
- U+30FC「ー」：三组自定义字体全部如实缺字 → 落**系统回退横杠**
  （比 G0 PingFang 默认更粗的 ー），无豆腐块。
- 合并体 G5：拉丁逐字节等同 Silkscreen（基座保留），CJK/假名为 fusion
  像素字形 → **单字体内部即完成 Silk→Fusion 链**，无需依赖运行时级联。

## 5. CoreText 层验证（方案 ② 的技术可行性边界）

平台层实验（macOS swiftc + CoreText，非 CMP 渲染路径）：
注册两份 spike ttf，`CTFontDescriptor` 主 Silkscreen +
`kCTFontCascadeListAttribute=[fusion]`，`CTLine` 逐字解析运行字体：

```
latin 'A': run fonts -> ["Silkscreen-Regular"]
CJK '音':  run fonts -> ["Fusion-Pixel-12px-Mono-zh_hans-Regular"]
kana 'ミ': run fonts -> ["Fusion-Pixel-12px-Mono-zh_hans-Regular"]
U+30FC 'ー': run fonts -> ["PingFangSC-Regular"]
```

即 CoreText 级联**能**表达 Silk→Fusion→系统 的严格链。但 CMP 的
`Text`/`OutlinedTextField` 走 Skia(skiko) 塑形与光栅化，不经 CTLine/CTRun；
要在 CMP 里用 CoreText 级联须整体绕开 Compose 文本栈（自写 expect/actual
排版层），工程成本与回归风险远超字体诉求 → 否决（见 §7）。

## 6. CJK 输入法验证（真实组字串 + 候选窗，非降级）

### 6.1 路径记录（全部实测）

| 手段 | 结果 |
|---|---|
| `simctl io sendkey` | **本 Xcode 无此子命令**（`simctl io` 仅 enumerate/poll/recordVideo/keychain/pbcopy 等） |
| AppleScript `tell "System Events" to keystroke` | 被 macOS TCC 拒：`“System Events”不允许发送按键。(1002)` |
| 模拟器键盘偏好注入 | `simctl spawn <udid> defaults write com.apple.Preferences AppleKeyboards` 加入 `zh_Hans-Pinyin@sw=Pinyin;hw=US` 成功；`KeyboardLastUsed` 指向拼音后仍按首项 `en_US@sw=QWERTY` 起盘 |
| XCUITest `typeText` | **绕过 IME**：落字为纯 `nihao` 拉丁，无组字串/候选（已证伪此路径） |
| **XCUITest 键元素逐键点按** `app.keys["n"].tap()…` | **走键盘 UI 输入路径，组字串+候选窗真实发生** |

执行载体：`iosApp/iosAppUITests`（本 spike 新增 UI-test target，
pbxproj/scheme 改动域内）。测试用例 `testPinyinKeyTaps`：
`SPIKE_SCREEN=font + SPIKE_IME=1` 冷启动自动聚焦 → 点按输入框
（`app.textFields` 无匹配——a11y dump 显示元素存在、类型为 TextView，
故定位用 `app.textViews["IME 测试输入框"]`，normalized 坐标点按留作兜底）
→ 键盘 A（拼音）逐键 `n i h a o` → 截图 → 空格 → 截图 →
🌐切盘 → 键盘 B（英文）重复对照。

### 6.2 结果（截图 `docs/spikes/assets/s3-ime-*.png`）

- **组字串（marked text）**：`s3-ime-marked-candidates.png` —— 输入框内
  `nihao` 带**组合下划线**；键盘顶候选条出现一排 CJK 候选（你好/呢/…）。
- **候选落字**：`s3-ime-committed-nihao.png` —— 空格取首选，输入框落
  **「你好」**两个 CJK 字形（dark 像素 1855→1558 变化与 5 拉丁字母→2
  CJK 字一致），Compose `OutlinedTextField` 正确接收并渲染 IME 提交文本。
- **对照**：`s3-ime-committed-english.png` —— 🌐 切英文盘后同序列实录落
  `你好mohair`（`mohair` 系英文盘 autocorrect 对 `nihao` 的改写，`你好`
  为前一步已提交文本未被清空）——仍证前述 CJK 结果来自拼音 IME 而非注入。
- 附 xcresult 全程录屏附件（`/tmp` 侧 `Screen Recording *.mp4`，
  不入仓）。

**IME 结论：非降级。** 组字串、候选窗、落字「你好」三项均有截图证据；
输入路径为等效人手的软键盘键元素点按。`typeText` 绕过 IME 与
`sendkey`/AppleScript 不可用均已如实记录。

## 7. 三选一定案

| 方案 | 裁决 | 理由 |
|---|---|---|
| ① 接受系统回退 | **否决**（iOS 上即 CMP 原生行为，但不达标） | iOS 的 `FontFamily(list)` 首字体+系统回退与 Android API<29 语义等价，规格原本判可接受；但实测落点是**系统 CJK 面**——CJK 全部失去像素风，与 Android≥29 级联出的 silk-拉丁+fusion-CJK 视觉分叉。若定案①，iOS 上「音乐同步」等界面文本将混排像素拉丁+粗体系统汉字。 |
| ② CTFontDescriptor 级联 | **否决**（技术可行、集成不可行） | §5 证 CoreText 层可表达严格链；但 CMP 文本渲染走 Skia，不触达 CTLine。落地须绕开 Compose `Text` 自写排版/度量层，属另起一个文本引擎，风险与 S3 证伪目的不匹配。 |
| ③ 构建期合并单 ttf | **定案** | `tools/merge_font.py` 已产出 silkfusion_merged_{regular,bold}.ttf：Silk 基座保拉丁，Fusion 补 7,355 CJK/假名码点（UPM1200→1000 缩放）。G5 探针实机渲染验证：拉丁==Silk、CJK==Fusion 像素风、bold 各归其位。走标准 `Res.font` 管线，运行期零新增逻辑；Android 端可复用同一 ttf 统一两端回退语义。残留缺字（如 U+30FC）照旧落系统回退，行为诚实。 |

**G0 影响**：CMP 字体表达力足够——合并字体方案下仅需 `FontFamily(mergedReg,
mergedBold)` 一个声明，无平台分歧代码。推进 CMP 路线的字体风险解除；
代价为构建期多一步 merge（fontTools，CI 可复现）+ 双 ttf 共 ~2.7MB。

## 8. S1 回归

`App.kt` 顶部加「S1 网络 / S3 字体」切换行，S1 网络冒烟区代码路径未动
（默认仍进 S1 屏；`SPIKE_SCREEN=font` 或设 `SPIKE_FONT_PROBE` 才进字体屏）。
截图 `docs/spikes/assets/s3-s1-screen-intact.png`：S1 表单/按钮/日志区完整
（dark 像素 283,882，与 S1 验收基线同量级）。

## 9. 构建与运行命令（全部实测通过）

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export PATH=/opt/homebrew/bin:$PATH
cd /Users/meow/meowsync-android/spikes/cmp-smoke

./gradlew :composeApp:compileKotlinIosSimulatorArm64
# BUILD SUCCESSFUL in 6s / 10 actionable tasks（仅 expect/actual beta 警告）

./gradlew :composeApp:embedAndSignAppleFrameworkForXcode   # 由 Xcode 阶段脚本调起

xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -destination 'platform=iOS Simulator,id=A1A4F1D7-2D56-4F4C-90EC-ADD07E2EA9A6' \
  -configuration Debug build        # ** BUILD SUCCEEDED **

xcrun simctl install A1A4F1D7-2D56-4F4C-90EC-ADD07E2EA9A6 <path>/iosApp.app
SIMCTL_CHILD_SPIKE_SCREEN=font SIMCTL_CHILD_SPIKE_FONT_PROBE=<0..5> \
  xcrun simctl launch A1A4F1D7-2D56-4F4C-90EC-ADD07E2EA9A6 meow.meowsync.spike.cmpsmoke
xcrun simctl io A1A4F1D7-2D56-4F4C-90EC-ADD07E2EA9A6 screenshot <out>.png

# IME 证据链
xcodebuild ... -resultBundlePath /tmp/s3-kbtap.xcresult test \
  -only-testing iosAppUITests/iosAppUITests/testPinyinKeyTaps   # TEST SUCCEEDED
xcrun xcresulttool export attachments --path /tmp/s3-kbtap.xcresult --output-path <dir>
# 注：/tmp/s3-kbtap.xcresult 系 /tmp 瞬态产物、交付前已清理不可复取；
# 上述 TEST SUCCEEDED 执行记录以 iosApp 工程 DerivedData metadata.db 为准。
```

## 10. 截图清单（docs/spikes/assets/）

| 文件 | 内容 |
|---|---|
| `s3-probe-g0-system.png` … `s3-probe-g5-merged.png` | 六组探针屏（28sp 样本行，像素对拍基准） |
| `s3-full-screen.png` | 字体测试全屏（截自 IME 区块加入前的布局：六组标签 + U+30FC 说明，无 IME 输入框） |
| `s3-ime-focused.png` | SPIKE_IME 自动聚焦 + 拼音键盘弹出 |
| `s3-ime-marked-candidates.png` | 组字串 `nihao` 带下划线 + 顶部 CJK 候选条 |
| `s3-ime-committed-nihao.png` | 空格取首选落字「你好」 |
| `s3-ime-committed-english.png` | 切英文盘对照实录 `你好mohair`（`mohair` = autocorrect 改写 `nihao`） |
| `s3-s1-screen-intact.png` | S1 网络冒烟屏回归完好 |

## 11. 变更文件清单与度量

| 文件 | 状态 | 行数/字节 |
|---|---|---|
| `composeApp/build.gradle.kts` | M | +`compose.components.resources` +`compose.resources{}` 块 |
| `.../commonMain/.../App.kt` | M | 188 行（顶部切换行 + 分支） |
| `.../commonMain/.../FontScreen.kt` | ?? | 207 行 |
| `.../commonMain/.../Platform.kt` | M | 23 行（+`envValue` expect） |
| `.../iosMain/.../Platform.ios.kt` | M | 76 行（+`envValue` actual） |
| `composeResources/font/*.ttf` | ?? | 5 份，共 4,210,800 字节（哈希见 §2） |
| `tools/merge_font.py` | ?? | 120 行 |
| `iosApp/iosAppUITests/iosAppUITests.swift` | ?? | 63 行 |
| `iosApp.xcodeproj/project.pbxproj` | M | +ui-testing target/配置/Testables |
| `xcshareddata/xcschemes/iosApp.xcscheme` | M | +TestableReference |

`git status --porcelain` 全部条目均在授权域
（`spikes/cmp-smoke/**`、`docs/spikes/assets/s3-*`、本报告），无 M 外域文件。
