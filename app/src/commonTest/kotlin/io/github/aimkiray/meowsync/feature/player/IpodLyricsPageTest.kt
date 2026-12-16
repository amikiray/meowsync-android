package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.text.font.FontWeight
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.ui.ipod.IpodWheelRotation
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IpodLyricsPageTest {

    // ── ipodLyricsContentKind ──

    @Test
    fun contentKind_emptyLinesWhileLoading_isLoading() {
        assertEquals(
            IpodLyricsContentKind.Loading,
            ipodLyricsContentKind(loading = true, lineCount = 0, synced = false),
        )
    }

    @Test
    fun contentKind_emptyLinesNotLoading_isEmpty() {
        assertEquals(
            IpodLyricsContentKind.Empty,
            ipodLyricsContentKind(loading = false, lineCount = 0, synced = false),
        )
    }

    @Test
    fun contentKind_emptyLinesEvenWhenSynced_isEmpty() {
        // synced=true with zero lines cannot occur via the repo chain, but the
        // state machine must degrade to Empty rather than render a blank list.
        assertEquals(
            IpodLyricsContentKind.Empty,
            ipodLyricsContentKind(loading = false, lineCount = 0, synced = true),
        )
    }

    @Test
    fun contentKind_syncedWithLines_isSynced() {
        assertEquals(
            IpodLyricsContentKind.Synced,
            ipodLyricsContentKind(loading = false, lineCount = 42, synced = true),
        )
    }

    @Test
    fun contentKind_unsyncedWithLines_isPlain() {
        assertEquals(
            IpodLyricsContentKind.Plain,
            ipodLyricsContentKind(loading = false, lineCount = 7, synced = false),
        )
    }

    @Test
    fun contentKind_hotReloadKeepsPreviousLines_notLoading() {
        // Binding/rematch hot reloads set loading=true while previous lines are
        // still present — the body must keep showing lyrics, not flash the loader.
        assertEquals(
            IpodLyricsContentKind.Synced,
            ipodLyricsContentKind(loading = true, lineCount = 30, synced = true),
        )
        assertEquals(
            IpodLyricsContentKind.Plain,
            ipodLyricsContentKind(loading = true, lineCount = 5, synced = false),
        )
    }

    // ── ipodLyricFollowSuppressed ──

    @Test
    fun followSuppressed_insideWindow_isTrue() {
        assertTrue(ipodLyricFollowSuppressed(suppressedUntilMs = 10_000L, nowMs = 9_999L))
    }

    @Test
    fun followSuppressed_atWindowEnd_isFalse() {
        assertFalse(ipodLyricFollowSuppressed(suppressedUntilMs = 10_000L, nowMs = 10_000L))
    }

    @Test
    fun followSuppressed_pastWindow_isFalse() {
        assertFalse(ipodLyricFollowSuppressed(suppressedUntilMs = 10_000L, nowMs = 14_000L))
    }

    @Test
    fun followSuppressed_disarmedZero_isFalse() {
        // Long-center press re-engages by zeroing the window — any position tick must follow.
        assertFalse(ipodLyricFollowSuppressed(suppressedUntilMs = 0L, nowMs = 1L))
    }

    // ── ipodLyricLineStyle ──

    @Test
    fun lyricLineStyle_highlightedNeverShrinksBelowInactive() {
        val active = ipodLyricLineStyle(highlighted = true)
        val inactive = ipodLyricLineStyle(highlighted = false)
        assertTrue(active.fontSize >= inactive.fontSize)
        assertEquals(FontWeight.Bold, active.fontWeight)
    }

    @Test
    fun lyricLineStyle_scalesProportionallyAcrossRange() {
        val baseActive = ipodLyricLineStyle(highlighted = true, fontScale = 1f)
        val baseInactive = ipodLyricLineStyle(highlighted = false, fontScale = 1f)
        for (scale in listOf(0.8f, 1.0f, 1.2f, 1.6f)) {
            val active = ipodLyricLineStyle(highlighted = true, fontScale = scale)
            val inactive = ipodLyricLineStyle(highlighted = false, fontScale = scale)
            assertTrue(abs(active.fontSize.value - baseActive.fontSize.value * scale) < 0.01f)
            assertTrue(abs(active.lineHeight.value - baseActive.lineHeight.value * scale) < 0.01f)
            assertTrue(abs(inactive.fontSize.value - baseInactive.fontSize.value * scale) < 0.01f)
            assertTrue(active.fontSize >= inactive.fontSize)
            assertEquals(FontWeight.Bold, active.fontWeight)
        }
    }

    // ── ipodLyricSettingRows ──

    @Test
    fun settingRows_syncedZeroOffset_omitsResetRow() {
        val rows = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = 0,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        assertEquals(
            listOf(
                IpodLyricSettingId.DisplayMode,
                IpodLyricSettingId.Offset,
                IpodLyricSettingId.FontScale,
            ),
            rows.map { it.id },
        )
        assertEquals("双语", rows[0].value)
        assertTrue(rows[0].enabled)
        assertEquals("+0.0s", rows[1].value)
        assertTrue(rows[1].enabled)
        assertFalse(rows[1].adjusting)
        assertEquals("100%", rows[2].value)
        assertTrue(rows[2].enabled)
        assertFalse(rows[2].adjusting)
    }

    @Test
    fun settingRows_syncedNonZeroOffset_includesResetRow() {
        val rows = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_ORIGINAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = -1_500,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.2f,
            adjustTarget = IpodLyricAdjustTarget.Offset,
        )
        assertEquals(
            listOf(
                IpodLyricSettingId.DisplayMode,
                IpodLyricSettingId.Offset,
                IpodLyricSettingId.OffsetReset,
                IpodLyricSettingId.FontScale,
            ),
            rows.map { it.id },
        )
        assertEquals("原文", rows[0].value)
        assertEquals("-1.5s", rows[1].value)
        assertTrue(rows[1].adjusting)
        assertEquals("复位时间对齐", rows[2].label)
        assertEquals("归零", rows[2].value)
        assertTrue(rows[2].enabled)
        assertEquals("120%", rows[3].value)
        assertFalse(rows[3].adjusting)
    }

    @Test
    fun settingRows_unsyncedOrNoTrack_disablesOffsetAndOmitsReset() {
        val unsynced = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_TRANSLATION,
            hasTranslation = false,
            synced = false,
            hasTrack = true,
            offsetMs = 500,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 0.8f,
            adjustTarget = IpodLyricAdjustTarget.Offset,
        )
        assertEquals(
            listOf(
                IpodLyricSettingId.DisplayMode,
                IpodLyricSettingId.Offset,
                IpodLyricSettingId.FontScale,
            ),
            unsynced.map { it.id },
        )
        assertEquals("译文", unsynced[0].value)
        assertTrue(unsynced[0].enabled)
        assertEquals("仅滚动歌词", unsynced[1].value)
        assertFalse(unsynced[1].enabled)
        assertFalse(unsynced[1].adjusting)
        assertEquals("80%", unsynced[2].value)
        assertTrue(unsynced[2].enabled)

        val noTrack = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = false,
            synced = true,
            hasTrack = false,
            offsetMs = 500,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.6f,
            adjustTarget = IpodLyricAdjustTarget.FontScale,
        )
        assertFalse(noTrack[1].enabled)
        assertEquals("仅滚动歌词", noTrack[1].value)
        assertTrue(noTrack.none { it.id == IpodLyricSettingId.OffsetReset })
        assertTrue(noTrack[2].adjusting)
        assertEquals("160%", noTrack[2].value)
    }

    @Test
    fun settingRows_savingAndFailedSuffixes() {
        val saving = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = 500,
            savingOffset = true,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        assertEquals("+0.5s …", saving[1].value)
        assertFalse(saving[2].enabled)

        val failed = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = 500,
            savingOffset = false,
            offsetSaveFailed = true,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        assertEquals("+0.5s !", failed[1].value)
        assertTrue(failed[2].enabled)
    }

    // ── Settings panel Wheel / Center / MENU state transitions ──

    @Test
    fun settingsState_openNavigateAndCycleDisplayMode() {
        val rows = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = 0,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        // Closed -> Center opens panel at DisplayMode
        val opened = ipodLyricSettingsActivate(IpodLyricSettingsState(), rows)
        assertTrue(opened.state.open)
        assertEquals(IpodLyricSettingId.DisplayMode, opened.state.selectedId)
        assertNull(opened.state.adjustTarget)
        assertEquals(IpodLyricSettingsEffect.None, opened.effect)

        // Center on DisplayMode cycles display mode
        val cycled = ipodLyricSettingsActivate(opened.state, rows)
        assertEquals(IpodLyricSettingsEffect.CycleDisplayMode, cycled.effect)
        assertNull(cycled.state.adjustTarget)

        // Wheel rotate steps single row even at high velocity (<= 8 items)
        val step1 = ipodLyricSettingsRotate(cycled.state, rows, IpodWheelRotation(direction = +1, velocity = 20f))
        assertEquals(IpodLyricSettingId.Offset, step1.state.selectedId)
        val step2 = ipodLyricSettingsRotate(step1.state, rows, IpodWheelRotation(direction = +1, velocity = 20f))
        assertEquals(IpodLyricSettingId.FontScale, step2.state.selectedId)
    }

    @Test
    fun settingsState_unsyncedSkipsDisabledOffsetRow() {
        val rows = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = false,
            synced = false,
            hasTrack = true,
            offsetMs = 0,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        val opened = ipodLyricSettingsOpen(IpodLyricSettingsState())
        val stepped = ipodLyricSettingsRotate(opened, rows, IpodWheelRotation(direction = +1, velocity = 1f))
        assertEquals(IpodLyricSettingId.FontScale, stepped.state.selectedId)
    }

    @Test
    fun settingsState_offsetAdjustMode_usesRawDirectionAndMenuUnwinds() {
        val rows = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = 500,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        val atOffset = IpodLyricSettingsState(open = true, selectedId = IpodLyricSettingId.Offset)
        val entered = ipodLyricSettingsActivate(atOffset, rows)
        assertEquals(IpodLyricAdjustTarget.Offset, entered.state.adjustTarget)

        // High-velocity rotation must still emit exactly one 500ms step (no velocity jump)
        val plus = ipodLyricSettingsRotate(entered.state, rows, IpodWheelRotation(direction = +1, velocity = 25f))
        assertEquals(IpodLyricSettingsEffect.AdjustOffset(LyricsViewModel.OFFSET_STEP_MS), plus.effect)
        val minus = ipodLyricSettingsRotate(entered.state, rows, IpodWheelRotation(direction = -1, velocity = 25f))
        assertEquals(IpodLyricSettingsEffect.AdjustOffset(-LyricsViewModel.OFFSET_STEP_MS), minus.effect)

        // Center exits adjust mode while keeping panel open
        val exitedByCenter = ipodLyricSettingsActivate(entered.state, rows)
        assertTrue(exitedByCenter.state.open)
        assertNull(exitedByCenter.state.adjustTarget)

        // Re-enter, then MENU unwinds adjust mode first, second MENU closes panel, third returns false
        val reentered = ipodLyricSettingsActivate(exitedByCenter.state, rows).state
        val back1 = ipodLyricSettingsBack(reentered)
        assertTrue(back1.consumed)
        assertTrue(back1.state.open)
        assertNull(back1.state.adjustTarget)

        val back2 = ipodLyricSettingsBack(back1.state)
        assertTrue(back2.consumed)
        assertFalse(back2.state.open)

        val back3 = ipodLyricSettingsBack(back2.state)
        assertFalse(back3.consumed)
    }

    @Test
    fun settingsState_fontScaleAdjustMode_andResetPreservesValidSelection() {
        val rowsWithReset = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = 500,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        val atReset = IpodLyricSettingsState(open = true, selectedId = IpodLyricSettingId.OffsetReset)
        val resetRes = ipodLyricSettingsActivate(atReset, rowsWithReset)
        assertEquals(IpodLyricSettingsEffect.ResetOffset, resetRes.effect)

        // Once offset returns to 0 and OffsetReset disappears, selection stays valid
        val rowsAfterReset = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = true,
            synced = true,
            hasTrack = true,
            offsetMs = 0,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        val preservedIndex = ipodLyricSettingsSelectedIndex(rowsAfterReset, resetRes.state.selectedId)
        assertTrue(preservedIndex in rowsAfterReset.indices)
        assertTrue(rowsAfterReset[preservedIndex].enabled)

        // FontScale adjust uses raw direction without velocity multiplication
        val atFont = IpodLyricSettingsState(open = true, selectedId = IpodLyricSettingId.FontScale)
        val entered = ipodLyricSettingsActivate(atFont, rowsAfterReset)
        assertEquals(IpodLyricAdjustTarget.FontScale, entered.state.adjustTarget)
        val up = ipodLyricSettingsRotate(entered.state, rowsAfterReset, IpodWheelRotation(direction = +1, velocity = 30f))
        assertEquals(IpodLyricSettingsEffect.AdjustFontScale(LyricsViewModel.FONT_SCALE_STEP), up.effect)
        val down = ipodLyricSettingsRotate(entered.state, rowsAfterReset, IpodWheelRotation(direction = -1, velocity = 30f))
        assertEquals(IpodLyricSettingsEffect.AdjustFontScale(-LyricsViewModel.FONT_SCALE_STEP), down.effect)
    }

    @Test
    fun settingsSanitize_clearsOffsetAdjustWhenUnsynced_keepsFontScale() {
        val offsetAdj = IpodLyricSettingsState(open = true, selectedId = IpodLyricSettingId.Offset, adjustTarget = IpodLyricAdjustTarget.Offset)
        val sanitized = ipodLyricSettingsSanitize(offsetAdj, synced = false, hasTrack = true)
        assertNull(sanitized.adjustTarget)

        val fontAdj = IpodLyricSettingsState(open = true, selectedId = IpodLyricSettingId.FontScale, adjustTarget = IpodLyricAdjustTarget.FontScale)
        val kept = ipodLyricSettingsSanitize(fontAdj, synced = false, hasTrack = true)
        assertEquals(IpodLyricAdjustTarget.FontScale, kept.adjustTarget)
    }

    @Test
    fun settingsRotate_offsetDisabled_clearsAdjustTargetAndEmitsNone() {
        val unsyncedRows = ipodLyricSettingRows(
            displayMode = SettingsRepository.LYRIC_MODE_DUAL,
            hasTranslation = false,
            synced = false,
            hasTrack = true,
            offsetMs = 0,
            savingOffset = false,
            offsetSaveFailed = false,
            fontScale = 1.0f,
            adjustTarget = null,
        )
        val staleOffsetAdjust = IpodLyricSettingsState(
            open = true,
            selectedId = IpodLyricSettingId.Offset,
            adjustTarget = IpodLyricAdjustTarget.Offset,
        )
        val res = ipodLyricSettingsRotate(
            staleOffsetAdjust,
            unsyncedRows,
            IpodWheelRotation(direction = +1, velocity = 1f),
        )
        assertNull(res.state.adjustTarget)
        assertEquals(IpodLyricSettingsEffect.None, res.effect)
        assertTrue(res.consumed)
    }

    @Test
    fun previewTextsAndHints_coverActiveLineAndFallbacks() {
        val lines = listOf(
            LyricLine(timeMs = 1_000L, text = "First", translation = "第一句"),
            LyricLine(timeMs = 2_000L, text = "Second", romaji = "se-ko-n-do"),
        )
        assertEquals("First" to "第一句", ipodLyricPreviewTexts(lines, currentIndex = 0, displayMode = SettingsRepository.LYRIC_MODE_DUAL))
        assertEquals("Second" to "se-ko-n-do", ipodLyricPreviewTexts(lines, currentIndex = 1, displayMode = SettingsRepository.LYRIC_MODE_DUAL))
        assertEquals("First" to "第一句", ipodLyricPreviewTexts(lines, currentIndex = -1, displayMode = SettingsRepository.LYRIC_MODE_DUAL))

        assertEquals("示例歌词" to "Translation preview", ipodLyricPreviewTexts(emptyList(), -1, SettingsRepository.LYRIC_MODE_DUAL))
        assertEquals("示例歌词" to null, ipodLyricPreviewTexts(emptyList(), -1, SettingsRepository.LYRIC_MODE_ORIGINAL))
        assertEquals("仅译文预览" to null, ipodLyricPreviewTexts(emptyList(), -1, SettingsRepository.LYRIC_MODE_TRANSLATION))

        assertEquals("转动圆环 ±0.5s · 中键/MENU 完成", ipodLyricSettingsHint(IpodLyricAdjustTarget.Offset))
        assertEquals("转动圆环调字号 · 中键/MENU 完成", ipodLyricSettingsHint(IpodLyricAdjustTarget.FontScale))
        assertEquals("中键切换/调整 · MENU 返回歌词", ipodLyricSettingsHint(null))
    }

    @Test
    fun lyricsSettingsValueIsTabular_onlyForNumericStepperValues() {
        assertTrue(ipodLyricsSettingsValueIsTabular(IpodLyricSettingId.Offset, enabled = true))
        assertFalse(ipodLyricsSettingsValueIsTabular(IpodLyricSettingId.Offset, enabled = false))
        assertTrue(ipodLyricsSettingsValueIsTabular(IpodLyricSettingId.FontScale, enabled = true))
        assertFalse(ipodLyricsSettingsValueIsTabular(IpodLyricSettingId.DisplayMode, enabled = true))
        assertFalse(ipodLyricsSettingsValueIsTabular(IpodLyricSettingId.OffsetReset, enabled = true))
    }
}
