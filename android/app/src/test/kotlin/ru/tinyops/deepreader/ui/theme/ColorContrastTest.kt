package ru.tinyops.deepreader.ui.theme

import androidx.compose.ui.graphics.Color
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val MIN_BODY_CONTRAST = 4.5
private const val MIN_UI_CONTRAST = 3.0

/**
 * Every pair a user reads or taps, checked against WCAG AA.
 *
 * Text needs 4.5:1. Borders that identify a control need 3:1. Decorative
 * dividers (outlineVariant) are exempt, because they carry no information a
 * user needs to operate the app.
 */
class ColorContrastTest {
    @Test
    fun everyPaletteMeetsWcagAa() {
        for (theme in PALETTES) {
            assertBody(theme, "onBackground/background", theme.onBackground, theme.background)
            assertBody(theme, "onSurface/surface", theme.onSurface, theme.surface)
            assertBody(theme, "onSurfaceVariant/surfaceVariant", theme.onSurfaceVariant, theme.surfaceVariant)
            assertBody(theme, "onSurfaceVariant/background", theme.onSurfaceVariant, theme.background)
            assertBody(
                theme,
                "onSurfaceVariant/surfaceContainerLow",
                theme.onSurfaceVariant,
                theme.surfaceContainerLow
            )
            assertBody(
                theme,
                "onSurfaceVariant/surfaceContainerHigh",
                theme.onSurfaceVariant,
                theme.surfaceContainerHigh
            )
            assertBody(
                theme,
                "onSurfaceVariant/surfaceContainerHighest",
                theme.onSurfaceVariant,
                theme.surfaceContainerHighest
            )

            assertBody(theme, "readerAccent/background", theme.readerAccent, theme.background)
            assertBody(theme, "readerAccent/surface", theme.readerAccent, theme.surface)
            assertBody(theme, "readerAccent/surfaceContainerLow", theme.readerAccent, theme.surfaceContainerLow)
            assertBody(theme, "readerAccent/surfaceContainerHigh", theme.readerAccent, theme.surfaceContainerHigh)
            assertBody(theme, "readerAccent/tokenActiveBg", theme.readerAccent, theme.tokenActiveBg)
            assertBody(theme, "onBackground/tokenActiveBg", theme.onBackground, theme.tokenActiveBg)

            assertBody(theme, "onPrimary/primary", theme.onPrimary, theme.primary)
            assertBody(theme, "onSecondary/secondary", theme.onSecondary, theme.secondary)
            assertBody(
                theme,
                "onPrimaryContainer/primaryContainer",
                theme.onPrimaryContainer,
                theme.primaryContainer
            )
            assertBody(
                theme,
                "onSecondaryContainer/secondaryContainer",
                theme.onSecondaryContainer,
                theme.secondaryContainer
            )
            assertBody(
                theme,
                "onTertiaryContainer/tertiaryContainer",
                theme.onTertiaryContainer,
                theme.tertiaryContainer
            )

            assertBody(theme, "onError/error", theme.onError, theme.error)
            assertBody(theme, "error/background", theme.error, theme.background)
            assertBody(theme, "error/surface", theme.error, theme.surface)
            assertBody(theme, "error/surfaceContainerLow", theme.error, theme.surfaceContainerLow)
            assertBody(theme, "onErrorContainer/errorContainer", theme.onErrorContainer, theme.errorContainer)

            assertBody(theme, "inverseOnSurface/inverseSurface", theme.inverseOnSurface, theme.inverseSurface)

            assertUi(theme, "outline/background", theme.outline, theme.background)
            assertUi(theme, "outline/surface", theme.outline, theme.surface)
        }
    }

    @Test
    fun darkPrimaryIsOnlyAFillNotText() {
        val dark = DarkCase
        assertTrue(
            ContrastRatio.of(dark.primary, dark.background) < MIN_BODY_CONTRAST,
            "dark primary is expected to be a fill; text uses readerAccent"
        )
        assertBody(dark, "readerAccent/background", dark.readerAccent, dark.background)
    }

