package ru.tinyops.deepreader.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.jsoup.Jsoup
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.MarkdownUsageDao
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalExtractorRouterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: DeepReaderDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var prefs: DevicePrefsStore
    private lateinit var usage: MarkdownUsageDao
    private lateinit var readability: ReadabilityExtractor
    private lateinit var router: LocalExtractorRouter

    private val threadServer = MockWebServer()
    private val markdownServer = MockWebServer()
    private val webServer = MockWebServer()

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            DeepReaderDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        prefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device_prefs.preferences_pb"), scope)
        )
        threadServer.start()
        markdownServer.start()
        webServer.start()

        val client = OkHttpClient()
        val hackerNews = HackerNewsExtractor(client, DeepReaderJson)
            .withBaseUrl(threadServer.url("/api/v1").toString())
        readability = ReadabilityExtractor(client)
        usage = database.markdownUsageDao()
        val chain = ExtractorChain(MarkdownNewExtractor(client, DeepReaderJson), readability, prefs, usage)
        router = LocalExtractorRouter(hackerNews, chain)
        runBlocking {
            prefs.setLocalMarkdownBaseUrl(markdownServer.url("/").toString())
            prefs.setLocalMarkdownDailyLimit(5)
        }
    }

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
        threadServer.shutdown()
        markdownServer.shutdown()
        webServer.shutdown()
    }

    @Test
    fun hackerNewsUrlsNeverFallBackToTheWebExtractors() = runTest {
        threadServer.enqueue(MockResponse().setResponseCode(500))
        markdownServer.enqueue(MockResponse().setResponseCode(200).setBody(markdownBody()))
        webServer.enqueue(htmlResponse())

        val error = assertFailsWith<ExtractionError.TemporaryError> {
            router.extract(THREAD_URL)
        }

        assertTrue(error.retryable)
        assertEquals(1, threadServer.requestCount)
        assertEquals(0, markdownServer.requestCount)
        assertEquals(0, webServer.requestCount)
    }

    @Test
    fun anEmptyThreadIsAPermanentFailure() = runTest {
        threadServer.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id":42,"type":"story","title":"Empty","children":[]}""")
        )

        assertFailsWith<ExtractionError.PermanentError> { router.extract(THREAD_URL) }
    }

    @Test
    fun aThreadIsRenderedAsMarkdownComments() = runTest {
        threadServer.enqueue(MockResponse().setResponseCode(200).setBody(threadBody()))

        val article = router.extract(THREAD_URL)

        assertEquals("Ask HN: Compilers", article.title)
        assertEquals("pg", article.author)
        assertEquals("en", article.lang)
        assertEquals("https://news.ycombinator.com/item?id=42", article.canonicalUrl)
        assertEquals("comments", article.sourceType)
        assertEquals("markdown", article.contentFormat)
        assertTrue(article.text.contains("#### alice"))
        assertTrue(article.text.contains("Hello & welcome"))
    }

    @Test
    fun markdownNewReservesAndSpendsOneUnit() = runTest {
        markdownServer.enqueue(MockResponse().setResponseCode(200).setBody(markdownBody()))

        val article = router.extract(articleUrl())

        assertEquals("Markdown Title", article.title)
        assertEquals("https://example.com/converted", article.canonicalUrl)
        assertTrue(article.text.contains("First paragraph of the converted page"))
        assertEquals(1, usage.get(today())?.unitsUsed)
        assertEquals(0, webServer.requestCount)
    }

    @Test
    fun aFailedConversionIsRefundedAndFallsBackToReadability() = runTest {
        for (status in listOf(429, 500)) {
            markdownServer.enqueue(MockResponse().setResponseCode(status))
            webServer.enqueue(htmlResponse())

            val article = router.extract(articleUrl("/article/$status"))

            assertEquals("How Compilers Work", article.title)
        }

        assertEquals(0, usage.get(today())?.unitsUsed)
        assertEquals(2, markdownServer.requestCount)
        assertEquals(2, webServer.requestCount)
    }

    @Test
    fun anExhaustedBudgetSkipsTheConversionService() = runTest {
        prefs.setLocalMarkdownDailyLimit(1)
        markdownServer.enqueue(MockResponse().setResponseCode(200).setBody(markdownBody()))
        webServer.enqueue(htmlResponse())

        val converted = router.extract(articleUrl("/first"))
        val local = router.extract(articleUrl("/second"))

        assertEquals("Markdown Title", converted.title)
        assertEquals("How Compilers Work", local.title)
        assertEquals(1, markdownServer.requestCount)
        assertEquals(1, usage.get(today())?.unitsUsed)
    }

    @Test
    fun aDisabledConversionServiceIsNeverCalled() = runTest {
        prefs.setLocalMarkdownNewEnabled(false)
        webServer.enqueue(htmlResponse())

        val article = router.extract(articleUrl())

        assertEquals("How Compilers Work", article.title)
        assertEquals(0, markdownServer.requestCount)
        assertNull(usage.get(today()))
    }

    @Test
    fun readabilityExtractsTheCanonicalUrlAndParagraphs() = runTest {
        webServer.enqueue(htmlResponse())

        val article = readability.extract(webServer.url("/post").toString())

        assertEquals("https://example.com/canonical/compilers", article.canonicalUrl)
        assertEquals("How Compilers Work", article.title)
        assertEquals("Jane Doe", article.author)
        assertEquals("en", article.lang)
        assertTrue(article.text.contains("A compiler turns source code"))
        assertTrue(article.text.contains("The final stage emits instructions"))
        assertTrue(article.text.contains("\n\n"))
    }

    @Test
    fun readabilityRejectsABodyOverTheLimit() = runTest {
        val oversized = ByteArray(10 * 1024 * 1024 + 1) { 'a'.code.toByte() }
        webServer.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(oversized)))

        assertFailsWith<ExtractionError.PermanentError> {
            readability.extract(webServer.url("/huge").toString())
        }
    }

    @Test
    fun readabilityRejectsANonHttpUrl() = runTest {
        assertFailsWith<ExtractionError.PermanentError> {
            readability.extract("file:///etc/hosts")
        }
    }

    @Test
    fun suspectMarkdownFallsBackToReadabilityAndRefundsUnit() = runTest {
        markdownServer.enqueue(MockResponse().setResponseCode(200).setBody(suspectMenuMarkdownBody()))
        webServer.enqueue(htmlResponse())

        val article = router.extract(articleUrl("/menu"))

        assertEquals("How Compilers Work", article.title)
        assertTrue(article.text.contains("A compiler turns source code"))
        assertEquals(0, usage.get(today())?.unitsUsed)
        assertEquals(1, markdownServer.requestCount)
        assertEquals(1, webServer.requestCount)
    }

    @Test
    fun suspectMarkdownStaysWhenReadabilityFails() = runTest {
        markdownServer.enqueue(MockResponse().setResponseCode(200).setBody(suspectMenuMarkdownBody()))
        webServer.enqueue(MockResponse().setResponseCode(500))

        val article = router.extract(articleUrl("/menu-fail"))

        assertEquals("Menu Dump", article.title)
        assertEquals(1, usage.get(today())?.unitsUsed)
        assertEquals(1, markdownServer.requestCount)
        assertEquals(1, webServer.requestCount)
    }

    @Test
    fun suspectMarkdownStaysWhenReadabilityIsWeaker() = runTest {
        val truncatedLong = buildString {
            append("This is a real sentence about compilers. ")
            append("This second sentence explains parsing and lexical analysis clearly. ")
            append("Another sentence discusses optimization passes in detail. ")
            append("Then the text continues with more words about registers and memory and finally cuts")
        }
        markdownServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                buildJsonObject {
                    put("success", true)
                    put("url", "https://example.com/truncated")
                    put("title", "Truncated Article")
                    put("content", truncatedLong)
                    put("method", "browser")
                }.toString()
            )
        )
        webServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html><body><article><p>Too short.</p></article></body></html>")
        )

        val article = router.extract(articleUrl("/weaker"))

        assertEquals("Truncated Article", article.title)
        assertEquals(1, usage.get(today())?.unitsUsed)
        assertEquals(1, markdownServer.requestCount)
        assertEquals(1, webServer.requestCount)
    }

    @Test
    fun readabilitySpacesAdjacentInlineElementsWithoutLeadingPunctuationSpace() {
        val links = Jsoup.parseBodyFragment("<a>Books</a><a>Movies</a><a>Series</a>").body()
        assertEquals("Books Movies Series", htmlToText(links))

        val punctuated = Jsoup.parseBodyFragment("<a>Word</a>, <a>Next</a>.").body()
        assertEquals("Word, Next.", htmlToText(punctuated))

        val blocks = Jsoup.parseBodyFragment("<p>First paragraph.</p><p>Second paragraph.</p>").body()
        assertEquals("First paragraph.\n\nSecond paragraph.", htmlToText(blocks))
    }

    private fun suspectMenuMarkdownBody(): String = buildJsonObject {
        put("success", true)
        put("url", "https://example.com/menu")
        put("title", "Menu Dump")
        put(
            "content",
            "[Books](/books)[Movies](/movies)[Series](/series)[Games](/games)" +
                "[Comics](/comics)[Music](/music)[Podcasts](/podcasts)[Reviews](/reviews)"
        )
        put("method", "auto")
    }.toString()

    private fun today(): String = LocalDate.now(ZoneOffset.UTC).toString()

    private fun articleUrl(path: String = "/article"): String = webServer.url(path).toString()

    private fun htmlResponse(): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "text/html; charset=utf-8")
        .setBody(HTML_PAGE)

    private fun markdownBody(): String = buildJsonObject {
        put("success", true)
        put("url", "https://example.com/converted")
        put("title", "Markdown Title")
        put(
            "content",
            "# Markdown Title\n\nFirst paragraph of the converted page.\n\nSecond paragraph."
        )
        put("method", "auto")
    }.toString()

    private fun threadBody(): String = """
        {
          "id": 42,
          "type": "story",
          "author": "pg",
          "title": "Ask HN: Compilers",
          "url": "https://example.com/compilers",
          "points": 120,
          "children": [
            {
              "id": 43,
              "type": "comment",
              "author": "alice",
              "text": "<p>Hello &amp; welcome to the discussion.</p>",
              "children": []
            }
          ]
        }
    """.trimIndent()

    private companion object {
        const val THREAD_URL = "https://news.ycombinator.com/item?id=42"

        val HTML_PAGE = """
            <!doctype html>
            <html lang="en">
            <head>
              <title>How Compilers Work</title>
              <meta name="author" content="Jane Doe">
              <link rel="canonical" href="https://example.com/canonical/compilers">
            </head>
            <body>
              <nav><a href="/">Home</a></nav>
              <article>
                <h1>How Compilers Work</h1>
                <p>A compiler turns source code into a program a machine can run. The first stage
                reads the text and checks it against the grammar of the language. Errors in the
                syntax stop the process before any output is produced.</p>
                <p>The second stage lowers the checked program into an intermediate form.
                Optimizations happen here: dead code is removed, constants are folded, and loops
                are simplified. A good optimizer keeps the meaning of the program intact.</p>
                <p>The final stage emits instructions for the target machine. Register allocation
                decides which values stay in processor registers and which ones go to memory. The
                result is an executable file the operating system can load.</p>
              </article>
              <footer>Copyright notice</footer>
            </body>
            </html>
        """.trimIndent()
    }
}
