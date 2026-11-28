package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LlmProviderUpdateRequest
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsLimits
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.repo.LlmProviderRepository
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.ui.components.utf8ByteCount

/** A stage prompt that the LLM section can edit. */
enum class LlmPromptKind {
    NORMALIZE,
    TRANSLATE,
    SUMMARY,
    ENRICHMENT;

    /** The override currently stored for this stage. */
    internal fun read(settings: Settings): String = when (this) {
        NORMALIZE -> settings.normalizePrompt
        TRANSLATE -> settings.translatePrompt
        SUMMARY -> settings.summaryPrompt
        ENRICHMENT -> settings.enrichmentPrompt
    }

    /** A patch carrying a new override for this stage; empty means server default. */
    internal fun patch(value: String): SettingsPatch = when (this) {
        NORMALIZE -> SettingsPatch(normalizePrompt = value)
        TRANSLATE -> SettingsPatch(translatePrompt = value)
        SUMMARY -> SettingsPatch(summaryPrompt = value)
        ENRICHMENT -> SettingsPatch(enrichmentPrompt = value)
    }

    /** Built-in default the editor shows; [PipelineDefaults] apply when the server is absent or blank. */
    internal fun defaultFrom(serverInfo: ServerInfo?): String = when (this) {
        NORMALIZE -> serverInfo?.normalizePromptDefault.orFallback(PipelineDefaults.DEFAULT_NORMALIZE_PROMPT)
        TRANSLATE -> serverInfo?.translatePromptDefault.orFallback(PipelineDefaults.DEFAULT_TRANSLATE_PROMPT)
        SUMMARY -> serverInfo?.summaryPromptDefault.orFallback(PipelineDefaults.DEFAULT_SUMMARY_PROMPT)
        ENRICHMENT -> serverInfo?.enrichmentPromptDefault.orFallback(PipelineDefaults.DEFAULT_ENRICHMENT_PROMPT)
    }
}

/** Provider form values, kept in memory only until the request is sent. */
data class LlmProviderForm(
    val id: String? = null,
    val name: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val apiKey: String = "",
    val forceJsonObject: Boolean = false,
    val saving: Boolean = false,
    val error: LlmProviderFormError? = null
) {
    val isEdit: Boolean get() = id != null

    /** Keeps the write-only key out of any accidental log or crash report. */
    override fun toString(): String = "LlmProviderForm(id=$id, name=$name, baseUrl=$baseUrl, model=$model, " +
        "apiKey=<redacted>, forceJsonObject=$forceJsonObject, saving=$saving, error=$error)"
}

/** Why the provider form cannot be submitted or failed to save. */
enum class LlmProviderFormError {
    REQUIRED_FIELDS,
    INVALID_BASE_URL,
    OFFLINE,
    SAVE_FAILED
}

/** One-off feedback from the LLM section. */
sealed interface LlmNotice {
    data object SettingsSaved : LlmNotice
    data object ProviderSaved : LlmNotice
    data object ProviderDeleted : LlmNotice
    data object ProviderActivated : LlmNotice
    data object ProviderActionFailed : LlmNotice
    data object ProvidersOffline : LlmNotice
    data object InvalidChunkTokens : LlmNotice
    data object PromptTooLong : LlmNotice

    /** Whether the notice reports a rejected or failed action. */
    val isProblem: Boolean
        get() = when (this) {
            SettingsSaved,
            ProviderSaved,
            ProviderDeleted,
            ProviderActivated -> false
            ProviderActionFailed,
            ProvidersOffline,
            InvalidChunkTokens,
            PromptTooLong -> true
        }
}

/** What the LLM settings section renders. */
data class LlmSettingsUiState(
    val online: Boolean = true,
    val providers: List<LlmProvider> = emptyList(),
    val providersLoading: Boolean = false,
    val providersLoaded: Boolean = false,
    val providersOffline: Boolean = false,
    val providersError: Boolean = false,
    val busyProviderId: String? = null,
    val providerForm: LlmProviderForm? = null,
    val settings: Settings? = null,
    val serverInfo: ServerInfo? = null,
    val notice: LlmNotice? = null
)

