package ru.tinyops.deepreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.SourceType

class ReaderFlattenerTest {
    @Test
    fun splitsPlainArticlesOnBlankLines() {
        val text = "First paragraph.\n\nSecond paragraph."
        val items = flattenPlain(text)

        val paragraphs = items.filterIsInstance<ParagraphItem>()
        assertEquals(2, paragraphs.size)
        assertEquals(listOf("First paragraph.", "Second paragraph."), paragraphs.map { inlineText(it.inline).trim() })
        assertEquals(0..1, paragraphs[0].firstTokenIndex..paragraphs[0].lastTokenIndex)
        assertEquals(2..3, paragraphs[1].firstTokenIndex..paragraphs[1].lastTokenIndex)
    }

    @Test
    fun keepsSingleLineBreaksInsideAParagraph() {
        val items = flattenPlain("One line\nand its continuation.\n\nNext block.")

        assertEquals(2, items.filterIsInstance<ParagraphItem>().size)
    }

    @Test
    fun emitsPlainImagesAsTheirOwnBlocks() {
        val items = flattenPlain("Before.\n\n![A cat](https://example.com/cat.png)\n\nAfter.")

        val image = assertIs<ImageBlockItem>(items.filterIsInstance<ImageBlockItem>().single())
        assertEquals("https://example.com/cat.png", image.url)
        assertEquals("A cat", image.alt)
        assertEquals(2, items.count { it is ParagraphItem })
    }

    @Test
    fun nestsMarkdownQuotesAndKeepsTheirDepth() {
        val text = "> Quoted one.\n>\n> > Quoted two.\n\nTail."
        val items = flattenMarkdown(text)

        val paragraphs = items.filterIsInstance<ParagraphItem>()
        val outer = paragraphs.single { inlineText(it.inline).startsWith("Quoted one") }
        val inner = paragraphs.single { inlineText(it.inline).startsWith("Quoted two") }
        val tail = paragraphs.single { inlineText(it.inline).startsWith("Tail") }
        assertEquals(1, outer.quote.depth)
        assertEquals(QuoteStyle.QUOTATION, outer.quote.style)
        assertEquals(2, inner.quote.depth)
        assertEquals(QuoteMeta.NONE, tail.quote)
    }

    @Test
    fun hidesAFoldedCommentSubtreeUnderItsAuthorLine() {
        val items = flattenThreaded(COMMENT_THREAD, collapsed = setOf(3))

        val headers = items.filterIsInstance<CommentHeaderItem>()
        assertEquals(listOf(0, 3), headers.map { it.foldKey })
        val folded = headers.single { it.foldKey == 3 }
        assertTrue(folded.folded)
        assertEquals(1, folded.replies)
        assertFalse(items.any { it is CommentHeaderItem && it.foldKey == 5 })
        assertFalse(items.any { it is ParagraphItem && inlineText(it.inline).contains("Deep reply") })
    }

    @Test
    fun keepsRowKeysStableWhenABranchFolds() {
        val expanded = flattenThreaded(COMMENT_THREAD, collapsed = emptySet())
        val folded = flattenThreaded(COMMENT_THREAD, collapsed = setOf(3))

        val foldedKeys = folded.map { it.key }.toSet()
        assertTrue(expanded.take(4).map { it.key }.all { it in foldedKeys })
        assertEquals(expanded.size - 3, folded.size)
    }

    @Test
    fun carriesTheCommentTextForTheClipboard() {
        val items = flattenThreaded(COMMENT_THREAD, collapsed = emptySet())

        val headers = items.filterIsInstance<CommentHeaderItem>()
        assertEquals("Hello there.", headers.single { it.foldKey == 0 }.copyText)
        assertEquals("Hi.", headers.single { it.foldKey == 3 }.copyText)
        assertEquals("Deep reply.", headers.single { it.foldKey == 5 }.copyText)
    }

    @Test
    fun keepsTheLegendUnlessDismissed() {
        val shown = flattenPlain("Text.")
        val hidden = flattenPlain("Text.", showLegend = false)

        assertEquals(1, shown.count { it is LegendHintItem })
        assertEquals(0, hidden.count { it is LegendHintItem })
    }

