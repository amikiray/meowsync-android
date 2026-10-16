package io.github.aimkiray.meowsync.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `StartDestinationCodec` 编解码：五路由字面量往返 + `login?setup` 双向 +
 * Q6 未知串兜底 `Home`（不误解码成 `Login`）。
 */
class StartDestinationCodecTest {

    @Test
    fun `encode-decode - 五路由字面量往返`() {
        val cases = listOf<Any>(
            Routes.Onboarding,
            Routes.Login(setup = false),
            Routes.Downloads,
            Routes.Player,
            Routes.Home,
        )
        for (dest in cases) {
            assertEquals(dest, StartDestinationCodec.decode(StartDestinationCodec.encode(dest)))
        }
    }

    @Test
    fun `encode - 字面量精确匹配`() {
        assertEquals("onboarding", StartDestinationCodec.encode(Routes.Onboarding))
        assertEquals("downloads", StartDestinationCodec.encode(Routes.Downloads))
        assertEquals("player", StartDestinationCodec.encode(Routes.Player))
        assertEquals("home", StartDestinationCodec.encode(Routes.Home))
        // 未列路由（如 Queue）按 else → "home" 编码
        assertEquals("home", StartDestinationCodec.encode(Routes.Queue))
    }

    @Test
    fun `encode-decode - login setup 参数双向`() {
        assertEquals(
            "login?setup=true",
            StartDestinationCodec.encode(Routes.Login(setup = true)),
        )
        assertEquals(
            "login?setup=false",
            StartDestinationCodec.encode(Routes.Login(setup = false)),
        )
        assertEquals(
            Routes.Login(setup = true),
            StartDestinationCodec.decode("login?setup=true"),
        )
        assertEquals(
            Routes.Login(setup = false),
            StartDestinationCodec.decode("login?setup=false"),
        )
        // 裸 "login"（历史写入/截断数据）按 setup=false 解码
        assertEquals(
            Routes.Login(setup = false),
            StartDestinationCodec.decode("login"),
        )
    }

    @Test
    fun `decode - 未知串兜底 Home 不误解码 Login`() {
        assertEquals(Routes.Home, StartDestinationCodec.decode("playlist/abc"))
        assertEquals(Routes.Home, StartDestinationCodec.decode("garbage"))
        assertEquals(Routes.Home, StartDestinationCodec.decode(""))
        assertEquals(Routes.Home, StartDestinationCodec.decode("logout"))
        // 前缀边界（F3）：仅 "login" 精确 / "login?" 前缀按 Login 解码——
        // "loginxyz"/"login2" 这类前缀巧合串落 Home 兜底而非误解码 Login
        assertEquals(Routes.Home, StartDestinationCodec.decode("loginxyz"))
        assertEquals(Routes.Home, StartDestinationCodec.decode("login2"))
    }
}
