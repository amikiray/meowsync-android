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

// ── 封面缺失取证（临时）：队列快照恢复 current=如愿（无 al.picUrl）──
// MiniPlayer 展开 player 屏截图 → 跳下一首（普通朋友，有 al）对比。
final class CoverReproTests: XCTestCase {

    @MainActor
    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.lifetime = .keepAlways
        a.name = name
        add(a)
    }

    @MainActor
    private func btn(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        let p = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let e = app.buttons.matching(p).firstMatch
        if e.exists { return e }
        return app.descendants(matching: .any).matching(p).firstMatch
    }

    @MainActor
    func testCoverRepro() throws {
        let app = XCUIApplication()
        app.launch()
        sleep(7)
        shot("cov-10-home")
        // 最近播放卡「如愿」：卡合并 label 含「如愿, 王菲」，y 在 header 下 220 内
        let header = app.staticTexts.matching(
            NSPredicate(format: "label BEGINSWITH '最近播放'")).firstMatch
        var tapped = false
        if header.exists {
            let hy = header.frame.maxY
            for i in 0..<min(app.buttons.count, 40) {
                let b = app.buttons.element(boundBy: i)
                if !b.exists || !b.isHittable { continue }
                let f = b.frame
                if f.minY >= hy - 8 && f.minY < hy + 240 && b.label.contains("如愿") {
                    NSLog("COVTREE tap recent card=%@", b.label)
                    b.tap(); tapped = true; break
                }
            }
        }
        NSLog("COVTREE recent-card-tapped=%d", tapped ? 1 : 0)
        sleep(4)
        shot("cov-11-player-ruyuan")
        NSLog("COVTREE done")
    }
}
