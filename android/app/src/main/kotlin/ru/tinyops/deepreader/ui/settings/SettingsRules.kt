package ru.tinyops.deepreader.ui.settings

import ru.tinyops.deepreader.core.model.CefrLevel
import ru.tinyops.deepreader.core.model.FontSize
import ru.tinyops.deepreader.core.model.LineHeight

/**
 * Validation shared by the settings sections and their tests.
 *
 * The server and the reader both rely on "min difficulty >= CEFR", so the rule
 * lives in one place instead of being repeated by each picker.
 */
object SettingsRules {
    /** CEFR levels ordered from easiest to hardest. */
    val cefrLevels: List<String> = listOf(
        CefrLevel.A2,
        CefrLevel.B1,
        CefrLevel.B2,
        CefrLevel.C1,
        CefrLevel.C2
    )

    /** Synced font size values, matching the reader presets. */
    val fontSizeValues: List<String> = listOf(FontSize.S, FontSize.M, FontSize.L, FontSize.XL)

    /** Synced line height values, matching the reader presets. */
    val lineHeightValues: List<String> = listOf(LineHeight.COMPACT, LineHeight.NORMAL, LineHeight.RELAXED)

    /** WorkManager rejects periodic intervals below this many minutes. */
    const val MIN_BACKGROUND_SYNC_MINUTES: Int = 15

    /** Position of [level] in [cefrLevels], or -1 for an unknown value. */
    fun rankOf(level: String): Int = cefrLevels.indexOf(level)

    /** The lowest highlight difficulty allowed at [cefrLevel]. */
    fun minimumDifficulty(cefrLevel: String): String =
        cefrLevels.getOrElse(rankOf(cefrLevel).coerceAtLeast(0)) { cefrLevels.first() }

    /** Raises [minDifficulty] to [cefrLevel] when it is lower or unknown. */
    fun normalizeMinDifficulty(cefrLevel: String, minDifficulty: String): String {
        val minRank = rankOf(minDifficulty)
        if (minRank < 0 || minRank < rankOf(cefrLevel)) return minimumDifficulty(cefrLevel)
        return minDifficulty
    }

    /** Whether [minDifficulty] keeps the "at or above the CEFR level" invariant. */
    fun isMinDifficultyAllowed(cefrLevel: String, minDifficulty: String): Boolean {
        val minRank = rankOf(minDifficulty)
        return minRank >= 0 && minRank >= rankOf(cefrLevel)
    }

    /** Whether [value] is a font size the reader understands. */
    fun isFontSize(value: String): Boolean = value in fontSizeValues

    /** Whether [value] is a line height the reader understands. */
    fun isLineHeight(value: String): Boolean = value in lineHeightValues

    /** Clamps a typed interval to what WorkManager accepts. */
    fun normalizeBackgroundInterval(minutes: Int): Int = minutes.coerceAtLeast(MIN_BACKGROUND_SYNC_MINUTES)
}
