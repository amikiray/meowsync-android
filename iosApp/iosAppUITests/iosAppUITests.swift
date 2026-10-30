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

        // 底 tab 切换：已下载
        let archives = btn(app, "已下载")
        if archives.exists {
            archives.tap(); sleep(2)
            shot("g3-25-archives-tab")
            btn(app, "我的歌单").tap(); sleep(1)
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

/// S5 远端合并（14 提交）烟测驱动：新功能面实跑取证。
/// 截图命名 s5-NN-*，NSLog 前缀 S5TREE。
/// 矩阵映射见 docs/IOS-SMOKE-EVIDENCE.md。
final class iosAppS5Tests: XCTestCase {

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

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                NSLog("S5TREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: e.frame), e.isHittable ? 1 : 0)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.sliders, "slider")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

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

    /// onboarding/login 两态兜底（与 G3/G4 同口径）
    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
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

    /// home 底 tab（新名「我的歌单」/「已下载」）探测与切换
    @MainActor
    @discardableResult
    private func gotoArchivesTab(_ app: XCUIApplication) -> Bool {
        let t = btn(app, "已下载")
        guard t.exists else { NSLog("S5TREE tab 已下载 missing"); return false }
        t.tap()
        sleep(2)
        return true
    }

    /// home → 快捷入口「下载」
    @MainActor
    private func openDownloads(_ app: XCUIApplication) {
        let dl = btn(app, "下载")
        if dl.exists { dl.tap(); sleep(2) } else { NSLog("S5TREE 下载 quick missing") }
    }

    /// 搜索结果首条单曲行（排除屏底 MiniPlayer 行 y>700）
    @MainActor
    private func firstSongRow(_ app: XCUIApplication) -> XCUIElement? {
        let skip = ["返回", "更多", "单曲", "歌单", "清空", "搜索"]
        for i in 0..<min(app.buttons.count, 30) {
            let b = app.buttons.element(boundBy: i)
            let l = b.label
            if b.isHittable && b.frame.minY < 700
                && !skip.contains(where: { l.hasPrefix($0) }) {
                NSLog("S5TREE song row[%d]=%@", i, l)
                return b
            }
        }
        return nil
    }

    /// MiniPlayer 是否在场（运输键任一命中）；并返回曲名行供展开
    @MainActor
    private func miniplayerRow(_ app: XCUIApplication) -> XCUIElement? {
        for i in 0..<min(app.buttons.count, 40) {
            let b = app.buttons.element(boundBy: i)
            if !b.exists || !b.isHittable { continue }
            let f = b.frame
            if f.minY > 640 && f.minY < 780 && b.label.contains(", ")
                && !b.label.hasPrefix("下一首") && !b.label.hasPrefix("暂停")
                && !b.label.hasPrefix("播放") {
                return b
            }
        }
        return nil
    }

    /// 进入全屏 player（MiniPlayer 曲名行点击展开）；返回是否已在 player
    @MainActor
    @discardableResult
    private func openPlayer(_ app: XCUIApplication) -> Bool {
        if btn(app, "播放队列").exists { return true }
        if let row = miniplayerRow(app) {
            row.tap()
            sleep(2)
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.90)).tap()
            sleep(2)
        }
        return btn(app, "播放队列").exists || btn(app, "歌词").exists
    }

    // ── S5-01：B1 冷启链 + A1 自适应 chrome ──────────────
    /// 装后首启（宿主前置 uninstall）：onboarding → login → home；
    /// Compact 底 tab「我的歌单/已下载」双钮取证；quick action「下载·N/历史」。
    @MainActor
    func testS5_01BootChain() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        shot("s5-01-boot")
        dump(app, tag: "s5boot")

        let onboarding = btn(app, "连接并保存").exists
        NSLog("S5TREE onboarding=%d", onboarding ? 1 : 0)
        if onboarding {
            shot("s5-02-onboarding")
            typeInto(app, inputAt(app, 0), serverURL)
            shot("s5-03-server-typed")
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
            shot("s5-04-after-connect")
        }
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            shot("s5-05-login")
            typeInto(app, inputAt(app, 0), user)
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            typeInto(app, pwd, pass)
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
        }
        shot("s5-06-home")
        dump(app, tag: "s5home")

        // A1：Compact 底栏双 tab 断言（a11y label = contentDescription 前缀）
        let libTab = btn(app, "我的歌单")
        let arcTab = btn(app, "已下载")
        NSLog("S5TREE tab lib=%d y=%.0f | arc=%d y=%.0f",
              libTab.exists ? 1 : 0, libTab.exists ? Double(libTab.frame.minY) : -1,
              arcTab.exists ? 1 : 0, arcTab.exists ? Double(arcTab.frame.minY) : -1)
        XCTAssertTrue(libTab.exists, "A1: 底 tab「我的歌单」缺失")
        XCTAssertTrue(arcTab.exists, "A1: 底 tab「已下载」缺失")
        // Compact 形态：tab 贴屏底（iPhone17 高 874pt，tab 条 y≈800+）
        if libTab.exists { XCTAssertTrue(libTab.frame.minY > 700, "A1: tab 未贴屏底") }
    }

    // ── S5-02：A2 出处徽标 + A6 下拉刷新/删除确认 ─────────
    /// 已下载 tab：行徽标（上传资产/网易云导入）入 a11y label → 截图；
    /// 下拉手势触发 PullToRefreshBox；行尾 ⋮ → 删除歌单 → PixelDialog
    /// 文案断言（非镜像行=「云端歌单及服务器上对应的已下载文件」）→ 取消。
    @MainActor
    func testS5_02ArchivesProvenance() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        XCTAssertTrue(gotoArchivesTab(app), "已下载 tab 缺失")
        sleep(2)
        shot("s5-10-archives")
        dump(app, tag: "archives")

        // A2：徽标文本已合并进行 label（StateTag 同款）——staticTexts 宽查
        let tags = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS '上传资产' OR label CONTAINS '网易云导入'"
                + " OR label CONTAINS '镜像' OR label CONTAINS '默认'"))
        NSLog("S5TREE provenance-tags=%d", tags.count)
        for i in 0..<min(tags.count, 10) {
            NSLog("S5TREE   tag[%d]=%@", i, tags.element(boundBy: i).label)
        }
        shot("s5-11-provenance-tags")

        // A6：PullToRefreshBox——列表顶缘下拉
        let listTop = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.42))
        let listBottom = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.75))
        listTop.press(forDuration: 0.05, thenDragTo: listBottom)
        usleep(600_000)
        shot("s5-12-pull-refresh-mid")
        sleep(2)
        shot("s5-13-after-refresh")

        // A6：行尾 ⋮（label「更多」）→ 菜单「删除歌单」→ PixelDialog 文案
        // 非镜像行（网易云导入 id=2 或默认行）正文 = 「云端歌单及服务器上对应的已下载文件」
        let mores = app.buttons.matching(NSPredicate(format: "label BEGINSWITH '更多'"))
        NSLog("S5TREE archives-row-mores=%d", mores.count)
        var dialogSeen = false
        for i in 0..<min(mores.count, 6) {
            let m = mores.element(boundBy: i)
            if !m.exists || !m.isHittable { continue }
            m.tap()
            usleep(500_000)
            let del = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label BEGINSWITH '删除歌单'")).firstMatch
            if !(del.exists && del.isHittable) {
                // uploads 伪单无删除项——menu 收起换下一行
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3)).tap()
                usleep(400_000)
                continue
            }
            shot("s5-14-row-menu")
            del.tap()
            sleep(1)
            shot("s5-15-delete-dialog")
            let txtMirror = app.staticTexts
                .matching(NSPredicate(format: "label CONTAINS '镜像及其已下载文件'"))
            let txtCloud = app.staticTexts
                .matching(NSPredicate(format: "label CONTAINS '云端歌单及服务器上对应的已下载文件'"))
            NSLog("S5TREE delete-dialog mirror=%d cloud=%d",
                  txtMirror.count, txtCloud.count)
            dialogSeen = txtMirror.count > 0 || txtCloud.count > 0
            let cancel = btn(app, "取消")
            if cancel.exists { cancel.tap() } else { app.coordinate(
                withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3)).tap() }
            sleep(1)
            break
        }
        if !dialogSeen { NSLog("S5TREE delete dialog never seen") }
    }

    // ── S5-03：A3 nc_ 导入流 ────────────────────────────
    /// 搜索 → 歌单段 → 首条歌单行 → nc_ 详情 → ⋮「导入到我的歌单」→
    /// snackbar「已导入到我的歌单」→ 回 archives 行数+1（服务端落单）。
    @MainActor
    func testS5_03NcImport() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        shot("s5-20-home")

        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), "周杰伦")
        sleep(2)
        let go = btn(app, "搜索「周杰伦」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)
        shot("s5-21-search-results")

        // 双段切「歌单」
        let seg = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label == '歌单' OR label BEGINSWITH '歌单'"))
        NSLog("S5TREE seg-candidates=%d", seg.count)
        var segTapped = false
        for i in 0..<min(seg.count, 8) {
            let e = seg.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.minY < 400 {
                e.tap(); segTapped = true; break
            }
        }
        if !segTapped { NSLog("S5TREE 歌单 seg missing"); dump(app, tag: "searchSeg") }
        sleep(4)
        shot("s5-22-playlist-results")
        dump(app, tag: "playlistResults")

        // 首条歌单行（label 含「首」或「by 」；排掉 seg/返回/更多）
        let skip = ["返回", "更多", "单曲", "歌单", "清空", "搜索"]
        var opened = false
        for i in 0..<min(app.buttons.count, 30) {
            let b = app.buttons.element(boundBy: i)
            if !b.exists || !b.isHittable { continue }
            let l = b.label
            if l.hasPrefix("歌单") || skip.contains(where: { l.hasPrefix($0) }) { continue }
            if b.frame.minY > 120 && b.frame.minY < 700 {
                NSLog("S5TREE nc row tap[%d]=%@", i, l)
                b.tap(); opened = true; break
            }
        }
        if !opened { NSLog("S5TREE no nc playlist row"); dump(app, tag: "ncMiss") }
        sleep(5)
        shot("s5-23-nc-detail")
        dump(app, tag: "ncDetail")

        // ⋮ →「导入到我的歌单」
        let more = app.buttons
            .matching(NSPredicate(format: "label BEGINSWITH '更多'")).firstMatch
        if more.exists && more.isHittable {
            more.tap()
            usleep(600_000)
            shot("s5-24-nc-menu")
            let imp = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label BEGINSWITH '导入到我的歌单'")).firstMatch
            NSLog("S5TREE import-item=%d", imp.exists ? 1 : 0)
            if imp.exists {
                imp.tap()
                sleep(8)  // 服务端 netease 重拉 + 落库
                shot("s5-25-after-import")
                let ok = app.descendants(matching: .any)
                    .matching(NSPredicate(format: "label CONTAINS '已导入到我的歌单'"))
                NSLog("S5TREE import-snackbar=%d", ok.count)
            }
        } else {
            NSLog("S5TREE nc-detail 更多钮 missing")
        }

        // 回 home → archives 查新增行
        let back = btn(app, "返回")
        if back.exists { back.tap(); sleep(1) }
        let back2 = btn(app, "返回")
        if back2.exists { back2.tap(); sleep(1) }
        if gotoArchivesTab(app) {
            sleep(2)
            shot("s5-26-archives-after-import")
            dump(app, tag: "archivesAfterImport")
        }
    }

    // ── S5-04：B2 点播 + A5 seek + A9 转场门 + A10 歌词运输 ──
    /// 搜索点播 → MiniPlayer → 展开 player（连拍 3 帧验 A9 门）→
    /// SeekBar 拖动（sliders adjustable 探针 + 前后位截屏对拍 A5）→
    /// 「歌词」→ 底栏 prev/play/next（A10）→ 回退收束。
    @MainActor
    func testS5_04PlaybackSeekLyrics() throws {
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
        shot("s5-30-results")

        firstSongRow(app)?.tap()
        sleep(5)
        dismissKeyboard(app)
        shot("s5-31-after-play")

        btn(app, "返回").tap()
        sleep(2)
        shot("s5-32-miniplayer")
        dump(app, tag: "miniplayer")

        // A9：MiniPlayer → player 展开连拍——转场期 tab 栏不应闪现
        if let row = miniplayerRow(app) {
            NSLog("S5TREE miniplayer-row=%@ y=%.0f", row.label, row.frame.minY)
            row.tap()
            usleep(120_000); shot("s5-33-expand-f1")
            usleep(120_000); shot("s5-34-expand-f2")
            usleep(120_000); shot("s5-35-expand-f3")
            // 转场中轮询 tab 栏存在性（闪现探测）
            var tabSeenMid = false
            for _ in 0..<12 {
                if btn(app, "我的歌单").exists { tabSeenMid = true }
                usleep(60_000)
            }
            NSLog("S5TREE tabbar-during-expand=%d", tabSeenMid ? 1 : 0)
        }
        sleep(1)
        shot("s5-36-player")
        dump(app, tag: "player")

        // A5：SeekBar —— CMP Slider 在 iOS a11y 树落 otherElements（无 label、
        // 不可调型）→ 改用坐标拖拽走真实手势链。定位：左时间标签「N:NN」上方
        // ~35pt 的横条（满宽 ~366pt）。证据 = 松手前后位置文本对拍：
        // 旧 bug 为松手后被旧位置回冲；修复后钉在落点。
        let timeRe = app.staticTexts.matching(
            NSPredicate(format: "label MATCHES %@", "^[0-9]+:[0-9]{2}$"))
        var posLabel: XCUIElement? = nil
        for i in 0..<min(timeRe.count, 6) {
            let e = timeRe.element(boundBy: i)
            if e.exists && e.frame.minX < 60 { posLabel = e; break }
        }
        func curPos() -> String {
            for i in 0..<min(timeRe.count, 6) {
                let e = timeRe.element(boundBy: i)
                if e.exists && e.frame.minX < 60 { return e.label }
            }
            return "?"
        }
        if let pl = posLabel {
            let barY = pl.frame.midY - 28   // seek bar 中线（标签在轨下）
            let barL: CGFloat = 18, barR: CGFloat = 384
            NSLog("S5TREE seek pos0=%@ barY=%.0f", curPos(), barY)
            shot("s5-37-seek-before")

            // 前向拖到 ~70%（0:12 → ~2:58）
            func absPt(_ x: CGFloat, _ y: CGFloat) -> XCUICoordinate {
                app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0))
                    .withOffset(CGVector(dx: x, dy: y))
            }
            absPt(barL + (barR - barL) * 0.05, barY)
                .press(forDuration: 0.4,
                       thenDragTo: absPt(barL + (barR - barL) * 0.70, barY))
            usleep(500_000)
            shot("s5-38-seek-after-fwd")
            NSLog("S5TREE seek fwd pos=%@", curPos())   // 松手后 ~0.5s——回跳期捕获窗
            sleep(2)
            NSLog("S5TREE seek fwd pos+2s=%@", curPos())

            // 后向拖回 ~15%（旧实现此步回跳到 fwd 位）
            absPt(barL + (barR - barL) * 0.70, barY)
                .press(forDuration: 0.4,
                       thenDragTo: absPt(barL + (barR - barL) * 0.15, barY))
            usleep(500_000)
            shot("s5-39-seek-mid-back")
            NSLog("S5TREE seek back pos=%@", curPos())
            sleep(2)
            NSLog("S5TREE seek back pos+2s=%@", curPos())
            shot("s5-40-seek-after-back")
        } else {
            NSLog("S5TREE seek pos label missing")
        }

        // A10：歌词屏运输行。次级行「歌词」ghost 钮
        let ly = btn(app, "歌词")
        NSLog("S5TREE lyrics-btn=%d", ly.exists ? 1 : 0)
        if ly.exists {
            ly.tap()
            sleep(4)
            shot("s5-41-lyrics")
            dump(app, tag: "lyrics")
            let prev = btn(app, "上一首")
            let play = btn(app, "暂停").exists ? btn(app, "暂停") : btn(app, "播放")
            let next = btn(app, "下一首")
            NSLog("S5TREE lyrics-transport prev=%d play=%d next=%d",
                  prev.exists ? 1 : 0, play.exists ? 1 : 0, next.exists ? 1 : 0)
            shot("s5-42-lyrics-transport")
            if next.exists { next.tap(); sleep(3); shot("s5-43-lyrics-next-fired") }
            let lb = btn(app, "返回")
            if lb.exists { lb.tap(); sleep(1) }
        }
        shot("s5-44-player-final")
    }

    // ── S5-05：A7 最近播放 → 播放页 ──────────────────────
    /// LibraryTab「最近播放」卡点击 → onPlayRecent + onOpenPlayer 应直落 player。
    @MainActor
    func testS5_05RecentToPlayer() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        shot("s5-50-home")
        dump(app, tag: "recentHome")

        // 「最近播放」区横排卡：卡合并 label = 曲名/艺人；区块头静态文本「最近播放」
        let header = app.staticTexts.matching(
            NSPredicate(format: "label BEGINSWITH '最近播放'")).firstMatch
        NSLog("S5TREE recent-header=%d", header.exists ? 1 : 0)
        // 卡行 = header 下方 y∈(header.maxY, header.maxY+220) 的可点按钮，
        // label 必含「曲名, 艺人」逗号（排「切换为网格视图」等行内钮——S5 首轮
        // 误中其钮教训）；MiniPlayer 曲名行按 y<440 排除（卡区 252-416）
        var card: XCUIElement? = nil
        if header.exists {
            let hy = header.frame.maxY
            for i in 0..<min(app.buttons.count, 40) {
                let b = app.buttons.element(boundBy: i)
                if !b.exists || !b.isHittable { continue }
                let f = b.frame
                if f.minY >= hy - 8 && f.minY < hy + 240 && f.width < 240
                    && b.label.contains(", ") {
                    NSLog("S5TREE recent-card[%d]=%@ y=%.0f", i, b.label, f.minY)
                    card = b
                    break
                }
            }
        }
        if let c = card {
            c.tap()
            sleep(3)
            shot("s5-51-recent-player")
            // A7 断言：直落 player 屏——只认 player 专有钮「播放队列」/「歌词」
            //（「播放/暂停」在 MiniPlayer 槽也现，会假阳——首轮踩过）
            let inPlayer = btn(app, "播放队列").exists || btn(app, "歌词").exists
            NSLog("S5TREE recent-to-player=%d", inPlayer ? 1 : 0)
            dump(app, tag: "afterRecent")
            XCTAssertTrue(inPlayer, "A7: 最近播放点击未进播放页")
        } else {
            NSLog("S5TREE no recent card — 前置播放未留痕")
            shot("s5-51-no-recent")
        }
    }

    // ── S5-06：B3 下载轻回归 + A8 取证辅助 ───────────────
    /// 搜索 → 行菜单下载入队 → 下载屏进度 → COMPLETED 落行；
    /// （img-proxy 证据走宿主侧 log grep——Coil 请求 URL 在 CFNetwork 连接日志）
    @MainActor
    func testS5_06DownloadRegression() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)

        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), "王菲")
        sleep(2)
        let go = btn(app, "搜索「王菲」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)
        shot("s5-60-results")

        // 首行行尾「更多」→「下载到本机」
        let more = app.buttons
            .matching(NSPredicate(format: "label BEGINSWITH '更多'")).firstMatch
        var enq = false
        if more.exists && more.isHittable {
            more.tap()
            usleep(500_000)
            shot("s5-61-row-menu")
            let item = app.descendants(matching: .any)
                .matching(NSPredicate(format:
                    "label BEGINSWITH '下载' OR label CONTAINS '下载到本机'"))
                .firstMatch
            if item.exists && item.isHittable {
                item.tap()
                enq = true
                usleep(400_000)
            } else {
                NSLog("S5TREE row menu 下载项 missing"); dump(app, tag: "rowMenu")
            }
        }
        NSLog("S5TREE enqueued=%d", enq ? 1 : 0)
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        shot("s5-62-downloads")
        dump(app, tag: "downloads")
        sleep(15)   // 等传输收口（单曲 ~MB 级）
        shot("s5-63-downloads-settled")
        let done = app.descendants(matching: .any)
            .matching(NSPredicate(format:
                "label CONTAINS ' MB' OR label CONTAINS ' KB'"))
        NSLog("S5TREE download-rows=%d", done.count)
        for i in 0..<min(done.count, 6) {
            NSLog("S5TREE   dl[%d]=%@", i, done.element(boundBy: i).label)
        }
    }

    // ── S5-07：B4 离线回归（宿主前置 kill 服务端）─────────
    /// banner → 已下载曲 file:// 播 → 未下载曲点报失败。与 G4-F 同链。
    @MainActor
    func testS5_07Offline() throws {
        let app = XCUIApplication()
        app.launch()
        var bannerUp = false
        for i in 0..<24 {
            if app.staticTexts["网络已断开——展示本地缓存内容"].exists
                || app.descendants(matching: .any)
                    .matching(NSPredicate(format: "label == '离线'")).count > 0 {
                bannerUp = true
                break
            }
            sleep(1)
        }
        NSLog("S5TREE offline-banner=%d", bannerUp ? 1 : 0)
        shot("s5-70-offline-banner")

        openDownloads(app)
        shot("s5-71-offline-downloads")
        // 完成行播放（复用 G4 行圈法）
        let rows = app.buttons.matching(NSPredicate(format:
            "label CONTAINS ' MB' OR label CONTAINS ' KB' OR label CONTAINS ' B'"))
        let bad = ["排队中", "下载中", "已暂停", "失败", "返回", "删除",
                   "取消", "播放", "下载", "全部", "设置", "搜索", "历史"]
        var played = false
        for i in 0..<min(rows.count, 12) {
            let e = rows.element(boundBy: i)
            if !e.exists || !e.isHittable { continue }
            if bad.contains(where: { e.label.contains($0) }) { continue }
            e.tap()
            sleep(1)
            var play = app.buttons
                .matching(NSPredicate(format: "label BEGINSWITH '播放,'")).firstMatch
            if !play.exists {
                play = app.buttons
                    .matching(NSPredicate(format: "label BEGINSWITH '播放'")).firstMatch
            }
            if play.exists { play.tap(); played = true }
            break
        }
        NSLog("S5TREE offline-play-tapped=%d", played ? 1 : 0)
        sleep(4)
        shot("s5-72-offline-playing")
        dump(app, tag: "offlinePlay")
        // MiniPlayer 槽出 = 真播
        let mini = btn(app, "下一首").exists || btn(app, "暂停").exists
            || btn(app, "播放").exists
        NSLog("S5TREE offline-miniplayer=%d", mini ? 1 : 0)
    }

    // ── S5-08：B5 屏遍历 ─────────────────────────────────
    /// settings/history/downloads/search/歌单详情 全可达；archives 行→srv_详情。
    @MainActor
    func testS5_08ScreensSweep() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        shot("s5-80-home")

        let settings = btn(app, "设置")
        if settings.exists { settings.tap(); sleep(2); shot("s5-81-settings")
            btn(app, "返回").tap(); sleep(1) }
        let his = btn(app, "历史")
        if his.exists { his.tap(); sleep(2); shot("s5-82-history")
            btn(app, "返回").tap(); sleep(1) }
        let dl = btn(app, "下载")
        if dl.exists { dl.tap(); sleep(2); shot("s5-83-downloads")
            btn(app, "返回").tap(); sleep(1) }

        // archives 行 → srv_ 详情（副题出处领头取证 + 详情 ⋮ 删除确认）
        if gotoArchivesTab(app) {
            sleep(2)
            // 点行（排掉「导入」「更多」尾件）：行 label=歌单名·N首·creator
            let skip = ["导入", "更多", "返回", "设置", "搜索", "我的歌单",
                        "已下载", "下载", "历史", "播放", "暂停", "上一首", "下一首"]
            for i in 0..<min(app.buttons.count, 30) {
                let b = app.buttons.element(boundBy: i)
                if !b.exists || !b.isHittable { continue }
                let l = b.label
                if skip.contains(where: { l.hasPrefix($0) }) { continue }
                if b.frame.minY > 140 && b.frame.minY < 700 {
                    NSLog("S5TREE srv row[%d]=%@", i, l)
                    b.tap()
                    sleep(4)
                    break
                }
            }
            shot("s5-84-srv-detail")
            dump(app, tag: "srvDetail")
            // ⋮ → 删除歌单 → dialog（srv_ detail 路径同文案分流）
            let more = app.buttons
                .matching(NSPredicate(format: "label BEGINSWITH '更多'")).firstMatch
            if more.exists && more.isHittable {
                more.tap(); usleep(500_000)
                let del = app.descendants(matching: .any)
                    .matching(NSPredicate(format: "label BEGINSWITH '删除歌单'")).firstMatch
                if del.exists {
                    del.tap(); sleep(1)
                    shot("s5-85-srv-delete-dialog")
                    let m1 = app.staticTexts.matching(NSPredicate(
                        format: "label CONTAINS '镜像及其已下载文件'"))
                    let m2 = app.staticTexts.matching(NSPredicate(
                        format: "label CONTAINS '云端歌单及服务器上对应的已下载文件'"))
                    NSLog("S5TREE srv-delete mirror=%d cloud=%d", m1.count, m2.count)
                    let cancel = btn(app, "取消")
                    if cancel.exists { cancel.tap() }
                    sleep(1)
                } else {
                    app.coordinate(withNormalizedOffset:
                        CGVector(dx: 0.5, dy: 0.3)).tap()
                }
            }
            let back = btn(app, "返回")
            if back.exists { back.tap(); sleep(1) }
        }
        shot("s5-86-final")
    }
}