    @Test
    fun mutedForegroundAtFullOpacityPasses() {
        for (theme in PALETTES) {
            assertBody(
                theme,
                "onSurfaceVariant/surfaceContainerLow",
                theme.onSurfaceVariant,
                theme.surfaceContainerLow
            )
        }
    }

    @Test
    fun documentedHexTokensArePinned() {
        assertEquals(0xFFFAF9F6, DeepReaderPalette.LIGHT_BACKGROUND)
        assertEquals(0xFF242220, DeepReaderPalette.LIGHT_ON_BACKGROUND)
        assertEquals(0xFFFDFCFB, DeepReaderPalette.LIGHT_SURFACE)
        assertEquals(0xFF0067A5, DeepReaderPalette.LIGHT_PRIMARY)

        assertEquals(0xFFF0E8D8, DeepReaderPalette.SEPIA_BACKGROUND)
        assertEquals(0xFF433528, DeepReaderPalette.SEPIA_ON_BACKGROUND)
        assertEquals(0xFFF5EFE2, DeepReaderPalette.SEPIA_SURFACE)
        assertEquals(0xFFCFC2AE, DeepReaderPalette.SEPIA_OUTLINE_VARIANT)
        assertEquals(0xFF0067A5, DeepReaderPalette.SEPIA_PRIMARY)

        assertEquals(0xFF121212, DeepReaderPalette.DARK_BACKGROUND)
        assertEquals(0xFFFAFAFA, DeepReaderPalette.DARK_ON_BACKGROUND)
        assertEquals(0xFF1E1E1E, DeepReaderPalette.DARK_SURFACE)
        assertEquals(0xFF0067A5, DeepReaderPalette.DARK_PRIMARY)
        assertEquals(0xFF52A5E0, DeepReaderPalette.DARK_READER_ACCENT)

        assertEquals(0xFF111856, DeepReaderPalette.SKY_CASTLE_BACKGROUND)
        assertEquals(0xFFFBF3DF, DeepReaderPalette.SKY_CASTLE_ON_BACKGROUND)
        assertEquals(0xFF18237A, DeepReaderPalette.SKY_CASTLE_SURFACE)
        assertEquals(0xFF3F5FF0, DeepReaderPalette.SKY_CASTLE_PRIMARY)
        assertEquals(0xFF4FE6EA, DeepReaderPalette.SKY_CASTLE_READER_ACCENT)
        assertEquals(0xFF263496, DeepReaderPalette.SKY_CASTLE_TOKEN_ACTIVE_BG)
    }

    @Test
    fun adjustedSepiaTokensArePinned() {
        assertEquals(0xFFC92422, DeepReaderPalette.SEPIA_ERROR)
        assertEquals(0xFF8F8170, DeepReaderPalette.SEPIA_OUTLINE)
        assertEquals(0xFFDCE3DE, DeepReaderPalette.SEPIA_TOKEN_ACTIVE_BG)
    }

