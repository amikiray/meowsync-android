# v7 巡检批输入：底栏蕾丝带压缩/未铺满

## 用户原话
> 底栏蕾丝花边被压缩了，没有铺满整个底栏，帮忙细致优雅的修复，使用ctoflow

## CTO 取证（已核实，供规格工程师引用）

### 资产事实（skin.zip / 设备 files/themes/qq10006190/decor/ 实测）
- `nav_bg.9.png`（设备存储名）= QQ 包内 `skin_minibar_bg.9.png`（95443 B，链路优先级 skin_minibar_bg > navigation_bg > skin_common_tab_img，见 ThemePackParser.kt slot 表）
  - 尺寸 750×253 px，xhdpi 限定 → 设计稿 375×126.5 dp
  - npTc 块（混合端序：偏移字段 LE，padding/divs BE）：
    - xDivs = [0,750] → 横向**全幅可拉伸**
    - yDivs = [251,253] → 纵向**仅最末内容行可拉伸**；顶部 ~250px（蕾丝冠+粉色渐层）为**固定区**
    - padding（光学边界）≈ 全 margin，无内容盒语义
  - 图案结构：顶部 ~40% 为白色蕾丝点阵纹理，向下渐隐为纯粉底
- `navigation_bg.9.png`（链尾件）= 750×140 **全透明**占位图（npTc divs=[748,750]×[138,140]），非底图来源
- `minibar_bg.9.png`（750×90）= QQ 旧版迷你条底图，**不在 nav_bg 链内**（链给 mini_player_bg 兜底）
- `mini_player_bg.9.png` = `skin_mini_player_bg.9.png` 胶囊本体（1278 B，不透明粉胶囊）
- `main_bg.png` 780×1688 不透明壁纸，底缘**无**蕾丝烘焙
- 6048 包同型：`skin_minibar_bg.9.png` 21708 B 同样 750×253、xDivs=[0,750]、yDivs=[251,253]

### 实测渲染几何（MIX Flip，1080×2340，density≈2.63）
- uiautomator：MiniPlayer 可点区 y=1917..2099（182px≈69dp）；TabBar 2099..2288；手势垫 2288..2340（52px）
- 现 v6 渲染：nav_bg 仅画 TabBar 带容器（2099..2340，241px），`fillBounds` 双轴拉伸
  - sx=1080/748≈1.44，sy=241/251≈0.96 → 蕾丝点阵扁化（横 1.44 纵 0.96）
  - 胶囊区（1917..2099）透壁纸，胶囊底缘与带顶缘之间 ~20px 壁纸缝 →「没铺满整个底栏」
- 整列底栏（MiniPlayer槽+TabBar+手势区）高 ≈ 423px ≈ 161dp；资产设计 126.5dp 原生 + 横向全幅拉伸即 QQ 原生覆盖范围

### QQ 原生语义推断
- `skin_minibar_bg` 是 QQ 底栏合带底图：横向全幅拉伸（xDivs 全幅）、纵向顶 250px 固定+底缘拉伸（yDivs 仅末行）→ 在任何机宽上蕾丝冠保持原生纵向比例，粉底拉伸铺满到底
- 胶囊（mini_player_bg）在 QQ 中即浮于该粉底带内，而非壁纸之上

### 现状代码（HEAD = 71f7d2d）
- `AppScaffold.kt` bottomBar：外层 `Column(fillMaxWidth)` 恒透明；`MiniPlayerSlot` 独立透明；`AnimatedVisibility(appliedDeltaChrome)` 内 TabBar 带容器 = `paintDecorBackground(navBg, BottomCenter, ninePatch=.9.png后缀判定, fillBounds=true).navigationBarsPadding()` + `HomeTabBar`；非 TabBar 路由 `Spacer(navigationBarsPadding)` 恒透明
- `navBg` 订阅门控：`navBgPath?.takeIf{ wantDeltaChrome.first }` + Success 态门控
- `PixelEffects.kt`：`paintDecorBackground(painter, anchor, contentInset?, ninePatch, fitWidth, fillBounds)` → `drawDecorCover`（clipToBounds+drawBehind）；fillBounds=true → sx=dstW/cw, sy=dstH/ch 独立拉伸；**无九点分段渲染**（.9.png 仅剥 1px 引导环）
- `ThemePackParser.kt`：slot 准入仅 nav_bg/mini_player_bg 可收 .9.png；装饰存 `decor/*.png`；decor 元数据经 `LocalPixelDecor`（Theme.kt）暴露 `navBgPath` 等
- `MiniPlayerSlot.kt`：`navBgActive` 自订阅 nav_bg painter——胶囊缺席但 nav_bg 激活时槽体不画 pxSurface（透出带色）
- 测试：`ThemePackParserTest`/`RealPackSmokeTest` 断言链序；`AppScaffoldLogicTest` 断言 `isBottomBarEmpty`（函数本体须保留）

## 验收目标（拟定，规格工程师可细化）
1. 蕾丝带按九点语义渲染：横向全幅拉伸铺满；纵向顶冠保持原生比例、底缘拉伸填充——**无双轴非等比压扁**
2. 粉底带覆盖**整个底栏列**（MiniPlayer 槽 + TabBar + 手势区），消除胶囊-带间壁纸缝；胶囊不透明区仍覆盖在其上，透明圆端透出粉底带（QQ 原生观感）
3. 非 home/TabBar 路由：底槽恒透明、零 nav_bg；sheet 路由整槽隐藏——v6 语义不回归
4. 无 nav_bg 资产/解码未成功 → 现有 pxSurface/透明回落不变；像素主题默认路径零变化
5. 无 MiniPlayer（空队列）时带区退化几何仍正确铺满 TabBar+手势区、无蕾丝腰斩
6. Expanded/平板 NavRail 布局行为须显式规定
7. `Modifier.paint` 禁令；Success 门控；`wantDeltaChrome` 暖缓存门控；触摸区 ≥48dp；commonMain 不得用 Android 私有 API
8. iOS/commonMain 同效（九点解析须为纯 Kotlin/平台无关）

## 开放设计点（规格工程师须裁决并给出依据）
- 九点拉伸区数据来源：导入期解析 npTc 块写元数据 vs 绘制期读 .9.png 文件头解析
- 无 npTc/无边框标记的「伪 .9.png」回落策略
- 分段渲染的 Painter→ImageBitmap 切片路径（coil BitmapPainter 取值）
- 带容器是包整列还是仍限 TabBar 带 + MiniPlayer 槽分离绘底（两种几何等价方案）
