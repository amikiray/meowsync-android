package io.github.aimkiray.meowsync.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * F-01 回归：`ExoQueuePlayer.refreshItem` 换源须真重建 MediaSource——
 * media3 1.8.0 下同实例 `replaceMediaItem` 命中 `canUpdateMediaItem` 三比对
 * （uri/imageDurationMs/customCacheKey）全等的原位字段写快路，旧实现空转。
 * 修复 = customCacheKey 单调轮换判 false 落慢路原子重建 + refreshDepth 事件闸
 * 吞窗内自产事件（灭 REPEAT_ONE 掩蔽瞬态 transition 与 pwr 双写 F-03）。
 *
 * 钉测面：计数 `MediaSource.Factory` 证明 `createMediaSource` 恰 +1（同线程
 * 同步执行，断言确定）；`Timeline.getUidOfPeriod`（Pair(holderUid,…)，holder
 * 重建则 uid 必变）证 holder/source 真换；不 prepare——纯 timeline 操作零异步。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ExoQueuePlayerRefreshItemTest {

    private lateinit var factory: CountingMediaSourceFactory
    private lateinit var player: ExoPlayer
    private lateinit var queuePlayer: ExoQueuePlayer

    // refreshItem 路径不经 mapper——最小 fake 即可（FakeLocalFileLocator 在 commonTest）
    private val mapper = MediaItemMapper(
        object : ServerUrlStore {
            override fun currentHttpUrl() = null
        },
        DownloadedCoverIndex(FakeLocalFileLocator(), flowOf(emptyList()), TestScope()),
    )

    private fun item(id: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri("meowsync://resolve/$id")
        .build()

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        factory = CountingMediaSourceFactory(DefaultMediaSourceFactory(context))
        player = ExoPlayer.Builder(context).setMediaSourceFactory(factory).build()
        queuePlayer = ExoQueuePlayer(player, mapper)
    }

    @After
    fun tearDown() {
        player.release()
    }

    @Test
    fun `T1 refreshItem 真重建——period uid 变更且工厂恰加一`() {
        player.setMediaItems(listOf(item("t1"), item("t2"), item("t3")))
        player.seekTo(1, 0)
        val uid0 = player.currentTimeline.getUidOfPeriod(1)

        queuePlayer.refreshItem(1)

        // 入列 3 + 重建 1：慢路 createMediaSources 同线程同步计数
        assertEquals(4, factory.createCount)
        assertNotEquals(uid0, player.currentTimeline.getUidOfPeriod(1))
        // 工厂收到的重建 item：携新 customCacheKey，URI/mediaId 不变
        val rebuilt = factory.items.last()
        assertTrue(rebuilt.localConfiguration?.customCacheKey != null)
        assertEquals("meowsync://resolve/t2", rebuilt.localConfiguration?.uri.toString())
        assertEquals("t2", rebuilt.mediaId)
    }

    @Test
    fun `T2 refreshItem 保位保态——下标、位置、意图、队列不变`() {
        player.setMediaItems(listOf(item("t1"), item("t2"), item("t3")))
        player.seekTo(1, 1234)
        player.playWhenReady = true

        queuePlayer.refreshItem(1)

        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(1234L, player.currentPosition)
        assertTrue(player.playWhenReady)
        assertEquals(3, player.mediaItemCount)
        assertEquals("t2", player.getMediaItemAt(1).mediaId)
    }

    @Test
    fun `T3 refreshItem 非 current 与越界 no-op`() {
        player.setMediaItems(listOf(item("t1"), item("t2"), item("t3")))
        player.seekTo(1, 0)
        val uid0 = player.currentTimeline.getUidOfPeriod(0)
        val uid2 = player.currentTimeline.getUidOfPeriod(2)
        val pos = player.currentPosition

        queuePlayer.refreshItem(0)
        queuePlayer.refreshItem(2)
        queuePlayer.refreshItem(3)
        queuePlayer.refreshItem(-1)

        assertEquals(3, factory.createCount)
        assertEquals(uid0, player.currentTimeline.getUidOfPeriod(0))
        assertEquals(uid2, player.currentTimeline.getUidOfPeriod(2))
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(pos, player.currentPosition)
    }

    @Test
    fun `T4 refreshItem REPEAT_ONE 下无异下标 transition——事件闸吞掩蔽瞬态`() {
        player.setMediaItems(listOf(item("t1"), item("t2"), item("t3")))
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.seekTo(1, 500)
        val transitions = mutableListOf<Int>()
        var stateCallbacks = 0
        queuePlayer.listener = object : QueuePlayerListener {
            override fun onItemTransition(newIndex: Int) {
                transitions += newIndex
            }

            override fun onStateChanged() {
                stateCallbacks++
            }
        }

        queuePlayer.refreshItem(1)

        // 返回点恒落 index（REPEAT_ONE 掩蔽窗首仅内部瞬态，seekTo 已归位）
        assertEquals(1, player.currentMediaItemIndex)
        // 契约定：无 ≠index transition；闸下窗内零回调外发
        assertTrue(transitions.none { it != 1 })
        assertTrue(transitions.isEmpty())
        assertEquals(0, stateCallbacks)
    }

    @Test
    fun `T5 refreshItem 连刷两次仍各自重建——serial 防快路回落`() {
        player.setMediaItems(listOf(item("t1"), item("t2"), item("t3")))
        player.seekTo(1, 0)
        val uid0 = player.currentTimeline.getUidOfPeriod(1)

        queuePlayer.refreshItem(1)
        val uid1 = player.currentTimeline.getUidOfPeriod(1)
        queuePlayer.refreshItem(1)
        val uid2 = player.currentTimeline.getUidOfPeriod(1)

        // 三采样两两不等——第二刷不因键相等回落 canUpdate 快路
        assertNotEquals(uid0, uid1)
        assertNotEquals(uid1, uid2)
        assertNotEquals(uid0, uid2)
        assertEquals(5, factory.createCount)
    }

    /** 计数包装：记 `createMediaSource` 次数与收到的 MediaItem，配置 setter 透传 delegate */
    private class CountingMediaSourceFactory(
        private var delegate: MediaSource.Factory,
    ) : MediaSource.Factory {
        var createCount = 0
            private set
        val items = mutableListOf<MediaItem>()

        override fun createMediaSource(mediaItem: MediaItem): MediaSource {
            createCount++
            items += mediaItem
            return delegate.createMediaSource(mediaItem)
        }

        override fun getSupportedTypes(): IntArray = delegate.getSupportedTypes()

        override fun setDrmSessionManagerProvider(
            drmSessionManagerProvider: DrmSessionManagerProvider,
        ): MediaSource.Factory {
            delegate = delegate.setDrmSessionManagerProvider(drmSessionManagerProvider)
            return this
        }

        override fun setLoadErrorHandlingPolicy(
            loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
        ): MediaSource.Factory {
            delegate = delegate.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            return this
        }
    }
}