    @Test
    fun schemesUseTheirPaletteTokens() {
        assertEquals(Color(DeepReaderPalette.LIGHT_BACKGROUND), LightColors.background)
        assertEquals(Color(DeepReaderPalette.LIGHT_ON_BACKGROUND), LightColors.onBackground)
        assertEquals(Color(DeepReaderPalette.LIGHT_SURFACE), LightColors.surface)
        assertEquals(Color(DeepReaderPalette.LIGHT_PRIMARY), LightColors.primary)

        assertEquals(Color(DeepReaderPalette.SEPIA_BACKGROUND), SepiaColors.background)
        assertEquals(Color(DeepReaderPalette.SEPIA_ON_BACKGROUND), SepiaColors.onBackground)
        assertEquals(Color(DeepReaderPalette.SEPIA_SURFACE), SepiaColors.surface)
        assertEquals(Color(DeepReaderPalette.SEPIA_PRIMARY), SepiaColors.primary)

        assertEquals(Color(DeepReaderPalette.DARK_BACKGROUND), DarkColors.background)
        assertEquals(Color(DeepReaderPalette.DARK_ON_BACKGROUND), DarkColors.onBackground)
        assertEquals(Color(DeepReaderPalette.DARK_SURFACE), DarkColors.surface)
        assertEquals(Color(DeepReaderPalette.DARK_PRIMARY), DarkColors.primary)

        assertEquals(Color(DeepReaderPalette.SKY_CASTLE_BACKGROUND), SkyCastleColors.background)
        assertEquals(Color(DeepReaderPalette.SKY_CASTLE_ON_BACKGROUND), SkyCastleColors.onBackground)
        assertEquals(Color(DeepReaderPalette.SKY_CASTLE_SURFACE), SkyCastleColors.surface)
        assertEquals(Color(DeepReaderPalette.SKY_CASTLE_PRIMARY), SkyCastleColors.primary)
    }

    @Test
    fun variantsExposeTheirSchemeAndReaderColors() {
        assertEquals(LightColors, ThemeVariant.LIGHT.colorScheme)
        assertEquals(SepiaColors, ThemeVariant.SEPIA.colorScheme)
        assertEquals(DarkColors, ThemeVariant.DARK.colorScheme)
        assertEquals(SkyCastleColors, ThemeVariant.SKY_CASTLE.colorScheme)

        assertEquals(Color(DeepReaderPalette.LIGHT_READER_ACCENT), ThemeVariant.LIGHT.deepReaderColors.readerAccent)
        assertEquals(Color(DeepReaderPalette.SEPIA_READER_ACCENT), ThemeVariant.SEPIA.deepReaderColors.readerAccent)
        assertEquals(Color(DeepReaderPalette.DARK_READER_ACCENT), ThemeVariant.DARK.deepReaderColors.readerAccent)
        assertEquals(
            Color(DeepReaderPalette.SKY_CASTLE_READER_ACCENT),
            ThemeVariant.SKY_CASTLE.deepReaderColors.readerAccent
        )
    }

    @Test
    fun onlyDarkVariantsUseLightSystemBarIcons() {
        assertFalse(ThemeVariant.LIGHT.isDark)
        assertFalse(ThemeVariant.SEPIA.isDark)
        assertTrue(ThemeVariant.DARK.isDark)
        assertTrue(ThemeVariant.SKY_CASTLE.isDark)
    }

    private fun assertBody(theme: ThemeCase, pair: String, foreground: Long, background: Long) {
        assertContrast(theme, pair, foreground, background, MIN_BODY_CONTRAST)
    }

    private fun assertUi(theme: ThemeCase, pair: String, foreground: Long, background: Long) {
        assertContrast(theme, pair, foreground, background, MIN_UI_CONTRAST)
    }

    private fun assertContrast(theme: ThemeCase, pair: String, foreground: Long, background: Long, minimum: Double) {
        val ratio = ContrastRatio.of(foreground, background)
        val formatted = String.format(Locale.US, "%.2f", ratio)
        val foregroundHex = foreground.toString(16).uppercase(Locale.US)
        val backgroundHex = background.toString(16).uppercase(Locale.US)
        assertTrue(
            ratio >= minimum,
            "${theme.name} $pair: $formatted:1 is below $minimum:1 for #$foregroundHex on #$backgroundHex"
        )
    }

