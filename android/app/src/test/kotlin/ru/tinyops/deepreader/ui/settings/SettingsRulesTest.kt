package ru.tinyops.deepreader.ui.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.CefrLevel
import ru.tinyops.deepreader.core.model.FontSize
import ru.tinyops.deepreader.core.model.LineHeight

class SettingsRulesTest {
    @Test
    fun ranksKnownCefrLevelsFromEasiestToHardest() {
        assertEquals(0, SettingsRules.rankOf(CefrLevel.A2))
        assertEquals(4, SettingsRules.rankOf(CefrLevel.C2))
        assertEquals(-1, SettingsRules.rankOf(""))
        assertEquals(-1, SettingsRules.rankOf("D1"))
    }

    @Test
    fun minimumDifficultyDefaultsToTheEasiestLevel() {
        assertEquals(CefrLevel.B1, SettingsRules.minimumDifficulty(CefrLevel.B1))
        assertEquals(CefrLevel.A2, SettingsRules.minimumDifficulty("D1"))
        assertEquals(CefrLevel.A2, SettingsRules.minimumDifficulty(""))
    }

    @Test
    fun normalizeMinDifficultyNeverDropsBelowTheReaderLevel() {
        assertEquals(CefrLevel.B2, SettingsRules.normalizeMinDifficulty(CefrLevel.B2, CefrLevel.A2))
        assertEquals(CefrLevel.B2, SettingsRules.normalizeMinDifficulty(CefrLevel.B2, "D1"))
        assertEquals(CefrLevel.B2, SettingsRules.normalizeMinDifficulty(CefrLevel.B2, ""))
        assertEquals(CefrLevel.C1, SettingsRules.normalizeMinDifficulty(CefrLevel.B1, CefrLevel.C1))
        assertEquals(CefrLevel.B2, SettingsRules.normalizeMinDifficulty(CefrLevel.B2, CefrLevel.B1))
    }

    @Test
    fun allowedMinimumDifficultyKeepsTheInvariant() {
        assertTrue(SettingsRules.isMinDifficultyAllowed(CefrLevel.B2, CefrLevel.B2))
        assertTrue(SettingsRules.isMinDifficultyAllowed(CefrLevel.B1, CefrLevel.C2))
        assertFalse(SettingsRules.isMinDifficultyAllowed(CefrLevel.B2, CefrLevel.B1))
        assertFalse(SettingsRules.isMinDifficultyAllowed(CefrLevel.B2, "D1"))
    }

    @Test
    fun recognizesOnlyKnownReaderPresets() {
        assertTrue(SettingsRules.isFontSize(FontSize.XL))
        assertFalse(SettingsRules.isFontSize("XXL"))
        assertTrue(SettingsRules.isLineHeight(LineHeight.COMPACT))
        assertFalse(SettingsRules.isLineHeight("WIDE"))
    }

    @Test
    fun clampsTheBackgroundIntervalToTheWorkManagerMinimum() {
        assertEquals(15, SettingsRules.normalizeBackgroundInterval(5))
        assertEquals(15, SettingsRules.normalizeBackgroundInterval(0))
        assertEquals(15, SettingsRules.normalizeBackgroundInterval(-30))
        assertEquals(15, SettingsRules.normalizeBackgroundInterval(15))
        assertEquals(60, SettingsRules.normalizeBackgroundInterval(60))
    }
}