/// S6 远端合并（11 提交 KMP 对拍批）烟测驱动：iOS 增量覆盖实跑取证。
/// 截图命名 s6-NN-*，NSLog 前缀 S6TREE。矩阵映射见 docs/IOS-SMOKE-S6-EVIDENCE.md。
final class iosAppS6Tests: XCTestCase {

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

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                NSLog("S6TREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: e.frame), e.isHittable ? 1 : 0)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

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
    private func ensureLoggedIn(_ app: XCUIApplication) {
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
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

    @MainActor
    private func firstSongRow(_ app: XCUIApplication) -> XCUIElement? {
        let skip = ["返回", "更多", "单曲", "歌单", "清空", "搜索"]
        for i in 0..<min(app.buttons.count, 30) {
            let b = app.buttons.element(boundBy: i)
            let l = b.label
            if hittableOnScreen(app, b) && b.frame.minY < 700
                && !skip.contains(where: { l.hasPrefix($0) }) {
                NSLog("S6TREE song row[%d]=%@", i, l)
                return b
            }
        }
        return nil
    }

    /// MiniPlayer 曲名行：屏底槽带（无 tab 屏 y≈784，有 tab 屏 y≈748）的
    /// 「曲名, 艺人」全宽行。**必须**用运输钮「下一首」的 y 锚定——结果页里
    /// y∈640..780 的「曲名, VIP, 时长, 艺人」行会误中裸 band 判定（首轮
    /// 误把「二十二」结果行当 MiniPlayer 点、切歌翻车）。
    @MainActor
    private func miniplayerRow(_ app: XCUIApplication) -> XCUIElement? {
        let next = btn(app, "下一首")
        let anchorY: CGFloat = next.exists ? next.frame.midY : -1
        var best: XCUIElement? = nil
        var bestY: CGFloat = 0
        for i in 0..<min(app.buttons.count, 40) {
            let b = app.buttons.element(boundBy: i)
            if !hittableOnScreen(app, b) { continue }
            let f = b.frame
            guard f.minY > 720 && b.label.contains(", "),
                  !b.label.hasPrefix("下一首"), !b.label.hasPrefix("暂停"),
                  !b.label.hasPrefix("播放") else { continue }
            // 锚定：行带须含「下一首」钮中点；无锚时取最底行
            if anchorY > 0 && !((f.minY - 8)...(f.maxY + 8)).contains(anchorY) {
                continue
            }
            if f.minY > bestY { best = b; bestY = f.minY }
        }
        return best
    }

    @MainActor
    @discardableResult
    private func openPlayer(_ app: XCUIApplication) -> Bool {
        if btn(app, "播放队列").exists { return true }
        if let row = miniplayerRow(app) {
            row.tap()
            sleep(2)
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.90)).tap()
            sleep(2)
        }
        return btn(app, "播放队列").exists || btn(app, "歌词").exists
    }

    /// player 屏左下位置标签「M:SS」（frame.minX<60 圈左位；右端是全长）
    @MainActor
    private func posLabel(_ app: XCUIApplication) -> String? {
        let q = app.staticTexts.matching(
            NSPredicate(format: "label MATCHES %@", "^[0-9]+:[0-9]{2}$"))
        for i in 0..<min(q.count, 8) {
            let e = q.element(boundBy: i)
            if e.exists && e.frame.minX < 60 { return e.label }
        }
        return nil
    }

    @MainActor
    private func posSec(_ s: String?) -> Int {
        guard let s = s else { return -1 }
        let p = s.split(separator: ":")
        guard p.count == 2 else { return -1 }
        return (Int(p[0]) ?? 0) * 60 + (Int(p[1]) ?? 0)
    }

    /// 搜索→播首行（点播建队）通用链；返回是否已起播
    @MainActor
    @discardableResult
    private func searchAndPlay(_ app: XCUIApplication, _ keyword: String) -> Bool {
        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), keyword)
        sleep(2)
        let go = btn(app, "搜索「\(keyword)」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)
        guard let row = firstSongRow(app) else { return false }
        row.tap()
        sleep(8)   // resolve+起播余量（缓冲窗内位置仍应前进）
        dismissKeyboard(app)
        return true
    }

    /// 屏内且可点——先框交判定再 isHittable：横滚卡片的屏外项
    /// （如「最近播放」x>402 的卡）取 isHittable 会抛
    /// "Activation point invalid" XCTest 硬错（S6_03 首轮实踩）。
    @MainActor
    private func hittableOnScreen(_ app: XCUIApplication, _ e: XCUIElement) -> Bool {
        guard e.exists else { return false }
        let scr = app.windows.firstMatch.frame
        guard e.frame.intersects(scr) else { return false }
        return e.isHittable
    }

    @MainActor
    private func openDownloads(_ app: XCUIApplication) {
        let dl = btn(app, "下载")
        if dl.exists { dl.tap(); sleep(2) } else { NSLog("S6TREE 下载 quick missing") }
    }

    // ── S6-01：冷启全链（fresh install）+ tab 图标取证 ──────────
    /// 宿主前置 `simctl uninstall` → 真冷启：startIosKoin DI 图 +
    /// StartServerUrlProbe + onboarding/login → home（d913b47 iOS 对拍——
    /// android 侧循环修复，iOS 图独立，本测证 iosMain 图无同型环）。
    /// 顺带钉底 tab 双钮（b94bc3a/ac275da 同批 78a63af/40d3ad3/3bd1400
    /// tab 图标链最终态：我的歌单=Heart、已下载=Archive——字形由截图证）。
    @MainActor
    func testS6_01ColdBoot() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        shot("s6-01-boot")
        dump(app, tag: "s6boot")

        ensureLoggedIn(app)
        sleep(2)
        shot("s6-02-home")
        dump(app, tag: "s6home")

        let libTab = btn(app, "我的歌单")
        let arcTab = btn(app, "已下载")
        NSLog("S6TREE tab lib=%d y=%.0f | arc=%d y=%.0f",
              libTab.exists ? 1 : 0, libTab.exists ? Double(libTab.frame.minY) : -1,
              arcTab.exists ? 1 : 0, arcTab.exists ? Double(arcTab.frame.minY) : -1)
        XCTAssertTrue(libTab.exists, "底 tab「我的歌单」缺失")
        XCTAssertTrue(arcTab.exists, "底 tab「已下载」缺失")
        shot("s6-03-tabbar-icons")

        // archives tab 图标侧取证（Archive 字形）
        if arcTab.exists {
            arcTab.tap()
            sleep(2)
            shot("s6-04-archives-tab")
            libTab.tap()
            sleep(1)
        }
    }

    // ── S6-02：点播 + 在播封面 + b420a23 同队同曲再点不重置 ─────
    /// 搜索陶喆 → 播首行 → 展开 player（封面截图=hydrator 回归取证）→
    /// 记 pos0 → 收回 → 结果行再点同曲 → 再展开读 pos1。
    /// 守卫命中=纯续播：pos1 应 ≈pos0+经过秒（旧 bug 会回 ~0:0x）。
    @MainActor
    func testS6_02PlayCoverRetap() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)

        XCTAssertTrue(searchAndPlay(app, "陶喆"), "搜索首行缺失")
        shot("s6-20-after-play")

        // MiniPlayer 在场（点播链回归）
        let mini = miniplayerRow(app)
        NSLog("S6TREE miniplayer=%d", mini != nil ? 1 : 0)
        shot("s6-21-miniplayer")

        XCTAssertTrue(openPlayer(app), "player 未展开")
        sleep(2)                      // 等封面/位置落定
        shot("s6-22-player-cover")    // 在播封面（hydrator 链）取证帧
        dump(app, tag: "player")
        let p0 = posSec(posLabel(app))
        NSLog("S6TREE pos0=%d", p0)

        // 收回 player 回结果页 → 同曲再点
        if btn(app, "关闭").exists { btn(app, "关闭").tap() } else { app.swipeDown() }
        sleep(2)
        let row = firstSongRow(app)
        XCTAssertNotNil(row, "回退后结果行缺失")
        row?.tap()
        sleep(4)
        shot("s6-23-after-retap")

        XCTAssertTrue(openPlayer(app), "再点后 player 未展开")
        sleep(1)
        let p1 = posSec(posLabel(app))
        NSLog("S6TREE pos1=%d (p0=%d)", p1, p0)
        shot("s6-24-player-after-retap")

        XCTAssertTrue(p0 > 0, "首段未起播（pos0=\(p0)）")
        // b420a23：守卫命中纯续播——位置持续推进不重置；
        // 旧症会 rebuild+seekTo(0) → p1 落 ~0:03
        XCTAssertTrue(p1 >= p0, "位置被重置/回退：p0=\(p0) p1=\(p1)")
    }

    // ── S6-03：歌词屏 PixelStepper 双器（b94bc3a/ac275da）────────
    /// player → 歌词：offset 校准器（synced 词才挂）+ 字号器（恒挂）。
    /// 「增大歌词字号」tap → 「当前歌词字号 N%」+10%（步进 0.1）。
    /// transport 行（上一首/暂停/下一首）同屏复核。
    @MainActor
    func testS6_03LyricsStepper() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)

        XCTAssertTrue(searchAndPlay(app, "陶喆"), "搜索首行缺失")
        btn(app, "返回").tap()
        sleep(2)
        XCTAssertTrue(openPlayer(app), "player 未展开")
        sleep(1)

        let ly = btn(app, "歌词")
        XCTAssertTrue(ly.exists, "「歌词」钮缺失")
        ly.tap()
        sleep(4)
        shot("s6-30-lyrics")
        dump(app, tag: "lyrics")

        // 字号器（恒挂）
        let fontDec = btn(app, "减小歌词字号")
        let fontInc = btn(app, "增大歌词字号")
        NSLog("S6TREE font-stepper dec=%d inc=%d",
              fontDec.exists ? 1 : 0, fontInc.exists ? 1 : 0)
        XCTAssertTrue(fontDec.exists && fontInc.exists, "字号 PixelStepper 缺失")

        // 值格「当前歌词字号 N%」（valueDesc 落 a11y）
        let valQ = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS '当前歌词字号'"))
        var scale0 = ""
        if valQ.count > 0 { scale0 = valQ.firstMatch.label }
        NSLog("S6TREE font-scale-before='%@' nodes=%d", scale0, valQ.count)

        // offset 校准器（synced 词挂载；本曲 sync 态未知——取证不硬断言）
        let offDec = btn(app, "减少歌词偏移 0.5 秒")
        let offInc = btn(app, "增加歌词偏移 0.5 秒")
        NSLog("S6TREE offset-stepper dec=%d inc=%d",
              offDec.exists ? 1 : 0, offInc.exists ? 1 : 0)

        // 步进动作：+ 一档 → 100%→110%
        fontInc.tap()
        usleep(800_000)
        shot("s6-31-font-up")
        let valQ2 = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS '当前歌词字号'"))
        var scale1 = ""
        if valQ2.count > 0 { scale1 = valQ2.firstMatch.label }
        NSLog("S6TREE font-scale-after='%@'", scale1)
        XCTAssertTrue(scale1.contains("110") || scale1 != scale0,
                      "字号步进未生效 before=\(scale0) after=\(scale1)")

        // transport 行复核（回归项）
        let prev = btn(app, "上一首")
        let play = btn(app, "暂停").exists ? btn(app, "暂停") : btn(app, "播放")
        let next = btn(app, "下一首")
        NSLog("S6TREE lyrics-transport prev=%d play=%d next=%d",
              prev.exists ? 1 : 0, play.exists ? 1 : 0, next.exists ? 1 : 0)
        shot("s6-32-lyrics-transport")
        XCTAssertTrue(prev.exists && next.exists, "歌词屏运输行缺失")
    }

    // ── S6-04：下载链（9bce64e 引擎/UI 对拍面）─────────────────
    /// 搜索王菲 → 行 ⋮ → 下载到本机 → 下载屏进度/收口轮询 → COMPLETED 行。
    /// DB/盘对账走宿主侧 sqlite3+ls（证据段）。
    @MainActor
    func testS6_04DownloadChain() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)

        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), "王菲")
        sleep(2)
        let go = btn(app, "搜索「王菲」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)
        shot("s6-40-results")

        // 首行行尾「更多」→「下载到本机」
        let more = app.buttons
            .matching(NSPredicate(format: "label BEGINSWITH '更多'")).firstMatch
        var enq = false
        if more.exists && more.isHittable {
            more.tap()
            usleep(500_000)
            shot("s6-41-row-menu")
            let item = app.descendants(matching: .any)
                .matching(NSPredicate(format:
                    "label BEGINSWITH '下载' OR label CONTAINS '下载到本机'"))
                .firstMatch
            if item.exists && item.isHittable {
                item.tap()
                enq = true
                usleep(400_000)
            } else {
                NSLog("S6TREE row menu 下载项 missing"); dump(app, tag: "rowMenu")
            }
        }
        NSLog("S6TREE enqueued=%d", enq ? 1 : 0)
        XCTAssertTrue(enq, "下载入队失败")

        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        shot("s6-42-downloads")

        // 轮询 COMPLETED 收口（行 label 含「N.N MB」体量尾缀且无状态词）
        let bad = ["排队中", "下载中", "已暂停", "失败"]
        var doneLabel = ""
        for i in 0..<40 {
            let rows = app.buttons.matching(NSPredicate(format:
                "label CONTAINS ' MB' OR label CONTAINS ' KB'"))
            for j in 0..<min(rows.count, 12) {
                let e = rows.element(boundBy: j)
                if !e.exists { break }
                if !bad.contains(where: { e.label.contains($0) }) {
                    doneLabel = e.label
                    break
                }
            }
            if !doneLabel.isEmpty { break }
            if i % 10 == 5 { shot("s6-43-dl-\(i)s") }
            sleep(1)
        }
        shot("s6-44-downloads-settled")
        NSLog("S6TREE dl-done='%@'", doneLabel)
        dump(app, tag: "dlSettled")
        XCTAssertTrue(!doneLabel.isEmpty, "下载未收口到 COMPLETED 行")
    }

    // ── S6-05：离线 banner + 本地播（主干回归；宿主前置 kill 服务端）──
    @MainActor
    func testS6_05Offline() throws {
        let app = XCUIApplication()
        app.launch()
        var bannerUp = false
        for _ in 0..<24 {
            if app.staticTexts["网络已断开——展示本地缓存内容"].exists
                || app.descendants(matching: .any)
                    .matching(NSPredicate(format: "label == '离线'")).count > 0 {
                bannerUp = true
                break
            }
            sleep(1)
        }
        NSLog("S6TREE offline-banner=%d", bannerUp ? 1 : 0)
        shot("s6-50-offline-banner")
        XCTAssertTrue(bannerUp, "离线 banner 未现")

        openDownloads(app)
        shot("s6-51-offline-downloads")
        // 完成行播放（同 S5_07 行圈法）
        let rows = app.buttons.matching(NSPredicate(format:
            "label CONTAINS ' MB' OR label CONTAINS ' KB' OR label CONTAINS ' B'"))
        let bad = ["排队中", "下载中", "已暂停", "失败", "返回", "删除",
                   "取消", "播放", "下载", "全部", "设置", "搜索", "历史"]
        var played = false
        for i in 0..<min(rows.count, 12) {
            let e = rows.element(boundBy: i)
            if !hittableOnScreen(app, e) { continue }
            if bad.contains(where: { e.label.contains($0) }) { continue }
            e.tap()
            sleep(1)
            var play = app.buttons
                .matching(NSPredicate(format: "label BEGINSWITH '播放,'")).firstMatch
            if !play.exists {
                play = app.buttons
                    .matching(NSPredicate(format: "label BEGINSWITH '播放'")).firstMatch
            }
            if play.exists { play.tap(); played = true }
            break
        }
        NSLog("S6TREE offline-play-tapped=%d", played ? 1 : 0)
        sleep(4)
        shot("s6-52-offline-playing")
        let mini = btn(app, "下一首").exists || btn(app, "暂停").exists
            || btn(app, "播放").exists
        NSLog("S6TREE offline-miniplayer=%d", mini ? 1 : 0)
        XCTAssertTrue(played && mini, "离线本地播失败")
    }

    // ── S6-06：媒体/会话 401 踢回（3ca1b43 端到端面）──────────
    /// 播放中宿主删 sessions 行（UA LIKE 'MeowSync-iOS%'）→ 轮询期反复
    /// 「下一首」触发流重解析（audio-proxy GET 401）→ SESSION_EXPIRED →
    /// AppScaffold 收 LOGGED_OUT 沿 → navigate(Login)+「登录已过期」snackbar。
    @MainActor
    func testS6_06SessionKick401() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)

        XCTAssertTrue(searchAndPlay(app, "周杰伦"), "搜索首行缺失")
        btn(app, "返回").tap()
        sleep(2)
        shot("s6-60-playing-before-kick")
        NSLog("S6TREE ready-for-session-delete")

        var kicked = false
        var snackSeen = false
        for _ in 0..<45 {
            if app.staticTexts["使用服务器账号登录"].exists || btn(app, "登录").exists {
                kicked = true
                break
            }
            let snack = app.descendants(matching: .any).matching(
                NSPredicate(format: "label CONTAINS '登录已过期'"))
            if snack.count > 0 { snackSeen = true }
            // 反复 next 触发流重解析→401（媒体路径）；API 401 亦同时激活
            let next = btn(app, "下一首")
            if hittableOnScreen(app, next) { next.tap() }
            sleep(2)
        }
        NSLog("S6TREE kick-login=%d snackbar=%d", kicked ? 1 : 0, snackSeen ? 1 : 0)
        shot("s6-61-after-kick")
        dump(app, tag: "afterKick")
        XCTAssertTrue(kicked, "401 未踢回登录屏")
    }

    // ── S6-07：屏遍历缩写版（B5 回归）────────────────────────
    @MainActor
    func testS6_07ScreensSweep() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        shot("s6-70-home")

        let settings = btn(app, "设置")
        if settings.exists { settings.tap(); sleep(2); shot("s6-71-settings")
            btn(app, "返回").tap(); sleep(1) }
        let his = btn(app, "历史")
        if his.exists { his.tap(); sleep(2); shot("s6-72-history")
            btn(app, "返回").tap(); sleep(1) }
        let dl = btn(app, "下载")
        if dl.exists { dl.tap(); sleep(2); shot("s6-73-downloads")
            btn(app, "返回").tap(); sleep(1) }

        // 已下载 tab → srv_ 歌单详情
        let arcTab = btn(app, "已下载")
        if arcTab.exists {
            arcTab.tap()
            sleep(2)
            shot("s6-74-archives")
            let skip = ["导入", "更多", "返回", "设置", "搜索", "我的歌单",
                        "已下载", "下载", "历史", "播放", "暂停", "上一首", "下一首"]
            for i in 0..<min(app.buttons.count, 30) {
                let b = app.buttons.element(boundBy: i)
                if !hittableOnScreen(app, b) { continue }
                let l = b.label
                if skip.contains(where: { l.hasPrefix($0) }) { continue }
                if b.frame.minY > 140 && b.frame.minY < 700 {
                    NSLog("S6TREE srv row[%d]=%@", i, l)
                    b.tap()
                    sleep(4)
                    break
                }
            }
            shot("s6-75-srv-detail")
            dump(app, tag: "srvDetail")
            let back = btn(app, "返回")
            if back.exists { back.tap(); sleep(1) }
        }
        shot("s6-76-final")
    }
}

