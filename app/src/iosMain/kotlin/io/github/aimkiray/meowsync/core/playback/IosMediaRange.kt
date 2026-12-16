package io.github.aimkiray.meowsync.core.playback

internal data class IosMediaRange(val start: Long, val endExclusive: Long?) {
    val header: String get() = "bytes=$start-${endExclusive?.minus(1) ?: ""}"

    companion object {
        fun from(requested: Long, current: Long, length: Long, toEnd: Boolean): IosMediaRange? {
            if (requested < 0 || current < requested || length < 0) return null
            if (toEnd) return IosMediaRange(current, null)
            if (requested > Long.MAX_VALUE - length) return null
            val end = requested + length
            return if (current <= end) IosMediaRange(current, end) else null
        }
    }
}

internal data class IosMediaResponse(
    val total: Long,
    val bodyLength: Long,
    val seekable: Boolean,
    val eof: Boolean = false,
) {
    companion object {
        private val partial = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
        private val unsatisfied = Regex("bytes \\*/([0-9]+)", RegexOption.IGNORE_CASE)

        fun parse(
            status: Int,
            range: IosMediaRange,
            contentRange: String?,
            expectedLength: Long,
            acceptsRanges: Boolean,
        ): IosMediaResponse? = when (status) {
            200 -> if (range.start == 0L && expectedLength >= 0 && contentRange == null) {
                IosMediaResponse(expectedLength, expectedLength, acceptsRanges)
            } else null
            206 -> parsePartial(range, contentRange, expectedLength)
            416 -> unsatisfied.matchEntire(contentRange.orEmpty())?.groupValues?.get(1)?.toLongOrNull()
                ?.takeIf { range.start >= it }?.let { IosMediaResponse(it, 0, true, eof = true) }
            else -> null
        }

        private fun parsePartial(range: IosMediaRange, value: String?, expected: Long): IosMediaResponse? {
            val fields = partial.matchEntire(value.orEmpty())?.groupValues ?: return null
            val start = fields[1].toLongOrNull() ?: return null
            val last = fields[2].toLongOrNull() ?: return null
            val total = fields[3].toLongOrNull() ?: return null
            if (start != range.start || last < start || last >= total) return null
            val maxLast = minOf(range.endExclusive ?: total, total) - 1
            if (if (range.endExclusive != null) last != maxLast else last > maxLast) return null
            val length = last - start + 1
            if (expected >= 0 && expected != length) return null
            return IosMediaResponse(total, length, true)
        }
    }
}
