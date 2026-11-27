package ru.tinyops.deepreader.ui.words

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WordsFormattingTest {
    @Test
    fun translationCarriesTheTargetLanguageAndTheSearchHighlight() {
        val annotated = translated(
            text = "privet mir",
            query = "priv",
            language = "ru",
            highlight = Color.Yellow
        )

        assertEquals("privet mir", annotated.text)
        val locale = annotated.spanStyles.single { it.item.localeList != null }
        assertEquals(0, locale.start)
        assertEquals("privet mir".length, locale.end)
        assertEquals("ru", locale.item.localeList?.get(0)?.language)
        assertTrue(annotated.spanStyles.any { it.item.background != Color.Unspecified })
    }

    @Test
    fun blankLanguageLeavesTheTranslationUntagged() {
        val annotated = translated("privet", "priv", "", Color.Yellow)

        assertTrue(annotated.spanStyles.none { it.item.localeList != null })
    }

    @Test
    fun highlightsOnlyTheMatchingRun() {
        val annotated = highlighted("resilient fox", "fox", Color.Yellow)

        val highlight = annotated.spanStyles.single()
        assertEquals("resilient ".length, highlight.start)
        assertEquals("resilient fox".length, highlight.end)
    }
}
