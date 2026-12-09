import UIKit
import MeowSync

/**
 * iOS 应用入口（UIKit UIScene 生命周期）：
 * - `didFinishLaunching`：启动窗口内经 `warmUpIosRuntime` 完成 Koin 装配与
 *   `UNUserNotificationCenter` delegate 挂接（冷启通知 tap 不丢、后台会话重建就绪）；
 * - `configurationForConnecting`：绑定 [SceneDelegate]，由其直接把
 *   [HostingContainerViewController] 设为 `window.rootViewController`——
 *   彻底消除 SwiftUI `UIHostingController` 不转发 `childForStatusBarStyle` 的不确定性；
 * - `handleEventsForBackgroundURLSession`：后台下载会话事件回放收口。
 */
@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    /// 兜底持有窗口：覆盖从旧版 SwiftUI App 原地升级时系统恢复的遗留 UISceneSession
    /// （其持久化配置不含 SceneDelegate，UIKit 恢复旧 session 不会重调 configurationForConnecting）。
    private var fallbackWindows: [ObjectIdentifier: UIWindow] = [:]

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        IosBackgroundSessionBridgeKt.warmUpIosRuntime()
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleSceneWillConnect(_:)),
            name: UIScene.willConnectNotification,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleSceneDidDisconnect(_:)),
            name: UIScene.didDisconnectNotification,
            object: nil
        )
        return true
    }

    @objc private func handleSceneWillConnect(_ notification: Notification) {
        guard let windowScene = notification.object as? UIWindowScene else { return }
        if windowScene.delegate is SceneDelegate || !windowScene.windows.isEmpty { return }
        let window = UIWindow(windowScene: windowScene)
        window.rootViewController = HostingContainerViewController()
        fallbackWindows[ObjectIdentifier(windowScene)] = window
        window.makeKeyAndVisible()
    }

    @objc private func handleSceneDidDisconnect(_ notification: Notification) {
        guard let windowScene = notification.object as? UIWindowScene else { return }
        fallbackWindows.removeValue(forKey: ObjectIdentifier(windowScene))
    }

    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        let config = UISceneConfiguration(
            name: "Default Configuration",
            sessionRole: connectingSceneSession.role
        )
        config.delegateClass = SceneDelegate.self
        return config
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

final class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?

    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        guard let windowScene = scene as? UIWindowScene else { return }
        let window = UIWindow(windowScene: windowScene)
        window.rootViewController = HostingContainerViewController()
        self.window = window
        window.makeKeyAndVisible()
    }
}

/**
 * F-08 状态栏前景与沉浸式全屏根容器（`window.rootViewController`）：
 * - `ComposeUIViewController` 四边全屏嵌入（不锚 safeArea，inset 由 Compose 内部消费）；
 * - `preferredStatusBarStyle` 直接由 UIKit 向根 VC 查询 `darkTheme`（与 `overrideUserInterfaceStyle`
 *   完全正交，即使在默认 `system` 主题下黑机身/横屏黑边亦准确显示白字且绝不自锁 `isSystemInDarkTheme()`）；
 * - `prefersStatusBarHidden` / `prefersHomeIndicatorAutoHidden` /
 *   `preferredScreenEdgesDeferringSystemGestures` 随 `statusBarHidden` 同步；
 * - `overrideUserInterfaceStyle` 仅随 `schemeOverride`（nil→.unspecified/true→.dark/false→.light），
 *   使键盘、弹窗与系统上下文菜单跟随应用内容主题；
 * - `deinit` 注销监听器，无泄漏。
 */
final class HostingContainerViewController: UIViewController {
    private let composeVC = MainViewControllerKt.MainViewController()
    private var statusBarUnsubscribe: (() -> Void)?

    override var preferredStatusBarStyle: UIStatusBarStyle {
        IosStatusBarAppearance.shared.darkTheme ? .lightContent : .darkContent
    }

    override var prefersStatusBarHidden: Bool {
        IosStatusBarAppearance.shared.statusBarHidden
    }

    override var prefersHomeIndicatorAutoHidden: Bool {
        IosStatusBarAppearance.shared.statusBarHidden
    }

    override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge {
        IosStatusBarAppearance.shared.statusBarHidden ? [.top, .bottom] : []
    }

    override func viewDidLoad() {
        super.viewDidLoad()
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
        statusBarUnsubscribe = IosStatusBarAppearance.shared.addListener { [weak self] in
            if Thread.isMainThread {
                self?.applyAppearance()
            } else {
                DispatchQueue.main.async { [weak self] in
                    self?.applyAppearance()
                }
            }
        }
        // 注册即同步一次——兜「首帧组合 update / updateFullscreen 早于 viewDidLoad」窗口
        applyAppearance()
    }

    deinit {
        statusBarUnsubscribe?()
    }

    private func applyAppearance() {
        if let scheme = IosStatusBarAppearance.shared.schemeOverride {
            overrideUserInterfaceStyle = scheme.boolValue ? .dark : .light
        } else {
            overrideUserInterfaceStyle = .unspecified
        }
        setNeedsStatusBarAppearanceUpdate()
        setNeedsUpdateOfHomeIndicatorAutoHidden()
        setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
    }
}
