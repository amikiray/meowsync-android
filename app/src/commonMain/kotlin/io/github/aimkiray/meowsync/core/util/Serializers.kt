package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.Artist
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToLong

/**
 * §5.4 id 字段柔性序列化：传输上 id 可能是数字或字符串，一律按 String 解码；
 * JsonNull / 非基本类型 → SerializationException。
 */
object FlexibleStringIdSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.github.aimkiray.meowsync.FlexibleStringId", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        val element = (decoder as? JsonDecoder)?.decodeJsonElement()
            ?: return decoder.decodeString()
        return when (element) {
            is JsonNull -> throw SerializationException("id must not be null")
            is JsonPrimitive -> element.content
            else -> throw SerializationException("id must be a JSON primitive, was $element")
        }
    }

    override fun serialize(encoder: Encoder, value: String) {
        encoder.encodeString(value)
    }
}

/**
 * §5.4 艺人数组兼容序列化：`[{"name":"x",…}]` 与 `["x"]` 混合元素均可。
 * 写回时统一按对象数组编码。
 */
object ArtistListSerializer : KSerializer<List<Artist>> {
    private val delegate = ListSerializer(Artist.serializer())
    private val artistFormatChars = Regex("\\p{Cf}")
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): List<Artist> {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return decoder.decodeSerializableValue(delegate)
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonArray -> element.mapNotNull { it.toArtist(jsonDecoder) }
            is JsonNull -> emptyList()
            else -> throw SerializationException("ar must be a JSON array, was $element")
        }
    }

    /** 上游脏数据清洗：剥 Cf 格式符（LRM/ZWNBSP 等）→ 空白与 "null"/"undefined" 哨兵 → null */
    private fun sanitizeName(raw: String?): String? =
        raw?.replace(artistFormatChars, "")?.trim()
            ?.takeIf { it.isNotEmpty() && it != "null" && it != "undefined" }

    // 入模前统一 sanitize——上游存在 '\u200e'+'null' 脏艺人名（LRM + 字面量 null 残渣，显示成 "null"）
    private fun JsonElement.toArtist(jsonDecoder: JsonDecoder): Artist? = when (this) {
        is JsonPrimitive -> contentOrNull?.let { Artist(name = sanitizeName(it)) }
        else -> runCatching {
            jsonDecoder.json.decodeFromJsonElement(Artist.serializer(), this)
        }.getOrNull()?.let { it.copy(name = sanitizeName(it.name)) }
    }

    override fun serialize(encoder: Encoder, value: List<Artist>) {
        encoder.encodeSerializableValue(delegate, value)
    }
}

/**
 * epoch ms 柔性序列化：契约是数字毫秒，但服务端 `sync_items.updated_at`
 * 是 SQLite 动态类型列（声明 INTEGER，TEXT 可入）——脏行一旦落库，
 * pull 直通回包会把整页解析炸掉。数字/数字串原样；SQLite
 * `'YYYY-MM-DD HH:MM:SS'`（UTC）与 ISO-8601 宽形（`T` 分隔/`.fff`/`Z|±HH:MM`）
 * 形经 `sqliteUtcMs`/`isoUtcMs` 归一到 ms；有限小数按最近毫秒取整
 *（SQLite REAL 列可混 `1.5`）；其余形态仍抛——LWW 判优值，静默塞 0
 * 会伪造最旧时间戳。
 */
private val SAFE_DOUBLE = -9.0e18..9.0e18   // roundToLong 溢出护栏（|Long|±9.22e18）

object FlexibleEpochMillisSerializer : KSerializer<Long> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.github.aimkiray.meowsync.FlexibleEpochMillis", PrimitiveKind.LONG)

    override fun deserialize(decoder: Decoder): Long {
        val element = (decoder as? JsonDecoder)?.decodeJsonElement()
            ?: return decoder.decodeLong()
        return when (element) {
            is JsonPrimitive -> {
                if (!element.isString) {
                    element.longOrNull
                        ?: element.doubleOrNull?.takeIf { it.isFinite() && it in SAFE_DOUBLE }?.roundToLong()
                        ?: throw SerializationException("epoch ms must be a finite number, was $element")
                } else {
                    val text = element.content.trim()
                    text.toLongOrNull()
                        ?: text.toDoubleOrNull()?.takeIf { it.isFinite() && it in SAFE_DOUBLE }?.roundToLong()
                        ?: sqliteUtcMs(text) ?: isoUtcMs(text)
                        ?: throw SerializationException("epoch ms must be numeric or ISO-8601, was $element")
                }
            }
            else -> throw SerializationException("epoch ms must be a JSON primitive, was $element")
        }
    }

    override fun serialize(encoder: Encoder, value: Long) {
        encoder.encodeLong(value)
    }
}

/**
 * Long 型字段的 null 宽容：服务端 SQLite 可空列（如 `sync_items.seq`
 * 迁移补列前的存量行）直通回包会打出 `"seq":null`——`explicitNulls=false`
 * 只兜「键缺席」，显式 null 仍进本 serializer。水位线语义下 null→0
 *（0 永远赢不了任何 since 比较，语义=无水位），非空非数仍抛。
 */
object NullAsZeroLongSerializer : KSerializer<Long> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.github.aimkiray.meowsync.NullAsZeroLong", PrimitiveKind.LONG)

    override fun deserialize(decoder: Decoder): Long {
        val element = (decoder as? JsonDecoder)?.decodeJsonElement()
            ?: return decoder.decodeLong()
        return when (element) {
            JsonNull -> 0L
            is JsonPrimitive -> element.longOrNull
                ?: element.doubleOrNull?.takeIf { it.isFinite() && it in SAFE_DOUBLE }?.roundToLong()
                ?: throw SerializationException("long must be integral, was $element")
            else -> throw SerializationException("long must be a JSON primitive, was $element")
        }
    }

    override fun serialize(encoder: Encoder, value: Long) {
        encoder.encodeLong(value)
    }
}
