package ru.tinyops.deepreader.ui.words

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.words.DEFAULT_WORDS_SORT
import ru.tinyops.deepreader.core.words.WordsFilter
import ru.tinyops.deepreader.core.words.WordsSort
import ru.tinyops.deepreader.core.words.displayableSurfaceForms
import ru.tinyops.deepreader.core.words.selectWords
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.VocabRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor

/** Debounce applied to the search field so typing does not re-sort every keystroke. */
internal const val SEARCH_DEBOUNCE_MS = 150L

/** One row of the words list, already resolved against the current view state. */
data class WordRowUi(
    val entry: VocabEntry,
    /** Server count plus lookups still sitting in the outbox. */
    val count: Int,
    /** True when [count] includes taps the outbox has not flushed yet. */
    val pending: Boolean,
    val expanded: Boolean,
    /** Observed inflections worth showing; already deduplicated against the lemma. */
    val surfaceForms: List<String>,
    /** True when the source article is still in the local library. */
    val articleAvailable: Boolean
)

/** What the words screen renders. */
data class WordsUiState(
    val loading: Boolean = true,
    /** The live search text, so typing stays responsive. */
    val query: String = "",
    /** The debounced query the list was actually filtered with. */
    val appliedQuery: String = "",
    val filter: WordsFilter = WordsFilter.ALL,
    val sort: WordsSort = DEFAULT_WORDS_SORT,
    val rows: List<WordRowUi> = emptyList(),
    /** Every live entry, before search and filter. */
    val totalCount: Int = 0,
    /** Entries in [rows]. */
    val matchCount: Int = 0,
    val expandedKey: String? = null,
    /** BCP 47 tag of the stored translations. */
    val targetLanguage: String = SettingsDefaults.TARGET_LANGUAGE,
    val online: Boolean = true
) {
    val hasWords: Boolean get() = totalCount > 0
}

/** One-off feedback that the screen shows in a snackbar. */
sealed interface WordsEvent {
    data class Removed(val lemma: String) : WordsEvent
}

