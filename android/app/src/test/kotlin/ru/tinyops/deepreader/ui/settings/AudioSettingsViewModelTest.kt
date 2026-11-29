package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.viewModelScope
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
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
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.audio.AudioChunkSpec
import ru.tinyops.deepreader.data.audio.AudioExtractionException
import ru.tinyops.deepreader.data.audio.AudioTranscriptionClient
import ru.tinyops.deepreader.data.audio.VideoProbeMetadata
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.audio.YtDlpUpdateResult
import ru.tinyops.deepreader.data.prefs.AudioProviderPreset
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAudioConfigDataStore
import ru.tinyops.deepreader.data.sync.PassThroughCipher

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class AudioSettingsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var scope: CoroutineScope
    private lateinit var whisperServer: MockWebServer
    private lateinit var configStore: EncryptedAudioConfigStore
    private lateinit var extractor: FakeYoutubeAudioExtractor
    private lateinit var viewModel: AudioSettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        configStore = EncryptedAudioConfigStore(
            createEncryptedAudioConfigDataStore(File(tempFolder.root, "audio.pb"), PassThroughCipher, scope)
        )
        whisperServer = MockWebServer().apply { start() }
        extractor = FakeYoutubeAudioExtractor()
        viewModel = AudioSettingsViewModel(
            configStore = configStore,
            audioClient = AudioTranscriptionClient(
                OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
                DeepReaderJson
            ),
            extractor = extractor
        )
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
        scope.cancel()
        whisperServer.shutdown()
    }

    @Test
    fun presetsFillTheEndpointAndModelAndClearKeyWhenOriginChanges() = runBlocking {
        seedConfig(apiKey = "sk-stored", baseUrl = "https://custom.example/v1", model = "custom-model")
        viewModel.onEvent(AudioSettingsEvent.SetApiKey(""))

        viewModel.onEvent(AudioSettingsEvent.ApplyPreset(AudioProviderPreset.OPENAI))

        assertEquals(AudioProviderPreset.OPENAI.baseUrl, viewModel.state.value.form.baseUrl)
        assertEquals(AudioProviderPreset.OPENAI.model, viewModel.state.value.form.model)
        assertEquals(AudioProviderPreset.OPENAI.outlineModel, viewModel.state.value.form.outlineModel)
        assertEquals("", viewModel.state.value.form.apiKey)

        viewModel.saveProvider()

        val stored = configStore.snapshot()
        assertEquals(AudioProviderPreset.OPENAI.baseUrl, stored.baseUrl)
        assertEquals(AudioProviderPreset.OPENAI.model, stored.model)
        assertEquals(AudioProviderPreset.OPENAI.outlineModel, stored.outlineModel)
        assertEquals("", stored.apiKey)
        assertEquals(AudioNotice.SettingsSaved, viewModel.state.value.notice)
    }

    @Test
    fun theOutlineModelIsSavedWithTheProviderAndCanBeCleared() = runBlocking {
        seedConfig(baseUrl = "https://api.openai.com/v1", model = "whisper-1")
        viewModel.onEvent(AudioSettingsEvent.SetOutlineModel(" gpt-4o-mini "))

        viewModel.saveProvider()

        assertEquals("gpt-4o-mini", configStore.snapshot().outlineModel)
        assertEquals("gpt-4o-mini", viewModel.state.value.form.outlineModel)

        viewModel.onEvent(AudioSettingsEvent.SetOutlineModel(""))
        viewModel.saveProvider()

        assertEquals("", configStore.snapshot().outlineModel)
    }

    @Test
    fun savingWithABlankKeyKeepsTheStoredKeyOnSameOriginAndClearKeyRemovesIt() = runBlocking {
        seedConfig(apiKey = "sk-stored", baseUrl = "https://api.openai.com/v1", model = "whisper-1")
        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl("https://api.openai.com/v1"))
        viewModel.onEvent(AudioSettingsEvent.SetModel("whisper-large"))

        viewModel.saveProvider()

        val saved = configStore.snapshot()
        assertEquals("https://api.openai.com/v1", saved.baseUrl)
        assertEquals("whisper-large", saved.model)
        assertEquals("sk-stored", saved.apiKey)
        assertEquals("", viewModel.state.value.form.apiKey)

        viewModel.clearApiKey()

        assertEquals("", configStore.snapshot().apiKey)
        assertNull(viewModel.state.value.form.error)
        assertEquals(AudioNotice.KeyCleared, viewModel.state.value.notice)
    }

    @Test
    fun anInvalidBaseUrlIsRejectedWithoutTouchingTheStoredConfig() = runBlocking {
        seedConfig(apiKey = "sk-stored", baseUrl = "https://api.openai.com/v1", model = "whisper-1")
        val before = configStore.snapshot()
        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl("https:///"))
        viewModel.onEvent(AudioSettingsEvent.SetModel("whisper-1"))

        viewModel.saveProvider()

        assertEquals(AudioProviderFormError.INVALID_BASE_URL, viewModel.state.value.form.error)
        assertEquals(before, configStore.snapshot())

        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl("https://api.openai.com/v1"))
        assertNull(viewModel.state.value.form.error)
    }

    @Test
    fun aBlankModelIsRejected() = runBlocking {
        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl("https://api.openai.com/v1"))
        viewModel.onEvent(AudioSettingsEvent.SetModel(" "))

        viewModel.saveProvider()

        assertEquals(AudioProviderFormError.REQUIRED_FIELDS, viewModel.state.value.form.error)
    }

    @Test
    fun testConnectionMapsEveryProviderAnswer() = runBlocking {
        useServerEndpoint()

        whisperServer.enqueue(MockResponse().setResponseCode(200))
        viewModel.testConnection()
        assertEquals(AudioNotice.ConnectionOk, viewModel.state.value.notice)

        whisperServer.enqueue(MockResponse().setResponseCode(401))
        viewModel.testConnection()
        assertEquals(AudioNotice.ConnectionUnauthorized, viewModel.state.value.notice)

        whisperServer.enqueue(MockResponse().setResponseCode(404))
        viewModel.testConnection()
        assertEquals(AudioNotice.ConnectionModelNotFound, viewModel.state.value.notice)

        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl(UNREACHABLE_BASE_URL))
        viewModel.testConnection()
        assertEquals(AudioNotice.ConnectionUnreachable, viewModel.state.value.notice)

        assertTrue(!viewModel.state.value.testing)
    }

    @Test
    fun testConnectionFallsBackToTheStoredKeyOnlyOnTheSameOrigin() = runBlocking {
        val serverBase = whisperServer.url("/v1").toString().trimEnd('/')
        seedConfig(apiKey = "sk-stored", baseUrl = serverBase)
        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl(serverBase))
        viewModel.onEvent(AudioSettingsEvent.SetModel("whisper-1"))
        viewModel.onEvent(AudioSettingsEvent.SetApiKey(""))
        whisperServer.enqueue(MockResponse().setResponseCode(200))

        viewModel.testConnection()

        val request = whisperServer.takeRequest()
        assertEquals("Bearer sk-stored", request.getHeader("Authorization"))
        assertEquals("/v1/audio/transcriptions", request.path)
        assertEquals(AudioNotice.ConnectionOk, viewModel.state.value.notice)

        seedConfig(apiKey = "sk-openrouter-secret", baseUrl = AudioTranscriptionConfig.DEFAULT_BASE_URL)
        whisperServer.enqueue(MockResponse().setResponseCode(200))

        viewModel.testConnection()

        val crossHostRequest = whisperServer.takeRequest()
        assertNull(crossHostRequest.getHeader("Authorization"))
    }

    @Test
    fun testConnectionRejectsAnInvalidBaseUrlBeforeSending() = runBlocking {
        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl("https:///"))
        viewModel.onEvent(AudioSettingsEvent.SetModel("whisper-1"))

        viewModel.testConnection()

        assertEquals(AudioProviderFormError.INVALID_BASE_URL, viewModel.state.value.form.error)
        assertEquals(0, whisperServer.requestCount)
    }

    @Test
    fun extractorVersionFailureDoesNotCrashAndMarksLoaded() = runBlocking {
        extractor.versionFailure = AudioExtractionException.ExtractorUnavailable("missing binary")

        viewModel.loadExtractorVersion()

        assertTrue(viewModel.state.value.ytDlpVersionLoaded)
        assertNull(viewModel.state.value.ytDlpVersion)
    }

    @Test
    fun updatingYtDlpReportsTheNewVersion() = runBlocking {
        extractor.version = "2026.01.01"

        extractor.updateResult = YtDlpUpdateResult.Updated("2026.11.01")

        viewModel.updateExtractor()

        assertEquals(AudioNotice.YtDlpUpdated("2026.11.01"), viewModel.state.value.notice)
        assertEquals("2026.11.01", viewModel.state.value.ytDlpVersion)
        assertEquals(1, extractor.updateCalls)
        assertTrue(!viewModel.state.value.updatingExtractor)
    }

    @Test
    fun updatingYtDlpReportsAnUpToDateOrFailedResult() = runBlocking {
        extractor.updateResult = YtDlpUpdateResult.AlreadyUpToDate
        viewModel.updateExtractor()
        assertEquals(AudioNotice.YtDlpUpToDate, viewModel.state.value.notice)

        extractor.updateResult = YtDlpUpdateResult.Failed("network failed")
        viewModel.updateExtractor()
        assertEquals(AudioNotice.YtDlpFailed("network failed"), viewModel.state.value.notice)
    }

    @Test
    fun languageAndTranscriptOptionsAreStoredImmediately() = runBlocking {
        viewModel.applyLanguage("DE")
        assertEquals("de", configStore.snapshot().language)

        viewModel.applyLanguage("auto")
        assertEquals(AudioTranscriptionConfig.LANGUAGE_AUTO, configStore.snapshot().language)

        viewModel.applyLanguage("zzz")
        assertEquals(AudioNotice.InvalidLanguage, viewModel.state.value.notice)
        assertEquals(AudioTranscriptionConfig.LANGUAGE_AUTO, configStore.snapshot().language)

        viewModel.applyTimestamps(false)
        viewModel.applyWifiOnly(true)

        val stored = configStore.snapshot()
        assertEquals(false, stored.includeTimestamps)
        assertEquals(true, stored.wifiOnly)
    }

    @Test
    fun languageCodesAreValidated() {
        assertTrue(isAudioLanguageValid("en"))
        assertTrue(isAudioLanguageValid("auto"))
        assertTrue(!isAudioLanguageValid("eng"))
        assertTrue(!isAudioLanguageValid("e1"))
        assertTrue(!isAudioLanguageValid(""))
    }

    private suspend fun seedConfig(
        apiKey: String = "",
        baseUrl: String = AudioTranscriptionConfig.DEFAULT_BASE_URL,
        model: String = AudioTranscriptionConfig.DEFAULT_MODEL
    ) {
        configStore.update { it.copy(apiKey = apiKey, baseUrl = baseUrl, model = model) }
    }

    private fun useServerEndpoint() {
        viewModel.onEvent(AudioSettingsEvent.SetBaseUrl(whisperServer.url("/v1").toString().trimEnd('/')))
        viewModel.onEvent(AudioSettingsEvent.SetModel("whisper-1"))
        viewModel.onEvent(AudioSettingsEvent.SetApiKey("sk-test"))
    }
}

private const val UNREACHABLE_BASE_URL = "http://127.0.0.1:1/v1"

private class FakeYoutubeAudioExtractor : YoutubeAudioExtractor {
    var version: String? = "2026.01.01"
    var versionFailure: Throwable? = null
    var updateResult: YtDlpUpdateResult = YtDlpUpdateResult.AlreadyUpToDate
    var updateCalls = 0

    override suspend fun probe(canonicalUrl: String, processId: String): VideoProbeMetadata =
        error("probe is not used here")

    override suspend fun downloadAudio(
        canonicalUrl: String,
        workDir: File,
        processId: String,
        onProgress: (percent: Int) -> Unit
    ): File = error("downloadAudio is not used here")

    override suspend fun normalizeAndSplit(
        rawAudioFile: File,
        workDir: File,
        durationSeconds: Int
    ): List<AudioChunkSpec> = error("normalizeAndSplit is not used here")

    override fun cancelProcess(processId: String) = Unit

    override suspend fun installedVersion(): String? {
        versionFailure?.let { throw it }
        return version
    }

    override suspend fun updateYoutubeDl(): YtDlpUpdateResult {
        updateCalls++
        return updateResult
    }
}
