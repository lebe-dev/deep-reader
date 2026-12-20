package ru.tinyops.deepreader.ui.reader

import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.reader.CodeBlock
import ru.tinyops.deepreader.core.reader.CommentNode
import ru.tinyops.deepreader.core.reader.HeadingBlock
import ru.tinyops.deepreader.core.reader.HorizontalRuleBlock
import ru.tinyops.deepreader.core.reader.InlineSegment
import ru.tinyops.deepreader.core.reader.ListBlock
import ru.tinyops.deepreader.core.reader.ParagraphBlock
import ru.tinyops.deepreader.core.reader.QuoteNode
import ru.tinyops.deepreader.core.reader.RenderNode
import ru.tinyops.deepreader.core.reader.RenderSegment
import ru.tinyops.deepreader.core.reader.TableBlock
import ru.tinyops.deepreader.core.reader.buildMarkdownBlocks
import ru.tinyops.deepreader.core.reader.buildRenderSegments
import ru.tinyops.deepreader.core.reader.commentText
import ru.tinyops.deepreader.core.reader.groupComments
import ru.tinyops.deepreader.core.reader.nestBlocks

/** The text an article renders from. */
data class ReaderContent(
    val tokens: List<Token>,
    val originalText: String,
    val contentFormat: String,
    val sourceType: String
)

/** Everything the flattening step reads. */
data class ReaderFlattenInput(
    val header: ReaderHeader,
    val content: ReaderContent,
    val summary: String,
    val glossary: List<GlossaryEntry>,
    val collapsed: Set<Int>,
    val showEndActions: Boolean
)

/**
 * Flattens a cached article into the rows of the reading list.
 *
 * Plain articles are split into paragraphs on blank lines, Markdown into its
 * block tree, and comment threads into foldable comments. Folded branches keep
 * their author line and drop everything under it.
 */
fun flattenReader(input: ReaderFlattenInput): List<ReaderListItem> = ReaderFlattener(input).build()

@Suppress("TooManyFunctions")
private class ReaderFlattener(private val input: ReaderFlattenInput) {
    private val items = mutableListOf<ReaderListItem>()
    private var lastToken = 0
    private val buildsOutline = input.content.contentFormat == ContentFormat.MARKDOWN &&
        input.content.sourceType == SourceType.AUDIO
    private val outline = mutableListOf<ReaderOutlineEntry>()

    fun build(): List<ReaderListItem> {
        items += ArticleHeaderItem(key = ARTICLE_HEADER_KEY, header = input.header)
        if (input.summary.isNotBlank()) items += SummaryCardItem(summary = input.summary)
        val outlineAnchor = items.size
        if (input.content.contentFormat == ContentFormat.MARKDOWN) {
            emitMarkdown()
        } else {
            emitPlain()
        }
        insertOutline(outlineAnchor)
        emitGlossary()
        if (input.showEndActions) items += EndOfArticleActionsItem()
        return items
    }

    private fun emitMarkdown() {
        val blocks = buildMarkdownBlocks(input.content.tokens, input.content.originalText)
        val nested = nestBlocks(blocks)
        val nodes: List<RenderNode> =
            if (input.content.sourceType == SourceType.COMMENTS) groupComments(nested) else nested
        emitNodes(nodes, path = "m", quotation = false)
    }

    private fun emitNodes(nodes: List<RenderNode>, path: String, quotation: Boolean) {
        nodes.forEachIndexed { index, node -> emitNode(node, "$path.$index", quotation) }
    }

    private fun emitNode(node: RenderNode, path: String, quotation: Boolean) {
        when (node) {
            is CommentNode -> emitComment(node, path)
            is QuoteNode -> emitNodes(node.children, "$path.q", quotation = true)
            is HeadingBlock -> emitHeading(node, path, quotation)
            is ParagraphBlock -> emitParagraph(node, path, quotation)
            is ListBlock -> emitList(node, path, quotation)
            is CodeBlock -> emitCode(node, path, quotation)
            is TableBlock -> emitTable(node, path, quotation)
            is HorizontalRuleBlock -> emitRule(node.depth, path, quotation)
        }
    }

    private fun emitComment(node: CommentNode, path: String) {
        val ranged = ranged(node.heading.inline)
        val folded = node.key >= 0 && node.key in input.collapsed
        items += CommentHeaderItem(
            key = "$path.h",
            inline = node.heading.inline,
            depth = node.depth,
            replies = node.replies,
            foldKey = node.key,
            folded = folded,
            copyText = commentText(node),
            firstTokenIndex = ranged.first,
            lastTokenIndex = ranged.last
        )
        if (!folded) emitNodes(node.children, "$path.b", quotation = false)
    }

