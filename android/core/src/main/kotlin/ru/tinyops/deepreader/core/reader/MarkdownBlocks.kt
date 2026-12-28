package ru.tinyops.deepreader.core.reader

import ru.tinyops.deepreader.core.model.Token

// Line-based Markdown parser for the reader.
//
// The backend only marks an article `markdown` when its original text really is
// Markdown, and the word tokens keep their byte offsets into that text, so the
// markers are punctuation sitting in the gaps between tokens. This parser
// reconstructs the document structure and inline emphasis from those markers
// while preserving every token index, which is what keeps tap-to-translate,
// sentence long-press, and progress tracking working.
//
// Markers are dropped from the visible output. Unhandled constructs degrade to
// a stray marker rather than to lost text.

/** Inline emphasis applied to a run of text. */
enum class InlineMark { STRONG, EM, CODE, STRIKE }

/** One inline render unit inside a block. */
sealed interface InlineSegment {
    /** An interactive word, carrying its global token index. */
    data class Word(
        val text: String,
        val index: Int,
        val marks: List<InlineMark> = emptyList()
    ) : InlineSegment

    /** Whitespace or punctuation reconstructed from the original text. */
    data class Gap(
        val text: String,
        val marks: List<InlineMark> = emptyList()
    ) : InlineSegment

    /** A markdown image. */
    data class Image(val alt: String, val url: String) : InlineSegment

    /** A markdown link. */
    data class Link(
        val text: String,
        val url: String,
        val marks: List<InlineMark> = emptyList(),
        val sourceStart: Int? = null
    ) : InlineSegment
}

/** A node of the tree the reader renders. */
sealed interface RenderNode

/** A node of the nested block tree: a block or a quote level. */
sealed interface BlockNode : RenderNode {
    /** Quote nesting depth: 0 for ordinary body text, the reply depth in a thread. */
    val depth: Int
}

/** A structural block with the quote nesting it was parsed at. */
sealed interface Block : BlockNode {
    /**
     * Shallowest blank line seen since the previous block: a blank line ends
     * every quote level deeper than itself, which is what separates two sibling
     * quotes from one quote that continues.
     */
    val breakDepth: Int
}

/** An ATX heading. In a comment thread, the author line of a comment. */
data class HeadingBlock(
    val level: Int,
    val inline: List<InlineSegment>,
    override val depth: Int,
    override val breakDepth: Int
) : Block

/** A run of soft-wrapped paragraph lines. */
data class ParagraphBlock(
    val inline: List<InlineSegment>,
    override val depth: Int,
    override val breakDepth: Int
) : Block

/** An ordered or unordered list. */
data class ListBlock(
    val ordered: Boolean,
    val items: List<List<InlineSegment>>,
    override val depth: Int,
    override val breakDepth: Int
) : Block

/** A fenced code block, kept verbatim and non-interactive. */
data class CodeBlock(
    val text: String,
    override val depth: Int,
    override val breakDepth: Int,
    val sourceLineStarts: List<Int> = emptyList()
) : Block

/** A GFM table with a header row and body rows. */
data class TableBlock(
    val header: List<List<InlineSegment>>,
    val rows: List<List<List<InlineSegment>>>,
    override val depth: Int,
    override val breakDepth: Int
) : Block

/** A thematic break. */
data class HorizontalRuleBlock(
    override val depth: Int,
    override val breakDepth: Int
) : Block

/** A quote level: the container wrapping the blocks nested inside it. */
data class QuoteNode(
    override val depth: Int,
    val children: List<BlockNode>
) : BlockNode

/**
 * One comment of a discussion thread: its author line, everything it said, and
 * the replies nested under it.
 *
 * [key] is the token index of the first word of the author line, which is the
 * fold identity persisted locally and on the server. A comment whose author line
 * carries no word token gets -1 and cannot be folded.
 */
data class CommentNode(
    val key: Int,
    val depth: Int,
    val heading: HeadingBlock,
    val children: List<RenderNode>,
    /** Number of comments nested inside, at any depth. */
    val replies: Int
) : RenderNode

/**
 * Parses Markdown into blocks while preserving the interactive word tokens.
 *
 * Use it only for articles whose content format is `markdown`; plain articles
 * use [buildRenderSegments].
 */