/// S7 远端合并（47 提交 themepack v4-v9 + 视觉重构 + fix-review 批）烟测驱动。
/// 截图命名 s7-NN-*，NSLog 前缀 S7TREE。矩阵映射见 docs/IOS-SMOKE-S7-EVIDENCE.md。
/// 双服务端拓扑：g3=<LAN_HOST>:<PORT>（登录库，spike 账号）；
/// g5=127.0.0.1:<PORT>（空库，setupRequired）——S7_04 换服至 g5 建号，
/// S7_05 宿主 kill g5 造离线态（保 g3 数据面无损），S7_06 换回 g3 重登。
/// 运行前需注入真实 serverURL/user/pass（同 G3 套约定）。
final class iosAppS7Tests: XCTestCase {

    private let serverURL = "<LAN_HOST>:<PORT>"        // g3 登录库（运行前注入）
    private let serverURLB = "127.0.0.1:32105"         // g5 空库（setupRequired）
    private let user = "spike"
    private let pass = "<REDACTED_PASSWORD>"

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        // isHittable 对完全屏外元素（v5 横滚轮播溢出卡，frame.x>屏宽）会抛
        // "Failed to determine hittability" 使整条 dump 变测试失败——先按
        // frame∩window 门控（S7_03/S7_04 首轮实证崩点）。
        let win = app.windows.firstMatch.frame
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                let f = e.frame
                let hit = f.intersects(win) ? (e.isHittable ? 1 : 0) : 0
                NSLog("S7TREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: f), hit)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

    /// 全树任意元素按 label 前缀取命中数（瓷砖/ghost 行落型不定——宽查）
    @MainActor
    private func labelHits(_ app: XCUIApplication, _ prefix: String) -> Int {
        app.descendants(matching: .any)
            .matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).count
    }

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

    /// 清空输入框再键入（onboarding 预填改写用）。踩坑记：`typeText` 通道里
    /// `"\u{8}"` 是**字面控制符**不是删键（insertText 语义，S7-01 首轮
    /// 48×\u{8}+URL 灌进字段致「地址格式不正确」实证）——删字须走
    /// 屏幕键盘 delete 键的 tap 路径。空框直接 typeText 等价 typeInto。
    @MainActor
    private func clearAndType(_ app: XCUIApplication, _ el: XCUIElement, _ text: String) {
        XCTAssertTrue(el.exists, "input element missing")
        el.tap()
        usleep(600_000)
        // 键盘未起再补一枪（首 tap 命中占位符合并节点的边角时焦点可能没落）
        if !app.keyboards.element.exists {
            el.tap()
            usleep(600_000)
        }
        NSLog("S7TREE field-before label='%@' value='%@' keyboard=%d",
              el.label, (el.value as? String) ?? "?",
              app.keyboards.element.exists ? 1 : 0)
        // 键盘 delete 键：a11y label/identifier='delete'，限于键盘区
        //（y>500）防误中内容区同名件；value 读不到时跑满固定次数（空框无害）
        let delQ = app.descendants(matching: .any).matching(NSPredicate(
            format: "label == 'delete' OR identifier == 'delete'"))
        var del: XCUIElement? = nil
        for i in 0..<min(delQ.count, 8) {
            let e = delQ.element(boundBy: i)
            if e.exists && e.frame.minY > 500 { del = e; break }
        }
        NSLog("S7TREE delete-key=%d", del != nil ? 1 : 0)
        // 恒跑删除循环：value 读得到时空框即刻收（n=0）；读不到（CMP 合并
        // 节点 value 可能不回填）则跑满定次——空框/未知态都安全。
        if let d = del {
            var n = 0
            while n < 48 {
                if let v = el.value as? String, v.isEmpty { break }
                d.tap()
                n += 1
                usleep(70_000)
            }
            NSLog("S7TREE delete-taps=%d value-now='%@'", n,
                  (el.value as? String) ?? "?")
        }
        app.typeText(text)
        usleep(300_000)
        NSLog("S7TREE field-after label='%@' value='%@'",
              el.label, (el.value as? String) ?? "?")
    }

    @MainActor
    private func dismissKeyboard(_ app: XCUIApplication) {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.18)).tap()
        usleep(500_000)
    }

    /// 屏内且可点（S6_03 教训：屏外横滚卡 isHittable 会抛 Activation point）
    @MainActor
    private func hittableOnScreen(_ app: XCUIApplication, _ e: XCUIElement) -> Bool {
        guard e.exists else { return false }
        let scr = app.windows.firstMatch.frame
        guard e.frame.intersects(scr) else { return false }
        return e.isHittable
    }

    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        if btn(app, "连接并保存").exists {
            clearAndType(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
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

    @MainActor
    private func firstSongRow(_ app: XCUIApplication) -> XCUIElement? {
        let skip = ["返回", "更多", "单曲", "歌单", "清空", "搜索"]
        for i in 0..<min(app.buttons.count, 30) {
            let b = app.buttons.element(boundBy: i)
            let l = b.label
            if hittableOnScreen(app, b) && b.frame.minY < 700
                && !skip.contains(where: { l.hasPrefix($0) }) {
                NSLog("S7TREE song row[%d]=%@", i, l)
                return b
            }
        }
        return nil
    }

    /// MiniPlayer 曲名行：屏底槽带「曲名, 艺人」行；以「下一首」钮中点锚定
    /// （S6 教训：结果页 y∈640..780 的曲行会误中裸 band 判定）
    @MainActor
    private func miniplayerRow(_ app: XCUIApplication) -> XCUIElement? {
        let next = btn(app, "下一首")
        let anchorY: CGFloat = next.exists ? next.frame.midY : -1
        var best: XCUIElement? = nil
        var bestY: CGFloat = 0
        for i in 0..<min(app.buttons.count, 40) {
            let b = app.buttons.element(boundBy: i)
            if !hittableOnScreen(app, b) { continue }
            let f = b.frame
            guard f.minY > 700 && b.label.contains(", "),
                  !b.label.hasPrefix("下一首"), !b.label.hasPrefix("暂停"),
                  !b.label.hasPrefix("播放") else { continue }
            if anchorY > 0 && !((f.minY - 8)...(f.maxY + 8)).contains(anchorY) {
                continue
            }
            if f.minY > bestY { best = b; bestY = f.minY }
        }
        return best
    }

    @MainActor
    @discardableResult
    private func openPlayer(_ app: XCUIApplication) -> Bool {
        if btn(app, "播放队列").exists { return true }
        if let row = miniplayerRow(app) {
            row.tap()
            sleep(2)
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.90)).tap()
            sleep(2)
        }
        return btn(app, "播放队列").exists || btn(app, "歌词").exists
    }

    @MainActor
    private func posLabel(_ app: XCUIApplication) -> String? {
        let q = app.staticTexts.matching(
            NSPredicate(format: "label MATCHES %@", "^[0-9]+:[0-9]{2}$"))
        for i in 0..<min(q.count, 8) {
            let e = q.element(boundBy: i)
            if e.exists && e.frame.minX < 60 { return e.label }
        }
        return nil
    }

    /// 搜索→播首行通用链；返回是否已点播
    @MainActor
    @discardableResult
    private func searchAndPlay(_ app: XCUIApplication, _ keyword: String) -> Bool {
        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), keyword)
        sleep(2)
        let go = btn(app, "搜索「\(keyword)」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)
        guard let row = firstSongRow(app) else { return false }
        row.tap()
        sleep(8)
        dismissKeyboard(app)
        return true
    }

    @MainActor
    private func openDownloads(_ app: XCUIApplication) {
        // v5 首页快捷瓷砖文案为「本机下载」；旧名「下载」留作回退。
        let dl = btn(app, "本机下载")
        if dl.exists { dl.tap(); sleep(2); return }
        let dl2 = btn(app, "下载")
        if dl2.exists { dl2.tap(); sleep(2) } else { NSLog("S7TREE 下载 quick missing") }
    }

    /// home → 顶栏「设置」→ 设置屏
    @MainActor
    private func openSettings(_ app: XCUIApplication) -> Bool {
        let s = btn(app, "设置")
        guard s.exists else { NSLog("S7TREE 设置入口 missing"); return false }
        s.tap()
        sleep(2)
        return true
    }

    /// 设置屏滚动寻找带某 headline 的瓷砖（外观段在中部，首屏未必露）；
    /// 返回该命中元素（未命中 nil——调用方据此断言存在/缺席）。
    @MainActor
    private func findTile(_ app: XCUIApplication, _ prefix: String,
                          maxSwipes: Int = 6) -> XCUIElement? {
        for _ in 0...maxSwipes {
            let hits = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label BEGINSWITH %@", prefix))
            for i in 0..<min(hits.count, 6) {
                let e = hits.element(boundBy: i)
                if e.exists && e.frame.intersects(app.windows.firstMatch.frame) {
                    return e
                }
            }
            app.swipeUp()
            usleep(600_000)
        }
        return nil
    }

    // ── S7-01：冷启（fresh install）+ themepack 空库面 ─────────────
    /// 宿主前置 `simctl uninstall` → 真冷启：iOS 侧 ThemePackStore 不在
    /// DI 图（IosModules 未注册）、LocalThemePackSource 无 provider——
    /// 空库/无包态启动不崩，默认像素主题落 home；底 tab 双钮在列。
    @MainActor
    func testS7_01ColdBootThemeStore() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        shot("s7-01-boot")
        dump(app, tag: "s7boot")

        ensureLoggedIn(app)
        sleep(2)
        shot("s7-02-home")
        dump(app, tag: "s7home")

        let libTab = btn(app, "我的歌单")
        let arcTab = btn(app, "已下载")
        NSLog("S7TREE coldboot tab lib=%d y=%.0f | arc=%d y=%.0f",
              libTab.exists ? 1 : 0, libTab.exists ? Double(libTab.frame.minY) : -1,
              arcTab.exists ? 1 : 0, arcTab.exists ? Double(arcTab.frame.minY) : -1)
        XCTAssertTrue(libTab.exists, "冷启后底 tab「我的歌单」缺失")
        XCTAssertTrue(arcTab.exists, "冷启后底 tab「已下载」缺失")
        shot("s7-03-home-settled")
    }

    // ── S7-02：themepack iOS 平台闸面 ────────────────────────────
    /// 设置屏「外观」段：iOS 闸形 = `themePackImportSupported=false` 整条
    /// 「主题包」瓷砖不渲染（非 stub/禁用）——断言缺席 + 「主题」瓷砖在场
    /// + OptionDialog 开/取消不崩；「导入主题包」全树零命中。
    @MainActor
    func testS7_02ThemePackGate() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)

        XCTAssertTrue(openSettings(app), "设置入口缺失")
        shot("s7-10-settings-top")
        dump(app, tag: "settingsTop")

        // 滚到「外观」段：首屏通常止于账号/播放段
        let themeTile = findTile(app, "主题")
        shot("s7-11-settings-appearance")
        dump(app, tag: "appearance")
        XCTAssertNotNil(themeTile, "「主题」瓷砖缺失（外观段未达）")

        // 闸断言：「主题包」瓷砖全树零命中（含屏外——swipe 全程已过底）
        let packTiles = labelHits(app, "主题包")
        let importHits = labelHits(app, "导入主题包")
        NSLog("S7TREE gate themepack-tiles=%d import-btn=%d", packTiles, importHits)
        XCTAssertEqual(packTiles, 0, "iOS 不应渲染「主题包」瓷砖")
        XCTAssertEqual(importHits, 0, "iOS 不应渲染「导入主题包」")

        // 「主题」对话框开合（瓷鑼 label 形如「主题, 跟随系统」——前缀命中）
        if let t = themeTile {
            t.tap()
            sleep(1)
            shot("s7-12-theme-dialog")
            let opt = btn(app, "跟随系统").exists || btn(app, "深色").exists
                || btn(app, "浅色").exists
            NSLog("S7TREE theme-dialog-options=%d", opt ? 1 : 0)
            let cancel = btn(app, "取消")
            if cancel.exists { cancel.tap() } else {
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2)).tap()
            }
            sleep(1)
        }
        // 滚到底取证整页无悬挂件
        for _ in 0..<3 { app.swipeUp(); usleep(400_000) }
        shot("s7-13-settings-bottom")
        dump(app, tag: "settingsBottom")

        btn(app, "返回").tap()
        sleep(1)
        shot("s7-14-back-home")
    }

    // ── S7-03：九屏回归（v5 视觉重构渲染面）──────────────────────
    /// Home/歌单详情/搜索/播放/歌词/队列/下载/历史/设置 逐屏截图——
    /// 胶囊 MiniPlayer、nav_bg 底栏、空态紧凑、TrackRow 封面叠波形、
    /// 歌词渐隐的渲染完整性靠帧证据；跨屏往返无 crash。
    @MainActor
    func testS7_03NineScreens() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        shot("s7-20-home")

        // 歌单详情：我的歌单 tab 首条歌单行（label 含「首」计数）
        var plOpened = false
        let plSkip = ["导入", "更多", "返回", "设置", "搜索", "我的歌单",
                      "已下载", "下载", "历史", "播放", "暂停", "上一首", "下一首",
                      "新建", "切换"]
        for i in 0..<min(app.buttons.count, 40) {
            let b = app.buttons.element(boundBy: i)
            if !hittableOnScreen(app, b) { continue }
            let l = b.label
            if plSkip.contains(where: { l.hasPrefix($0) }) { continue }
            if l.contains("首") && b.frame.minY > 140 && b.frame.minY < 700 {
                NSLog("S7TREE playlist row[%d]=%@", i, l)
                b.tap()
                sleep(4)
                plOpened = true
                break
            }
        }
        NSLog("S7TREE playlist-detail-opened=%d", plOpened ? 1 : 0)
        if plOpened {
            shot("s7-21-playlist-detail")
            dump(app, tag: "playlistDetail")
            let back = btn(app, "返回")
            if back.exists { back.tap(); sleep(1) }
        } else {
            shot("s7-21-playlist-detail-miss")
        }

        // 搜索 → 点播（TrackRow 封面叠波形取证帧在 s7-24）
        XCTAssertTrue(searchAndPlay(app, "陶喆"), "搜索首行缺失")
        shot("s7-22-search-results-playing")
        dump(app, tag: "resultsPlaying")

        // MiniPlayer 胶囊帧（v5 §几何）——回 home 拍
        btn(app, "返回").tap()
        sleep(2)
        let mini = miniplayerRow(app)
        NSLog("S7TREE miniplayer=%d frame=%@",
              mini != nil ? 1 : 0,
              mini.map { NSCoder.string(for: $0.frame) } ?? "-")
        shot("s7-23-miniplayer-capsule")

        // 播放屏
        XCTAssertTrue(openPlayer(app), "player 未展开")
        sleep(2)
        shot("s7-24-player")
        dump(app, tag: "player")
        NSLog("S7TREE player-pos=%@", posLabel(app) ?? "?")

        // 歌词屏（DstIn 渐隐 + chromeless 底栏取证帧）
        let ly = btn(app, "歌词")
        if ly.exists {
            ly.tap()
            sleep(4)
            shot("s7-25-lyrics")
            dump(app, tag: "lyrics")
            let lb = btn(app, "返回")
            if lb.exists { lb.tap(); sleep(1) }
        } else {
            NSLog("S7TREE 歌词钮 missing")
        }

        // 队列屏（v5 透明化取证帧）——player 屏「播放队列」
        if btn(app, "播放队列").exists || openPlayer(app) {
            let q = btn(app, "播放队列")
            if q.exists {
                q.tap()
                sleep(2)
                shot("s7-26-queue")
                dump(app, tag: "queue")
                let qb = btn(app, "返回")
                if qb.exists { qb.tap(); sleep(1) }
            }
        }
        // 收 player → home
        if btn(app, "关闭").exists { btn(app, "关闭").tap() } else { app.swipeDown() }
        sleep(2)
        shot("s7-27-home-after-player")

        // 下载屏（空态紧凑取证——fresh install 零下载）
        openDownloads(app)
        shot("s7-28-downloads")
        dump(app, tag: "downloads")
        let b1 = btn(app, "返回")
        if b1.exists { b1.tap(); sleep(1) }

        // 历史屏（v5 快捷瓷砖文案「播放历史」；旧名「历史」回退）
        let his = btn(app, "播放历史").exists ? btn(app, "播放历史") : btn(app, "历史")
        if his.exists {
            his.tap()
            sleep(2)
            shot("s7-29-history")
            dump(app, tag: "history")
            btn(app, "返回").tap()
            sleep(1)
        } else {
            NSLog("S7TREE 历史 quick missing")
        }

        // 设置屏
        if openSettings(app) {
            shot("s7-30-settings")
            btn(app, "返回").tap()
            sleep(1)
        }
        shot("s7-31-final")
    }

    // ── S7-04：换服流（fix-review 可断言面）──────────────────────
    /// 播放中→设置→更换服务器：同址提交（serverSwitchKey 判等→裸写不迁移）
    /// → 再换 g5 空库（flip+migrate 主线程临界区——播放中 clearAll 的
    /// AVPlayer 主线程约束直证）→ setup 屏建号 → g5 home（空库空态帧）。
    @MainActor
    func testS7_04ServerSwitch() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)

        // 压载：让队列在播时切服（migrate→queueManager.clearAll 主线程面）
        _ = searchAndPlay(app, "陶喆")
        btn(app, "返回").tap()
        sleep(2)
        shot("s7-40-playing-pre-switch")

        // ── 第一程：同址提交（判等 → 不迁移不清域 → home）──
        XCTAssertTrue(openSettings(app), "设置入口缺失")
        shot("s7-41-settings")
        let change = btn(app, "更换服务器")
        XCTAssertTrue(change.exists, "设置屏「更换服务器」缺失")
        change.tap()
        sleep(2)
        shot("s7-42-onboarding-prefill")
        dump(app, tag: "onboardingPrefill")
        // 预填断言：输入框应含现址（g3 host）
        let prefill = app.textViews.firstMatch.exists
            ? app.textViews.firstMatch.label : ""
        NSLog("S7TREE onboarding-prefill='%@'", prefill)

        btn(app, "连接并保存").tap()
        sleep(7)
        shot("s7-43-after-sameurl")
        dump(app, tag: "afterSameUrl")
        let backHome = btn(app, "我的歌单").exists
        NSLog("S7TREE sameurl-home=%d", backHome ? 1 : 0)
        XCTAssertTrue(backHome, "同址提交未回 home")

        // ── 第二程：真换服 → g5（空库 → setupRequired → setup 屏）──
        XCTAssertTrue(openSettings(app), "设置入口缺失(2)")
        btn(app, "更换服务器").tap()
        sleep(2)
        clearAndType(app, inputAt(app, 0), serverURLB)
        dismissKeyboard(app)
        shot("s7-44-urlB-typed")
        btn(app, "连接并保存").tap()
        sleep(8)
        shot("s7-45-g5-setup")
        dump(app, tag: "g5setup")

        let setupSeen = app.staticTexts["创建管理员账号"].exists
            || btn(app, "创建并登录").exists
        NSLog("S7TREE g5-setup-screen=%d", setupSeen ? 1 : 0)
        XCTAssertTrue(setupSeen, "换服 g5 未落 setup 屏")

        // g5 建号（setup 三框：用户名/密码/确认密码）
        typeInto(app, inputAt(app, 0), user)
        typeInto(app, inputAt(app, 1), pass)
        typeInto(app, inputAt(app, 2), pass)
        dismissKeyboard(app)
        shot("s7-46-g5-setup-filled")
        btn(app, "创建并登录").tap()
        sleep(7)
        shot("s7-47-g5-home-empty")
        dump(app, tag: "g5home")
        let g5home = btn(app, "我的歌单").exists
        NSLog("S7TREE g5-home=%d", g5home ? 1 : 0)
        XCTAssertTrue(g5home, "g5 建号后未落 home")
    }

    // ── S7-05：离线 banner 几何（宿主前置 kill g5）─────────────
    /// server_url=g5（已死）→ 冷启 watchdog 判离线 → banner 占顶条、
    /// 状态栏染色连通、NavHost 消费 statusBars——home/settings/downloads
    /// 三屏帧 + a11y frame 几何取证。
    @MainActor
    func testS7_05OfflineBanner() throws {
        let app = XCUIApplication()
        app.launch()
        var bannerUp = false
        for _ in 0..<30 {
            if app.staticTexts["网络已断开——展示本地缓存内容"].exists
                || app.descendants(matching: .any)
                    .matching(NSPredicate(format: "label == '离线'")).count > 0 {
                bannerUp = true
                break
            }
            sleep(1)
        }
        NSLog("S7TREE offline-banner=%d", bannerUp ? 1 : 0)
        shot("s7-50-offline-home")
        dump(app, tag: "offlineHome")
        XCTAssertTrue(bannerUp, "离线 banner 未现")

        // 几何：banner 文案 frame + 底 tab 贴底性（874pt 高机 y>700）
        let banner = app.staticTexts["网络已断开——展示本地缓存内容"]
        if banner.exists {
            NSLog("S7TREE banner-frame=%@", NSCoder.string(for: banner.frame))
        }
        let libTab = btn(app, "我的歌单")
        if libTab.exists {
            NSLog("S7TREE offline-tab-y=%.0f", Double(libTab.frame.minY))
        }

        if openSettings(app) {
            shot("s7-51-offline-settings")
            dump(app, tag: "offlineSettings")
            btn(app, "返回").tap()
            sleep(1)
        }
        openDownloads(app)
        shot("s7-52-offline-downloads")
        dump(app, tag: "offlineDownloads")
        let back = btn(app, "返回")
        if back.exists { back.tap(); sleep(1) }
        shot("s7-53-offline-final")
    }

    // ── S7-06：换回 g3 重登（migrate 返程 + 恢复链）──────────────
    /// app 现指死 g5 → 设置→更换服务器→g3 址→ping ok→migrate 清域→
    /// login 屏（cookieJar 已清）→ spike 重登 → home + 同步回拉。
    @MainActor
    func testS7_06SwitchBackOnline() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(8)
        shot("s7-60-launch-dead-g5")
        dump(app, tag: "deadG5")

        XCTAssertTrue(openSettings(app), "离线态设置入口缺失")
        btn(app, "更换服务器").tap()
        sleep(2)
        clearAndType(app, inputAt(app, 0), serverURL)
        dismissKeyboard(app)
        btn(app, "连接并保存").tap()
        sleep(8)
        shot("s7-61-after-switch-back")
        dump(app, tag: "switchBack")

        // 换址清会话 → 必落 login（authenticated=false）
        let loginSeen = app.staticTexts["使用服务器账号登录"].exists
            || btn(app, "登录").exists
        NSLog("S7TREE login-after-switch=%d", loginSeen ? 1 : 0)
        XCTAssertTrue(loginSeen, "换回 g3 未落登录屏")

        typeInto(app, inputAt(app, 0), user)
        let pwd = app.secureTextFields.firstMatch.exists
            ? app.secureTextFields.firstMatch : inputAt(app, 1)
        typeInto(app, pwd, pass)
        dismissKeyboard(app)
        btn(app, "登录").tap()
        sleep(7)
        shot("s7-62-online-home")
        dump(app, tag: "onlineHome")

        let libTab = btn(app, "我的歌单")
        XCTAssertTrue(libTab.exists, "回 g3 重登后未落 home")
        // 恢复副证：banner 应消 + 设置页地址行回到 g3
        let bannerGone = !app.staticTexts["网络已断开——展示本地缓存内容"].exists
        NSLog("S7TREE banner-gone=%d", bannerGone ? 1 : 0)
        if openSettings(app) {
            shot("s7-63-settings-g3")
            dump(app, tag: "settingsG3")
            btn(app, "返回").tap()
            sleep(1)
        }
        shot("s7-64-final")
    }
}

