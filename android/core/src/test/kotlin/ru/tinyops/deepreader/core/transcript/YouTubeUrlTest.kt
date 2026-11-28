package ru.tinyops.deepreader.core.transcript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import ru.tinyops.deepreader.core.transcript.YouTubeUrlResult.Invalid
import ru.tinyops.deepreader.core.transcript.YouTubeUrlResult.Valid

private const val VIDEO_ID = "dQw4w9WgXcQ"

class YouTubeUrlTest {
    @Test
    fun parsesAPlainWatchLink() {
        val parsed = YouTubeUrl.parse("https://www.youtube.com/watch?v=$VIDEO_ID")

        assertEquals(VIDEO_ID, parsed?.videoId)
        assertEquals("https://www.youtube.com/watch?v=$VIDEO_ID", parsed?.canonicalUrl)
    }

    @Test
    fun stripsExtraWatchQueryParameters() {
        val parsed = YouTubeUrl.parse("https://www.youtube.com/watch?v=$VIDEO_ID&t=42&si=share&list=PL123")

        assertEquals(VIDEO_ID, parsed?.videoId)
    }

    @Test
    fun acceptsTheVideoIdAfterOtherQueryParameters() {
        val parsed = YouTubeUrl.parse("https://www.youtube.com/watch?feature=share&v=$VIDEO_ID")

        assertEquals(VIDEO_ID, parsed?.videoId)
    }

    @Test
    fun acceptsTheRootPathWithAVideoParameter() {
        assertEquals(VIDEO_ID, YouTubeUrl.parse("https://youtube.com/?v=$VIDEO_ID")?.videoId)
    }

    @Test
    fun parsesTheShortHostWithExtraParametersAndFragment() {
        val parsed = YouTubeUrl.parse("https://youtu.be/$VIDEO_ID?si=abc&t=15#t=20")

        assertEquals(VIDEO_ID, parsed?.videoId)
    }

    @Test
    fun parsesShortsLiveAndEmbedLinks() {
        for (path in listOf("shorts", "live", "embed")) {
            assertEquals(VIDEO_ID, YouTubeUrl.parse("https://www.youtube.com/$path/$VIDEO_ID")?.videoId, path)
        }
    }

    @Test
    fun acceptsMobileAndMusicHosts() {
        assertEquals(VIDEO_ID, YouTubeUrl.parse("https://m.youtube.com/watch?v=$VIDEO_ID")?.videoId)
        assertEquals(VIDEO_ID, YouTubeUrl.parse("https://music.youtube.com/watch?v=$VIDEO_ID")?.videoId)
    }

    @Test
    fun acceptsAnUppercaseSchemeAndSurroundingWhitespace() {
        assertEquals(VIDEO_ID, YouTubeUrl.parse("  HTTPS://WWW.YouTube.com/watch?v=$VIDEO_ID  ")?.videoId)
    }

    @Test
    fun buildsATimestampUrlAndClampsNegativeSeconds() {
        val parsed = YouTubeUrl.parse("https://youtu.be/$VIDEO_ID")!!

        assertEquals("https://youtu.be/$VIDEO_ID?t=195", parsed.timestampUrl(195))
        assertEquals("https://youtu.be/$VIDEO_ID?t=0", parsed.timestampUrl(-5))
    }

    @Test
    fun rejectsLinksWithoutAnHttpScheme() {
        assertEquals(Invalid(YouTubeUrlError.NOT_HTTP_URL), YouTubeUrl.validate("ftp://youtube.com/watch?v=$VIDEO_ID"))
        assertEquals(Invalid(YouTubeUrlError.NOT_HTTP_URL), YouTubeUrl.validate("javascript:alert(1)"))
        assertEquals(Invalid(YouTubeUrlError.NOT_HTTP_URL), YouTubeUrl.validate("www.youtube.com/watch?v=$VIDEO_ID"))
        assertEquals(Invalid(YouTubeUrlError.NOT_HTTP_URL), YouTubeUrl.validate(""))
    }

    @Test
    fun rejectsNonYouTubeHosts() {
        assertEquals(Invalid(YouTubeUrlError.NOT_YOUTUBE_HOST), YouTubeUrl.validate("https://vimeo.com/12345"))
        assertEquals(
            Invalid(YouTubeUrlError.NOT_YOUTUBE_HOST),
            YouTubeUrl.validate("https://youtube.com.example.com/watch?v=$VIDEO_ID")
        )
        assertEquals(Invalid(YouTubeUrlError.NOT_YOUTUBE_HOST), YouTubeUrl.validate("https://notyoutube/$VIDEO_ID"))
    }

    @Test
    fun rejectsChannelAndPlaylistLinks() {
        val urls = listOf(
            "https://www.youtube.com/playlist?list=PL123",
            "https://www.youtube.com/channel/UC123",
            "https://www.youtube.com/@channel",
            "https://www.youtube.com/c/channel",
            "https://www.youtube.com/user/channel",
            "https://www.youtube.com/watch?list=PL123"
        )
        for (url in urls) {
            assertEquals(Invalid(YouTubeUrlError.MISSING_VIDEO_ID), YouTubeUrl.validate(url), url)
            assertNull(YouTubeUrl.parse(url), url)
        }
    }

    @Test
    fun rejectsAMissingVideoId() {
        assertEquals(Invalid(YouTubeUrlError.MISSING_VIDEO_ID), YouTubeUrl.validate("https://youtu.be/"))
        assertEquals(Invalid(YouTubeUrlError.MISSING_VIDEO_ID), YouTubeUrl.validate("https://www.youtube.com/shorts/"))
        assertEquals(Invalid(YouTubeUrlError.MISSING_VIDEO_ID), YouTubeUrl.validate("https://www.youtube.com/"))
    }

    @Test
    fun rejectsMalformedVideoIds() {
        val ids = listOf("short", "dQw4w9WgXc", "dQw4w9WgXcQQ", "dQw4w9WgX!Q")
        for (id in ids) {
            assertEquals(
                Invalid(YouTubeUrlError.INVALID_VIDEO_ID),
                YouTubeUrl.validate("https://www.youtube.com/watch?v=$id"),
                id
            )
        }
    }

    @Test
    fun keepsAValidIdWithDashesAndUnderscores() {
        assertEquals("a-b_c1D2e3F", YouTubeUrl.parse("https://youtu.be/a-b_c1D2e3F")?.videoId)
    }

    @Test
    fun reportsValidLinksThroughTheResultType() {
        assertIs<Valid>(YouTubeUrl.validate("https://youtu.be/$VIDEO_ID"))
    }
}
