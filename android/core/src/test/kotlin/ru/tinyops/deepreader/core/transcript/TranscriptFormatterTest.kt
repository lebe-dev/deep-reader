package ru.tinyops.deepreader.core.transcript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.reader.HeadingBlock
import ru.tinyops.deepreader.core.reader.InlineSegment
import ru.tinyops.deepreader.core.reader.ParagraphBlock
import ru.tinyops.deepreader.core.reader.buildMarkdownBlocks
import ru.tinyops.deepreader.core.reader.wordTokens

private const val VIDEO_ID = "dQw4w9WgXcQ"

class TranscriptFormatterTest {
    @Test
    fun returnsAnEmptyStringWithoutSpeech() {
        assertEquals("", format(emptyList()))
        assertEquals("", format(listOf(segment(0.0, 1.0, "   "))))
    }

    @Test
    fun formatsASingleChunkWithClickableTimestamps() {
        val markdown = format(listOf(segment(0.0, 3.0, "Hello world.")))

        assertEquals("[00:00](https://youtu.be/$VIDEO_ID?t=0) Hello world.", markdown)
    }

    @Test
    fun omitsTimestampsWhenDisabled() {
        val markdown = format(listOf(segment(0.0, 3.0, "Hello world.")), includeTimestamps = false)

        assertEquals("Hello world.", markdown)
    }

    @Test
    fun collapsesWhitespaceInsideSegments() {
        val markdown = format(listOf(segment(0.0, 3.0, "  Hello\n\nthere    friend  ")), includeTimestamps = false)

        assertEquals("Hello there friend", markdown)
    }

    @Test
    fun emitsAChapterHeadingWithItsTimelineLinkAndKeepsTheIntroHeadingless() {
        val segments = listOf(
            segment(0.0, 5.0, "Intro words."),
            segment(60.0, 65.0, "Chapter words.")
        )
        val chapters = listOf(VideoChapter(60.0, 120.0, "Middle"))

        val markdown = format(segments, chapters)

        assertEquals(
            "[00:00](https://youtu.be/$VIDEO_ID?t=0) Intro words.\n\n" +
                "## [01:00](https://youtu.be/$VIDEO_ID?t=60) Middle\n\n" +
                "[01:00](https://youtu.be/$VIDEO_ID?t=60) Chapter words.",
            markdown
        )
    }

    @Test
    fun aChapterHeadingLinksTheFirstTranscribedSecond() {
        val segments = listOf(
            segment(0.0, 2.0, "Opening words."),
            segment(64.0, 66.0, "Chapter words.")
        )
        val chapters = listOf(VideoChapter(60.0, 120.0, "Middle"))

        val markdown = format(segments, chapters, includeTimestamps = true)

        assertTrue(markdown.contains("## [01:04](https://youtu.be/$VIDEO_ID?t=64) Middle"))
    }

    @Test
    fun omitsTheChapterTimelineLinkWhenTimestampsAreDisabled() {
        val segments = listOf(segment(60.0, 65.0, "Chapter words."))
        val chapters = listOf(VideoChapter(60.0, 120.0, "Middle"))

        val markdown = format(segments, chapters, includeTimestamps = false)

        assertEquals("## Middle\n\nChapter words.", markdown)
    }

    @Test
    fun assignsASegmentJustBeforeAChapterToThatChapter() {
        val segments = listOf(segment(29.5, 31.0, "Chapter opening."))
        val chapters = listOf(VideoChapter(30.0, 90.0, "Start"))

        val markdown = format(segments, chapters, includeTimestamps = false)

        assertEquals("## Start\n\nChapter opening.", markdown)
    }

    @Test
    fun sortsChaptersAndSkipsEmptyOnes() {
        val segments = listOf(segment(0.0, 2.0, "First."), segment(100.0, 102.0, "Second."))
        val chapters = listOf(
            VideoChapter(100.0, 200.0, "Later"),
            VideoChapter(0.0, 50.0, "Earlier"),
            VideoChapter(50.0, 100.0, "Empty")
        )

        val markdown = format(segments, chapters, includeTimestamps = false)

        assertEquals("## Earlier\n\nFirst.\n\n## Later\n\nSecond.", markdown)
    }

    @Test
    fun skipsAChapterWithABlankTitle() {
        val markdown = format(listOf(segment(0.0, 2.0, "Words.")), listOf(VideoChapter(0.0, 10.0, "  ")))

        assertEquals("[00:00](https://youtu.be/$VIDEO_ID?t=0) Words.", markdown)
    }

    @Test
    fun normalizesChapterTitleSpacing() {
        val markdown = format(
            listOf(segment(0.0, 2.0, "Words.")),
            listOf(VideoChapter(0.0, 10.0, "  Slab   Allocation ")),
            includeTimestamps = false
        )

        assertEquals("## Slab Allocation\n\nWords.", markdown)
    }

    @Test
    fun breaksParagraphsOnAPause() {
        val segments = listOf(segment(0.0, 2.0, "First sentence."), segment(4.0, 6.0, "Second after a pause."))

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("First sentence.\n\nSecond after a pause.", markdown)
    }

    @Test
    fun keepsAShortPauseInsideOneParagraph() {
        val segments = listOf(segment(0.0, 2.0, "First sentence."), segment(3.0, 5.0, "Second close by."))

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("First sentence. Second close by.", markdown)
    }

    @Test
    fun breaksALongParagraphAtASentenceBoundary() {
        val longSentence = "a".repeat(379) + "."
        val segments = listOf(segment(0.0, 5.0, longSentence), segment(5.0, 7.0, "Next sentence."))

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("$longSentence\n\nNext sentence.", markdown)
    }