    @Test
    fun appendsTheGlossaryAndTheEndActions() {
        val items = flattenReader(
            ReaderFlattenInput(
                header = testHeader(),
                content = content("Text.", ContentFormat.PLAIN, SourceType.ARTICLE),
                summary = "A short summary.",
                glossary = listOf(GlossaryEntry(term = "Word", definition = "Slovo")),
                collapsed = emptySet(),
                showLegend = true,
                showEndActions = true
            )
        )

        assertIs<SummaryCardItem>(items[2])
        val glossary = items.filterIsInstance<GlossaryRowItem>().single()
        assertEquals("Word", glossary.term)
        assertEquals("Slovo", glossary.definition)
        assertIs<EndOfArticleActionsItem>(items.last())
    }

    @Test
    fun numbersOrderedListItemsAndKeepsEachOneItsOwnRow() {
        val items = flattenMarkdown("1. First\n2. Second\n3. Third")

        val listItems = items.filterIsInstance<ListItemBlock>()
        assertEquals(listOf(1, 2, 3), listItems.map { it.ordinal })
        assertEquals(listOf(true, true, true), listItems.map { it.ordered })
    }

    @Test
    fun exposesTextRunsForEveryTextBearingBlock() {
        val items =
            flattenMarkdown("# Title\n\n![A cat](https://example.com/cat.png)\n\n| a | b |\n| - | - |\n| c | d |")

        val runs = items.flatMap { it.textRuns() }
        assertTrue(runs.any { it.key.endsWith(".h") || it.key.endsWith(".0") })
        val table = assertIs<TableBlockItem>(items.filterIsInstance<TableBlockItem>().single())
        assertEquals(4, runs.count { it.key.startsWith(table.key) })
    }

    @Test
    fun givesEveryRowAUniqueKeyAndAReusableContentType() {
        val items = flattenMarkdown("# Title\n\nOne.\n\nTwo.\n\n- item\n\n| a | b |\n| - | - |\n| c | d |")

        assertEquals(items.size, items.map { it.key }.distinct().size)
        assertEquals("heading", items.filterIsInstance<HeadingItem>().single().contentType)
        assertEquals(setOf("paragraph"), items.filterIsInstance<ParagraphItem>().map { it.contentType }.toSet())
        assertEquals("list_item", items.filterIsInstance<ListItemBlock>().single().contentType)
        assertEquals("table", items.filterIsInstance<TableBlockItem>().single().contentType)
        assertEquals("end_actions", items.last().contentType)
    }

    private fun flattenPlain(text: String, showLegend: Boolean = true): List<ReaderListItem> = flattenReader(
        ReaderFlattenInput(
            header = testHeader(),
            content = content(text, ContentFormat.PLAIN, SourceType.ARTICLE),
            summary = "",
            glossary = emptyList(),
            collapsed = emptySet(),
            showLegend = showLegend,
            showEndActions = true
        )
    )

    private fun flattenMarkdown(text: String): List<ReaderListItem> = flattenReader(
        ReaderFlattenInput(
            header = testHeader(),
            content = content(text, ContentFormat.MARKDOWN, SourceType.ARTICLE),
            summary = "",
            glossary = emptyList(),
            collapsed = emptySet(),
            showLegend = true,
            showEndActions = true
        )
    )

    private fun flattenThreaded(text: String, collapsed: Set<Int>): List<ReaderListItem> = flattenReader(
        ReaderFlattenInput(
            header = testHeader(),
            content = content(text, ContentFormat.MARKDOWN, SourceType.COMMENTS),
            summary = "",
            glossary = emptyList(),
            collapsed = collapsed,
            showLegend = false,
            showEndActions = true
        )
    )

    private fun content(text: String, format: String, sourceType: String): ReaderContent = ReaderContent(
        tokens = wordTokens(text),
        originalText = text,
        contentFormat = format,
        sourceType = sourceType
    )

    private companion object {
        // Alice 0, Hello 1, there 2, Bob 3, Hi 4, Carol 5, Deep 6, reply 7.
        const val COMMENT_THREAD = "# Alice\n\nHello there.\n\n> # Bob\n>\n> Hi.\n>\n> > # Carol\n> >\n> > Deep reply."
    }
}