/** Every action the LLM section can raise. */
sealed interface LlmSettingsEvent {
    data object RefreshProviders : LlmSettingsEvent
    data object OpenCreateProvider : LlmSettingsEvent
    data class OpenEditProvider(val id: String) : LlmSettingsEvent
    data class SetFormName(val value: String) : LlmSettingsEvent
    data class SetFormBaseUrl(val value: String) : LlmSettingsEvent
    data class SetFormModel(val value: String) : LlmSettingsEvent
    data class SetFormApiKey(val value: String) : LlmSettingsEvent
    data class SetFormForceJsonObject(val value: Boolean) : LlmSettingsEvent
    data object FillOpenRouterBaseUrl : LlmSettingsEvent
    data object SaveProvider : LlmSettingsEvent
    data object DismissProviderForm : LlmSettingsEvent
    data class ActivateProvider(val id: String) : LlmSettingsEvent
    data class DeleteProvider(val id: String) : LlmSettingsEvent
    data class SetChunkTokens(val raw: String) : LlmSettingsEvent
    data class SetSkipSummary(val enabled: Boolean) : LlmSettingsEvent
    data class SavePrompt(val kind: LlmPromptKind, val value: String) : LlmSettingsEvent
    data class ResetPrompt(val kind: LlmPromptKind) : LlmSettingsEvent
    data object DismissNotice : LlmSettingsEvent
}

