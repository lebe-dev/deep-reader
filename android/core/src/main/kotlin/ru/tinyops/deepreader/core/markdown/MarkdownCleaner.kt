@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.core.markdown

/**
 * Markdown cleanup shared by ingestion and the reader.
 *
 * The rules are line and regex based rather than a full CommonMark parser:
 * articles are prose, and an unhandled construct degrades to a stray marker
 * instead of lost text.
 */

/** Title a conversion service returns when it cannot determine a real one. */
private const val PLACEHOLDER_TITLE = "Converted Content"

/** ASCII punctuation CommonMark allows a backslash to escape. */
private const val MARKDOWN_PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

private val FRONTMATTER_REGEX = Regex("""\A---\r?\n.*?\r?\n---\r?\n?""", RegexOption.DOT_MATCHES_ALL)
private val HEADING_REGEX = Regex("""^\s{0,3}#{1,6}\s+""")
private val BLOCKQUOTE_REGEX = Regex("""^\s*>\s?""")
private val LIST_MARKER_REGEX = Regex("""^\s*([-*+]|\d+[.)])\s+""")
private val IMAGE_REGEX = Regex("""!\[[^\]]*\]\([^)]*\)""")
private val LINK_REGEX = Regex("""\[([^\]]*)\](?:\([^)]*\)|\[[^\]]*\])""")
private val NO_SPACE_BEFORE_PUNCTUATION = setOf(
    ',', '.', ';', ':', '!', '?', ')', ']', '}', '"', '\'', '\u2019', '\u201D', '\u00BB'
)
private val AUTOLINK_REGEX = Regex("""<https?://[^>\s]+>""")
private val TABLE_DELIMITER_REGEX = Regex("""^\|?[\s:|-]+\|[\s:|-]*$""")
private val BLANK_RUN_REGEX = Regex("""\n{3,}""")

private val EMPHASIS_MARKERS = listOf("**", "__", "~~", "`", "*")

/**
 * Converts Markdown to the plain prose the tokenizer and the reader consume.
 *
 * Links keep their label, images and code blocks are dropped, and block markers
 * are removed, so no URL fragments or markers reach the token stream.
 */
fun markdownToText(markdown: String): String {
    var text = stripFrontmatter(markdown)
    text = text.replace("\r\n", "\n")
    text = unescapeMarkdown(text)

    val out = mutableListOf<String>()
    val fence = FenceState()
    for (line in text.split('\n')) {
        cleanLine(line, fence)?.let { out += it }
    }

    return collapseBlankLines(out.joinToString("\n"))
}

/**
 * Reverses CommonMark backslash escaping: `\#` becomes `#`, `\[` becomes `[`.
 *
 * A backslash before anything else, such as a hard line break at the end of a
 * line, stays intact.
 */
fun unescapeMarkdown(text: String): String {
    if ('\\' !in text) return text
    val out = StringBuilder(text.length)
    var index = 0
    while (index < text.length) {
        val character = text[index]
        val escaped = character == '\\' &&
            index + 1 < text.length &&
            MARKDOWN_PUNCTUATION.indexOf(text[index + 1]) >= 0
        if (escaped) {
            out.append(text[index + 1])
            index += 2
        } else {
            out.append(character)
            index++
        }
    }
    return out.toString()
}

/** Removes a leading YAML front-matter block (`---` ... `---`). */
fun stripFrontmatter(markdown: String): String = FRONTMATTER_REGEX.replace(markdown, "")

/**
 * Derives a title from the first Markdown heading of [content].
 *
 * A heading line may carry list metadata flattened onto it, so only the text up
 * to the first ` * ` separator is kept. Returns an empty string when the content
 * has no heading.
 */
fun titleFromMarkdown(content: String): String {
    for (line in content.split('\n')) {
        val unescaped = unescapeMarkdown(line)
        val marker = HEADING_REGEX.find(unescaped) ?: continue
        var title = unescaped.substring(marker.range.last + 1).trim()
        val separator = title.indexOf(" * ")
        if (separator >= 0) title = title.substring(0, separator)
        val cleaned = cleanInline(title)
        if (cleaned.isNotEmpty()) return cleaned
    }
    return ""
}

/** Whether [title] is unusable: empty or the known conversion placeholder. */
fun isPlaceholderTitle(title: String): Boolean = title.isEmpty() || title.equals(PLACEHOLDER_TITLE, ignoreCase = true)

