@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.core.comments

import java.net.URI
import java.net.URISyntaxException
import kotlinx.serialization.Serializable

/**
 * One node of a Hacker News thread as the Algolia items API returns it.
 *
 * A deleted comment arrives with a null author and text, which the renderer
 * skips while keeping its replies.
 */
@Serializable
data class HnItem(
    val id: Long = 0,
    val type: String? = null,
    val author: String? = null,
    val title: String? = null,
    val url: String? = null,
    val text: String? = null,
    /** Score of a story; null on comments. */
    val points: Int? = null,
    val children: List<HnItem> = emptyList()
)

/** A rendered thread and the number of comments it contains. */
data class RenderedThread(
    /** Thread Markdown, ready to store as article text. */
    val text: String,
    /** Number of comments emitted; a deleted node does not count. */
    val commentCount: Int
)

/** Heading marker of every author line, whatever the nesting depth. */
private const val AUTHOR_HEADING = "####"

/**
 * Quote nesting cap. Deeper replies stay at the cap and get a chevron per extra
 * level in the author line, so a long back-and-forth stays readable on a phone.
 */
const val MAX_QUOTE_DEPTH = 6

/** The only host whose item pages this renderer claims. */
private const val HN_HOST = "news.ycombinator.com"

private const val HN_ITEM_PATH = "item"
private const val TYPE_COMMENT = "comment"
private const val STORY_RULE = "---\n\n"
private const val UNKNOWN_AUTHOR = "unknown"
private const val CHEVRON = "\u203A"

/** Item URL [id] resolves to, the canonical URL of a rendered thread. */
fun hackerNewsItemUrl(id: String): String = "https://$HN_HOST/$HN_ITEM_PATH?id=$id"

/** Whether [url] is a Hacker News item permalink with a numeric id. */
fun matchHackerNewsUrl(url: String): Boolean = extractItemId(url) != null

/** Returns the numeric item id of a Hacker News permalink, or null. */
fun extractItemId(url: String): String? {
    val uri = parseUrl(url) ?: return null
    val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
    if (host != HN_HOST) return null
    if (uri.path.orEmpty().lowercase().trim('/') != HN_ITEM_PATH) return null

    val id = queryParameter(uri.query, "id") ?: return null
    if (id.isEmpty() || id.any { it !in '0'..'9' }) return null
    return if (id.toULongOrNull() == null) null else id
}

/**
 * Renders a fetched item, a story with its comments or a single comment
 * permalink, as Markdown.
 *
 * Nesting is encoded as blockquote depth, which is the shape a threaded
 * discussion already has in Markdown. Only the discussion is rendered: the
 * linked page is offered as a link and never fetched.
 */
fun renderThread(item: HnItem): RenderedThread {
    val out = StringBuilder()
    writeStoryHeader(out, item)

    val thread = mutableListOf<RenderedComment>()
    if (item.type == TYPE_COMMENT) {
        collectComments(thread, item, 0)
    } else {
        for (child in item.children) {
            collectComments(thread, child, 0)
        }
    }

    thread.forEachIndexed { index, comment ->
        if (index > 0) {
            // The blank line between two comments belongs to the shallower of
            // the two, so the outer quote stays open for a reply.
            out.append(blankLine(minOf(thread[index - 1].depth, comment.depth)))
        }
        val prefix = quotePrefix(comment.depth)
        for (line in comment.lines) {
            if (line.isEmpty()) {
                out.append(blankLine(comment.depth))
            } else {
                out.append(prefix).append(line).append('\n')
            }
        }
    }

    return RenderedThread(text = out.toString().trim() + "\n", commentCount = thread.size)
}

/** The article title: the story title, or whose comment was linked. */
fun threadTitle(item: HnItem): String {
    val title = unescapeHtml(item.title.orEmpty()).trim()
    if (title.isNotEmpty()) return title
    val author = item.author.orEmpty()
    if (author.isNotEmpty()) return "Comment by $author on Hacker News"
    return "Hacker News discussion"
}

/**
 * Converts one comment body from the HTML subset Hacker News stores to
 * Markdown. An empty or whitespace-only body, which is a deleted comment,
 * returns an empty string.
 */
