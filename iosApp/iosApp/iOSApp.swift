import SwiftUI
import UIKit
import MeowSync

/**
 * P5a AppDelegate 接线：
 * - `didFinishLaunching`：启动窗口内经 `warmUpIosRuntime`（Kotlin 侧
 *   runCatching 护界的 startIosKoin——装配失败不炸进程，由
 *   MainViewController 重探降级）完成 Koin 装配——UNUserNotificationCenter
 *   delegate（IosDownloadNotifier）要求在该窗口内挂接，否则冷启通知 tap 的
 *   `didReceiveNotificationResponse` 被系统丢弃；同时完成后台会话重建前提
 *   （DI 图就位，`handleEvents` 回调取 bean 即得）。startIosKoin 幂等——
 *   ContentView 首帧的 MainViewController() 复用同图。
 * - `handleEventsForBackgroundURLSession`：后台下载会话事件回放收口——转调
 *   Kotlin 导出函数（identifier 不匹配/装配失败时由其内部直调
 *   completionHandler，系统 C 回调不丢）。
 */
class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        IosBackgroundSessionBridgeKt.warmUpIosRuntime()
        return true
    }

    func application(
        _ application: UIApplication,
        handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        IosBackgroundSessionBridgeKt.handleBackgroundUrlSessionEvents(
            identifier: identifier,
            completionHandler: completionHandler
        )
    }
}

/**
 * F-08 兜底通道状态：Kotlin 桥 `IosStatusBarAppearance` 的 @Published 镜像——
 * `.preferredColorScheme(schemeOverride)` 覆写宿主 traitCollection.
 * userInterfaceStyle → 状态栏/键盘外观随应用主题（强制深色 → lightContent
 * 白字、强制浅色 → darkContent 深字）；nil=随系统（`isSystemInDarkTheme`
 * 读真系统值、无自锁）。与容器 `preferredStatusBarStyle` 同源同值、永不互斥。
 */
final class StatusBarTheme: ObservableObject {
    @Published var schemeOverride: ColorScheme? = nil
    @Published var dark: Bool = false
}

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
    @StateObject private var statusBarTheme = StatusBarTheme()

    var body: some Scene {
        WindowGroup {
            // F-08：SwiftUI 默认将 representable 约束进 safeArea → 顶底白条；
            // ignoresSafeArea 全边放开，Compose 接管全屏绘制（inset 语义由
            // AppScaffold 单层消费，底衬 pxBg+扫描线透到状态栏/导航区）。
            ContentView()
                .ignoresSafeArea()
                // F-08 兜底通道：祖先链不转发 childViewControllerForStatusBarStyle
                // 时的保险（UIHostingController 转发非 API 承诺）——覆写宿主
                // traitCollection.userInterfaceStyle，子树含键盘/UIAlertController/
                // 系统上下文菜单随强制主题。
                .preferredColorScheme(statusBarTheme.schemeOverride)   // nil=随系统
                .onAppear {
                    let bridge = IosStatusBarAppearance.shared
                    bridge.addListener {
                        DispatchQueue.main.async {
                            statusBarTheme.dark = bridge.darkTheme
                            statusBarTheme.schemeOverride =
                                bridge.schemeOverride.map { $0.boolValue ? .dark : .light }
                        }
                    }
                    // 注册即读——兜「首次组合先于 onAppear」的首帧值
                    statusBarTheme.dark = bridge.darkTheme
                    statusBarTheme.schemeOverride =
                        bridge.schemeOverride.map { $0.boolValue ? .dark : .light }
                }
        }
    }
}

struct ContentView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        HostingContainerViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
    }
}

/**
 * F-08 状态栏前景收口容器：Compose VC 作子 VC 嵌入、约束四边填满——
 * `preferredStatusBarStyle` 读 `IosStatusBarAppearance.shared.darkTheme`
 * （Kotlin `SystemBarAppearanceEffect` 校写的真值）答 light/darkContent；
 * `viewDidLoad` 挂 `addListener` → `setNeedsStatusBarAppearanceUpdate`
 * （写值不推 UIKit，App 内切主题须沿回调即时翻转）。
 * 兜底通道：容器自身 `overrideUserInterfaceStyle` 随 `schemeOverride`
 * （nil→.unspecified/true→.dark/false→.light）——traitCollection 沿 VC
 * 层级带 Compose 子树及自其弹出的键盘/UIAlertController/系统上下文菜单
 * 随应用强制主题；system 模式 nil 不覆写、随系统。
 * `childForStatusBarStyle` 保持 nil 默认——容器自答、不问子 VC；
 * `Info.plist` 不加 `UIViewControllerBasedStatusBarAppearance`（缺省 true=VC 制）。
 */
final class HostingContainerViewController: UIViewController {
    private let composeVC = MainViewControllerKt.MainViewController()

    override var preferredStatusBarStyle: UIStatusBarStyle {
        IosStatusBarAppearance.shared.darkTheme ? .lightContent : .darkContent
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        // 子 VC 全约束嵌入（约束锚在容器 view 而非 safeAreaLayoutGuide——
        // Compose 须画到屏缘，inset 由 Scaffold 内部消费）
        addChild(composeVC)
        composeVC.view.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(composeVC.view)
        NSLayoutConstraint.activate([
            composeVC.view.topAnchor.constraint(equalTo: view.topAnchor),
            composeVC.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            composeVC.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            composeVC.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
        ])
        composeVC.didMove(toParent: self)
        IosStatusBarAppearance.shared.addListener { [weak self] in
            self?.applySchemeOverride()
            self?.setNeedsStatusBarAppearanceUpdate()
        }
        // 注册即读——兜「组合期 update 先于 viewDidLoad 注册」的首帧值
        applySchemeOverride()
    }

    /// schemeOverride（KotlinBoolean?）→ overrideUserInterfaceStyle：
    /// nil→.unspecified（随系统）/true→.dark/false→.light
    private func applySchemeOverride() {
        if let scheme = IosStatusBarAppearance.shared.schemeOverride {
            overrideUserInterfaceStyle = scheme.boolValue ? .dark : .light
        } else {
            overrideUserInterfaceStyle = .unspecified
        }
    }
}
