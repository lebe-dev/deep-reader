package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.tinyops.deepreader.data.audio.AudioTranscriptionClient
import ru.tinyops.deepreader.data.audio.TestConnectionResult
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.audio.YtDlpUpdateResult
import ru.tinyops.deepreader.data.prefs.AudioProviderPreset
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.prefs.sameAudioOrigin

/** Provider values being edited; the key stays in memory until it is saved. */
data class AudioProviderForm(
    val baseUrl: String = AudioTranscriptionConfig.DEFAULT_BASE_URL,
    val model: String = AudioTranscriptionConfig.DEFAULT_MODEL,
    val outlineModel: String = "",
    val apiKey: String = "",
    val error: AudioProviderFormError? = null
) {
    /** Keeps the write-only key out of any accidental log or crash report. */
    override fun toString(): String = buildString {
        append("AudioProviderForm(baseUrl=$baseUrl, model=$model, outlineModel=$outlineModel, ")
        append("apiKey=<redacted>, error=$error)")
    }
}

/** Why the provider form cannot be submitted. */
enum class AudioProviderFormError {
    REQUIRED_FIELDS,
    INVALID_BASE_URL
}

/** One-off feedback from the audio settings section. */
sealed interface AudioNotice {
    data object SettingsSaved : AudioNotice
    data object KeyCleared : AudioNotice
    data object InvalidLanguage : AudioNotice
    data object ConnectionOk : AudioNotice
    data object ConnectionUnauthorized : AudioNotice
    data object ConnectionModelNotFound : AudioNotice
    data object ConnectionUnreachable : AudioNotice
    data class ConnectionError(val message: String) : AudioNotice
    data class YtDlpUpdated(val version: String) : AudioNotice
    data object YtDlpUpToDate : AudioNotice
    data class YtDlpFailed(val message: String) : AudioNotice

    /** Whether the notice reports a failed action. */
    val isProblem: Boolean
        get() = when (this) {
            SettingsSaved,
            KeyCleared,
            ConnectionOk,
            YtDlpUpToDate -> false
            is YtDlpUpdated -> false
            InvalidLanguage,
            ConnectionUnauthorized,
            ConnectionModelNotFound,
            ConnectionUnreachable,
            is ConnectionError,
            is YtDlpFailed -> true
        }
}

/** What the audio settings section renders. */
data class AudioSettingsUiState(
    val config: AudioTranscriptionConfig = AudioTranscriptionConfig(),
    val form: AudioProviderForm = AudioProviderForm(),
    val testing: Boolean = false,
    val updatingExtractor: Boolean = false,
    val ytDlpVersion: String? = null,
    val ytDlpVersionLoaded: Boolean = false,
    val notice: AudioNotice? = null
)

/** Every action the audio section can raise. */
sealed interface AudioSettingsEvent {
    data class SetBaseUrl(val value: String) : AudioSettingsEvent
    data class SetModel(val value: String) : AudioSettingsEvent
    data class SetOutlineModel(val value: String) : AudioSettingsEvent
    data class SetApiKey(val value: String) : AudioSettingsEvent
    data class ApplyPreset(val preset: AudioProviderPreset) : AudioSettingsEvent
    data object SaveProvider : AudioSettingsEvent
    data object TestConnection : AudioSettingsEvent
    data object ClearApiKey : AudioSettingsEvent
    data class SetLanguage(val value: String) : AudioSettingsEvent
    data class SetIncludeTimestamps(val enabled: Boolean) : AudioSettingsEvent
    data class SetWifiOnly(val enabled: Boolean) : AudioSettingsEvent
    data object UpdateExtractor : AudioSettingsEvent
    data object DismissNotice : AudioSettingsEvent
}