fun commentToMarkdown(html: String?): String {
    val source = html.orEmpty()
    if (source.isBlank()) return ""

    // Code blocks are lifted out first and spliced back last: their content is
    // escaped source and must not go through the inline rules.
    val blocks = mutableListOf<String>()
    var out = PRE_REGEX.replace(source) { match ->
        blocks += "```\n" + unescapeHtml(match.groupValues[1]).trim('\n') + "\n```"
        codePlaceholder(blocks.lastIndex)
    }

    // <p> opens a paragraph and is never closed on Hacker News.
    out = out.replace("<p>", "\n\n")
    out = out.replace("</p>", "")

    out = LINK_REGEX.replace(out) { match ->
        val href = unescapeHtml(match.groupValues[1])
        var label = unescapeHtml(TAG_REGEX.replace(match.groupValues[2], "")).trim()
        if (label.isEmpty() || looksLikeUrl(label)) label = linkHost(href)
        "[$label]($href)"
    }

    out = ITALIC_REGEX.replace(out) { "*${it.groupValues[1]}*" }
    out = BOLD_REGEX.replace(out) { "**${it.groupValues[1]}**" }
    out = CODE_REGEX.replace(out) { "`${it.groupValues[1]}`" }
    // Anything left is a tag Hacker News does not normally emit: drop the
    // markup and keep the words.
    out = TAG_REGEX.replace(out, "")

    // Entities are decoded only now, so a &lt;p&gt; typed by a commenter is
    // never mistaken for markup above. Links and code blocks were already
    // decoded.
    out = unescapeHtml(out)

    blocks.forEachIndexed { index, block ->
        out = out.replace(codePlaceholder(index), "\n\n$block\n\n")
    }

    return tidyLines(out)
}

/** One comment ready to be written: its nesting depth and its Markdown lines. */
private class RenderedComment(val depth: Int, val lines: List<String>)

/** Emits the story block: the linked page, the self-post text, and a rule. */
private fun writeStoryHeader(out: StringBuilder, item: HnItem) {
    if (item.type == TYPE_COMMENT) return

    var wrote = false
    val url = item.url.orEmpty()
    if (url.isNotEmpty()) {
        out.append("Link: [").append(linkLabel(url)).append("](").append(url).append(")\n\n")
        wrote = true
    }
    val body = commentToMarkdown(item.text)
    if (body.isNotEmpty()) {
        out.append(body).append("\n\n")
        wrote = true
    }
    if (wrote) out.append(STORY_RULE)
}

/**
 * Appends [item] and, recursively, its replies in reading order.
 *
 * A deleted comment contributes nothing, but its replies are kept at its own
 * depth so a surviving sub-thread is not dropped with the moderated parent.
 */
private fun collectComments(out: MutableList<RenderedComment>, item: HnItem, depth: Int) {
    var childDepth = depth

    val body = commentToMarkdown(item.text)
    if (body.isNotEmpty()) {
        val lines = mutableListOf(AUTHOR_HEADING + " " + authorLabel(item, depth), "")
        lines += body.split('\n')
        out += RenderedComment(depth, lines)
        childDepth = depth + 1
    }

    for (child in item.children) {
        collectComments(out, child, childDepth)
    }
}

/** The separator line at [depth]: empty at the top level and bare quote markers inside. */
private fun blankLine(depth: Int): String = quotePrefix(depth).trimEnd(' ') + "\n"

/** The blockquote markers for a comment at [depth], clamped to the cap. */
private fun quotePrefix(depth: Int): String = "> ".repeat(minOf(depth, MAX_QUOTE_DEPTH))

/** The author line: the name plus one chevron per nesting level past the cap. */
private fun authorLabel(item: HnItem, depth: Int): String {
    val author = item.author.orEmpty().ifEmpty { UNKNOWN_AUTHOR }
    val extra = depth - MAX_QUOTE_DEPTH
    return if (extra > 0) author + " " + CHEVRON.repeat(extra) else author
}

/** The display label of a bare link: its host, so no URL words reach the tokens. */
private fun linkHost(rawUrl: String): String = linkLabel(rawUrl).substringBefore('/')

/** Whether a link label is the URL itself rather than words a commenter wrote. */
private fun looksLikeUrl(label: String): Boolean {
    val lower = label.lowercase()
    return lower.startsWith("http://") || lower.startsWith("https://")
}

/** Shortens a URL to host and path, dropping the scheme and query. */
private fun linkLabel(rawUrl: String): String {
    var label = rawUrl.substringAfter("://", rawUrl)
    label = label.removePrefix("www.")
    label = label.substringBefore('?').substringBefore('#')
    return label.trimEnd('/')
}

/** Trims trailing spaces, collapses blank runs, and drops edge blank lines. */
private fun tidyLines(text: String): String {
    val joined = text.replace("\r\n", "\n")
        .split('\n')
        .joinToString("\n") { it.trimEnd(' ', '\t') }
    return BLANK_RUN_REGEX.replace(joined, "\n\n").trim()
}

private fun codePlaceholder(index: Int): String = "\u0000code:$index\u0000"

/** Parses [rawUrl] into scheme, host, path, and query, or null when it is not a URL. */
@Suppress("SwallowedException")
private fun parseUrl(rawUrl: String): URI? = try {
    URI(rawUrl)
} catch (_: URISyntaxException) {
    null
}

/** The first value of a query parameter, matching how repeated keys resolve. */
private fun queryParameter(query: String?, name: String): String? {
    if (query == null) return null
    for (pair in query.split('&')) {
        val separator = pair.indexOf('=')
        if (separator <= 0) continue
        if (pair.substring(0, separator) == name) return pair.substring(separator + 1)
    }
    return null
}

// ---------------------------------------------------------------------------
// Comment HTML to Markdown
// ---------------------------------------------------------------------------

