package ru.tinyops.deepreader.data.share

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class SharePayloadParserTest {
    @Test
    fun bareHttpsUrlWithSurroundingWhitespaceOpensUrlMode() {
        val payload = SharePayloadParser.parse("  https://example.com/post  ", null)

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("https://example.com/post", payload?.url)
        assertEquals("", payload?.title)
        assertEquals("", payload?.text)
    }

    @Test
    fun bareHttpUrlOpensUrlMode() {
        val payload = SharePayloadParser.parse("\nhttp://example.com/a?b=1\n", "")

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("http://example.com/a?b=1", payload?.url)
    }

    @Test
    fun bareUrlDropsTrailingSentencePunctuation() {
        val payload = SharePayloadParser.parse("https://example.com/post.", null)

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("https://example.com/post", payload?.url)
    }

    @Test
    fun bareUrlKeepsBalancedParentheses() {
        val payload = SharePayloadParser.parse("https://en.wikipedia.org/wiki/Rust_(programming_language)", null)

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("https://en.wikipedia.org/wiki/Rust_(programming_language)", payload?.url)
    }

    @Test
    fun chromeShareLineWithQueryParamsOpensUrlMode() {
        val payload = SharePayloadParser.parse("Title - Site https://example.com/a?b=1", null)

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("https://example.com/a?b=1", payload?.url)
        assertEquals("Title - Site", payload?.title)
    }

    @Test
    fun shareLineUsesSubjectAsTitle() {
        val payload = SharePayloadParser.parse(
            "Ask HN: What are you working on? https://news.ycombinator.com/item?id=42",
            "Ask HN: What are you working on?"
        )

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("https://news.ycombinator.com/item?id=42", payload?.url)
        assertEquals("Ask HN: What are you working on?", payload?.title)
    }

    @Test
    fun shareLineDropsTrailingTitleSeparator() {
        val payload = SharePayloadParser.parse("Example Domain - https://example.com", null)

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("Example Domain", payload?.title)
    }

    @Test
    fun multiParagraphProseWithIncidentalLinkStaysTextMode() {
        val text = """
            The first paragraph mentions an article at https://example.com/post that is worth reading.

            The second paragraph continues the argument without any link.

            The third paragraph closes the thought.
        """.trimIndent()

        val payload = SharePayloadParser.parse(text, null)

        assertEquals(ShareMode.TEXT, payload?.mode)
        assertEquals(text, payload?.text)
        assertEquals("", payload?.title)
        assertEquals("", payload?.url)
    }

    @Test
    fun proseUsesSubjectAsTitle() {
        val text = "Some thoughts about reading long articles.\n\nThe web rewards skimming."

        val payload = SharePayloadParser.parse(text, "  Reading notes  ")

        assertEquals(ShareMode.TEXT, payload?.mode)
        assertEquals("Reading notes", payload?.title)
        assertEquals(text, payload?.text)
    }

    @Test
    fun lineWithTwoLinksStaysTextMode() {
        val text = "Compare https://example.com/a and https://example.com/b"

        val payload = SharePayloadParser.parse(text, null)

        assertEquals(ShareMode.TEXT, payload?.mode)
        assertEquals(text, payload?.text)
    }

    @Test
    fun subjectWithoutTextOpensEmptyTextPayload() {
        val payload = SharePayloadParser.parse(null, "Shared from a reader")

        assertEquals(ShareMode.TEXT, payload?.mode)
        assertEquals("Shared from a reader", payload?.title)
        assertEquals("", payload?.text)
    }

    @Test
    fun missingPayloadReturnsNull() {
        assertNull(SharePayloadParser.parse(null, null))
        assertNull(SharePayloadParser.parse("   ", "  "))
        assertNull(SharePayloadParser.parse("", ""))
    }

    @Test
    fun nonUrlTextOpensTextMode() {
        val payload = SharePayloadParser.parse("Just a note without a link", null)

        assertEquals(ShareMode.TEXT, payload?.mode)
        assertEquals("Just a note without a link", payload?.text)
        assertEquals("", payload?.title)
    }

    @Test
    fun bareShortYoutubeLinkOpensYoutubeMode() {
        val payload = SharePayloadParser.parse("https://youtu.be/dQw4w9WgXcQ", null)

        assertEquals(ShareMode.YOUTUBE, payload?.mode)
        assertEquals(CANONICAL_URL, payload?.url)
        assertEquals("", payload?.title)
    }

    @Test
    fun watchLinkWithTrackingParamsOpensYoutubeMode() {
        val payload = SharePayloadParser.parse(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=abc123&list=PL123",
            null
        )

        assertEquals(ShareMode.YOUTUBE, payload?.mode)
        assertEquals(CANONICAL_URL, payload?.url)
    }

    @Test
    fun mobileAndMusicHostsOpenYoutubeMode() {
        val mobile = SharePayloadParser.parse("https://m.youtube.com/watch?v=dQw4w9WgXcQ", null)
        val music = SharePayloadParser.parse("https://music.youtube.com/watch?v=dQw4w9WgXcQ", null)

        assertEquals(ShareMode.YOUTUBE, mobile?.mode)
        assertEquals(CANONICAL_URL, mobile?.url)
        assertEquals(ShareMode.YOUTUBE, music?.mode)
        assertEquals(CANONICAL_URL, music?.url)
    }

    @Test
    fun shortsAndLiveLinksOpenYoutubeMode() {
        val shorts = SharePayloadParser.parse("https://youtube.com/shorts/dQw4w9WgXcQ", null)
        val live = SharePayloadParser.parse("https://www.youtube.com/live/dQw4w9WgXcQ", null)

        assertEquals(ShareMode.YOUTUBE, shorts?.mode)
        assertEquals(CANONICAL_URL, shorts?.url)
        assertEquals(ShareMode.YOUTUBE, live?.mode)
        assertEquals(CANONICAL_URL, live?.url)
    }

    @Test
    fun youtubeAppShareLineExtractsTitle() {
        val payload = SharePayloadParser.parse(
            "Never Gonna Give You Up https://youtu.be/dQw4w9WgXcQ?si=abc123",
            null
        )

        assertEquals(ShareMode.YOUTUBE, payload?.mode)
        assertEquals(CANONICAL_URL, payload?.url)
        assertEquals("Never Gonna Give You Up", payload?.title)
    }

    @Test
    fun youtubeShareSubjectBecomesTitle() {
        val payload = SharePayloadParser.parse(
            "https://youtu.be/dQw4w9WgXcQ?si=abc123",
            "Never Gonna Give You Up"
        )

        assertEquals(ShareMode.YOUTUBE, payload?.mode)
        assertEquals(CANONICAL_URL, payload?.url)
        assertEquals("Never Gonna Give You Up", payload?.title)
    }

    @Test
    fun channelLinkStaysUrlMode() {
        val payload = SharePayloadParser.parse("https://www.youtube.com/@tinyops", null)

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("https://www.youtube.com/@tinyops", payload?.url)
    }

    @Test
    fun playlistLinkStaysUrlMode() {
        val payload = SharePayloadParser.parse("https://www.youtube.com/playlist?list=PL123", null)

        assertEquals(ShareMode.URL, payload?.mode)
        assertEquals("https://www.youtube.com/playlist?list=PL123", payload?.url)
    }

    @Test
    fun isValidYoutubeUrlAcceptsVideoLinksOnly() {
        assertEquals(true, SharePayloadParser.isValidYouTubeUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(true, SharePayloadParser.isValidYouTubeUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals(false, SharePayloadParser.isValidYouTubeUrl("https://www.youtube.com/@tinyops"))
        assertEquals(false, SharePayloadParser.isValidYouTubeUrl("https://example.com/post"))
    }

    private companion object {
        const val CANONICAL_URL = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
    }
}
