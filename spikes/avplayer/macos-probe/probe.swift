// meowsync iOS Phase 0 Spike S2 — AVPlayer 取流探针（macOS / iOS 同源代码）
// 用法: probe <name> <url> [-H K=V]... [--seek SEC|--seek-frac F] [--timeout S] [--play-for S]
// 输出: [RESULT] 单行 JSON 风格结果 + [ERR] 细节（errorLog 含 HTTP status 与最终 URI）
// 平台无关：只用 AVFoundation + Foundation，同一文件可在 macOS 直跑或编译进 iOS 目标。

import AVFoundation
import Foundation

struct Cfg {
    var name = ""
    var url = ""
    var headers: [String: String] = [:]
    var seekTarget: Double? = nil
    var seekFrac: Double = 0.6
    var timeout: Double = 45
    var playFor: Double = 1.5
}

func parseArgs() -> Cfg {
    var c = Cfg()
    var it = CommandLine.arguments.dropFirst().makeIterator()
    c.name = it.next() ?? "unnamed"
    c.url = it.next() ?? ""
    while let a = it.next() {
        switch a {
        case "-H":
            if let kv = it.next(), let i = kv.firstIndex(of: "=") {
                c.headers[String(kv[kv.startIndex..<i])] = String(kv[kv.index(after: i)...])
            }
        case "--seek": c.seekTarget = Double(it.next() ?? "")
        case "--seek-frac": c.seekFrac = Double(it.next() ?? "") ?? 0.6
        case "--timeout": c.timeout = Double(it.next() ?? "") ?? 45
        case "--play-for": c.playFor = Double(it.next() ?? "") ?? 1.5
        default: break
        }
    }
    return c
}

func errInfo(_ item: AVPlayerItem, _ player: AVPlayer) -> String {
    var parts: [String] = []
    if let e = item.error as NSError? {
        parts.append("itemError=\(e.domain)#\(e.code) \(e.localizedDescription)")
    }
    if let e = player.error as NSError? {
        parts.append("playerError=\(e.domain)#\(e.code) \(e.localizedDescription)")
    }
    if let log = item.errorLog(), let ev = log.events.last {
        parts.append("logEvent{uri=\(ev.uri ?? "?") httpStatus=\(ev.errorStatusCode) domain=\(ev.errorDomain) comment=\(ev.errorComment ?? "")}")
    }
    return parts.isEmpty ? "none" : parts.joined(separator: " | ")
}

func pump(_ seconds: Double) {
    RunLoop.current.run(until: Date().addingTimeInterval(seconds))
}

let cfg = parseArgs()
guard let url = URL(string: cfg.url), !cfg.url.isEmpty else {
    print("[RESULT] {\"name\":\"\(cfg.name)\",\"ok\":false,\"stage\":\"args\"}")
    exit(2)
}

var options: [String: Any]? = nil
if !cfg.headers.isEmpty {
    options = ["AVURLAssetHTTPHeaderFieldsKey": cfg.headers]
}

let asset = AVURLAsset(url: url, options: options)
let item = AVPlayerItem(asset: asset)
let player = AVPlayer(playerItem: item)
player.automaticallyWaitsToMinimizeStalling = false

let deadline = Date().addingTimeInterval(cfg.timeout)
var timedOut = false

// Phase 1: 等 readyToPlay / failed
while item.status == .unknown {
    if Date() > deadline { timedOut = true; break }
    pump(0.05)
}

if item.status == .failed || timedOut {
    print("[RESULT] {\"name\":\"\(cfg.name)\",\"ok\":false,\"stage\":\"load\",\"status\":\"\(item.status == .failed ? "failed" : "timeout")\",\"err\":\"\(errInfo(item, player).replacingOccurrences(of: "\"", with: "'"))\"}")
    exit(1)
}

let dur = item.duration
let durSec = dur.isNumeric ? dur.seconds : -1
let loadedSec = item.loadedTimeRanges.first?.timeRangeValue.duration.seconds ?? 0

// Phase 2: 播放确认（currentTime 前进到 playFor）
player.play()
var playedTo = 0.0
let playDeadline = Date().addingTimeInterval(cfg.timeout)
while Date() < playDeadline {
    pump(0.1)
    playedTo = player.currentTime().seconds
    if playedTo >= cfg.playFor { break }
    if item.status == .failed { break }
}
let canPlay = playedTo >= min(cfg.playFor, durSec > 0 ? durSec : cfg.playFor)

// Phase 3: seek 验证
var seekOK = false
var seekTarget = 0.0
var afterSeek = 0.0
var postSeekAdvance = 0.0
if canPlay && durSec > 3 {
    seekTarget = cfg.seekTarget ?? durSec * cfg.seekFrac
    seekTarget = min(max(0.0, seekTarget), max(0.0, durSec - 1.0))
    var done = false
    player.seek(to: CMTime(seconds: seekTarget, preferredTimescale: 600),
                toleranceBefore: .zero, toleranceAfter: .zero) { ok in
        seekOK = ok; done = true
    }
    let sd = Date().addingTimeInterval(20)
    while !done && Date() < sd { pump(0.05) }
    afterSeek = player.currentTime().seconds
    // seek 后继续播放 1.5s 确认流仍在走
    let t0 = player.currentTime().seconds
    pump(1.5)
    postSeekAdvance = player.currentTime().seconds - t0
}

let seekAccurate = seekOK && abs(afterSeek - seekTarget) < 1.0
let ok = canPlay && (durSec <= 3 || (seekAccurate && postSeekAdvance > 0.3))

print("[RESULT] {\"name\":\"\(cfg.name)\",\"ok\":\(ok),\"status\":\"\(String(describing: item.status))\",\"duration\":\(String(format: "%.2f", durSec)),\"playedTo\":\(String(format: "%.2f", playedTo)),\"loadedSec\":\(String(format: "%.1f", loadedSec)),\"seekTo\":\(String(format: "%.2f", seekTarget)),\"seekOK\":\(seekOK),\"afterSeek\":\(String(format: "%.2f", afterSeek)),\"postSeekAdvance\":\(String(format: "%.2f", postSeekAdvance))}")
exit(ok ? 0 : 1)
