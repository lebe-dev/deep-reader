package ru.tinyops.deepreader.core.markdown

import ru.tinyops.deepreader.core.model.ContentFormat

// Bold emphasis with non-empty, non-space-padded content.
private val BOLD_REGEX = Regex("""(\*\*|__)(?:[^\s*_].*?)(\*\*|__)""")

// Inline code spans.
private val INLINE_CODE_REGEX = Regex("""`[^`\n]+`""")

// Single-marker emphasis with non-empty, non-space-padded content.
private val ITALIC_REGEX = Regex("""(?:\*|_)[^\s*_][^*\n]*?(?:\*|_)""")

private val HEADING_LINE_REGEX = Regex("""^\s{0,3}#{1,6}\s+""")
private val BLOCKQUOTE_LINE_REGEX = Regex("""^\s*>\s?""")
private val LIST_ITEM_REGEX = Regex("""^\s*([-*+]|\d+[.)])\s+""")
private val IMAGE_REGEX = Regex("""!\[[^\]]*\]\([^)]*\)""")
private val INLINE_LINK_REGEX = Regex("""\[([^\]]*)\]\([^)]*\)""")

/**
 * Inline markers (bold, italic, inline code, links, images) that make a text
 * Markdown when no block construct is present.
 */
private const val INLINE_SIGNAL_THRESHOLD = 3

/** Classifies [text] as [ContentFormat.MARKDOWN] or [ContentFormat.PLAIN]. */
fun detectFormat(text: String): String = if (isMarkdown(text)) ContentFormat.MARKDOWN else ContentFormat.PLAIN

/**
 * Whether [text] is structured Markdown rather than plain prose.
 *
 * Any single block-level construct (heading, fenced code, blockquote, table,
 * thematic break, or a list of two or more items) is decisive. Failing that,
 * a few inline markers are required before the verdict flips, so a paragraph
 * with one stray asterisk or a single link stays plain.
 */
fun isMarkdown(text: String): Boolean {
    if (text.isBlank()) return false

    val normalized = text.replace("\r\n", "\n")
    var listItems = 0

    for (line in normalized.split('\n')) {
        val trimmed = line.trim()

        if (fenceMarker(trimmed).isNotEmpty()) return true

        when {
            HEADING_LINE_REGEX.containsMatchIn(line) -> return true
            BLOCKQUOTE_LINE_REGEX.containsMatchIn(line) -> return true
            isHorizontalRule(trimmed) -> return true
            isTableDelimiter(trimmed) -> return true
            LIST_ITEM_REGEX.containsMatchIn(line) -> {
                listItems++
                if (listItems >= 2) return true
            }
        }
    }

    val inlineSignals = BOLD_REGEX.findAll(normalized).count() +
        ITALIC_REGEX.findAll(normalized).count() +
        INLINE_CODE_REGEX.findAll(normalized).count() +
        IMAGE_REGEX.findAll(normalized).count() +
        INLINE_LINK_REGEX.findAll(normalized).count()
    return inlineSignals >= INLINE_SIGNAL_THRESHOLD
}