    @Test
    fun breaksALongParagraphWithoutPunctuationAtTheHardLimit() {
        val runOn = "word ".repeat(131).trim()
        val segments = listOf(segment(0.0, 5.0, runOn), segment(5.0, 7.0, "Tail words."))

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("$runOn\n\nTail words.", markdown)
    }

    @Test
    fun formatsMinutesAndHoursTimestamps() {
        val segments = listOf(
            segment(65.0, 70.0, "One minute in."),
            segment(3723.0, 3730.0, "Past an hour.")
        )

        val markdown = format(segments)

        assertEquals(
            "[01:05](https://youtu.be/$VIDEO_ID?t=65) One minute in.\n\n" +
                "[1:02:03](https://youtu.be/$VIDEO_ID?t=3723) Past an hour.",
            markdown
        )
    }

    @Test
    fun trimsWordsRepeatedAcrossAChunkBoundary() {
        val segments = listOf(
            segment(0.0, 5.0, "We are going to look at the allocator"),
            segment(5.0, 9.0, "look at the allocator internals today")
        )

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("We are going to look at the allocator internals today", markdown)
    }

    @Test
    fun keepsAShortSingleWordRepeat() {
        val segments = listOf(
            segment(0.0, 2.0, "I want to"),
            segment(2.0, 5.0, "to be clear, we start")
        )

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("I want to to be clear, we start", markdown)
    }

    @Test
    fun trimsARepeatedLongSingleWord() {
        val segments = listOf(
            segment(0.0, 2.0, "This is the transcription"),
            segment(2.0, 5.0, "transcription begins here")
        )

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("This is the transcription begins here", markdown)
    }

    @Test
    fun dropsSilenceArtifacts() {
        val segments = listOf(
            segment(0.0, 1.0, "[Music]"),
            segment(1.0, 3.0, "Real words."),
            segment(3.0, 4.0, "Thank you for watching."),
            segment(4.0, 5.0, "Subtitles by the Amara.org community")
        )

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("Real words.", markdown)
    }

    @Test
    fun dropsAFillerWordThatEchoesItsNeighbour() {
        val segments = listOf(
            segment(0.0, 2.0, "Hello there"),
            segment(2.0, 3.0, "you"),
            segment(3.0, 5.0, "you know what")
        )

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("Hello there you know what", markdown)
    }

    @Test
    fun keepsAStandaloneWordThatDoesNotEcho() {
        val segments = listOf(segment(0.0, 2.0, "Now"), segment(2.0, 3.0, "you"), segment(3.0, 5.0, "can start"))

        val markdown = format(segments, includeTimestamps = false)

        assertEquals("Now you can start", markdown)
    }

    @Test
    fun escapesLeadingMarkdownControlCharacters() {
        val cases = mapOf(
            "# Not a heading" to "\\# Not a heading",
            "> Not a quote" to "\\> Not a quote",
            "- Not a list" to "\\- Not a list",
            "* Not a list" to "\\* Not a list",
            "1. Not a list" to "1\\. Not a list",
            "---" to "\\---"
        )
        for ((spoken, expected) in cases) {
            assertEquals(expected, format(listOf(segment(0.0, 2.0, spoken)), includeTimestamps = false), spoken)
        }
    }

    @Test
    fun leavesSpokenProseUntouchedWhenTimestampsLeadTheParagraph() {
        val markdown = format(listOf(segment(0.0, 2.0, "# literally hashes")))

        assertEquals("[00:00](https://youtu.be/$VIDEO_ID?t=0) # literally hashes", markdown)
    }

    @Test
    fun producesMarkdownTheReaderParsesIntoHeadingsAndLinks() {
        val segments = listOf(
            segment(0.0, 3.0, "Welcome back to the channel."),
            segment(60.0, 63.0, "The core idea is simple.")
        )
        val chapters = listOf(VideoChapter(60.0, 120.0, "Introduction"))

        val blocks = buildMarkdownBlocks(wordTokens(format(segments, chapters)), format(segments, chapters))

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        val link = paragraph.inline.filterIsInstance<InlineSegment.Link>().single()
        assertEquals("00:00", link.text)
        assertEquals("https://youtu.be/$VIDEO_ID?t=0", link.url)

        val heading = assertIs<HeadingBlock>(blocks[1])
        assertEquals(2, heading.level)
        val headingLink = heading.inline.filterIsInstance<InlineSegment.Link>().single()
        assertEquals("01:00", headingLink.text)
        assertEquals("https://youtu.be/$VIDEO_ID?t=60", headingLink.url)
        val title = heading.inline.filterIsInstance<InlineSegment.Word>().joinToString(" ") { it.text }
        assertEquals("Introduction", title)
    }

    @Test
    fun escapesSpokenTextSoItIsNotParsedAsAHeading() {
        val markdown = format(listOf(segment(0.0, 2.0, "# Deep reader is not a heading")), includeTimestamps = false)

        val blocks = buildMarkdownBlocks(wordTokens(markdown), markdown)

        assertIs<ParagraphBlock>(blocks.single())
        assertTrue(markdown.startsWith("\\#"))
    }

    private fun format(
        segments: List<TranscriptSegment>,
        chapters: List<VideoChapter> = emptyList(),
        includeTimestamps: Boolean = true
    ): String = TranscriptFormatter.format(VIDEO_ID, segments, chapters, includeTimestamps)

    private fun segment(startSec: Double, endSec: Double, text: String): TranscriptSegment =
        TranscriptSegment(startSec, endSec, text)
}
