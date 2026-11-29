package ru.tinyops.deepreader.data.audio

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YoutubeAudioExtractorTest {
    @Test
    fun downloadProgressUsesFivePercentSteps() {
        assertFalse(shouldReportDownloadProgress(percent = 4, lastPercent = 0, elapsedMillis = 5_000))
        assertTrue(shouldReportDownloadProgress(percent = 5, lastPercent = 0, elapsedMillis = 1_000))
    }

    @Test
    fun downloadProgressWaitsBetweenUpdatesButAlwaysReportsCompletion() {
        assertFalse(shouldReportDownloadProgress(percent = 10, lastPercent = 5, elapsedMillis = 999))
        assertTrue(shouldReportDownloadProgress(percent = 100, lastPercent = 95, elapsedMillis = 0))
        assertFalse(shouldReportDownloadProgress(percent = 100, lastPercent = 100, elapsedMillis = 5_000))
    }
}