private val IGNORE_CASE_AND_DOT_ALL = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
private val PRE_REGEX = Regex("""<pre>\s*<code>(.*?)</code>\s*</pre>""", IGNORE_CASE_AND_DOT_ALL)
private val LINK_REGEX = Regex("""<a\s[^>]*href="([^"]*)"[^>]*>(.*?)</a>""", IGNORE_CASE_AND_DOT_ALL)
private val ITALIC_REGEX = Regex("""<i>(.*?)</i>""", IGNORE_CASE_AND_DOT_ALL)
private val BOLD_REGEX = Regex("""<b>(.*?)</b>""", IGNORE_CASE_AND_DOT_ALL)
private val CODE_REGEX = Regex("""<code>(.*?)</code>""", IGNORE_CASE_AND_DOT_ALL)
private val TAG_REGEX = Regex("""<[^>]+>""", IGNORE_CASE_AND_DOT_ALL)
private val BLANK_RUN_REGEX = Regex("""\n{3,}""")
private val ENTITY_REGEX = Regex("""&(#[0-9]+|#[xX][0-9A-Fa-f]+|[A-Za-z][A-Za-z0-9]*);""")

private val HTML_ENTITIES: Map<String, String> = mapOf(
    "amp" to "&",
    "lt" to "<",
    "gt" to ">",
    "quot" to "\"",
    "apos" to "'",
    "nbsp" to "\u00A0",
    "iexcl" to "\u00A1",
    "cent" to "\u00A2",
    "pound" to "\u00A3",
    "curren" to "\u00A4",
    "yen" to "\u00A5",
    "brvbar" to "\u00A6",
    "sect" to "\u00A7",
    "uml" to "\u00A8",
    "copy" to "\u00A9",
    "ordf" to "\u00AA",
    "laquo" to "\u00AB",
    "not" to "\u00AC",
    "shy" to "\u00AD",
    "reg" to "\u00AE",
    "macr" to "\u00AF",
    "deg" to "\u00B0",
    "plusmn" to "\u00B1",
    "sup2" to "\u00B2",
    "sup3" to "\u00B3",
    "acute" to "\u00B4",
    "micro" to "\u00B5",
    "para" to "\u00B6",
    "middot" to "\u00B7",
    "cedil" to "\u00B8",
    "sup1" to "\u00B9",
    "ordm" to "\u00BA",
    "raquo" to "\u00BB",
    "frac14" to "\u00BC",
    "frac12" to "\u00BD",
    "frac34" to "\u00BE",
    "iquest" to "\u00BF",
    "times" to "\u00D7",
    "divide" to "\u00F7",
    "ndash" to "\u2013",
    "mdash" to "\u2014",
    "lsquo" to "\u2018",
    "rsquo" to "\u2019",
    "sbquo" to "\u201A",
    "ldquo" to "\u201C",
    "rdquo" to "\u201D",
    "bdquo" to "\u201E",
    "dagger" to "\u2020",
    "Dagger" to "\u2021",
    "bull" to "\u2022",
    "hellip" to "\u2026",
    "permil" to "\u2030",
    "prime" to "\u2032",
    "Prime" to "\u2033",
    "lsaquo" to "\u2039",
    "rsaquo" to "\u203A",
    "euro" to "\u20AC",
    "trade" to "\u2122",
    "larr" to "\u2190",
    "uarr" to "\u2191",
    "rarr" to "\u2192",
    "darr" to "\u2193",
    "harr" to "\u2194",
    "minus" to "\u2212",
    "lowast" to "\u2217",
    "radic" to "\u221A",
    "infin" to "\u221E",
    "ne" to "\u2260",
    "equiv" to "\u2261",
    "le" to "\u2264",
    "ge" to "\u2265",
    "asymp" to "\u2248",
    "oplus" to "\u2295",
    "otimes" to "\u2297",
    "perp" to "\u22A5",
    "sdot" to "\u22C5",
    "lceil" to "\u2308",
    "rceil" to "\u2309",
    "lfloor" to "\u230A",
    "rfloor" to "\u230B",
    "spades" to "\u2660",
    "clubs" to "\u2663",
    "hearts" to "\u2665",
    "diams" to "\u2666"
)

/** Decodes the HTML entities Hacker News can emit or a commenter can type. */
private fun unescapeHtml(text: String): String {
    if ('&' !in text) return text
    return ENTITY_REGEX.replace(text) { match ->
        decodeEntity(match.groupValues[1]) ?: match.value
    }
}

private fun decodeEntity(entity: String): String? {
    if (!entity.startsWith("#")) return HTML_ENTITIES[entity]

    val codePoint = if (entity.length > 1 && (entity[1] == 'x' || entity[1] == 'X')) {
        entity.substring(2).toIntOrNull(16)
    } else {
        entity.substring(1).toIntOrNull(10)
    }
    if (codePoint == null || codePoint <= 0 || codePoint > Character.MAX_CODE_POINT) return null
    if (codePoint in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code) return "\uFFFD"
    return String(Character.toChars(codePoint))
}
