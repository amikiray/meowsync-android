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
}
