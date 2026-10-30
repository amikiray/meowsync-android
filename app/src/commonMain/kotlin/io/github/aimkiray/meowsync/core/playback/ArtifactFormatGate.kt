package io.github.aimkiray.meowsync.core.playback

/**
 * 工件容器格式平台可解码闸（artifact-format-gate）——`null` 语义在调用
 * 侧处理（域缺=无证据放行）；本函数只答「该扩展名本平台可解否」。
 * ext 入参先 `trim().lowercase()` 归一（服务端契约已小写，防御向）。
 */
internal expect fun platformAudioArtifactDecodable(ext: String): Boolean
