# MeowSync Android — Pixel Redesign Implementation Plan (REDESIGN-SPEC.md)

把 `DESIGN.md` 落成代码的逐文件计划。**约束：纯视觉改造**——不改任何 ViewModel、
StateFlow、仓库、播放/下载/网络代码、路由语义、通知链路。所有 `contentDescription`、
`imePadding`（D-7/8）、`verticalScroll`（D-6）、空 `windowInsets`（D-9）、
`PendingNavigation`（D-10）原样保留。

构建基线（本仓 `CLAUDE.md` / `app/build.gradle.kts`）：JDK 17，`./gradlew :app:assembleDebug`、
`:app:lintDebug`、`:app:testDebugUnitTest`（本仓非 `:mobile`/`:core` 布局）。

---

## 1. 新建文件（全部新增，不与现有文件冲突）

### 1.1 设计系统包 `app/src/main/java/io/github/aimkiray/meowsync/ui/pixel/`

| 文件 | 内容 | DESIGN 依据 |
|---|---|---|
| `PixelColors.kt` | `PixelColors` 对象 + `LocalPixelColors` + dark/light 两套值 | §2 |
| `PixelType.kt` | `PixelBody`/`PixelDisplay` FontFamily + `PixelTypography` 字级 | §3 |
| `PixelShapes.kt` | `PixelCornerShape(steps, step)` + `pixelPath()` + `Modifier.pixelBorder(width,color,shape)` + `Modifier.pixelShadow(offset,color)` + `Modifier.pixelPressable()` | §4.1/4.2/8 |
| `PixelEffects.kt` | `Modifier.pixelScanline`、`BayerShader` 抖动刷、`rememberBlink()`、`LocalPixelEffects`（dither/scanline 开关、reduced-motion 检测） | §5.15/8/9 |
| `PixelSurface.kt` | `PixelPanel`（描边+切角+硬投影容器）、`PixelCard`、`PixelDivider` | §4.3/5.4/5.15 |
| `PixelButton.kt` | `PixelButton`（Huge/Large/Medium/Small × Filled/Outline/Ghost）、`PixelIconButton`、`PixelChip`、`PixelBadge`、`PixelSegmented` | §5.1–5.3/5.12/5.16 |
| `PixelText.kt` | `PixelText`（便捷封装）、`PixelMarquee`、`PixelLoader`（闪烁块+扫描条）、`PixelEmptyState` | §5.13/5.14/5.15 |
| `PixelControls.kt` | `PixelTextField`、`PixelCheckbox`、`PixelSwitch`、`PixelRadio`、`PixelProgressBar`、`PixelSlider`（M3 thumb/track 槽换皮）、`PixelSettingTile` | §5.5–5.8/6.16 |
| `PixelBars.kt` | `PixelTopBar`、`PixelTabRow`、`PixelNavBar`、`PixelSnackbarHost` | §5.9/5.11/5.16 |
| `PixelOverlays.kt` | `PixelBottomSheet`（ModalBottomSheet 换皮）、`PixelDialog` | §5.10 |
| `PixelIcons.kt` | ~45 枚 `ImageVector`（pixelarticons 路径转写 + 自绘 skip-prev/next）；建议脚本批量生成后人工校对 | §7.2/7.3 |

### 1.2 资源/资产

| 路径 | 内容 |
|---|---|
| `app/src/main/res/font/fusion_pixel_12.ttf` | Fusion Pixel 12px monospaced，**子集化产物**（§3.1 脚本） |
| `app/src/main/res/font/silkscreen_regular.ttf` | Silkscreen Regular（§7 已拍板：拉丁/数字展示字） |
| `app/src/main/res/font/silkscreen_bold.ttf` | Silkscreen Bold |
| `app/src/main/assets/licenses/fusion_pixel_ofl.txt` | OFL-1.1 全文 |
| `app/src/main/assets/licenses/silkscreen_ofl.txt` | OFL-1.1 全文 |
| `app/src/main/assets/licenses/pixelarticons_mit.txt` | MIT license + © Gerrit Halfmann |
| `tools/gen_pixel_icons.py`（可选） | svg→ImageVector 批量生成脚本；产物直接落 `PixelIcons.kt` |
| `tools/subset_font.sh`（可选） | §3.1 子集化命令固化 |

不改 `build.gradle.kts`（`res/font` + `assets` 零配置生效；`PixelSlider` 仍用 M3 底层，
`material3` 依赖原样保留作底层行为引擎）。

---

## 2. 现有文件改动表（只列要动的；改法=换视觉壳不动逻辑）

