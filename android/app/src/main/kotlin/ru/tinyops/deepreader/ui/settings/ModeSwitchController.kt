package ru.tinyops.deepreader.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.local.CandidateServer
import ru.tinyops.deepreader.data.local.CandidateSession
import ru.tinyops.deepreader.data.local.LocalToServerMigrator
import ru.tinyops.deepreader.data.local.ServerConnectService
import ru.tinyops.deepreader.data.local.ServerToLocalMigrator
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.reportFailure
import ru.tinyops.deepreader.ui.connect.ConnectError
import ru.tinyops.deepreader.ui.connect.normalizeServerUrl
import ru.tinyops.deepreader.ui.connect.toConnectError

/** What the mode switch dialog host shows. */
sealed interface ModeSwitchState {
    /** No dialog is open. */
    data object Hidden : ModeSwitchState

    /** Pre-flight of the standalone switch, before anything is committed. */
    data class DisconnectOptions(
        val preflight: ServerToLocalMigrator.Preflight,
        val downloadMissing: Boolean,
        val syncPending: Boolean
    ) : ModeSwitchState

    /** A cancellable long running step; [message] is the migrator progress. */
    data class Working(val message: String?) : ModeSwitchState

    /** Address entry before the candidate server is probed. */
    data class ServerAddress(val draft: String, val busy: Boolean, val error: ConnectError?) : ModeSwitchState

    /** Account creation or sign in on the probed server. */
    data class Credentials(
        val serverUrl: String,
        val setup: Boolean,
        val username: String,
        val password: String,
        val busy: Boolean,
        val error: ConnectError?
    ) : ModeSwitchState

    /** What happens to the local library once a session exists. */
    data class MigrationChoice(
        val articles: Int,
        val words: Int,
        val overwriteSettings: Boolean
    ) : ModeSwitchState

    /** Final message of a finished or stopped attempt. */
    data class Result(val outcome: ModeSwitchOutcome) : ModeSwitchState
}

/** A message the result dialog renders. */
sealed interface ModeSwitchOutcome {
    data class SwitchedToLocal(val articlesWithoutText: Int) : ModeSwitchOutcome
    data class SwitchedToServer(
        val articles: Int,
        val words: Int,
        val settingsFailed: Boolean
    ) : ModeSwitchOutcome

    data object StartedFresh : ModeSwitchOutcome
    data class Incomplete(val articlesFailed: Int, val vocabFailed: Boolean) : ModeSwitchOutcome
    data object Failed : ModeSwitchOutcome
}

/** Every action the mode switch dialogs raise. */
sealed interface ModeSwitchEvent {
    data object StartDisconnect : ModeSwitchEvent
    data class SetDownloadMissing(val enabled: Boolean) : ModeSwitchEvent
    data class SetSyncPending(val enabled: Boolean) : ModeSwitchEvent
    data object ConfirmDisconnect : ModeSwitchEvent
    data object StartConnect : ModeSwitchEvent
    data class SetServerUrl(val value: String) : ModeSwitchEvent
    data object SubmitServerUrl : ModeSwitchEvent
    data class SetUsername(val value: String) : ModeSwitchEvent
    data class SetPassword(val value: String) : ModeSwitchEvent
    data object SubmitCredentials : ModeSwitchEvent
    data class SetOverwriteSettings(val enabled: Boolean) : ModeSwitchEvent
    data object Merge : ModeSwitchEvent
    data object StartFresh : ModeSwitchEvent
    data object Cancel : ModeSwitchEvent
    data object Dismiss : ModeSwitchEvent
}

/**
 * Runs the two mode switch flows and their dialogs.
 *
 * Probing, migration, and cancellation live here and in the migrators, so the
 * settings view model only forwards events. A connect flow never touches the
 * stored credentials or the library until the user chooses what happens to it.
 */
