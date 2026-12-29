@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.PlatformFile
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.AVFAudio.AVAudioPlayer
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.asset
import platform.AVFoundation.currentItem
import platform.AVFoundation.pause
import platform.AVFoundation.playImmediatelyAtRate
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Foundation.timeIntervalSince1970

/**
 * `IosQueuePlayer`（AVPlayer 实现）行为测试——K/N `iosSimulatorArm64Test`
 * 独立二进制内跑真 AVPlayer；`file://` 终链经 `FakeLocalFileLocator` +
 * NSTemporaryDirectory 临时 WAV 落盘，不走网络。
 *
 * 线程模型：`resolveSlot`/`withContext(Dispatchers.Main)` 把物化段投递到主
 * dispatch 队列——K/N test 二进制无主 RunLoop 常驻泵，故用 [await] 手动驱
 * `CFRunLoop`（顺带排空主 dispatch 队列——resolve 物化/通知回调执行点）。
 * 注入 scope 用 `Dispatchers.Main`（生产 DI 同约定「主线程亲和」）。
 *
 * **环境实测边界（simctl spawn 裸进程，非 .app 宿主）**：
 * - `AVPlayerItem.status` 恒落定 `Failed`：`AVFoundationErrorDomain -11800`
 *   / underlying `NSOSStatusErrorDomain -12746`
 *   （`kCMClockError_InvalidParameter`——AVPlayer 音频时钟/播放管线在无宿主
 *   app 上下文进程内起不来）。同文件同进程 `AVAudioPlayer` 可解
 *   （duration=0.2s）→ 文件/格式无罪，`file://` 装载链（resolve→AVURLAsset
 *   →AVPlayerItem→replaceCurrentItem）全程真实走通，`currentItem` 正常物化。
 * - `ReadyToPlay`/真播/DidPlayToEnd 自然推进在本环境**不可达**——真机
 *   follow-up；失败面（status→Failed 经 100ms 轮询对账→`handleLoadedItemFailure`
 *   →ENDED+`lastPlaybackError`）在本环境确定性触发，正好覆盖 status 轮询对账链。
 * - K/N ObjC 包装同例判定：每次 `player.currentItem` 产新 Kotlin 实例
 *   （实测 `selfIdentity=false`）——item「同例」断言一律 `==`/`!=`
 *   （isEqual→指针相等），`===`/`!==` 对 ObjC 对象不可靠（IosQueuePlayer
 *   内同例判定已同源修正）。
 */
class IosQueuePlayerTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-1", "测试歌单")

    private fun item(trackId: String, queueId: Long) = QueueItem(
        queueId = queueId,
        seq = queueId,
        track = Track(id = trackId, name = "song-$trackId"),
        source = src,
    )

    private fun items(vararg trackIds: String) =
        trackIds.mapIndexed { i, id -> item(id, (i + 1).toLong()) }

    // ── 装配（全部走真实类型 + commonTest 复用 fake）──

    private class Harness(
        val player: IosQueuePlayer,
        val av: AVPlayer,
        val locator: FakeLocalFileLocator,
        val api: FakeMeowSyncApi,
        val resolver: StreamUrlResolver,
        val server: FakeServerUrlProvider,
        val cookies: SessionCookies,
        val transitions: MutableList<Int>,
        val repeatModes: MutableList<Int>,
        var stateChanges: Int,
    ) {
        fun listener() = object : QueuePlayerListener {
            override fun onItemTransition(newIndex: Int) {
                transitions += newIndex
            }
            override fun onStateChanged() {
                stateChanges++
            }
            override fun onRepeatModeChanged(mode: Int) {
                repeatModes += mode
            }
        }
    }

    private fun newHarness(base: String = "http://localhost/"): Harness {
        val server = FakeServerUrlProvider(base)
        val api = FakeMeowSyncApi()
        val locator = FakeLocalFileLocator()
        val defaults = checkNotNull(NSUserDefaults(suiteName = "IosQueuePlayerTest")) {
            "NSUserDefaults suite 不可用"
        }
        val resolver = StreamUrlResolver(
            music = MusicRepository(api, JsonUtil.json),
            downloads = locator,
            settings = SettingsRepository(FakePrefsDataStore(), KeyValueStore(defaults)),
            connectivity = FakeConnectivityObserver(online = true),
            registry = TrackRegistry(),
            baseUrlStore = server,
            prober = testArtifactProber(api, server),
        )
        val cookies = SessionCookies(
            store = object : CookieStore {
                override fun load(): String? = null
                override fun save(serialized: String?) {}
            },
            nowMs = { 0L },
        )
        val av = AVPlayer()
        val player = IosQueuePlayer(
            resolver = resolver,
            serverUrlProvider = server,
            sessionCookies = cookies,
            downloadToken = { null },
            scope = CoroutineScope(Dispatchers.Main),
            player = av,
        )
        val h = Harness(player, av, locator, api, resolver, server, cookies, mutableListOf(), mutableListOf(), 0)
        player.listener = h.listener()
        return h
    }

    // ── RunLoop 泵（主 dispatch 队列排空——`withContext(Dispatchers.Main)` 续段执行点）──

    private fun pump(seconds: Double) {
        CFRunLoopRunInMode(kCFRunLoopDefaultMode, seconds, false)
    }

    private fun await(timeoutSec: Double = 10.0, condition: () -> Boolean): Boolean {
        val deadline = NSDate().timeIntervalSince1970 + timeoutSec
        while (NSDate().timeIntervalSince1970 < deadline) {
            pump(0.05)
            if (condition()) return true
        }
        return condition()
    }

    // ── file:// 终链落盘（最小 RIFF/WAVE PCM16 mono 静音——afinfo/afplay 验证可解）──

    private fun writeSilentWav(name: String, seconds: Double = 0.2, sampleRate: Int = 8000): String {
        val numSamples = (seconds * sampleRate).toInt()
        val dataSize = numSamples * 2
        val path = "${NSTemporaryDirectory()}$name.wav"
        FileSystem.SYSTEM.write(path.toPath()) {
            writeUtf8("RIFF"); writeIntLe(36 + dataSize); writeUtf8("WAVE")
            writeUtf8("fmt "); writeIntLe(16); writeShortLe(1); writeShortLe(1)
            writeIntLe(sampleRate); writeIntLe(sampleRate * 2)
            writeShortLe(2); writeShortLe(16)
            writeUtf8("data"); writeIntLe(dataSize)
            write(ByteArray(dataSize))
        }
        return path
    }

    private fun Harness.localWav(trackId: String, name: String): String {
        val path = writeSilentWav(name)
        locator.audioFiles[trackId] = PlatformFile(path)
        return path
    }

    /** 物化 item 的终链 URL（`AVURLAsset.URL`）——验证 resolve 产出正确 file:// 链 */
    private fun AVPlayerItem?.assetUrl(): String? =
        ((this?.asset) as? AVURLAsset)?.URL?.absoluteString

    // ── 环境探针（非断言门槛——打印本环境 AVPlayer 实况，留档工具链边界）──

    @Test
    fun `env probe - 裸进程 AVPlayer 管线边界实测`() {
        val path = writeSilentWav("probe")
        // 进程内判别器：不经 mediaserverd——能建则文件可读+格式有效
        val ap = runCatching {
            AVAudioPlayer(NSURL.fileURLWithPath(path), null, null)
        }.getOrNull()
        println("ENV AVAudioPlayer=${ap != null} duration=${ap?.duration}")
        assertTrue(ap != null, "AVAudioPlayer 无法解析 WAV（测试资产本身问题）")

        val p = AVPlayer()
        val item = AVPlayerItem.playerItemWithAsset(
            AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null),
        )
        p.replaceCurrentItemWithPlayerItem(item)
        // 状态必落定（Failed 或 ReadyToPlay）——裸进程实测恒 Failed(-12746)
        assertTrue(
            await { item.status == AVPlayerItemStatusReadyToPlay || item.status == AVPlayerItemStatusFailed },
            "raw item 状态未落定",
        )
        println("ENV raw status=${item.status} err=${item.error?.localizedDescription}")
        // 本探针不硬判 ReadyToPlay——环境边界如实记录（-12746 即已知受限态）
    }

    // ── 行为用例（簿记+物化+终链+意图位——本环境确定性可达）──

    @Test
    fun `setQueue - 建立槽位表并落定逻辑索引与 transition 上报`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b"); h.localWav("file_c", "c")
        h.player.setQueue(items("file_a", "file_b", "file_c"), startIndex = 1, startPositionMs = 0)

        assertEquals(1, h.player.currentIndex)          // 逻辑索引同步落定（物化可滞后）
        assertEquals(listOf(1), h.transitions)           // activateAndReport 边沿上报
        assertTrue(h.stateChanges > 0)
        // file:// 终链经 resolver 物化（Main 泵投递）→ AVPlayerItem 装载
        assertTrue(await { h.av.currentItem != null }, "item 未物化")
        // 物化项终链=file_b 的 file:// URL——resolve→buildPlayerItem 全链实证
        assertTrue(
            h.av.currentItem.assetUrl()?.endsWith("/b.wav") == true,
            "物化终链非 file_b.wav: ${h.av.currentItem.assetUrl()}",
        )
        h.player.release()
    }

    @Test
    fun `setQueue - 空队列清槽且索引 -1`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        await { h.av.currentItem != null }
        h.player.setQueue(emptyList(), 0, 0)
        assertEquals(-1, h.player.currentIndex)
        assertTrue(h.av.currentItem == null)
        assertEquals(QueuePlayer.STATE_IDLE, h.player.playbackState)
        h.player.release()
    }

    @Test
    fun pauseKeepsNewestSeekTargetUntilItsCompletion() {
        val h = newHarness()
        try {
            val completions = mutableListOf<(Boolean) -> Unit>()
            h.player.issueLoadedSeek = { _, completion -> completions += completion }
            h.localWav("file_a", "a")
            h.player.play()
            h.player.setQueue(items("file_a"), 0, 60)
            assertTrue(await { completions.size == 1 })
            assertEquals(60L, h.player.positionMs)

            h.player.seekToPosition(120)
            h.player.pause()
            assertEquals(120L, h.player.positionMs)

            completions[0](false)
            pump(0.05)
            assertEquals(120L, h.player.positionMs)

            val events = h.stateChanges
            completions[1](true)
            assertTrue(await { h.player.positionMs != 120L })
            assertTrue(h.stateChanges > events)
        } finally {
            h.player.release()
        }
    }

    @Test
    fun `seekToIndex - 切换逻辑索引并重物化目标槽`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b")
        h.player.setQueue(items("file_a", "file_b"), 0, 0)
        await { h.av.currentItem != null }
        val first = h.av.currentItem

        h.player.seekToIndex(1, 0)
        assertEquals(1, h.player.currentIndex)
        assertEquals(listOf(0, 1), h.transitions)
        // 新物化项换装：同例判定用 `!=`（isEqual）——`!==` 对 ObjC 包装不可靠
        assertTrue(
            await { h.av.currentItem != null && h.av.currentItem != first },
            "槽 1 未物化",
        )
        assertTrue(
            h.av.currentItem.assetUrl()?.endsWith("/b.wav") == true,
            "槽 1 终链非 b.wav: ${h.av.currentItem.assetUrl()}",
        )
        h.player.release()
    }

    @Test
    fun `insertItems - 前插平移逻辑索引不重物化当前项`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b"); h.localWav("file_x", "x")
        h.player.setQueue(items("file_a", "file_b"), 1, 0)
        await { h.av.currentItem != null }
        val current = h.av.currentItem

        h.player.insertItems(0, items("file_x").let { listOf(it[0].copy(queueId = 99, seq = 99)) })
        assertEquals(2, h.player.currentIndex)            // 簿记平移
        assertTrue(h.av.currentItem == current)           // 当前项物化保持（同 ObjC 例）
        // 前插使 logicalIndex 位移→Impl 上报 transition(2)（ExoPlayer
        // PLAYLIST_CHANGED 同口径——索引位移即媒体项转移）
        assertTrue(h.transitions.contains(2), "索引平移未上报: ${h.transitions}")
        h.player.release()
    }

    @Test
    fun `removeItems - 移除当前项同格新项顶替`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b"); h.localWav("file_c", "c")
        h.player.setQueue(items("file_a", "file_b", "file_c"), 1, 0)
        await { h.av.currentItem != null }

        h.player.removeItems(1, 1)                        // 移除 current(file_b) → file_c 顶替同格
        assertEquals(1, h.player.currentIndex)
        assertTrue(h.transitions.contains(1))
        assertTrue(await { h.av.currentItem != null }, "顶槽未物化")
        assertTrue(
            h.av.currentItem.assetUrl()?.endsWith("/c.wav") == true,
            "顶槽终链非 c.wav: ${h.av.currentItem.assetUrl()}",
        )
        h.player.release()
    }

    @Test
    fun `moveItem - 拖后项到前位逻辑索引跟随平移`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b"); h.localWav("file_c", "c")
        h.player.setQueue(items("file_a", "file_b", "file_c"), 0, 0)
        await { h.av.currentItem != null }
        val current = h.av.currentItem

        h.player.moveItem(2, 1)                           // file_c 提到 file_b 前——current 仍 file_a
        assertEquals(0, h.player.currentIndex)
        assertTrue(h.av.currentItem == current)           // 当前项保护：不重载
        h.player.release()
    }

    @Test
    fun `playPauseStop - 意图位与停止面簿记`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")

        h.player.play()
        assertTrue(h.player.playWhenReady)                // 意图位（纯簿记）
        h.player.pause()
        assertFalse(h.player.playWhenReady)
        assertFalse(h.player.isPlaying)                   // 裸进程 AVPlayer 恒非播
        h.player.stop()
        assertEquals(QueuePlayer.STATE_IDLE, h.player.playbackState)
        assertTrue(h.av.currentItem == null)              // stop 卸载物化项
        h.player.release()
    }

    /**
     * 失败面对账（本环境确定性路径）：item `status`→Failed 经 100ms
     * `scheduleStatusPoll`→`reconcileAndEmit`→`handleLoadedItemFailure`
     * →`slot.failed`→ENDED+`lastPlaybackError`——status 轮询链的端到端验证。
     * （真机 item 可播时不走本支——ReadyToPlay/DidPlayToEnd 属真机 follow-up。）
     */
    @Test
    fun `failure - 物化失败面经轮询对账落 ENDED 记 lastErr`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")
        assertTrue(
            await { h.av.currentItem?.status == AVPlayerItemStatusFailed },
            "item 未进 Failed（本环境预期确定性失败）",
        )
        // 失败面：status Failed 边沿→对账→槽 failed→ENDED+错误面
        assertTrue(await { h.player.lastPlaybackError != null }, "失败面未记录")
        assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)
        h.player.release()
    }

    /**
     * I3 钉测（本环境确定性路径）：物化失败槽（`slot.failed` → 派生 ENDED
     * 死链，`ended` 位未置、currentItem 仍占位已死）上 `play()` 必须走
     * `activate` 重激活重解析——原缺陷是直走 `currentItem != null` 支对死
     * item `playImmediatelyAtRate` 静默不动（假恢复）。
     * 断言点：play() 返回同步沿——死 item 卸下、粘性错误面清零、
     * pendingResolve→BUFFERING（重解析已起）；泵后主队列落新物化项
     * （与死 item 不同例）。
     */
    @Test
    fun `play - 失败槽重激活重解析而非死链静默`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")
        assertTrue(
            await { h.player.lastPlaybackError != null },
            "失败面未记录（本环境 item 恒 Failed）",
        )
        assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)

        h.player.play()
        // 同步沿断言（不经泵）：activate 已卸死 item + 清粘性错误面 +
        // pendingResolve→BUFFERING——若误走 applyPlayWhenReady 支则全不满足
        assertNull(h.player.lastPlaybackError, "重激活未清粘性错误面")
        assertEquals(QueuePlayer.STATE_BUFFERING, h.player.playbackState)
        assertTrue(h.av.currentItem == null, "死 item 未卸载")
        // 泵主队列 → resolveSlot 重解析 → 新物化项落地
        //（死 item 卸下已由上行同步沿断言覆盖；K/N 下 `!==` 对 ObjC
        // 包装不可靠——每取 currentItem 产新 Kotlin 例，不比同例）
        assertTrue(
            await { h.av.currentItem != null },
            "失败槽未重物化（重激活未走通）",
        )
        h.player.release()
    }

    /**
     * F2 钉测：移除队尾当前项 → ENDED 不顶替（对齐 ExoPlayer removeMediaItem
     * 当前队尾契约与 `onItemDidEnd` REPEAT_OFF 队尾分支）——旧行为是夹取
     * 激活别项续播。确定性断言：无同下标后继→不激活（泵后 `currentItem`
     * 仍 null——若走 activate 支 file_a 会物化落地）、簿记夹到新末位、
     * ENDED 态经 `emitStateChanged` 上报。item 恒 Failed 的本环境不影响：
     * 失败面对账也不顶替，与 ENDED 落点同态但断言点（不物化+夹位）正交。
     */
    @Test
    fun `removeItems - 队尾当前项移除落 ENDED 不顶替`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b")
        h.player.setQueue(items("file_a", "file_b"), 1, 0)
        assertTrue(await { h.av.currentItem != null }, "队尾 item 未物化")
        h.transitions.clear()

        h.player.removeItems(1, 1)                     // 移除 current(file_b=队尾)
        assertEquals(0, h.player.currentIndex)          // 簿记夹到新末位
        assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)
        assertTrue(h.transitions.contains(0))
        // 不顶替关键证据：泵后仍无物化项（若误走 activate 支 file_a 会落地）
        pump(0.3)
        assertTrue(h.av.currentItem == null, "队尾当前项移除不应顶替激活")
        assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)
        h.player.release()
    }

    /**
     * F3 iOS 侧钉测：REPEAT_ALL 队尾自然播完回卷 `activate(0, 0)`——经真
     * `DidPlayToEnd` 通知投递驱动 `onItemDidEnd`（观测按 `object=item`
     * 同例注册，投递 currentItem 即命中；本环境 item status 恒 Failed 不
     * 影响——通知支只验 `item==loadedItem`+`idx==logicalIndex`，不看
     * status；终链死信自愈门对本 WAV 不命中）。
     */
    @Test
    fun `DidPlayToEnd - REPEAT_ALL 队尾自然完回卷激活 index0`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b")
        h.player.setQueue(items("file_a", "file_b"), 1, 0)
        assertTrue(await { h.av.currentItem != null }, "队尾 item 未物化")
        val tailItem = h.av.currentItem
        h.player.repeatMode = QueuePlayer.REPEAT_ALL
        h.transitions.clear()

        NSNotificationCenter.defaultCenter.postNotificationName(
            AVPlayerItemDidPlayToEndTimeNotification, tailItem,
        )
        assertTrue(
            await { h.player.currentIndex == 0 && h.transitions.contains(0) },
            "REPEAT_ALL 队尾自然完未回卷: idx=${h.player.currentIndex} t=${h.transitions}",
        )
        // 回卷落地：slot0 未物化过 → activate(0,0) 解析物化 file_a
        assertTrue(
            await { h.av.currentItem.assetUrl()?.endsWith("/a.wav") == true },
            "回卷终链非 a.wav: ${h.av.currentItem.assetUrl()}",
        )
        h.player.release()
    }

    /**
     * B1 钉测（iOS 播放器层兜底支）：ENDED 态 `play()` 回队首
     * `activate(0, 0)`——对照 `QueueManager.playOrRestartEnded`（commonTest
     * QM 层钉测）与 `ExoQueuePlayer.play()` ENDED 分支（`seekTo(0,0)`）；
     * 本支防 `QueuePlayer.play()` 直调漏网（双兜底同口径）。经真
     * `DidPlayToEnd` 投递置 `ended` 位（REPEAT_OFF 队尾）；`ended` 为内部
     * 位，以其落地必走的 `emitStateChanged→onStateChanged` 计数边沿作已
     * 处理证据（本环境 item status 恒 Failed 会抢先把 `playbackState` 推到
     * ENDED 派生面——只看派生态会把失败面误判成 `ended` 置位）。
     * 断言点：play() 后逻辑索引归 0、`pendingResolve`→BUFFERING、泵后队首
     * a.wav 物化（误走尾曲原位重播则终链为 b.wav）；回队首须经
     * `activateAndReport` 上抛 `onItemTransition(0)`——QM `currentIndex`
     * 回写与 queueId 边沿（退避作废检出等）依此触发（SHOULD 修复钉：
     * 旧 `activate(0,0)` 静默漏报）。
     */
    @Test
    fun `play - ENDED 态回队首激活 index0`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b")
        h.player.setQueue(items("file_a", "file_b"), 1, 0)
        assertTrue(await { h.av.currentItem != null }, "队尾 item 未物化")
        val tailItem = h.av.currentItem

        val stateChangesBefore = h.stateChanges
        NSNotificationCenter.defaultCenter.postNotificationName(
            AVPlayerItemDidPlayToEndTimeNotification, tailItem,
        )
        // `ended` 置位证据=onItemDidEnd 队尾分支的 emitStateChanged（计数边沿）
        assertTrue(
            await { h.stateChanges > stateChangesBefore },
            "DidPlayToEnd 未对账落地",
        )
        assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)
        assertEquals(1, h.player.currentIndex)

        h.player.play()
        // 同步沿：activate(0,0) 已换逻辑索引 + 卸死 item 起解析→BUFFERING
        assertEquals(0, h.player.currentIndex)
        assertEquals(QueuePlayer.STATE_BUFFERING, h.player.playbackState)
        // SHOULD 修复钉：回队首经 activateAndReport——index 变边上抛
        // onItemTransition(0)（旧 activate(0,0) 静默漏报，QM currentIndex
        // 回写与 queueId 边沿无触发面）
        assertEquals(0, h.transitions.lastOrNull(), "ENDED play 回队首未上报 transition")
        // 泵后队首物化落地（误走尾曲原位重播支则终链为 b.wav）
        assertTrue(
            await { h.av.currentItem.assetUrl()?.endsWith("/a.wav") == true },
            "ENDED play 未回队首物化 a.wav: ${h.av.currentItem.assetUrl()}",
        )
        h.player.release()
    }

    /**
     * F-02 反例钉（R-queue-cluster ⑤-漏报 ii）：`removeItems` 删队尾当前项、
     * 夹位落在**滞留 `slot.failed` 槽**上时，结构性 ENDED（`ended` 位置位）
     * 不得被 `endedIsFailure` 误判为失败派生——否则 QueueManager 误留
     * `shouldBePlaying`（detach→attach 陈旧意图回放/`retryCurrent` 门误放行）。
     *
     * 场景（本环境确定性可达——物化 item status 恒 Failed）：
     * slot0 激活物化 → status Failed 轮询对账 → `slot.failed` + 失败派生
     * ENDED（`endedIsFailure==true` 前置锚）；`seekToIndex(1)` 换到 slot1
     *（`noteFailureAndSkip` 跳曲等价——结构编辑不复位 slot0.failed）；
     * `removeItems(1,1)` 删队尾当前项 → `ended=true` + `logicalIndex` 夹回
     * 滞留失败的 slot0——`ended` 位 ENDED 恒按自然播完清。
     */
    @Test
    fun `removeItems - 队尾当前项夹位滞留失败槽 结构性ENDED非失败派生`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b")
        h.player.setQueue(items("file_a", "file_b"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "slot0 未物化")
        // 前置锚：slot0 失败面落定 → 失败派生 ENDED（滞留位供值侧先证立）
        assertTrue(
            await { h.player.endedIsFailure },
            "slot0 失败面未立（本环境 item 恒 Failed——确定性路径）",
        )
        assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)

        // 换到 slot1——slot0.failed 滞留（仅 activate/startTerminalLinkHeal 复位）
        h.player.seekToIndex(1, 0)
        assertEquals(1, h.player.currentIndex)
        assertTrue(await { h.av.currentItem != null }, "slot1 未物化")

        h.player.removeItems(1, 1)                     // 删队尾当前项 → 夹位 slot0 + ended
        assertEquals(0, h.player.currentIndex)
        assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)
        // 钉点：结构性 ENDED 归因不读滞留 slot.failed——非失败派生
        assertFalse(
            h.player.endedIsFailure,
            "结构性 ENDED 被滞留 slot.failed 误判为失败派生",
        )
        h.player.release()
    }

    @Test
    fun `repeatMode - 簿记直存与边沿上抛`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        h.player.repeatMode = QueuePlayer.REPEAT_ONE
        assertEquals(QueuePlayer.REPEAT_ONE, h.player.repeatMode)
        assertEquals(listOf(QueuePlayer.REPEAT_ONE), h.repeatModes)
        // 同值写由 setter 守卫吸收——ExoPlayer/FakeQueuePlayer 同口径不上抛
        h.player.repeatMode = QueuePlayer.REPEAT_ONE
        assertEquals(listOf(QueuePlayer.REPEAT_ONE), h.repeatModes)
        h.player.repeatMode = QueuePlayer.REPEAT_OFF
        assertEquals(QueuePlayer.REPEAT_OFF, h.player.repeatMode)
        assertEquals(listOf(QueuePlayer.REPEAT_ONE, QueuePlayer.REPEAT_OFF), h.repeatModes)
        h.player.release()
    }

    /**
     * §5.2 换源重物化：非 current **未物化**下标纯 no-op——槽无物化账可清，
     * 下次激活自然重解（物化产物/播放位零扰动）。已物化非 current 槽的清账
     * 支由下方 F-01 用例钉。
     */
    @Test
    fun `refreshItem - 非 current 下标 no-op 物化项不动`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b")
        h.player.setQueue(items("file_a", "file_b"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")
        val current = h.av.currentItem

        h.player.refreshItem(1)                          // slot1 非 current → no-op
        pump(0.3)
        assertEquals(0, h.player.currentIndex)
        assertTrue(h.av.currentItem == current, "非 current 刷新扰动了物化项")
        h.player.release()
    }

    /**
     * §5.2 换源重物化：物化槽作废→`activate(forceRefresh)` 重解析装载——
     * 同步沿旧 item 卸下 + pendingResolve→BUFFERING；泵后新物化项落地
     *（file:// 终链重打同一 WAV——产物不同例）；位置簿记（pendingSeekMs）
     * 与 `playWhenReady` 意图全程不动。
     */
    @Test
    fun `refreshItem - 物化槽重解析原位复原 意图位不动`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")
        val first = h.av.currentItem
        h.player.play()
        assertTrue(h.player.playWhenReady)
        val posBefore = h.player.positionMs

        h.player.refreshItem(0)
        // 同步沿：旧物化卸下 + 重解析起（BUFFERING）——playWhenReady 意图未动
        assertTrue(h.player.playWhenReady, "refreshItem 间隙改写 playWhenReady")
        assertEquals(QueuePlayer.STATE_BUFFERING, h.player.playbackState)
        assertTrue(h.av.currentItem == null, "旧物化项未卸下")
        // 位置簿记：解析在途读 pendingSeekMs——原位簿记保留
        assertEquals(posBefore, h.player.positionMs)
        // 泵后新物化项落地（resolve→buildPlayerItem 全链重走）
        assertTrue(await { h.av.currentItem != null }, "重解析未物化")
        assertTrue(
            h.av.currentItem != first,
            "重物化未换底层 item（仍是旧物化产物）",
        )
        assertTrue(
            h.av.currentItem.assetUrl()?.endsWith("/a.wav") == true,
            "重解终链非 a.wav: ${h.av.currentItem.assetUrl()}",
        )
        assertTrue(h.player.playWhenReady)
        h.player.release()
    }

    /**
     * §5.2 世代闸：连发两次 refreshItem——第一发在途 resolve 被 `activate`
     * 世代 bump + `resolveSlot` 的 slot.resolveJob cancel 作废，落地的是
     * 末发物化（防陈旧 resolve 回盖新槽）。
     */
    @Test
    fun `refreshItem - 连发在途解析世代作废 末发落地`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")

        h.player.refreshItem(0)
        h.player.refreshItem(0)                          // 再发——作废第一发落地权
        assertEquals(QueuePlayer.STATE_BUFFERING, h.player.playbackState)
        assertTrue(await { h.av.currentItem != null }, "末发重解析未物化")
        assertTrue(
            h.av.currentItem.assetUrl()?.endsWith("/a.wav") == true,
            "末发终链非 a.wav: ${h.av.currentItem.assetUrl()}",
        )
        h.player.release()
    }

    /**
     * F-01 钉测（曾激活→切走→绑定→切回全链）：`refreshItem` 对**已物化非
     * current 槽**清物化账（`playerItem`/`terminalUri`/`linkHealed` 等归
     * 「未物化」初态）——不 activate、零播放扰动；切回时走 resolve 支重解
     * 而非复用滞留旧 item（旧实现非 current 纯 no-op，槽缓存让旧终链跨切歌
     * 滞留 → 绑定后整会话回放旧链）。
     * 断言面：`debugSlotAccounts` 探视缝（Slot 私有——playerItem 在场位是
     * 「物化账已清」的确定性判据，不依赖本环境 item status 恒 Failed 的
     * 时序）。
     */
    @Test
    fun `refreshItem - 曾激活非当前槽清物化账 切回重解`() {
        val h = newHarness()
        h.localWav("file_a", "a"); h.localWav("file_b", "b")
        h.player.setQueue(items("file_a", "file_b"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "slot0 未物化")
        val itemA = h.av.currentItem
        assertEquals(true, h.player.debugSlotAccounts(0)?.first, "slot0 物化账前置锚")

        h.player.seekToIndex(1, 0)                        // 切走——slot0 物化滞留
        assertTrue(
            await { h.av.currentItem != null && h.av.currentItem != itemA },
            "slot1 未物化",
        )
        val itemB = h.av.currentItem
        assertEquals(true, h.player.debugSlotAccounts(0)?.first, "slot0 物化滞留确证")

        val transitionsBefore = h.transitions.size
        h.player.refreshItem(0)                           // 绑定 → 非 current 清物化支
        // F-01 钉：物化账清（旧实现此处滞留 → 切回复用旧链）
        assertEquals(
            false, h.player.debugSlotAccounts(0)?.first,
            "非 current 已物化槽未清账——旧终链滞留",
        )
        // 零播放扰动：逻辑索引/在播项不动、无 transition 上报
        assertEquals(1, h.player.currentIndex)
        assertTrue(h.av.currentItem == itemB, "非 current 清账扰动了在播项")
        assertEquals(transitionsBefore, h.transitions.size, "清物化支不应发 transition")

        h.player.seekToIndex(0, 0)                        // 切回——物化账已清走 resolve 支
        assertTrue(await { h.av.currentItem != null }, "切回未重物化")
        assertTrue(
            h.av.currentItem != itemA,
            "切回复用了滞留物化项（旧链整会话回放）",
        )
        assertTrue(
            h.av.currentItem.assetUrl()?.endsWith("/a.wav") == true,
            "切回终链非 a.wav: ${h.av.currentItem.assetUrl()}",
        )
        h.player.release()
    }

    /**
     * F-03 钉测：refresh 腿产物**不**消费自愈预算——`linkHealed` 与
     * `forceRefresh` 解耦（旧实现 `slot.linkHealed = forceRefresh` 使 refresh
     * 落地的新链被标 healed，其携 401/403/404 死信时 `handleLoadedItemFailure`
     * 的 `!linkHealed` 门拦死 P6① 自愈——vault 滑动 TTL 场景恰是自愈腿
     * 设计对象）。本断言直接钉落地账（自愈可达性由 `!linkHealed` 蕴含）。
     */
    @Test
    fun `refreshItem - refresh 产物 linkHealed 不落 自愈预算全新`() {
        val h = newHarness()
        h.localWav("file_a", "a")
        h.player.setQueue(items("file_a"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")

        h.player.refreshItem(0)                           // refresh 腿 forceRefresh=true
        assertTrue(await { h.av.currentItem != null }, "重物化未落地")
        assertEquals(
            false, h.player.debugSlotAccounts(0)?.third,
            "refresh 产物误标 linkHealed——新链死信时自愈预算被吃空",
        )
        h.player.release()
    }

    /**
     * F-05 补钉：数值 id 曲走 `song_url` 正缓存链（file:// 不入缓存钉不住
     * forceRefresh）——`refreshItem`→`activate(forceRefresh=true)` 经
     * `resolve(forceRefresh)` 先逐出正缓存再重打上游：handler 计数即
     * 「逐出正缓存重打」语义的可观测面。
     */
    @Test
    fun `refreshItem - forceRefresh 逐出正缓存重打 song_url`() {
        val h = newHarness()
        var songUrlCalls = 0
        h.api.neteaseHandler = { _, params ->
            songUrlCalls++
            songUrlBody(songItem(params["id"] ?: "0", url = "http://127.0.0.1:1/audio/x.mp3"))
        }
        h.player.setQueue(items("42"), 0, 0)
        assertTrue(await { h.av.currentItem != null }, "item 未物化")
        assertEquals(1, songUrlCalls)                     // 首次物化打入正缓存

        h.player.refreshItem(0)
        assertTrue(await { h.av.currentItem != null }, "重物化未落地")
        // forceRefresh 语义钉：正缓存项被逐出 → 上游重打（命中则计数不涨）
        assertEquals(2, songUrlCalls, "forceRefresh 未逐出正缓存重打")
        h.player.release()
    }

    @Test
    fun `in flight resolution cannot land after a same origin deployment change`() = assertStaleResolution { h ->
        h.server.url = "http://127.0.0.1:1/new/"
    }

    @Test
    fun `in flight resolution cannot land after a generation only change`() = assertStaleResolution { h ->
        h.cookies.beginServerSwitch()
        h.cookies.finishServerSwitch()
    }

    private fun assertStaleResolution(change: (Harness) -> Unit) {
        val h = newHarness("http://127.0.0.1:1/old/")
        val resume = CompletableDeferred<Unit>()
        var entered = false
        h.api.neteaseHandler = { _, params ->
            entered = true
            resume.await()
            songUrlBody(songItem(params.getValue("id"), url = "/downloads/old.mp3"))
        }
        try {
            h.player.setQueue(items("42"), 0, 0)
            assertTrue(await { entered })
            change(h)
            resume.complete(Unit)
            assertTrue(await { h.player.playbackState != QueuePlayer.STATE_BUFFERING })
            assertNull(h.av.currentItem)
            assertEquals(Triple(false, true, false), h.player.debugSlotAccounts(0))
        } finally {
            h.player.release()
        }
    }

    @Test
    fun `prewarm cache and late redirect are not reused after credential generation changes`() {
        val h = newHarness("http://127.0.0.1:1/deployment/")
        val resolution = h.player.mediaResolution
        var songUrlCalls = 0
        h.api.neteaseHandler = { _, params ->
            val number = ++songUrlCalls
            songUrlBody(songItem(params.getValue("id"), url = "/downloads/$number.mp3"))
        }
        // Exercise the same pinned snapshot/cache-write APIs as neighbor prewarm, with no HTTP client.
        var outcome: Result<Unit>? = null
        val job = CoroutineScope(Dispatchers.Main).launch {
            outcome = runCatching {
                val oldContext = resolution.capture()
                val prewarm = resolution.snapshot("42", oldContext)
                assertTrue(h.resolver.resolve(prewarm).uri.endsWith("/downloads/1.mp3"))
                h.resolver.notePrefetchedStream("42", "/downloads/redirect-old.mp3", prewarm)
                assertTrue(resolution.resolve("42", oldContext).uri.endsWith("/downloads/redirect-old.mp3"))

                h.cookies.beginServerSwitch()
                h.cookies.finishServerSwitch()
                val current = resolution.capture()
                assertFalse(resolution.isCurrent(oldContext))
                assertTrue(resolution.resolve("42", current).uri.endsWith("/downloads/2.mp3"))
                h.resolver.notePrefetchedStream("42", "/downloads/redirect-late.mp3", prewarm)
                assertTrue(resolution.resolve("42", current).uri.endsWith("/downloads/2.mp3"))
                assertEquals(2, songUrlCalls)
            }
        }
        try {
            assertTrue(await { outcome != null })
            checkNotNull(outcome).getOrThrow()
        } finally {
            job.cancel()
            h.player.release()
        }
    }

    // ── Deep review regressions (#10-6, #10-7, #10-9, #10-10) ──

    @Test
    fun `statusPoll - 空队列与停播态零100ms唤醒`() {
        val h = newHarness()
        try {
            assertFalse(h.player.isStatusPollActiveForTest, "空队列不得启动 100ms 状态轮询")
            h.localWav("file_a", "a")
            h.player.setQueue(items("file_a"), 0, 0)
            assertTrue(await { h.player.lastPlaybackError != null }, "失败面未落定")
            // 失败终态收敛后 100ms 轮询自动停止
            assertTrue(await { !h.player.isStatusPollActiveForTest }, "终态后 100ms 轮询未停止")
            h.player.clear()
            assertFalse(h.player.isStatusPollActiveForTest, "clear 后不得保留 100ms 轮询")
        } finally {
            h.player.release()
        }
    }

    @Test
    fun `removeItems - REPEAT_ALL 删队尾当前项回卷 index0 多项移除落 from`() {
        val h = newHarness()
        try {
            h.localWav("file_a", "a")
            h.localWav("file_b", "b")
            h.localWav("file_c", "c")
            h.localWav("file_d", "d")
            h.player.repeatMode = QueuePlayer.REPEAT_ALL
            h.player.setQueue(items("file_a", "file_b"), 1, 0)
            assertTrue(await { h.av.currentItem != null }, "队尾未物化")
            h.transitions.clear()

            // REPEAT_ALL 下删队尾当前项 → 回卷 index 0 激活 file_a（非落 ENDED）
            h.player.removeItems(1, 1)
            assertEquals(0, h.player.currentIndex)
            assertTrue(h.transitions.contains(0))
            assertTrue(
                await { h.av.currentItem.assetUrl()?.endsWith("/a.wav") == true },
                "REPEAT_ALL 删队尾应回卷物化 a.wav: ${h.av.currentItem.assetUrl()}",
            )

            // 多项移除包含 currentIndex：slots=[a,b,c,d], cur=2(c), removeItems(1, 2) 移除 b,c →
            // 剩余 [a,d]，后继 d 滑入 from=1（旧逻辑按 old=2 误判队尾落 ENDED）
            h.player.repeatMode = QueuePlayer.REPEAT_OFF
            h.player.setQueue(items("file_a", "file_b", "file_c", "file_d"), 2, 0)
            assertTrue(await { h.av.currentItem.assetUrl()?.endsWith("/c.wav") == true })
            h.player.removeItems(1, 2)
            assertEquals(1, h.player.currentIndex)
            assertTrue(
                await { h.av.currentItem.assetUrl()?.endsWith("/d.wav") == true },
                "多项移除应激活 from=1 处的 d.wav: ${h.av.currentItem.assetUrl()}",
            )
        } finally {
            h.player.release()
        }
    }

    @Test
    fun `seekCurrentToEnd - 立即落 STATE_ENDED 且非失败派生且未就绪项不滞留 loadedSeek`() {
        val h = newHarness()
        try {
            h.localWav("file_a", "a")
            h.player.setQueue(items("file_a"), 0, 0)
            assertTrue(await { h.av.currentItem != null })
            h.player.seekCurrentToEnd()
            assertEquals(QueuePlayer.STATE_ENDED, h.player.playbackState)
            assertFalse(h.player.endedIsFailure)
            assertFalse(h.player.playWhenReady)
            assertFalse(h.player.hasPendingLoadedSeekForTest, "未就绪或已结束项不得滞留 loadedSeek")
        } finally {
            h.player.release()
        }
    }

    @Test
    fun `REPEAT_ONE DidPlayToEnd - 等 seekToTime0 完成后再续播`() {
        val h = newHarness()
        try {
            val completions = mutableListOf<(Boolean) -> Unit>()
            var playCalls = 0
            h.player.issueLoadedSeek = { _, completion -> completions += completion }
            h.player.playAtRate = { rate ->
                playCalls++
                h.av.playImmediatelyAtRate(rate)
            }
            h.localWav("file_a", "a")
            h.player.repeatMode = QueuePlayer.REPEAT_ONE
            h.player.play()
            h.player.setQueue(items("file_a"), 0, 0)
            assertTrue(await { h.av.currentItem != null && completions.size == 1 })
            // 释放初始 loadSlot seek(0)
            completions[0](true)
            pump(0.05)

            // 模拟 AVPlayer 在 EOF 停播并重置计数，验证 seek(0) 完成前不得抢跑续播
            h.av.pause()
            val playCallsBeforeEof = playCalls
            val loaded = h.av.currentItem
            NSNotificationCenter.defaultCenter.postNotificationName(
                AVPlayerItemDidPlayToEndTimeNotification,
                loaded,
            )
            assertTrue(await { completions.size == 2 }, "REPEAT_ONE EOF 应发起 seek(0)")
            pump(0.05)
            assertEquals(
                playCallsBeforeEof,
                playCalls,
                "seekToTime(0) 完成前不得触发 playImmediatelyAtRate",
            )
            assertEquals(0f, h.av.rate, 0.0001f, "seekToTime(0) 完成前 AVPlayer 应维持暂停")

            val changesBefore = h.stateChanges
            completions[1](true)
            assertTrue(await { playCalls == playCallsBeforeEof + 1 && h.stateChanges > changesBefore })
        } finally {
            h.player.release()
        }
    }

    @Test
    fun `resetAfterMediaServicesReset - 清缓存并原地重载当前项`() {
        val h = newHarness()
        try {
            h.localWav("file_a", "a")
            h.player.play()
            h.player.setQueue(items("file_a"), 0, 0)
            assertTrue(await { h.av.currentItem != null })
            val oldItem = h.av.currentItem

            h.player.resetAfterMediaServicesReset(reloadCurrent = true)
            assertTrue(h.av.currentItem == null, "reset 应立即卸载失效 item")
            assertEquals(QueuePlayer.STATE_BUFFERING, h.player.playbackState)
            assertTrue(await { h.av.currentItem != null && h.av.currentItem != oldItem }, "reset 应重载新 item")
        } finally {
            h.player.release()
        }
    }

    // ── song_url fake 响应（与 StreamUrlResolverCacheTest 同形）──

    private fun songUrlBody(vararg items: SongUrlItem): JsonObject =
        JsonUtil.json.parseToJsonElement(
            JsonUtil.json.encodeToString(SongUrlResponse(200, items.toList())),
        ).jsonObject

    private fun songItem(id: String, url: String? = null) = SongUrlItem(id = id, url = url)
}
