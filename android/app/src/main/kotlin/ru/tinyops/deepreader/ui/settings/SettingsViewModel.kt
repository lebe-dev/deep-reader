package ru.tinyops.deepreader.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsLimits
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.publish.PublishUtils
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.probeServer
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.ReaderFont
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.ReaderWidth
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncResult
import ru.tinyops.deepreader.data.work.SyncWorkScheduler
import ru.tinyops.deepreader.ui.connect.normalizeServerUrl

/** Sections of the settings hub, in display order. */
enum class SettingsSection {
    READING,
    APPEARANCE,
    LLM,
    PUBLIC_PAGES,
    SECURITY,
    DEVICE,
    STORAGE,
    SERVER
}

/** On-device cache measurements shown in the storage section. */
data class StorageMetrics(
    val articles: Int = 0,
    val payloads: Int = 0,
    val pendingWrites: Int = 0,
    val databaseBytes: Long = 0,
    val imageCacheBytes: Long = 0,
    val loaded: Boolean = false
)

/** Long running action that disables its trigger while it runs. */
enum class SettingsTask {
    SIGN_OUT,
    SWITCH_SERVER,
    TEST_CONNECTION,
    SYNC,
    CLEAR_CACHE,
    FULL_RESYNC
}

/** Input that failed local validation. */
enum class SettingsInput {
    MIN_DIFFICULTY,
    MARKDOWN_THRESHOLD,
    PUBLIC_TTL,
    SERVER_URL,
    BOT_WALL_SIGNATURES
}

/** Short feedback line shown under the hub tabs. */
sealed interface SettingsNotice {
    data object SettingsSaved : SettingsNotice
    data object SyncCompleted : SettingsNotice
    data object SyncOffline : SettingsNotice
    data object SyncFailed : SettingsNotice
    data object ConnectionOk : SettingsNotice
    data object ConnectionFailed : SettingsNotice
    data object CacheCleared : SettingsNotice
    data object SignedOut : SettingsNotice
    data object ServerSwitched : SettingsNotice
    data class InvalidInput(val input: SettingsInput) : SettingsNotice
}

/** What the settings hub renders. */
data class SettingsUiState(
    val settings: Settings? = null,
    val serverInfo: ServerInfo? = null,
    val lastSyncedAt: String? = null,
    val devicePrefs: DevicePrefs = DevicePrefs(),
    val username: String? = null,
    val serverUrl: String? = null,
    val storage: StorageMetrics = StorageMetrics(),
    val syncing: Boolean = false,
    val task: SettingsTask? = null,
    val notice: SettingsNotice? = null
)

/** Every user action the hub and its sections can raise. */
sealed interface SettingsEvent {
    sealed interface Reading : SettingsEvent {
        data class SetCefrLevel(val level: String) : Reading
        data class SetMinDifficulty(val level: String) : Reading
        data class SetVocabAssist(val enabled: Boolean) : Reading
        data class SetMarkdownWarnThreshold(val value: Int) : Reading
        data class SaveBotWallSignatures(val value: String) : Reading
        data object ResetBotWallSignatures : Reading
    }

    sealed interface Appearance : SettingsEvent {
        data class SetFont(val font: ReaderFont) : Appearance
        data class SetTheme(val theme: ReaderTheme) : Appearance
        data class SetFontSize(val value: String) : Appearance
        data class SetLineHeight(val value: String) : Appearance
        data class SetWidth(val width: ReaderWidth) : Appearance
        data class SetUnderlines(val enabled: Boolean) : Appearance
    }

    sealed interface Device : SettingsEvent {
        data object SignOut : Device
        data class SwitchServer(val url: String) : Device
        data object TestConnection : Device
        data object SyncNow : Device
        data class SetBackgroundInterval(val minutes: Int) : Device
    }

    sealed interface Public : SettingsEvent {
        data class SetTtl(val hours: Int) : Public
    }

    sealed interface Storage : SettingsEvent {
        data object ClearCache : Storage
        data object FullResync : Storage
        data object Refresh : Storage
    }

    data object DismissNotice : SettingsEvent
}

