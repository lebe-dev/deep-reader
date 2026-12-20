package ru.tinyops.deepreader.data.local

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dankito.readability4j.Readability4J
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import ru.tinyops.deepreader.di.PlainOkHttpClient

/**
 * Fetches a web page and extracts its article body locally.
 *
 * The page is parsed once for the canonical URL and once by Readability4J for
 * the article itself. Redirects are followed manually so every hop is validated
 * and the chain length stays capped.
 */
@Singleton
class ReadabilityExtractor @Inject constructor(
    @PlainOkHttpClient client: OkHttpClient
) : LocalExtractor {
    private val httpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    override suspend fun extract(url: String): ExtractedArticle = withContext(Dispatchers.IO) {
        val start = url.toHttpUrlOrNull()
            ?: throw ExtractionError.PermanentError("Unsupported URL: $url")
        val page = fetch(start)
        parse(page)
    }

    private fun fetch(start: HttpUrl): FetchedPage {
        var current = start
        repeat(MAX_REDIRECTS + 1) {
            val response = execute(current)
            response.use { fetched ->
                if (!fetched.isRedirect) return readPage(current, fetched)
                current = redirectTarget(current, fetched)
            }
        }
        throw ExtractionError.PermanentError("Too many redirects for $start")
    }

    private fun execute(url: HttpUrl): Response {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", DEEP_READER_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()
        return try {
            httpClient.newCall(request).execute()
        } catch (error: IOException) {
            throw ExtractionError.TemporaryError("Fetching $url failed", error)
        }
    }

    private fun redirectTarget(from: HttpUrl, response: Response): HttpUrl {
        val location = response.header("Location")
            ?: throw ExtractionError.PermanentError("Redirect from $from has no target")
        return from.resolve(location)
            ?: throw ExtractionError.PermanentError("Redirect from $from points outside http")
    }

    private fun readPage(url: HttpUrl, response: Response): FetchedPage {
        if (response.code !in 200..299) throw pageStatusError(url, response.code)
        return FetchedPage(url, parseDocument(url, readBody(url, response)))
    }

    private fun readBody(url: HttpUrl, response: Response): PageBody {
        val body = response.body ?: throw ExtractionError.PermanentError("Response from $url has no body")
        val bytes = body.readLimited(MAX_BODY_BYTES)
            ?: throw ExtractionError.PermanentError("Response from $url exceeds $MAX_BODY_BYTES bytes")
        return PageBody(bytes, body.contentType()?.charset())
    }

    private fun parseDocument(url: HttpUrl, body: PageBody): Document = try {
        Jsoup.parse(ByteArrayInputStream(body.bytes), body.charset?.name(), url.toString())
    } catch (error: IOException) {
        throw ExtractionError.PermanentError("HTML from $url could not be parsed", error)
    }

    private fun pageStatusError(url: HttpUrl, status: Int): ExtractionError = if (status == 429 || status >= 500) {
        ExtractionError.TemporaryError("$url returned HTTP $status")
    } else {
        ExtractionError.PermanentError("$url returned HTTP $status")
    }

    private fun parse(page: FetchedPage): ExtractedArticle {
        val article = Readability4J(page.url.toString(), page.document).parse()
        val text = article.articleContent?.let(::htmlToText).orEmpty()
        if (text.isBlank()) {
            throw ExtractionError.PermanentError("Article content could not be extracted from ${page.url}")
        }
        return ExtractedArticle(
            title = article.title?.trim().orEmpty().ifBlank { page.document.title() },
            author = article.byline?.trim().orEmpty(),
            lang = page.document.selectFirst("html")?.attr("lang").orEmpty(),
            canonicalUrl = canonicalUrl(page),
            text = text
        )
    }

    /** The declared canonical URL, or the final request URL when none is declared. */
    private fun canonicalUrl(page: FetchedPage): String {
        val link = page.document.selectFirst("link[rel=canonical]")?.absUrl("href")
        if (!link.isNullOrBlank()) return link
        val ogUrl = page.document.selectFirst("meta[property=og:url]")?.attr("content")
        if (!ogUrl.isNullOrBlank()) {
            return page.url.resolve(ogUrl)?.toString() ?: ogUrl
        }
        return page.url.toString()
    }
}

/** One fetched page and its final URL after redirects. */
private class FetchedPage(val url: HttpUrl, val document: Document)

/** A response body read within the size limit, with its declared charset. */
private class PageBody(val bytes: ByteArray, val charset: Charset?)

/** Block tags that start a new line in the extracted body. */
private val BLOCK_TAGS = setOf(
    "address", "article", "aside", "blockquote", "br", "dd", "div", "dl", "dt",
    "figcaption", "figure", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header",
    "hr", "li", "main", "nav", "ol", "p", "pre", "section", "table", "td", "th",
    "tr", "ul"
)

private val BLANK_RUN_REGEX = Regex("\\n{3,}")
private val NO_SPACE_BEFORE_PUNCTUATION = setOf(
    ',', '.', ';', ':', '!', '?', ')', ']', '}', '"', '\'', '\u2019', '\u201D', '\u00BB'
)

/** Renders the article body as paragraphs of plain text. */
internal fun htmlToText(content: Element): String {
    val out = StringBuilder()
    appendText(content, out)
    val lines = out.toString().split('\n').map { it.trim() }
    return BLANK_RUN_REGEX.replace(lines.joinToString("\n"), "\n\n").trim()
}

private fun appendText(element: Element, out: StringBuilder) {
    for (node in element.childNodes()) {
        when (node) {
            is TextNode -> appendTextNode(node, out)
            is Element -> {
                val block = node.tagName() in BLOCK_TAGS
                if (block) out.append('\n')
                appendText(node, out)
                if (block) out.append('\n')
            }
        }
    }
}

private fun appendTextNode(node: TextNode, out: StringBuilder) {
    val raw = node.text()
    if (raw.isBlank()) {
        out.append(' ')
        return
    }
    if (needsInlineSpace(out, raw)) {
        out.append(' ')
    }
    out.append(raw)
}

private fun needsInlineSpace(out: StringBuilder, next: String): Boolean {
    if (out.isEmpty()) return false
    if (out.last().isWhitespace()) return false
    if (next.first().isWhitespace()) return false
    return next.first() !in NO_SPACE_BEFORE_PUNCTUATION
}

private const val MAX_BODY_BYTES: Long = 10L * 1024 * 1024

private const val MAX_REDIRECTS = 10

private const val REQUEST_TIMEOUT_SECONDS = 30L