/// S8 真 QQ 主题包端到端烟测（双真包 iOS 导入→激活→渲染→回退）。
/// 截图命名 s8-NN-*，NSLog 前缀 S8TREE。矩阵映射见 docs/IOS-SMOKE-S8-EVIDENCE.md。
///
/// 前置（宿主编排）：
/// - JVM 侧 `RealPackSmokeTest.真包双zip经Store落盘staging` 已把两真包
///   （10006048.zip 库洛米 / 10006190.zip）经 ThemePackStore.import 落成
///   `$TMPDIR/qqmusic-theme/staging/themes/qq{10006048,10006190}/` 目录树；
/// - 宿主 `simctl terminate` 后 `ditto` 两树进容器
///   `<data>/Documents/themes/`（= iOS `themePacksRoot`），本类跑前包已在架。
///
/// 裁决链：设置屏「主题包」瓷砖（themePackImportSupported=true 已渲染）→
/// sheet 列出「像素主题 + QQ 皮肤 #10006048 + QQ 皮肤 #10006190」→ 点行
/// 激活（theme_id=pack:<id>）→ 回退/遍历 Home/MiniPlayer/Player/歌词/设置
/// 截帧——色板换成包色（6048 紫族 pxText #5B3E77 / 6190 粉族 pxText #962A71
/// pxPrimary #FC71CF）+ decor（nav_bg.9 底栏、mini_player_bg 胶囊、tab 双态
/// 图标、main_bg 壁纸、lyrics_bg）目检不崩、无双白条；末段切回「像素主题」
/// 证回退干净。
/// 运行前需注入真实 serverURL/user/pass（同 G3 套约定）。
final class iosAppS8Tests: XCTestCase {

    private let serverURL = "<LAN_HOST>:<PORT>"        // g3 登录库（运行前注入）
    private let user = "spike"
    private let pass = "<REDACTED_PASSWORD>"

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        // isHittable 屏外件防护同 S7（frame∩window 门控）
        let win = app.windows.firstMatch.frame
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                let f = e.frame
                let hit = f.intersects(win) ? (e.isHittable ? 1 : 0) : 0
                NSLog("S8TREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: f), hit)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

    @MainActor
    private func labelHits(_ app: XCUIApplication, _ prefix: String) -> Int {
        app.descendants(matching: .any)
            .matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).count
    }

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

    /// 屏内且可点（S6_03 教训：屏外横滚卡 isHittable 会抛 Activation point）
    @MainActor
    private func hittableOnScreen(_ app: XCUIApplication, _ e: XCUIElement) -> Bool {
        guard e.exists else { return false }
        let scr = app.windows.firstMatch.frame
        guard e.frame.intersects(scr) else { return false }
        return e.isHittable
    }

    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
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

    @MainActor
    private func firstSongRow(_ app: XCUIApplication) -> XCUIElement? {
        let skip = ["返回", "更多", "单曲", "歌单", "清空", "搜索"]
        for i in 0..<min(app.buttons.count, 30) {
            let b = app.buttons.element(boundBy: i)
            let l = b.label
            if hittableOnScreen(app, b) && b.frame.minY < 700
                && !skip.contains(where: { l.hasPrefix($0) }) {
                NSLog("S8TREE song row[%d]=%@", i, l)
                return b
            }
        }
        return nil
    }

    /// MiniPlayer 曲名行：屏底槽带「曲名, 艺人」行；以「下一首」钮中点锚定
    ///（v5 起胶囊 y≈751-800，无 tab 屏更低）
    @MainActor
    private func miniplayerRow(_ app: XCUIApplication) -> XCUIElement? {
        let next = btn(app, "下一首")
        let anchorY: CGFloat = next.exists ? next.frame.midY : -1
        var best: XCUIElement? = nil
        var bestY: CGFloat = 0
        for i in 0..<min(app.buttons.count, 40) {
            let b = app.buttons.element(boundBy: i)
            if !hittableOnScreen(app, b) { continue }
            let f = b.frame
            guard f.minY > 700 && b.label.contains(", "),
                  !b.label.hasPrefix("下一首"), !b.label.hasPrefix("暂停"),
                  !b.label.hasPrefix("播放") else { continue }
            if anchorY > 0 && !((f.minY - 8)...(f.maxY + 8)).contains(anchorY) {
                continue
            }
            if f.minY > bestY { best = b; bestY = f.minY }
        }
        return best
    }

    @MainActor
    @discardableResult
    private func openPlayer(_ app: XCUIApplication) -> Bool {
        if btn(app, "播放队列").exists { return true }
        if let row = miniplayerRow(app) {
            row.tap()
            sleep(2)
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.90)).tap()
            sleep(2)
        }
        return btn(app, "播放队列").exists || btn(app, "歌词").exists
    }

    /// 搜索→播首行通用链；返回是否已点播
    @MainActor
    @discardableResult
    private func searchAndPlay(_ app: XCUIApplication, _ keyword: String) -> Bool {
        btn(app, "搜索").tap()
        sleep(2)
        typeInto(app, inputAt(app, 0), keyword)
        sleep(2)
        let go = btn(app, "搜索「\(keyword)」")
        if go.exists { go.tap() } else { app.typeText("\n") }
        sleep(5)
        guard let row = firstSongRow(app) else { return false }
        row.tap()
        sleep(8)
        dismissKeyboard(app)
        return true
    }

    /// home → 顶栏「设置」→ 设置屏
    @MainActor
    private func openSettings(_ app: XCUIApplication) -> Bool {
        let s = btn(app, "设置")
        guard s.exists else { NSLog("S8TREE 设置入口 missing"); return false }
        s.tap()
        sleep(2)
        return true
    }

    /// 设置屏滚动寻找带某 headline 的瓷砖（外观段在中部，首屏未必露）
    @MainActor
    private func findTile(_ app: XCUIApplication, _ prefix: String,
                          maxSwipes: Int = 6) -> XCUIElement? {
        for _ in 0...maxSwipes {
            let hits = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label BEGINSWITH %@", prefix))
            for i in 0..<min(hits.count, 6) {
                let e = hits.element(boundBy: i)
                if e.exists && e.frame.intersects(app.windows.firstMatch.frame)
                    && e.frame.minY > 60 {   // 排掉顶部静态「主题包」sheet 标题误配
                    return e
                }
            }
            app.swipeUp()
            usleep(600_000)
        }
        return nil
    }

    /// 打开「主题包」sheet：设置屏 →「主题包」瓷砖点入。sheet 开合判据 =
    /// 「导入主题包」钮在/缺席。返回是否已在 sheet。
    @MainActor
    private func openThemePackSheet(_ app: XCUIApplication) -> Bool {
        if btn(app, "导入主题包").exists { return true }
        guard let tile = findTile(app, "主题包,") ?? findTile(app, "主题包") else {
            NSLog("S8TREE 「主题包」瓷砖 missing")
            return false
        }
        tile.tap()
        sleep(2)
        return btn(app, "导入主题包").exists || labelHits(app, "像素主题") > 0
    }

    /// sheet 内包行：label 含 QQ 数字段（行合并 label=「QQ 皮肤 #N, QQ N」），
    /// 剔除行内「删除 …」钮，取屏内可点的最宽件（行体满宽、徽标/单选皆窄件）
    @MainActor
    private func packRow(_ app: XCUIApplication, _ qqId: String) -> XCUIElement? {
        let q = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS %@", qqId))
        var best: XCUIElement? = nil
        var bestW: CGFloat = 0
        for i in 0..<min(q.count, 12) {
            let e = q.element(boundBy: i)
            if !e.exists || !hittableOnScreen(app, e) { continue }
            let l = e.label
            if l.hasPrefix("删除") { continue }
            NSLog("S8TREE packrow cand[%d]=%@ w=%.0f", i, l, e.frame.width)
            if e.frame.width > bestW { best = e; bestW = e.frame.width }
        }
        return best
    }

    /// sheet 内「像素主题」行（BEGINSWITH 精准——settings 瓷砖值文案
    /// 「主题包, 像素主题」以「主题包」起头天然不撞；sheet 遮罩下该钮
    /// isHittable=false 再加一道闸）
    @MainActor
    private func pixelRow(_ app: XCUIApplication) -> XCUIElement? {
        let q = app.descendants(matching: .any).matching(NSPredicate(
            format: "label BEGINSWITH '像素主题'"))
        for i in 0..<min(q.count, 8) {
            let e = q.element(boundBy: i)
            if e.exists && hittableOnScreen(app, e) { return e }
        }
        return nil
    }

    /// 关 sheet：先下滑手势，残留则 scrim 顶缘补点。判据 = 「导入主题包」钮离场
    @MainActor
    private func dismissSheet(_ app: XCUIApplication) {
        app.swipeDown()
        usleep(800_000)
        if btn(app, "导入主题包").exists {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.03)).tap()
            usleep(800_000)
        }
        NSLog("S8TREE sheet-open=%d", btn(app, "导入主题包").exists ? 1 : 0)
    }

    // ── S8-01：双包在架断言 + 6048（库洛米紫）激活 + 渲染遍历 ──────────
    /// home(pixel 基线) → 设置 → 主题包 sheet（双包+像素行+导入钮在列）→
    /// 激活 qq10006048 → 瓷砖值换包名 → 回 home → 搜索点播 →
    /// miniplayer 胶囊/player/歌词/设置 逐屏截帧。
    @MainActor
    func testS8_01Pack6048() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        shot("s8-01-boot")
        ensureLoggedIn(app)
        sleep(2)
        shot("s8-02-home-pixel")
        dump(app, tag: "s8homePixel")

        // ── 设置 → 主题包 sheet ──
        XCTAssertTrue(openSettings(app), "设置入口缺失")
        shot("s8-10-settings-top")
        XCTAssertTrue(openThemePackSheet(app), "主题包 sheet 未开")
        sleep(1)
        shot("s8-11-themepack-sheet")
        dump(app, tag: "s8sheet")

        // sheet 面断言：像素行 + 双包行 + 导入钮
        let rowA = packRow(app, "10006048")
        let rowB = packRow(app, "10006190")
        let rowPixel = pixelRow(app)
        NSLog("S8TREE sheet rows: pixel=%d a6048=%d b6190=%d import=%d",
              rowPixel != nil ? 1 : 0, rowA != nil ? 1 : 0,
              rowB != nil ? 1 : 0, btn(app, "导入主题包").exists ? 1 : 0)
        XCTAssertNotNil(rowPixel, "sheet「像素主题」行缺失")
        XCTAssertNotNil(rowA, "sheet「QQ 皮肤 #10006048」行缺失")
        XCTAssertNotNil(rowB, "sheet「QQ 皮肤 #10006190」行缺失")
        XCTAssertTrue(btn(app, "导入主题包").exists, "sheet「导入主题包」钮缺失")

        // ── 激活 6048 ──
        rowA!.tap()
        sleep(2)   // theme_id 写盘 + Theme 重组（produceState load）
        shot("s8-12-sheet-6048-selected")
        dump(app, tag: "s8sheet6048")
        dismissSheet(app)
        sleep(1)

        // 瓷砖值文案断言：「主题包, QQ 皮肤 #10006048」（themePackLabel 真源）
        let tileVal = labelHits(app, "主题包, QQ 皮肤 #10006048")
        NSLog("S8TREE tile-value-6048=%d", tileVal)
        shot("s8-13-settings-6048")
        btn(app, "返回").tap()
        sleep(1)
        shot("s8-14-home-6048")
        dump(app, tag: "s8home6048")

        // ── 点播 → MiniPlayer 胶囊 + player + 歌词 ──
        XCTAssertTrue(searchAndPlay(app, "陶喆"), "搜索首行缺失")
        btn(app, "返回").tap()
        sleep(2)
        let mini = miniplayerRow(app)
        NSLog("S8TREE 6048 miniplayer=%d frame=%@",
              mini != nil ? 1 : 0,
              mini.map { NSCoder.string(for: $0.frame) } ?? "-")
        shot("s8-15-miniplayer-6048")

        XCTAssertTrue(openPlayer(app), "player 未展开")
        sleep(2)
        shot("s8-16-player-6048")
        dump(app, tag: "s8player6048")

        let ly = btn(app, "歌词")
        if ly.exists {
            ly.tap()
            sleep(4)
            shot("s8-17-lyrics-6048")
            dump(app, tag: "s8lyrics6048")
            let lb = btn(app, "返回")
            if lb.exists { lb.tap(); sleep(1) }
        } else {
            NSLog("S8TREE 歌词钮 missing")
        }
        // 收 player → home
        if btn(app, "关闭").exists { btn(app, "关闭").tap() } else { app.swipeDown() }
        sleep(2)
        shot("s8-18-home-6048-after-player")

        // 设置屏带包色截帧
        if openSettings(app) {
            _ = findTile(app, "主题包,")
            shot("s8-19-settings-6048")
            btn(app, "返回").tap()
            sleep(1)
        }
        shot("s8-1f-final-6048")
    }

    // ── S8-02：6190（粉色族）激活 + 渲染遍历 + 切回像素主题 ──────────
    /// 设置 → sheet → 激活 qq10006190 → home/miniplayer/player/歌词/设置帧 →
    /// sheet 重开点「像素主题」→ home 回退帧（色板归 pixel 内置）。
    @MainActor
    func testS8_02Pack6190AndRevert() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        shot("s8-20-boot")
        ensureLoggedIn(app)
        sleep(2)

        XCTAssertTrue(openSettings(app), "设置入口缺失")
        XCTAssertTrue(openThemePackSheet(app), "主题包 sheet 未开")
        sleep(1)
        shot("s8-21-sheet-6190-pre")
        let rowB = packRow(app, "10006190")
        XCTAssertNotNil(rowB, "sheet「QQ 皮肤 #10006190」行缺失")
        rowB!.tap()
        sleep(2)
        shot("s8-22-sheet-6190-selected")
        dismissSheet(app)
        sleep(1)

        let tileVal = labelHits(app, "主题包, QQ 皮肤 #10006190")
        NSLog("S8TREE tile-value-6190=%d", tileVal)
        shot("s8-23-settings-6190")
        btn(app, "返回").tap()
        sleep(1)
        shot("s8-24-home-6190")
        dump(app, tag: "s8home6190")

        XCTAssertTrue(searchAndPlay(app, "王菲"), "搜索首行缺失")
        btn(app, "返回").tap()
        sleep(2)
        let mini = miniplayerRow(app)
        NSLog("S8TREE 6190 miniplayer=%d frame=%@",
              mini != nil ? 1 : 0,
              mini.map { NSCoder.string(for: $0.frame) } ?? "-")
        shot("s8-25-miniplayer-6190")

        XCTAssertTrue(openPlayer(app), "player 未展开")
        sleep(2)
        shot("s8-26-player-6190")
        dump(app, tag: "s8player6190")

        let ly = btn(app, "歌词")
        if ly.exists {
            ly.tap()
            sleep(4)
            shot("s8-27-lyrics-6190")
            dump(app, tag: "s8lyrics6190")
            let lb = btn(app, "返回")
            if lb.exists { lb.tap(); sleep(1) }
        } else {
            NSLog("S8TREE 歌词钮 missing")
        }
        if btn(app, "关闭").exists { btn(app, "关闭").tap() } else { app.swipeDown() }
        sleep(2)
        shot("s8-28-home-6190-after-player")

        if openSettings(app) {
            _ = findTile(app, "主题包,")
            shot("s8-29-settings-6190")
            // ── 切回像素主题：sheet 重开 → 「像素主题」行 ──
            XCTAssertTrue(openThemePackSheet(app), "sheet 重开失败")
            sleep(1)
            shot("s8-30-sheet-revert")
            dump(app, tag: "s8sheetRevert")
            let px = pixelRow(app)
            XCTAssertNotNil(px, "sheet「像素主题」行缺失(回退)")
            px!.tap()
            sleep(2)
            shot("s8-31-sheet-pixel-selected")
            dismissSheet(app)
            sleep(1)
            let backVal = labelHits(app, "主题包, 像素主题")
            NSLog("S8TREE tile-value-pixel-back=%d", backVal)
            shot("s8-32-settings-pixel-back")
            btn(app, "返回").tap()
            sleep(1)
        }
        shot("s8-33-home-pixel-restored")
        dump(app, tag: "s8homePixelRestored")
    }
}

