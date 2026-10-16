package io.github.aimkiray.meowsync.ui.theme

import io.github.aimkiray.meowsync.ui.pixel.PixelDecor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * themepack-decor-v2 §3.4 成对门控第二道闸（§10.3）：[tabPairOf] 对
 * manifest `decorPaths` 再做一次双键齐查——`<slot>_normal`/`<slot>_selected`
 * 任一键缺席即整槽回落 null（兜手工改过的 manifest/半删的 decor 文件）。
 */
class TabPairOfTest {

    @Test
    fun `tabPairOf - 仅 normal 单键返回 null`() {
        val paths = mapOf("tab_library_normal" to "/packs/p1/decor/tab_library_normal.png")
        assertNull(tabPairOf(paths, PixelDecor.SLOT_TAB_LIBRARY))
    }

    @Test
    fun `tabPairOf - 双键齐返回 PixelTabIcons 对`() {
        val paths = mapOf(
            "tab_library_normal" to "/packs/p1/decor/tab_library_normal.png",
            "tab_library_selected" to "/packs/p1/decor/tab_library_selected.png",
        )
        val pair = tabPairOf(paths, PixelDecor.SLOT_TAB_LIBRARY)
        assertNotNull(pair)
        assertEquals("/packs/p1/decor/tab_library_normal.png", pair.normalPath)
        assertEquals("/packs/p1/decor/tab_library_selected.png", pair.selectedPath)
    }

    @Test
    fun `tabPairOf - 空 map 返回 null`() {
        assertNull(tabPairOf(emptyMap(), PixelDecor.SLOT_TAB_LIBRARY))
        assertNull(tabPairOf(emptyMap(), PixelDecor.SLOT_TAB_ARCHIVE))
    }

    @Test
    fun `tabPairOf - tab_archive 缺 selected 单态不发出`() {
        // archive 槽同口径：仅 normal（或仅 selected）皆不成对
        assertNull(
            tabPairOf(
                mapOf("tab_archive_normal" to "/packs/p1/decor/tab_archive_normal.png"),
                PixelDecor.SLOT_TAB_ARCHIVE,
            ),
        )
        assertNull(
            tabPairOf(
                mapOf("tab_archive_selected" to "/packs/p1/decor/tab_archive_selected.png"),
                PixelDecor.SLOT_TAB_ARCHIVE,
            ),
        )
        // 槽位键独立：archive 缺 selected 不影响 library 成对
        val paths = mapOf(
            "tab_library_normal" to "/packs/p1/decor/tab_library_normal.png",
            "tab_library_selected" to "/packs/p1/decor/tab_library_selected.png",
            "tab_archive_normal" to "/packs/p1/decor/tab_archive_normal.png",
        )
        assertNull(tabPairOf(paths, PixelDecor.SLOT_TAB_ARCHIVE))
        assertNotNull(tabPairOf(paths, PixelDecor.SLOT_TAB_LIBRARY))
    }
}
