package ru.tinyops.deepreader.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsLimits
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.publish.PublishUtils
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.api.ConfigResult
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.probeServer
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.backup.BackupExporter
import ru.tinyops.deepreader.data.backup.BackupFormatException
import ru.tinyops.deepreader.data.backup.BackupImportOptions
import ru.tinyops.deepreader.data.backup.BackupImporter
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.images.articleImageCacheBytes
import ru.tinyops.deepreader.data.images.articleImageCacheDirectory
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.local.LocalToServerMigrator
import ru.tinyops.deepreader.data.local.ServerConnectService
import ru.tinyops.deepreader.data.local.ServerToLocalMigrator
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.data.prefs.ReaderFont
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.ReaderWidth
import ru.tinyops.deepreader.data.prefs.StageTarget
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncResult
import ru.tinyops.deepreader.data.work.SyncWorkScheduler
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConsent
import ru.tinyops.deepreader.ui.components.utf8ByteCount
import ru.tinyops.deepreader.ui.connect.normalizeServerUrl

/** On-device cache measurements shown in the storage section. */
data class StorageMetrics(
    val articles: Int = 0,
    val payloads: Int = 0,
    val pendingWrites: Int = 0,
    val databaseBytes: Long = 0,
    val imageCacheBytes: Long = 0,
    val audioCacheBytes: Long = 0,
    val loaded: Boolean = false
)

/** Long running action that disables its trigger while it runs. */
enum class SettingsTask {
    SIGN_OUT,
    SWITCH_SERVER,
    TEST_CONNECTION,
    SYNC,
    CLEAR_CACHE,
    FULL_RESYNC,
    DOWNLOAD_OFFLINE,
    EXPORT_BACKUP,
    IMPORT_BACKUP
}

/** Progress of the bulk offline download, counted in articles. */
data class OfflineDownloadProgress(val done: Int, val total: Int)

/** Input that failed local validation. */
enum class SettingsInput {
    MIN_DIFFICULTY,
    MARKDOWN_THRESHOLD,
    PUBLIC_TTL,
    SERVER_URL,
    BOT_WALL_SIGNATURES
}

/** Short feedback line shown at the top of a settings section. */
sealed interface SettingsNotice {
    data object SettingsSaved : SettingsNotice
    data object SyncCompleted : SettingsNotice
    data object SyncOffline : SettingsNotice
    data object SyncFailed : SettingsNotice
    data object ConnectionOk : SettingsNotice
    data object ConnectionFailed : SettingsNotice
    data object CacheCleared : SettingsNotice
    data object ImageCacheCleared : SettingsNotice
    data object SignedOut : SettingsNotice
    data object ServerSwitched : SettingsNotice
    data class OfflineDownloaded(val count: Int) : SettingsNotice
    data object OfflineDownloadOffline : SettingsNotice
    data object OfflineDownloadFailed : SettingsNotice
    data object BackupExported : SettingsNotice
    data object BackupImported : SettingsNotice
    data object BackupImportedWithoutKeys : SettingsNotice
    data object BackupNotReadable : SettingsNotice
    data object BackupFailed : SettingsNotice
    data class InvalidInput(val input: SettingsInput) : SettingsNotice
}

/** What a synced settings section renders. */
data class SettingsUiState(
    val settings: Settings? = null,
    val serverInfo: ServerInfo? = null,
    val lastSyncedAt: String? = null,
    val devicePrefs: DevicePrefs = DevicePrefs(),
    /** On-device model profiles, used when processing runs here in server mode. */
    val localProviders: List<LlmProvider> = emptyList(),
    val username: String? = null,
    val serverUrl: String? = null,
    val storage: StorageMetrics = StorageMetrics(),
    /** Set while the bulk offline download runs. */
    val offlineDownload: OfflineDownloadProgress? = null,
    /** Archive waiting for the user to confirm the import. */
    val backupPreview: BackupPreviewSelection? = null,
    /** Progress of the backup operation that is running now. */
    val backupProgress: BackupProgress? = null,
    val syncing: Boolean = false,
    val task: SettingsTask? = null,
    val notice: SettingsNotice? = null,
    /** How the install gets its data; standalone hides the server-only sections. */
    val mode: AppMode = AppMode.UNCONFIGURED,
    /** True when the build carries a Sentry DSN, so the consent switch makes sense. */
    val telemetryAvailable: Boolean = false
)