    private fun emitHeading(block: HeadingBlock, path: String, quotation: Boolean) {
        if (buildsOutline && block.level == OUTLINE_HEADING_LEVEL) {
            outlineEntry(block, path)?.let { outline += it }
        }
        val ranged = ranged(block.inline)
        items += HeadingItem(
            key = path,
            level = block.level,
            inline = block.inline,
            quote = quoteOf(block.depth, quotation),
            firstTokenIndex = ranged.first,
            lastTokenIndex = ranged.last
        )
    }

    private fun emitParagraph(block: ParagraphBlock, path: String, quotation: Boolean) {
        emitInlineBlocks(block.inline, path, quoteOf(block.depth, quotation))
    }

    /** Emits a paragraph, lifting any inline image into its own row. */
    private fun emitInlineBlocks(inline: List<InlineSegment>, path: String, quote: QuoteMeta) {
        val buffer = mutableListOf<InlineSegment>()
        var index = 0

        fun flush() {
            val trimmed = trimEdges(buffer)
            if (trimmed.isNotEmpty()) {
                val ranged = ranged(trimmed)
                items += ParagraphItem(
                    key = "$path.$index",
                    inline = trimmed,
                    quote = quote,
                    firstTokenIndex = ranged.first,
                    lastTokenIndex = ranged.last
                )
                index++
            }
            buffer.clear()
        }

        for (segment in inline) {
            if (segment is InlineSegment.Image) {
                flush()
                items += ImageBlockItem(
                    key = "$path.$index",
                    url = segment.url,
                    alt = segment.alt,
                    quote = quote,
                    firstTokenIndex = lastToken,
                    lastTokenIndex = lastToken
                )
                index++
            } else {
                buffer += segment
            }
        }
        flush()
    }

    private fun emitList(block: ListBlock, path: String, quotation: Boolean) {
        val quote = quoteOf(block.depth, quotation)
        block.items.forEachIndexed { index, inline ->
            val ranged = ranged(inline)
            items += ListItemBlock(
                key = "$path.$index",
                ordered = block.ordered,
                ordinal = index + 1,
                inline = inline,
                quote = quote,
                firstTokenIndex = ranged.first,
                lastTokenIndex = ranged.last
            )
        }
    }

    private fun emitCode(block: CodeBlock, path: String, quotation: Boolean) {
        items += CodeBlockItem(
            key = path,
            text = block.text,
            sourceLineStarts = block.sourceLineStarts,
            quote = quoteOf(block.depth, quotation),
            firstTokenIndex = lastToken,
            lastTokenIndex = lastToken
        )
    }

    private fun emitTable(block: TableBlock, path: String, quotation: Boolean) {
        val ranged = ranged(block.header.flatten() + block.rows.flatten().flatten())
        items += TableBlockItem(
            key = path,
            header = block.header,
            rows = block.rows,
            quote = quoteOf(block.depth, quotation),
            firstTokenIndex = ranged.first,
            lastTokenIndex = ranged.last
        )
    }

    private fun emitRule(depth: Int, path: String, quotation: Boolean) {
        items += HorizontalRuleItem(
            key = path,
            quote = quoteOf(depth, quotation),
            firstTokenIndex = lastToken,
            lastTokenIndex = lastToken
        )
    }

    private fun emitGlossary() {
        if (input.glossary.isEmpty()) return
        items += GlossaryHeaderItem()
        input.glossary.forEachIndexed { index, entry ->
            items += GlossaryRowItem(key = "g.$index", term = entry.term, definition = entry.definition)
        }
    }

    /** Places the collected outline before the body it indexes. */
    private fun insertOutline(anchor: Int) {
        if (outline.size < MIN_OUTLINE_ENTRIES) return
        items.add(anchor, ReaderOutlineItem(entries = outline.toList()))
    }