/**
 * Reads and writes every settings section.
 *
 * Synced values go through [SettingsRepository], which merges locally first and
 * queues the patch in the outbox, so a section reacts immediately and the server
 * catches up on the next sync. Palettes, fonts, widths, and underlines are
 * device scoped and stay in [DevicePrefsStore].
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val devicePrefsStore: DevicePrefsStore,
    private val authRepository: AuthRepository,
    private val authStore: EncryptedAuthStore,
    private val syncEngine: SyncEngine,
    private val syncWorkScheduler: SyncWorkScheduler,
    private val database: DeepReaderDatabase,
    private val api: DeepReaderApi
) : ViewModel() {
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        observeSnapshot()
        viewModelScope.launch { refreshStorage() }
    }

    /** Routes one section action to its handler. */
    fun onEvent(event: SettingsEvent) {
        when (event) {
            is SettingsEvent.Reading -> onReadingEvent(event)
            is SettingsEvent.Appearance -> onAppearanceEvent(event)
            is SettingsEvent.Public.SetTtl -> launchAction { applyPublicPageTtl(event.hours) }
            is SettingsEvent.Device -> onDeviceEvent(event)
            is SettingsEvent.Storage -> onStorageEvent(event)
            SettingsEvent.DismissNotice -> _state.update { it.copy(notice = null) }
        }
    }

    internal suspend fun applyCefrLevel(level: String) {
        val current = settingsRepository.current() ?: return
        if (SettingsRules.rankOf(level) < 0) return
        val minDifficulty = SettingsRules.normalizeMinDifficulty(level, current.minDifficultyToHighlight)
        if (level == current.cefrLevel && minDifficulty == current.minDifficultyToHighlight) return
        settingsRepository.update(
            SettingsPatch(
                cefrLevel = level,
                minDifficultyToHighlight = minDifficulty.takeIf { it != current.minDifficultyToHighlight }
            )
        )
        notifySaved()
    }

    internal suspend fun applyMinDifficulty(level: String) {
        val current = settingsRepository.current() ?: return
        if (!SettingsRules.isMinDifficultyAllowed(current.cefrLevel, level)) {
            notifyInvalid(SettingsInput.MIN_DIFFICULTY)
            return
        }
        if (level == current.minDifficultyToHighlight) return
        settingsRepository.update(SettingsPatch(minDifficultyToHighlight = level))
        notifySaved()
    }

    internal suspend fun applyVocabAssist(enabled: Boolean) {
        val current = settingsRepository.current() ?: return
        if (enabled == current.vocabAssist) return
        settingsRepository.update(SettingsPatch(vocabAssist = enabled))
        notifySaved()
    }

    internal suspend fun applyMarkdownWarnThreshold(value: Int) {
        if (value !in 0..SettingsLimits.MAX_MARKDOWN_WARN_THRESHOLD) {
            notifyInvalid(SettingsInput.MARKDOWN_THRESHOLD)
            return
        }
        val current = settingsRepository.current() ?: return
        if (value == current.markdownWarnThreshold) return
        settingsRepository.update(SettingsPatch(markdownWarnThreshold = value))
        notifySaved()
    }

    /** Saves the signatures editor; an empty value restores the server default. */
    internal suspend fun applyBotWallSignatures(value: String) {
        if (value.length > SettingsLimits.MAX_BOT_WALL_SIGNATURES_LEN) {
            notifyInvalid(SettingsInput.BOT_WALL_SIGNATURES)
            return
        }
        val current = settingsRepository.current() ?: return
        if (value == current.botWallSignatures) return
        settingsRepository.update(SettingsPatch(botWallSignatures = value))
        notifySaved()
    }

    internal suspend fun applyFontSize(value: String) {
        if (!SettingsRules.isFontSize(value)) return
        val current = settingsRepository.current() ?: return
        if (value == current.fontSize) return
        settingsRepository.update(SettingsPatch(fontSize = value))
        notifySaved()
    }

    internal suspend fun applyLineHeight(value: String) {
        if (!SettingsRules.isLineHeight(value)) return
        val current = settingsRepository.current() ?: return
        if (value == current.lineHeight) return
        settingsRepository.update(SettingsPatch(lineHeight = value))
        notifySaved()
    }

    internal suspend fun applyPublicPageTtl(hours: Int) {
        if (!PublishUtils.isValidTtl(hours)) {
            notifyInvalid(SettingsInput.PUBLIC_TTL)
            return
        }
        val current = settingsRepository.current() ?: return
        if (hours == current.publicPageTtlHours) return
        settingsRepository.update(SettingsPatch(publicPageTtlHours = hours))
        notifySaved()
    }

    internal suspend fun applyReaderFont(font: ReaderFont) {
        devicePrefsStore.setReaderFont(font)
    }

    internal suspend fun applyTheme(theme: ReaderTheme) {
        devicePrefsStore.setReaderTheme(theme)
    }

    internal suspend fun applyReaderWidth(width: ReaderWidth) {
        devicePrefsStore.setReaderWidth(width)
    }

    internal suspend fun applyUnderlines(enabled: Boolean) {
        devicePrefsStore.setShowReaderMarks(enabled)
    }

    /**
     * Signs out without waiting for the server.
     *
     * The repository drops the session and cancels the periodic worker even when
     * the logout call cannot reach the server.
     */
    internal suspend fun signOut() {
        _state.update { it.copy(task = SettingsTask.SIGN_OUT) }
        authRepository.logout()
        _state.update { it.copy(task = null, notice = SettingsNotice.SignedOut) }
    }

    /** Points the app at another server, discarding the cache of the old one. */
    internal suspend fun switchServer(rawUrl: String) {
        val url = normalizeServerUrl(rawUrl)
        if (url == null) {
            notifyInvalid(SettingsInput.SERVER_URL)
            return
        }
        if (url == authStore.snapshot().serverUrl) return
        _state.update { it.copy(task = SettingsTask.SWITCH_SERVER) }
        syncWorkScheduler.cancelPeriodicSync()
        withContext(Dispatchers.IO) { database.clearAllTables() }
        authStore.clearAll()
        authStore.setServerUrl(url)
        refreshStorage()
        _state.update { it.copy(task = null, notice = SettingsNotice.ServerSwitched) }
    }

    /** Probes the saved server without changing the stored address. */
    internal suspend fun testConnection() {
        val url = authStore.snapshot().serverUrl
        if (url.isNullOrBlank()) {
            notifyInvalid(SettingsInput.SERVER_URL)
            return
        }
        _state.update { it.copy(task = SettingsTask.TEST_CONNECTION) }
        val notice = try {
            api.probeServer(url)
            SettingsNotice.ConnectionOk
        } catch (_: ApiError) {
            SettingsNotice.ConnectionFailed
        }
        _state.update { it.copy(task = null, notice = notice) }
    }

    internal suspend fun syncNow() {
        _state.update { it.copy(task = SettingsTask.SYNC) }
        val result = syncEngine.sync()
        refreshStorage()
        _state.update { it.copy(task = null, notice = result.toNotice()) }
    }

    internal suspend fun applyBackgroundInterval(minutes: Int) {
        val interval = SettingsRules.normalizeBackgroundInterval(minutes)
        devicePrefsStore.setBackgroundSyncIntervalMinutes(interval)
        syncWorkScheduler.schedulePeriodicSync()
    }

    internal suspend fun refreshStorage() {
        val stats = database.localStoreDao().cacheStats()
        val databaseBytes = withContext(Dispatchers.IO) {
            context.getDatabasePath(DeepReaderDatabase.NAME).length()
        }
        val imageBytes = imageCacheBytes()
        _state.update {
            it.copy(
                storage = StorageMetrics(
                    articles = stats.articles,
                    payloads = stats.payloads,
                    pendingWrites = stats.outboxEntries,
                    databaseBytes = databaseBytes,
                    imageCacheBytes = imageBytes,
                    loaded = true
                )
            )
        }
    }

    /** Drops cached article bodies and images, keeping the outbox and session. */
    internal suspend fun clearCache() {
        _state.update { it.copy(task = SettingsTask.CLEAR_CACHE) }
        database.localStoreDao().clearCachedPayloads()
        clearImageCache()
        refreshStorage()
        _state.update { it.copy(task = null, notice = SettingsNotice.CacheCleared) }
    }

    /** Clears the sync cursor so the next pull is a full snapshot. */
    internal suspend fun forceFullResync() {
        _state.update { it.copy(task = SettingsTask.FULL_RESYNC) }
        database.syncStateDao().clearCursor()
        val result = syncEngine.sync()
        refreshStorage()
        _state.update { it.copy(task = null, notice = result.toNotice()) }
    }

    private fun observeSnapshot() {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _state.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            devicePrefsStore.prefs.collect { prefs ->
                _state.update { it.copy(devicePrefs = prefs) }
            }
        }
        viewModelScope.launch {
            authStore.state.collect { auth ->
                _state.update { it.copy(username = auth.username, serverUrl = auth.serverUrl) }
            }
        }
        viewModelScope.launch {
            database.syncStateDao().observe().collect { snapshot ->
                _state.update {
                    it.copy(serverInfo = snapshot?.serverInfo, lastSyncedAt = snapshot?.lastSyncedAt)
                }
            }
        }
        viewModelScope.launch {
            syncEngine.isSyncing.collect { syncing ->
                _state.update { it.copy(syncing = syncing) }
            }
        }
    }

    private fun onReadingEvent(event: SettingsEvent.Reading) {
        when (event) {
            is SettingsEvent.Reading.SetCefrLevel -> launchAction { applyCefrLevel(event.level) }
            is SettingsEvent.Reading.SetMinDifficulty -> launchAction { applyMinDifficulty(event.level) }
            is SettingsEvent.Reading.SetVocabAssist -> launchAction { applyVocabAssist(event.enabled) }
            is SettingsEvent.Reading.SetMarkdownWarnThreshold ->
                launchAction { applyMarkdownWarnThreshold(event.value) }
            is SettingsEvent.Reading.SaveBotWallSignatures ->
                launchAction { applyBotWallSignatures(event.value) }
            SettingsEvent.Reading.ResetBotWallSignatures -> launchAction { applyBotWallSignatures("") }
        }
    }

    private fun onAppearanceEvent(event: SettingsEvent.Appearance) {
        when (event) {
            is SettingsEvent.Appearance.SetFont -> launchAction { applyReaderFont(event.font) }
            is SettingsEvent.Appearance.SetTheme -> launchAction { applyTheme(event.theme) }
            is SettingsEvent.Appearance.SetFontSize -> launchAction { applyFontSize(event.value) }
            is SettingsEvent.Appearance.SetLineHeight -> launchAction { applyLineHeight(event.value) }
            is SettingsEvent.Appearance.SetWidth -> launchAction { applyReaderWidth(event.width) }
            is SettingsEvent.Appearance.SetUnderlines -> launchAction { applyUnderlines(event.enabled) }
        }
    }

    private fun onDeviceEvent(event: SettingsEvent.Device) {
        when (event) {
            SettingsEvent.Device.SignOut -> launchAction { signOut() }
            is SettingsEvent.Device.SwitchServer -> launchAction { switchServer(event.url) }
            SettingsEvent.Device.TestConnection -> launchAction { testConnection() }
            SettingsEvent.Device.SyncNow -> launchAction { syncNow() }
            is SettingsEvent.Device.SetBackgroundInterval ->
                launchAction { applyBackgroundInterval(event.minutes) }
        }
    }

    private fun onStorageEvent(event: SettingsEvent.Storage) {
        when (event) {
            SettingsEvent.Storage.ClearCache -> launchAction { clearCache() }
            SettingsEvent.Storage.FullResync -> launchAction { forceFullResync() }
            SettingsEvent.Storage.Refresh -> launchAction { refreshStorage() }
        }
    }

    private fun launchAction(action: suspend () -> Unit) {
        viewModelScope.launch { action() }
    }

    private fun notifySaved() {
        _state.update { it.copy(notice = SettingsNotice.SettingsSaved) }
    }

    private fun notifyInvalid(input: SettingsInput) {
        _state.update { it.copy(notice = SettingsNotice.InvalidInput(input)) }
    }

    private suspend fun imageCacheBytes(): Long = withContext(Dispatchers.IO) {
        runCatching { SingletonImageLoader.get(context).diskCache?.size ?: 0L }.getOrDefault(0L)
    }

    private suspend fun clearImageCache() {
        withContext(Dispatchers.IO) {
            runCatching { SingletonImageLoader.get(context).diskCache?.clear() }
        }
    }
}

private fun SyncResult.toNotice(): SettingsNotice = when (this) {
    SyncResult.SYNCED -> SettingsNotice.SyncCompleted
    SyncResult.OFFLINE -> SettingsNotice.SyncOffline
    else -> SettingsNotice.SyncFailed
}
