package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.core.model.DEFAULT_REASONING_EFFORT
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
import ru.tinyops.deepreader.data.db.MarkdownUsageDao
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.ChatError
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.StageTarget
import ru.tinyops.deepreader.data.repo.LlmProviderRepository
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.todayUtcDay
import ru.tinyops.deepreader.ui.components.utf8ByteCount

/** A stage prompt that the LLM section can edit. */
enum class LlmPromptKind {
    NORMALIZE,
    TRANSLATE,
    SUMMARY,
    ENRICHMENT,
    CHAT;

    /** The override currently stored for this stage. */
    internal fun read(settings: Settings): String = when (this) {
        NORMALIZE -> settings.normalizePrompt
        TRANSLATE -> settings.translatePrompt
        SUMMARY -> settings.summaryPrompt
        ENRICHMENT -> settings.enrichmentPrompt
        CHAT -> settings.chatPrompt
    }

    /** A patch carrying a new override for this stage; empty means server default. */
    internal fun patch(value: String): SettingsPatch = when (this) {
        NORMALIZE -> SettingsPatch(normalizePrompt = value)
        TRANSLATE -> SettingsPatch(translatePrompt = value)
        SUMMARY -> SettingsPatch(summaryPrompt = value)
        ENRICHMENT -> SettingsPatch(enrichmentPrompt = value)
        CHAT -> SettingsPatch(chatPrompt = value)
    }