| 文件 | 改动 |
|---|---|
| `ui/theme/Color.kt` | 新增像素调色板常量引用 `ui/pixel/PixelColors`；旧 `*Color` 常量保留（兼容期） |
| `ui/theme/Type.kt` | `Typography` 各档映射到 `PixelTypography` 字级（body→12sp 等） |
| `ui/theme/Theme.kt` | `MeowSyncTheme` 内部包 `PixelTheme`（提供 `LocalPixelColors/Typography/Effects`），M3 colorScheme 同步映射像素色（兜底未换皮控件不跑版） |
| `ui/components/AppScaffold.kt` | 容器色/TopBar/SnackbarHost 换 `Pixel*`；pendingRoute LaunchedEffect 等逻辑零改 |
| `ui/components/TrackRow.kt` | 重排为 `PixelListItem` 结构（marquee 主行/徽标/mono 时长/当前态左条） |
| `ui/components/CoverImage.kt` | `filterQuality=None`；圆角参数→`steps`；占位改像素图标块 |
| `ui/components/MiniPlayerSlot.kt` | 外壳换 `PixelPanel`（顶亮边+上投影）；内部仍塞 `MiniPlayer` |
| `ui/components/EmptyState.kt` | → `PixelEmptyState` 实现 |
| `ui/components/ErrorState.kt` | 像素图标+`PixelButton(Outline)` 重试 |
| `ui/components/LoadingBox.kt` | → `PixelLoader` 扫描条 |
| `ui/components/AppNotices.kt` | Snackbar 样式常量/`PixelSnackbarHost` 适配 |
| `feature/onboarding/OnboardingScreen.kt` | 逐 §6.1 换皮；`imePadding/verticalScroll/statusBarsPadding` 保留 |
| `feature/login/LoginScreen.kt` | 同上 §6.2 |
| `feature/home/HomeScreen.kt` | TopBar/底导航/quick actions 换皮（§6.3）；HomeTabBar→PixelNavBar |
| `feature/home/LibraryTab.kt` | §6.4：ListItem/Card 化 + 可选网格切换 + 区块头 |
| `feature/home/ArchivesTab.kt` | §6.5 |
| `feature/playlist/PlaylistScreen.kt` | §6.6 |
| `feature/search/SearchScreen.kt` | §6.7 |
| `feature/player/PlayerScreen.kt` | §6.8：马赛克底衬+chips 行+PixelSlider+运输键组；`verticalScroll` 保留 |
| `feature/player/MiniPlayer.kt` | §6.9：顶 3dp 分段进度+像素壳；显隐契约零改 |
| `feature/player/LyricsScreen.kt` | §6.10 |
| `feature/player/QueueScreen.kt` | §6.11 |
| `feature/player/QualitySheet.kt` | §6.12 PixelBottomSheet 换皮 |
| `feature/player/SpeedSheet.kt` | 同上 |
| `feature/player/TrackMenuSheet.kt` | §6.13 |
| `feature/downloads/DownloadsScreen.kt` | §6.14（汇总块+状态图标+分段进度） |
| `feature/history/HistoryScreen.kt` | §6.15 |
| `feature/settings/SettingsScreen.kt` | §6.16（SettingTile/Switch/Dialog 换皮） |
| `feature/settings/AboutSheet.kt` | §6.16 + 开源许可区（静态文案） |
| `ui/nav/MeowSyncNavHost.kt` | **仅可选**：统一 120ms 线性 fade 转场；不改路由/参数 |
| `ui/nav/{Routes,PendingNavigation,NavTrampolineActivity}.kt`、`MainActivity.kt`、全部 `*ViewModel.kt`、`core/`、`data/`、测试 | **不改** |

`app/SPEC.md`、`docs/SPEC.md` 等文档不动。

---

## 3. 资产落地步骤（按序）

