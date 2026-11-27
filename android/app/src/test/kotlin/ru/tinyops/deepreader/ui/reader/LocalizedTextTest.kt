package ru.tinyops.deepreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocalizedTextTest {
    @Test
    fun tagsTheWholeTranslationWithTheTargetLanguage() {
        val annotated = localizedText("privet mir", "ru")

        val locale = annotated.spanStyles.single()
        assertEquals(0, locale.start)
        assertEquals("privet mir".length, locale.end)
        assertEquals(1, locale.item.localeList?.size)
        assertEquals("ru", locale.item.localeList?.get(0)?.language)
    }

    @Test
    fun leavesPlainRunsUntagged() {
        assertTrue(localizedText("plain", "").spanStyles.isEmpty())
        assertTrue(localizedText("", "ru").spanStyles.isEmpty())
    }
}
