package ru.tinyops.deepreader.ui.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AddArticleSheetTest {
    @Test
    fun acceptsEverySupportedYouTubeLinkShape() {
        val links = listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ&t=42s",
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
            "https://www.youtube.com/live/dQw4w9WgXcQ"
        )

        links.forEach { link -> assertNull(youTubeUrlError(link), link) }
    }

    @Test
    fun reportsAMissingYouTubeLink() {
        assertEquals(AddArticleError.YouTubeRequired, youTubeUrlError("   "))
    }

    @Test
    fun rejectsLinksFromOtherSites() {
        assertEquals(AddArticleError.YouTubeHost, youTubeUrlError("https://example.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test
    fun rejectsPlaylistsAndChannelsWithoutAVideo() {
        assertEquals(
            AddArticleError.YouTubeNoVideo,
            youTubeUrlError("https://www.youtube.com/playlist?list=PL1234567890")
        )
        assertEquals(AddArticleError.YouTubeNoVideo, youTubeUrlError("https://www.youtube.com/@somechannel"))
    }

    @Test
    fun rejectsMalformedVideoIdentifiers() {
        assertEquals(AddArticleError.YouTubeInvalid, youTubeUrlError("https://youtu.be/short"))
        assertEquals(AddArticleError.YouTubeInvalid, youTubeUrlError("not a url"))
    }

    @Test
    fun detectsAYouTubeLinkPastedIntoUrlMode() {
        assertTrue(detectsYouTubeLink("https://youtu.be/dQw4w9WgXcQ"))
        assertFalse(detectsYouTubeLink("https://example.com/post"))
        assertFalse(detectsYouTubeLink(""))
    }

    @Test
    fun youTubeSubmissionNeedsAConfiguredProvider() {
        val link = "https://youtu.be/dQw4w9WgXcQ"

        assertFalse(canSubmit(AddArticleMode.YOUTUBE, url = link, text = "", isAudioConfigured = false))
        assertFalse(canSubmit(AddArticleMode.YOUTUBE, url = "  ", text = "", isAudioConfigured = true))
        assertTrue(canSubmit(AddArticleMode.YOUTUBE, url = link, text = "", isAudioConfigured = true))
    }

    @Test
    fun urlAndTextSubmissionKeepTheirOwnRules() {
        assertTrue(canSubmit(AddArticleMode.URL, url = "https://example.com", text = "", isAudioConfigured = false))
        assertFalse(canSubmit(AddArticleMode.URL, url = "", text = "", isAudioConfigured = true))
        assertTrue(canSubmit(AddArticleMode.TEXT, url = "", text = "body", isAudioConfigured = false))
        assertFalse(canSubmit(AddArticleMode.TEXT, url = "", text = " ", isAudioConfigured = true))
    }
}