```bash
# 1) Silkscreen（OFL-1.1；§7 已拍板替代 Press Start 2P）
curl -L -o app/src/main/res/font/silkscreen_regular.ttf \
  https://raw.githubusercontent.com/google/fonts/main/ofl/silkscreen/Silkscreen-Regular.ttf
curl -L -o app/src/main/res/font/silkscreen_bold.ttf \
  https://raw.githubusercontent.com/google/fonts/main/ofl/silkscreen/Silkscreen-Bold.ttf
curl -L -o app/src/main/assets/licenses/silkscreen_ofl.txt \
  https://raw.githubusercontent.com/google/fonts/main/ofl/silkscreen/OFL.txt

# 2) Fusion Pixel 12px monospaced（OFL-1.1），钉 release 2026.02.27
curl -L -o /tmp/fusion-pixel.zip \
  https://github.com/TakWolf/fusion-pixel-font/releases/download/2026.02.27/fusion-pixel-font-12px-monospaced-ttf-v2026.02.27.zip
unzip -o /tmp/fusion-pixel.zip -d /tmp/fusion-pixel          # 解出 *.ttf
curl -L -o app/src/main/assets/licenses/fusion_pixel_ofl.txt \
  https://raw.githubusercontent.com/TakWolf/fusion-pixel-font/master/LICENSE-OFL

# 3) 子集化（GB2312+ASCII+全角标点）→ res/font/fusion_pixel_12.ttf
#    步骤与 pyftsubset 命令见 DESIGN.md §7.1；失败则整 TTF 回退（plan B，包体 +30MB）

# 4) pixelarticons（MIT），npm tarball 一次取齐再挑子集
curl -L -o /tmp/pixelarticons.tgz https://registry.npmjs.org/pixelarticons/-/pixelarticons-2.4.2.tgz
tar xzf /tmp/pixelarticons.tgz -C /tmp/pixelarticons          # package/svg/*.svg + LICENSE
cp /tmp/pixelarticons/package/LICENSE app/src/main/assets/licenses/pixelarticons_mit.txt
# 5) 按 DESIGN.md §7.2 子集表把 svg path d 串转写进 PixelIcons.kt
#    （可写 tools/gen_pixel_icons.py 批量，svg d 语法与 PathParser 兼容）
```

验收资产：两字体 `Font(R.font.*)` 可加载；`fusion_pixel_12.ttf` ≤ ~4MB；
`PixelIcons` 编译通过且 24dp 渲染无错位；三份 license 文件在 APK assets 内。

---

## 4. 工程切分（并行切片，文件域互不相交）

```
W0 设计系统底座（必须先合）
  新建：ui/pixel/*（全部 11 文件）、res/font/*、assets/licenses/*
  修改：ui/theme/{Color,Type,Theme}.kt
  出口验收：PixelGallery 预览（临时 debug 页或 Preview）渲染全组件

W1 共享组件（依赖 W0）
  修改：ui/components/{AppScaffold,TrackRow,CoverImage,MiniPlayerSlot,
        EmptyState,ErrorState,LoadingBox,AppNotices}.kt
        （ScreenState.kt 若仅引用三态组件可同步，否则不动）

W2 Auth 双屏（依赖 W0+W1）
  修改：feature/onboarding/OnboardingScreen.kt、feature/login/LoginScreen.kt

W3 Home（依赖 W0+W1）
  修改：feature/home/{HomeScreen,LibraryTab,ArchivesTab}.kt

W4 Playlist/Search/History（依赖 W0+W1）
  修改：feature/playlist/PlaylistScreen.kt、feature/search/SearchScreen.kt、
        feature/history/HistoryScreen.kt

W5 Player 家族（依赖 W0+W1；内部文件互斥可再细分）
  修改：feature/player/{PlayerScreen,MiniPlayer,LyricsScreen,QueueScreen,
        QualitySheet,SpeedSheet,TrackMenuSheet}.kt

W6 Downloads/Settings（依赖 W0+W1）
  修改：feature/downloads/DownloadsScreen.kt、
        feature/settings/{SettingsScreen,AboutSheet}.kt
```

依赖图：`W0 → W1 → {W2,W3,W4,W5,W6}`；后五片互不共享文件，可完全并行。
W1 的 `MiniPlayerSlot` 与 W5 的 `MiniPlayer` 是不同文件（槽外壳 vs 内容），无冲突。
迁移策略：**先新包后换屏**——`ui/pixel` 与旧组件并存期允许混排；每屏一次性整体换皮，
不做半屏混合。Material 控件出现处只保留「行为壳」：ModalBottomSheet/Slider/BasicTextField/
AlertDialog 允许作为底层宿主，**视觉一律来自 pixel 层**（slot/shape/color 注入或全自绘）。

ViewModel 不动手法：所有屏幕改动限制在 `@Composable` 函数体、`remember`/`derivedStateOf`
级局部态（如网格切换 viewMode）；不新增/删除/改签名任何 `viewModel.*` 调用。

---

## 5. 验证清单（每片自验 + 总验收）

### 5.1 构建/静态

- [ ] `./gradlew :app:assembleDebug` 编译过
- [ ] `./gradlew :app:lintDebug` 无新增 baseline 外告警（字体资源超大时留意 `UnusedResources`/`FontValidation`）
- [ ] `./gradlew :app:testDebugUnitTest` 全部 JVM 测试通过——**目标："385 tests" 全绿**
  （以 `testDebugUnitTest` 报告计数为准；视觉改动不应动任何测试断言，若失败说明误碰逻辑层）
