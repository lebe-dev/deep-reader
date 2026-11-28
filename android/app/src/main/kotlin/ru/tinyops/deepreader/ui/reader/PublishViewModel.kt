package ru.tinyops.deepreader.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.core.model.PublishLimits
import ru.tinyops.deepreader.core.model.PublishStatus
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.publish.PublishUtils
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.PublishRepository
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.FlushStop
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.sync.SyncEngine

/** What the publish dialog renders. */
data class PublishUiState(
    val loading: Boolean = true,
    /** True when the link state cannot be checked; no action can start either. */
    val offline: Boolean = false,
    /** The live link for this article, null when nothing is published. */
    val publication: PublishStatus? = null,
    val title: String = "",
    val description: String = "",
    /** Lifetime in hours, 0 meaning no expiry. Kept as text so it can be edited freely. */
    val ttlText: String = SettingsDefaults.PUBLIC_PAGE_TTL_HOURS.toString(),
    val busy: Boolean = false,
    val notice: PublishNotice? = null
) {
    /** Parsed lifetime, null while the field is empty or not a number. */
    val ttlHours: Int? get() = ttlText.trim().toIntOrNull()
}

/** Inline feedback under the form and buttons. */
sealed interface PublishNotice {
    data object Published : PublishNotice
    data object Revoked : PublishNotice
    data object Offline : PublishNotice
    data object TitleRequired : PublishNotice
    data object InvalidTtl : PublishNotice
    data object LifetimeNotApplied : PublishNotice
    data object PublishFailed : PublishNotice
    data object RevokeFailed : PublishNotice
    data object StatusFailed : PublishNotice
}

