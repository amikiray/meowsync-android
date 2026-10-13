import XCTest

/// G3 屏级取证驱动：onboarding（输服务器地址）→ login（spike/<REDACTED_PASSWORD>）→
/// home → 设置/下载/搜索/历史/tab 逐屏截图。
///
/// 方法学（沿用 S3 先例，实测修正）：
/// - Compose 语义经 CMP a11y 桥落到 iOS a11y 树：
///   - Role.Button → app.buttons，但 label 为「contentDescription, 内部文本」
///     拼接（如 "连接并保存, 连接并保存"）——匹配一律 BEGINSWITH 前缀；
///   - PixelTextField（BasicTextField）→ app.textViews，label = 当前文本/
///     placeholder；mergeDescendants 容器（label+提示并入）落 otherElements；
///   - 密码框（PasswordVisualTransformation）→ 实测分型见 dump。
/// - 文本注入用 typeText（拉丁字符直达，URL/凭据全 ASCII 无需 IME）；
/// - 每步 XCUIScreen 截图存 XCTAttachment，xcresulttool export 归档。
final class iosAppUITests: XCTestCase {

    private let serverURL = "<LAN_HOST>:<PORT>"
    private let user = "spike"
    private let pass = "<REDACTED_PASSWORD>"

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    /// 打印 a11y 树各型元素的 label 清单（定位依据留档）
    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }  // a11y 树可缩：count 快照后行被移除
                NSLog("G3TREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: e.frame), e.isHittable ? 1 : 0)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.cells, "cell")
        list(app.otherElements, "other")
    }

    /// label 前缀匹配的按钮（PixelButton 在 iOS 的 a11y label 为 "x, x" 双拼）
    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

    /// 第 index 个可输入元素：优先 textViews（CMP BasicTextField 落点），
    /// 其次 textFields/secureTextFields
    @MainActor
    private func inputAt(_ app: XCUIApplication, _ index: Int) -> XCUIElement {
        let tv = app.textViews.element(boundBy: index)
        if tv.exists { return tv }
        let tf = app.textFields.element(boundBy: index)
        if tf.exists { return tf }
        return app.secureTextFields.element(boundBy: index)
    }

    @MainActor
    private func typeInto(_ app: XCUIApplication, _ el: XCUIElement, _ text: String) {
        XCTAssertTrue(el.exists, "input element missing")
        el.tap()
        usleep(500_000)
        app.typeText(text)
        usleep(300_000)
    }

    @MainActor
    private func dismissKeyboard(_ app: XCUIApplication) {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.18)).tap()
        usleep(500_000)
    }

    @MainActor
    func testAG3Chain() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        shot("g3-10-boot")
        dump(app, tag: "boot")

        // —— onboarding（仅未配置 serverUrl 时出现；已配置冷启直落 login）
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            shot("g3-11-server-typed")
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)  // ping + authStatus + navigate
            shot("g3-12-after-connect")
            dump(app, tag: "afterConnect")
        }

        // —— login：用户名/密码 → 登录（本实例 setupRequired=false → 双框；
        //   密码框在 iOS a11y 树落 textViews 而非 secureTextFields——按序索引；
        //   若会话仍有效直落 Home 则跳过登录步）
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            typeInto(app, inputAt(app, 0), user)
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            typeInto(app, pwd, pass)
            shot("g3-13-login-filled")
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
        }
        shot("g3-14-after-login")
        dump(app, tag: "afterLogin")
    }

    /// 已登录态后续屏：settings / downloads / search / history / archives tab。
    /// 依赖 testA 落盘的 serverUrl+session（NSUserDefaults 跨启动持久）。
    @MainActor
    func testBG3Screens() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)  // 探针期 + 起步路由（authStatus → home）
        shot("g3-20-home")
        dump(app, tag: "home")

        // 顶栏「设置」ghost 图标
        let settings = btn(app, "设置")
        if settings.exists {
            settings.tap()
            sleep(2)
            shot("g3-21-settings")
            dump(app, tag: "settings")
            btn(app, "返回").tap()
            sleep(1)
        } else {
            NSLog("G3TREE settings button missing")
        }

        // quick action「下载」
        let dl = btn(app, "下载")
        if dl.exists {
            dl.tap(); sleep(2)
            shot("g3-22-downloads")
            btn(app, "返回").tap(); sleep(1)
        }

        // quick action「搜索」
        let search = btn(app, "搜索")
        if search.exists {
            search.tap(); sleep(2)
            shot("g3-23-search")
            dump(app, tag: "search")
            btn(app, "返回").tap(); sleep(1)
        }

        // quick action「历史」
        let his = btn(app, "历史")
        if his.exists {
            his.tap(); sleep(2)
            shot("g3-24-history")
            btn(app, "返回").tap(); sleep(1)
        }

        // 底 tab 切换：服务端歌单
        let archives = btn(app, "服务端歌单")
        if archives.exists {
            archives.tap(); sleep(2)
            shot("g3-25-archives-tab")
            btn(app, "歌单库").tap(); sleep(1)
        }
        shot("g3-26-home-final")
    }

    /// G3 播放链取证：搜索 → 单曲行点播 → MiniPlayer → player → queue。
    /// 依赖 testA 落盘会话；服务端 /cloudsearch 实代理上游网易。
    @MainActor
    func testCG3Playback() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        btn(app, "搜索").tap()
        sleep(2)
        shot("g3-30-search-open")

        typeInto(app, inputAt(app, 0), "陶喆")
        sleep(2)  // suggest 防抖出「搜索「陶喆」」引导行
        let go = btn(app, "搜索「陶喆」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(4)  // cloudsearch 实请求
        shot("g3-31-search-results")
        dump(app, tag: "results")

        // 首条单曲行：行本身是 button（label=歌名/艺人拼接），排掉导航/更多/分段件
        let skipLabels = ["返回", "更多", "单曲", "歌单", "清空"]
        var tapped = false
        for i in 0..<min(app.buttons.count, 30) {
            let b = app.buttons.element(boundBy: i)
            let l = b.label
            if b.isHittable && !skipLabels.contains(where: { l.hasPrefix($0) }) {
                NSLog("G3TREE tapping row button label=%@", l)
                b.tap()
                tapped = true
                break
            }
        }
        if !tapped { NSLog("G3TREE no song row button found") }
        sleep(5)  // 播链 resolve + AVPlayer 起播/失败落定
        dismissKeyboard(app)
        shot("g3-32-after-play-tap")

        // 回 home 看 MiniPlayer（行上 click 本就地播不换页）
        btn(app, "返回").tap()
        sleep(2)
        shot("g3-33-home-miniplayer")
        dump(app, tag: "homeMini")

        // MiniPlayer 展开：播/停钮存在即槽在屏；点封面/标题区（槽体上方居中）
        if btn(app, "下一首").exists || btn(app, "暂停").exists || btn(app, "播放").exists {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.90)).tap()
            sleep(2)
            shot("g3-34-player")
            dump(app, tag: "player")
            let q = btn(app, "播放队列")
            if q.exists {
                q.tap(); sleep(2)
                shot("g3-35-queue")
                dump(app, tag: "queue")
            }
        } else {
            NSLog("G3TREE miniplayer absent — playback likely failed upstream")
        }
    }

    // ── G4：下载整链 + 杀进程 .part 续传 + 离线播放 ─────────────

    /// onboarding/login 两态兜底（G3 链路原样）：装后首启 onboarding，
    /// 已配服务器但无会话 → login，session 有效 → 直落 home 全跳。
    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)  // ping + authStatus + navigate
        }
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            typeInto(app, inputAt(app, 0), user)
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            typeInto(app, pwd, pass)
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
        }
    }

    /// 搜索结果首条单曲行（跳过 返回/更多/分段 等非行按钮；MiniPlayer
    /// 曲名行常驻屏底 y>700——跨屏存在且亦带「曲名, 艺人」label，须按 frame 排除）
    @MainActor
    private func firstSongRow(_ app: XCUIApplication) -> XCUIElement? {
        let skipLabels = ["返回", "更多", "单曲", "歌单", "清空", "搜索"]
        for i in 0..<min(app.buttons.count, 30) {
            let b = app.buttons.element(boundBy: i)
            let l = b.label
            if b.isHittable && b.frame.minY < 700
                && !skipLabels.contains(where: { l.hasPrefix($0) }) {
                NSLog("G4TREE song row[%d] label=%@", i, l)
                return b
            }
        }
        return nil
    }

    /// 第 index 个行尾「更多」→ 菜单「下载」。菜单项落型不定
    /// （button/cell/other 皆可能），用 descendants(.any) 宽匹配。
    @MainActor
    @discardableResult
    private func enqueueRowAt(_ app: XCUIApplication, _ index: Int) -> Bool {
        let more = app.buttons
            .matching(NSPredicate(format: "label BEGINSWITH '更多'"))
            .element(boundBy: index)
        guard more.exists, more.isHittable else { return false }
        more.tap()
        usleep(450_000)
        let item = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label BEGINSWITH '下载'"))
            .firstMatch
        if item.exists && item.isHittable {
            item.tap()
            usleep(300_000)
            return true
        }
        NSLog("G4TREE row %d menu item 下载 missing — dump menu tree", index)
        dump(app, tag: "menuOpen\(index)")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.18)).tap()
        usleep(300_000)
        return false
    }

    /// home → 快捷入口「下载」→ 下载管理屏
    @MainActor
    private func openDownloads(_ app: XCUIApplication) {
        let dl = btn(app, "下载")
        if dl.exists {
            dl.tap()
            sleep(2)
        } else {
            NSLog("G4TREE quick action 下载 missing")
        }
    }

    /// 下载屏 COMPLETED 行 → 播放确认框。COMPLETED 徽标为无文案 Check 图标，
    /// 行合并 label = 「曲名, 艺人, 大小」——以体量尾缀（" 26.2 MB"/" 0 B"）
    /// 圈行，再排掉状态词/控件词得可点击完成行。
    @MainActor
    private func playFirstCompletedRow(_ app: XCUIApplication) -> Bool {
        let rows = app.buttons.matching(NSPredicate(format:
            "label CONTAINS ' MB' OR label CONTAINS ' KB' OR label CONTAINS ' GB'"
            + " OR label CONTAINS ' B'"))
        let bad = ["排队中", "下载中", "已暂停", "失败", "返回", "删除",
                   "取消", "播放", "下载", "全部", "设置", "搜索", "历史"]
        NSLog("G4TREE size-rows=%d", rows.count)
        var target: XCUIElement? = nil
        for i in 0..<min(rows.count, 12) {
            let e = rows.element(boundBy: i)
            if !e.exists { break }
            let l = e.label
            NSLog("G4TREE   cand[%d]=%@ hittable=%d", i, l, e.isHittable ? 1 : 0)
            if target == nil && e.isHittable
                && !bad.contains(where: { l.contains($0) }) {
                target = e
            }
        }
        guard let row = target else {
            NSLog("G4TREE no completed row candidate")
            return false
        }
        NSLog("G4TREE tap completed row=%@", row.label)
        row.tap()
        sleep(1)
        // PixelDialog 确认钮 PixelButton → label「播放, 播放」双拼；
        // MiniPlayer 的「播放」icon 钮单拼——精确匹配先，防误触 transport 键
        var play = app.buttons
            .matching(NSPredicate(format: "label == '播放, 播放'")).firstMatch
        if !play.exists {
            play = app.buttons
                .matching(NSPredicate(format: "label BEGINSWITH '播放,'")).firstMatch
        }
        if !play.exists {
            play = app.buttons
                .matching(NSPredicate(format: "label BEGINSWITH '播放'")).firstMatch
        }
        if play.exists {
            play.tap()
            return true
        }
        NSLog("G4TREE play-confirm button missing")
        return false
    }

    /// 在屏「下载中/排队中」徽标计数（StateTag 文本经行合并入 label）
    @MainActor
    private func inflightCount(_ app: XCUIApplication) -> Int {
        app.descendants(matching: .any)
            .matching(NSPredicate(
                format: "label CONTAINS '下载中' OR label CONTAINS '排队中'"))
            .count
    }

    /// G4-D：下载整链——登录 → 搜索 → 播首曲（建队列快照供离线段用）→
    /// 行菜单逐曲入队 → 下载屏看在飞进度 → 原地等宿主侧 `simctl terminate`
    /// （宿主轮询 .tmp/*.part 落盘后杀；超时自 terminate 兜底定格状态）。
    @MainActor
    func testDG4Enqueue() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        shot("g4-00-boot")
        ensureLoggedIn(app)
        shot("g4-01-home")

        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), "陶喆")
        sleep(2)  // suggest 防抖
        let go = btn(app, "搜索「陶喆」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)  // cloudsearch 实请求
        shot("g4-02-results")
        dump(app, tag: "g4results")

        // 播首行——队列快照 = 全结果集（离线段负样本）；当前曲随后入队下载
        firstSongRow(app)?.tap()
        sleep(3)
        shot("g4-03-playing")

        var enqueued = 0
        for i in 0..<8 {
            if enqueueRowAt(app, i) { enqueued += 1 }
        }
        NSLog("G4TREE enqueued=%d", enqueued)
        shot("g4-04-enqueued")

        // 下载屏看在飞进度（行：曲名+状态徽标+进度条+大小）
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        shot("g4-05-downloads-inflight")
        dump(app, tag: "g4downloads")
        sleep(2)
        shot("g4-06-downloads-inflight2")

        // 等宿主杀进程（宿主轮询容器 .tmp/*.part 定稿后 terminate）；
        // 150s 兜底：宿主未杀则自 terminate 定格（RUNNING 残留 + .part）
        var waited = 0
        while waited < 150 {
            if app.state == .notRunning { break }
            sleep(1)
            waited += 1
        }
        NSLog("G4TREE wait-kill done waited=%ds state=%ld", waited, app.state.rawValue)
        if app.state != .notRunning {
            app.terminate()
            sleep(1)
        }
    }

    /// G4-E：杀后冷启续传——RUNNING→QUEUED 恢复 → .part Range 续传 →
    /// COMPLETED 落行 → 行点击播放（file:// 命中）。前置：testD 已被杀。
    @MainActor
    func testEG4Resume() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(8)
        shot("g4-10-relaunch")
        dump(app, tag: "relaunch")

        openDownloads(app)
        shot("g4-11-resume-progress")
        dump(app, tag: "resumeProgress")

        // 在飞徽标全灭 = 全收口（COMPLETED/FAILED 均落行——失败另记）
        var lastShot = -1
        for i in 0..<90 {
            if i > 4 && inflightCount(app) == 0 { break }
            if i - lastShot >= 10 {
                shot("g4-12-resume-\(i)s")
                lastShot = i
            }
            sleep(1)
        }
        shot("g4-13-settled")
        dump(app, tag: "settled")

        // COMPLETED 行 → 播放 → MiniPlayer 出槽（在线态 file:// 亦可证命中）
        if playFirstCompletedRow(app) {
            sleep(4)
            shot("g4-14-played-from-downloads")
            dump(app, tag: "afterPlay")
        }
    }

    /// G4-F：离线播放整链——宿主已停 meowsync 测试服：
    /// banner（服务器不可达）→ 已下载曲 file:// 播放成 → 未下载曲点播报错。
    @MainActor
    func testFG4OfflinePlayback() throws {
        let app = XCUIApplication()
        app.launch()
        // 冷启 authStatus 秒败 → home；banner 待看门狗首探落定（≤20s）
        var bannerUp = false
        for i in 0..<24 {
            if app.staticTexts["网络已断开——展示本地缓存内容"].exists
                || app.descendants(matching: .any)
                    .matching(NSPredicate(format: "label == '离线'")).count > 0 {
                bannerUp = true
                break
            }
            if i == 10 { shot("g4-20-offline-waiting") }
            sleep(1)
        }
        NSLog("G4TREE banner=%d", bannerUp ? 1 : 0)
        shot("g4-21-offline-banner")
        dump(app, tag: "offlineHome")

        // 未下载曲点播先行——必须在 playDownloaded（单曲队列）之前执行。
        // 「播放队列」钮只在 player 屏——先经 MiniPlayer 曲名行展开
        //（底部 y≈735 的「曲名, 艺人」行，区别于底 tab/控件钮）。
        var playerOpened = false
        for _ in 0..<10 where !playerOpened {
            for i in 0..<min(app.buttons.count, 30) {
                let b = app.buttons.element(boundBy: i)
                if !b.exists || !b.isHittable { continue }
                let f = b.frame
                // MiniPlayer 曲名行：屏底槽带（y∈700..780），label「曲名, 艺人」
                if f.minY > 700 && f.minY < 780 && b.label.contains(", ") {
                    NSLog("G4TREE miniplayer row[%d]=%@", i, b.label)
                    b.tap()
                    sleep(2)
                    playerOpened = true
                    break
                }
            }
            if !playerOpened { sleep(1) }  // 播控态恢复晚于 banner
        }
        if !playerOpened { NSLog("G4TREE miniplayer row missing") }

        if btn(app, "播放队列").exists {
            btn(app, "播放队列").tap()
            sleep(2)
            shot("g4-26-offline-queue")
            // 队列=搜索结果快照，前 8 行即已下载集——先上滑 reveal 后续未下载行
            app.swipeUp()
            sleep(1)
            dump(app, tag: "offlineQueue")
            // 队列行 label 含时长「M:SS」——以此圈行天然排掉半渲染的当前行
            //（「正在播放」区行 label 只剩艺人）；再按已下载曲名剔除得未下载行
            let skip = ["返回", "清空", "正在播放", "更多", "移除", "播放队列",
                        "暂停", "播放", "上一首", "下一首", "滚动"]
            let downloaded = ["普通朋友", "爱我还是他", "Melody", "蝴蝶",
                              "今天你要嫁给我", "天天", "小镇姑娘", "讨厌红楼梦"]
            let rows = app.buttons.matching(NSPredicate(
                format: "label MATCHES %@", ".*[0-9]:[0-9]{2}.*"))
            for i in 0..<min(rows.count, 40) {
                let b = rows.element(boundBy: i)
                if !b.exists || !b.isHittable { continue }
                let l = b.label
                if skip.contains(where: { l.hasPrefix($0) }) { continue }
                if downloaded.contains(where: { l.contains($0) }) { continue }
                NSLog("G4TREE tap queue row[%d] label=%@", i, l)
                b.tap()
                break
            }
            sleep(4)
            shot("g4-27-offline-play-fail")
            dump(app, tag: "offlineFail")
            // 错误带「播放失败：…」与行徽标「失败：…」落 NSLog 取证
            let errs = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label CONTAINS '失败'"))
            NSLog("G4TREE fail-labels=%d", errs.count)
            for i in 0..<min(errs.count, 8) {
                NSLog("G4TREE   fail[%d]=%@", i, errs.element(boundBy: i).label)
            }
            btn(app, "返回").tap()   // 队列 sheet → player
            sleep(1)
            let back2 = btn(app, "返回")
            if back2.exists {        // player → home；无此钮则下滑收起
                back2.tap()
            } else {
                app.swipeDown()
            }
            sleep(1)
        } else {
            NSLog("G4TREE queue button missing — skip fail-case")
        }

        openDownloads(app)
        shot("g4-22-offline-downloads")

        // 已下载行 → file:// 播放（不需网络）
        if playFirstCompletedRow(app) {
            sleep(4)
            shot("g4-23-offline-playing")
            dump(app, tag: "offlinePlay")
            // MiniPlayer → 全屏 player：进度实走 = file:// 真播
            if btn(app, "下一首").exists || btn(app, "暂停").exists
                || btn(app, "播放").exists {
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.90)).tap()
                sleep(2)
                shot("g4-24-offline-player")
                sleep(3)
                shot("g4-25-offline-player-later")  // 进度推进对照帧
            }
        }

        // 回 home 收束：banner 应仍在
        let back = btn(app, "返回")
        if back.exists { back.tap(); sleep(1) }
        shot("g4-28-offline-final")
    }

    /// G4-H：在线重建多行队列快照——playDownloaded 的单曲队列会覆盖搜索结果
    /// 快照，离线 fail-case 需要未下载行；跑本测后再停服跑 testF。
    @MainActor
    func testHG4RebuildQueue() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), "陶喆")
        sleep(2)
        let go = btn(app, "搜索「陶喆」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)
        firstSongRow(app)?.tap()   // 播首行 → 队列=全结果集（含未下载曲）
        sleep(4)
        shot("g4-40-queue-rebuilt")
        dump(app, tag: "queueRebuilt")
        app.terminate()
    }
}