- [ ] APK 体积增量 ≤ ~6MB（字体子集化生效）——超则说明回退了整 TTF，需确认可接受

### 5.2 逐屏截图核对（设备 + 372×428dp 折叠外屏双视口）

- [ ] onboarding / login(登录+setup 双态) / home(两 tab) / playlist / search
      (suggest+hot+双结果 tab) / player / queue / lyrics / downloads / history /
      settings / about sheet / quality sheet / speed sheet / track menu sheet
- [ ] mini-player 出现/隐藏路由核对（player/queue/lyrics/onboarding/login 不显示）
- [ ] 空态/错误态/加载态各截一张（拔网+空库制造）

### 5.3 行为回归（Do-Not-Break）

- [ ] 深色/浅色/跟随系统三态切换（`theme_mode`）不崩、对比合规
- [ ] 通知点击 → 落地 downloads / player（D-10），后台/冷启动两路径都试
- [ ] onboarding/login 键盘弹起时输入框可见（D-7/8 imePadding）
- [ ] player 小屏可上下滚动看全控件（D-6 verticalScroll）
- [ ] TopBar 无双倍 insets 内缩（D-9）
- [ ] 队列拖拽排序 + 滑删 + "滚动到当前"可用；菜单替代路径可达
- [ ] 歌词点击 seek、offset ±0.5、手动滚动暂停跟随、回跟随
- [ ] 下载进度条分段跳变；Wi-Fi-only 开关生效语义不变
- [ ] marquee 对长曲名滚动、短曲名静止
- [ ] 扫描线开关（`LocalPixelEffects`）开/关视觉差异确认；reduced-motion 系统设置下
      闪烁/走马降级
- [ ] `FilterQuality.None` 生效：封面放大呈硬边像素而非模糊
- [ ] CJK 全字形无豆腐块（歌单名/歌词/设置项抽査生僻字）；Fusion Pixel 缺字处
      落系统回退而非 □（子集化后重点验证：歌词含冷僻字场景）
- [ ] 触控目标 ≥48dp（Layout Inspector 抽量按钮/图标钮/行）
- [ ] TalkBack 走查一遍主导航流：`contentDescription` 无丢失（尤其新 PixelIconButton）
- [ ] TalkBack：PixelSlider 报进度百分比正常（M3 底层保住语义）
- [ ] Snackbar 像素壳下动作按钮可点、文案完整
- [ ] 网格/列表切换（若保留）不触发重组异常、滚动位置合理

### 5.4 建议抓屏命令

```bash
# 外屏模拟（372×428dp ≈ 744×856px @2x，density 自行校）
adb shell wm size 744x856 && adb shell wm density 320
adb shell wm size reset && adb shell wm density reset      # 还原
# 或直接用折叠机真机/模拟器外屏
```

---

## 6. 风险与回退

| 风险 | 应对 |
|---|---|
| Fusion Pixel 子集化漏字（歌词冷僻字） | charset 加 GBK 一级扩展；或 FontFamily 链尾部显式加系统字体兜底（Compose 自动兜底已存在，重点验证渲染一致性） |
| 整 TTF 回退致 APK 暴涨 | 优先用 10px 版（更小）或 proportional 版再子集 |
| BasicTextField 块光标复杂度 | 允许 ship 系统 2dp 光标（DESIGN §5.5 标注为增强项） |
| pixelarticons 缺「skip」语义图标 | 已按 DESIGN §7.2 自绘 play+竖条；若嫌不统一可用 `chevrons-right` 系 |
| M3 Slider track 槽定制深度 | `SliderDefaults.Track` 参数受限时退回全自绘 `PixelSlider`（Canvas+pointerInput+`progressSemantics`），规格中已留自定义实现路径 |
| 扫描线叠小字糊 | 默认只叠封面/底衬/大色块；`LocalPixelEffects.scanlines=false` 一键关 |

## 7. 开放问题（已拍板 2026-10-08）

1. 字体：**Fusion Pixel 12px 等宽版**（CJK 正文）+ **Silkscreen**（拉丁/数字展示）。
2. 亮主题：**本期交付**——暗+浅两套像素色板，随 theme_mode 切换。
3. CRT 扫描线：**默认开**（低透明度、仅非文本区），设置里可关（若实现成本可控；
   否则常量默认开启）。
4. LibraryTab 网格/列表切换：**加上**（remember 本地态，遵循 Finamp view 切换模式）。
5. 播放器顶栏来源副行：由实现工程师查 `QueueItem` 数据模型——有来源名则显示
   「Playing from …」，无则省略该行（不阻塞）。
