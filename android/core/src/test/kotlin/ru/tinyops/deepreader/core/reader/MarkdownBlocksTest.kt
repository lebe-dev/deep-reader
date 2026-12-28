package ru.tinyops.deepreader.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MarkdownBlocksTest {
    @Test
    fun parsesAnAtxHeadingAndKeepsWordsAsInteractiveTokens() {
        val blocks = build("# Hello World\n\nA paragraph.")

        val heading = assertIs<HeadingBlock>(blocks[0])
        assertEquals(1, heading.level)
        assertEquals(listOf("Hello", "World"), words(heading.inline).map { it.text })
        assertEquals(listOf(0, 1), words(heading.inline).map { it.index })
        assertIs<ParagraphBlock>(blocks[1])
    }

    @Test
    fun derivesTheHeadingLevelFromTheNumberOfHashes() {
        for (level in 1..6) {
            val blocks = build("#".repeat(level) + " Deep")

            assertEquals(level, assertIs<HeadingBlock>(blocks.single()).level)
        }
    }

    @Test
    fun rendersBoldAndItalicAsMarksWhileHidingTheMarkers() {
        val blocks = build("This is **bold** and *italic* text.")

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        assertEquals(listOf(InlineMark.STRONG), words(paragraph.inline).single { it.text == "bold" }.marks)
        assertEquals(listOf(InlineMark.EM), words(paragraph.inline).single { it.text == "italic" }.marks)
        assertFalse(inlineText(paragraph.inline).contains("*"))
    }

    @Test
    fun rendersInlineCodeAsACodeMark() {
        val blocks = build("Call `fetch` now.")

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        assertEquals(listOf(InlineMark.CODE), words(paragraph.inline).single { it.text == "fetch" }.marks)
        assertFalse(inlineText(paragraph.inline).contains("`"))
    }

    @Test
    fun rendersStrikethroughAsAStrikeMark() {
        val blocks = build("Gone ~~soon~~ now.")

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        assertEquals(listOf(InlineMark.STRIKE), words(paragraph.inline).single { it.text == "soon" }.marks)
        assertFalse(inlineText(paragraph.inline).contains("~"))
    }

    @Test
    fun keepsIntrawordUnderscoresLiteral() {
        val blocks = build("The value is read_only here.")

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        assertTrue(inlineText(paragraph.inline).contains("read_only"))
        assertTrue(words(paragraph.inline).none { it.marks.contains(InlineMark.EM) })
    }

    @Test
    fun keepsStrayAsterisksInProseLiteral() {
        val blocks = build("It costs 5 * 3 dollars.")

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        assertTrue(inlineText(paragraph.inline).contains("5 * 3"))
        assertTrue(words(paragraph.inline).none { it.marks.contains(InlineMark.EM) })
    }

    @Test
    fun keepsAPairMarkerThatCannotToggleLiteral() {
        val blocks = build("a ** b ** c")

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        assertTrue(inlineText(paragraph.inline).contains("a ** b ** c"))
        assertTrue(words(paragraph.inline).none { it.marks.isNotEmpty() })
    }

    @Test
    fun parsesABulletListIntoItems() {
        val blocks = build("- milk\n- eggs\n- bread")

        val list = assertIs<ListBlock>(blocks[0])
        assertFalse(list.ordered)
        assertEquals(
            listOf("milk", "eggs", "bread"),
            list.items.map { inlineText(it).trim() }
        )
    }

    @Test
    fun parsesAnOrderedList() {
        val blocks = build("1. first\n2. second")

        val list = assertIs<ListBlock>(blocks.single())
        assertTrue(list.ordered)
        assertEquals(2, list.items.size)
    }

    @Test
    fun appendsNonMarkerLinesToThePreviousListItem() {
        val blocks = build("- milk\n  and bread")

        val list = assertIs<ListBlock>(blocks.single())
        assertEquals(1, list.items.size)
        assertEquals(listOf("milk", "and", "bread"), words(list.items.single()).map { it.text })
    }

    @Test
    fun stripsTheBlockquoteMarkerAndRecordsTheNestingDepth() {
        val blocks = build("> quoted wisdom")

        val quoted = assertIs<ParagraphBlock>(blocks[0])
        assertEquals(1, quoted.depth)
        assertEquals("quoted wisdom", inlineText(quoted.inline).trim())
        assertEquals(listOf("quoted", "wisdom"), words(quoted.inline).map { it.text })
    }

    @Test
    fun parsesConstructsInsideAQuoteTheSameAsOutsideIt() {
        val blocks = build("#### alice\n\nRoot.\n\n> #### bob\n>\n> Reply.")

        assertEquals(
            listOf("heading" to 0, "paragraph" to 0, "heading" to 1, "paragraph" to 1),
            blocks.map { blockKind(it) to it.depth }
        )
        val author = assertIs<HeadingBlock>(blocks[2])
        assertEquals(4, author.level)
        assertEquals("bob", inlineText(author.inline).trim())
    }

    @Test
    fun countsEveryMarkerOfANestedQuote() {
        val blocks = build("> > > deep reply")

        assertEquals(3, blocks.single().depth)
    }

    @Test
    fun parsesAFencedCodeBlockAsNonInteractiveRawText() {
        val blocks = build("```\nconst x = 1;\n```")

        val code = assertIs<CodeBlock>(blocks.single())
        assertEquals("const x = 1;", code.text)
        assertFalse(code.text.contains("```"))
    }

    @Test
    fun parsesATildeFence() {
        val blocks = build("~~~\nconst x = 1;\n~~~")

        assertEquals("const x = 1;", assertIs<CodeBlock>(blocks.single()).text)
    }

    @Test
    fun parsesAThematicBreak() {
        for (marker in listOf("---", "***", "___")) {
            val blocks = build("a\n\n$marker\n\nb")

            assertTrue(blocks.any { it is HorizontalRuleBlock }, "marker $marker")
        }
    }

    @Test
    fun parsesATableWithHeaderAndBodyCells() {
        val blocks = build("| Name | Age |\n| --- | --- |\n| Ann | 30 |")

        val table = assertIs<TableBlock>(blocks.single())
        assertEquals(listOf("Name", "Age"), table.header.map { inlineText(it).trim() })
        assertEquals(1, table.rows.size)
        assertEquals(listOf("Ann", "30"), table.rows[0].map { inlineText(it).trim() })
    }

    @Test
    fun parsesATableWithoutOuterPipes() {
        val blocks = build("Name | Age\n--- | ---\nAnn | 30")

        val table = assertIs<TableBlock>(blocks.single())
        assertEquals(listOf("Name", "Age"), table.header.map { inlineText(it).trim() })
        assertEquals(listOf("Ann", "30"), table.rows[0].map { inlineText(it).trim() })
    }

    @Test
    fun rendersMarkdownLinksAsLinkSegments() {
        val blocks = build("See [the docs](https://example.com/docs) now.")

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        val link = paragraph.inline.filterIsInstance<InlineSegment.Link>().single()
        assertEquals("the docs", link.text)
        assertEquals("https://example.com/docs", link.url)
    }

    @Test
    fun keepsEmphasisOpenAcrossLinksAndStripsClosingMarker() {
        val blocks = build(
            "*Newsletter of **Kyle Chayka**. Read [The New Yorker](https://example.com/ny) " +
                "and [Instagram](https://example.com/ig).*"
        )

        val paragraph = assertIs<ParagraphBlock>(blocks[0])
        assertFalse(inlineText(paragraph.inline).contains('*'))
        val links = paragraph.inline.filterIsInstance<InlineSegment.Link>()
        assertEquals(2, links.size)
        links.forEach { assertEquals(listOf(InlineMark.EM), it.marks) }
        val kyle = words(paragraph.inline).first { it.text == "Kyle" }
        assertEquals(listOf(InlineMark.STRONG, InlineMark.EM), kyle.marks)
    }

    @Test
    fun mergesSoftWrappedLinesIntoOneParagraph() {
        val blocks = build("line one\nline two\n\nnext para")

        assertEquals(2, blocks.size)
        assertIs<ParagraphBlock>(blocks[0])
        assertIs<ParagraphBlock>(blocks[1])
        assertEquals("line one line two", inlineText((blocks[0] as ParagraphBlock).inline).trim())
    }

    @Test
    fun preservesGlobalTokenIndicesAcrossBlocks() {
        val blocks = build("# Title\n\nbody word")

        val heading = assertIs<HeadingBlock>(blocks[0])
        val paragraph = assertIs<ParagraphBlock>(blocks[1])
        assertEquals(listOf(0), words(heading.inline).map { it.index })
        assertEquals(listOf(1, 2), words(paragraph.inline).map { it.index })
    }

    @Test
    fun wrapsEachQuoteLevelInAContainer() {
        val tree = nestBlocks(build("#### alice\n\nRoot.\n\n> #### bob\n>\n> Reply."))

        assertEquals(
            listOf("heading", "paragraph", listOf("quote1", listOf("heading", "paragraph"))),
            shape(tree)
        )
    }

    @Test
    fun nestsAReplyToAReplyInsideItsParent() {
        val tree = nestBlocks(build("> #### bob\n>\n> Reply.\n>\n> > #### carol\n> >\n> > Deeper."))

        assertEquals(
            listOf(listOf("quote1", listOf("heading", "paragraph", listOf("quote2", listOf("heading", "paragraph"))))),
            shape(tree)
        )
    }

    @Test
    fun keepsTwoRepliesToTheSameParentOnOneRail() {
        val tree = nestBlocks(build("> #### bob\n>\n> First.\n>\n> #### carol\n>\n> Second."))

        assertEquals(
            listOf(listOf("quote1", listOf("heading", "paragraph", "heading", "paragraph"))),
            shape(tree)
        )
    }

    @Test
    fun closesTheQuoteAtAnUnquotedBlankLine() {
        val tree = nestBlocks(build("> #### bob\n>\n> Reply.\n\n#### dave\n\nRoot again."))

        assertEquals(
            listOf(listOf("quote1", listOf("heading", "paragraph")), "heading", "paragraph"),
            shape(tree)
        )
    }

    @Test
    fun returnsToTheShallowerLevelAfterADeepChain() {
        val text = "> #### bob\n>\n> > #### carol\n> >\n> > Deep.\n>\n> #### bob again\n>\n> Back."

        assertEquals(
            listOf(
                listOf(
                    "quote1",
                    listOf("heading", listOf("quote2", listOf("heading", "paragraph")), "heading", "paragraph")
                )
            ),
            shape(nestBlocks(build(text)))
        )
    }

    @Test
    fun leavesUnquotedBlocksAtTheRoot() {
        val tree = nestBlocks(build("Plain paragraph.\n\n---\n\nAnother one."))

        assertEquals(listOf("paragraph", "hr", "paragraph"), shape(tree))
    }

    @Test
    fun nestsEachReplyUnderTheCommentItAnswers() {
        assertEquals(
            listOf(
                listOf(
                    "alice(3)@0",
                    listOf(
                        "paragraph",
                        listOf("bob(1)@1", listOf("paragraph", listOf("carol(0)@2", listOf("paragraph")))),
                        listOf("dave(0)@1", listOf("paragraph"))
                    )
                ),
                listOf("erin(0)@0", listOf("paragraph"))
            ),
            commentShape(comments(thread))
        )
    }

    @Test
    fun separatesSiblingsSoFoldingOneDoesNotFoldTheOther() {
        val alice = assertIs<CommentNode>(comments(thread).first())

        val replies = alice.children.filterIsInstance<CommentNode>()
        assertEquals(2, replies.size)
        assertFalse(replies[0].key == replies[1].key)
    }

    @Test
    fun keysACommentByTheFirstWordOfItsAuthorLine() {
        val alice = assertIs<CommentNode>(comments("#### alice\n\nRoot.").first())

        assertEquals(0, alice.key)
    }

    @Test
    fun countsEveryNestedCommentAsAReply() {
        val alice = assertIs<CommentNode>(comments(thread).first())

        assertEquals(3, alice.replies)
    }

    @Test
    fun keepsAQuotationInsideTheBodyInsteadOfMakingItAComment() {
        val bob = assertIs<CommentNode>(comments("#### bob\n\n> *what alice said*\n\nMy answer.").first())

        assertEquals(0, bob.replies)
        assertEquals(2, bob.children.size)
        assertIs<QuoteNode>(bob.children[0])
        assertIs<ParagraphBlock>(bob.children[1])
    }

    @Test
    fun leavesAnArticleWithoutAuthorLinesUntouched() {
        assertEquals(listOf("paragraph", "paragraph"), commentShape(comments("Just prose.\n\nMore prose.")))
    }

    @Test
    fun returnsTheCommentBodyWithoutTheAuthorLine() {
        assertEquals("Root comment.", commentText(firstComment("#### alice\n\nRoot comment.")))
    }

    @Test
    fun leavesOutRepliesWhenCopyingAComment() {
        val text = "#### alice\n\nRoot.\n\n> #### bob\n>\n> Reply.\n>\n> > #### carol\n> >\n> > Deeper."

        assertEquals("Root.", commentText(firstComment(text)))
    }

    @Test
    fun separatesParagraphsAndKeepsListItemsOnTheirOwnLines() {
        assertEquals(
            "First para.\n\nSecond para.\n\nmilk\neggs",
            commentText(firstComment("#### alice\n\nFirst para.\n\nSecond para.\n\n- milk\n- eggs"))
        )
    }

    @Test
    fun keepsTheTextOfAQuotationInsideTheBody() {
        assertEquals(
            "what alice said\n\nMy answer.",
            commentText(firstComment("#### bob\n\n> what alice said\n\nMy answer."))
        )
    }

    @Test
    fun keepsTheTextOfAFencedCodeBlock() {
        assertEquals(
            "Try this:\n\nconst x = 1;",
            commentText(firstComment("#### bob\n\nTry this:\n\n```\nconst x = 1;\n```"))
        )
    }

    @Test
    fun keepsTheIndentationOfCopiedCode() {
        assertEquals(
            "  indented();",
            commentText(firstComment("#### bob\n\n```\n  indented();\n```"))
        )
    }

    @Test
    fun writesOutTheUrlOfALinkTheCommenterLabelled() {
        assertEquals(
            "See the docs (https://example.com/docs) first.",
            commentText(firstComment("#### bob\n\nSee [the docs](https://example.com/docs) first."))
        )
    }

    @Test
    fun printsABareLinkOnceAsItsUrl() {
        assertEquals(
            "https://example.com/a?b=1",
            commentText(firstComment("#### bob\n\n[example.com](https://example.com/a?b=1)"))
        )
    }

    @Test
    fun writesATableRowPerLine() {
        val text = "#### bob\n\n| Name | Age |\n| --- | --- |\n| Ann | 30 |"

        assertEquals("Name | Age\nAnn | 30", commentText(firstComment(text)))
    }

    @Test
    fun returnsAnEmptyStringForACommentWithNoBody() {
        assertEquals("", commentText(firstComment("#### alice\n\n> #### bob\n>\n> Reply.")))
    }

    private val thread =
        "#### alice\n\nRoot.\n\n" +
            "> #### bob\n>\n> Reply.\n>\n" +
            "> > #### carol\n> >\n> > Deeper.\n>\n" +
            "> #### dave\n>\n> Other reply.\n\n" +
            "#### erin\n\nSecond root."

    private fun build(text: String): List<Block> = buildMarkdownBlocks(wordTokens(text), text)

    private fun comments(text: String): List<RenderNode> = groupComments(nestBlocks(build(text)))

    private fun firstComment(text: String): CommentNode = assertIs<CommentNode>(comments(text).first())

    private fun inlineText(inline: List<InlineSegment>): String = inline.joinToString("") {
        when (it) {
            is InlineSegment.Image -> ""
            is InlineSegment.Gap -> it.text
            is InlineSegment.Word -> it.text
            is InlineSegment.Link -> it.text
        }
    }

    private fun words(inline: List<InlineSegment>): List<InlineSegment.Word> =
        inline.filterIsInstance<InlineSegment.Word>()

    private fun blockKind(block: Block): String = when (block) {
        is HeadingBlock -> "heading"
        is ParagraphBlock -> "paragraph"
        is ListBlock -> "list"
        is CodeBlock -> "code"
        is TableBlock -> "table"
        is HorizontalRuleBlock -> "hr"
    }

    private fun shape(nodes: List<BlockNode>): List<Any> = nodes.map {
        if (it is QuoteNode) listOf("quote${it.depth}", shape(it.children)) else blockKind(it as Block)
    }

    private fun commentShape(nodes: List<RenderNode>): List<Any> = nodes.map {
        when (it) {
            is CommentNode -> listOf(
                "${inlineText(it.heading.inline).trim()}(${it.replies})@${it.depth}",
                commentShape(it.children)
            )

            is QuoteNode -> listOf("quote", commentShape(it.children))
            is Block -> blockKind(it)
        }
    }
}