fun buildMarkdownBlocks(tokens: List<Token>, text: String): List<Block> = MarkdownParser(tokens, text).parse()

/**
 * Groups a flat block list into the quote tree the reader renders.
 *
 * A block opens as many levels as its [Block.depth] requires and closes every
 * level deeper than the blank line that preceded it ([Block.breakDepth]), so two
 * replies to the same parent share one level while a comment returning to a
 * shallower level starts a new one.
 */
fun nestBlocks(blocks: List<Block>): List<BlockNode> {
    val root = mutableListOf<BlockNode>()
    val open = mutableListOf<OpenQuote>()

    fun append(node: BlockNode) {
        val frame = open.lastOrNull()
        if (frame != null) frame.children += node else root += node
    }

    fun closeTo(keep: Int) {
        while (open.size > keep) {
            val frame = open.removeAt(open.lastIndex)
            append(QuoteNode(frame.depth, frame.children))
        }
    }

    for (block in blocks) {
        closeTo(minOf(block.depth, block.breakDepth))
        while (open.size < block.depth) open += OpenQuote(open.size + 1)
        append(block)
    }
    closeTo(0)
    return root
}

/**
 * Regroups a nested block tree into comments: each author line takes the blocks
 * that follow it, and the quote level after it holds its replies.
 *
 * This is what makes one branch foldable without folding its siblings, because
 * a quote level holds every reply to the same parent.
 *
 * A quote level with no author line is a quotation, so it stays a [QuoteNode]
 * inside the body it belongs to.
 */
fun groupComments(nodes: List<BlockNode>, depth: Int = 0): List<RenderNode> {
    val out = mutableListOf<RenderNode>()
    var heading: HeadingBlock? = null
    var key = -1
    val body = mutableListOf<RenderNode>()

    fun append(node: RenderNode) {
        if (heading != null) body += node else out += node
    }

    fun flush() {
        val current = heading ?: return
        out += CommentNode(key, depth, current, body.toList(), CommentText.count(body))
        heading = null
        key = -1
        body.clear()
    }

    for (node in nodes) {
        when (node) {
            is HeadingBlock -> {
                flush()
                heading = node
                key = CommentText.keyOf(node)
            }

            is QuoteNode -> {
                val inner = groupComments(node.children, if (heading != null) depth + 1 else depth)
                if (inner.any { it is CommentNode }) {
                    inner.forEach(::append)
                } else {
                    append(QuoteNode(node.depth, inner.filterIsInstance<BlockNode>()))
                }
            }

            else -> append(node)
        }
    }
    flush()
    return out
}

/**
 * The text of a comment as plain prose, ready for the clipboard: its body only,
 * replies excluded, with every link spelled out with its URL.
 */
fun commentText(node: CommentNode): String = CommentText.of(node.children)

/** A quote level still collecting its children. */
private class OpenQuote(val depth: Int) {
    val children = mutableListOf<BlockNode>()
}

/** A single line and its `[start, end)` string offsets, excluding the newline. */
private data class SourceLine(val text: String, val start: Int, val end: Int)

/** A line with its blockquote markers stripped and the depth they encoded. */
private class QuotedLine(val line: SourceLine, val depth: Int)

/** A half-open range of string offsets inside one line or one inline run. */
private data class TextRange(val start: Int, val end: Int)

/** A token with its offsets resolved to string indices. */
private data class InlineToken(val index: Int, val text: String, val start: Int, val end: Int)

/** Per-character emphasis state of a clean substring. */
private class EmphasisScan(val marks: List<List<InlineMark>>, val hide: BooleanArray) {
    /** Visible text of `[from, until)`, with the markers removed. */
    fun visible(slice: String, from: Int, until: Int): String {
        val builder = StringBuilder()
        for (position in from until until) {
            if (!hide[position]) builder.append(slice[position])
        }
        return builder.toString()
    }
}

/** Block-level line patterns. */
private object BlockPatterns {
    private val HEADING_REGEX = Regex("""^(\s{0,3})(#{1,6})(\s+)(.*)$""")
    private val LIST_ITEM_REGEX = Regex("""^(\s*)([-*+]|\d+[.)])(\s+)(.*)$""")
    private val TABLE_DELIMITER_REGEX = Regex("""^\|?[\s:|-]+\|[\s:|-]*$""")

