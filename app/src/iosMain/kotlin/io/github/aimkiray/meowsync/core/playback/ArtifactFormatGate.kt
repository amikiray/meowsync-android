package io.github.aimkiray.meowsync.core.playback

/**
 * iOS actual——AVPlayer/AVFoundation 原生解码面白名单：mp3/m4a/aac/flac/
 * wav/caf/aif(f)/mp4/mov 系容器可解；webm/ogg/opus/mkv 不在解码面（外源
 * 解锁产物常出 webm/opus——短路供 /file 会 cannot open），白名单外一律
 * 判不可解 → 调用侧降 Absent 回落原链。
 */
private val IOS_DECODABLE_EXTS = setOf(
    "mp3", "m4a", "aac", "flac", "wav", "caf", "aif", "aiff", "mp4", "mov",
)

internal actual fun platformAudioArtifactDecodable(ext: String): Boolean =
    ext.trim().lowercase() in IOS_DECODABLE_EXTS