    @Suppress("LongParameterList")
    private class ThemeCase(
        val name: String,
        val background: Long,
        val onBackground: Long,
        val surface: Long,
        val onSurface: Long,
        val surfaceVariant: Long,
        val onSurfaceVariant: Long,
        val surfaceContainerLow: Long,
        val surfaceContainerHigh: Long,
        val surfaceContainerHighest: Long,
        val primary: Long,
        val onPrimary: Long,
        val primaryContainer: Long,
        val onPrimaryContainer: Long,
        val secondary: Long,
        val onSecondary: Long,
        val secondaryContainer: Long,
        val onSecondaryContainer: Long,
        val tertiaryContainer: Long,
        val onTertiaryContainer: Long,
        val error: Long,
        val onError: Long,
        val errorContainer: Long,
        val onErrorContainer: Long,
        val outline: Long,
        val inverseSurface: Long,
        val inverseOnSurface: Long,
        val readerAccent: Long,
        val tokenActiveBg: Long
    )

    private companion object {
        val LightCase = ThemeCase(
            name = "Light",
            background = DeepReaderPalette.LIGHT_BACKGROUND,
            onBackground = DeepReaderPalette.LIGHT_ON_BACKGROUND,
            surface = DeepReaderPalette.LIGHT_SURFACE,
            onSurface = DeepReaderPalette.LIGHT_ON_SURFACE,
            surfaceVariant = DeepReaderPalette.LIGHT_SURFACE_VARIANT,
            onSurfaceVariant = DeepReaderPalette.LIGHT_ON_SURFACE_VARIANT,
            surfaceContainerLow = DeepReaderPalette.LIGHT_SURFACE_CONTAINER_LOW,
            surfaceContainerHigh = DeepReaderPalette.LIGHT_SURFACE_CONTAINER_HIGH,
            surfaceContainerHighest = DeepReaderPalette.LIGHT_SURFACE_CONTAINER_HIGHEST,
            primary = DeepReaderPalette.LIGHT_PRIMARY,
            onPrimary = DeepReaderPalette.LIGHT_ON_PRIMARY,
            primaryContainer = DeepReaderPalette.LIGHT_PRIMARY_CONTAINER,
            onPrimaryContainer = DeepReaderPalette.LIGHT_ON_PRIMARY_CONTAINER,
            secondary = DeepReaderPalette.LIGHT_SECONDARY,
            onSecondary = DeepReaderPalette.LIGHT_ON_SECONDARY,
            secondaryContainer = DeepReaderPalette.LIGHT_SECONDARY_CONTAINER,
            onSecondaryContainer = DeepReaderPalette.LIGHT_ON_SECONDARY_CONTAINER,
            tertiaryContainer = DeepReaderPalette.LIGHT_TERTIARY_CONTAINER,
            onTertiaryContainer = DeepReaderPalette.LIGHT_ON_TERTIARY_CONTAINER,
            error = DeepReaderPalette.LIGHT_ERROR,
            onError = DeepReaderPalette.LIGHT_ON_ERROR,
            errorContainer = DeepReaderPalette.LIGHT_ERROR_CONTAINER,
            onErrorContainer = DeepReaderPalette.LIGHT_ON_ERROR_CONTAINER,
            outline = DeepReaderPalette.LIGHT_OUTLINE,
            inverseSurface = DeepReaderPalette.LIGHT_INVERSE_SURFACE,
            inverseOnSurface = DeepReaderPalette.LIGHT_INVERSE_ON_SURFACE,
            readerAccent = DeepReaderPalette.LIGHT_READER_ACCENT,
            tokenActiveBg = DeepReaderPalette.LIGHT_TOKEN_ACTIVE_BG
        )

        val SepiaCase = ThemeCase(
            name = "Sepia",
            background = DeepReaderPalette.SEPIA_BACKGROUND,
            onBackground = DeepReaderPalette.SEPIA_ON_BACKGROUND,
            surface = DeepReaderPalette.SEPIA_SURFACE,
            onSurface = DeepReaderPalette.SEPIA_ON_SURFACE,
            surfaceVariant = DeepReaderPalette.SEPIA_SURFACE_VARIANT,
            onSurfaceVariant = DeepReaderPalette.SEPIA_ON_SURFACE_VARIANT,
            surfaceContainerLow = DeepReaderPalette.SEPIA_SURFACE_CONTAINER_LOW,
            surfaceContainerHigh = DeepReaderPalette.SEPIA_SURFACE_CONTAINER_HIGH,
            surfaceContainerHighest = DeepReaderPalette.SEPIA_SURFACE_CONTAINER_HIGHEST,
            primary = DeepReaderPalette.SEPIA_PRIMARY,
            onPrimary = DeepReaderPalette.SEPIA_ON_PRIMARY,
            primaryContainer = DeepReaderPalette.SEPIA_PRIMARY_CONTAINER,
            onPrimaryContainer = DeepReaderPalette.SEPIA_ON_PRIMARY_CONTAINER,
            secondary = DeepReaderPalette.SEPIA_SECONDARY,
            onSecondary = DeepReaderPalette.SEPIA_ON_SECONDARY,
            secondaryContainer = DeepReaderPalette.SEPIA_SECONDARY_CONTAINER,
            onSecondaryContainer = DeepReaderPalette.SEPIA_ON_SECONDARY_CONTAINER,
            tertiaryContainer = DeepReaderPalette.SEPIA_TERTIARY_CONTAINER,
            onTertiaryContainer = DeepReaderPalette.SEPIA_ON_TERTIARY_CONTAINER,
            error = DeepReaderPalette.SEPIA_ERROR,
            onError = DeepReaderPalette.SEPIA_ON_ERROR,
            errorContainer = DeepReaderPalette.SEPIA_ERROR_CONTAINER,
            onErrorContainer = DeepReaderPalette.SEPIA_ON_ERROR_CONTAINER,
            outline = DeepReaderPalette.SEPIA_OUTLINE,
            inverseSurface = DeepReaderPalette.SEPIA_INVERSE_SURFACE,
            inverseOnSurface = DeepReaderPalette.SEPIA_INVERSE_ON_SURFACE,
            readerAccent = DeepReaderPalette.SEPIA_READER_ACCENT,
            tokenActiveBg = DeepReaderPalette.SEPIA_TOKEN_ACTIVE_BG
        )

        val DarkCase = ThemeCase(
            name = "Dark",
            background = DeepReaderPalette.DARK_BACKGROUND,
            onBackground = DeepReaderPalette.DARK_ON_BACKGROUND,
            surface = DeepReaderPalette.DARK_SURFACE,
            onSurface = DeepReaderPalette.DARK_ON_SURFACE,
            surfaceVariant = DeepReaderPalette.DARK_SURFACE_VARIANT,
            onSurfaceVariant = DeepReaderPalette.DARK_ON_SURFACE_VARIANT,
            surfaceContainerLow = DeepReaderPalette.DARK_SURFACE_CONTAINER_LOW,
            surfaceContainerHigh = DeepReaderPalette.DARK_SURFACE_CONTAINER_HIGH,
            surfaceContainerHighest = DeepReaderPalette.DARK_SURFACE_CONTAINER_HIGHEST,
            primary = DeepReaderPalette.DARK_PRIMARY,
            onPrimary = DeepReaderPalette.DARK_ON_PRIMARY,
            primaryContainer = DeepReaderPalette.DARK_PRIMARY_CONTAINER,
            onPrimaryContainer = DeepReaderPalette.DARK_ON_PRIMARY_CONTAINER,
            secondary = DeepReaderPalette.DARK_SECONDARY,
            onSecondary = DeepReaderPalette.DARK_ON_SECONDARY,
            secondaryContainer = DeepReaderPalette.DARK_SECONDARY_CONTAINER,
            onSecondaryContainer = DeepReaderPalette.DARK_ON_SECONDARY_CONTAINER,
            tertiaryContainer = DeepReaderPalette.DARK_TERTIARY_CONTAINER,
            onTertiaryContainer = DeepReaderPalette.DARK_ON_TERTIARY_CONTAINER,
            error = DeepReaderPalette.DARK_ERROR,
            onError = DeepReaderPalette.DARK_ON_ERROR,
            errorContainer = DeepReaderPalette.DARK_ERROR_CONTAINER,
            onErrorContainer = DeepReaderPalette.DARK_ON_ERROR_CONTAINER,
            outline = DeepReaderPalette.DARK_OUTLINE,
            inverseSurface = DeepReaderPalette.DARK_INVERSE_SURFACE,
            inverseOnSurface = DeepReaderPalette.DARK_INVERSE_ON_SURFACE,
            readerAccent = DeepReaderPalette.DARK_READER_ACCENT,
            tokenActiveBg = DeepReaderPalette.DARK_TOKEN_ACTIVE_BG
        )

        val SkyCastleCase = ThemeCase(
            name = "Sky Castle",
            background = DeepReaderPalette.SKY_CASTLE_BACKGROUND,
            onBackground = DeepReaderPalette.SKY_CASTLE_ON_BACKGROUND,
            surface = DeepReaderPalette.SKY_CASTLE_SURFACE,
            onSurface = DeepReaderPalette.SKY_CASTLE_ON_SURFACE,
            surfaceVariant = DeepReaderPalette.SKY_CASTLE_SURFACE_VARIANT,
            onSurfaceVariant = DeepReaderPalette.SKY_CASTLE_ON_SURFACE_VARIANT,
            surfaceContainerLow = DeepReaderPalette.SKY_CASTLE_SURFACE_CONTAINER_LOW,
            surfaceContainerHigh = DeepReaderPalette.SKY_CASTLE_SURFACE_CONTAINER_HIGH,
            surfaceContainerHighest = DeepReaderPalette.SKY_CASTLE_SURFACE_CONTAINER_HIGHEST,
            primary = DeepReaderPalette.SKY_CASTLE_PRIMARY,
            onPrimary = DeepReaderPalette.SKY_CASTLE_ON_PRIMARY,
            primaryContainer = DeepReaderPalette.SKY_CASTLE_PRIMARY_CONTAINER,
            onPrimaryContainer = DeepReaderPalette.SKY_CASTLE_ON_PRIMARY_CONTAINER,
            secondary = DeepReaderPalette.SKY_CASTLE_SECONDARY,
            onSecondary = DeepReaderPalette.SKY_CASTLE_ON_SECONDARY,
            secondaryContainer = DeepReaderPalette.SKY_CASTLE_SECONDARY_CONTAINER,
            onSecondaryContainer = DeepReaderPalette.SKY_CASTLE_ON_SECONDARY_CONTAINER,
            tertiaryContainer = DeepReaderPalette.SKY_CASTLE_TERTIARY_CONTAINER,
            onTertiaryContainer = DeepReaderPalette.SKY_CASTLE_ON_TERTIARY_CONTAINER,
            error = DeepReaderPalette.SKY_CASTLE_ERROR,
            onError = DeepReaderPalette.SKY_CASTLE_ON_ERROR,
            errorContainer = DeepReaderPalette.SKY_CASTLE_ERROR_CONTAINER,
            onErrorContainer = DeepReaderPalette.SKY_CASTLE_ON_ERROR_CONTAINER,
            outline = DeepReaderPalette.SKY_CASTLE_OUTLINE,
            inverseSurface = DeepReaderPalette.SKY_CASTLE_INVERSE_SURFACE,
            inverseOnSurface = DeepReaderPalette.SKY_CASTLE_INVERSE_ON_SURFACE,
            readerAccent = DeepReaderPalette.SKY_CASTLE_READER_ACCENT,
            tokenActiveBg = DeepReaderPalette.SKY_CASTLE_TOKEN_ACTIVE_BG
        )

        val PALETTES = listOf(LightCase, SepiaCase, DarkCase, SkyCastleCase)
    }
}