    fun heading(text: String): MatchResult? = HEADING_REGEX.matchAt(text, 0)

    fun listItem(text: String): MatchResult? = LIST_ITEM_REGEX.matchAt(text, 0)

    /** Returns the fence marker (3+ backticks or tildes) that opens a code block. */
    fun fenceMarker(trimmed: String): String {
        val ch = trimmed.firstOrNull() ?: return ""
        if (ch != '`' && ch != '~') return ""
        val count = trimmed.takeWhile { it == ch }.length
        return if (count >= 3) trimmed.substring(0, count) else ""
    }

    /** Whether [trimmed] closes a fence opened by [fence]. */
    fun isClosingFence(trimmed: String, fence: String): Boolean {
        val ch = fence[0]
        return trimmed.length >= fence.length && trimmed.all { it == ch }
    }

    /** Three or more of the same marker, with spaces allowed and nothing else. */
    fun isHorizontalRule(trimmed: String): Boolean {
        var marker = ' '
        var count = 0
        for (character in trimmed) {
            if (character == ' ' || character == '\t') continue
            if (character != '-' && character != '*' && character != '_') return false
            if (count == 0) {
                marker = character
            } else if (character != marker) {
                return false
            }
            count++
        }
        return count >= 3
    }

    /** A table delimiter row, for example `| --- | :--: |`. */
    fun isTableDelimiter(trimmed: String): Boolean =
        trimmed.contains('|') && trimmed.contains('-') && TABLE_DELIMITER_REGEX.matches(trimmed)
}

/** Line model helpers. */
private object SourceLines {
    private val BLOCKQUOTE_REGEX = Regex("""^\s{0,3}>\s?""")

    /** Splits [text] into lines that keep their offsets; line breaks are excluded. */
    fun split(text: String): List<SourceLine> {
        val lines = mutableListOf<SourceLine>()
        var offset = 0
        for (raw in text.split('\n')) {
            val clean = raw.removeSuffix("\r")
            lines += SourceLine(clean, offset, offset + clean.length)
            offset += raw.length + 1
        }
        return lines
    }

    /** Strips the blockquote markers of one line and counts them. */
    fun stripQuoteMarkers(line: SourceLine): QuotedLine {
        var text = line.text
        var start = line.start
        var depth = 0
        while (true) {
            val marker = BLOCKQUOTE_REGEX.matchAt(text, 0) ?: break
            depth++
            start += marker.value.length
            text = text.substring(marker.value.length)
        }
        return QuotedLine(SourceLine(text, start, line.end), depth)
    }
}

/** Table row splitting. */
private object TableCells {
    /** Splits a table row into cell ranges, dropping the empty edge cells of border pipes. */
    fun split(line: SourceLine): List<TextRange> {
        val cells = mutableListOf<TextRange>()
        var segmentStart = line.start
        for (position in line.text.indices) {
            if (line.text[position] == '|') {
                cells += TextRange(segmentStart, line.start + position)
                segmentStart = line.start + position + 1
            }
        }
        cells += TextRange(segmentStart, line.end)
        val trimmedLine = line.text.trim()
        if (cells.isNotEmpty() && trimmedLine.startsWith('|') && text(line, cells.first()).isEmpty()) {
            cells.removeAt(0)
        }
        if (cells.isNotEmpty() && trimmedLine.endsWith('|') && text(line, cells.last()).isEmpty()) {
            cells.removeAt(cells.lastIndex)
        }
        return cells
    }

    private fun text(line: SourceLine, range: TextRange): String =
        line.text.substring(range.start - line.start, range.end - line.start).trim()
}

/** Inline emphasis scanning. */
private class EmphasisScanner(private val source: String) {
    private val marks = MutableList(source.length) { emptyList<InlineMark>() }
    private val hide = BooleanArray(source.length)
    private val active = BooleanArray(InlineMark.entries.size)
    private var position = 0