// [download-refresh ios-smoke] 2026-10-26 iOS E2E 烟测追加（不改既有用例）：
// 歌单「检查音源更新」（过期绑定→横幅→终态 notice→行重下→再扫报最新）
// +「删除已下载」（批量 + 曲级）+ uploads 伪单 ⋮ 死入口回归。
// serverURL/账号为隔离测试服实值（模拟器与宿主共享网络栈→127.0.0.1）；
// 过期绑定经宿主机 sqlite3 直插（POST /unlock/manual 带验流，假 BV 过不了）。
final class iosAppDRSmokeTests: XCTestCase {

    private let serverURL = "127.0.0.1:32101"   // 隔离测试服（非占位——烟测实值）
    private let user = "smoke"
    // 数字打头：密码框在 iOS a11y 落 textView（非 secureField）——字母打头
    // 会被模拟器键盘首字母自动大写吃掉（实测 "smoke-pass-2026"→登录失败）
    private let pass = "<REDACTED_PASSWORD>"
    // 宿主侧触发器：UI 测试 bundle 跑在模拟器内（iOS 进程）——无 Process/
    // 宿主文件路径可达性。模拟器共享宿主网络栈，经 127.0.0.1 HTTP 触发
    // 宿主 python 辅助服写测试库 song_unlock_manual（mark-stale-server.py）
    private let markURL = "http://127.0.0.1:32109/mark-stale"

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        let win = app.windows.firstMatch.frame
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                let f = e.frame
                let hit = f.intersects(win) ? (e.isHittable ? 1 : 0) : 0
                NSLog("DRTREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: f), hit)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.switches, "switch")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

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

    /// 「仅 Wi-Fi 下载」关断：默认开，iOS 模拟器默认网络被判计量→QUEUED 卡
    /// 0 B 不动。实测 Role.Switch 过桥 app.switches 但 label/value 均空
    /// （不可读态）——改用行为判定：12s 观察窗内行字节恒 0 B + 「进行中」
    /// 仍在 = wifiOnly 卡死 → 点开关元件（48dp 命中区）。
    /// 判定失败兜底不点——避免把已关态反开。
    @MainActor
    private func ensureWifiOnlyOff(_ app: XCUIApplication) {
        guard waitFrag(app, "进行中", timeout: 5) else {
            NSLog("DRTREE wifiCheck: no in-flight rows, skip")
            return
        }
        sleep(12)   // LAN 下 32MB 数秒级——12s 后仍 0 B 即卡死铁证
        let zeroRow = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS ', 0 B'")).firstMatch
        let zeroStatic = app.staticTexts.matching(
            NSPredicate(format: "label == '0 B'")).firstMatch
        if zeroRow.exists || zeroStatic.exists {
            NSLog("DRTREE wifiOnly stuck-detect (0 B after 12s) → toggle switch")
            let sw = app.switches.firstMatch
            if sw.exists { sw.tap() } else { btn(app, "仅 Wi-Fi 下载").tap() }
            sleep(2)
        } else {
            NSLog("DRTREE wifiCheck: bytes moving, wifiOnly already off")
        }
    }

    /// 顶栏/行内「更多」钮区分：顶栏取全部「更多」中 minY 最小者
    @MainActor
    private func topMore(_ app: XCUIApplication) -> XCUIElement? {
        var best: XCUIElement? = nil
        for i in 0..<min(app.buttons.count, 60) {
            let b = app.buttons.element(boundBy: i)
            if !b.exists || !b.label.hasPrefix("更多") || !b.isHittable { continue }
            if best == nil || b.frame.minY < best!.frame.minY { best = b }
        }
        return best
    }

    /// 行内 ⋮：先定位含 name 的行（frame 较宽的合并行），再取其 frame 内的「更多」
    @MainActor
    private func rowMore(_ app: XCUIApplication, _ name: String) -> XCUIElement? {
        let rows = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", name))
        var row: XCUIElement? = nil
        for i in 0..<min(rows.count, 8) {
            let e = rows.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.width > 200
                && !e.label.hasPrefix("更多") {
                if row == nil || e.frame.minY < row!.frame.minY { row = e }
            }
        }
        guard let r = row else { NSLog("DRTREE row %@ missing", name); return nil }
        for i in 0..<min(app.buttons.count, 60) {
            let b = app.buttons.element(boundBy: i)
            if b.exists && b.label.hasPrefix("更多") && b.isHittable
                && b.frame.intersects(r.frame) && b.frame.maxX > r.frame.midX {
                return b
            }
        }
        NSLog("DRTREE row-more %@ missing (row frame %@)", name,
              NSCoder.string(for: r.frame))
        return nil
    }

    /// 轮询屏上任一元素 label 含 frag（snackbar/menu/横幅通用），命中即返 true
    @MainActor
    @discardableResult
    private func waitFrag(_ app: XCUIApplication, _ frag: String,
                          timeout: TimeInterval) -> Bool {
        let p = NSPredicate(format: "label CONTAINS %@", frag)
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if app.descendants(matching: .any).matching(p).firstMatch.exists {
                return true
            }
            usleep(400_000)
        }
        NSLog("DRTREE waitFrag timeout: %@", frag)
        return false
    }

    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        // 系统级弹窗（通知权限等）先清
        for _ in 0..<3 {
            let alert = app.alerts.firstMatch
            if !alert.exists { break }
            for label in ["允许", "Allow", "好", "OK", "以后"] {
                let b = alert.buttons[label]
                if b.exists { b.tap(); usleep(400_000); break }
            }
        }
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
        }
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            typeInto(app, inputAt(app, 0), user)
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            typeInto(app, pwd, pass)
            // 取证：键后回读字段实值（textView label 暴露当前文本——
            // 密码若被键盘改写过此处可见改写结果）
            NSLog("DRTREE login-fields u=[%@] p=[%@]",
                  app.textViews.element(boundBy: 0).label,
                  app.textViews.element(boundBy: 1).label)
            shot("dr-login-filled")
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
            // 重试一档：仍停登录屏（密码被键盘改写/焦点未落）→ 全选重打再试
            if btn(app, "登录").exists {
                NSLog("DRTREE login retry: u=[%@] p=[%@]",
                      app.textViews.element(boundBy: 0).label,
                      app.textViews.element(boundBy: 1).label)
                let pwd2 = inputAt(app, 1)
                pwd2.tap()
                usleep(400_000)
                pwd2.press(forDuration: 1.2)   // 长按出编辑菜单
                usleep(600_000)
                let selectAll = app.menuItems["全选"].exists
                    ? app.menuItems["全选"]
                    : app.menuItems["Select All"]
                if selectAll.exists { selectAll.tap(); usleep(400_000) }
                app.typeText(pass)             // 选中态 typeText 覆盖残留
                usleep(300_000)
                shot("dr-login-retry-filled")
                dismissKeyboard(app)
                btn(app, "登录").tap()
                sleep(6)
            }
        }
    }

    /// archives tab → 点歌单行 → 详情（顶栏「更多」在场即视为已入详情）
    @MainActor
    @discardableResult
    private func openPlaylist(_ app: XCUIApplication, _ name: String) -> Bool {
        let tab = btn(app, "已下载")
        if tab.exists { tab.tap(); sleep(2) }
        let row = app.descendants(matching: .any).matching(
            NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        if !row.waitForExistence(timeout: 8) {
            NSLog("DRTREE archives row %@ missing", name)
            return false
        }
        row.tap()
        sleep(3)
        // 详情到达判据：header 操作行（播放/乱序/下载）仅详情屏有——
        // archives 列表行 ⋮ 也是「更多」，topMore 不能当判据
        return waitFrag(app, "乱序", timeout: 6) || topMore(app) != nil
    }

    /// 触发宿主写过期绑定（同步阻塞 GET，localhost 毫秒级）；返回是否成功
    @MainActor
    @discardableResult
    private func markStale() -> Bool {
        guard let u = URL(string: markURL) else { return false }
        do {
            let txt = try String(contentsOf: u, encoding: .utf8)
            NSLog("DRTREE markStale resp=%@", txt)
            return txt.contains("rc=0")
        } catch {
            NSLog("DRTREE markStale failed: %@", error.localizedDescription)
            return false
        }
    }

    /// 宿主把绑定戳拨回过去（mark-stale-server.py /mark-fresh）——本轮起
    /// 重下会真完成：扫描对「COMPLETED 行 + boundAt>downloadedAt」恒重排，
    /// +2min 戳不拨旧则二扫必再报更新而非「均为最新」（戳差非行态判据）
    @MainActor
    @discardableResult
    private func markFresh() -> Bool {
        guard let u = URL(string: "http://127.0.0.1:32109/mark-fresh")
        else { return false }
        do {
            let txt = try String(contentsOf: u, encoding: .utf8)
            NSLog("DRTREE markFresh resp=%@", txt)
            return txt.contains("rc=0")
        } catch {
            NSLog("DRTREE markFresh failed: %@", error.localizedDescription)
            return false
        }
    }

    /// 宿主直种 COMPLETED 下载行+工件（绕开 iOS 净荷轨孤儿误杀 bug——
    /// 自然下载到 COMPLETED 的本批前置条件，行/工件与 worker 产物同形）
    @MainActor
    @discardableResult
    private func seedDownloads(_ ids: String) -> Bool {
        guard let u = URL(string:
            "http://127.0.0.1:32109/seed-downloads?ids=\(ids)") else { return false }
        do {
            let txt = try String(contentsOf: u, encoding: .utf8)
            NSLog("DRTREE seed resp=%@", txt)
            return txt.contains("rc=0")
        } catch {
            NSLog("DRTREE seed failed: %@", error.localizedDescription)
            return false
        }
    }

    /// 宿主清 app 容器 downloads 域（行+工件）——launch 前调；跨 run 残留
    /// （xcodebuild 就地重装保留数据容器）会让入队走 ALREADY_* 分支漂移文案
    @MainActor
    @discardableResult
    private func resetDownloads() -> Bool {
        guard let u = URL(string: "http://127.0.0.1:32109/reset-downloads")
        else { return false }
        do {
            let txt = try String(contentsOf: u, encoding: .utf8)
            NSLog("DRTREE reset resp=%@", txt)
            return txt.contains("rc=0")
        } catch {
            NSLog("DRTREE reset failed: %@", error.localizedDescription)
            return false
        }
    }

    /// 冷启复位：Room observeAll 只跟本进程 DAO 写走 InvalidationTracker——
    /// 宿主外部写库不进流；terminate+launch 冷读整表（顺带收净荷轨僵尸
    /// worker 占槽）。重启落 home，ensureLoggedIn 幂等过场。
    @MainActor
    private func relaunch(_ app: XCUIApplication) {
        app.terminate()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        shot("dr-relaunch")
    }

    /// home →「本机下载」→ 下载管理
    @MainActor
    private func openDownloads(_ app: XCUIApplication) {
        let dl = btn(app, "本机下载")
        if dl.exists { dl.tap(); sleep(2) } else { NSLog("DRTREE 本机下载 missing") }
    }

    /// 下载管理屏「已完成」徽标计数（每行一枚 cd 徽标）
    @MainActor
    private func completedCount(_ app: XCUIApplication) -> Int {
        app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS '已完成'")).count
    }

    // ═══ DR-01：全链一法到底（阶段内顺序即规格序）═══
    @MainActor
    func testDR01SmokeChain() throws {
        // 数据容器跨 run 保留（就地重装不清）——先清 downloads 域防
        // 上轮行残留把入队挤进 ALREADY_* 分支
        XCTAssertTrue(resetDownloads(), "宿主 downloads 域重置失败")
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        shot("dr-01-boot")

        // ── 1. onboarding → login → home → archives 歌单可见 ──
        ensureLoggedIn(app)
        sleep(2)
        shot("dr-02-home")
        dump(app, tag: "drHome")
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "烟测歌单详情未打开")
        shot("dr-03-playlist-4tracks")
        dump(app, tag: "drPlaylist")
        // 4 行成员曲取证
        for t in ["海阔天空", "岁月神偷", "夜空中最亮的星", "起风了"] {
            XCTAssertTrue(waitFrag(app, t, timeout: 3), "成员曲 \(t) 不可见")
        }

        // ── 2. 行 ⋮→「下载到本机」×2 → 下载管理 COMPLETED ──
        for (i, t) in ["海阔天空", "岁月神偷"].enumerated() {
            guard let more = rowMore(app, t) else {
                XCTFail("行 ⋮ \(t) missing"); return
            }
            more.tap()
            sleep(1)
            if i == 0 { shot("dr-04-trackmenu") }
            let dl = btn(app, "下载到本机")
            XCTAssertTrue(dl.waitForExistence(timeout: 4), "「下载到本机」行缺失")
            dl.tap()
            XCTAssertTrue(waitFrag(app, "已加入下载队列", timeout: 6),
                          "enqueue notice missing")
            shot("dr-05-enqueued-\(i)")
            sleep(1)
        }
        btn(app, "返回").tap()
        sleep(2)
        openDownloads(app)
        shot("dr-06-downloads-running")
        // [净荷轨回归窗 — 7208d83 修复钉] 自然下载路径：上版 bug 为
        // sessionBg downloadTask 首个 delegate 回调被孤儿收割器误杀
        //（`session === sessionBg` ObjC 包装引用判等失配→转表 miss→
        // cancelOrphan），行恒 0 B/进行中。判等改值语义后字节应实走——
        // 15s 窗内仍有「0 B + 进行中」行即回归（wifiOnly 卡死态行标签
        // 为「排队中」非「进行中」，不误伤）。
        sleep(15)
        shot("dr-07-downloads-stuck-0B")
        dump(app, tag: "drDownloadsStuck")
        let zeroBytes = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS ', 0 B' OR label == '0 B'"))
            .firstMatch
        let inFlight = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS '进行中'")).firstMatch
        XCTAssertFalse(zeroBytes.exists && inFlight.exists,
                       "净荷轨回归：15s 窗下载行恒 0 B/进行中——孤儿收割误杀疑似复活")
        // 直种 COMPLETED 行续走 refresh/delete 链（宿主 helper 写 app
        // 容器 meowsync.db + Documents/downloads 工件——上轮绕 bug 路径，
        // 本轮保留为行态收口：终止在飞 worker + 行/工件定形同构）。
        // Room observeAll 只跟进程内 DAO 写，外部播种不进流 → 冷启整表
        // 重读（在飞 worker 随旧进程死，重启后行/文件/凭据与真实完成态同形）
        XCTAssertTrue(seedDownloads("347230,28285910"), "COMPLETED 行播种失败")
        relaunch(app)
        openDownloads(app)
        let dlOk = waitFrag(app, "已下载 2 首", timeout: 30)
            || waitFrag(app, "已完成", timeout: 5)
        shot("dr-07b-downloads-completed")
        XCTAssertTrue(dlOk, "播种重启后下载管理未达 2×COMPLETED")
        btn(app, "返回").tap()
        sleep(1)

        // ── 3. 造过期绑定 → ⋮「检查音源更新」→ 横幅/notice/重下 → 再扫最新 ──
        // 绑定戳=now+2min（>downloadedAt 判旧；仍在 scanner +5min 未来歪窗
        // 内可判）。二扫报「均为最新」靠行态而非戳差：347230 重排后非
        // COMPLETED 不入选、28285910 无绑定——候选零过期即最新。
        XCTAssertTrue(markStale(), "宿主绑定写入失败")
        sleep(1)
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "回详情失败")
        guard let m1 = topMore(app) else { XCTFail("顶栏 ⋮ missing"); return }
        m1.tap()
        sleep(1)
        shot("dr-08-playlist-menu")
        let scanItem = btn(app, "检查音源更新")
        XCTAssertTrue(scanItem.waitForExistence(timeout: 4), "菜单项「检查音源更新」缺失")
        scanItem.tap()
        // 横幅（2 曲 × ≥2.5s 节奏，窗 ~6s）与终态 notice 各取一证
        let bannerSeen = waitFrag(app, "正在检查音源更新", timeout: 8)
        shot("dr-09-scan-banner")
        NSLog("DRTREE scan banner seen=%d", bannerSeen ? 1 : 0)
        XCTAssertTrue(waitFrag(app, "发现 1 首音源更新，已重新加入下载", timeout: 30),
                      "requeue 终态 notice missing")
        shot("dr-10-scan-requeued-notice")
        // 行重排证据：下载管理可见 347230 回到「进行中」（QUEUED→RUNNING；
        // 净荷轨修复后重下常 <1s 秒完——「进行中」窗可短于开屏耗时，
        // 落地判据放宽：进行中/排队/行仍在下载管理在场任一即收。
        // 终态 notice 本身已钉 requeue=1（redownload 返 ENQUEUED 才报））
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        let requeued = waitFrag(app, "进行中", timeout: 8)
            || waitFrag(app, "排队", timeout: 4)
            || waitFrag(app, "海阔天空", timeout: 8)
        shot("dr-11-redownload-requeued")
        XCTAssertTrue(requeued, "重排后行未回下载管理（进行中/已完成皆未见）")
        dump(app, tag: "drRequeued")
        btn(app, "返回").tap()
        sleep(1)
        // 戳拨回过去再二扫：本轮起重下真完成，347230 若赶在扫前回
        // COMPLETED，+2min 绑定戳会让 boundAt>downloadedAt 恒成立→
        // 再重排而非「均为最新」。拨旧后两种行态下断言均确定
        //（RUNNING 非候选；COMPLETED+boundAt=2000 非过期）。
        XCTAssertTrue(markFresh(), "宿主绑定拨旧失败")
        // 再扫报「均为最新」：347230 已非 COMPLETED（重排行）或戳已拨旧
        // 不判过期、28285910 无绑定 → 全可判候选无过期
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "再入详情失败")
        guard let m2 = topMore(app) else { XCTFail("顶栏 ⋮ missing(2)"); return }
        m2.tap()
        sleep(1)
        let scan2 = btn(app, "检查音源更新")
        XCTAssertTrue(scan2.waitForExistence(timeout: 4), "二扫菜单项缺失")
        scan2.tap()
        XCTAssertTrue(waitFrag(app, "已下载歌曲音源均为最新", timeout: 30),
                      "「均为最新」notice missing")
        shot("dr-12-scan2-latest")

        // ── 4. ⋮「删除已下载（2）」→ 确认 → 行清空 ──
        guard let m3 = topMore(app) else { XCTFail("顶栏 ⋮ missing(3)"); return }
        m3.tap()
        sleep(1)
        let delAll = btn(app, "删除已下载（")
        XCTAssertTrue(delAll.waitForExistence(timeout: 4), "「删除已下载（N）」缺失")
        shot("dr-13-menu-deleteall")
        delAll.tap()
        XCTAssertTrue(waitFrag(app, "将删除本歌单 2 首已下载歌曲", timeout: 5),
                      "批量确认框 missing")
        shot("dr-14-confirm-deleteall")
        btn(app, "删除").tap()
        // 滞留 worker join 上限 3s/行（净荷轨 bug 遗留协程），两串行 ~6s
        XCTAssertTrue(waitFrag(app, "已删除 2 首本地下载", timeout: 15),
                      "批量删除 notice missing")
        shot("dr-15-deleted-notice")
        // 下载管理应空
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        let emptySeen = waitFrag(app, "暂无下载任务", timeout: 8)
        shot("dr-16-downloads-empty")
        XCTAssertTrue(emptySeen, "下载管理未清空")
        btn(app, "返回").tap()
        sleep(1)

        // ── 5. 曲级：播种「起风了」COMPLETED → 行 ⋮「删除已下载」→
        //    确认框曲名 → 行消失（自然重下仍撞净荷轨 bug，走播种同口径；
        //    外部播种同 dr-07b 口径——重启进流）
        XCTAssertTrue(seedDownloads("1330348068"), "起风了播种失败")
        relaunch(app)
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "再入详情失败(2)")
        var rowDeleted = false
        for _ in 0..<10 {
            sleep(2)
            guard let mQf2 = rowMore(app, "起风了") else { break }
            mQf2.tap()
            sleep(1)
            let dd = btn(app, "删除已下载")
            if dd.exists {
                shot("dr-17-track-delmenu")
                dd.tap()
                if waitFrag(app, "将删除「起风了」的下载任务与已下载文件", timeout: 5) {
                    shot("dr-18-confirm-track-del")
                    btn(app, "删除").tap()
                    sleep(2)
                    rowDeleted = true
                }
                break
            }
            // sheet 未出删除行——播种行未上屏，收 sheet 再等
            dismissKeyboard(app)
        }
        XCTAssertTrue(rowDeleted, "曲级删除未走通")
        shot("dr-19-after-track-del")
        // 行消失判据：下载管理回空
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        let empty2 = waitFrag(app, "暂无下载任务", timeout: 8)
        shot("dr-20-downloads-empty2")
        XCTAssertTrue(empty2, "曲级删除后下载管理非空")
        btn(app, "返回").tap()
        sleep(1)

        // ── 6. uploads 伪单：详情 ⋮ 不露「删除歌单」死入口 ──
        XCTAssertTrue(openPlaylist(app, "本地上传"), "uploads 详情未打开")
        shot("dr-21-uploads-detail")
        if let mUp = topMore(app) {
            mUp.tap()
            sleep(1)
            shot("dr-22-uploads-menu")
            dump(app, tag: "drUploadsMenu")
            let deadEntry = btn(app, "删除歌单")
            XCTAssertFalse(deadEntry.exists, "uploads ⋮ 露出「删除歌单」死入口")
            // 收菜单（点屏外）
            dismissKeyboard(app)
        } else {
            NSLog("DRTREE uploads 顶栏 ⋮ missing——菜单整体不挂")
            shot("dr-22-uploads-no-menu")
        }

        shot("dr-23-final")
        dump(app, tag: "drFinal")
    }

    // ═══ DR-02：本轮修复链新增面（iOS 下载传输层大改回归钉）═══
    // a) 净荷轨真下载到「已完成」（非播种）——7208d83 sessionBg 判等
    //    改值语义 + 6c0fa0e 跨代 task 本体对拍 回归；
    // b) 行 tap 点播未下载曲 → MiniPlayer 出场——playAt→unlock→
    //    1c5f605 预热回写世代闸路径实弹；
    // c) mark-stale 换源重排 → 重下再到「已完成」——99ba9ca .epoch
    //    代际血缘闸不误杀合法重排；4bc4405/8414713 resume 幂等钉
    //    走宿主日志面（alreadyResumedError 须零命中）。
    @MainActor
    func testDR02TransportRecheck() throws {
        XCTAssertTrue(resetDownloads(), "宿主 downloads 域重置失败")
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        shot("dr2-01-boot")
        ensureLoggedIn(app)
        sleep(2)

        // ── a) 自然下载到「已完成」──
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "烟测歌单详情未打开")
        guard let more = rowMore(app, "海阔天空") else {
            XCTFail("行 ⋮ 海阔天空 missing"); return
        }
        more.tap()
        sleep(1)
        let dl = btn(app, "下载到本机")
        XCTAssertTrue(dl.waitForExistence(timeout: 4), "「下载到本机」行缺失")
        dl.tap()
        XCTAssertTrue(waitFrag(app, "已加入下载队列", timeout: 6),
                      "enqueue notice missing")
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        shot("dr2-02-download-running")
        // LAN audio-proxy 回环实测 ~30MB/s——32.5MB 秒级；90s 上限兜底慢网。
        // 完成判据用头部汇总徽标「已下载 1 首」——COMPLETED 行只渲染
        // 「X.X MB / X.X MB」等字节，无「已完成」文案元素（dr-07b 同口径）
        var completed = false
        for _ in 0..<18 {
            sleep(5)
            if waitFrag(app, "已下载 1 首", timeout: 1) { completed = true; break }
        }
        shot("dr2-03-download-completed")
        dump(app, tag: "dr2Completed")
        XCTAssertTrue(completed,
                      "净荷轨自然下载 90s 未到「已下载 1 首」（sessionBg 判等回归）")
        btn(app, "返回").tap()
        sleep(1)

        // ── b) 行 tap 点播未下载曲 → MiniPlayer（预热回写闸路径实弹）──
        // 点「起风了」：与持久化队列残留曲错开——MiniPlayer 曲名行若换到
        // 起风了 = 本次 tap 真走了 playAt→unlock→流起播（非恢复态）。
        // 行 tap 限 minY<700：MiniPlayer 曲名行同带「曲名, 艺人」label
        // 且 isHittable，y≈776 命中会展开全屏 player 而非点播
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "回详情失败")
        var tapped = false
        let starQ = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS '起风了'"))
        for i in 0..<min(starQ.count, 10) {
            let e = starQ.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.width > 200
                && e.frame.minY < 700 && !e.label.hasPrefix("更多") {
                e.tap()
                tapped = true
                break
            }
        }
        XCTAssertTrue(tapped, "起风了行不可点")
        // unlock→流→起播铁证=「起风了」落进播放位（持久队列残留曲自带
        // 运输键——单看「下一首」会把恢复态当本次点播假通过）：
        //   · MiniPlayer 曲名行（minY>700 底部）换到起风了；
        //   · 或误展开了全屏 player（关闭钮在场）且标题区见起风了
        var playing = false
        for _ in 0..<10 {
            sleep(2)
            let starEls = app.descendants(matching: .any).matching(
                NSPredicate(format: "label CONTAINS '起风了'"))
                .allElementsBoundByIndex
            let miniRow = starEls.contains { $0.exists && $0.frame.minY > 700 }
            let playerTitle = btn(app, "关闭").exists
                && starEls.contains {
                    $0.exists && $0.frame.minY > 200 && $0.frame.minY < 700 }
            if miniRow || playerTitle { playing = true; break }
        }
        shot("dr2-04-playback-miniplayer")
        dump(app, tag: "dr2Playback")
        XCTAssertTrue(playing, "点播后起风了未上播放位（预热回写链疑似断）")
        // 若行 tap 误落 MiniPlayer 曲名行展开成全屏 player——收回详情
        let collapse = btn(app, "关闭")
        if collapse.exists {
            collapse.tap()
            sleep(1)
            _ = waitFrag(app, "乱序", timeout: 5)
        }

        // ── c) mark-stale 换源 → 扫描重排 → 重下再到「已完成」──
        //（播放中并发重下——顺带压「播放+下载」共栖面）
        XCTAssertTrue(markStale(), "宿主绑定写入失败")
        sleep(1)
        guard let m = topMore(app) else { XCTFail("顶栏 ⋮ missing"); return }
        m.tap()
        sleep(1)
        let scan = btn(app, "检查音源更新")
        XCTAssertTrue(scan.waitForExistence(timeout: 4), "扫描菜单项缺失")
        scan.tap()
        XCTAssertTrue(
            waitFrag(app, "发现 1 首音源更新，已重新加入下载", timeout: 30),
            "requeue 终态 notice missing")
        shot("dr2-05-requeued-notice")
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        // 终态 notice 已钉 redownload()=ENQUEUED（行必经历 删+重排）；
        // 「进行中」过渡窗常 <1s（暖缓存秒下）轮询捕不到——不设闸。
        // 重下完成判据=汇总徽标回「已下载 1 首」；行代际戳新旧由宿主
        // 侧 app DB downloadedAt 复核（报告面证据）。
        shot("dr2-06-redownload-running")
        var redone = false
        for _ in 0..<18 {
            sleep(5)
            if waitFrag(app, "已下载 1 首", timeout: 1) { redone = true; break }
        }
        shot("dr2-07-redownload-completed")
        dump(app, tag: "dr2Redone")
        XCTAssertTrue(redone,
                      "换源重下 90s 未回「已下载 1 首」（.epoch 闸/本体对拍回归）")
        shot("dr2-08-final")
    }
}

