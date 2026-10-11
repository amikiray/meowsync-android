// meowsync iOS Phase 0 Spike S2 — ④ AVAssetResourceLoaderDelegate 最小可行实现
// 自定义 scheme msstream:// 截获 loadingRequest → 改写 http(s):// 真 URL +
// 注入凭据头(Cookie / x-download-token) → URLSession Range 拉流喂回 dataRequest。
// 用法: resource-probe <name> <msstream-url> [-H K=V]... [--seek-frac F] [--timeout S]
// 例: msstream://127.0.0.1:32102/downloads/songs/<id>/file?playlistId=local_uploads&kind=audio
// 输出同 probe.swift —— [RESULT] 单行。

import AVFoundation
import Foundation
#if canImport(UniformTypeIdentifiers)
import UniformTypeIdentifiers
#endif

// MARK: - 参数

struct Cfg {
    var name = ""
    var url = ""
    var headers: [String: String] = [:]
    var seekFrac = 0.6
    var timeout = 60.0
    var playFor = 1.5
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
        case "--seek-frac": c.seekFrac = Double(it.next() ?? "") ?? 0.6
        case "--timeout": c.timeout = Double(it.next() ?? "") ?? 60
        case "--play-for": c.playFor = Double(it.next() ?? "") ?? 1.5
        default: break
        }
    }
    return c
}

func pump(_ s: Double) { RunLoop.current.run(until: Date().addingTimeInterval(s)) }

func errInfo(_ item: AVPlayerItem, _ player: AVPlayer) -> String {
    var parts: [String] = []
    if let e = item.error as NSError? {
        parts.append("itemError=\(e.domain)#\(e.code) \(e.localizedDescription)")
    }
    if let log = item.errorLog(), let ev = log.events.last {
        parts.append("logEvent{uri=\(ev.uri ?? "?") httpStatus=\(ev.errorStatusCode) domain=\(ev.errorDomain) comment=\(ev.errorComment ?? "")}")
    }
    return parts.isEmpty ? "none" : parts.joined(separator: " | ")
}

// MARK: - 凭据提供方（真实实现里接 CookieStore / token store）

struct CredProvider {
    let headers: [String: String]
    func headersFor(_ url: URL) -> [String: String] { headers }
}

// MARK: - AVAssetResourceLoaderDelegate 最小实现
// 每个 loadingRequest 起一个 URLSession dataTask，按 dataRequest 的
// requestedOffset/requestedLength 换算 Range 头；响应头回来即填
// contentInformation；数据流式喂回；didCancel 清任务。

final class MSResourceLoader: NSObject, AVAssetResourceLoaderDelegate, URLSessionDataDelegate {
    let creds: CredProvider
    let rewriteScheme = "msstream"
    lazy var session = URLSession(configuration: .default, delegate: self, delegateQueue: nil)
    private var tasks: [Int: AVAssetResourceLoadingRequest] = [:]   // taskIdentifier -> loadingRequest
    private var taskReqs: [Int: AVAssetResourceLoadingDataRequest] = [:]
    private var rawTasks: [Int: URLSessionTask] = [:]               // taskIdentifier -> task（didCancel 反查用）
    private let stateLock = NSLock()

    init(creds: CredProvider) { self.creds = creds }

    func realURL(_ u: URL) -> URL? {
        var comp = URLComponents(url: u, resolvingAgainstBaseURL: false)
        comp?.scheme = "http"   // 部署 https 时按配置改写；spike 本地 http
        return comp?.url
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader,
                        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        guard let u = loadingRequest.request.url, u.scheme == rewriteScheme,
              let real = realURL(u) else {
            loadingRequest.finishLoading(with: NSError(domain: "msstream", code: -2))
            return true
        }
        var req = URLRequest(url: real)
        for (k, v) in creds.headersFor(real) { req.setValue(v, forHTTPHeaderField: k) }
        // dataRequest 描述本段要的字节窗 → 直转 Range 头（server 206 语义已证）
        if let dr = loadingRequest.dataRequest {
            let end = dr.requestsAllDataToEndOfResource ? "" : "\(dr.requestedOffset + Int64(dr.requestedLength) - 1)"
            req.setValue("bytes=\(dr.requestedOffset)-\(end)", forHTTPHeaderField: "Range")
        }
        let task = session.dataTask(with: req)
        stateLock.lock()
        tasks[task.taskIdentifier] = loadingRequest
        taskReqs[task.taskIdentifier] = loadingRequest.dataRequest
        rawTasks[task.taskIdentifier] = task
        stateLock.unlock()
        task.resume()
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader,
                        didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        stateLock.lock()
        let hit = tasks.first(where: { $0.value == loadingRequest })?.key
        var task: URLSessionTask? = nil
        if let k = hit {
            tasks.removeValue(forKey: k); taskReqs.removeValue(forKey: k)
            task = rawTasks.removeValue(forKey: k)
        }
        stateLock.unlock()
        task?.cancel()
    }

