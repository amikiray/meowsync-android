import XCTest

/// S3 探针：CJK 输入法候选窗 + 组字串（marked text）在 Compose TextField 内的真实渲染。
/// 方法学说明：
/// - 设备键盘列表: en_US@sw=QWERTY + zh_Hans-Pinyin@sw=Pinyin（com.apple.Preferences AppleKeyboards）
/// - typeText() 走 XCUIAutomation 的文本注入路径，实测对 pinyin 不产生组字串（落字为纯 latin），
///   因此改用对软键盘「键元素逐个点按」——等效人手点键，事件必经 IME 组合管线。
/// - Next keyboard（🌐）在 en/zh 两键盘间循环，用于切到拼音盘再验证。
final class iosAppUITests: XCTestCase {

    @MainActor
    func testPinyinKeyTaps() throws {
        let app = XCUIApplication()
        app.launchEnvironment["SPIKE_SCREEN"] = "font"
        app.launchEnvironment["SPIKE_IME"] = "1"
        app.launch()
        sleep(3)

        func shot(_ name: String) {
            let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            a.lifetime = .keepAlways
            a.name = name
            add(a)
        }
        func tapKeys(_ s: String) {
            for ch in s { app.keys[String(ch)].tap(); usleep(250_000) }
        }

        // IME 输入框：a11y dump 显示该元素类型为 TextView（app.textFields 无匹配），
        // 故按 label 经 app.textViews 定位；取不到时兜底原 normalized 坐标点按（中心 y≈1062px → 354pt ≈0.405）
        let imeField = app.textViews["IME 测试输入框"]
        if imeField.exists {
            imeField.tap()
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.405)).tap()
        }
        sleep(1)
        shot("s3-kb0-focused")

        // —— 键盘 A（当前激活盘）：逐键点按 nihao
        tapKeys("nihao")
        sleep(1)
        shot("s3-kb0-marked")
        app.keys[" "].exists ? app.keys[" "].tap() : app.buttons[" "].tap() // 空格取首选/或落空格
        sleep(1)
        shot("s3-kb0-committed")

        // —— 切到键盘 B（🌐 Next keyboard）
        let globe = app.buttons["Next keyboard"]
        NSLog("S3KB globe exists=%d", globe.exists)
        if globe.exists {
            globe.tap()
            sleep(1)
            shot("s3-kb1-switched")
            tapKeys("nihao")
            sleep(1)
            shot("s3-kb1-marked")
            app.keys[" "].exists ? app.keys[" "].tap() : app.buttons[" "].tap()
            sleep(1)
            shot("s3-kb1-committed")
        }
    }
}