    /**
     * One chapter as a table of contents line. The heading starts with its
     * timeline link, which becomes the outline timestamp instead of a title
     * word.
     */
    private fun outlineEntry(block: HeadingBlock, path: String): ReaderOutlineEntry? {
        val timestamp = block.inline
            .filterIsInstance<InlineSegment.Link>()
            .firstOrNull { TIMESTAMP_LABEL.matches(it.text.trim()) }
        val title = inlineText(block.inline.filter { it !== timestamp }).replace(WHITESPACE, " ").trim()
        if (title.isEmpty()) return null
        return ReaderOutlineEntry(
            title = title,
            timestamp = timestamp?.text?.trim(),
            targetKey = path
        )
    }

    private fun emitPlain() {
        val segments = buildRenderSegments(input.content.tokens, input.content.originalText)
        val paragraph = mutableListOf<InlineSegment>()
        var block = 0

        fun flush() {
            val inline = trimEdges(paragraph)
            if (inline.isNotEmpty()) {
                val ranged = ranged(inline)
                items += ParagraphItem(
                    key = "p.$block",
                    inline = inline,
                    quote = QuoteMeta.NONE,
                    firstTokenIndex = ranged.first,
                    lastTokenIndex = ranged.last
                )
                block++
            }
            paragraph.clear()
        }

        fun appendGap(gap: String) {
            var cursor = 0
            var match = PARAGRAPH_BREAK.find(gap, cursor)
            while (match != null) {
                val part = gap.substring(cursor, match.range.first)
                if (part.isNotEmpty()) paragraph += InlineSegment.Gap(part)
                flush()
                cursor = match.range.last + 1
                match = PARAGRAPH_BREAK.find(gap, cursor)
            }
            val tail = gap.substring(cursor)
            if (tail.isNotEmpty()) paragraph += InlineSegment.Gap(tail)
        }

        for (segment in segments) {
            when (segment) {
                is RenderSegment.Word -> paragraph += InlineSegment.Word(segment.text, segment.index)
                is RenderSegment.Gap -> appendGap(segment.text)
                is RenderSegment.Link -> paragraph += InlineSegment.Link(
                    segment.text,
                    segment.url,
                    sourceStart = segment.sourceStart
                )
                is RenderSegment.Image -> {
                    flush()
                    items += ImageBlockItem(
                        key = "i.$block",
                        url = segment.url,
                        alt = segment.alt,
                        quote = QuoteMeta.NONE,
                        firstTokenIndex = lastToken,
                        lastTokenIndex = lastToken
                    )
                    block++
                }
            }
        }
        flush()
    }

    /** Token bounds of an inline run; a run without words carries the furthest token seen. */
    private fun ranged(inline: List<InlineSegment>): IntRange {
        var first = -1
        var last = -1
        for (segment in inline) {
            if (segment !is InlineSegment.Word) continue
            if (first < 0) first = segment.index
            last = segment.index
        }
        if (first < 0) return lastToken..lastToken
        lastToken = maxOf(lastToken, last)
        return first..last
    }

    private fun quoteOf(depth: Int, quotation: Boolean): QuoteMeta = when {
        depth <= 0 -> QuoteMeta.NONE
        quotation -> QuoteMeta(depth, QuoteStyle.QUOTATION)
        else -> QuoteMeta(depth, QuoteStyle.COMMENT)
    }

    private fun trimEdges(segments: List<InlineSegment>): List<InlineSegment> {
        var start = 0
        var end = segments.size
        while (start < end && segments[start].isBlankGap()) start++
        while (end > start && segments[end - 1].isBlankGap()) end--
        return segments.subList(start, end).toList()
    }

    private companion object {
        const val ARTICLE_HEADER_KEY = "header"
        const val OUTLINE_HEADING_LEVEL = 2
        const val MIN_OUTLINE_ENTRIES = 2

        /** Two newlines, optionally separated by spaces or tabs, end a paragraph. */
        val PARAGRAPH_BREAK = Regex("\n[ \t]*\n")

        /** A heading link label such as `03:15` or `1:02:03`. */
        val TIMESTAMP_LABEL = Regex("""^\d{1,2}:\d{2}(?::\d{2})?$""")

        val WHITESPACE = Regex("""\s+""")
    }
}

private fun InlineSegment.isBlankGap(): Boolean = this is InlineSegment.Gap && text.isBlank()

/** Visible text of an inline run, without token indices. */
private fun inlineText(inline: List<InlineSegment>): String = buildString {
    for (segment in inline) {
        when (segment) {
            is InlineSegment.Link -> append(segment.text)
            is InlineSegment.Image -> append(segment.alt)
            is InlineSegment.Word -> append(segment.text)
            is InlineSegment.Gap -> append(segment.text)
        }
    }
}
