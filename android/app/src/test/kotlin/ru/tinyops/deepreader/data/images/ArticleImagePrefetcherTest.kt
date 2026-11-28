package ru.tinyops.deepreader.data.images

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArticleImagePrefetcherTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var store: DevicePrefsStore

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        store = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun skipsImagesWhenPrefetchIsDisabled() = runTest {
        store.setPrefetchImages(false)
        val fetcher = RecordingFetcher()

        prefetcher(fetcher).prefetchForArticle(markdownWithImages(3), ContentFormat.MARKDOWN)

        assertEquals(0, fetcher.requests.get())
    }

    @Test
    fun skipsImagesOnMeteredNetworksWhenWifiOnly() = runTest {
        store.setPrefetchImagesWifiOnly(true)
        val fetcher = RecordingFetcher()
        val monitor = FakeNetworkMonitor(metered = true)

        prefetcher(fetcher, monitor).prefetchForArticle(markdownWithImages(2), ContentFormat.MARKDOWN)

        assertEquals(0, fetcher.requests.get())
    }

    @Test
    fun prefetchesOnUnmeteredNetworksWhenWifiOnly() = runTest {
        store.setPrefetchImagesWifiOnly(true)
        val fetcher = RecordingFetcher()

        prefetcher(fetcher, FakeNetworkMonitor(metered = false))
            .prefetchForArticle(markdownWithImages(2), ContentFormat.MARKDOWN)

        assertEquals(2, fetcher.requests.get())
    }

    @Test
    fun ignoresPlainTextContent() = runTest {
        val fetcher = RecordingFetcher()

        prefetcher(fetcher).prefetchForArticle(markdownWithImages(2), ContentFormat.PLAIN)

        assertEquals(0, fetcher.requests.get())
    }

    @Test
    fun prefetchesEachDistinctUrlOnce() = runTest {
        val fetcher = RecordingFetcher()
        val text = """
            ![one](https://example.com/one.png)
            ![one again](https://example.com/one.png)
            ![two](https://example.com/two.png)
        """.trimIndent()

        prefetcher(fetcher).prefetchForArticle(text, ContentFormat.MARKDOWN)

        assertEquals(setOf("https://example.com/one.png", "https://example.com/two.png"), fetcher.urls.toSet())
    }

    @Test
    fun limitsParallelRequestsToThree() = runTest {
        val fetcher = ConcurrencyFetcher()

        prefetcher(fetcher).prefetchForArticle(markdownWithImages(8), ContentFormat.MARKDOWN)

        assertEquals(8, fetcher.requests.get())
        assertEquals(3, fetcher.maxConcurrent.get())
    }

    @Test
    fun ignoresOversizedAndFailedImages() = runTest {
        val fetcher = RecordingFetcher(
            failures = mapOf(
                "https://example.com/oversized.png" to IOException("image exceeds the size limit"),
                "https://example.com/not-found.png" to IOException("HTTP 404"),
                "https://example.com/timeout.png" to IOException("timeout")
            )
        )

        prefetcher(fetcher).prefetchForArticle(
            """
                ![ok](https://example.com/ok.png)
                ![large](https://example.com/oversized.png)
                ![missing](https://example.com/not-found.png)
                ![slow](https://example.com/timeout.png)
            """.trimIndent(),
            ContentFormat.MARKDOWN
        )

        assertEquals(4, fetcher.requests.get())
        assertTrue("https://example.com/ok.png" in fetcher.urls)
    }

    @Test
    fun sizeInterceptorRejectsOversizedResponses() {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setBody("x".repeat(64)))
            val client = OkHttpClient.Builder()
                .addInterceptor(ArticleImageSizeInterceptor(16))
                .build()
            val request = Request.Builder().url(server.url("/large.png")).build()

            assertFailsWith<IOException> { client.newCall(request).execute().close() }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sizeInterceptorPassesSmallResponses() {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setBody("tiny"))
            val client = OkHttpClient.Builder()
                .addInterceptor(ArticleImageSizeInterceptor(16))
                .build()
            val request = Request.Builder().url(server.url("/small.png")).build()

            client.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("tiny", response.body?.string())
            }
        } finally {
            server.shutdown()
        }
    }

    private fun prefetcher(
        fetcher: ArticleImageFetcher,
        monitor: FakeNetworkMonitor = FakeNetworkMonitor()
    ): ArticleImagePrefetcher = ArticleImagePrefetcher(store, monitor, fetcher)

    private fun markdownWithImages(count: Int): String = (1..count).joinToString("\n") { index ->
        "![image $index](https://example.com/$index.png)"
    }

    private class RecordingFetcher(
        private val failures: Map<String, IOException> = emptyMap()
    ) : ArticleImageFetcher {
        val requests = AtomicInteger()
        val urls = mutableListOf<String>()

        override suspend fun fetch(url: String) {
            requests.incrementAndGet()
            urls += url
            failures[url]?.let { throw it }
        }
    }

    private class ConcurrencyFetcher : ArticleImageFetcher {
        val requests = AtomicInteger()
        val concurrent = AtomicInteger()
        val maxConcurrent = AtomicInteger()

        override suspend fun fetch(url: String) {
            requests.incrementAndGet()
            val active = concurrent.incrementAndGet()
            maxConcurrent.updateAndGet { maxOf(it, active) }
            delay(10)
            concurrent.decrementAndGet()
        }
    }
}
