package ru.tinyops.deepreader.ui.theme

import androidx.compose.ui.graphics.Color
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val MIN_BODY_CONTRAST = 4.5

class ColorContrastTest {
    @Test
    fun lightBodyTextMeetsWcagAa() {
        assertBodyContrast(DeepReaderPalette.LIGHT_ON_BACKGROUND, DeepReaderPalette.LIGHT_BACKGROUND)
        assertBodyContrast(DeepReaderPalette.LIGHT_ON_SURFACE, DeepReaderPalette.LIGHT_SURFACE)
        assertBodyContrast(DeepReaderPalette.LIGHT_ON_SURFACE_VARIANT, DeepReaderPalette.LIGHT_SURFACE_VARIANT)
        assertBodyContrast(DeepReaderPalette.LIGHT_ON_PRIMARY, DeepReaderPalette.LIGHT_PRIMARY)
    }

    @Test
    fun sepiaBodyTextMeetsWcagAa() {
        assertBodyContrast(DeepReaderPalette.SEPIA_ON_BACKGROUND, DeepReaderPalette.SEPIA_BACKGROUND)
        assertBodyContrast(DeepReaderPalette.SEPIA_ON_SURFACE, DeepReaderPalette.SEPIA_SURFACE)
        assertBodyContrast(DeepReaderPalette.SEPIA_ON_SURFACE_VARIANT, DeepReaderPalette.SEPIA_SURFACE_VARIANT)
        assertBodyContrast(DeepReaderPalette.SEPIA_ON_PRIMARY, DeepReaderPalette.SEPIA_PRIMARY)
        assertBodyContrast(DeepReaderPalette.SEPIA_ON_SECONDARY, DeepReaderPalette.SEPIA_SECONDARY)
    }

    @Test
    fun darkBodyTextMeetsWcagAa() {
        assertBodyContrast(DeepReaderPalette.DARK_ON_BACKGROUND, DeepReaderPalette.DARK_BACKGROUND)
        assertBodyContrast(DeepReaderPalette.DARK_ON_SURFACE, DeepReaderPalette.DARK_SURFACE)
        assertBodyContrast(DeepReaderPalette.DARK_ON_SURFACE_VARIANT, DeepReaderPalette.DARK_SURFACE_VARIANT)
        assertBodyContrast(DeepReaderPalette.DARK_ON_PRIMARY, DeepReaderPalette.DARK_PRIMARY)
        assertBodyContrast(DeepReaderPalette.DARK_ON_SECONDARY, DeepReaderPalette.DARK_SECONDARY)
    }

    @Test
    fun readerAccentMeetsWcagAaInEveryTheme() {
        assertBodyContrast(DeepReaderPalette.LIGHT_READER_ACCENT, DeepReaderPalette.LIGHT_BACKGROUND)
        assertBodyContrast(DeepReaderPalette.LIGHT_READER_ACCENT, DeepReaderPalette.LIGHT_SURFACE)
        assertBodyContrast(DeepReaderPalette.SEPIA_READER_ACCENT, DeepReaderPalette.SEPIA_BACKGROUND)
        assertBodyContrast(DeepReaderPalette.SEPIA_READER_ACCENT, DeepReaderPalette.SEPIA_SURFACE)
        assertBodyContrast(DeepReaderPalette.DARK_READER_ACCENT, DeepReaderPalette.DARK_BACKGROUND)
        assertBodyContrast(DeepReaderPalette.DARK_READER_ACCENT, DeepReaderPalette.DARK_SURFACE)
    }

    @Test
    fun darkReaderAccentMeetsAaOnPlainDarkSurfaces() {
        assertBodyContrast(DeepReaderPalette.DARK_READER_ACCENT, 0xFF121212)
        assertBodyContrast(DeepReaderPalette.DARK_READER_ACCENT, 0xFF1E1E1E)
    }

    @Test
    fun errorRolesMeetWcagAa() {
        assertBodyContrast(DeepReaderPalette.LIGHT_ON_ERROR, DeepReaderPalette.LIGHT_ERROR)
        assertBodyContrast(DeepReaderPalette.LIGHT_ON_ERROR_CONTAINER, DeepReaderPalette.LIGHT_ERROR_CONTAINER)
        assertBodyContrast(DeepReaderPalette.SEPIA_ON_ERROR, DeepReaderPalette.SEPIA_ERROR)
        assertBodyContrast(DeepReaderPalette.SEPIA_ON_ERROR_CONTAINER, DeepReaderPalette.SEPIA_ERROR_CONTAINER)
        assertBodyContrast(DeepReaderPalette.DARK_ON_ERROR, DeepReaderPalette.DARK_ERROR)
        assertBodyContrast(DeepReaderPalette.DARK_ON_ERROR_CONTAINER, DeepReaderPalette.DARK_ERROR_CONTAINER)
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
    }

    @Test
    fun variantsExposeTheirSchemeAndReaderColors() {
        assertEquals(LightColors, ThemeVariant.LIGHT.colorScheme)
        assertEquals(SepiaColors, ThemeVariant.SEPIA.colorScheme)
        assertEquals(DarkColors, ThemeVariant.DARK.colorScheme)

        assertEquals(Color(DeepReaderPalette.LIGHT_READER_ACCENT), ThemeVariant.LIGHT.deepReaderColors.readerAccent)
        assertEquals(Color(DeepReaderPalette.SEPIA_READER_ACCENT), ThemeVariant.SEPIA.deepReaderColors.readerAccent)
        assertEquals(Color(DeepReaderPalette.DARK_READER_ACCENT), ThemeVariant.DARK.deepReaderColors.readerAccent)
    }

    @Test
    fun onlyDarkVariantUsesLightSystemBarIcons() {
        assertFalse(ThemeVariant.LIGHT.isDark)
        assertFalse(ThemeVariant.SEPIA.isDark)
        assertTrue(ThemeVariant.DARK.isDark)
    }

    private fun assertBodyContrast(foreground: Long, background: Long) {
        val ratio = ContrastRatio.of(foreground, background)
        val formatted = String.format(Locale.US, "%.2f", ratio)
        val foregroundHex = foreground.toString(16).uppercase(Locale.US)
        val backgroundHex = background.toString(16).uppercase(Locale.US)
        assertTrue(
            ratio >= MIN_BODY_CONTRAST,
            "contrast $formatted:1 is below $MIN_BODY_CONTRAST:1 for #$foregroundHex on #$backgroundHex"
        )
    }
}