// [local-file-shortcut ios-smoke] 2026-10-27 iOS E2E 烟测追加（不改既有用例）：
// feat 850f417「服务端已下载件短路」——服务端 download_tasks completed 工件
// 在场时，试听腿 resolve() 直产 /file 终链（不烧 song_url）、下载腿
// plan 产 /file + art:<etag> .src 血缘；绑 manual（boundAt>工件 mtime）
// 后 floor 对账判陈旧→绕开旧件走原链。UI 侧只钉「起播/下载完成/播放位」，
// 传输级证据（/file 206、无 song_url、HEAD 对账、绕开后无 GET /file）
// 在宿主侧服务端 access log（NODE_OPTIONS -r access-preload）+ DLTransport
// 统一日志。隔离服 127.0.0.1:32102；helper 32112（参数化 mark-stale）。
final class iosAppLFSSmokeTests: XCTestCase {

    private let serverURL = "127.0.0.1:32102"   // 本轮隔离服（烟测实值）
    private let user = "smoke"
    // 数字打头：密码框在 iOS a11y 落 textView——字母打头会被模拟器键盘
    // 首字母自动大写吃掉（前轮实测）
    private let pass = "<REDACTED_PASSWORD>"
    private let helperBase = "http://127.0.0.1:32112"

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        let win = app.windows.firstMatch.frame
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                let f = e.frame
                let hit = f.intersects(win) ? (e.isHittable ? 1 : 0) : 0
                NSLog("DRTREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: f), hit)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.switches, "switch")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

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
    private func rowMore(_ app: XCUIApplication, _ name: String) -> XCUIElement? {
        let rows = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", name))
        var row: XCUIElement? = nil
        for i in 0..<min(rows.count, 8) {
            let e = rows.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.width > 200
                && !e.label.hasPrefix("更多") {
                if row == nil || e.frame.minY < row!.frame.minY { row = e }
            }
        }
        guard let r = row else { NSLog("DRTREE row %@ missing", name); return nil }
        for i in 0..<min(app.buttons.count, 60) {
            let b = app.buttons.element(boundBy: i)
            if b.exists && b.label.hasPrefix("更多") && b.isHittable
                && b.frame.intersects(r.frame) && b.frame.maxX > r.frame.midX {
                return b
            }
        }
        NSLog("DRTREE row-more %@ missing (row frame %@)", name,
              NSCoder.string(for: r.frame))
        return nil
    }

    @MainActor
    @discardableResult
    private func waitFrag(_ app: XCUIApplication, _ frag: String,
                          timeout: TimeInterval) -> Bool {
        let p = NSPredicate(format: "label CONTAINS %@", frag)
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if app.descendants(matching: .any).matching(p).firstMatch.exists {
                return true
            }
            usleep(400_000)
        }
        NSLog("DRTREE waitFrag timeout: %@", frag)
        return false
    }

    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        for _ in 0..<3 {
            let alert = app.alerts.firstMatch
            if !alert.exists { break }
            for label in ["允许", "Allow", "好", "OK", "以后"] {
                let b = alert.buttons[label]
                if b.exists { b.tap(); usleep(400_000); break }
            }
        }
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
        }
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            typeInto(app, inputAt(app, 0), user)
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            typeInto(app, pwd, pass)
            NSLog("DRTREE login-fields u=[%@] p=[%@]",
                  app.textViews.element(boundBy: 0).label,
                  app.textViews.element(boundBy: 1).label)
            shot("lfs-login-filled")
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
            if btn(app, "登录").exists {
                NSLog("DRTREE login retry: u=[%@] p=[%@]",
                      app.textViews.element(boundBy: 0).label,
                      app.textViews.element(boundBy: 1).label)
                let pwd2 = inputAt(app, 1)
                pwd2.tap()
                usleep(400_000)
                pwd2.press(forDuration: 1.2)
                usleep(600_000)
                let selectAll = app.menuItems["全选"].exists
                    ? app.menuItems["全选"]
                    : app.menuItems["Select All"]
                if selectAll.exists { selectAll.tap(); usleep(400_000) }
                app.typeText(pass)
                usleep(300_000)
                shot("lfs-login-retry-filled")
                dismissKeyboard(app)
                btn(app, "登录").tap()
                sleep(6)
            }
        }
    }

    @MainActor
    @discardableResult
    private func openPlaylist(_ app: XCUIApplication, _ name: String) -> Bool {
        let tab = btn(app, "已下载")
        if tab.exists { tab.tap(); sleep(2) }
        let row = app.descendants(matching: .any).matching(
            NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        if !row.waitForExistence(timeout: 8) {
            NSLog("DRTREE archives row %@ missing", name)
            return false
        }
        row.tap()
        sleep(3)
        return waitFrag(app, "乱序", timeout: 6)
    }

    /// 宿主 helper 同步阻塞 GET（localhost 毫秒级），命中标记串即真
    @MainActor
    @discardableResult
    private func helper(_ path: String, _ marker: String) -> Bool {
        guard let u = URL(string: "\(helperBase)\(path)") else { return false }
        do {
            let txt = try String(contentsOf: u, encoding: .utf8)
            NSLog("DRTREE helper %@ resp=%@", path, txt)
            return txt.contains(marker)
        } catch {
            NSLog("DRTREE helper %@ failed: %@", path, error.localizedDescription)
            return false
        }
    }

    /// 冷启复位：prober verdict/floor 为进程内 DI 单例——mark-stale 后
    /// terminate+launch 清缓存逼重探测（否则 NOT_BOUND 缓存 300s 内续短路）
    @MainActor
    private func relaunch(_ app: XCUIApplication) {
        app.terminate()
        app.launch()
        sleep(7)
        ensureLoggedIn(app)
        shot("lfs-relaunch")
    }

    /// home →「本机下载」→ 下载管理。行菜单 sheet 收合动画会吞掉紧随的
    /// 「返回」tap（run1 实证滞留详情屏 90s 轮空）——重试环：找不见
    /// 「本机下载」就按返回再试。
    @MainActor
    private func openDownloads(_ app: XCUIApplication) {
        for _ in 0..<4 {
            let dl = btn(app, "本机下载")
            if dl.exists { dl.tap(); sleep(2); return }
            let back = btn(app, "返回")
            if back.exists { back.tap(); sleep(2) } else { sleep(1) }
        }
        NSLog("DRTREE 本机下载 missing after retries")
    }

    /// 行 tap 点播：限 minY<700——MiniPlayer 曲名行同带「曲名, 艺人」label
    /// 且 isHittable，y≈776 命中会展开全屏 player 而非 playAt（DR 轮实测）
    @MainActor
    @discardableResult
    private func tapTrackRow(_ app: XCUIApplication, _ name: String) -> Bool {
        let q = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", name))
        for i in 0..<min(q.count, 10) {
            let e = q.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.width > 200
                && e.frame.minY < 700 && !e.label.hasPrefix("更多") {
                e.tap()
                return true
            }
        }
        NSLog("DRTREE track row %@ not tappable", name)
        return false
    }

    /// 播放位铁证=被点曲名落进 MiniPlayer（minY>700）或全屏 player 标题区
    @MainActor
    private func waitPlaying(_ app: XCUIApplication, _ name: String,
                             timeoutSec: Int) -> Bool {
        for _ in 0..<timeoutSec {
            sleep(1)
            let els = app.descendants(matching: .any).matching(
                NSPredicate(format: "label CONTAINS %@", name))
                .allElementsBoundByIndex
            let miniRow = els.contains { $0.exists && $0.frame.minY > 700 }
            let playerTitle = btn(app, "关闭").exists
                && els.contains {
                    $0.exists && $0.frame.minY > 200 && $0.frame.minY < 700 }
            if miniRow || playerTitle { return true }
        }
        return false
    }

    // ═══ LFS-01：服务端已下载件短路全链（阶段内顺序即规格序）═══
    // 前置（宿主侧，本轮已备）：隔离服 32102 + 种子歌单 4 曲 +
    // POST /downloads/songs/{347230,28285910} 真触发到 completed（
    // status→audioReady/audioPlaylistId=1、/file HEAD+Range 206 已验）。
    @MainActor
    func testLFS01Shortcut() throws {
        // 数据容器跨 run 保留——清 app downloads 域防上轮残行挤 ALREADY_*
        _ = helper("/reset-downloads", "rc=0")
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        shot("lfs-01-boot")

        // ── 1. onboarding → login → home → archives 歌单可见 ──
        ensureLoggedIn(app)
        sleep(2)
        shot("lfs-02-home")
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "烟测歌单详情未打开")
        shot("lfs-03-playlist")
        for t in ["海阔天空", "岁月神偷", "夜空中最亮的星", "起风了"] {
            XCTAssertTrue(waitFrag(app, t, timeout: 3), "成员曲 \(t) 不可见")
        }

        // ── 2. 试听腿短路：点播音源已下载曲 → 起播 ──
        //   期望传输面（宿主 access log）：GET status →(manual 探测)→
        //   GET /file 206（AVPlayer Range 流）+ 预热 Range 0-0；
        //   全程 **无** /song_url?id=347230——短路的判据铁证在宿主侧。
        XCTAssertTrue(tapTrackRow(app, "海阔天空"), "海阔天空行不可点")
        XCTAssertTrue(waitPlaying(app, "海阔天空", timeoutSec: 40),
                      "点播后海阔天空未上播放位（短路或起播链断）")
        shot("lfs-04-playing-hkgt")
        sleep(6)   // 让 Range 流实走几段（AVPlayer 分段拉取）
        shot("lfs-05-streaming")
        // 误展全屏 player 则收回详情
        let collapse = btn(app, "关闭")
        if collapse.exists {
            collapse.tap()
            sleep(1)
            _ = waitFrag(app, "乱序", timeout: 5)
        }

        // ── 3. 下载腿短路：行 ⋮→下载到本机 → COMPLETED ──
        //   期望传输面：status → HEAD /file（srcTag 取证 ETag）→
        //   GET /file（凭据轨 sessionFg dataTask——同源受护路径）→
        //   .src 血缘标记落 .tmp；全程无 song_url?id=347230。
        guard let more = rowMore(app, "海阔天空") else {
            XCTFail("行 ⋮ 海阔天空 missing"); return
        }
        more.tap()
        sleep(1)
        let dl = btn(app, "下载到本机")
        XCTAssertTrue(dl.waitForExistence(timeout: 4), "「下载到本机」行缺失")
        dl.tap()
        XCTAssertTrue(waitFrag(app, "已加入下载队列", timeout: 6),
                      "enqueue notice missing")
        btn(app, "返回").tap()
        sleep(1)
        openDownloads(app)
        shot("lfs-06-download-enqueued")
        // /file 走 LAN 回环秒下；完成判据=头部汇总徽标「已下载 1 首」
        var completed = false
        for _ in 0..<18 {
            sleep(5)
            if waitFrag(app, "已下载 1 首", timeout: 1) { completed = true; break }
        }
        shot("lfs-07-download-completed")
        dump(app, tag: "lfsDlDone")
        XCTAssertTrue(completed, "服务端工件短路下载 90s 未到「已下载 1 首」")
        btn(app, "返回").tap()
        sleep(1)

        // ── 4. 换源绕开：mark-stale(28285910) → 冷启（清 prober 进程内
        //   verdict/floor 缓存）→ 点播岁月神偷 ──
        //   期望传输面：status → /unlock/manual Bound(+2min 戳) →
        //   HEAD /file（floor 对账：artifactMs<floor→Absent）→
        //   /song_url?id=28285910（manual 步假 BV 失败→自动链兜底成）→
        //   audio-proxy 流起播；**无** GET /file?id=28285910。
        XCTAssertTrue(helper("/mark-stale?id=28285910", "rc=0"),
                      "宿主绑定写入失败")
        relaunch(app)
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "回详情失败")
        XCTAssertTrue(tapTrackRow(app, "岁月神偷"), "岁月神偷行不可点")
        let bypassPlayed = waitPlaying(app, "岁月神偷", timeoutSec: 45)
        NSLog("DRTREE bypass playback landed=%d", bypassPlayed ? 1 : 0)
        shot("lfs-08-bypass-play")
        dump(app, tag: "lfsBypass")
        // 播放位为软判（自动解锁链环境依赖）；「不走 /file 旧件」硬判
        // 在宿主 access log：HEAD 对账+无 GET /file 即收
        XCTAssertTrue(bypassPlayed,
                      "换源后岁月神偷未上播放位（绕开后原链疑似未起播——"
                      + "查 access log 的 song_url/unlock 链实态）")

        shot("lfs-09-final")
        dump(app, tag: "lfsFinal")
    }
}

