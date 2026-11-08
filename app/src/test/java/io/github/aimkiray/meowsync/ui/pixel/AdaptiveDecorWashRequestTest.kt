package io.github.aimkiray.meowsync.ui.pixel

import android.graphics.Bitmap
import coil3.request.bitmapConfig
import coil3.size.Size
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * release 实机崩溃回归钉（`Software rendering doesn't support hardware
 * bitmaps`——coil3 Android 默认解 HARDWARE config 位图，往软件
 * ImageBitmap canvas 重绘即抛）：[decorSampleRequest] 必须钉死
 * 「64px 小图 + ARGB_8888 软件位图」——前者省解码内存（采样均值不需
 * 大图），后者是崩溃修复本体。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class AdaptiveDecorWashRequestTest {

    @Test
    fun `decorSampleRequest - 64px 软件位图采样链`() = runTest {
        val request = decorSampleRequest(
            RuntimeEnvironment.getApplication(),
            "/data/themes/pack/player_theme_bg.png",
        )
        // Path 按值判等（与 rememberDecorPainter 的 coil 模型判等同口径）
        assertEquals("/data/themes/pack/player_theme_bg.png".toPath(), request.data)
        assertEquals(Size(64, 64), request.sizeResolver.size())
        assertEquals(Bitmap.Config.ARGB_8888, request.bitmapConfig)
    }
}