/**
 * The saved vocabulary, read from Room plus the un-flushed lookups in the
 * outbox so counts are optimistic and the screen works fully offline.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class WordsViewModel @Inject constructor(
    private val repository: VocabRepository,
    database: DeepReaderDatabase,
    networkMonitor: NetworkMonitor,
    authStore: EncryptedAuthStore
) : ViewModel() {
    private val queryInput = MutableStateFlow("")
    private val filterInput = MutableStateFlow(WordsFilter.ALL)
    private val sortInput = MutableStateFlow(DEFAULT_WORDS_SORT)
    private val expandedKey = MutableStateFlow<String?>(null)
    private val _events = MutableSharedFlow<WordsEvent>(extraBufferCapacity = 16)

    /** Snackbar messages for the screen; one-shot, never replayed. */
    val events: Flow<WordsEvent> = _events.asSharedFlow()

    private val debouncedQuery: Flow<String> = queryInput
        .debounce(SEARCH_DEBOUNCE_MS)
        .onStart { emit("") }

    private val vocabulary: Flow<List<VocabEntry>?> = repository.entries
        .map<List<VocabEntry>, List<VocabEntry>?> { it }
        .onStart { emit(null) }

    private val pendingLookups: Flow<Map<String, Int>> =
        combine(database.outboxDao().observeAll(), authStore.mode) { rows, mode ->
            // Local mode counts every tap in Room, so queued lookups must not add to it.
            if (mode == AppMode.LOCAL) emptyMap() else pendingLookupCounts(rows)
        }

    private val availableArticleIds: Flow<Set<String>> = database.articleMetaDao().observeAll()
        .map { rows -> rows.mapTo(mutableSetOf()) { it.id } }

    private val targetLanguage: Flow<String> = database.syncStateDao().observe()
        .map { state ->
            state?.settings?.targetLanguage?.takeIf(String::isNotBlank) ?: SettingsDefaults.TARGET_LANGUAGE
        }

    private val queryControls: Flow<QueryControls> =
        combine(filterInput, sortInput, debouncedQuery) { filter, sort, debounced ->
            QueryControls(filter = filter, sort = sort, debouncedQuery = debounced.trim())
        }

    /** Heavy filter + sort pipeline; intentionally isolated from raw keystrokes and row expansion. */
    private val projected: Flow<ProjectedWords> = combine(
        vocabulary,
        pendingLookups,
        queryControls,
        availableArticleIds
    ) { entries, pending, controls, articleIds ->
        projectWords(entries, pending, controls, articleIds)
    }

    private val environment: Flow<Environment> =
        combine(targetLanguage, networkMonitor.isOnline) { language, online ->
            Environment(targetLanguage = language, online = online)
        }

    val state: StateFlow<WordsUiState> =
        combine(
            projected,
            queryInput,
            expandedKey,
            environment
        ) { projected, query, expanded, env ->
            WordsUiState(
                loading = projected.loading,
                query = query,
                appliedQuery = projected.appliedQuery,
                filter = projected.filter,
                sort = projected.sort,
                rows = projected.rows.map { row ->
                    val isExpanded = expanded == row.entry.entryKey
                    if (row.expanded == isExpanded) row else row.copy(expanded = isExpanded)
                },
                totalCount = projected.totalCount,
                matchCount = projected.rows.size,
                expandedKey = expanded,
                targetLanguage = env.targetLanguage,
                online = env.online
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, WordsUiState())

    /** Keeps the typed text responsive; only the list reacts after the debounce. */
    fun onQueryChange(value: String) {
        queryInput.value = value
    }

    fun onFilterChange(value: WordsFilter) {
        filterInput.value = value
    }

    fun onSortChange(value: WordsSort) {
        sortInput.value = value
    }

    fun resetFilters() {
        queryInput.value = ""
        filterInput.value = WordsFilter.ALL
        sortInput.value = DEFAULT_WORDS_SORT
        expandedKey.value = null
    }

    fun toggleExpanded(entryKey: String) {
        expandedKey.value = if (expandedKey.value == entryKey) null else entryKey
    }

    /**
     * Removes the entry at once and queues the server deletion. Deletion is soft
     * server-side, so no confirmation is needed; a misclick costs one tap in an
     * article.
     */
    fun delete(entry: VocabEntry) {
        viewModelScope.launch {
            repository.delete(entry.entryKey)
            if (expandedKey.value == entry.entryKey) expandedKey.value = null
            _events.tryEmit(WordsEvent.Removed(entry.lemma))
        }
    }

    private fun projectWords(
        entries: List<VocabEntry>?,
        pending: Map<String, Int>,
        controls: QueryControls,
        articleIds: Set<String>
    ): ProjectedWords {
        val live = entries.orEmpty()
        val visible = selectWords(
            entries = live,
            query = controls.debouncedQuery,
            filter = controls.filter,
            sort = controls.sort,
            countOf = { displayedCount(it, pending) }
        )
        val rows = visible.map { entry ->
            WordRowUi(
                entry = entry,
                count = displayedCount(entry, pending),
                pending = pending.containsKey(entry.entryKey),
                expanded = false,
                surfaceForms = displayableSurfaceForms(entry),
                articleAvailable = entry.latestArticleId.isNotEmpty() && entry.latestArticleId in articleIds
            )
        }
        return ProjectedWords(
            loading = entries == null,
            appliedQuery = controls.debouncedQuery,
            filter = controls.filter,
            sort = controls.sort,
            rows = rows,
            totalCount = live.count { it.deletedAt == null }
        )
    }

    private data class QueryControls(
        val filter: WordsFilter,
        val sort: WordsSort,
        val debouncedQuery: String
    )

    private data class ProjectedWords(
        val loading: Boolean,
        val appliedQuery: String,
        val filter: WordsFilter,
        val sort: WordsSort,
        val rows: List<WordRowUi>,
        val totalCount: Int
    )

    private data class Environment(
        val targetLanguage: String,
        val online: Boolean
    )
}

/** The count the user sees: the authoritative server count plus un-flushed taps. */
internal fun displayedCount(entry: VocabEntry, pending: Map<String, Int>): Int =
    entry.count + (pending[entry.entryKey] ?: 0)

/**
 * Counts queued lookups per entry key. A passive tap and a deliberate save both
 * add one occurrence, so both outbox kinds count.
 */
internal fun pendingLookupCounts(rows: List<OutboxEntity>): Map<String, Int> {
    val counts = mutableMapOf<String, Int>()
    rows.forEach { row ->
        if (row.kind != OutboxKind.LOOKUP && row.kind != OutboxKind.MANUAL_LOOKUP) return@forEach
        val payload = runCatching { OutboxPayloads.decode(row.payloadJson) }.getOrNull()
        val entryKey = (payload as? OutboxPayload.Lookup)?.event?.entryKey ?: return@forEach
        counts[entryKey] = (counts[entryKey] ?: 0) + 1
    }
    return counts
}
