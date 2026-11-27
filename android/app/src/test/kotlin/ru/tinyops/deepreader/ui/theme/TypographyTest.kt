package ru.tinyops.deepreader.ui.theme

import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TypographyTest {
    @Test
    fun fontSizePresetsMatchSyncedScale() {
        assertEquals(15.sp, ReaderFontSize.S.size)
        assertEquals(17.sp, ReaderFontSize.M.size)
        assertEquals(20.sp, ReaderFontSize.L.size)
        assertEquals(24.sp, ReaderFontSize.XL.size)
    }

    @Test
    fun lineHeightMultipliersMatchSyncedScale() {
        assertEquals(1.5f, ReaderLineHeight.COMPACT.multiplier)
        assertEquals(1.8f, ReaderLineHeight.NORMAL.multiplier)
        assertEquals(2.1f, ReaderLineHeight.RELAXED.multiplier)
    }

    @Test
    fun measureWidthsMatchSyncedScale() {
        assertEquals(512.dp, ReaderMeasure.NARROW.width)
        assertEquals(640.dp, ReaderMeasure.MEDIUM.width)
        assertEquals(768.dp, ReaderMeasure.WIDE.width)
    }

    @Test
    fun readerTextStyleCombinesSizeAndLineHeight() {
        ReaderFontSize.entries.forEach { size ->
            ReaderLineHeight.entries.forEach { lineHeight ->
                val style = readerTextStyle(ReaderFont.ATKINSON_HYPERLEGIBLE, size, lineHeight)
                assertEquals(size.size, style.fontSize)
                assertEquals(
                    size.size.value * lineHeight.multiplier,
                    style.lineHeight.value,
                    0.01f,
                    "line height for ${size.name}/${lineHeight.name}"
                )
            }
        }
    }

    @Test
    fun everyReaderFontMapsToADistinctFamilyWithThreeStyles() {
        val families = ReaderFont.entries.map(::readerFontFamily)
        assertEquals(ReaderFont.entries.size, families.distinct().size)

        families.forEach { family ->
            assertTrue(family is FontListFontFamily, "reader fonts must resolve from bundled resources")
            val fonts = (family as FontListFontFamily).fonts
            assertEquals(3, fonts.size)
            assertTrue(fonts.any { it.weight == FontWeight.Normal && it.style == FontStyle.Normal })
            assertTrue(fonts.any { it.weight == FontWeight.Normal && it.style == FontStyle.Italic })
            assertTrue(fonts.any { it.weight == FontWeight.Bold && it.style == FontStyle.Normal })
        }
    }

    @Test
    fun uiTypographyUsesInterForEveryRole() {
        val styles = with(DeepReaderTypography) {
            listOf(
                displayLarge,
                displayMedium,
                displaySmall,
                headlineLarge,
                headlineMedium,
                headlineSmall,
                titleLarge,
                titleMedium,
                titleSmall,
                bodyLarge,
                bodyMedium,
                bodySmall,
                labelLarge,
                labelMedium,
                labelSmall
            )
        }
        styles.forEach { style -> assertEquals(InterFontFamily, style.fontFamily) }
    }
}