    /**
     * Scans a clean substring for emphasis delimiters and returns, per character,
     * the active marks and whether the character is a marker to hide.
     *
     * Opening markers must be followed by a non-space and closing ones preceded
     * by a non-space, so stray `*` and `_` in prose stay literal. Inline code
     * suppresses every other mark until it closes.
     */
    fun scan(): EmphasisScan {
        while (position < source.length) {
            val character = source[position]
            val next = source.getOrNull(position + 1)
            when {
                consumeCode(character) -> Unit
                consumeStrong(character, next) -> Unit
                consumeStrike(character, next) -> Unit
                consumeEmphasis(character, next) -> Unit
                else -> consumePlain()
            }
        }
        return EmphasisScan(marks, hide)
    }

    /** Toggles code on a backtick, or stamps code content while code is open. */
    private fun consumeCode(character: Char): Boolean {
        if (character == '`') {
            active[InlineMark.CODE.ordinal] = !active[InlineMark.CODE.ordinal]
            hide[position] = true
            marks[position] = emptyList()
            position++
            return true
        }
        if (!active[InlineMark.CODE.ordinal]) return false
        consumePlain()
        return true
    }

    /** Handles a `**` or `__` pair; a pair that cannot toggle stays literal. */
    private fun consumeStrong(character: Char, next: Char?): Boolean {
        val pair = (character == '*' && next == '*') || (character == '_' && next == '_')
        if (!pair) return false
        if (canToggle(InlineMark.STRONG, 2)) toggle(InlineMark.STRONG) else consumePlain()
        return true
    }

    /** Handles a `~~` pair; a pair that cannot toggle stays literal. */
    private fun consumeStrike(character: Char, next: Char?): Boolean {
        if (character != '~' || next != '~') return false
        if (canToggle(InlineMark.STRIKE, 2)) toggle(InlineMark.STRIKE) else consumePlain()
        return true
    }

    /** Handles a single `*` or `_`, keeping an underscore inside a word literal. */
    private fun consumeEmphasis(character: Char, next: Char?): Boolean {
        if (character != '*' && character != '_') return false
        val intraword = character == '_' &&
            isWordChar(source.getOrNull(position - 1)) &&
            isWordChar(next)
        if (!intraword && canToggle(InlineMark.EM, 1)) {
            active[InlineMark.EM.ordinal] = !active[InlineMark.EM.ordinal]
            hide[position] = true
            marks[position] = current()
            position++
        } else {
            consumePlain()
        }
        return true
    }

    private fun consumePlain() {
        marks[position] = current()
        position++
    }

    private fun current(): List<InlineMark> = MARK_ORDER.filter { active[it.ordinal] }

    private fun canToggle(mark: InlineMark, markerLength: Int): Boolean = if (!active[mark.ordinal]) {
        !isSpace(source.getOrNull(position + markerLength))
    } else {
        !isSpace(source.getOrNull(position - 1))
    }

    private fun toggle(mark: InlineMark) {
        active[mark.ordinal] = !active[mark.ordinal]
        val state = current()
        hide[position] = true
        hide[position + 1] = true
        marks[position] = state
        marks[position + 1] = state
        position += 2
    }

    private companion object {
        val MARK_ORDER = listOf(InlineMark.STRONG, InlineMark.EM, InlineMark.CODE, InlineMark.STRIKE)
    }
}

