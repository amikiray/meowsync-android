package io.github.aimkiray.meowsync.core.playback

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `platformAudioArtifactDecodable` iOS actual 钉测（artifact-format-gate）——
 * AVPlayer/AVFoundation 原生解码面白名单：webm/ogg/opus/mkv 等不可解 →
 * false（prober 缺省闸经此把 status 携 `audioFormat=webm` 的 Ready 降
 * Absent，回落原链）；mp3/m4a/aac/flac/wav/mp4 等原生面 → true。
 */
class ArtifactFormatGateIosTest {

    @Test
    fun `iOS白名单 - 原生可解容器全放行`() {
        listOf("mp3", "m4a", "aac", "flac", "wav", "caf", "aif", "aiff", "mp4", "mov")
            .forEach { assertTrue(platformAudioArtifactDecodable(it), "$it 应可解") }
    }

    @Test
    fun `iOS白名单 - webm-ogg-opus-mkv及未知域同拒`() {
        listOf("webm", "ogg", "opus", "mkv", "unknown", "")
            .forEach { assertFalse(platformAudioArtifactDecodable(it), "'$it' 应拒") }
    }

    @Test
    fun `iOS白名单 - 大小写与空白归一`() {
        assertTrue(platformAudioArtifactDecodable(" M4A "))
        assertFalse(platformAudioArtifactDecodable(" WEBM "))
    }
}
