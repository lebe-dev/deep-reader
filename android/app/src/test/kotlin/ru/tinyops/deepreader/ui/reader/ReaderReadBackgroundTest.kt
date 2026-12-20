package ru.tinyops.deepreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.Token

class ReaderReadBackgroundTest {
    @Test
    fun wrappedTextAdvancesByUtf8Bytes() {
        val text = "é🌱xyz"
        val run = ReaderSourceRun(0, text.length, 20)

        assertEquals(22, lineSourceOffset(text, 1, run))
        assertEquals(22, lineSourceOffset(text, 2, run))
        assertEquals(26, lineSourceOffset(text, 3, run))
        assertEquals(29, lineSourceOffset(text, text.length, run))
    }

    @Test
    fun savedBoundaryTakesPriorityOverTheResumeEstimate() {
        val tokens = listOf(Token(0, "a", 0, 1), Token(1, "b", 4, 5))
        val progress = Progress("article", 1, false, "2026-12-20T14:00:00Z")

        assertEquals(4, readerSavedBoundary(progress, tokens))
        assertEquals(0, readerSavedBoundary(progress.copy(readBoundary = 0), tokens))
        assertNull(readerSavedBoundary(progress.copy(readBoundary = Progress.CLEARED_BOUNDARY), tokens))
    }
}