/** Builds inline segments from content ranges, with emphasis and markdown spans applied. */
private class InlineBuilder(
    private val text: String,
    private val tokens: List<InlineToken>,
    private val spans: List<MarkdownSpan>
) {
    /** Ranges are joined with a space so stripped markers do not fuse adjacent words. */
    fun build(ranges: List<TextRange>): List<InlineSegment> {
        val out = mutableListOf<InlineSegment>()
        ranges.forEachIndexed { index, range ->
            if (index > 0) out += InlineSegment.Gap(" ")
            appendRange(out, range)
        }
        return out
    }

    private fun appendRange(out: MutableList<InlineSegment>, range: TextRange) {
        val candidates = spans
            .filter { it.start >= range.start && it.end <= range.end }
            .sortedBy { it.start }
        val within = mutableListOf<MarkdownSpan>()
        for (span in candidates) {
            if (within.isNotEmpty() && span.start < within.last().end) continue
            within += span
        }

        val slice = text.substring(range.start, range.end)
        val scan = scanRangeEmphasis(slice, range.start, within)
        var cursor = range.start
        for (span in within) {
            appendEmphasized(out, slice, TextRange(cursor, span.start), range.start, scan)
            val linkMarks = scan.marks.getOrElse(span.start - range.start) { emptyList() }
            out += when (span.kind) {
                MarkdownSpanKind.IMAGE -> InlineSegment.Image(span.text, span.url)
                MarkdownSpanKind.LINK -> InlineSegment.Link(
                    text = span.text,
                    url = span.url,
                    marks = linkMarks,
                    sourceStart = span.start + 1
                )
            }
            cursor = span.end
        }
        appendEmphasized(out, slice, TextRange(cursor, range.end), range.start, scan)
    }

    private fun scanRangeEmphasis(slice: String, scanStart: Int, within: List<MarkdownSpan>): EmphasisScan {
        if (within.isEmpty()) {
            return EmphasisScanner(slice).scan()
        }
        val masked = StringBuilder(slice.length)
        var cursor = scanStart
        for (span in within) {
            masked.append(slice, cursor - scanStart, span.start - scanStart)
            repeat(span.end - span.start) { masked.append('a') }
            cursor = span.end
        }
        masked.append(slice, cursor - scanStart, slice.length)
        return EmphasisScanner(masked.toString()).scan()
    }

    private fun appendEmphasized(
        out: MutableList<InlineSegment>,
        slice: String,
        range: TextRange,
        scanStart: Int,
        scan: EmphasisScan
    ) {
        if (range.end <= range.start) return

        val inRange = tokens.filter { it.start >= range.start && it.start < range.end }

        fun marksAt(position: Int): List<InlineMark> = scan.marks.getOrElse(position - scanStart) { emptyList() }

        var cursor = range.start
        for (token in inRange) {
            if (token.start > cursor) {
                val gap = scan.visible(slice, cursor - scanStart, token.start - scanStart)
                if (gap.isNotEmpty()) out += InlineSegment.Gap(gap)
            }
            out += InlineSegment.Word(token.text, token.index, marksAt(token.start))
            cursor = token.end
        }
        if (cursor < range.end) {
            val gap = scan.visible(slice, cursor - scanStart, range.end - scanStart)
            if (gap.isNotEmpty()) out += InlineSegment.Gap(gap)
        }
    }
}