// ═══════════════════════════════════════════════════════════════════
// NAV 烟测（2026-10-27 playlist-jump iOS 验证级）：
// 验证 commit aa3df13「删全局 sizeTransform 挂层」在 CMP iOS 渲染路径无回归。
// 关注面：a) 转场整页垂直错位帧（Android 病灶）；b) player sheet 下滑出界
// 被裁/残影；c) 黑帧/闪屏。宿主侧 simctl recordVideo + ffmpeg 抽帧扫。
// 隔离服 127.0.0.1:32103；种子「烟测歌单」4 曲（同 DR/LFS 轮形态）。
// ═══════════════════════════════════════════════════════════════════
final class iosAppNavSmokeTests: XCTestCase {

    private let serverURL = "127.0.0.1:32103"   // 本轮隔离服（烟测实值）
    private let user = "smoke"
    private let pass = "<REDACTED_PASSWORD>"          // 数字打头防键盘首字母大写

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        let win = app.windows.firstMatch.frame
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                let f = e.frame
                let hit = f.intersects(win) ? (e.isHittable ? 1 : 0) : 0
                NSLog("NAVTREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: f), hit)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.switches, "switch")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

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
    @discardableResult
    private func waitFrag(_ app: XCUIApplication, _ frag: String,
                          timeout: TimeInterval) -> Bool {
        let p = NSPredicate(format: "label CONTAINS %@", frag)
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if app.descendants(matching: .any).matching(p).firstMatch.exists {
                return true
            }
            usleep(400_000)
        }
        NSLog("NAVTREE waitFrag timeout: %@", frag)
        return false
    }

    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        for _ in 0..<3 {
            let alert = app.alerts.firstMatch
            if !alert.exists { break }
            for label in ["允许", "Allow", "好", "OK", "以后"] {
                let b = alert.buttons[label]
                if b.exists { b.tap(); usleep(400_000); break }
            }
        }
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
        }
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            typeInto(app, inputAt(app, 0), user)
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            typeInto(app, pwd, pass)
            NSLog("NAVTREE login-fields u=[%@] p=[%@]",
                  app.textViews.element(boundBy: 0).label,
                  app.textViews.element(boundBy: 1).label)
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
            if btn(app, "登录").exists {
                NSLog("NAVTREE login retry: u=[%@] p=[%@]",
                      app.textViews.element(boundBy: 0).label,
                      app.textViews.element(boundBy: 1).label)
                let pwd2 = inputAt(app, 1)
                pwd2.tap()
                usleep(400_000)
                pwd2.press(forDuration: 1.2)
                usleep(600_000)
                let selectAll = app.menuItems["全选"].exists
                    ? app.menuItems["全选"]
                    : app.menuItems["Select All"]
                if selectAll.exists { selectAll.tap(); usleep(400_000) }
                app.typeText(pass)
                usleep(300_000)
                dismissKeyboard(app)
                btn(app, "登录").tap()
                sleep(6)
            }
        }
    }

    /// archives tab → 点歌单行 → 详情（「乱序」header 操作为详情屏判据）
    @MainActor
    @discardableResult
    private func openPlaylist(_ app: XCUIApplication, _ name: String) -> Bool {
        let tab = btn(app, "已下载")
        if tab.exists { tab.tap(); sleep(2) }
        let row = app.descendants(matching: .any).matching(
            NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        if !row.waitForExistence(timeout: 8) {
            NSLog("NAVTREE archives row %@ missing", name)
            return false
        }
        row.tap()
        return waitFrag(app, "乱序", timeout: 6)
    }

    /// 行 tap 点播：限 minY<700——MiniPlayer 曲名行同带「曲名, 艺人」label
    /// 且 isHittable，y≈776 命中会展开全屏 player 而非 playAt
    @MainActor
    @discardableResult
    private func tapTrackRow(_ app: XCUIApplication, _ name: String) -> Bool {
        let q = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", name))
        for i in 0..<min(q.count, 10) {
            let e = q.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.width > 200
                && e.frame.minY < 700 && !e.label.hasPrefix("更多") {
                e.tap()
                return true
            }
        }
        NSLog("NAVTREE track row %@ not tappable", name)
        return false
    }

    /// MiniPlayer 是否在场（运输键任一命中）；返回曲名行供展开。
    /// 详情屏无 TabBar 垫底，MiniPlayer 贴底 minY≈792（上轮窗 640-780 会漏）
    @MainActor
    private func miniplayerRow(_ app: XCUIApplication) -> XCUIElement? {
        for i in 0..<min(app.buttons.count, 40) {
            let b = app.buttons.element(boundBy: i)
            if !b.exists || !b.isHittable { continue }
            let f = b.frame
            if f.minY > 640 && f.minY < 850 && b.label.contains(", ")
                && !b.label.hasPrefix("下一首") && !b.label.hasPrefix("暂停")
                && !b.label.hasPrefix("播放") {
                return b
            }
        }
        return nil
    }

    /// 进入全屏 player（MiniPlayer 曲名行点击展开——sheet 自底滑入）
    @MainActor
    @discardableResult
    private func openPlayer(_ app: XCUIApplication) -> Bool {
        if btn(app, "播放队列").exists { return true }
        if let row = miniplayerRow(app) {
            row.tap()
            sleep(2)
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.93)).tap()
            sleep(2)
        }
        return btn(app, "播放队列").exists || btn(app, "歌词").exists
    }

    /// 快甩下滑解散 player sheet（dismissOffset 过阈值/速度→popOrHome
    /// → popExit slideOutVertically 下滑出界）；未收则「关闭」钮兜底
    ///（同 pop 路径）。返回是否已出 player。
    @MainActor
    @discardableResult
    private func dismissPlayerSwipe(_ app: XCUIApplication) -> Bool {
        app.swipeDown(velocity: 2500)
        sleep(2)
        if !btn(app, "播放队列").exists { return true }
        // 兜底：chevron-down「关闭」——同样走 popBackStack popExit
        if btn(app, "关闭").exists {
            btn(app, "关闭").tap()
            sleep(2)
        }
        return !btn(app, "播放队列").exists
    }

    // ── NAV-01：home→歌单详情→返回 ×5（全局 slide+fade 转场面）──
    @MainActor
    func testNAV01PlaylistLoop() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        ensureLoggedIn(app)
        for round in 1...5 {
            XCTAssertTrue(openPlaylist(app, "烟测歌单"),
                          "round \(round) 歌单详情未达")
            shot("nav01-r\(round)-detail")
            usleep(900_000)
            btn(app, "返回").tap()
            usleep(900_000)
        }
        dump(app, tag: "nav01End")
        shot("nav01-end")
    }

    // ── NAV-02：歌单→点播→MiniPlayer→player sheet 滑入/下滑解散 ×3 ──
    @MainActor
    func testNAV02PlayerSheet() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        ensureLoggedIn(app)
        XCTAssertTrue(openPlaylist(app, "烟测歌单"), "歌单详情未达")
        XCTAssertTrue(tapTrackRow(app, "海阔天空"), "海阔天空行不可点")
        // 起播等待放宽（unlock 链环境依赖）——MiniPlayer 上屏即可
        var playing = false
        for _ in 0..<40 {
            sleep(1)
            if miniplayerRow(app) != nil { playing = true; break }
        }
        XCTAssertTrue(playing, "MiniPlayer 未上屏（点播未落播放位）")
        shot("nav02-miniplayer")
        for round in 1...3 {
            XCTAssertTrue(openPlayer(app), "round \(round) player 未开")
            shot("nav02-r\(round)-player")
            usleep(700_000)
            XCTAssertTrue(dismissPlayerSwipe(app),
                          "round \(round) player 未解散")
        }
        dump(app, tag: "nav02End")
        shot("nav02-end")
    }

    // ── NAV-03：search/history/downloads 各进/返 ×2 ──
    @MainActor
    func testNAV03SubScreens() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        ensureLoggedIn(app)
        for round in 1...2 {
            // 搜索（顶栏 ghost 钮 → search 屏；返回 = 搜索条 leading ghost）
            btn(app, "搜索").tap()
            XCTAssertTrue(waitFrag(app, "搜索歌曲或歌单", timeout: 6)
                          || waitFrag(app, "输入关键词搜索", timeout: 2),
                          "round \(round) search 屏未达")
            shot("nav03-r\(round)-search")
            // 搜索条 leading 钮两态：expanded=「收起」（先收建议层/清焦点，
            // 回落 collapsed 再按才是「返回」）——run1 实测 focus 落搜索框
            // 时首按为收起非返回
            if btn(app, "返回").exists { btn(app, "返回").tap() }
            else if btn(app, "收起").exists {
                btn(app, "收起").tap()
                let bk = btn(app, "返回")
                XCTAssertTrue(bk.waitForExistence(timeout: 4),
                              "round \(round) search 收层后返回键未现")
                bk.tap()
            }
            usleep(900_000)
            // 播放历史（quick action 卡）——「播放历史」字串 home 上已有，
            // 到达判据用「返回」键在场（home 顶栏无返回）而非 waitFrag 文本
            btn(app, "播放历史").tap()
            XCTAssertTrue(btn(app, "返回").waitForExistence(timeout: 6),
                          "round \(round) history 屏未达")
            shot("nav03-r\(round)-history")
            btn(app, "返回").tap()
            usleep(900_000)
            // 本机下载（quick action 卡 → 下载管理）
            btn(app, "本机下载").tap()
            XCTAssertTrue(waitFrag(app, "下载管理", timeout: 6)
                          && btn(app, "返回").waitForExistence(timeout: 2),
                          "round \(round) downloads 屏未达")
            shot("nav03-r\(round)-downloads")
            btn(app, "返回").tap()
            usleep(900_000)
        }
        dump(app, tag: "nav03End")
        shot("nav03-end")
    }
}

/// README 展示图巡扫：单测试顺序截各功能屏（launch/onboarding/login/home/
/// 歌单详情/详情菜单/MiniPlayer/Player/歌词/搜索/历史/下载/设置/曲级菜单）。
/// 全程防御——每步 waitForExistence/exists 判断，不达预期仅 NSLog("SHOTS ...")
/// 记录后续走，绝不用断言中断；截到几张算几张，仅「home 未达」允许 XCTFail。
final class iosAppReadmeShotsTests: XCTestCase {