/**
 * Provider profiles and enrichment settings.
 *
 * Provider profiles are online-only and their API keys are write-only request
 * fields: the list only holds masked previews, and nothing is written to Room,
 * DataStore, or the outbox. Enrichment settings are synced through
 * [SettingsRepository], which merges locally and queues the patch in the outbox.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class LlmSettingsViewModel @Inject constructor(
    private val providerRepository: LlmProviderRepository,
    private val settingsRepository: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    database: DeepReaderDatabase
) : ViewModel() {
    private val _state = MutableStateFlow(LlmSettingsUiState(online = networkMonitor.isOnline.value))
    val state: StateFlow<LlmSettingsUiState> = _state.asStateFlow()

    init {
        observeSettings()
        observeServerInfo(database)
        observeConnectivity()
        viewModelScope.launch { refreshProviders() }
    }

    /** Routes one section action to its handler. */
    @Suppress("CyclomaticComplexMethod")
    fun onEvent(event: LlmSettingsEvent) {
        when (event) {
            LlmSettingsEvent.RefreshProviders -> launchAction { refreshProviders() }
            LlmSettingsEvent.OpenCreateProvider -> openCreateProvider()
            is LlmSettingsEvent.OpenEditProvider -> openEditProvider(event.id)
            is LlmSettingsEvent.SetFormName -> updateForm { it.copy(name = event.value) }
            is LlmSettingsEvent.SetFormBaseUrl -> updateForm { it.copy(baseUrl = event.value) }
            is LlmSettingsEvent.SetFormModel -> updateForm { it.copy(model = event.value) }
            is LlmSettingsEvent.SetFormApiKey -> updateForm { it.copy(apiKey = event.value) }
            is LlmSettingsEvent.SetFormForceJsonObject -> updateForm { it.copy(forceJsonObject = event.value) }
            LlmSettingsEvent.FillOpenRouterBaseUrl -> updateForm { it.copy(baseUrl = OPENROUTER_BASE_URL) }
            LlmSettingsEvent.SaveProvider -> launchAction { saveProvider() }
            LlmSettingsEvent.DismissProviderForm -> _state.update { it.copy(providerForm = null) }
            is LlmSettingsEvent.ActivateProvider -> launchAction { activateProvider(event.id) }
            is LlmSettingsEvent.DeleteProvider -> launchAction { deleteProvider(event.id) }
            is LlmSettingsEvent.SetChunkTokens -> launchAction { applyChunkTokens(event.raw) }
            is LlmSettingsEvent.SetSkipSummary -> launchAction { applySkipSummary(event.enabled) }
            is LlmSettingsEvent.SavePrompt -> launchAction { applyPrompt(event.kind, event.value) }
            is LlmSettingsEvent.ResetPrompt -> launchAction { resetPrompt(event.kind) }
            LlmSettingsEvent.DismissNotice -> _state.update { it.copy(notice = null) }
        }
    }

    /** Loads the provider list; offline callers get a clean local state instead. */
    internal suspend fun refreshProviders() {
        val online = networkMonitor.isOnline.value
        if (!online) {
            _state.update {
                it.copy(online = false, providersLoading = false, providersOffline = true, providersError = false)
            }
            return
        }
        if (_state.value.providersLoading) return
        _state.update {
            it.copy(online = true, providersLoading = true, providersOffline = false, providersError = false)
        }
        try {
            val providers = providerRepository.list()
            _state.update {
                it.copy(providers = providers, providersLoading = false, providersLoaded = true)
            }
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(providersLoading = false, providersOffline = true) }
        } catch (_: ApiError) {
            _state.update { it.copy(providersLoading = false, providersError = true) }
        }
    }

    /** Opens an empty provider form. */
    internal fun openCreateProvider() {
        _state.update { it.copy(providerForm = LlmProviderForm()) }
    }

    /** Opens the form for [id] with a blank key, so the stored secret is kept. */
    internal fun openEditProvider(id: String) {
        val provider = _state.value.providers.firstOrNull { it.id == id } ?: return
        _state.update {
            it.copy(
                providerForm = LlmProviderForm(
                    id = provider.id,
                    name = provider.name,
                    baseUrl = provider.baseUrl,
                    model = provider.model,
                    apiKey = "",
                    forceJsonObject = provider.forceJsonObject
                )
            )
        }
    }

    /** Validates and submits the open provider form. */
    internal suspend fun saveProvider() {
        val form = _state.value.providerForm ?: return
        if (form.saving) return
        val name = form.name.trim()
        val baseUrl = form.baseUrl.trim()
        val model = form.model.trim()
        if (name.isEmpty() || baseUrl.isEmpty() || model.isEmpty()) {
            updateForm { it.copy(error = LlmProviderFormError.REQUIRED_FIELDS) }
            return
        }
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            updateForm { it.copy(error = LlmProviderFormError.INVALID_BASE_URL) }
            return
        }
        if (!networkMonitor.isOnline.value) {
            updateForm { it.copy(error = LlmProviderFormError.OFFLINE) }
            _state.update { it.copy(notice = LlmNotice.ProvidersOffline) }
            return
        }
        updateForm { it.copy(saving = true, error = null) }
        val key = form.apiKey.trim()
        try {
            val saved = if (form.id == null) {
                providerRepository.create(
                    LlmProviderCreateRequest(
                        name = name,
                        baseUrl = baseUrl,
                        model = model,
                        forceJsonObject = form.forceJsonObject,
                        apiKey = key.ifEmpty { null }
                    )
                )
            } else {
                providerRepository.update(
                    form.id,
                    LlmProviderUpdateRequest(
                        name = name,
                        baseUrl = baseUrl,
                        model = model,
                        forceJsonObject = form.forceJsonObject,
                        apiKey = key.ifEmpty { null }
                    )
                )
            }
            _state.update {
                it.copy(
                    providerForm = null,
                    providers = it.providers.withProvider(saved),
                    notice = LlmNotice.ProviderSaved
                )
            }
        } catch (_: ApiError.OfflineError) {
            updateForm { it.copy(saving = false, error = LlmProviderFormError.OFFLINE) }
            _state.update { it.copy(notice = LlmNotice.ProvidersOffline) }
        } catch (_: ApiError) {
            updateForm { it.copy(saving = false, error = LlmProviderFormError.SAVE_FAILED) }
            _state.update { it.copy(notice = LlmNotice.ProviderActionFailed) }
        } finally {
            updateForm { it.copy(saving = false) }
        }
    }

    /** Makes [id] the sole active provider. */
    internal suspend fun activateProvider(id: String) {
        if (_state.value.busyProviderId != null) return
        val current = _state.value.providers.firstOrNull { it.id == id } ?: return
        if (current.isActive) return
        _state.update { it.copy(busyProviderId = id) }
        try {
            providerRepository.activate(id)
            _state.update {
                it.copy(
                    providers = it.providers.map { provider ->
                        provider.copy(isActive = provider.id == id)
                    },
                    notice = LlmNotice.ProviderActivated
                )
            }
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(notice = LlmNotice.ProvidersOffline) }
        } catch (_: ApiError) {
            _state.update { it.copy(notice = LlmNotice.ProviderActionFailed) }
        } finally {
            _state.update { it.copy(busyProviderId = null) }
        }
    }

    /** Deletes [id] and reloads the list, since the server may promote another provider. */
    internal suspend fun deleteProvider(id: String) {
        if (_state.value.busyProviderId != null) return
        _state.update { it.copy(busyProviderId = id) }
        var deleted = false
        try {
            providerRepository.delete(id)
            deleted = true
            _state.update {
                it.copy(
                    providers = it.providers.filterNot { provider -> provider.id == id },
                    notice = LlmNotice.ProviderDeleted
                )
            }
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(notice = LlmNotice.ProvidersOffline) }
        } catch (_: ApiError) {
            _state.update { it.copy(notice = LlmNotice.ProviderActionFailed) }
        } finally {
            _state.update { it.copy(busyProviderId = null) }
        }
        if (deleted) refreshProviders()
    }

    /** Saves the chunk size; empty means the server default (0). */
    internal suspend fun applyChunkTokens(raw: String) {
        val trimmed = raw.trim()
        val next = if (trimmed.isEmpty()) 0 else trimmed.toIntOrNull()
        if (next == null || (next != 0 && next !in SettingsLimits.MIN_CHUNK_TOKENS..SettingsLimits.MAX_CHUNK_TOKENS)) {
            _state.update { it.copy(notice = LlmNotice.InvalidChunkTokens) }
            return
        }
        val current = settingsRepository.current() ?: return
        if (next == current.chunkTokens) return
        settingsRepository.update(SettingsPatch(chunkTokens = next))
        notifySaved()
    }

    internal suspend fun applySkipSummary(enabled: Boolean) {
        val current = settingsRepository.current() ?: return
        if (enabled == current.skipSummary) return
        settingsRepository.update(SettingsPatch(skipSummary = enabled))
        notifySaved()
    }

    /** Saves a stage prompt override; empty means the server default. */
    internal suspend fun applyPrompt(kind: LlmPromptKind, value: String) {
        if (utf8ByteCount(value) > SettingsLimits.MAX_ENRICHMENT_PROMPT_LEN) {
            _state.update { it.copy(notice = LlmNotice.PromptTooLong) }
            return
        }
        val current = settingsRepository.current() ?: return
        if (kind.read(current) == value) return
        settingsRepository.update(kind.patch(value))
        notifySaved()
    }

    /** Clears a stage prompt override so the server default applies again. */
    internal suspend fun resetPrompt(kind: LlmPromptKind) {
        val current = settingsRepository.current() ?: return
        if (kind.read(current).isEmpty()) return
        settingsRepository.update(kind.patch(""))
        notifySaved()
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _state.update { it.copy(settings = settings) }
            }
        }
    }

    private fun observeServerInfo(database: DeepReaderDatabase) {
        viewModelScope.launch {
            database.syncStateDao().observe().collect { snapshot ->
                _state.update { it.copy(serverInfo = snapshot?.serverInfo) }
            }
        }
    }

    private fun observeConnectivity() {
        viewModelScope.launch {
            networkMonitor.isOnline.collect { online ->
                val wasOffline = !_state.value.online
                _state.update { it.copy(online = online) }
                if (online && wasOffline && !_state.value.providersLoaded) refreshProviders()
            }
        }
    }

    private fun updateForm(update: (LlmProviderForm) -> LlmProviderForm) {
        _state.update { current ->
            val form = current.providerForm ?: return@update current
            current.copy(providerForm = update(form))
        }
    }

    private fun notifySaved() {
        _state.update { it.copy(notice = LlmNotice.SettingsSaved) }
    }

    private fun launchAction(action: suspend () -> Unit) {
        viewModelScope.launch { action() }
    }
}

/** Replaces a provider in place, appending it when it is new. */
private fun List<LlmProvider>.withProvider(saved: LlmProvider): List<LlmProvider> {
    val deactivated = if (saved.isActive) map { it.copy(isActive = false) } else this
    val existing = deactivated.indexOfFirst { it.id == saved.id }
    return if (existing < 0) {
        deactivated + saved
    } else {
        deactivated.toMutableList().apply { this[existing] = saved }
    }
}

/** Uses the built-in pipeline default when the server does not describe one. */
private fun String?.orFallback(fallback: String): String = if (isNullOrBlank()) fallback else this

/** OpenRouter's OpenAI-compatible base URL, offered as a one-tap fill. */
private const val OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"
