package io.github.aimkiray.meowsync.core.util

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

/** §5 全局统一 JSON 配置 */
object JsonUtil {
    @OptIn(ExperimentalSerializationApi::class)
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
    }
}