    /** Built-in default the editor shows; [PipelineDefaults] apply when the server is absent or blank. */
    internal fun defaultFrom(serverInfo: ServerInfo?): String = when (this) {
        NORMALIZE -> serverInfo?.normalizePromptDefault.orFallback(PipelineDefaults.DEFAULT_NORMALIZE_PROMPT)
        TRANSLATE -> serverInfo?.translatePromptDefault.orFallback(PipelineDefaults.DEFAULT_TRANSLATE_PROMPT)
        SUMMARY -> serverInfo?.summaryPromptDefault.orFallback(PipelineDefaults.DEFAULT_SUMMARY_PROMPT)
        ENRICHMENT -> serverInfo?.enrichmentPromptDefault.orFallback(PipelineDefaults.DEFAULT_ENRICHMENT_PROMPT)
        CHAT -> serverInfo?.chatPromptDefault.orFallback(PipelineDefaults.DEFAULT_CHAT_PROMPT)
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
    val reasoningEffort: String = DEFAULT_REASONING_EFFORT,
    val saving: Boolean = false,
    val error: LlmProviderFormError? = null
) {
    val isEdit: Boolean get() = id != null

    /** Keeps the write-only key out of any accidental log or crash report. */
    override fun toString(): String = "LlmProviderForm(id=$id, name=$name, baseUrl=$baseUrl, model=$model, " +
        "apiKey=<redacted>, forceJsonObject=$forceJsonObject, reasoningEffort=$reasoningEffort, " +
        "saving=$saving, error=$error)"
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
    data object InvalidLocalValue : LlmNotice
    data object ProviderTestFailed : LlmNotice
    data class ProviderTested(val model: String) : LlmNotice

    /** Whether the notice reports a rejected or failed action. */
    val isProblem: Boolean
        get() = when (this) {
            SettingsSaved,
            ProviderSaved,
            ProviderDeleted,
            ProviderActivated,
            is ProviderTested -> false
            ProviderActionFailed,
            ProvidersOffline,
            InvalidChunkTokens,
            PromptTooLong,
            InvalidLocalValue,
            ProviderTestFailed -> true
        }
}

/** What the LLM settings section renders. */
data class LlmSettingsUiState(
    val mode: AppMode = AppMode.UNCONFIGURED,
    /** True when the provider list comes from the on-device profile store. */
    val usesLocalProviders: Boolean = false,
    val downloadOnDevice: Boolean = false,
    val online: Boolean = true,
    val providers: List<LlmProvider> = emptyList(),
    val providersLoading: Boolean = false,
    val providersLoaded: Boolean = false,
    val providersOffline: Boolean = false,
    val providersError: Boolean = false,
    val busyProviderId: String? = null,
    /** The provider currently answering a connection test. */
    val testingProviderId: String? = null,
    val providerForm: LlmProviderForm? = null,
    val settings: Settings? = null,
    val serverInfo: ServerInfo? = null,
    val devicePrefs: DevicePrefs = DevicePrefs(),
    /** Units of the daily markdown.new budget already spent today. */
    val markdownUnitsUsed: Int = 0,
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
    data class SetFormReasoningEffort(val value: String) : LlmSettingsEvent
    data object FillOpenRouterBaseUrl : LlmSettingsEvent
    data object SaveProvider : LlmSettingsEvent
    data object DismissProviderForm : LlmSettingsEvent
    data class ActivateProvider(val id: String) : LlmSettingsEvent
    data class DeleteProvider(val id: String) : LlmSettingsEvent
    data class TestProvider(val id: String) : LlmSettingsEvent
    data class SetChunkTokens(val raw: String) : LlmSettingsEvent
    data class SetSkipSummary(val enabled: Boolean) : LlmSettingsEvent
    data class SavePrompt(val kind: LlmPromptKind, val value: String) : LlmSettingsEvent
    data class ResetPrompt(val kind: LlmPromptKind) : LlmSettingsEvent
    data class SetLocalMarkdownNew(val enabled: Boolean) : LlmSettingsEvent
    data class SetLocalNormalize(val enabled: Boolean) : LlmSettingsEvent
    data class SetLocalChunkTokens(val raw: String) : LlmSettingsEvent
    data class SetLocalMaxRetries(val raw: String) : LlmSettingsEvent
    data class SetLocalRequestTimeout(val raw: String) : LlmSettingsEvent
    data object DismissNotice : LlmSettingsEvent
}

/**
 * Provider profiles and enrichment settings.
 *
 * In server mode provider profiles are online-only and their API keys are
 * write-only request fields. In standalone mode the list and its edits live in
 * Room with the keys in the encrypted secrets store, so provider management
 * works without a connection. Enrichment settings are synced through
 * [SettingsRepository], which merges locally and queues the patch in server mode.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class LlmSettingsViewModel @Inject constructor(
    private val providerRepository: LlmProviderRepository,
    private val settingsRepository: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val authStore: EncryptedAuthStore,
    private val chatClient: ChatCompletionsClient,
    private val devicePrefsStore: DevicePrefsStore,
    private val markdownUsageDao: MarkdownUsageDao,
    database: DeepReaderDatabase
) : ViewModel() {
    private val _state = MutableStateFlow(LlmSettingsUiState(online = networkMonitor.isOnline.value))
    val state: StateFlow<LlmSettingsUiState> = _state.asStateFlow()

    init {
        observeSettings()
        observeServerInfo(database)
        observeConnectivity()
        observeMode()
        observeDeviceState()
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
            is LlmSettingsEvent.SetFormReasoningEffort -> updateForm { it.copy(reasoningEffort = event.value) }
            LlmSettingsEvent.FillOpenRouterBaseUrl -> updateForm { it.copy(baseUrl = OPENROUTER_BASE_URL) }
            LlmSettingsEvent.SaveProvider -> launchAction { saveProvider() }
            LlmSettingsEvent.DismissProviderForm -> _state.update { it.copy(providerForm = null) }
            is LlmSettingsEvent.ActivateProvider -> launchAction { activateProvider(event.id) }
            is LlmSettingsEvent.DeleteProvider -> launchAction { deleteProvider(event.id) }
            is LlmSettingsEvent.TestProvider -> launchAction { testProvider(event.id) }
            is LlmSettingsEvent.SetChunkTokens -> launchAction { applyChunkTokens(event.raw) }
            is LlmSettingsEvent.SetSkipSummary -> launchAction { applySkipSummary(event.enabled) }
            is LlmSettingsEvent.SavePrompt -> launchAction { applyPrompt(event.kind, event.value) }
            is LlmSettingsEvent.ResetPrompt -> launchAction { resetPrompt(event.kind) }
            is LlmSettingsEvent.SetLocalMarkdownNew -> launchAction { applyLocalMarkdownNew(event.enabled) }
            is LlmSettingsEvent.SetLocalNormalize -> launchAction { applyLocalNormalize(event.enabled) }
            is LlmSettingsEvent.SetLocalChunkTokens -> launchAction { applyLocalChunkTokens(event.raw) }
            is LlmSettingsEvent.SetLocalMaxRetries -> launchAction { applyLocalMaxRetries(event.raw) }
            is LlmSettingsEvent.SetLocalRequestTimeout -> launchAction { applyLocalRequestTimeout(event.raw) }
            LlmSettingsEvent.DismissNotice -> _state.update { it.copy(notice = null) }
        }
    }

    /**
     * Loads the provider list.
     *
     * Standalone mode reads the on-device profiles, so a missing connection is
     * not an error there. Server mode keeps the list online-only.
     */
    internal suspend fun refreshProviders() {
        val mode = authStore.snapshot().mode
        val prefs = devicePrefsStore.current()
        val local = mode == AppMode.LOCAL ||
            (mode == AppMode.SERVER && prefs.processTarget == StageTarget.DEVICE)
        _state.update {
            it.copy(
                mode = mode,
                usesLocalProviders = local,
                downloadOnDevice = prefs.downloadTarget == StageTarget.DEVICE
            )
        }
        val online = networkMonitor.isOnline.value
        if (!local && !online) {
            _state.update {
                it.copy(online = false, providersLoading = false, providersOffline = true, providersError = false)
            }
            return
        }
        if (_state.value.providersLoading) return
        _state.update {
            it.copy(online = online, providersLoading = true, providersOffline = false, providersError = false)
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
                    forceJsonObject = provider.forceJsonObject,
                    reasoningEffort = provider.reasoningEffort.ifBlank { DEFAULT_REASONING_EFFORT }
                )
            )
        }
    }

    /** Validates and submits the open provider form. */
    @Suppress("LongMethod")
    internal suspend fun saveProvider() {
        val form = _state.value.providerForm ?: return
        if (form.saving) return
        val name = form.name.trim()
        val baseUrl = form.baseUrl.trim()
        val model = form.model.trim()
        val reasoningEffort = form.reasoningEffort.trim()
        if (listOf(name, baseUrl, model, reasoningEffort).any { it.isEmpty() }) {
            updateForm { it.copy(error = LlmProviderFormError.REQUIRED_FIELDS) }
            return
        }
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            updateForm { it.copy(error = LlmProviderFormError.INVALID_BASE_URL) }
            return
        }
        if (!_state.value.usesLocalProviders && !networkMonitor.isOnline.value) {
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
                        reasoningEffort = reasoningEffort,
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
                        reasoningEffort = reasoningEffort,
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

    /** Deletes [id] and reloads the list, since the store may promote another provider. */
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

    /**
     * Sends a minimal completion to [id] and reports the answering model.
     *
     * The test is a standalone feature: a server install reaches its configured
     * provider through the server and cannot be probed from the device.
     */
    internal suspend fun testProvider(id: String) {
        if (!_state.value.usesLocalProviders || _state.value.testingProviderId != null) return
        _state.update { it.copy(testingProviderId = id) }
        try {
            val model = chatClient.testConnection(id)
            _state.update { it.copy(notice = LlmNotice.ProviderTested(model.ifBlank { id })) }
        } catch (_: ChatError) {
            _state.update { it.copy(notice = LlmNotice.ProviderTestFailed) }
        } finally {
            _state.update { it.copy(testingProviderId = null) }
        }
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

    /** Enables the markdown.new fallback used by the on-device pipeline. */
    internal suspend fun applyLocalMarkdownNew(enabled: Boolean) {
        devicePrefsStore.setLocalMarkdownNewEnabled(enabled)
    }

    /** Enables content normalization before chunking. */
    internal suspend fun applyLocalNormalize(enabled: Boolean) {
        devicePrefsStore.setLocalNormalizeEnabled(enabled)
    }

    /** Saves the on-device chunk default used when the settings leave it at zero. */
    internal suspend fun applyLocalChunkTokens(raw: String) {
        val value = raw.trim().toIntOrNull()
        if (value == null || value !in SettingsLimits.MIN_CHUNK_TOKENS..SettingsLimits.MAX_CHUNK_TOKENS) {
            _state.update { it.copy(notice = LlmNotice.InvalidLocalValue) }
            return
        }
        devicePrefsStore.setLocalChunkTokensDefault(value)
    }

    /** Saves the on-device retry budget. */
    internal suspend fun applyLocalMaxRetries(raw: String) {
        val value = raw.trim().toIntOrNull()
        if (value == null || value !in MIN_LOCAL_RETRIES..MAX_LOCAL_RETRIES) {
            _state.update { it.copy(notice = LlmNotice.InvalidLocalValue) }
            return
        }
        devicePrefsStore.setLocalMaxRetries(value)
    }

    /** Saves the on-device request timeout. */
    internal suspend fun applyLocalRequestTimeout(raw: String) {
        val value = raw.trim().toIntOrNull()
        if (value == null || value !in MIN_LOCAL_TIMEOUT_SECONDS..MAX_LOCAL_TIMEOUT_SECONDS) {
            _state.update { it.copy(notice = LlmNotice.InvalidLocalValue) }
            return
        }
        devicePrefsStore.setLocalRequestTimeoutSeconds(value)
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

    private fun observeMode() {
        viewModelScope.launch {
            authStore.mode.distinctUntilChanged().collect { mode ->
                val changed = _state.value.mode != mode
                _state.update { it.copy(mode = mode) }
                if (changed) refreshProviders()
            }
        }
    }

    private fun observeDeviceState() {
        viewModelScope.launch {
            var lastProcessTarget: StageTarget? = null
            devicePrefsStore.prefs.collect { prefs ->
                val targetChanged = lastProcessTarget != null && lastProcessTarget != prefs.processTarget
                lastProcessTarget = prefs.processTarget
                _state.update {
                    it.copy(
                        devicePrefs = prefs,
                        downloadOnDevice = prefs.downloadTarget == StageTarget.DEVICE,
                        usesLocalProviders = prefs.processTarget == StageTarget.DEVICE ||
                            it.mode == AppMode.LOCAL
                    )
                }
                if (targetChanged) refreshProviders()
            }
        }
        viewModelScope.launch {
            markdownUsageDao.observe(todayUtcDay()).collect { usage ->
                _state.update { it.copy(markdownUnitsUsed = usage?.unitsUsed ?: 0) }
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

    private companion object {
        const val MIN_LOCAL_RETRIES = 0
        const val MAX_LOCAL_RETRIES = 10
        const val MIN_LOCAL_TIMEOUT_SECONDS = 5
        const val MAX_LOCAL_TIMEOUT_SECONDS = 600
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