/**
 * Strips inline Markdown from a single line: emphasis and inline code markers,
 * image syntax, and link syntax where the label survives and the URL does not.
 */
fun cleanInline(line: String): String {
    var text = IMAGE_REGEX.replace(line, "")
    text = replaceLinks(text)
    text = AUTOLINK_REGEX.replace(text, "")
    for (marker in EMPHASIS_MARKERS) {
        text = text.replace(marker, "")
    }
    text = stripEmphasisUnderscores(text)
    text = text.replace("|", " ")
    return text.trim()
}

/**
 * Drops underscores that act as emphasis delimiters while keeping the ones
 * inside identifiers, so `the_function` survives and `_italic_` does not.
 */
fun stripEmphasisUnderscores(line: String): String {
    if ('_' !in line) return line
    val out = StringBuilder(line.length)
    for (index in line.indices) {
        val character = line[index]
        if (character != '_') {
            out.append(character)
        } else if (isWordCharacter(line.getOrNull(index - 1)) && isWordCharacter(line.getOrNull(index + 1))) {
            out.append(character)
        }
    }
    return out.toString()
}

/** Trims the document and collapses runs of three or more newlines into one blank line. */
fun collapseBlankLines(text: String): String = BLANK_RUN_REGEX.replace(text, "\n\n").trim()

/** The fence a Markdown document is currently inside, if any. */
internal class FenceState(var marker: String? = null)

/** Cleans one line of prose, or returns null when the line is dropped entirely. */
private fun cleanLine(line: String, fence: FenceState): String? {
    val trimmed = line.trim()

    // Fenced code blocks (``` or ~~~): drop the fences and their content.
    val marker = fenceMarker(trimmed)
    if (marker.isNotEmpty()) {
        val open = fence.marker
        if (open == null) {
            fence.marker = marker
        } else if (trimmed.startsWith(open)) {
            fence.marker = null
        }
        return null
    }
    if (fence.marker != null) return null

    // Thematic breaks (---, ***, ___) and table delimiter rows (|---|:--:|).
    if (isHorizontalRule(trimmed) || isTableDelimiter(trimmed)) return null

    return cleanInline(stripBlockPrefix(line))
}

/** Returns the fence marker that opens a code block on [trimmed], or an empty string. */
internal fun fenceMarker(trimmed: String): String = when {
    trimmed.startsWith("```") -> "```"
    trimmed.startsWith("~~~") -> "~~~"
    else -> ""
}

/** Whether [trimmed] is a thematic break: three or more of the same marker and nothing else. */
internal fun isHorizontalRule(trimmed: String): Boolean {
    var marker = ' '
    var count = 0
    for (character in trimmed) {
        when (character) {
            ' ', '\t' -> continue
            '-', '*', '_' -> {
                if (count == 0) {
                    marker = character
                } else if (character != marker) {
                    return false
                }
                count++
            }

            else -> return false
        }
    }
    return count >= 3
}

/** Whether [trimmed] is a Markdown table delimiter row, for example `| --- | :--: |`. */
internal fun isTableDelimiter(trimmed: String): Boolean =
    trimmed.contains('|') && TABLE_DELIMITER_REGEX.matches(trimmed)

/** Removes leading heading hashes, blockquote markers, and list bullets from one line. */
private fun stripBlockPrefix(line: String): String {
    var stripped = HEADING_REGEX.replace(line, "")
    while (BLOCKQUOTE_REGEX.containsMatchIn(stripped)) {
        stripped = BLOCKQUOTE_REGEX.replace(stripped, "")
    }
    return LIST_MARKER_REGEX.replace(stripped, "")
}

private fun replaceLinks(text: String): String {
    if ('[' !in text) return text
    val out = StringBuilder(text.length)
    var cursor = 0
    var prevLinkHadText = false
    for (match in LINK_REGEX.findAll(text)) {
        val between = text.substring(cursor, match.range.first)
        if (between.isNotEmpty()) {
            out.append(between)
            prevLinkHadText = false
        }
        val label = match.groupValues[1]
        if (label.isNotEmpty()) {
            if (prevLinkHadText && label[0] !in NO_SPACE_BEFORE_PUNCTUATION) {
                out.append(' ')
            }
            out.append(label)
            prevLinkHadText = !label.last().isWhitespace()
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        out.append(text, cursor, text.length)
    }
    return out.toString()
}

private fun isWordCharacter(character: Char?): Boolean =
    character != null && (character.isLetter() || character.isDigit())
