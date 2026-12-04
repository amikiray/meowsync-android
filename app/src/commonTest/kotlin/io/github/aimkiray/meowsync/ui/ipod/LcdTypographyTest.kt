package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals

class LcdTypographyTest {

    @Test
    fun pixelMetrics_mapToIpodTypographySlots() {
        assertEquals(
            IpodTypography.title,
            lcdTypography(TextStyle(fontSize = 24.sp, lineHeight = 32.sp)),
        )
        assertEquals(
            IpodTypography.title,
            lcdTypography(TextStyle(fontSize = 16.sp, lineHeight = 24.sp)),
        )
        assertEquals(
            IpodTypography.body,
            lcdTypography(TextStyle(fontSize = 16.sp, lineHeight = 26.sp)),
        )
        assertEquals(
            IpodTypography.body,
            lcdTypography(TextStyle(fontSize = 12.sp, lineHeight = 18.sp)),
        )
        assertEquals(
            IpodTypography.body,
            lcdTypography(TextStyle(fontSize = 12.sp, lineHeight = 16.sp)),
        )
        assertEquals(
            IpodTypography.bodySm,
            lcdTypography(TextStyle(fontSize = 11.sp, lineHeight = 16.sp)),
        )
        assertEquals(
            IpodTypography.caption,
            lcdTypography(TextStyle(fontSize = 10.sp, lineHeight = 14.sp)),
        )
        assertEquals(
            IpodTypography.caption,
            lcdTypography(TextStyle(fontSize = 8.sp, lineHeight = 12.sp)),
        )
    }

    @Test
    fun menuStatusMedia_matchTannervMetrics() {
        assertEquals(14.sp, IpodTypography.menu.fontSize)
        assertEquals(18.67.sp, IpodTypography.menu.lineHeight)
        assertEquals(FontWeight.Bold, IpodTypography.menu.fontWeight)
        assertEquals(13.sp, IpodTypography.statusTitle.fontSize)
        assertEquals(FontWeight.Bold, IpodTypography.statusTitle.fontWeight)
        assertEquals(14.sp, IpodTypography.mediaTitle.fontSize)
        assertEquals(FontWeight.Bold, IpodTypography.mediaTitle.fontWeight)
        assertEquals(12.sp, IpodTypography.mediaSubtitle.fontSize)
        assertEquals(FontWeight.Normal, IpodTypography.mediaSubtitle.fontWeight)
        assertEquals(14.72.sp, IpodTypography.nowPlayingTitle.fontSize)
        assertEquals(FontWeight.SemiBold, IpodTypography.nowPlayingTitle.fontWeight)
        assertEquals(12.sp, IpodTypography.nowPlayingMeta.fontSize)
        assertEquals(FontWeight.SemiBold, IpodTypography.nowPlayingMeta.fontWeight)
        assertEquals(16.sp, IpodTypography.coverTitle.fontSize)
        assertEquals(FontWeight.Bold, IpodTypography.coverTitle.fontWeight)
        assertEquals(FontWeight.Medium, IpodTypography.title.fontWeight)
        assertEquals(FontWeight.Medium, IpodTypography.previewValue.fontWeight)
        assertEquals(IpodLcdFontFamily, IpodTypography.menu.fontFamily)
        assertEquals(FontFamily.Default, IpodLcdFontFamily)
    }

    @Test
    fun alreadyLcdStyles_keepIpodTypographySlot() {
        assertEquals(IpodTypography.title, lcdTypography(IpodTypography.title))
        assertEquals(IpodTypography.body, lcdTypography(IpodTypography.body))
        assertEquals(IpodTypography.bodySm, lcdTypography(IpodTypography.bodySm))
        assertEquals(IpodTypography.caption, lcdTypography(IpodTypography.caption))
        assertEquals(
            IpodTypography.caption,
            lcdTypography(
                TextStyle(
                    fontFamily = IpodLcdFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                ),
            ),
        )
    }

    @Test
    fun durationStyle_usesMonospaceAndTabularFigures() {
        assertEquals(FontFamily.Monospace, IpodTypography.duration.fontFamily)
        assertEquals("tnum", IpodTypography.duration.fontFeatureSettings)
        assertEquals(12.sp, IpodTypography.duration.fontSize)
        assertEquals(14.4.sp, IpodTypography.duration.lineHeight)
    }
}
