package ru.tinyops.deepreader.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.log.AppLogArchive
import ru.tinyops.deepreader.data.log.LogEntry
import ru.tinyops.deepreader.data.log.LogLevel
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore

/** What the application log section renders. */
data class AppLogUiState(
    val enabled: Boolean = false,
    val level: LogLevel = LogLevel.INFO,
    val entries: List<LogEntry> = emptyList(),
    val sharing: Boolean = false,
    val shareFailed: Boolean = false
)

/** Levels offered by the viewer, in display order. */
val APP_LOG_LEVELS: List<LogLevel> = listOf(LogLevel.INFO, LogLevel.ERROR, LogLevel.DEBUG)

/**
 * Drives the application log section.
 *
 * The log itself is always recorded; this view model only exposes the buffered
 * entries at the selected level when the user turned the section on.
 */
@HiltViewModel
class AppLogViewModel @Inject constructor(
    private val devicePrefsStore: DevicePrefsStore,
    private val archive: AppLogArchive
) : ViewModel() {
    private val _state = MutableStateFlow(AppLogUiState())
    val state: StateFlow<AppLogUiState> = _state.asStateFlow()

    private val shareChannel = Channel<Uri>(Channel.BUFFERED)
    val shareRequests: Flow<Uri> = shareChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            combine(devicePrefsStore.prefs, AppLog.entries) { prefs, entries ->
                val visible = if (prefs.appLogEnabled) {
                    entries.filter { it.level.ordinal >= prefs.appLogLevel.ordinal }.takeLast(MAX_VISIBLE_ENTRIES)
                } else {
                    emptyList()
                }
                Triple(prefs.appLogEnabled, prefs.appLogLevel, visible)
            }.collect { (enabled, level, entries) ->
                _state.update { it.copy(enabled = enabled, level = level, entries = entries) }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { devicePrefsStore.setAppLogEnabled(enabled) }
    }

    fun setLevel(level: LogLevel) {
        viewModelScope.launch { devicePrefsStore.setAppLogLevel(level) }
    }

    /** Builds the archive and hands its content URI to the share sheet. */
    @Suppress("TooGenericExceptionCaught")
    fun share() {
        if (_state.value.sharing) return
        _state.update { it.copy(sharing = true, shareFailed = false) }
        viewModelScope.launch {
            try {
                shareChannel.send(archive.create(_state.value.level))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _state.update { it.copy(shareFailed = true) }
            } finally {
                _state.update { it.copy(sharing = false) }
            }
        }
    }

    private companion object {
        const val MAX_VISIBLE_ENTRIES = 1000
    }
}
