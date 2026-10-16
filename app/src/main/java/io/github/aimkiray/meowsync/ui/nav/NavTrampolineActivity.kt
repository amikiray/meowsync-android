package io.github.aimkiray.meowsync.ui.nav

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import io.github.aimkiray.meowsync.MainActivity
import io.github.aimkiray.meowsync.core.download.DownloadNotifier

/**
 * D-10 round-3 通知跳板 Activity（Android 12+ 合法 trampoline——平台限制的只是
 * broadcast/service 间接层，Activity 起 Activity 属正常导航、无 BAL）。
 *
 * 为什么需要它（U-REG6，Xiaomi HyperOS 3.0 / Android 16 实测）：
 * - media3 `setSessionActivity` 强制 activity 型 PendingIntent
 *   （`Api31.isActivity` checkArgument，broadcast PI 直接
 *   IllegalArgumentException——service onCreate 崩溃）；
 * - 通知 PI 直达 MainActivity 时，task 存活态被 delivered-to-top 吞掉
 *   （Intent 不进进程，`onNewIntent` 不达）——本跳板是独立组件、从不在栈
 *   （`noHistory`+即刻 finish），每次必走 `onCreate` 真启动。
 *
 * 投递顺序：
 * 1. `PendingNavigation.dispatchTarget` 先行——有存活 `AppScaffold`
 *    collector 即直接 navigate（热路径）；无 collector（进程存活但
 *    MainActivity 处于 icicle 重建帧，或进程已死待拉起）挂起 held
 *    槽，AppScaffold 订阅激活时 drain——即便下一步的 MainActivity
 *    投递再被 ROM 吞掉，导航也已成立；
 * 2. `startActivity(MainActivity)` 殿后——冷启/纯服务进程拉起 MainActivity，
 *    `onCreate → consumeNavigateExtra → decideStartDestination` 消费同一
 *    `navigate_to` extra 兜底起步路由。`CLEAR_TOP|SINGLE_TOP`：task 内已有
 *    实例则复用走 `onNewIntent`，否则新建——不加 `NEW_TASK`（通知 PI 已把
 *    本跳板带进 task 上下文，再加会多一次 task 切换），CLEAR_TOP 防连击
 *    时 MainActivity 实例叠栈；
 * 3. `finish` + `overridePendingTransition(0,0)`——透明主题 + 零过渡，
 *    无视觉闪烁、无回退栈残留。
 */
class NavTrampolineActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = intent.getStringExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)
        PendingNavigation.dispatchTarget(target)
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = DownloadNotifier.ACTION_NAVIGATE
                putExtra(DownloadNotifier.EXTRA_NAVIGATE_TO, target)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
        )
        finish()
        @Suppress("DEPRECATION")   // 跳板只需清零过渡动画，overrideActivityTransition 无必要
        overridePendingTransition(0, 0)
    }
}
