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

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

struct ContentView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
    }
}
