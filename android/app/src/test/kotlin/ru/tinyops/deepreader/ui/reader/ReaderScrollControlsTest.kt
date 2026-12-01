package ru.tinyops.deepreader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderScrollControlsTest {

    @Test
    fun theResumeControlAppearsOnceTheViewportFallsBehind() {
        assertEquals(50, readerResumePercent(anchor = 500, current = 0, tokenCount = 1000))
        assertEquals(50, readerResumePercent(anchor = 500, current = 400, tokenCount = 1000))
        assertNull(readerResumePercent(anchor = 500, current = 480, tokenCount = 1000))
        assertNull(readerResumePercent(anchor = 500, current = 500, tokenCount = 1000))
        assertNull(readerResumePercent(anchor = 500, current = 600, tokenCount = 1000))
    }

    @Test
    fun theResumeControlStaysHiddenWithoutAReachablePosition() {
        assertNull(readerResumePercent(anchor = 0, current = 0, tokenCount = 1000))
        assertNull(readerResumePercent(anchor = -1, current = 0, tokenCount = 1000))
        assertNull(readerResumePercent(anchor = 500, current = 0, tokenCount = 0))
    }

    @Test
    fun theBackToTopControlFollowsTheScrollPastTheTop() {
        assertFalse(readerScrolledPastTop(firstVisibleIndex = 0, firstVisibleOffset = 0, thresholdPx = 500))
        assertFalse(readerScrolledPastTop(firstVisibleIndex = 0, firstVisibleOffset = 500, thresholdPx = 500))
        assertTrue(readerScrolledPastTop(firstVisibleIndex = 0, firstVisibleOffset = 501, thresholdPx = 500))
        assertTrue(readerScrolledPastTop(firstVisibleIndex = 2, firstVisibleOffset = 0, thresholdPx = 500))
    }
}
