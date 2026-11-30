package ru.tinyops.deepreader.data.audio

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig

class AudioTranscriptionClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: AudioTranscriptionClient
    private val pauses = mutableListOf<Long>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val httpClient = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByName(LOOPBACK))
            })
            .readTimeout(TEST_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
        client = AudioTranscriptionClient(httpClient, DeepReaderJson, { millis -> pauses += millis })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun endpointsFollowTheConfiguredBaseUrl() {
        assertEquals(
            "https://api.openai.com/v1/audio/transcriptions",
            resolveTranscriptionEndpoint("https://api.openai.com/v1")
        )
        assertEquals(
            "https://api.openai.com/v1/audio/transcriptions",
            resolveTranscriptionEndpoint("  https://api.openai.com/v1/  ")
        )
        assertEquals(
            "https://api.openai.com/v1/audio/transcriptions",
            resolveTranscriptionEndpoint("https://api.openai.com/v1/audio/transcriptions")
        )
        assertEquals(
            "https://api.openai.com/v1/audio/transcriptions",
            resolveTranscriptionEndpoint("https://api.openai.com/v1/audio/transcriptions/")
        )
    }

    @Test
    fun aBlankBaseUrlIsRejected() {
        assertFailsWith<AudioTranscriptionError.ProviderError> { resolveTranscriptionEndpoint("   ") }
        assertFailsWith<AudioTranscriptionError.ProviderError> { resolveTranscriptionEndpoint("https:///") }
        assertFailsWith<AudioTranscriptionError.ProviderError> { resolveTranscriptionEndpoint("not-a-url") }
    }

    @Test
    fun silentChunkReturnsEmptySegmentsInsteadOfFailing() = runTest {
        server.enqueue(jsonResponse("""{"text":"","segments":[]}"""))

        val transcript = transcribe(audioConfig())

        assertEquals("", transcript.text)
        assertTrue(transcript.segments.isEmpty())
    }

    @Test
    fun unexpectedJsonObjectFailsWithoutLeakingRawPayload() = runTest {
        server.enqueue(jsonResponse("""{"status":"error","detail":"secret-transcript-snippet"}"""))

        val error = assertFailsWith<AudioTranscriptionError.ProviderError> { transcribe(audioConfig()) }

        assertNull(error.cause)
        assertFalse(error.message.orEmpty().contains("secret-transcript-snippet"))
    }

    @Test
    fun transcribeChunkFileStreamsFromDisk() = runTest {
        server.enqueue(verboseResponse())
        val chunkFile = File.createTempFile("chunk_stream_", ".mp3").apply {
            writeBytes(audioBytes)
            deleteOnExit()
        }

        val transcript = client.transcribeChunkFile(
            config = audioConfig(),
            audioFile = chunkFile,
            chunkDurationSec = CHUNK_DURATION_SEC
        )

        assertEquals("Hello world. Second part.", transcript.text)
        val body = nextRequestBody()
        assertTrue(body.contains("filename=\"${chunkFile.name}\""))
    }

    @Test
    fun testConnectionRejectsMalformedUrlAndInvalidKeyWithoutCrashing() = runTest {
        val urlResult = client.testConnection(audioConfig(baseUrl = "https:///"))
        assertTrue(urlResult is TestConnectionResult.Error)

        val keyResult = client.testConnection(audioConfig(apiKey = "sk-bad\nheader"))
        assertTrue(keyResult is TestConnectionResult.Error)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun openRouterConnectionTestFallsBackToInlineAudioOn415() = runTest {
        server.enqueue(MockResponse().setResponseCode(415))
        server.enqueue(jsonResponse("""{"text":""}"""))

        val result = client.testConnection(audioConfig(baseUrl = openRouterBaseUrl()))

        assertEquals(TestConnectionResult.Ok, result)
        assertEquals(2, server.requestCount)
        nextRequest()
        val fallback = nextRequest()
        assertTrue(fallback.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        val body = fallback.body.readUtf8()
        assertTrue(body.contains("\"input_audio\""))
        assertTrue(body.contains("\"format\":\"wav\""))
    }

    @Test
    fun coroutineCancellationCancelsInFlightHttpRequest() = runBlocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = async(Dispatchers.IO) {
            client.transcribeChunk(audioConfig(), audioBytes, CHUNK_DURATION_SEC)
        }
        server.takeRequest(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)

        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertFailsWith<CancellationException> { job.await() }
    }

    @Test
    fun aRequestTargetsTheEndpointBelowTheBaseUrl() = runTest {
        server.enqueue(verboseResponse())

        transcribe(audioConfig(baseUrl = server.url("/v1").toString()))

        assertEquals("/v1/audio/transcriptions", nextRequest().path)
    }

    @Test
    fun aTrailingSlashDoesNotDoubleTheEndpointSeparator() = runTest {
        server.enqueue(verboseResponse())

        transcribe(audioConfig(baseUrl = server.url("/v1/").toString()))

        assertEquals("/v1/audio/transcriptions", nextRequest().path)
    }

    @Test
    fun aBaseUrlWithTheEndpointIsKeptAsIs() = runTest {
        server.enqueue(verboseResponse())

        transcribe(audioConfig(baseUrl = server.url("/audio/transcriptions").toString()))

        assertEquals("/audio/transcriptions", nextRequest().path)
    }

    @Test
    fun aVerboseAnswerIsMappedToChunkSegments() = runTest {
        server.enqueue(verboseResponse())

        val transcript = transcribe(audioConfig(language = "en"), prompt = "previous tail")

        assertEquals("Hello world. Second part.", transcript.text)
        assertEquals(2, transcript.segments.size)
        assertEquals(0.0, transcript.segments[0].startSec)
        assertEquals(4.5, transcript.segments[0].endSec)
        assertEquals("Hello world.", transcript.segments[0].text)
        assertEquals(9.25, transcript.segments[1].endSec)
        val request = nextRequest()
        assertEquals("Bearer $TEST_API_KEY", request.getHeader("Authorization"))
        assertNull(request.getHeader("X-Title"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("name=\"model\""))
        assertTrue(body.contains(TEST_MODEL))
        assertTrue(body.contains("name=\"file\"; filename=\"chunk_000.mp3\""))
        assertTrue(body.contains("audio/mpeg"))
        assertTrue(body.contains("verbose_json"))
        assertTrue(body.contains("name=\"timestamp_granularities[]\""))
        assertTrue(body.contains("name=\"language\""))
        assertTrue(body.contains("previous tail"))
    }

    @Test
    fun anAutoLanguageIsLeftOutOfTheRequest() = runTest {
        server.enqueue(verboseResponse())

        transcribe(audioConfig(language = AudioTranscriptionConfig.LANGUAGE_AUTO))

        assertFalse(nextRequestBody().contains("name=\"language\""))
    }

    @Test
    fun aRejectedVerboseFormatFallsBackToPlainJson() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"unsupported"}}"""))
        server.enqueue(jsonResponse("""{"text":"Fallback text"}"""))

        val transcript = transcribe(audioConfig(), durationSec = 42.5)

        assertEquals("Fallback text", transcript.text)
        assertEquals(1, transcript.segments.size)
        assertEquals(0.0, transcript.segments[0].startSec)
        assertEquals(42.5, transcript.segments[0].endSec)
        assertEquals(2, server.requestCount)
        assertTrue(nextRequestBody().contains("verbose_json"))
        val fallbackBody = nextRequestBody()
        assertTrue(fallbackBody.contains("json"))
        assertFalse(fallbackBody.contains("verbose_json"))
        assertFalse(fallbackBody.contains("timestamp_granularities"))
        assertTrue(pauses.isEmpty())
    }

    @Test
    fun anUnprocessableVerboseFormatFallsBackToPlainJson() = runTest {
        server.enqueue(MockResponse().setResponseCode(422))
        server.enqueue(jsonResponse("""{"text":"Second shape"}"""))

        val transcript = transcribe(audioConfig())

        assertEquals("Second shape", transcript.text)
        assertTrue(nextRequestBody().contains("timestamp_granularities"))
        val fallbackBody = nextRequestBody()
        assertFalse(fallbackBody.contains("timestamp_granularities"))
        assertFalse(fallbackBody.contains("verbose_json"))
    }

    @Test
    fun aRejectedPlainJsonRequestFailsPermanently() = runTest {
        server.enqueue(MockResponse().setResponseCode(400))
        server.enqueue(MockResponse().setResponseCode(400))

        val error = assertFailsWith<AudioTranscriptionError.ProviderError> { transcribe(audioConfig()) }

        assertEquals(400, error.httpStatus)
        assertEquals(2, server.requestCount)
        assertTrue(pauses.isEmpty())
    }

    @Test
    fun aKeylessProviderSendsNoAuthorizationHeader() = runTest {
        server.enqueue(verboseResponse())

        transcribe(audioConfig(apiKey = ""))

        assertNull(nextRequest().getHeader("Authorization"))
    }

    @Test
    fun openRouterRequestsIdentifyTheApplication() = runTest {
        server.enqueue(verboseResponse())

        transcribe(audioConfig(baseUrl = openRouterBaseUrl()))

        val request = nextRequest()
        assertEquals("Deep Reader", request.getHeader("X-Title"))
        assertEquals("Bearer $TEST_API_KEY", request.getHeader("Authorization"))
    }

    @Test
    fun openRouterFallsBackToInlineInputAudio() = runTest {
        server.enqueue(MockResponse().setResponseCode(415))
        server.enqueue(MockResponse().setResponseCode(415))
        server.enqueue(jsonResponse("""{"text":"Inline text"}"""))

        val transcript = transcribe(audioConfig(baseUrl = openRouterBaseUrl()), durationSec = 12.0)

        assertEquals("Inline text", transcript.text)
        assertEquals(0.0, transcript.segments.single().startSec)
        assertEquals(12.0, transcript.segments.single().endSec)
        assertEquals(3, server.requestCount)
        nextRequestBody()
        nextRequestBody()
        val request = nextRequest()
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        assertEquals("Deep Reader", request.getHeader("X-Title"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"input_audio\""))
        assertTrue(body.contains("\"model\":\"$TEST_MODEL\""))
        assertTrue(body.contains("\"format\":\"mp3\""))
        assertTrue(body.contains(Base64.getEncoder().encodeToString(audioBytes)))
    }

    @Test
    fun largeChunksSkipTheInlineInputAudioFallback() = runTest {
        server.enqueue(MockResponse().setResponseCode(415))
        server.enqueue(MockResponse().setResponseCode(415))

        val error = assertFailsWith<AudioTranscriptionError.ProviderError> {
            transcribe(
                config = audioConfig(baseUrl = openRouterBaseUrl()),
                audio = ByteArray(TEN_MEGABYTES + 1),
                durationSec = 5.0
            )
        }

        assertEquals(415, error.httpStatus)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aRateLimitIsRetriedAfterTheAdvertisedDelay() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))
        server.enqueue(verboseResponse())

        val transcript = transcribe(audioConfig())

        assertEquals("Hello world. Second part.", transcript.text)
        assertEquals(listOf(1_000L), pauses)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun serverErrorsAreRetriedWithExponentialBackoff() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(verboseResponse())

        transcribe(audioConfig())

        assertEquals(listOf(2_000L, 6_000L), pauses)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun transportFailuresAreRetried() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(verboseResponse())

        transcribe(audioConfig())

        assertEquals(listOf(2_000L), pauses)
    }

    @Test
    fun retriesRunOutAfterThreeAttempts() = runTest {
        repeat(4) { server.enqueue(MockResponse().setResponseCode(500)) }

        val error = assertFailsWith<AudioTranscriptionError.ProviderError> { transcribe(audioConfig()) }

        assertEquals(500, error.httpStatus)
        assertEquals(listOf(2_000L, 6_000L, 18_000L), pauses)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun aRejectedKeyFailsWithoutRetry() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))

        assertFailsWith<AudioTranscriptionError.Unauthorized> { transcribe(audioConfig()) }

        assertEquals(1, server.requestCount)
        assertTrue(pauses.isEmpty())
    }

    @Test
    fun aMissingModelFailsWithoutRetry() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        assertFailsWith<AudioTranscriptionError.ModelNotFound> { transcribe(audioConfig()) }

        assertEquals(1, server.requestCount)
        assertTrue(pauses.isEmpty())
    }

    @Test
    fun anOversizedChunkFailsWithoutRetry() = runTest {
        server.enqueue(MockResponse().setResponseCode(413))

        assertFailsWith<AudioTranscriptionError.PayloadTooLarge> { transcribe(audioConfig()) }

        assertEquals(1, server.requestCount)
        assertTrue(pauses.isEmpty())
    }

    @Test
    fun aSilentWavCarriesAValidHeader() {
        val wav = SilentWavGenerator.silentWav()
        val buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(44 + 6_400, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(wav.size - 8, buffer.getInt(4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(1, buffer.getShort(22).toInt())
        assertEquals(16_000, buffer.getInt(24))
        assertEquals(16, buffer.getShort(34).toInt())
        assertEquals(6_400, buffer.getInt(40))
    }

    @Test
    fun aConnectionTestUploadsASilentWav() = runTest {
        server.enqueue(jsonResponse("""{"text":""}"""))

        val result = client.testConnection(audioConfig())

        assertEquals(TestConnectionResult.Ok, result)
        val request = nextRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/audio/transcriptions", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("name=\"file\"; filename=\"silence.wav\""))
        assertTrue(body.contains("audio/wav"))
        assertTrue(body.contains("RIFF"))
        assertTrue(body.contains("WAVE"))
        assertFalse(body.contains("timestamp_granularities"))
    }

    @Test
    fun aRejectedKeyIsReportedByTheConnectionTest() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))

        assertEquals(TestConnectionResult.Unauthorized, client.testConnection(audioConfig()))
    }

    @Test
    fun aMissingModelIsReportedByTheConnectionTest() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        assertEquals(TestConnectionResult.ModelNotFound, client.testConnection(audioConfig()))
    }

    @Test
    fun anUnreachableHostIsReportedByTheConnectionTest() = runTest {
        val port = ServerSocket(0).use { it.localPort }

        val result = client.testConnection(audioConfig(baseUrl = "http://127.0.0.1:$port/v1"))

        assertEquals(TestConnectionResult.Unreachable, result)
    }

    @Test
    fun otherConnectionFailuresCarryTheStatus() = runTest {
        server.enqueue(MockResponse().setResponseCode(400))

        assertEquals(
            TestConnectionResult.Error("The provider returned HTTP 400"),
            client.testConnection(audioConfig())
        )
        assertEquals(1, server.requestCount)
    }

    private fun audioConfig(
        baseUrl: String = server.url("/v1").toString(),
        model: String = TEST_MODEL,
        apiKey: String = TEST_API_KEY,
        language: String = "en"
    ): AudioTranscriptionConfig = AudioTranscriptionConfig(
        baseUrl = baseUrl,
        model = model,
        apiKey = apiKey,
        language = language
    )

    @Test
    fun untimedMultiSentenceResponseSplitsIntoTimedSegments() = runTest {
        server.enqueue(MockResponse().setResponseCode(400))
        val text = "First sentence here. Second sentence follows. Third sentence ends."
        server.enqueue(jsonResponse("""{"text":"$text"}"""))

        val transcript = transcribe(audioConfig(), durationSec = 90.0)

        assertEquals(3, transcript.segments.size)
        assertEquals(0.0, transcript.segments.first().startSec)
        assertEquals(90.0, transcript.segments.last().endSec)
        assertTrue(transcript.segments[1].startSec > 0.0)
        assertTrue(transcript.segments[2].startSec > transcript.segments[1].startSec)
    }

    @Test
    fun untimedQuotedSentencesSplitWithoutDroppingPunctuation() {
        val segments = splitUntimedText("First sentence! \"Second sentence?\" Third sentence…", 30.0)

        assertEquals(listOf("First sentence!", "\"Second sentence?\"", "Third sentence…"), segments.map { it.text })
    }

    private suspend fun transcribe(
        config: AudioTranscriptionConfig = audioConfig(),
        audio: ByteArray = audioBytes,
        durationSec: Double = CHUNK_DURATION_SEC,
        prompt: String? = null
    ): AudioChunkTranscript = client.transcribeChunk(
        config = config,
        audio = audio,
        chunkDurationSec = durationSec,
        prompt = prompt,
        fileName = "chunk_000.mp3"
    )

    private fun openRouterBaseUrl(): String = "http://openrouter.ai:${server.port}/api/v1"

    private fun nextRequest(): RecordedRequest =
        requireNotNull(server.takeRequest(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "No request reached the server" }

    private fun nextRequestBody(): String = nextRequest().body.readUtf8()

    private fun jsonResponse(body: String, code: Int = 200): MockResponse = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun verboseResponse(): MockResponse = jsonResponse(
        buildJsonObject {
            put("text", " Hello world. Second part.")
            putJsonArray("segments") {
                addJsonObject {
                    put("start", 0.0)
                    put("end", 4.5)
                    put("text", " Hello world.")
                }
                addJsonObject {
                    put("start", 4.5)
                    put("end", 9.25)
                    put("text", " Second part.")
                }
            }
        }.toString()
    )

    private companion object {
        const val TEST_MODEL = "whisper-large-v3"
        const val TEST_API_KEY = "sk-test-1234"
        const val CHUNK_DURATION_SEC = 30.0
        const val LOOPBACK = "127.0.0.1"
        const val TEST_READ_TIMEOUT_SECONDS = 5L
        const val TEST_TIMEOUT_SECONDS = 5L
        const val TEN_MEGABYTES = 10 * 1024 * 1024
        val audioBytes: ByteArray = "fake-mp3-payload".toByteArray()
    }
}
