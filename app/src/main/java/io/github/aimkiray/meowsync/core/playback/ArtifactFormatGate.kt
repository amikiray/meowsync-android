package io.github.aimkiray.meowsync.core.playback

/**
 * android actual——现行工件面（mp3/m4a/flac/ogg/opus/webm/mkv/mp4）
 * ExoPlayer（media3）内建 extractor 全解，恒放行；wma/ape 等罕见容器
 * 若未来出现在工件面需评 ExoPlayer 扩展面（闸的实义在 iOS actual）。
 */
internal actual fun platformAudioArtifactDecodable(ext: String): Boolean = true
