package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import io.github.aimkiray.meowsync.core.util.platformMainDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * S3 进程级换服迁移临界区：`resumePendingServerSwitch`（截断续做）与
 * `OnboardingViewModel.submit`（新迁移）必须互斥——无此锁时
 * 「续做读标记 → submit 完成新迁移 → 续做按旧标记重放」会把地址翻回旧目标。
 * 锁覆盖「读标记 → flip+清域 → 清标记」全程，而非只包 [ServerSwitchJanitor.migrate]。
 */
internal val serverSwitchMigrationMutex = Mutex()

/**
 * S3 换服迁移未完成标记的「读标记 → 续做 → 清标记」唯一实现。
 *
 * 两处消费点共用本实现，避免续做逻辑分叉：
 * - `OnboardingViewModel.init`（用户再次进入 onboarding 时续做）；
 * - 壳层启动决策点 `MainActivity.onCreate` / iOS `MainViewController`
 *   （进程被杀/返回键退出后重启直接到 Home/Login、不构造 onboarding VM 的主场景）。
 *
 * `pending_server_switch_url` 非空 = 上次换服 flip 已落盘、清域可能被返回键/
 * 进程死亡截断。幂等重放「flip（写目标址 + 清 cookie）→ 全量清域 → 清标记」——
 * 清域集合与顺序完全交给 [ServerSwitchJanitor]。
 *
 * 降级：标记**读失败**按「无未完成迁移」处理并告警（不阻塞登录/不误清域）；
 * 续做失败保留标记，下次再试。协程取消照常传播。
 *
 * 线程约定（本类对调用方透明）：调用方**无需**挑选调度器，也**不得**把整段
 * 续做包在 IO/Default 上下文里——本类内部分段：
 * - 读标记落 [platformIoDispatcher]（DataStore 读不得阻塞主线程）；
 * - [ServerSwitchJanitor.migrate] 落 [platformMainDispatcher]（其 KDoc 与
 *   `QueuePlayer` 契约要求主线程：ExoPlayer 校验应用 looper、AVPlayer
 *   主线程约束）。迁移内的 DataStore/DB 写均为挂起调用，不阻塞主线程。
 */
class PendingServerSwitchResumer(
    private val settings: SettingsRepository,
    private val janitor: ServerSwitchJanitor,
    private val cookieJar: SessionCookieJar,
) {

    /**
     * 消费未完成迁移标记。
     *
     * @return true = 本次确实续做了迁移（标记被消费）；false = 无标记、
     *         标记读失败（按无标记降级）、标记非法（告警后丢弃）或续做失败
     *         （标记保留待下次重试）。
     */
    suspend fun resumePendingServerSwitch(): Boolean {
        try {
            return serverSwitchMigrationMutex.withLock {
                // 启动路径的 DataStore 读须有界且不占主线程——上游挂住时按
                // 「无标记」降级，不能把启动决策钉死在闪屏（与
                // StartServerUrlProbe 5s 同口径）。
                val pending = readPendingMarker()
                if (pending.isNullOrBlank()) return@withLock false
                // 脏标记卫句：标记须是合法 http(s) URL（serverSwitchKey 可判等
                // 形态）——否则告警并连同标记丢弃，绝不拿脏值置 server_url
                //（否则会把 base URL 翻成非法串）。
                if (serverSwitchKey(pending) == null) {
                    platformLogWarn(
                        TAG,
                        "pending server switch marker is not a valid URL; discarded",
                        IllegalStateException("invalid marker"),
                    )
                    clearPendingServerSwitch()
                    return@withLock false
                }
                // 播放器相关步骤（queueManager.clearAll → player.stop/clear）
                // 必须在主线程——见 ServerSwitchJanitor/QueuePlayer 线程约定。
                // 无标记分支不进入此处：启动路径不多付一次主线程切换。
                withContext(platformMainDispatcher) {
                    janitor.migrate {
                        settings.setServerUrl(pending)
                        cookieJar.clear()
                    }
                }
                clearPendingServerSwitch()
                true
            }
        } catch (e: CancellationException) {
            throw e    // 协程取消不可吞
        } catch (e: Throwable) {
            // 标记保留——下次启动重试（清域逐项 best-effort，标记语义是「未跑完」）
            platformLogWarn(TAG, "resume pending server switch failed; marker kept", e)
            return false
        }
    }

    /**
     * IO 上读标记（5s 上限）。null = 无标记 / 读超时 / 读失败——三者都按
     * 「无未完成迁移」降级（后两者告警），不误清域、不阻塞登录。
     */
    private suspend fun readPendingMarker(): String? = withContext(platformIoDispatcher) {
        try {
            var emitted = false
            val value = withTimeoutOrNull(READ_TIMEOUT_MS) {
                settings.pendingServerSwitch.first().also { emitted = true }
            }
            if (!emitted) {
                platformLogWarn(
                    TAG,
                    "read pending server switch marker timed out; treat as none",
                    IllegalStateException("timeout after ${READ_TIMEOUT_MS}ms"),
                )
                null
            } else {
                value
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            platformLogWarn(
                TAG,
                "read pending server switch marker failed; treat as none",
                e,
            )
            null
        }
    }

    /**
     * S3 标记清（唯一实现——OnboardingViewModel 换服路径经委托复用，不另造
     * 同构拷贝）：失败只告警——下次启动幂等重放一遍迁移（无害，仅多清一次域）。
     * 调用方须持 [serverSwitchMigrationMutex]（本文件顶部），与读/续做互斥。
     */
    internal suspend fun clearPendingServerSwitch() {
        try {
            settings.setPendingServerSwitch(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            platformLogWarn(TAG, "clear pending server switch marker failed", e)
        }
    }

    private companion object {
        const val TAG = "PendingServerSwitchResumer"
        /** 标记首值读取上限——超时按「无标记」降级，保住启动决策存活 */
        const val READ_TIMEOUT_MS = 5_000L
    }
}
