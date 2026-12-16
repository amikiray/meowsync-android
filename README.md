# MeowSync Android / iOS

自托管音乐同步应用的移动端客户端 —— Kotlin Multiplatform + Compose Multiplatform，
一套 commonMain 业务与 UI 代码同时驱动 Android 与 iOS。像素复古风 UI。

服务端仓库：[meowsync](https://github.com/aimkiray/meowsync)

## 功能一览

| 模块 | 能力 |
|------|------|
| 播放 | 队列播放 / MiniPlayer / 全屏播放器 / 倍速 / 循环模式 |
| 歌词 | 双语歌词滚动、时间轴偏移微调（±0.5s）、字号缩放 |
| 搜索 | 服务端联想词 + 歌曲/歌单结果 |
| 下载 | 歌单整单 / 单曲下载，断点续传，Wi-Fi 限定，下载管理 |
| 音源 | 歌曲换源 / 歌单级「检查音源更新」批量换源重下 |
| 同步 | Web 端歌单收藏双向同步、播放历史 |
| 主题 | 跟随系统深/浅色，主题包（themepack） |

iOS 下载：携带会话凭据的请求仅使用前台会话，不保证切到后台或进程挂起后继续；符合条件的无凭据请求可交给系统后台会话，调度时机由 iOS 决定。

## 截图（iOS · iPhone 17 Pro）

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/ios/readme-02-onboarding.png" alt="服务器连接 onboarding"></td>
    <td width="50%" align="center"><img src="docs/screenshots/ios/readme-10-home.png" alt="首页 我的歌单"></td>
  </tr>
  <tr>
    <td align="center">服务器连接</td>
    <td align="center">首页</td>
  </tr>
</table>

<table>
  <tr>
    <td width="33%" align="center"><img src="docs/screenshots/ios/readme-22-playlist-loaded.png" alt="歌单详情"></td>
    <td width="33%" align="center"><img src="docs/screenshots/ios/readme-12-playlist-menu.png" alt="歌单 ⋮ 菜单"></td>
    <td width="33%" align="center"><img src="docs/screenshots/ios/readme-13-miniplayer.png" alt="播放中 MiniPlayer"></td>
  </tr>
  <tr>
    <td align="center">歌单详情</td>
    <td align="center">歌单菜单</td>
    <td align="center">播放中（MiniPlayer）</td>
  </tr>
</table>

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/ios/readme-14-player.png" alt="全屏播放器"></td>
    <td width="50%" align="center"><img src="docs/screenshots/ios/readme-15-lyrics.png" alt="滚动歌词"></td>
  </tr>
  <tr>
    <td align="center">播放器</td>
    <td align="center">同步歌词</td>
  </tr>
</table>

<table>
  <tr>
    <td width="33%" align="center"><img src="docs/screenshots/ios/readme-16-search.png" alt="搜索页"></td>
    <td width="33%" align="center"><img src="docs/screenshots/ios/readme-17-search-results.png" alt="搜索联想词"></td>
    <td width="33%" align="center"><img src="docs/screenshots/ios/readme-18-history.png" alt="播放历史"></td>
  </tr>
  <tr>
    <td align="center">搜索</td>
    <td align="center">联想词</td>
    <td align="center">播放历史</td>
  </tr>
</table>

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/ios/readme-19-downloads.png" alt="下载管理"></td>
    <td width="50%" align="center"><img src="docs/screenshots/ios/readme-20-settings.png" alt="设置"></td>
  </tr>
  <tr>
    <td align="center">下载管理</td>
    <td align="center">设置</td>
  </tr>
</table>

### 主题包（QQ 皮肤 .zip 导入）

库洛米紫色主题（`QQ 皮肤 #10006048`）：配色、背景、底栏图标、播放器装饰全套换肤。

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/ios/kuromi-10-home.png" alt="库洛米主题首页"></td>
    <td width="50%" align="center"><img src="docs/screenshots/ios/kuromi-11-playlist.png" alt="库洛米主题歌单"></td>
  </tr>
  <tr>
    <td align="center">首页（库洛米主题）</td>
    <td align="center">歌单（库洛米主题）</td>
  </tr>
</table>

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/ios/kuromi-13-player.png" alt="库洛米主题播放器"></td>
    <td width="50%" align="center"><img src="docs/screenshots/ios/kuromi-01-themepack-sheet.png" alt="主题包管理面板"></td>
  </tr>
  <tr>
    <td align="center">播放器（库洛米主题）</td>
    <td align="center">主题包管理</td>
  </tr>
</table>

## 构建

要求 JDK 17+（`JAVA_HOME` 显式指定）、Android SDK。

```bash
# Android debug
./gradlew :app:installDebug

# Android release（arm64-v8a；若 local.properties 已配签名键则自动产出已签名 APK）
./gradlew :app:assembleRelease
# 已配置签名 → app/build/outputs/apk/release/app-release.apk
# 未配置签名 → app/build/outputs/apk/release/app-release-unsigned.apk

# iOS
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' build
```

### Release 签名

本地约定：keystore 路径与口令放在 `local.properties`（已列入 `.gitignore`，不入库），键名
`KEYSTORE_PATH` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`。配置齐全且文件存在时，
`./gradlew :app:assembleRelease` 会自动使用该证书签名并输出 `app/build/outputs/apk/release/app-release.apk`；
未配置时产出未签名 APK，也可用 `apksigner`（Android SDK `build-tools` 自带）手动签名：

```bash
apksigner sign \
  --ks <你的 keystore.jks> \
  --ks-key-alias <别名> \
  --ks-pass pass:<密钥库口令> \
  --out meowsync-release.apk \
  app/build/outputs/apk/release/app-release-unsigned.apk

# 校验签名（所有已装设备须同证书才能覆盖升级）
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

```bash
# 安装到已连接设备
adb install -r app/build/outputs/apk/release/app-release.apk
```

## 测试

```bash
# JVM 单元测试
./gradlew :app:testDebugUnitTest

# iOS 模拟器测试
./gradlew :app:iosSimulatorArm64Test

# iOS UITest 截图巡检（含本 README 用图采集类 iosAppReadmeShotsTests）
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  -only-testing:iosAppUITests test
```

## 文档

- [产品规格](docs/PRODUCT.md) · [设计规范](docs/DESIGN.md) · [总体规格](docs/SPEC.md)
- [iOS 适配规格](docs/IOS-ADAPTATION-SPEC.md) · [iOS 发布手册](docs/IOS-RELEASE-RUNBOOK.md)（导出用本地模板副本，Team 与归档一致）