/** Walks the source lines once, emitting one block per construct. */
private class MarkdownParser(
    tokens: List<Token>,
    private val text: String
) {
    private val byteToChar = Utf8OffsetMapper.buildByteToCharIndexMap(text)
    private val tokens = tokens.map {
        InlineToken(
            it.index,
            it.text,
            Utf8OffsetMapper.charIndex(byteToChar, it.start),
            Utf8OffsetMapper.charIndex(byteToChar, it.end)
        )
    }
    private val spans = findMarkdownSpans(text)
    private val inlineBuilder = InlineBuilder(text, this.tokens, spans)
    private val lines: List<SourceLine>
    private val depths: List<Int>
    private val blocks = mutableListOf<Block>()
    private var breakDepth = Int.MAX_VALUE
    private var position = 0

    init {
        val stripped = SourceLines.split(text).map(SourceLines::stripQuoteMarkers)
        lines = stripped.map { it.line }
        depths = stripped.map { it.depth }
    }

    fun parse(): List<Block> {
        while (position < lines.size) parseBlock()
        return blocks
    }

    private fun parseBlock() {
        val line = lines[position]
        val depth = depths[position]
        val trimmed = line.text.trim()

        if (trimmed.isEmpty()) {
            breakDepth = minOf(breakDepth, depth)
            position++
            return
        }

        val fence = BlockPatterns.fenceMarker(trimmed)
        if (fence.isNotEmpty()) {
            parseFence(fence, depth)
            return
        }

        val heading = BlockPatterns.heading(line.text)
        if (heading != null) {
            parseHeading(heading, line.end, depth)
            return
        }

        if (BlockPatterns.isHorizontalRule(trimmed)) {
            push(depth) { blockDepth, blockBreak -> HorizontalRuleBlock(blockDepth, blockBreak) }
            position++
            return
        }

        val tableStart = line.text.contains('|') &&
            position + 1 < lines.size &&
            depths[position + 1] == depth &&
            BlockPatterns.isTableDelimiter(lines[position + 1].text.trim())
        if (tableStart) {
            parseTable(depth)
            return
        }

        val listItem = BlockPatterns.listItem(line.text)
        if (listItem != null) {
            parseList(listItem, depth)
            return
        }

        parseParagraph(depth)
    }

    private fun parseFence(fence: String, depth: Int) {
        val code = mutableListOf<String>()
        val sourceLineStarts = mutableListOf<Int>()
        position++
        while (position < lines.size &&
            depths[position] >= depth &&
            !BlockPatterns.isClosingFence(lines[position].text.trim(), fence)
        ) {
            code += lines[position].text
            sourceLineStarts += lines[position].start
            position++
        }
        if (position < lines.size &&
            depths[position] >= depth &&
            BlockPatterns.isClosingFence(lines[position].text.trim(), fence)
        ) {
            position++
        }
        val value = code.joinToString("\n")
        push(depth) { blockDepth, blockBreak -> CodeBlock(value, blockDepth, blockBreak, sourceLineStarts) }
    }

    private fun parseHeading(match: MatchResult, contentEnd: Int, depth: Int) {
        val level = match.groupValues[2].length
        val contentStart = lines[position].start +
            match.groupValues[1].length +
            match.groupValues[2].length +
            match.groupValues[3].length
        val segments = inlineBuilder.build(listOf(TextRange(contentStart, contentEnd)))
        push(depth) { blockDepth, blockBreak -> HeadingBlock(level, segments, blockDepth, blockBreak) }
        position++
    }

    private fun parseTable(depth: Int) {
        val header = TableCells.split(lines[position]).map { inlineBuilder.build(listOf(it)) }
        position += 2
        val rows = mutableListOf<List<List<InlineSegment>>>()
        while (position < lines.size && isTableRow(position, depth)) {
            rows += TableCells.split(lines[position]).map { inlineBuilder.build(listOf(it)) }
            position++
        }
        push(depth) { blockDepth, blockBreak -> TableBlock(header, rows, blockDepth, blockBreak) }
    }

    private fun parseList(first: MatchResult, depth: Int) {
        val ordered = first.groupValues[2].any { it.isDigit() }
        val items = mutableListOf<List<InlineSegment>>()
        var running = true
        while (running && position < lines.size) {
            val line = lines[position]
            val sameLevel = depths[position] == depth && line.text.trim().isNotEmpty()
            val item = if (sameLevel) BlockPatterns.listItem(line.text) else null
            if (!sameLevel) {
                running = false
            } else if (item != null) {
                val itemOrdered = item.groupValues[2].any { it.isDigit() }
                if (items.isNotEmpty() && itemOrdered != ordered) {
                    running = false
                } else {
                    val contentStart = line.start +
                        item.groupValues[1].length +
                        item.groupValues[2].length +
                        item.groupValues[3].length
                    items += inlineBuilder.build(listOf(TextRange(contentStart, line.end)))
                    position++
                }
            } else if (items.isNotEmpty() && !isBlockStart(lines, depths, position)) {
                items[items.lastIndex] = items.last() +
                    InlineSegment.Gap(" ") +
                    inlineBuilder.build(listOf(TextRange(line.start, line.end)))
                position++
            } else {
                running = false
            }
        }
        push(depth) { blockDepth, blockBreak -> ListBlock(ordered, items, blockDepth, blockBreak) }
    }

    private fun parseParagraph(depth: Int) {
        val ranges = mutableListOf<TextRange>()
        while (position < lines.size && continuesParagraph(position, depth)) {
            ranges += TextRange(lines[position].start, lines[position].end)
            position++
        }
        if (ranges.isEmpty()) {
            position++
            return
        }
        val segments = inlineBuilder.build(ranges)
        push(depth) { blockDepth, blockBreak -> ParagraphBlock(segments, blockDepth, blockBreak) }
    }

    private fun continuesParagraph(index: Int, depth: Int): Boolean = depths[index] == depth &&
        lines[index].text.trim().isNotEmpty() &&
        !isBlockStart(lines, depths, index)

    private fun isTableRow(index: Int, depth: Int): Boolean = depths[index] == depth &&
        lines[index].text.contains('|') &&
        lines[index].text.trim().isNotEmpty()

    private fun push(depth: Int, build: (Int, Int) -> Block) {
        blocks += build(depth, breakDepth)
        breakDepth = Int.MAX_VALUE
    }
}

