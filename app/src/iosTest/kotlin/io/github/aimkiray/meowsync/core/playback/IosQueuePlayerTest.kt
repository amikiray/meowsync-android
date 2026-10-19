@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.PlatformFile
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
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

    private fun newHarness(): Harness {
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
            baseUrlStore = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String = "http://localhost/"
            },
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
            serverUrlProvider = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String = "http://localhost/"
            },
            sessionCookies = cookies,
            downloadToken = { null },
            scope = CoroutineScope(Dispatchers.Main),
            player = av,
        )
        val h = Harness(player, av, locator, mutableListOf(), mutableListOf(), 0)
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
}
