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
 * F-08 兜底通道 + iPod 沉浸式全屏状态：Kotlin 桥 `IosStatusBarAppearance` 的 @Published 镜像。
 * - `windowSchemeOverride`：强制主题下跟随状态栏背景明暗（`darkTheme`），确保 iPod 浅色 LCD +
 *   黑色机身/黑边等跨轴组合状态栏字色可读；system 模式下为 nil，不覆写宿主 traitCollection，
 *   防止 `isSystemInDarkTheme()` 自锁。
 * - `statusBarHidden`：iPod 全屏显示开关状态，驱动 SwiftUI `.statusBar(hidden:)` 与 iOS 16+
 *   `.persistentSystemOverlays` / `.defersSystemGestures`。
 * - 构造期单次订阅并在 `deinit` 注销，避免 `.onAppear` 重入导致全局单例监听器泄漏。
 */
final class StatusBarTheme: ObservableObject {
    @Published var windowSchemeOverride: ColorScheme? = nil
    @Published var statusBarHidden: Bool = false
    private var unsubscribe: (() -> Void)?

    init() {
        let bridge = IosStatusBarAppearance.shared
        sync(from: bridge)
        unsubscribe = bridge.addListener { [weak self] in
            DispatchQueue.main.async {
                self?.sync(from: IosStatusBarAppearance.shared)
            }
        }
    }

    deinit {
        unsubscribe?()
    }

    private func sync(from bridge: IosStatusBarAppearance) {
        windowSchemeOverride = bridge.windowSchemeOverride.map { $0.boolValue ? .dark : .light }
        statusBarHidden = bridge.statusBarHidden
    }
}

private struct IpodFullscreenOverlayModifier: ViewModifier {
    let hidden: Bool

    func body(content: Content) -> some View {
        if #available(iOS 16.0, *) {
            content
                .persistentSystemOverlays(hidden ? .hidden : .automatic)
                .defersSystemGestures(on: hidden ? [.top, .bottom] : [])
        } else {
            content
        }
    }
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
                .preferredColorScheme(statusBarTheme.windowSchemeOverride)   // nil=随系统
                .statusBar(hidden: statusBarTheme.statusBarHidden)
                .modifier(IpodFullscreenOverlayModifier(hidden: statusBarTheme.statusBarHidden))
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
 * F-08 状态栏前景与沉浸式全屏收口容器：Compose VC 作子 VC 嵌入、约束四边填满——
 * - `preferredStatusBarStyle` 读 `IosStatusBarAppearance.shared.darkTheme` 答 light/darkContent；
 * - `prefersStatusBarHidden` / `prefersHomeIndicatorAutoHidden` /
 *   `preferredScreenEdgesDeferringSystemGestures` 随 `statusBarHidden` 同步；
 * - `overrideUserInterfaceStyle` 随 `schemeOverride`（nil→.unspecified/true→.dark/false→.light），
 *   使键盘/UIAlertController/系统上下文菜单随 LCD/内容主题，而不影响外层状态栏对比度；
 * - `deinit` 注销监听器，避免容器重建泄漏。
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
        statusBarUnsubscribe = IosStatusBarAppearance.shared.addListener { [weak self] in
            DispatchQueue.main.async {
                guard let self else { return }
                self.applySchemeOverride()
                self.setNeedsStatusBarAppearanceUpdate()
                self.setNeedsUpdateOfHomeIndicatorAutoHidden()
                self.setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
            }
        }
        // 注册即读——兜「组合期 update 先于 viewDidLoad 注册」的首帧值
        applySchemeOverride()
    }

    deinit {
        statusBarUnsubscribe?()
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
