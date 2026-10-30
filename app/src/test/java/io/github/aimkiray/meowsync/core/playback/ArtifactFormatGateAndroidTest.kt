package io.github.aimkiray.meowsync.core.playback

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `platformAudioArtifactDecodable` Android actual 钉测（artifact-format-gate）——
 * Android 恒放行语义直钉：webm/opus 等 iOS 不可解容器及未知串同归 true。
 * 防未来改白名单实现时 prober 测的条件断言自适应保绿、掩盖语义漂移。
 */
class ArtifactFormatGateAndroidTest {

    @Test
    fun `Android恒放行 - iOS不可解容器与未知串同归true`() {
        assertTrue(platformAudioArtifactDecodable("webm"))
        assertTrue(platformAudioArtifactDecodable("opus"))
        assertTrue(platformAudioArtifactDecodable("wma"))
    }
}