/** Plain text of comments for the clipboard. */
private object CommentText {
    fun of(nodes: List<RenderNode>): String = nodesText(nodes)

    /** Token index of the first word of an author line, or -1 when it has none. */
    fun keyOf(heading: HeadingBlock): Int {
        for (segment in heading.inline) {
            if (segment is InlineSegment.Word) return segment.index
        }
        return -1
    }

    /** Number of comments nested in a subtree, at any depth. */
    fun count(nodes: List<RenderNode>): Int {
        var total = 0
        for (node in nodes) {
            when (node) {
                is CommentNode -> total += 1 + count(node.children)
                is QuoteNode -> total += count(node.children)
                else -> Unit
            }
        }
        return total
    }

    private fun nodesText(nodes: List<RenderNode>): String {
        val parts = mutableListOf<String>()

        fun add(value: String) {
            val trimmed = value.trim()
            if (trimmed.isNotEmpty()) parts += trimmed
        }

        // Code keeps its indentation: it is the only block where it carries meaning.
        fun addRaw(value: String) {
            if (value.trim().isNotEmpty()) parts += value.trim('\n')
        }

        for (node in nodes) {
            when (node) {
                is CommentNode -> Unit
                is QuoteNode -> add(nodesText(node.children))
                is HeadingBlock -> add(inlineText(node.inline))
                is ParagraphBlock -> add(inlineText(node.inline))
                is ListBlock -> add(node.items.joinToString("\n") { inlineText(it).trim() })
                is CodeBlock -> addRaw(node.text)
                is TableBlock -> add(
                    (listOf(node.header) + node.rows).joinToString("\n") { row ->
                        row.joinToString(" | ") { inlineText(it).trim() }
                    }
                )

                is HorizontalRuleBlock -> Unit
            }
        }
        return parts.joinToString("\n\n")
    }

    /** Links are spelled out and images reduced to their alt text. */
    private fun inlineText(segments: List<InlineSegment>): String = buildString {
        for (segment in segments) {
            when (segment) {
                is InlineSegment.Link -> append(linkText(segment.text, segment.url))
                is InlineSegment.Image -> append(segment.alt)
                is InlineSegment.Word -> append(segment.text)
                is InlineSegment.Gap -> append(segment.text)
            }
        }
    }

    /** A link as clipboard text: the label plus the URL unless the label is the URL. */
    private fun linkText(label: String, url: String): String {
        val text = label.trim()
        if (text.isEmpty()) return url
        val bare = url.replace(HTTP_PREFIX_REGEX, "").replace(WWW_PREFIX_REGEX, "")
        if (text == url || bare.startsWith(text, ignoreCase = true)) return url
        return "$text ($url)"
    }

    private val HTTP_PREFIX_REGEX = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val WWW_PREFIX_REGEX = Regex("^www\\.", RegexOption.IGNORE_CASE)
}

/** Whether the line at [index] starts a new block rather than continuing a paragraph. */
private fun isBlockStart(lines: List<SourceLine>, depths: List<Int>, index: Int): Boolean {
    val line = lines[index]
    val trimmed = line.text.trim()
    if (trimmed.isEmpty()) return true
    if (BlockPatterns.heading(line.text) != null || BlockPatterns.listItem(line.text) != null) return true
    if (BlockPatterns.isHorizontalRule(trimmed) || BlockPatterns.fenceMarker(trimmed).isNotEmpty()) return true
    return line.text.contains('|') &&
        index + 1 < lines.size &&
        depths[index + 1] == depths[index] &&
        BlockPatterns.isTableDelimiter(lines[index + 1].text.trim())
}

private fun isSpace(character: Char?): Boolean =
    character == null || character == ' ' || character == '\t' || character == '\n' || character == '\r'

private fun isWordChar(character: Char?): Boolean = character != null && (character.isLetter() || character.isDigit())