@Suppress("TooManyFunctions")
class ModeSwitchController(
    private val scope: CoroutineScope,
    private val database: DeepReaderDatabase,
    private val serverToLocal: ServerToLocalMigrator,
    private val localToServer: LocalToServerMigrator,
    private val serverConnect: ServerConnectService,
    private val telemetry: SentryReporter
) {
    private val _state = MutableStateFlow<ModeSwitchState>(ModeSwitchState.Hidden)
    val state: StateFlow<ModeSwitchState> = _state.asStateFlow()

    private var job: Job? = null
    private var pendingServer: CandidateServer? = null
    private var pendingSession: CandidateSession? = null

    @Suppress("CyclomaticComplexMethod")
    fun onEvent(event: ModeSwitchEvent) {
        when (event) {
            ModeSwitchEvent.StartDisconnect -> startDisconnect()
            is ModeSwitchEvent.SetDownloadMissing -> updateOptions { it.copy(downloadMissing = event.enabled) }
            is ModeSwitchEvent.SetSyncPending -> updateOptions { it.copy(syncPending = event.enabled) }
            ModeSwitchEvent.ConfirmDisconnect -> confirmDisconnect()
            ModeSwitchEvent.StartConnect -> startConnect()
            is ModeSwitchEvent.SetServerUrl -> updateAddress { it.copy(draft = event.value, error = null) }
            ModeSwitchEvent.SubmitServerUrl -> submitServerUrl()
            is ModeSwitchEvent.SetUsername -> updateCredentials { it.copy(username = event.value, error = null) }
            is ModeSwitchEvent.SetPassword -> updateCredentials { it.copy(password = event.value, error = null) }
            ModeSwitchEvent.SubmitCredentials -> submitCredentials()
            is ModeSwitchEvent.SetOverwriteSettings -> updateChoice {
                it.copy(overwriteSettings = event.enabled)
            }
            ModeSwitchEvent.Merge -> submitMerge()
            ModeSwitchEvent.StartFresh -> startFresh()
            ModeSwitchEvent.Cancel -> cancel()
            ModeSwitchEvent.Dismiss -> _state.value = ModeSwitchState.Hidden
        }
    }

    private fun startDisconnect() {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.value = ModeSwitchState.Working(message = null)
            val preflight = try {
                serverToLocal.preflight()
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError) {
                reportFailure(OPERATION_DISCONNECT_PREFLIGHT, error)
                _state.value = ModeSwitchState.Result(ModeSwitchOutcome.Failed)
                return@launch
            }
            _state.value = ModeSwitchState.DisconnectOptions(
                preflight = preflight,
                downloadMissing = preflight.online,
                syncPending = preflight.online
            )
        }
    }

    private fun confirmDisconnect() {
        if (job?.isActive == true) return
        val options = _state.value as? ModeSwitchState.DisconnectOptions ?: return
        job = scope.launch {
            _state.value = ModeSwitchState.Working(message = null)
            val report = try {
                serverToLocal.disconnectToLocal(
                    syncPendingFirst = options.syncPending && options.preflight.pendingOutboxCount > 0,
                    downloadMissingFirst = options.downloadMissing && options.preflight.missingPayloadsCount > 0
                ) { message -> _state.value = ModeSwitchState.Working(message) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError) {
                reportFailure(OPERATION_DISCONNECT, error)
                _state.value = ModeSwitchState.Result(ModeSwitchOutcome.Failed)
                return@launch
            }
            _state.value = ModeSwitchState.Result(
                ModeSwitchOutcome.SwitchedToLocal(articlesWithoutText = report.stillMissingPayloads)
            )
        }
    }

    private fun startConnect() {
        pendingServer = null
        pendingSession = null
        _state.value = ModeSwitchState.ServerAddress(draft = "", busy = false, error = null)
    }

    private fun submitServerUrl() {
        if (job?.isActive == true) return
        val current = _state.value as? ModeSwitchState.ServerAddress ?: return
        val serverUrl = normalizeServerUrl(current.draft)
        if (serverUrl == null) {
            _state.value = current.copy(error = ConnectError.InvalidUrl)
            return
        }
        job = scope.launch {
            _state.value = current.copy(busy = true, error = null)
            val server = try {
                serverConnect.probe(serverUrl)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError) {
                _state.value = current.copy(busy = false, error = error.toConnectError())
                return@launch
            }
            pendingServer = server
            _state.value = ModeSwitchState.Credentials(
                serverUrl = server.serverUrl,
                setup = !server.initialized,
                username = "",
                password = "",
                busy = false,
                error = null
            )
        }
    }

    private fun submitCredentials() {
        if (job?.isActive == true) return
        val server = pendingServer ?: return
        val current = _state.value as? ModeSwitchState.Credentials ?: return
        job = scope.launch {
            _state.value = current.copy(busy = true, error = null)
            val session = try {
                if (current.setup) {
                    serverConnect.setup(current.serverUrl, current.username, current.password)
                } else {
                    serverConnect.login(current.serverUrl, current.username, current.password)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError) {
                _state.value = current.copy(busy = false, error = error.toCredentialsError())
                return@launch
            }
            pendingSession = session
            val articles = database.articleMetaDao().count()
            val words = database.vocabDao().count()
            if (articles == 0 && words == 0) {
                submitMerge(overwriteSettings = false)
            } else {
                _state.value = ModeSwitchState.MigrationChoice(
                    articles = articles,
                    words = words,
                    overwriteSettings = !server.initialized
                )
            }
        }
    }

    private fun submitMerge() {
        val choice = _state.value as? ModeSwitchState.MigrationChoice ?: return
        submitMerge(overwriteSettings = choice.overwriteSettings)
    }

    private fun submitMerge(overwriteSettings: Boolean) {
        val session = pendingSession ?: return
        job = scope.launch {
            _state.value = ModeSwitchState.Working(message = null)
            val report = try {
                localToServer.merge(session, overwriteSettings) { message ->
                    _state.value = ModeSwitchState.Working(message)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError) {
                reportFailure(OPERATION_MERGE, error)
                _state.value = ModeSwitchState.Result(ModeSwitchOutcome.Failed)
                return@launch
            }
            val outcome = report.toOutcome(overwriteSettings)
            reportIncompleteMigration(outcome)
            _state.value = ModeSwitchState.Result(outcome)
        }
    }

    private fun startFresh() {
        if (job?.isActive == true) return
        val session = pendingSession ?: return
        job = scope.launch {
            _state.value = ModeSwitchState.Working(message = null)
            try {
                localToServer.replaceWithServer(session) { message ->
                    _state.value = ModeSwitchState.Working(message)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError) {
                reportFailure(OPERATION_START_FRESH, error)
                _state.value = ModeSwitchState.Result(ModeSwitchOutcome.Failed)
                return@launch
            }
            _state.value = ModeSwitchState.Result(ModeSwitchOutcome.StartedFresh)
        }
    }

    private fun cancel() {
        job?.cancel()
        job = null
        _state.value = ModeSwitchState.Hidden
    }

    private fun updateOptions(transform: (ModeSwitchState.DisconnectOptions) -> ModeSwitchState) {
        val current = _state.value as? ModeSwitchState.DisconnectOptions ?: return
        _state.value = transform(current)
    }

    private fun updateAddress(transform: (ModeSwitchState.ServerAddress) -> ModeSwitchState) {
        val current = _state.value as? ModeSwitchState.ServerAddress ?: return
        _state.value = transform(current)
    }

    private fun updateCredentials(transform: (ModeSwitchState.Credentials) -> ModeSwitchState) {
        val current = _state.value as? ModeSwitchState.Credentials ?: return
        _state.value = transform(current)
    }

    private fun updateChoice(transform: (ModeSwitchState.MigrationChoice) -> ModeSwitchState) {
        val current = _state.value as? ModeSwitchState.MigrationChoice ?: return
        _state.value = transform(current)
    }

    /** Logs and reports a step that stopped the flow, so support can see the cause. */
    private fun reportFailure(operation: String, error: ApiError) {
        val attributes = when (error) {
            is ApiError.UnauthorizedError -> mapOf(KEY_HTTP_STATUS to HTTP_UNAUTHORIZED)
            is ApiError.RateLimitedError -> mapOf(KEY_HTTP_STATUS to HTTP_TOO_MANY_REQUESTS)
            is ApiError.ClientError -> mapOf(KEY_HTTP_STATUS to error.status)
            is ApiError.ServerError -> mapOf(KEY_HTTP_STATUS to error.status)
            is ApiError.OfflineError -> emptyMap()
        }
        telemetry.reportFailure(TAG, TelemetryArea.SYNC, operation, error, attributes)
    }

    /** A partly uploaded library is not an exception, but it is still worth a report. */
    private fun reportIncompleteMigration(outcome: ModeSwitchOutcome) {
        if (outcome !is ModeSwitchOutcome.Incomplete) return
        AppLog.warn(TAG, "Server migration left ${outcome.articlesFailed} article(s) unuploaded")
        telemetry.captureWarning(
            TelemetryArea.SYNC.tag,
            "Server migration incomplete",
            mapOf(
                KEY_OPERATION to OPERATION_MERGE,
                KEY_ARTICLES_FAILED to outcome.articlesFailed,
                KEY_VOCAB_FAILED to outcome.vocabFailed
            )
        )
    }

    private fun ApiError.toCredentialsError(): ConnectError = when (this) {
        is ApiError.UnauthorizedError, is ApiError.ClientError -> ConnectError.Credentials
        else -> toConnectError()
    }

    private fun LocalToServerMigrator.Report.toOutcome(settingsRequested: Boolean): ModeSwitchOutcome = when {
        finalized -> ModeSwitchOutcome.SwitchedToServer(
            articles = articlesUploaded,
            words = vocabEventsAccepted,
            settingsFailed = settingsRequested && !settingsApplied
        )
        articlesFailed > 0 || vocabFailed -> ModeSwitchOutcome.Incomplete(
            articlesFailed = articlesFailed,
            vocabFailed = vocabFailed
        )
        else -> ModeSwitchOutcome.Failed
    }

    private companion object {
        const val TAG = "ModeSwitch"
        const val KEY_HTTP_STATUS = "http_status"
        const val KEY_OPERATION = "operation"
        const val KEY_ARTICLES_FAILED = "articles_failed"
        const val KEY_VOCAB_FAILED = "vocab_failed"
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val OPERATION_DISCONNECT_PREFLIGHT = "disconnect_preflight"
        const val OPERATION_DISCONNECT = "disconnect"
        const val OPERATION_MERGE = "migrate_to_server"
        const val OPERATION_START_FRESH = "replace_with_server"
    }
}