/**
 * Publishes one article under a public link and manages that link.
 *
 * Publishing and revoking are online-only: the server mints the link and the
 * page it points at, so neither can be queued. The synced public_url is updated
 * in Room right after each successful call, which keeps the globe in the reader
 * and the library in step until the next sync.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class PublishViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val publishRepository: PublishRepository,
    private val settingsRepository: SettingsRepository,
    private val articleRepository: ArticleRepository,
    private val database: DeepReaderDatabase,
    private val syncEngine: SyncEngine,
    private val networkMonitor: NetworkMonitor
) : ViewModel() {
    private val articleId: String = checkNotNull(savedStateHandle.get<String>(ReaderViewModel.ARTICLE_ID_ARG))

    private val _state = MutableStateFlow(PublishUiState())
    val state: StateFlow<PublishUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        refresh()
    }

    fun onTitleChange(value: String) {
        _state.update { it.copy(title = value.take(PublishLimits.MAX_TITLE_LEN), notice = null) }
    }

    fun onDescriptionChange(value: String) {
        _state.update { it.copy(description = value.take(PublishLimits.MAX_DESCRIPTION_LEN), notice = null) }
    }

    fun onTtlChange(value: String) {
        _state.update { it.copy(ttlText = value.filter(Char::isDigit).take(TTL_MAX_DIGITS), notice = null) }
    }

    /** Loads or reloads the article defaults and the link the server currently has. */
    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { load() }
    }

    /** Loads the article defaults and the link the server currently has. */
    fun retry() {
        refresh()
    }

    /**
     * Publishes, or republishes for a fresh lifetime. A changed lifetime is
     * written to the synced settings and flushed first, because the server takes
     * the lifetime from settings when it mints the link.
     */
    @Suppress("TooGenericExceptionCaught")
    fun publish() {
        val current = _state.value
        val ttl = current.ttlHours
        if (current.busy) return
        if (current.title.isBlank()) {
            notice(PublishNotice.TitleRequired)
            return
        }
        if (ttl == null || !PublishUtils.isValidTtl(ttl)) {
            notice(PublishNotice.InvalidTtl)
            return
        }
        if (!networkMonitor.isOnline.value) {
            notice(PublishNotice.Offline)
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null) }
            try {
                if (!applyLifetime(ttl)) return@launch
                val status = publishRepository.publish(articleId, current.title.trim(), current.description.trim())
                storePublicUrl(status.url)
                _state.update {
                    it.copy(
                        busy = false,
                        publication = status,
                        title = status.title,
                        description = status.description,
                        notice = PublishNotice.Published
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: ApiError.OfflineError) {
                fail(PublishNotice.Offline)
            } catch (_: ApiError) {
                fail(PublishNotice.PublishFailed)
            } catch (_: Exception) {
                fail(PublishNotice.PublishFailed)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Revokes the link; the server stops serving the page immediately. */
    @Suppress("TooGenericExceptionCaught")
    fun revoke() {
        if (_state.value.busy) return
        if (!networkMonitor.isOnline.value) {
            notice(PublishNotice.Offline)
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null) }
            try {
                publishRepository.unpublish(articleId)
                storePublicUrl("")
                _state.update { it.copy(busy = false, publication = null, notice = PublishNotice.Revoked) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: ApiError.OfflineError) {
                fail(PublishNotice.Offline)
            } catch (_: ApiError) {
                fail(PublishNotice.RevokeFailed)
            } catch (_: Exception) {
                fail(PublishNotice.RevokeFailed)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun load() {
        _state.update { it.copy(loading = true, offline = false, notice = null) }
        val settings = settingsRepository.current()
        val ttl = settings?.publicPageTtlHours ?: SettingsDefaults.PUBLIC_PAGE_TTL_HOURS
        val meta = articleRepository.article(articleId)
        _state.update {
            it.copy(
                title = it.title.ifBlank { meta?.title.orEmpty() },
                description = it.description.ifBlank { meta?.summary.orEmpty() },
                ttlText = ttl.toString()
            )
        }
        if (!networkMonitor.isOnline.value) {
            _state.update { it.copy(loading = false, offline = true) }
            return
        }
        try {
            val found = publishRepository.status(articleId)
            storePublicUrl(found.url)
            _state.update {
                it.copy(
                    loading = false,
                    publication = found,
                    title = found.title,
                    description = found.description
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(loading = false, offline = true) }
        } catch (error: ApiError.ClientError) {
            val unpublished = error.status == HTTP_NOT_FOUND
            _state.update { it.copy(loading = false, notice = if (unpublished) null else PublishNotice.StatusFailed) }
        } catch (_: ApiError) {
            _state.update { it.copy(loading = false, notice = PublishNotice.StatusFailed) }
        } catch (_: Exception) {
            _state.update { it.copy(loading = false, notice = PublishNotice.StatusFailed) }
        }
    }

    private suspend fun applyLifetime(ttl: Int): Boolean {
        val stored = settingsRepository.current()?.publicPageTtlHours ?: SettingsDefaults.PUBLIC_PAGE_TTL_HOURS
        if (ttl == stored) return true
        settingsRepository.update(SettingsPatch(publicPageTtlHours = ttl))
        val stop = syncEngine.flushOutbox()
        if (database.outboxDao().getByKind(OutboxKind.SETTINGS).isEmpty()) return true
        _state.update {
            it.copy(
                busy = false,
                notice = if (stop == FlushStop.OFFLINE) PublishNotice.Offline else PublishNotice.LifetimeNotApplied
            )
        }
        return false
    }

    /** Mirrors the link into the cached row so the public globe flips immediately. */
    private suspend fun storePublicUrl(url: String) {
        val row = database.articleMetaDao().getById(articleId) ?: return
        if (row.publicUrl == url) return
        database.articleMetaDao().upsert(row.copy(publicUrl = url))
    }

    private fun notice(value: PublishNotice) {
        _state.update { it.copy(notice = value) }
    }

    private fun fail(value: PublishNotice) {
        _state.update { it.copy(busy = false, notice = value) }
    }

    private companion object {
        /** Longest lifetime accepted by the server is four digits. */
        const val TTL_MAX_DIGITS = 4
        const val HTTP_NOT_FOUND = 404
    }
}
