package ru.tinyops.deepreader.data.audio

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.transcript.TranscriptSegment
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig

class TranscriptOutlinerTest {
    private lateinit var server: MockWebServer
    private lateinit var outliner: TranscriptOutliner

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        outliner = TranscriptOutliner(OkHttpClient.Builder().retryOnConnectionFailure(false).build(), DeepReaderJson)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun endpointsFollowTheConfiguredBaseUrl() {
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            resolveChatEndpoint("https://openrouter.ai/api/v1")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            resolveChatEndpoint("https://openrouter.ai/api/v1/audio/transcriptions")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            resolveChatEndpoint("https://openrouter.ai/api/v1/chat/completions/")
        )
    }

    @Test
    fun anOutlineRequestCarriesTheModelKeyAndTranscript() = runTest {
        server.enqueue(sectionsAnswer(0 to "Opening", 120 to "Memory Layout", 300 to "Fragmentation"))

        val chapters = outliner.outline(config(), "Memory allocators", segments(), durationSeconds = 600)

        assertEquals(listOf("Opening", "Memory Layout", "Fragmentation"), chapters.map { it.title })
        assertEquals(listOf(0.0, 120.0, 300.0), chapters.map { it.startSec })
        assertEquals(listOf(120.0, 300.0, 600.0), chapters.map { it.endSec })

        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer sk-test", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"model\":\"outline-test\""))
        assertTrue(body.contains("\"json_schema\""))
        assertTrue(body.contains("Memory allocators"))
        assertTrue(body.contains("[0s] Welcome to the show."))
    }

    @Test
    fun aRejectedSchemaFallsBackToJsonObject() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"json_schema unsupported"}"""))
        server.enqueue(sectionsAnswer(0 to "One", 90 to "Two"))

        val chapters = outliner.outline(config(), "", segments(), durationSeconds = 300)

        assertEquals(listOf("One", "Two"), chapters.map { it.title })
        assertEquals(2, server.requestCount)
        val first = server.takeRequest()
        val retry = server.takeRequest()
        assertTrue(first.body.readUtf8().contains("\"json_schema\""))
        assertTrue(retry.body.readUtf8().contains("\"json_object\""))
    }

    @Test
    fun aFailingProviderLeavesTheTranscriptWithoutChapters() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))

        assertTrue(outliner.outline(config(), "", segments(), durationSeconds = 600).isEmpty())
    }

    @Test
    fun aMalformedAnswerLeavesTheTranscriptWithoutChapters() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"not json"}}]}""")
        )

        assertTrue(outliner.outline(config(), "", segments(), durationSeconds = 600).isEmpty())
    }

    @Test
    fun withoutAnOutlineModelNothingIsSent() = runTest {
        val chapters = outliner.outline(config().copy(outlineModel = ""), "", segments(), durationSeconds = 600)

        assertTrue(chapters.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun sectionsAreSortedDeduplicatedAndBoundedToTheTimeline() {
        val chapters = toChapters(
            listOf(
                OutlineSectionDto(300, "Fragmentation"),
                OutlineSectionDto(0, "Opening"),
                OutlineSectionDto(10, "Opening again"),
                OutlineSectionDto(900, "After the end"),
                OutlineSectionDto(120, "  Memory   layout  ")
            ),
            durationSeconds = 600
        )

        assertEquals(listOf("Opening", "Memory layout", "Fragmentation"), chapters.map { it.title })
        assertEquals(listOf(0.0, 120.0, 300.0), chapters.map { it.startSec })
        assertEquals(listOf(120.0, 300.0, 600.0), chapters.map { it.endSec })
    }

    @Test
    fun aSingleSectionIsNotAnOutline() {
        assertTrue(toChapters(listOf(OutlineSectionDto(0, "Opening")), durationSeconds = 600).isEmpty())
    }

    @Test
    fun longTranscriptsAreSplitIntoRequestWindows() {
        val segments = (0 until 40).map { index ->
            TranscriptSegment(index * 10.0, index * 10.0 + 9.0, "x".repeat(1_000))
        }

        val windows = transcriptWindows(segments)

        assertTrue(windows.size > 1)
        assertEquals(segments.size, windows.sumOf { it.size })
    }

    @Test
    fun aRejectedJsonObjectFallsBackToPlainCompletion() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"json_schema unsupported"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"json_object unsupported"}"""))
        server.enqueue(sectionsAnswer(0 to "One", 90 to "Two"))

        val chapters = outliner.outline(config(), "", segments(), durationSeconds = 300)

        assertEquals(listOf("One", "Two"), chapters.map { it.title })
        assertEquals(3, server.requestCount)
        val first = server.takeRequest()
        val second = server.takeRequest()
        val third = server.takeRequest()
        assertTrue(first.body.readUtf8().contains("\"strict\":true"))
        assertTrue(second.body.readUtf8().contains("\"json_object\""))
        assertTrue(!third.body.readUtf8().contains("response_format"))
    }

    @Test
    fun parsesFencedProseFloatAndClockTimestampsAndAlternativeKeys() = runTest {
        val content = """
            Here is the outline:
            ```json
            {
              "chapters": [
                {"start": 0.0, "title": "Opening"},
                {"timestamp": "02:00", "topic": "Memory Layout"},
                {"start_sec": "300s", "name": "Fragmentation"}
              ]
            }
            ```
        """.trimIndent()
        server.enqueue(
            jsonResponse(
                """{"choices":[{"message":{"role":"assistant","content":${DeepReaderJson.encodeToString(content)}}}]}"""
            )
        )

        val chapters = outliner.outline(config(), "Memory allocators", segments(), durationSeconds = 600)

        assertEquals(listOf("Opening", "Memory Layout", "Fragmentation"), chapters.map { it.title })
        assertEquals(listOf(0.0, 120.0, 300.0), chapters.map { it.startSec })
    }

    private fun config(): AudioTranscriptionConfig = AudioTranscriptionConfig(
        baseUrl = server.url("/v1").toString().trimEnd('/'),
        model = "whisper-test",
        outlineModel = "outline-test",
        apiKey = "sk-test"
    )

    private fun segments(): List<TranscriptSegment> = listOf(
        TranscriptSegment(0.0, 4.0, "Welcome to the show."),
        TranscriptSegment(120.0, 124.0, "Memory layout matters."),
        TranscriptSegment(300.0, 304.0, "Fragmentation hurts latency.")
    )

    private fun sectionsAnswer(vararg sections: Pair<Int, String>): MockResponse {
        val items = sections.joinToString(",") { (start, title) ->
            """{"start":$start,"title":"$title"}"""
        }
        val content = """{"sections":[$items]}"""
        return jsonResponse(
            """{"choices":[{"message":{"role":"assistant","content":${DeepReaderJson.encodeToString(content)}}}]}"""
        )
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