/**
 * The on-device Whisper provider, transcript options, and the yt-dlp version.
 *
 * Provider values are edited in a form and written only on save, so an
 * abandoned edit never replaces working credentials. The API key is write-only:
 * a blank field keeps the stored key, and the explicit clear action removes it
 * for keyless self-hosted endpoints. Transcript options apply immediately.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class AudioSettingsViewModel @Inject constructor(
    private val configStore: EncryptedAudioConfigStore,
    private val audioClient: AudioTranscriptionClient,
    private val extractor: YoutubeAudioExtractor
) : ViewModel() {
    private val _state = MutableStateFlow(AudioSettingsUiState())
    val state: StateFlow<AudioSettingsUiState> = _state.asStateFlow()

    private var formLoaded = false

    init {
        observeConfig()
        viewModelScope.launch { loadExtractorVersion() }
    }

    /** Routes one section action to its handler. */
    @Suppress("CyclomaticComplexMethod")
    fun onEvent(event: AudioSettingsEvent) {
        when (event) {
            is AudioSettingsEvent.SetBaseUrl -> updateForm { it.copy(baseUrl = event.value, error = null) }
            is AudioSettingsEvent.SetModel -> updateForm { it.copy(model = event.value, error = null) }
            is AudioSettingsEvent.SetOutlineModel -> updateForm { it.copy(outlineModel = event.value) }
            is AudioSettingsEvent.SetApiKey -> updateForm { it.copy(apiKey = event.value) }
            is AudioSettingsEvent.ApplyPreset -> applyPreset(event.preset)
            AudioSettingsEvent.SaveProvider -> launchAction { saveProvider() }
            AudioSettingsEvent.TestConnection -> launchAction { testConnection() }
            AudioSettingsEvent.ClearApiKey -> launchAction { clearApiKey() }
            is AudioSettingsEvent.SetLanguage -> launchAction { applyLanguage(event.value) }
            is AudioSettingsEvent.SetIncludeTimestamps -> launchAction { applyTimestamps(event.enabled) }
            is AudioSettingsEvent.SetWifiOnly -> launchAction { applyWifiOnly(event.enabled) }
            AudioSettingsEvent.UpdateExtractor -> launchAction { updateExtractor() }
            AudioSettingsEvent.DismissNotice -> _state.update { it.copy(notice = null) }
        }
    }

    /** Fills the endpoint and models of [preset], keeping any typed key in the form. */
    internal fun applyPreset(preset: AudioProviderPreset) {
        updateForm {
            it.copy(
                baseUrl = preset.baseUrl,
                model = preset.model,
                outlineModel = preset.outlineModel,
                error = null
            )
        }
    }

    /** Validates the form and writes base URL, model, and an optionally new key. */
    internal suspend fun saveProvider() {
        if (_state.value.testing) return
        val form = _state.value.form
        val baseUrl = form.baseUrl.trim()
        val model = form.model.trim()
        if (baseUrl.isEmpty() || model.isEmpty()) {
            updateForm { it.copy(error = AudioProviderFormError.REQUIRED_FIELDS) }
            return
        }
        if (!isAudioBaseUrlValid(baseUrl)) {
            updateForm { it.copy(error = AudioProviderFormError.INVALID_BASE_URL) }
            return
        }
        val typedKey = form.apiKey.trim()
        configStore.update { current ->
            val resolvedKey = when {
                typedKey.isNotEmpty() -> typedKey
                sameAudioOrigin(baseUrl, current.baseUrl) -> current.apiKey
                else -> ""
            }
            current.copy(
                baseUrl = baseUrl,
                model = model,
                outlineModel = form.outlineModel.trim(),
                apiKey = resolvedKey
            )
        }
        updateForm {
            it.copy(
                baseUrl = baseUrl,
                model = model,
                outlineModel = form.outlineModel.trim(),
                apiKey = "",
                error = null
            )
        }
        _state.update { it.copy(notice = AudioNotice.SettingsSaved) }
    }

    /**
     * Probes the provider with the form values.
     *
     * A blank key field reuses the stored key only when the base URL still
     * targets the same origin, so credentials are never sent to another host.
     */
    internal suspend fun testConnection() {
        if (_state.value.testing) return
        val form = _state.value.form
        val baseUrl = form.baseUrl.trim()
        val model = form.model.trim()
        if (baseUrl.isEmpty() || model.isEmpty()) {
            updateForm { it.copy(error = AudioProviderFormError.REQUIRED_FIELDS) }
            return
        }
        if (!isAudioBaseUrlValid(baseUrl)) {
            updateForm { it.copy(error = AudioProviderFormError.INVALID_BASE_URL) }
            return
        }
        val stored = configStore.snapshot()
        val typedKey = form.apiKey.trim()
        val resolvedKey = when {
            typedKey.isNotEmpty() -> typedKey
            sameAudioOrigin(baseUrl, stored.baseUrl) -> stored.apiKey
            else -> ""
        }
        val config = stored.copy(
            baseUrl = baseUrl,
            model = model,
            apiKey = resolvedKey
        )
        updateForm { it.copy(error = null) }
        _state.update { it.copy(testing = true) }
        try {
            val result = audioClient.testConnection(config)
            _state.update { it.copy(notice = result.toNotice()) }
        } finally {
            _state.update { it.copy(testing = false) }
        }
    }

    /** Removes the stored key without touching the endpoint or the model. */
    internal suspend fun clearApiKey() {
        if (_state.value.testing) return
        configStore.clearApiKey()
        updateForm { it.copy(apiKey = "") }
        _state.update { it.copy(notice = AudioNotice.KeyCleared) }
    }

    /** Saves "auto" or an ISO-639-1 code; anything else is rejected. */
    internal suspend fun applyLanguage(raw: String) {
        val value = raw.trim().lowercase(Locale.ROOT)
        if (!isAudioLanguageValid(value)) {
            _state.update { it.copy(notice = AudioNotice.InvalidLanguage) }
            return
        }
        if (configStore.snapshot().language == value) return
        configStore.update { it.copy(language = value) }
    }

    /** Keeps clickable timestamps in the generated transcript. */
    internal suspend fun applyTimestamps(enabled: Boolean) {
        if (configStore.snapshot().includeTimestamps == enabled) return
        configStore.update { it.copy(includeTimestamps = enabled) }
    }

    /** Restricts background transcription to unmetered networks. */
    internal suspend fun applyWifiOnly(enabled: Boolean) {
        if (configStore.snapshot().wifiOnly == enabled) return
        configStore.update { it.copy(wifiOnly = enabled) }
    }

    /** Reads the installed yt-dlp version for the extractor card. */
    @Suppress("TooGenericExceptionCaught")
    internal suspend fun loadExtractorVersion() {
        val version = try {
            extractor.installedVersion()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        }
        _state.update { it.copy(ytDlpVersion = version, ytDlpVersionLoaded = true) }
    }

    /** Runs the one-tap stable channel update and reports its outcome. */
    internal suspend fun updateExtractor() {
        if (_state.value.updatingExtractor) return
        _state.update { it.copy(updatingExtractor = true) }
        try {
            when (val result = extractor.updateYoutubeDl()) {
                is YtDlpUpdateResult.Updated -> {
                    val version = result.version.ifBlank { _state.value.ytDlpVersion.orEmpty() }
                    _state.update {
                        it.copy(
                            ytDlpVersion = version.ifBlank { null },
                            ytDlpVersionLoaded = true,
                            notice = AudioNotice.YtDlpUpdated(version)
                        )
                    }
                }

                YtDlpUpdateResult.AlreadyUpToDate ->
                    _state.update { it.copy(notice = AudioNotice.YtDlpUpToDate) }

                is YtDlpUpdateResult.Failed ->
                    _state.update { it.copy(notice = AudioNotice.YtDlpFailed(result.reason)) }
            }
        } finally {
            _state.update { it.copy(updatingExtractor = false) }
        }
    }

    private fun observeConfig() {
        viewModelScope.launch {
            configStore.config.collect { config ->
                val initialize = !formLoaded
                formLoaded = true
                _state.update { current ->
                    if (initialize) {
                        current.copy(
                            config = config,
                            form = AudioProviderForm(
                                baseUrl = config.baseUrl,
                                model = config.model,
                                outlineModel = config.outlineModel
                            )
                        )
                    } else {
                        current.copy(config = config)
                    }
                }
            }
        }
    }

    private fun updateForm(update: (AudioProviderForm) -> AudioProviderForm) {
        formLoaded = true
        _state.update { current -> current.copy(form = update(current.form)) }
    }

    private fun launchAction(action: suspend () -> Unit) {
        viewModelScope.launch { action() }
    }
}