/** Every user action a settings section can raise. */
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
        data class SetMotionCuesMode(val mode: MotionCuesMode) : Appearance
    }

    sealed interface Device : SettingsEvent {
        data object SignOut : Device
        data class SwitchServer(val url: String) : Device
        data object TestConnection : Device
        data object SyncNow : Device
        data class SetBackgroundInterval(val minutes: Int) : Device
        data class SetPrefetchImages(val enabled: Boolean) : Device
        data class SetPrefetchImagesWifiOnly(val enabled: Boolean) : Device
        data class SetSendErrorReports(val enabled: Boolean) : Device
        data object StartStandaloneSwitch : Device
        data object StartServerConnect : Device
    }

    sealed interface Public : SettingsEvent {
        data class SetTtl(val hours: Int) : Public
    }

    sealed interface Processing : SettingsEvent {
        data class SetDownloadTarget(val target: StageTarget) : Processing
        data class SetProcessTarget(val target: StageTarget) : Processing
    }

    sealed interface Storage : SettingsEvent {
        data object ClearCache : Storage
        data object FullResync : Storage
        data object DownloadAllOffline : Storage
        data object Refresh : Storage
        data class ExportBackup(val uri: Uri) : Storage
        data class InspectBackup(val uri: Uri) : Storage
        data class ImportBackup(val uri: Uri, val options: BackupImportOptions) : Storage
        data object DismissBackupPreview : Storage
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
@Suppress("TooManyFunctions", "LongParameterList")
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
    private val transcriptionRepository: TranscriptionRepository,
    private val api: DeepReaderApi,
    private val articles: ArticleRepository,
    private val backupExporter: BackupExporter,
    private val backupImporter: BackupImporter,
    private val localProviders: LocalLlmProviderStore,
    private val telemetryConsent: TelemetryConsent,
    private val telemetry: SentryReporter,
    serverToLocal: ServerToLocalMigrator,
    localToServer: LocalToServerMigrator,
    serverConnect: ServerConnectService
) : ViewModel() {
    private val _state = MutableStateFlow(
        SettingsUiState(telemetryAvailable = telemetryConsent.isAvailable)
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val modeSwitch = ModeSwitchController(
        scope = viewModelScope,
        database = database,
        serverToLocal = serverToLocal,
        localToServer = localToServer,
        serverConnect = serverConnect,
        telemetry = telemetry
    )

    /** Dialog state of the standalone and server switch flows. */
    val modeSwitchState: StateFlow<ModeSwitchState> = modeSwitch.state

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
            is SettingsEvent.Processing -> onProcessingEvent(event)
            is SettingsEvent.Device -> onDeviceEvent(event)
            is SettingsEvent.Storage -> onStorageEvent(event)
            SettingsEvent.DismissNotice -> _state.update { it.copy(notice = null) }
        }
    }

    /** Routes one mode switch dialog action to the controller. */
    fun onModeSwitchEvent(event: ModeSwitchEvent) = modeSwitch.onEvent(event)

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
        if (utf8ByteCount(value) > SettingsLimits.MAX_BOT_WALL_SIGNATURES_LEN) {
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

    internal suspend fun applyMotionCuesMode(mode: MotionCuesMode) {
        devicePrefsStore.setMotionCuesMode(mode)
    }

    /**
     * Signs out without waiting for the server.
     *
     * The repository drops the session and cancels the periodic worker even when
     * the logout call cannot reach the server.
     */
    internal suspend fun signOut() {
        if (_state.value.task != null) return
        _state.update { it.copy(task = SettingsTask.SIGN_OUT) }
        try {
            authRepository.logout()
            _state.update { it.copy(notice = SettingsNotice.SignedOut) }
        } finally {
            _state.update { it.copy(task = null) }
        }
    }

    /** Points the app at another server, discarding the cache of the old one. */
    internal suspend fun switchServer(rawUrl: String) {
        if (_state.value.task != null) return
        val url = normalizeServerUrl(rawUrl)
        if (url == null) {
            notifyInvalid(SettingsInput.SERVER_URL)
            return
        }
        if (url == authStore.snapshot().serverUrl) return
        _state.update { it.copy(task = SettingsTask.SWITCH_SERVER) }
        try {
            syncEngine.runExclusive {
                syncWorkScheduler.cancelAllSyncWork()
                authStore.clearAll()
                devicePrefsStore.setLastLoginUsername("")
                transcriptionRepository.cancelAllAndClear()
                withContext(Dispatchers.IO) { database.clearAllTables() }
                authStore.setServerUrl(url)
            }
            refreshStorage()
            _state.update { it.copy(notice = SettingsNotice.ServerSwitched) }
        } finally {
            _state.update { it.copy(task = null) }
        }
    }

    /** Probes the saved server without changing the stored address. */
    internal suspend fun testConnection() {
        if (_state.value.task != null) return
        val url = authStore.snapshot().serverUrl
        if (url.isNullOrBlank()) {
            notifyInvalid(SettingsInput.SERVER_URL)
            return
        }
        _state.update { it.copy(task = SettingsTask.TEST_CONNECTION) }
        try {
            val notice = try {
                val result = api.probeServer(url)
                val passkeyEnabled = when (result) {
                    is ConfigResult.Authenticated -> result.config.auth.passkeyEnabled
                    is ConfigResult.Unauthenticated -> result.auth.passkeyEnabled
                }
                if (authStore.snapshot().passkeyEnabled != passkeyEnabled) {
                    authStore.setPasskeyEnabled(passkeyEnabled)
                }
                SettingsNotice.ConnectionOk
            } catch (_: ApiError) {
                SettingsNotice.ConnectionFailed
            }
            _state.update { it.copy(notice = notice) }
        } finally {
            _state.update { it.copy(task = null) }
        }
    }

    internal suspend fun syncNow() {
        if (_state.value.task != null) return
        _state.update { it.copy(task = SettingsTask.SYNC) }
        try {
            val result = syncEngine.sync()
            refreshStorage()
            _state.update { it.copy(notice = result.toNotice()) }
        } finally {
            _state.update { it.copy(task = null) }
        }
    }

    internal suspend fun applyBackgroundInterval(minutes: Int) {
        val interval = SettingsRules.normalizeBackgroundInterval(minutes)
        devicePrefsStore.setBackgroundSyncIntervalMinutes(interval)
        syncWorkScheduler.schedulePeriodicSync()
    }

    /** Enables background image prefetching, which keeps articles readable offline. */
    internal suspend fun applyPrefetchImages(enabled: Boolean) {
        devicePrefsStore.setPrefetchImages(enabled)
    }

    /** Restricts image prefetching to unmetered networks. */
    internal suspend fun applyPrefetchImagesWifiOnly(enabled: Boolean) {
        devicePrefsStore.setPrefetchImagesWifiOnly(enabled)
    }

    /** Persists the consent and starts or stops the SDK in the running process. */
    internal suspend fun applySendErrorReports(enabled: Boolean) {
        telemetryConsent.setEnabled(enabled)
    }

    internal suspend fun applyDownloadTarget(target: StageTarget) {
        if (devicePrefsStore.current().downloadTarget == target) return
        devicePrefsStore.setDownloadTarget(target)
        notifySaved()
    }

    internal suspend fun applyProcessTarget(target: StageTarget) {
        if (devicePrefsStore.current().processTarget == target) return
        devicePrefsStore.setProcessTarget(target)
        notifySaved()
    }

    internal suspend fun refreshStorage() {
        val stats = database.localStoreDao().cacheStats()
        val databaseBytes = withContext(Dispatchers.IO) {
            val dbFile = context.getDatabasePath(DeepReaderDatabase.NAME)
            val walFile = java.io.File("${dbFile.path}-wal")
            val shmFile = java.io.File("${dbFile.path}-shm")
            dbFile.length() + walFile.length() + shmFile.length()
        }
        val imageBytes = imageCacheBytes()
        val audioBytes = transcriptionRepository.audioCacheBytes()
        _state.update {
            it.copy(
                storage = StorageMetrics(
                    articles = stats.articles,
                    payloads = stats.payloads,
                    pendingWrites = stats.outboxEntries,
                    databaseBytes = databaseBytes,
                    imageCacheBytes = imageBytes,
                    audioCacheBytes = audioBytes,
                    loaded = true
                )
            )
        }
    }

    /**
     * Drops cached article bodies and images in server mode, and only images in
     * standalone mode, where the cached bodies are the library itself. Temporary
     * audio of jobs that are not running is always removed.
     */
    internal suspend fun clearCache() {
        if (_state.value.task != null) return
        val local = authStore.snapshot().mode == AppMode.LOCAL
        _state.update { it.copy(task = SettingsTask.CLEAR_CACHE) }
        try {
            if (!local) database.localStoreDao().clearCachedPayloads()
            clearImageCache()
            transcriptionRepository.clearInactiveAudioCache()
            refreshStorage()
            _state.update {
                it.copy(notice = if (local) SettingsNotice.ImageCacheCleared else SettingsNotice.CacheCleared)
            }
        } finally {
            _state.update { it.copy(task = null) }
        }
    }

    /** Clears the sync cursor so the next pull is a full snapshot. */
    internal suspend fun forceFullResync() {
        if (_state.value.task != null) return
        _state.update { it.copy(task = SettingsTask.FULL_RESYNC) }
        try {
            database.syncStateDao().clearCursor()
            val result = syncEngine.sync()
            refreshStorage()
            _state.update { it.copy(notice = result.toNotice()) }
        } finally {
            _state.update { it.copy(task = null) }
        }
    }

    /**
     * Fetches every missing or stale body of an enriched article.
     *
     * The loop stops at the first offline failure and keeps the download
     * resumable: the payload freshness query still reports the rows that were
     * not cached.
     */
    internal suspend fun downloadAllOffline() {
        if (_state.value.task != null) return
        val ids = database.articlePayloadDao().stalePayloadIds()
        if (ids.isEmpty()) {
            _state.update { it.copy(notice = SettingsNotice.OfflineDownloaded(0)) }
            return
        }
        _state.update {
            it.copy(
                task = SettingsTask.DOWNLOAD_OFFLINE,
                offlineDownload = OfflineDownloadProgress(done = 0, total = ids.size)
            )
        }
        var downloaded = 0
        var failed = false
        var offline = false
        try {
            for ((index, id) in ids.withIndex()) {
                when (fetchPayload(id)) {
                    PayloadFetch.READY -> downloaded++
                    PayloadFetch.RETRY -> failed = true
                    PayloadFetch.OFFLINE -> {
                        offline = true
                        break
                    }
                }
                _state.update {
                    it.copy(offlineDownload = OfflineDownloadProgress(done = index + 1, total = ids.size))
                }
            }
            refreshStorage()
            val notice = when {
                offline -> SettingsNotice.OfflineDownloadOffline
                failed -> SettingsNotice.OfflineDownloadFailed
                else -> SettingsNotice.OfflineDownloaded(downloaded)
            }
            _state.update { it.copy(notice = notice) }
        } finally {
            _state.update { it.copy(task = null, offlineDownload = null) }
        }
    }

    /** One bulk-download step, separating an offline stop from a retryable failure. */
    @Suppress("SwallowedException")
    private suspend fun fetchPayload(id: String): PayloadFetch = try {
        if (articles.refreshPayload(id) is ArticleFetchResult.Ready) PayloadFetch.READY else PayloadFetch.RETRY
    } catch (_: ApiError.OfflineError) {
        PayloadFetch.OFFLINE
    } catch (error: ApiError) {
        AppLog.warn(TAG, "Offline download step failed (${error.javaClass.simpleName})")
        PayloadFetch.RETRY
    }

    /** Writes the library archive to the document the user chose. */
    internal suspend fun exportBackup(uri: Uri) = runBackup(SettingsTask.EXPORT_BACKUP) {
        withContext(Dispatchers.IO) { openBackupOutput(uri).use { backupExporter.export(it) } }
        _state.update { it.copy(notice = SettingsNotice.BackupExported) }
    }

    /** Validates the chosen archive and opens the import preview. */
    internal suspend fun inspectBackup(uri: Uri) = runBackup(SettingsTask.IMPORT_BACKUP) {
        val preview = withContext(Dispatchers.IO) { backupImporter.inspect { openBackupInput(uri) } }
        _state.update { it.copy(backupPreview = BackupPreviewSelection(uri, preview)) }
    }

    /** Applies the archive the user confirmed in the preview dialog. */
    internal suspend fun importBackup(uri: Uri, options: BackupImportOptions) {
        runBackup(SettingsTask.IMPORT_BACKUP) {
            _state.update { it.copy(backupPreview = null, backupProgress = BackupProgress(done = 0, total = 0)) }
            val result = withContext(Dispatchers.IO) {
                backupImporter.import({ openBackupInput(uri) }, options) { done, total ->
                    _state.update { it.copy(backupProgress = BackupProgress(done, total)) }
                }
            }
            refreshStorage()
            val notice = if (result.providersWithoutKeys) {
                SettingsNotice.BackupImportedWithoutKeys
            } else {
                SettingsNotice.BackupImported
            }
            _state.update { it.copy(notice = notice) }
        }
    }

    /**
     * Runs one backup operation behind the shared task guard.
     *
     * A damaged archive and a failed document handshake report different
     * notices; anything else that the storage framework raises is treated as a
     * failed operation so a picker callback never crashes the hub.
     */
    @Suppress("SwallowedException")
    private suspend fun runBackup(task: SettingsTask, block: suspend () -> Unit) {
        if (_state.value.task != null) return
        _state.update { it.copy(task = task) }
        try {
            block()
        } catch (error: BackupFormatException) {
            AppLog.warn(TAG, "Backup archive is not readable", error)
            _state.update { it.copy(notice = SettingsNotice.BackupNotReadable) }
        } catch (error: IOException) {
            AppLog.warn(TAG, "Backup document could not be read or written", error)
            _state.update { it.copy(notice = SettingsNotice.BackupFailed) }
        } catch (error: SecurityException) {
            AppLog.warn(TAG, "Backup document access was denied", error)
            _state.update { it.copy(notice = SettingsNotice.BackupFailed) }
        } finally {
            _state.update { it.copy(task = null, backupProgress = null) }
        }
    }

    private fun openBackupOutput(uri: Uri): OutputStream =
        context.contentResolver.openOutputStream(uri) ?: throw IOException("Selected document is not writable")

    private fun openBackupInput(uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw IOException("Selected document is not readable")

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
                _state.update { it.copy(username = auth.username, serverUrl = auth.serverUrl, mode = auth.mode) }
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
        viewModelScope.launch {
            localProviders.observeAll().collect { providers ->
                _state.update { it.copy(localProviders = providers) }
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
            is SettingsEvent.Appearance.SetMotionCuesMode -> launchAction { applyMotionCuesMode(event.mode) }
        }
    }

    private fun onProcessingEvent(event: SettingsEvent.Processing) {
        when (event) {
            is SettingsEvent.Processing.SetDownloadTarget -> launchAction { applyDownloadTarget(event.target) }
            is SettingsEvent.Processing.SetProcessTarget -> launchAction { applyProcessTarget(event.target) }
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
            is SettingsEvent.Device.SetPrefetchImages -> launchAction { applyPrefetchImages(event.enabled) }
            is SettingsEvent.Device.SetPrefetchImagesWifiOnly ->
                launchAction { applyPrefetchImagesWifiOnly(event.enabled) }
            is SettingsEvent.Device.SetSendErrorReports ->
                launchAction { applySendErrorReports(event.enabled) }
            SettingsEvent.Device.StartStandaloneSwitch -> modeSwitch.onEvent(ModeSwitchEvent.StartDisconnect)
            SettingsEvent.Device.StartServerConnect -> modeSwitch.onEvent(ModeSwitchEvent.StartConnect)
        }
    }

    private fun onStorageEvent(event: SettingsEvent.Storage) {
        when (event) {
            SettingsEvent.Storage.ClearCache -> launchAction { clearCache() }
            SettingsEvent.Storage.FullResync -> launchAction { forceFullResync() }
            SettingsEvent.Storage.DownloadAllOffline -> launchAction { downloadAllOffline() }
            SettingsEvent.Storage.Refresh -> launchAction { refreshStorage() }
            is SettingsEvent.Storage.ExportBackup -> launchAction { exportBackup(event.uri) }
            is SettingsEvent.Storage.InspectBackup -> launchAction { inspectBackup(event.uri) }
            is SettingsEvent.Storage.ImportBackup -> launchAction { importBackup(event.uri, event.options) }
            SettingsEvent.Storage.DismissBackupPreview -> _state.update { it.copy(backupPreview = null) }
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
        runCatching { articleImageCacheBytes(context) }.getOrDefault(0L)
    }

    private suspend fun clearImageCache() {
        withContext(Dispatchers.IO) {
            runCatching {
                val loader = SingletonImageLoader.get(context)
                loader.diskCache?.clear()
                loader.memoryCache?.clear()
            }.onFailure {
                val directory = articleImageCacheDirectory(context)
                directory.deleteRecursively()
            }
        }
    }

    private companion object {
        const val TAG = "Settings"
    }
}

private fun SyncResult.toNotice(): SettingsNotice = when (this) {
    SyncResult.SYNCED -> SettingsNotice.SyncCompleted
    SyncResult.OFFLINE -> SettingsNotice.SyncOffline
    else -> SettingsNotice.SyncFailed
}

/** Result of fetching one payload during a bulk offline download. */
private enum class PayloadFetch { READY, RETRY, OFFLINE }