    private let serverURL = "<LAN_HOST>:<PORT>" // 测试服（运行前注入）
    private let user = "<REDACTED_USER>"
    // 字母打头：密码框在 iOS a11y 落 textView（非 secureField）——模拟器
    // 键盘首字母自动大写会把 "<REDACTED_PASSWORD>" 打成 "<REDACTED_PASSWORD>"，靠 typeAuth 收 shift
    private let pass = "<REDACTED_PASSWORD>"

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    @MainActor
    private func dump(_ app: XCUIApplication, tag: String) {
        let win = app.windows.firstMatch.frame
        func list(_ q: XCUIElementQuery, _ kind: String) {
            for i in 0..<min(q.count, 40) {
                let e = q.element(boundBy: i)
                if !e.exists { break }
                let f = e.frame
                let hit = f.intersects(win) ? (e.isHittable ? 1 : 0) : 0
                NSLog("NAVTREE %@ %@[%d] label=%@ id=%@ frame=%@ hittable=%d",
                      tag, kind, i, e.label, e.identifier,
                      NSCoder.string(for: f), hit)
            }
        }
        list(app.buttons, "button")
        list(app.textFields, "textField")
        list(app.secureTextFields, "secureField")
        list(app.textViews, "textView")
        list(app.staticTexts, "static")
        list(app.switches, "switch")
        list(app.otherElements, "other")
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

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

    /// 字母打头凭据专用（用户名 <REDACTED_USER>/密码 <REDACTED_PASSWORD> 同坑）：登录两框在
    /// iOS a11y 落 textView（非 secureField），模拟器键盘首字母自动大写
    /// 会把 "<REDACTED_USER>"/"<REDACTED_PASSWORD>" 打成 "<REDACTED_USER>"/"<REDACTED_PASSWORD>" 登录失败（用户名
    /// 比对大小写敏感）。tap 出键盘后若 shift 键在场先点一次收回小写态
    /// 再打字；replace=true 先长按全选清旧值（登录失败重试路径）
    @MainActor
    private func typeAuth(_ app: XCUIApplication, _ el: XCUIElement,
                              _ text: String, replace: Bool = false) {
        XCTAssertTrue(el.exists, "auth element missing")
        el.tap()
        usleep(500_000)
        if replace {
            el.press(forDuration: 1.2)
            usleep(600_000)
            let selectAll = app.menuItems["全选"].exists
                ? app.menuItems["全选"]
                : app.menuItems["Select All"]
            if selectAll.exists { selectAll.tap(); usleep(400_000) }
        }
        var shift = app.keys["shift"]
        if !shift.exists {
            shift = app.keys.matching(NSPredicate(
                format: "label == 'shift' OR label == 'Shift'")).firstMatch
        }
        if shift.exists {
            shift.tap()
            usleep(300_000)
        }
        app.typeText(text)
        usleep(300_000)
    }

    @MainActor
    private func dismissKeyboard(_ app: XCUIApplication) {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.18)).tap()
        usleep(500_000)
    }

    @MainActor
    @discardableResult
    private func waitFrag(_ app: XCUIApplication, _ frag: String,
                          timeout: TimeInterval) -> Bool {
        let p = NSPredicate(format: "label CONTAINS %@", frag)
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if app.descendants(matching: .any).matching(p).firstMatch.exists {
                return true
            }
            usleep(400_000)
        }
        NSLog("NAVTREE waitFrag timeout: %@", frag)
        return false
    }

    @MainActor
    private func ensureLoggedIn(_ app: XCUIApplication) {
        for _ in 0..<3 {
            let alert = app.alerts.firstMatch
            if !alert.exists { break }
            for label in ["允许", "Allow", "好", "OK", "以后"] {
                let b = alert.buttons[label]
                if b.exists { b.tap(); usleep(400_000); break }
            }
        }
        if btn(app, "连接并保存").exists {
            typeInto(app, inputAt(app, 0), serverURL)
            dismissKeyboard(app)
            btn(app, "连接并保存").tap()
            sleep(5)
        }
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            typeAuth(app, inputAt(app, 0), user)
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            typeAuth(app, pwd, pass)
            NSLog("NAVTREE login-fields u=[%@] p=[%@]",
                  app.textViews.element(boundBy: 0).label,
                  app.textViews.element(boundBy: 1).label)
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
            if btn(app, "登录").exists {
                NSLog("NAVTREE login retry: u=[%@] p=[%@]",
                      app.textViews.element(boundBy: 0).label,
                      app.textViews.element(boundBy: 1).label)
                let pwd2 = inputAt(app, 1)
                typeAuth(app, pwd2, pass, replace: true)
                dismissKeyboard(app)
                btn(app, "登录").tap()
                sleep(6)
            }
        }
    }

    /// 点歌单行 → 详情（「乱序」header 操作为详情屏判据）。生产库歌单可能
    /// 在首页默认「我的歌单」tab——先就地找行，找不到再点「已下载」tab 找
    @MainActor
    @discardableResult
    private func openPlaylist(_ app: XCUIApplication, _ name: String) -> Bool {
        let p = NSPredicate(format: "label BEGINSWITH %@", name)
        var row = app.descendants(matching: .any).matching(p).firstMatch
        if !row.waitForExistence(timeout: 5) {
            let tab = btn(app, "已下载")
            if tab.exists { tab.tap(); sleep(2) }
            row = app.descendants(matching: .any).matching(p).firstMatch
            if !row.waitForExistence(timeout: 8) {
                NSLog("NAVTREE archives row %@ missing", name)
                return false
            }
        }
        row.tap()
        return waitFrag(app, "乱序", timeout: 6)
    }

    /// 行 tap 点播：限 minY<700——MiniPlayer 曲名行同带「曲名, 艺人」label
    /// 且 isHittable，y≈776 命中会展开全屏 player 而非 playAt
    @MainActor
    @discardableResult
    private func tapTrackRow(_ app: XCUIApplication, _ name: String) -> Bool {
        let q = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", name))
        for i in 0..<min(q.count, 10) {
            let e = q.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.width > 200
                && e.frame.minY < 700 && !e.label.hasPrefix("更多") {
                e.tap()
                return true
            }
        }
        NSLog("NAVTREE track row %@ not tappable", name)
        return false
    }

    /// MiniPlayer 是否在场（运输键任一命中）；返回曲名行供展开。
    /// 详情屏无 TabBar 垫底，MiniPlayer 贴底 minY≈792（上轮窗 640-780 会漏）
    @MainActor
    private func miniplayerRow(_ app: XCUIApplication) -> XCUIElement? {
        for i in 0..<min(app.buttons.count, 40) {
            let b = app.buttons.element(boundBy: i)
            if !b.exists || !b.isHittable { continue }
            let f = b.frame
            if f.minY > 640 && f.minY < 850 && b.label.contains(", ")
                && !b.label.hasPrefix("下一首") && !b.label.hasPrefix("暂停")
                && !b.label.hasPrefix("播放") {
                return b
            }
        }
        return nil
    }

    /// 进入全屏 player（MiniPlayer 曲名行点击展开——sheet 自底滑入）
    @MainActor
    @discardableResult
    private func openPlayer(_ app: XCUIApplication) -> Bool {
        if btn(app, "播放队列").exists { return true }
        if let row = miniplayerRow(app) {
            row.tap()
            sleep(2)
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.93)).tap()
            sleep(2)
        }
        return btn(app, "播放队列").exists || btn(app, "歌词").exists
    }

    /// 快甩下滑解散 player sheet（dismissOffset 过阈值/速度→popOrHome
    /// → popExit slideOutVertically 下滑出界）；未收则「关闭」钮兜底
    ///（同 pop 路径）。返回是否已出 player。
    @MainActor
    @discardableResult
    private func dismissPlayerSwipe(_ app: XCUIApplication) -> Bool {
        app.swipeDown(velocity: 2500)
        sleep(2)
        if !btn(app, "播放队列").exists { return true }
        // 兜底：chevron-down「关闭」——同样走 popBackStack popExit
        if btn(app, "关闭").exists {
            btn(app, "关闭").tap()
            sleep(2)
        }
        return !btn(app, "播放队列").exists
    }

    /// 顶栏/行内「更多」钮区分：顶栏取全部「更多」中 minY 最小者
    @MainActor
    private func topMore(_ app: XCUIApplication) -> XCUIElement? {
        var best: XCUIElement? = nil
        for i in 0..<min(app.buttons.count, 60) {
            let b = app.buttons.element(boundBy: i)
            if !b.exists || !b.label.hasPrefix("更多") || !b.isHittable { continue }
            if best == nil || b.frame.minY < best!.frame.minY { best = b }
        }
        return best
    }

    /// 行内 ⋮：先定位含 name 的行（frame 较宽的合并行），再取其 frame 内的「更多」
    @MainActor
    private func rowMore(_ app: XCUIApplication, _ name: String) -> XCUIElement? {
        let rows = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", name))
        var row: XCUIElement? = nil
        for i in 0..<min(rows.count, 8) {
            let e = rows.element(boundBy: i)
            if e.exists && e.isHittable && e.frame.width > 200
                && !e.label.hasPrefix("更多") {
                if row == nil || e.frame.minY < row!.frame.minY { row = e }
            }
        }
        guard let r = row else { NSLog("DRTREE row %@ missing", name); return nil }
        for i in 0..<min(app.buttons.count, 60) {
            let b = app.buttons.element(boundBy: i)
            if b.exists && b.label.hasPrefix("更多") && b.isHittable
                && b.frame.intersects(r.frame) && b.frame.maxX > r.frame.midX {
                return b
            }
        }
        NSLog("DRTREE row-more %@ missing (row frame %@)", name,
              NSCoder.string(for: r.frame))
        return nil
    }

    // ── README-01：launch → onboarding/login 分步 → home → 详情/菜单 →
    //    点播/MiniPlayer/Player/歌词 → 副屏四连 → 曲级 ⋮ 菜单 ──
    @MainActor
    func testReadmeSweep() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        shot("readme-01-launch")

        // ── onboarding/login：ensureLoggedIn 同流程展开分步截图 ──
        for _ in 0..<3 {
            let alert = app.alerts.firstMatch
            if !alert.exists { break }
            for label in ["允许", "Allow", "好", "OK", "以后"] {
                let b = alert.buttons[label]
                if b.exists { b.tap(); usleep(400_000); break }
            }
        }
        if btn(app, "连接并保存").exists {
            let addr = inputAt(app, 0)
            if addr.exists { typeInto(app, addr, serverURL) }
            else { NSLog("SHOTS onboarding 地址框 missing") }
            dismissKeyboard(app)
            shot("readme-02-onboarding")
            btn(app, "连接并保存").tap()
            sleep(5)
        } else {
            NSLog("SHOTS onboarding 屏未现（服务器已存？）")
        }
        if app.staticTexts["使用服务器账号登录"].waitForExistence(timeout: 2)
            || btn(app, "登录").exists {
            let u = inputAt(app, 0)
            if u.exists { typeAuth(app, u, user) }
            else { NSLog("SHOTS login 账号框 missing") }
            let pwd = app.secureTextFields.firstMatch.exists
                ? app.secureTextFields.firstMatch : inputAt(app, 1)
            if pwd.exists { typeAuth(app, pwd, pass) }
            else { NSLog("SHOTS login 密码框 missing") }
            NSLog("SHOTS login-fields u=[%@] p=[%@]",
                  app.textViews.element(boundBy: 0).label,
                  app.textViews.element(boundBy: 1).label)
            shot("readme-03-login")
            dismissKeyboard(app)
            btn(app, "登录").tap()
            sleep(6)
            if btn(app, "登录").exists {
                NSLog("SHOTS login retry: u=[%@] p=[%@]",
                      app.textViews.element(boundBy: 0).label,
                      app.textViews.element(boundBy: 1).label)
                let pwd2 = inputAt(app, 1)
                if pwd2.exists {
                    typeAuth(app, pwd2, pass, replace: true)
                }
                dismissKeyboard(app)
                btn(app, "登录").tap()
                sleep(6)
            }
        } else {
            NSLog("SHOTS login 屏未现（会话仍在？）")
        }
        ensureLoggedIn(app)   // 兜底：分步路径未覆盖处收尾（已登录则空转）

        // home 到达判据：quick action「搜索」或 archives tab「已下载」
        let homeOK = btn(app, "搜索").waitForExistence(timeout: 15)
            || btn(app, "已下载").exists
            || waitFrag(app, "我的歌单", timeout: 3)
        if !homeOK {
            XCTFail("SHOTS home 未达")
            shot("readme-99-end")
            return
        }
        shot("readme-10-home")

        // ── 歌单详情 + 顶栏 ⋮ 菜单 ──
        if openPlaylist(app, "本地魔理菇") {
            shot("readme-11-playlist-detail")
            var more = topMore(app)
            if more == nil {
                let m = app.buttons.matching(
                    NSPredicate(format: "label BEGINSWITH '更多'")).firstMatch
                if m.exists { more = m }
            }
            if let mo = more {
                mo.tap()
                usleep(700_000)
                shot("readme-12-playlist-menu")
                app.coordinate(withNormalizedOffset:
                    CGVector(dx: 0.5, dy: 0.3)).tap()
                usleep(500_000)
            } else {
                NSLog("SHOTS 详情顶栏 ⋮ missing")
            }
        } else {
            NSLog("SHOTS openPlaylist 本地魔理菇未达详情")
        }

        // ── 点播 → MiniPlayer → player → 歌词（歌词页不可得则跳过）──
        if tapTrackRow(app, "雨天") {
            var playing = false
            for _ in 0..<40 {
                sleep(1)
                if miniplayerRow(app) != nil { playing = true; break }
            }
            if playing {
                shot("readme-13-miniplayer")
            } else {
                NSLog("SHOTS MiniPlayer 未上屏（点播未落播放位）")
            }
            if openPlayer(app) {
                sleep(2)
                shot("readme-14-player")
                let ly = btn(app, "歌词")
                if ly.exists {
                    ly.tap()
                    sleep(3)
                    shot("readme-15-lyrics")
                    let lb = btn(app, "返回")
                    if lb.exists { lb.tap(); sleep(1) }
                } else {
                    NSLog("SHOTS 歌词钮 missing——上滑探歌词页")
                    app.swipeUp()
                    sleep(2)
                    if btn(app, "上一首").exists
                        || waitFrag(app, "歌词", timeout: 2) {
                        shot("readme-15-lyrics")
                        let lb = btn(app, "返回")
                        if lb.exists { lb.tap(); sleep(1) }
                    } else {
                        NSLog("SHOTS 歌词页不可得，跳过 readme-15")
                    }
                }
                if !dismissPlayerSwipe(app) {
                    NSLog("SHOTS player sheet 未解散")
                }
            } else {
                NSLog("SHOTS player 未开")
            }
        } else {
            NSLog("SHOTS 雨天行不可点")
        }
        // 回 home（详情屏「返回」；player 未收时也先试返回）
        if btn(app, "返回").exists { btn(app, "返回").tap() }
        usleep(900_000)

        // ── 副屏：搜索（输入+结果）→ 历史 → 下载 → 设置 ──
        let searchBtn = btn(app, "搜索")
        if searchBtn.exists {
            searchBtn.tap()
            _ = waitFrag(app, "搜索歌曲或歌单", timeout: 6)
                || waitFrag(app, "输入关键词搜索", timeout: 2)
            shot("readme-16-search")
            let sf = inputAt(app, 0)
            if sf.exists {
                typeInto(app, sf, "雨天")
                sleep(3)
                shot("readme-17-search-results")
            } else {
                NSLog("SHOTS search 输入框 missing")
            }
            // 搜索条 leading 钮两态（NAV03 写法）：expanded=「收起」先收
            // 建议层/清焦点，回落 collapsed 再按才是「返回」
            if btn(app, "返回").exists {
                btn(app, "返回").tap()
            } else if btn(app, "收起").exists {
                btn(app, "收起").tap()
                let bk = btn(app, "返回")
                if bk.waitForExistence(timeout: 4) {
                    bk.tap()
                } else {
                    NSLog("SHOTS search 收层后返回键未现")
                }
            } else {
                NSLog("SHOTS search 屏无返回/收起钮")
            }
            usleep(900_000)
        } else {
            NSLog("SHOTS 搜索钮 missing")
        }
        // 播放历史（quick action 卡；到达判据用「返回」键在场）
        let his = btn(app, "播放历史")
        if his.exists {
            his.tap()
            _ = btn(app, "返回").waitForExistence(timeout: 6)
            shot("readme-18-history")
            if btn(app, "返回").exists { btn(app, "返回").tap() }
            usleep(900_000)
        } else {
            NSLog("SHOTS 播放历史钮 missing")
        }
        // 本机下载（quick action 卡 → 下载管理）
        let dl = btn(app, "本机下载")
        if dl.exists {
            dl.tap()
            _ = waitFrag(app, "下载管理", timeout: 6)
                || btn(app, "返回").waitForExistence(timeout: 2)
            shot("readme-19-downloads")
            if btn(app, "返回").exists { btn(app, "返回").tap() }
            usleep(900_000)
        } else {
            NSLog("SHOTS 本机下载钮 missing")
        }
        // 设置
        let set = btn(app, "设置")
        if set.exists {
            set.tap()
            sleep(2)
            shot("readme-20-settings")
            if btn(app, "返回").exists { btn(app, "返回").tap() }
            usleep(900_000)
        } else {
            NSLog("SHOTS 设置钮 missing")
        }

        // ── 回 archives 再入详情：曲级行 ⋮ → 音源/换源菜单 ──
        if openPlaylist(app, "本地魔理菇") {
            if let rm = rowMore(app, "雨天") {
                rm.tap()
                sleep(1)
                let src = app.descendants(matching: .any).matching(
                    NSPredicate(format:
                        "label CONTAINS '音源' OR label CONTAINS '换源'"))
                    .firstMatch
                if src.exists {
                    shot("readme-21-source-menu")
                } else {
                    NSLog("SHOTS 曲级菜单无音源/换源项")
                }
                app.coordinate(withNormalizedOffset:
                    CGVector(dx: 0.5, dy: 0.3)).tap()
                usleep(500_000)
            } else {
                NSLog("SHOTS 雨天行 ⋮ missing")
            }
        } else {
            NSLog("SHOTS 再入歌单详情失败")
        }
        dump(app, tag: "readmeEnd")
        shot("readme-99-end")
    }

    // ── README-KUROMI：主题包 qq10006048（displayName「QQ 皮肤 #10006048」，
    //    库洛米紫族）激活后各屏巡扫，供 README 展示 ──
    /// 包由宿主编排预置进容器 Documents/themes/（同 S8 前置路径）；本测试仅
    /// 驱动 UI 选中并截主题生效后的各屏；末段切回「像素主题」恢复默认——
    /// 不把紫色态留给后续用例。全程防御：不达预期仅 NSLog("KUROMI ...")
    /// 续走、无 XCTAssert；恢复步骤再宽容一档。
    ///
    /// 主题包面板是 PixelBottomSheet（自底滑入，元素可不在 app.buttons）——
    /// 统一走 descendants(matching: .any)；settings 外观段在中部，tile 首屏
    /// 未必露，swipeUp 滚找。tile label 形如「主题包, <当前值>」，
    /// BEGINSWITH '主题包' 天然不撞「主题, 跟随系统」行。
    @MainActor
    private func kuromiOpenPackSheet(_ app: XCUIApplication) -> Bool {
        if btn(app, "导入主题包").exists { return true }
        let p = NSPredicate(format: "label BEGINSWITH '主题包'")
        for _ in 0...8 {
            let hits = app.descendants(matching: .any).matching(p)
            for i in 0..<min(hits.count, 8) {
                let e = hits.element(boundBy: i)
                if e.exists && e.isHittable && e.frame.minY > 60
                    && e.frame.intersects(app.windows.firstMatch.frame) {
                    e.tap()
                    sleep(2)
                    return btn(app, "导入主题包").exists
                        || kuromiSheetRow(app, "像素主题") != nil
                }
            }
            app.swipeUp()
            usleep(600_000)
        }
        NSLog("KUROMI tile「主题包」missing")
        return false
    }

    /// sheet 内选行：label CONTAINS frag 的件中取屏内可点最宽者（行体满宽；
    /// radio/徽标/「删除 …」钮皆窄件，hasPrefix「删除」再剔一道）。
    @MainActor
    private func kuromiSheetRow(_ app: XCUIApplication,
                                _ frag: String) -> XCUIElement? {
        let q = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", frag))
        var best: XCUIElement? = nil
        var bestW: CGFloat = 0
        for i in 0..<min(q.count, 12) {
            let e = q.element(boundBy: i)
            if !e.exists || !e.isHittable || e.label.hasPrefix("删除")
                || !e.frame.intersects(app.windows.firstMatch.frame) { continue }
            if e.frame.width > bestW { best = e; bestW = e.frame.width }
        }
        return best
    }

    /// 关 sheet：下滑手势，残留则 scrim 顶缘补点（同 S8 dismissSheet 路径）；
    /// 判据 = 「导入主题包」钮离场。
    @MainActor
    private func kuromiDismissSheet(_ app: XCUIApplication) {
        app.swipeDown()
        usleep(800_000)
        if btn(app, "导入主题包").exists {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.03)).tap()
            usleep(800_000)
        }
    }

    /// kuromi-01 sheet（内置像素+导入包列表）→ 激活 6048 → -02 settings 紫 →
    /// -10 home → -11 歌单 → -12 miniplayer → -13 player → -14 歌词 →
    /// -99 恢复像素。每步失败只记 NSLog 不中断。
    @MainActor
    func testKuromiThemeShots() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(6)
        ensureLoggedIn(app)   // 已登录则空转

        // ── 设置 → 主题包 sheet ──
        if btn(app, "设置").exists {
            btn(app, "设置").tap()
            sleep(2)
        } else {
            NSLog("KUROMI 设置入口 missing")
        }
        if !kuromiOpenPackSheet(app) {
            NSLog("KUROMI 主题包 sheet 未开")
            dump(app, tag: "kuromiSheet")
        }
        sleep(1)
        shot("kuromi-01-themepack-sheet")

        // ── 激活「QQ 皮肤 #10006048」（行合并 label 含 QQ 号/包名）──
        if let row = kuromiSheetRow(app, "10006048")
            ?? kuromiSheetRow(app, "QQ 皮肤") {
            row.tap()
            sleep(3)   // theme_id 落盘 + 配色/decor 重组要几帧
        } else {
            NSLog("KUROMI 「QQ 皮肤 #10006048」行 missing")
            dump(app, tag: "kuromiSheet")
        }
        // sheet 不随选中自关——收层回设置屏再截
        kuromiDismissSheet(app)
        sleep(1)
        shot("kuromi-02-settings-purple")
        if btn(app, "返回").exists { btn(app, "返回").tap() }
        sleep(1)
        sleep(2)   // home 歌单行/最近播放封面异步加载，1s 内截易抓占位符
        shot("kuromi-10-home")

        // ── 歌单详情（我喜欢）──
        if openPlaylist(app, "我喜欢") {
            sleep(4)   // 封面异步加载——openPlaylist 只等「乱序」按钮，立即截会抓到占位符
            shot("kuromi-11-playlist")
        } else {
            NSLog("KUROMI openPlaylist 我喜欢未达详情")
        }
        // 回 home 再进本地魔理菇走点播链（雨天只在本地魔理菇内）
        if btn(app, "返回").exists { btn(app, "返回").tap(); sleep(1) }
        _ = openPlaylist(app, "本地魔理菇")

        // ── 点播 → MiniPlayer → player → 歌词（同 readme-15 探页逻辑）──
        if tapTrackRow(app, "雨天") {
            var playing = false
            for _ in 0..<40 {
                sleep(1)
                if miniplayerRow(app) != nil { playing = true; break }
            }
            if playing {
                shot("kuromi-12-miniplayer")
            } else {
                NSLog("KUROMI MiniPlayer ≤40s 未上屏")
            }
            if openPlayer(app) {
                sleep(2)
                shot("kuromi-13-player")
                let ly = btn(app, "歌词")
                if ly.exists {
                    ly.tap()
                    sleep(3)
                    shot("kuromi-14-lyrics")
                    let lb = btn(app, "返回")
                    if lb.exists { lb.tap(); sleep(1) }
                } else {
                    NSLog("KUROMI 歌词钮 missing——上滑探歌词页")
                    app.swipeUp()
                    sleep(2)
                    if btn(app, "上一首").exists
                        || waitFrag(app, "歌词", timeout: 2) {
                        shot("kuromi-14-lyrics")
                        let lb = btn(app, "返回")
                        if lb.exists { lb.tap(); sleep(1) }
                    } else {
                        NSLog("KUROMI 歌词页不可得，跳过 kuromi-14")
                    }
                }
                if !dismissPlayerSwipe(app) {
                    NSLog("KUROMI player sheet 未解散")
                }
            } else {
                NSLog("KUROMI player 未开")
            }
        } else {
            NSLog("KUROMI 雨天行不可点")
        }
        // 回 home（详情屏「返回」；player 未收时也先试返回）
        if btn(app, "返回").exists { btn(app, "返回").tap() }
        usleep(900_000)

        // ── 恢复默认：重开 sheet 点「像素主题」行（宽容档——失败仅记日志）──
        var restored = false
        if btn(app, "设置").exists {
            btn(app, "设置").tap()
            sleep(2)
            if kuromiOpenPackSheet(app) {
                sleep(1)
                if let px = kuromiSheetRow(app, "像素主题")
                    ?? kuromiSheetRow(app, "像素") {
                    px.tap()
                    sleep(3)
                    restored = true
                } else {
                    NSLog("KUROMI sheet「像素主题」行 missing(恢复)")
                }
                kuromiDismissSheet(app)
                sleep(1)
            } else {
                NSLog("KUROMI 主题包 sheet 重开失败(恢复)")
            }
            if btn(app, "返回").exists { btn(app, "返回").tap() }
            sleep(1)
        } else {
            NSLog("KUROMI 设置入口 missing(恢复)")
        }
        NSLog("KUROMI 恢复像素主题=%d", restored ? 1 : 0)
        shot("kuromi-99-restore")
        dump(app, tag: "kuromiEnd")
    }
}
