# spikes/avplayer — iOS Phase 0 Spike S2：AVPlayer 取流证伪探针

唯一规格源：`docs/IOS-ADAPTATION-SPEC.md` §6 S2。结论报告：`docs/spikes/S2-report.md`。
原始证据：`docs/spikes/assets/s2-*`。

## 形态

「macOS swift 探针 + iOS Simulator 复验」组合——**同一 .swift 源文件**在两平台跑：
- macOS：`swift probe.swift ...` 直跑（解释执行，无需工程）。
- iOS：`xcrun -sdk iphonesimulator swiftc` 编译成模拟器 Mach-O，
  `xcrun simctl spawn <booted> <binary> ...` 在 iOS 26.3.1 模拟器内真跑
  （spawn 的进程走的就是模拟器自己的 AVFoundation/网络栈，证据等级=真机模拟器实测；
  IP 字面量 http 未被 ATS 拦——spawn 进程无 Info.plist，实测放行；
  真 app bundle 下同请求会被 ATS 拦（-1022），需 Info.plist 配 ATS 例外
  （`NSAllowsLocalNetworking`/`NSAllowsArbitraryLoads`；域名部署时另可按域例外），本 spike 未在 app-bundle 语境复验）。

## 文件

```
macos-probe/
  probe.swift           ①②③ 探针：AVURLAsset + AVURLAssetHTTPHeaderFieldsKey 注入，
                        观测 item.status/errorLog/loadedTimeRanges/currentTime，播放+seek 断言
  resource-probe.swift  ④ 探针：AVAssetResourceLoaderDelegate 最小可行实现
                        （msstream:// 自定义 scheme 截获 → 改写 http 真 URL + 注入头
                        → URLSession 按 dataRequest 字节窗转 Range 拉流喂回）
  run-matrix.sh         全矩阵复跑脚本（PLATFORM=macos|ios，参数见文件头注释）
```

## 复跑

```bash
# 0. 起临时 server（勿动共享实例）
cd /Users/meow/Code/meowsync
DATA_DIR=/tmp/meowsync-s2-data API_PORT=32102 HOST=0.0.0.0 \
  DOWNLOAD_TOKEN=spike-dl-token-2026 node server.js &
# 建号+登录+上传 file_ 夹具后得到 songId / ms_session，填进 run-matrix.sh 顶部变量

# 1. macOS
PLATFORM=macos macos-probe/run-matrix.sh

# 2. iOS（先建/boot 模拟器，编译两探针）
xcrun simctl create S2Probe "iPhone 17"; xcrun simctl boot <udid>
xcrun -sdk iphonesimulator swiftc -target arm64-apple-ios17.0-simulator -O \
  macos-probe/probe.swift -o /tmp/s2/probe-ios
xcrun -sdk iphonesimulator swiftc -target arm64-apple-ios17.0-simulator -O \
  macos-probe/resource-probe.swift -o /tmp/s2/resource-probe-ios
SIM=<udid> PLATFORM=ios macos-probe/run-matrix.sh
```

注意 `run-matrix.sh` 里的 ms_session/file_ id/模拟器 UDID 是本实例一次性凭据，
换实例要重取（报告 §夹具 有全套命令）。
