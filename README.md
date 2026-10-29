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

## 截图（iOS · iPhone 17 Pro）

### 连接与首页

| 服务器连接 | 首页 |
|---|---|
| ![onboarding](docs/screenshots/ios/readme-02-onboarding.png) | ![home](docs/screenshots/ios/readme-10-home.png) |

### 歌单与播放

| 歌单详情 | 歌单菜单 | 播放中（MiniPlayer） |
|---|---|---|
| ![playlist](docs/screenshots/ios/readme-11-playlist-detail.png) | ![menu](docs/screenshots/ios/readme-12-playlist-menu.png) | ![miniplayer](docs/screenshots/ios/readme-13-miniplayer.png) |

| 播放器 | 双语歌词 |
|---|---|
| ![player](docs/screenshots/ios/readme-14-player.png) | ![lyrics](docs/screenshots/ios/readme-15-lyrics.png) |

### 搜索 · 历史 · 下载 · 设置

| 搜索 | 联想词 | 播放历史 |
|---|---|---|
| ![search](docs/screenshots/ios/readme-16-search.png) | ![search results](docs/screenshots/ios/readme-17-search-results.png) | ![history](docs/screenshots/ios/readme-18-history.png) |

| 下载管理 | 设置 |
|---|---|
| ![downloads](docs/screenshots/ios/readme-19-downloads.png) | ![settings](docs/screenshots/ios/readme-20-settings.png) |

## 构建

```bash
# Android
./gradlew :app:installDebug

# iOS
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' build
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
- [iOS 适配规格](docs/IOS-ADAPTATION-SPEC.md) · [iOS 发布手册](docs/IOS-RELEASE-RUNBOOK.md)
