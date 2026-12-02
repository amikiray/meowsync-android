package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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
    fun menuStatusMedia_matchClassiPodMetrics() {
        assertEquals(14.sp, IpodTypography.menu.fontSize)
        assertEquals(16.8.sp, IpodTypography.menu.lineHeight)
        assertEquals(13.sp, IpodTypography.statusTitle.fontSize)
        assertEquals(14.sp, IpodTypography.mediaTitle.fontSize)
        assertEquals(12.sp, IpodTypography.mediaSubtitle.fontSize)
        assertEquals(15.sp, IpodTypography.nowPlayingTitle.fontSize)
        assertEquals(FontFamily.SansSerif, IpodTypography.menu.fontFamily)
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
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                ),
            ),
        )
    }
}
