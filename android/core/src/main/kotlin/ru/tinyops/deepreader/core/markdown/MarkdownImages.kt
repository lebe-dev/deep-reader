package ru.tinyops.deepreader.core.markdown

import ru.tinyops.deepreader.core.reader.MarkdownSpanKind
import ru.tinyops.deepreader.core.reader.findMarkdownSpans

private val FENCE_OPEN_REGEX = Regex("""^\s*(`{3,}|~{3,})""")
private val FENCE_CLOSE_REGEX = Regex("""^\s*(`{3,}|~{3,})\s*$""")

/**
 * Returns the distinct HTTP(S) image URLs of a Markdown document in reading
 * order.
 *
 * The image syntax is the one the reader parses, so a caller downloads exactly
 * the images the reader renders. Images inside fenced code blocks are skipped,
 * and so are relative, `data:` and `javascript:` URLs, because none of them can
 * be fetched.
 */
fun extractMarkdownImageUrls(text: String): List<String> {
    val urls = LinkedHashSet<String>()
    for (span in findMarkdownSpans(withoutFencedCodeBlocks(text))) {
        if (span.kind == MarkdownSpanKind.IMAGE) urls += span.url
    }
    return urls.toList()
}

/** Drops fenced code blocks, fences included, so their content is not parsed. */
private fun withoutFencedCodeBlocks(text: String): String {
    val out = StringBuilder(text.length)
    val fence = FenceState()
    for (line in text.split('\n')) {
        unfencedLine(line, fence)?.let { out.append(it).append('\n') }
    }
    return out.toString()
}

/** Returns [line] when it sits outside a fenced block, or null when it is inside one. */
private fun unfencedLine(line: String, fence: FenceState): String? {
    val open = fence.marker
    if (open == null) {
        val match = FENCE_OPEN_REGEX.find(line)
        if (match != null) {
            fence.marker = match.groupValues[1]
            return null
        }
        return line
    }

    val close = FENCE_CLOSE_REGEX.find(line)?.groupValues?.get(1)
    if (close != null && close[0] == open[0] && close.length >= open.length) {
        fence.marker = null
    }
    return null
}