/** Whether [raw] is a syntactically valid http or https URL with a non-empty host. */
internal fun isAudioBaseUrlValid(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
    val scheme = trimmed.substringBefore("://", missingDelimiterValue = "")
    if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) return false
    val parsed = trimmed.toHttpUrlOrNull() ?: return false
    return parsed.host.isNotBlank()
}

/** Whether [value] is "auto" or a two-letter ISO-639-1 code. */
internal fun isAudioLanguageValid(value: String): Boolean = value == AudioTranscriptionConfig.LANGUAGE_AUTO ||
    value.isIsoLanguageCode()

private fun String.isIsoLanguageCode(): Boolean = length == ISO_LANGUAGE_CODE_LENGTH && all { it in 'a'..'z' }

private fun TestConnectionResult.toNotice(): AudioNotice = when (this) {
    TestConnectionResult.Ok -> AudioNotice.ConnectionOk
    TestConnectionResult.Unauthorized -> AudioNotice.ConnectionUnauthorized
    TestConnectionResult.ModelNotFound -> AudioNotice.ConnectionModelNotFound
    TestConnectionResult.Unreachable -> AudioNotice.ConnectionUnreachable
    is TestConnectionResult.Error -> AudioNotice.ConnectionError(message)
}

private const val ISO_LANGUAGE_CODE_LENGTH = 2
