package ru.tinyops.deepreader.ui.reader

import ru.tinyops.deepreader.core.reader.InlineSegment

/** How a block is nested inside quotes or a comment thread. */
enum class QuoteStyle {
    /** Ordinary body content. */
    BODY,

    /** Body of a comment; the rail shows who answers whom. */
    COMMENT,

    /** A quotation inside the prose; reads muted and italic. */
    QUOTATION
}

/** Quote nesting metadata carried by every body block. */
data class QuoteMeta(
    val depth: Int = 0,
    val style: QuoteStyle = QuoteStyle.BODY
) {
    companion object {
        val NONE = QuoteMeta()
    }
}

/** An image the reader asked to open full size. */
data class ReaderImageTap(val url: String, val alt: String)

/** The article facts the header block shows. */
data class ReaderHeader(
    val title: String,
    val author: String,
    val sourceDomain: String,
    val sourceUrl: String,
    val publicUrl: String,
    val coverage: Double?,
    val model: String,
    val isRead: Boolean
)

/** One interactive inline run an item renders as text. */
data class ReaderTextRun(val key: String, val inline: List<InlineSegment>)

/**
 * One row of the reader.
 *
 * [key] is stable across re-flattening, so folding a comment branch never
 * renumbers the rows below it. The token range is what restores and tracks the
 * reading position.
 */
sealed interface ReaderListItem {
    val key: String
    val firstTokenIndex: Int
    val lastTokenIndex: Int

    /** Inline runs this item renders as token-interactive text. */
    fun textRuns(): List<ReaderTextRun> = emptyList()
}

/**
 * The reuse bucket of a row.
 *
 * Rows of the same type share a content type so the lazy list reuses their
 * composition slots, while differing keys still move state with the row.
 */
val ReaderListItem.contentType: String
    get() = when (this) {
        is ArticleHeaderItem -> "article_header"
        is LegendHintItem -> "legend"
        is SummaryCardItem -> "summary"
        is ReaderOutlineItem -> "outline"
        is HeadingItem -> "heading"
        is ParagraphItem -> "paragraph"
        is ListItemBlock -> "list_item"
        is CodeBlockItem -> "code"
        is TableBlockItem -> "table"
        is ImageBlockItem -> "image"
        is HorizontalRuleItem -> "rule"
        is CommentHeaderItem -> "comment"
        is GlossaryHeaderItem -> "glossary_header"
        is GlossaryRowItem -> "glossary_row"
        is EndOfArticleActionsItem -> "end_actions"
    }

/** Title, byline, coverage, and the producing model. */
data class ArticleHeaderItem(
    override val key: String,
    val header: ReaderHeader,
    override val firstTokenIndex: Int = 0,
    override val lastTokenIndex: Int = 0
) : ReaderListItem

/** The dismissible explanation of the reading marks. */
data class LegendHintItem(
    override val key: String = KEY,
    override val firstTokenIndex: Int = 0,
    override val lastTokenIndex: Int = 0
) : ReaderListItem {
    companion object {
        const val KEY = "legend"
    }
}

/** The collapsible article summary card. */
data class SummaryCardItem(
    override val key: String = KEY,
    val summary: String,
    override val firstTokenIndex: Int = 0,
    override val lastTokenIndex: Int = 0
) : ReaderListItem {
    companion object {
        const val KEY = "summary"
    }
}

/**
 * One line of a transcript outline: the chapter title, its position in the
 * video when the transcript carries timestamps, and the row it jumps to.
 */
data class ReaderOutlineEntry(
    val title: String,
    val timestamp: String?,
    val targetKey: String
)

/** The table of contents of an audio transcript, placed before its body. */
data class ReaderOutlineItem(
    override val key: String = KEY,
    val entries: List<ReaderOutlineEntry>,
    override val firstTokenIndex: Int = 0,
    override val lastTokenIndex: Int = 0
) : ReaderListItem {
    companion object {
        const val KEY = "outline"
    }
}

/** A Markdown heading. */
data class HeadingItem(
    override val key: String,
    val level: Int,
    val inline: List<InlineSegment>,
    val quote: QuoteMeta,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem {
    override fun textRuns(): List<ReaderTextRun> = listOf(ReaderTextRun(key, inline))
}

/** A paragraph of prose. */
data class ParagraphItem(
    override val key: String,
    val inline: List<InlineSegment>,
    val quote: QuoteMeta,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem {
    override fun textRuns(): List<ReaderTextRun> = listOf(ReaderTextRun(key, inline))
}

/** One item of an ordered or unordered list. */
data class ListItemBlock(
    override val key: String,
    val ordered: Boolean,
    /** One-based position of the item in an ordered list. */
    val ordinal: Int,
    val inline: List<InlineSegment>,
    val quote: QuoteMeta,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem {
    override fun textRuns(): List<ReaderTextRun> = listOf(ReaderTextRun(key, inline))
}

/** A fenced code block, kept verbatim and non-interactive. */
data class CodeBlockItem(
    override val key: String,
    val text: String,
    val quote: QuoteMeta,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem

/** A GFM table with a header row and body rows. */
data class TableBlockItem(
    override val key: String,
    val header: List<List<InlineSegment>>,
    val rows: List<List<List<InlineSegment>>>,
    val quote: QuoteMeta,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem {
    override fun textRuns(): List<ReaderTextRun> {
        val runs = mutableListOf<ReaderTextRun>()
        header.forEachIndexed { cell, inline -> runs += ReaderTextRun(cellKey(0, cell), inline) }
        rows.forEachIndexed { row, cells ->
            cells.forEachIndexed { cell, inline -> runs += ReaderTextRun(cellKey(row + 1, cell), inline) }
        }
        return runs
    }

    fun cellKey(row: Int, cell: Int): String = "$key#$row:$cell"
}

/** A Markdown image rendered inline in the prose. */
data class ImageBlockItem(
    override val key: String,
    val url: String,
    val alt: String,
    val quote: QuoteMeta,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem

/** A thematic break. */
data class HorizontalRuleItem(
    override val key: String,
    val quote: QuoteMeta,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem

/**
 * The author line of one comment, and the fold control that owns its branch.
 *
 * [foldKey] is the author-line token index persisted as the fold identity, and
 * [replies] counts every comment nested under it.
 */
data class CommentHeaderItem(
    override val key: String,
    val inline: List<InlineSegment>,
    val depth: Int,
    val replies: Int,
    val foldKey: Int,
    val folded: Boolean,
    /** The comment's own text, ready for the clipboard. */
    val copyText: String,
    override val firstTokenIndex: Int,
    override val lastTokenIndex: Int
) : ReaderListItem {
    val foldable: Boolean get() = foldKey >= 0

    override fun textRuns(): List<ReaderTextRun> = listOf(ReaderTextRun(key, inline))
}

/** The Glossary section label. */
data class GlossaryHeaderItem(
    override val key: String = KEY,
    override val firstTokenIndex: Int = 0,
    override val lastTokenIndex: Int = 0
) : ReaderListItem {
    companion object {
        const val KEY = "glossary"
    }
}

/** One glossary term with its definition in the target language. */
data class GlossaryRowItem(
    override val key: String,
    val term: String,
    val definition: String,
    override val firstTokenIndex: Int = 0,
    override val lastTokenIndex: Int = 0
) : ReaderListItem

/** Mark as read and back to top. */
data class EndOfArticleActionsItem(
    override val key: String = KEY,
    override val firstTokenIndex: Int = 0,
    override val lastTokenIndex: Int = 0
) : ReaderListItem {
    companion object {
        const val KEY = "end"
    }
}
