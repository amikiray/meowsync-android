package io.github.aimkiray.meowsync.core.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RedactUrlForLogTest {
    @Test
    fun `only the scheme label survives signed and non-proxy URLs`() {
        val sensitive = listOf("fixture-password", "fixture-path-signature", "fixture-query", "fixture-fragment")
        for (path in listOf("audio-proxy/t", "external/audio")) {
            val result = redactUrlForLog("https://user:${sensitive[0]}@cdn.test/$path/${sensitive[1]}?sig=${sensitive[2]}#${sensitive[3]}")
            assertEquals("https://[redacted]", result)
            sensitive.forEach { assertFalse(it in result) }
        }
        assertEquals("http://[redacted]", redactUrlForLog("http://10.0.0.1/fixture"))
        assertEquals("[redacted URL]", redactUrlForLog("invalid URL with fixture-secret"))
    }
}
