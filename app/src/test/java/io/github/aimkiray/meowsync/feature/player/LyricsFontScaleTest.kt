package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * §13.4 歌词字号纯逻辑测试：nextFontScale 步进/钳制/十分位归一、
 * fontScaleLabel 百分比文案、scaledLyricStyle 等比缩放——全部 JVM 直测。
 * 取值域用字面量（0.8–1.6）锁持久化契约（SettingsRepository.lyric_font_scale）。
 */
class LyricsFontScaleTest {

    // ── nextFontScale ──

    @Test
    fun `nextFontScale - 正常步进 0点1`() {
        assertEquals(1.1f, nextFontScale(1.0f, 0.1f))
        assertEquals(0.9f, nextFontScale(1.0f, -0.1f))
        assertEquals(1.0f, nextFontScale(0.9f, 0.1f))
    }

    @Test
    fun `nextFontScale - 上下界钳制 0点8 到 1点6`() {
        assertEquals(0.8f, nextFontScale(0.9f, -0.1f))
        assertEquals(0.8f, nextFontScale(0.8f, -0.1f))
        assertEquals(1.6f, nextFontScale(1.5f, 0.1f))
        assertEquals(1.6f, nextFontScale(1.6f, 0.1f))
        // 越界 delta 一次到位也钳住
        assertEquals(1.6f, nextFontScale(1.0f, 5f))
        assertEquals(0.8f, nextFontScale(1.0f, -5f))
    }

    @Test
    fun `nextFontScale - 十分位归一消 Float 累加尾差（对账 == 判等前提）`() {
        // 0.7f + 0.1f = 0.8000000119…，不归一则 DS 回射 0.8f != _ui 值
        assertEquals(0.8f, nextFontScale(0.7f, 0.1f))
        assertEquals(1.3f, nextFontScale(1.2f, 0.1f))
        // 连续步进模拟：每步都落在十分位网格上
        var v = 1.0f
        repeat(6) { v = nextFontScale(v, -0.1f) }
        assertEquals(0.8f, v)
        repeat(9) { v = nextFontScale(v, 0.1f) }
        assertEquals(1.6f, v)
    }

    @Test
    fun `nextFontScale - 到界后同向步进返回等值（VM 早退判据）`() {
        assertEquals(1.6f, nextFontScale(1.6f, 0.1f))
        assertEquals(0.8f, nextFontScale(0.8f, -0.1f))
    }

    @Test
    fun `nextFontScale - 脏值网格自愈（外部写入非十分位值一次点击归一并前进）`() {
        // DS 被绕过 VM 写入 1.05f 时，点击前进不返回 1.15f——十分位归一先把它
        // 吸回网格再步进（1.05+0.1=1.15000…→round(11.5)=12→1.2），保证 DS
        // 回射与 _ui 的 == 对账前提不被脏值击穿
        assertEquals(1.2f, nextFontScale(1.05f, 0.1f))
    }

    // ── fontScaleLabel ──

    @Test
    fun `fontScaleLabel - 百分比文案`() {
        assertEquals("100%", fontScaleLabel(1.0f))
        assertEquals("85%", fontScaleLabel(0.85f))
        assertEquals("160%", fontScaleLabel(1.6f))
        assertEquals("80%", fontScaleLabel(0.8f))
    }

    // ── scaledLyricStyle ──

    @Test
    fun `scaledLyricStyle - fontSize 与 lineHeight 等比缩放`() {
        val base = TextStyle(fontSize = 16.sp, lineHeight = 26.sp)
        val scaled = scaledLyricStyle(base, 1.25f)
        assertEquals(20.sp, scaled.fontSize)
        assertEquals(32.5.sp, scaled.lineHeight)
    }

    @Test
    fun `scaledLyricStyle - 其余属性原样保留（仅字号行高两档动）`() {
        // base 用非默认属性（Monospace/Bold/1sp 字距）——默认值断言会被
        // copy 意外丢字段时仍命中"未设置"而假绿
        val base = TextStyle(
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
        )
        val scaled = scaledLyricStyle(base, 1.4f)
        assertEquals(FontWeight.Bold, scaled.fontWeight)
        assertEquals(1.sp, scaled.letterSpacing)
        assertEquals(FontFamily.Monospace, scaled.fontFamily)
        // 缩放量本体：11 * 1.4 ≈ 15.4（浮点近等，精确值断在 copy 层面已验上面尺寸通道）
        assertEquals(11f * 1.4f, scaled.fontSize.value, 0.001f)
        assertEquals(16f * 1.4f, scaled.lineHeight.value, 0.001f)
    }
}