    // URLSessionDataDelegate：响应头到 → 填 contentInformation + 记 dataRequest
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask,
                    didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        stateLock.lock()
        let lr = tasks[dataTask.taskIdentifier]
        stateLock.unlock()
        guard let http = response as? HTTPURLResponse, let lr else {
            completionHandler(.cancel); return
        }
        if http.statusCode >= 400 {
            lr.finishLoading(with: NSError(domain: "msstream.http", code: http.statusCode,
                                           userInfo: [NSLocalizedDescriptionKey: "upstream \(http.statusCode)"]))
            completionHandler(.cancel)
            cleanup(task: dataTask)
            return
        }
        let info = lr.contentInformationRequest
        info?.isByteRangeAccessSupported =
            (http.value(forHTTPHeaderField: "Accept-Ranges")?.contains("bytes") ?? false)
            || http.statusCode == 206
        // Content-Range: bytes a-b/TOTAL 或 Content-Length
        var total = http.expectedContentLength
        if let cr = http.value(forHTTPHeaderField: "Content-Range"),
           let slash = cr.split(separator: "/").last, let t = Int64(slash) { total = t }
        if total > 0 { info?.contentLength = total }
        let mime = (http.value(forHTTPHeaderField: "Content-Type") ?? "audio/mp4")
            .split(separator: ";").first.map(String.init) ?? "audio/mp4"
        // contentType 是 UTI 字符串（两平台同签名），mime→UTI 转换，缺省兜底 audio/mpeg 族
        info?.contentType = UTType(mimeType: mime)?.identifier
            ?? UTType(mimeType: "audio/mpeg")?.identifier ?? "public.audio"
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        stateLock.lock()
        let dr = taskReqs[dataTask.taskIdentifier]
        stateLock.unlock()
        dr?.respond(with: data)   // 流式喂窗；AVPlayer 内部按窗消费
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        stateLock.lock()
        let lr = tasks[task.taskIdentifier]
        stateLock.unlock()
        if let e = error as NSError?, e.code != NSURLErrorCancelled {
            lr?.finishLoading(with: e)
        } else {
            lr?.finishLoading()
        }
        cleanup(task: task)
    }

    private func cleanup(task: URLSessionTask) {
        stateLock.lock()
        tasks.removeValue(forKey: task.taskIdentifier)
        taskReqs.removeValue(forKey: task.taskIdentifier)
        rawTasks.removeValue(forKey: task.taskIdentifier)
        stateLock.unlock()
    }
}

// MARK: - 播放+seek 实测（同 probe.swift 口径）

let cfg = parseArgs()
guard let url = URL(string: cfg.url), url.scheme == "msstream" else {
    print("[RESULT] {\"name\":\"\(cfg.name)\",\"ok\":false,\"stage\":\"args\",\"err\":\"url must be msstream://\"}")
    exit(2)
}

let loader = MSResourceLoader(creds: CredProvider(headers: cfg.headers))
let asset = AVURLAsset(url: url)
asset.resourceLoader.setDelegate(loader, queue: DispatchQueue(label: "ms.loader"))
let item = AVPlayerItem(asset: asset)
let player = AVPlayer(playerItem: item)
player.automaticallyWaitsToMinimizeStalling = false

let deadline = Date().addingTimeInterval(cfg.timeout)
while item.status == .unknown {
    if Date() > deadline { break }
    pump(0.05)
}

guard item.status == .readyToPlay else {
    print("[RESULT] {\"name\":\"\(cfg.name)\",\"ok\":false,\"stage\":\"load\",\"status\":\"\(item.status == .failed ? "failed" : "timeout")\",\"err\":\"\(errInfo(item, player).replacingOccurrences(of: "\"", with: "'"))\"}")
    exit(1)
}

let dur = item.duration
let durSec = dur.isNumeric ? dur.seconds : -1
player.play()
var playedTo = 0.0
let pd = Date().addingTimeInterval(cfg.timeout)
while Date() < pd {
    pump(0.1)
    playedTo = player.currentTime().seconds
    if playedTo >= cfg.playFor || item.status == .failed { break }
}
let canPlay = playedTo >= min(cfg.playFor, durSec > 0 ? durSec : cfg.playFor)

var seekOK = false, seekTarget = 0.0, afterSeek = 0.0, postSeekAdvance = 0.0
if canPlay && durSec > 3 {
    seekTarget = min(max(0.0, durSec * cfg.seekFrac), max(0.0, durSec - 1.0))
    var done = false
    player.seek(to: CMTime(seconds: seekTarget, preferredTimescale: 600),
                toleranceBefore: .zero, toleranceAfter: .zero) { ok in
        seekOK = ok; done = true
    }
    let sd = Date().addingTimeInterval(20)
    while !done && Date() < sd { pump(0.05) }
    afterSeek = player.currentTime().seconds
    let t0 = player.currentTime().seconds
    pump(1.5)
    postSeekAdvance = player.currentTime().seconds - t0
}

let seekAccurate = seekOK && abs(afterSeek - seekTarget) < 1.0
let ok = canPlay && (durSec <= 3 || (seekAccurate && postSeekAdvance > 0.3))
print("[RESULT] {\"name\":\"\(cfg.name)\",\"ok\":\(ok),\"via\":\"AVAssetResourceLoaderDelegate\",\"duration\":\(String(format: "%.2f", durSec)),\"playedTo\":\(String(format: "%.2f", playedTo)),\"seekTo\":\(String(format: "%.2f", seekTarget)),\"seekOK\":\(seekOK),\"afterSeek\":\(String(format: "%.2f", afterSeek)),\"postSeekAdvance\":\(String(format: "%.2f", postSeekAdvance))}")
exit(ok ? 0 : 1)
