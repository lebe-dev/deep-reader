package ru.tinyops.deepreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.reader.HeadingBlock
import ru.tinyops.deepreader.core.reader.InlineSegment
import ru.tinyops.deepreader.core.reader.buildMarkdownBlocks
import ru.tinyops.deepreader.core.tokenize.Tokenizer
import ru.tinyops.deepreader.core.transcript.TranscriptFormatter
import ru.tinyops.deepreader.core.transcript.TranscriptSegment
import ru.tinyops.deepreader.core.transcript.VideoChapter

/** Renders a formatted audio transcript through the same pipeline as the reader. */
class ReaderAudioTranscriptTest {
    private val tokens = Tokenizer.tokenize(TRANSCRIPT)

    private val items: List<ReaderListItem> = flatten(sourceType = SourceType.AUDIO, text = TRANSCRIPT)

    @Test
    fun parsesChapterHeadingsAsSecondLevelBlocks() {
        val blocks = buildMarkdownBlocks(tokens, TRANSCRIPT).filterIsInstance<HeadingBlock>()

        assertEquals(listOf(2, 2), blocks.map { it.level })
        assertEquals(
            listOf("Introduction", "Slab Allocation"),
            blocks.map { block -> inlineText(block.inline.filter { it !is InlineSegment.Link }).trim() }
        )
    }

    @Test
    fun rendersChapterHeadingsAsReaderHeadings() {
        val headings = items.filterIsInstance<HeadingItem>()

        assertEquals(listOf(2, 2), headings.map { it.level })
        assertEquals(listOf("00:00 Introduction", "01:00 Slab Allocation"), headings.map { inlineText(it.inline) })
    }

    @Test
    fun keepsTheTimelineLinkOnEveryChapterHeading() {
        val links = items.filterIsInstance<HeadingItem>()
            .flatMap { heading -> heading.inline.filterIsInstance<InlineSegment.Link>() }

        assertEquals(listOf("00:00", "01:00"), links.map { it.text })
        assertEquals(
            listOf("https://youtu.be/$VIDEO_ID?t=0", "https://youtu.be/$VIDEO_ID?t=60"),
            links.map { it.url }
        )
    }

    @Test
    fun buildsATableOfContentsBeforeTheTranscript() {
        val outline = items.filterIsInstance<ReaderOutlineItem>().single()

        assertEquals(listOf("Introduction", "Slab Allocation"), outline.entries.map { it.title })
        assertEquals(listOf("00:00", "01:00"), outline.entries.map { it.timestamp })

        val headings = items.filterIsInstance<HeadingItem>()
        assertEquals(headings.map { it.key }, outline.entries.map { it.targetKey })
        assertTrue(items.indexOf(outline) < items.indexOf(headings.first()))
    }

    @Test
    fun aTranscriptWithASingleChapterHasNoTableOfContents() {
        val single = TranscriptFormatter.format(
            videoId = VIDEO_ID,
            segments = listOf(TranscriptSegment(0.0, 5.0, "Only one section.")),
            chapters = listOf(VideoChapter(0.0, 60.0, "Introduction")),
            includeTimestamps = true
        )

        val flattened = flatten(sourceType = SourceType.AUDIO, text = single)

        assertTrue(flattened.none { it is ReaderOutlineItem })
    }

    @Test
    fun anArticleWithHeadingsHasNoTranscriptOutline() {
        val flattened = flatten(sourceType = SourceType.ARTICLE, text = TRANSCRIPT)

        assertTrue(flattened.none { it is ReaderOutlineItem })
    }

    @Test
    fun keepsTimestampLinksClickableWithExactSecondTargets() {
        val links = items.filterIsInstance<ParagraphItem>()
            .flatMap { paragraph -> paragraph.inline.filterIsInstance<InlineSegment.Link>() }

        assertEquals(listOf("00:00", "00:12", "01:00", "01:12"), links.map { it.text })
        assertEquals(
            listOf(
                "https://youtu.be/$VIDEO_ID?t=0",
                "https://youtu.be/$VIDEO_ID?t=12",
                "https://youtu.be/$VIDEO_ID?t=60",
                "https://youtu.be/$VIDEO_ID?t=72"
            ),
            links.map { it.url }
        )
    }

    @Test
    fun keepsSpokenWordsAsInteractiveTokens() {
        val words = items.filterIsInstance<ParagraphItem>()
            .flatMap { paragraph -> paragraph.inline.filterIsInstance<InlineSegment.Word>() }

        assertEquals(
            listOf(
                "Welcome", "back", "to", "the", "channel",
                "Today", "we", "look", "at", "memory", "allocators",
                "Slab", "allocation", "starts", "with", "a", "cache",
                "Each", "cache", "owns", "its", "own", "slabs"
            ),
            words.map { it.text }
        )
        words.forEach { word -> assertEquals(word.text, tokens[word.index].text) }
        assertFalse(words.any { it.text.startsWith("00") || it.text.startsWith("01") })
    }

    @Test
    fun doesNotGroupTheTranscriptAsACommentThread() {
        val paragraphs = items.filterIsInstance<ParagraphItem>()

        assertEquals(4, paragraphs.size)
        assertTrue(items.none { it is CommentHeaderItem })
        assertTrue(paragraphs.all { it.quote == QuoteMeta.NONE })
        assertEquals(0, items.count { it is HeadingItem && it.level != 2 })
    }

    private fun flatten(sourceType: String, text: String): List<ReaderListItem> = flattenReader(
        ReaderFlattenInput(
            header = testHeader(),
            content = ReaderContent(
                tokens = Tokenizer.tokenize(text),
                originalText = text,
                contentFormat = ContentFormat.MARKDOWN,
                sourceType = sourceType
            ),
            summary = "",
            glossary = emptyList(),
            collapsed = emptySet(),
            showLegend = false,
            showEndActions = true
        )
    )

    private companion object {
        const val VIDEO_ID = "dQw4w9WgXcQ"
        val TRANSCRIPT: String = TranscriptFormatter.format(
            videoId = VIDEO_ID,
            segments = listOf(
                TranscriptSegment(startSec = 0.0, endSec = 5.0, text = "Welcome back to the channel."),
                TranscriptSegment(startSec = 12.0, endSec = 18.0, text = "Today we look at memory allocators."),
                TranscriptSegment(startSec = 60.0, endSec = 66.0, text = "Slab allocation starts with a cache."),
                TranscriptSegment(startSec = 72.0, endSec = 78.0, text = "Each cache owns its own slabs.")
            ),
            chapters = listOf(
                VideoChapter(startSec = 0.0, endSec = 60.0, title = "Introduction"),
                VideoChapter(startSec = 60.0, endSec = 120.0, title = "Slab Allocation")
            ),
            includeTimestamps = true
        )
    }
}
