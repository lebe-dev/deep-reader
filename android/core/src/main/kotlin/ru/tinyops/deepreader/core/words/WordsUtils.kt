package ru.tinyops.deepreader.core.words

import java.text.Collator
import java.util.Locale
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.VocabEntry

/** Which entries the words list shows. */
enum class WordsFilter(val wire: String) {
    ALL("all"),
    WORD(LookupKind.WORD),
    PHRASE(LookupKind.PHRASE)
    ;

    companion object {
        /** Coerces a stored or query value to a valid filter, defaulting to all. */
        fun parse(value: String?): WordsFilter = entries.find { it.wire == value } ?: ALL
    }
}

/** How the words list is ordered. */
enum class WordsSort(val wire: String) {
    FREQUENCY("frequency"),
    RECENT("recent"),
    OLDEST("oldest"),
    ALPHA("alpha")
    ;

    companion object {
        /** Coerces a stored or query value to a valid sort, defaulting to frequency. */
        fun parse(value: String?): WordsSort = entries.find { it.wire == value } ?: FREQUENCY
    }
}

/** The default ordering: most looked-up first. */
val DEFAULT_WORDS_SORT: WordsSort = WordsSort.FREQUENCY

/**
 * Whether an entry matches the search query. The query is matched against the
 * lemma, the translation, and the observed surface forms, so typing an
 * inflection finds the entry it folded onto.
 */
fun matchesQuery(entry: VocabEntry, query: String): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return true
    if (entry.lemma.lowercase().contains(needle)) return true
    if (entry.latestTranslation.lowercase().contains(needle)) return true
    return entry.surfaceForms.any { it.lowercase().contains(needle) }
}

/** Whether an entry passes the kind filter. */
fun matchesFilter(entry: VocabEntry, filter: WordsFilter): Boolean =
    filter == WordsFilter.ALL || entry.kind == filter.wire

/**
 * Comparator for the requested ordering. [countOf] supplies the displayed count
 * (server count plus un-flushed taps), so the list order matches the numbers the
 * user sees. Ties break on the entry key to keep the order stable across
 * renders.
 */
fun compareWords(a: VocabEntry, b: VocabEntry, sort: WordsSort, countOf: (VocabEntry) -> Int = { it.count }): Int {
    when (sort) {
        WordsSort.FREQUENCY -> {
            val diff = countOf(b) - countOf(a)
            if (diff != 0) return diff
        }
        WordsSort.RECENT -> {
            val diff = b.lastSeen.compareTo(a.lastSeen)
            if (diff != 0) return diff
        }
        WordsSort.OLDEST -> {
            val diff = a.firstSeen.compareTo(b.firstSeen)
            if (diff != 0) return diff
        }
        WordsSort.ALPHA -> {
            val diff = compareAlpha(a.lemma, b.lemma)
            if (diff != 0) return diff
        }
    }
    return a.entryKey.compareTo(b.entryKey)
}

private val alphaCollator: Collator = Collator.getInstance(Locale.ENGLISH)

private fun compareAlpha(a: String, b: String): Int = synchronized(alphaCollator) { alphaCollator.compare(a, b) }

/**
 * The list the words screen renders: tombstoned entries removed, search and
 * filter applied, then ordered. Returns a new list; the input is untouched.
 */
fun selectWords(
    entries: List<VocabEntry>,
    query: String = "",
    filter: WordsFilter = WordsFilter.ALL,
    sort: WordsSort = DEFAULT_WORDS_SORT,
    countOf: (VocabEntry) -> Int = { it.count }
): List<VocabEntry> = entries
    .filter { it.deletedAt == null }
    .filter { matchesFilter(it, filter) }
    .filter { matchesQuery(it, query) }
    .sortedWith { a, b -> compareWords(a, b, sort, countOf) }

/**
 * The observed inflections worth showing under an entry. Empty when the forms
 * add nothing beyond the lemma itself.
 */
fun displayableSurfaceForms(entry: VocabEntry): List<String> {
    val lemma = entry.lemma.lowercase()
    val forms = entry.surfaceForms.filter { it.isNotEmpty() }
    if (forms.isEmpty()) return emptyList()
    if (forms.size == 1 && forms[0].lowercase() == lemma) return emptyList()
    return forms
}

/** One run of text, either matching the search query or surrounding it. */
data class HighlightSegment(
    val text: String,
    val match: Boolean
)

/**
 * Splits text for search-match highlighting. Case-insensitive; an empty or
 * unmatched query yields one non-matching segment so callers render uniformly.
 */
fun highlightSegments(text: String, query: String): List<HighlightSegment> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return listOf(HighlightSegment(text, match = false))

    val segments = mutableListOf<HighlightSegment>()
    val lower = text.lowercase()
    var cursor = 0

    while (true) {
        val at = lower.indexOf(needle, cursor)
        if (at == -1) break
        if (at > cursor) segments.add(HighlightSegment(text.substring(cursor, at), match = false))
        segments.add(HighlightSegment(text.substring(at, at + needle.length), match = true))
        cursor = at + needle.length
    }
    if (cursor < text.length) segments.add(HighlightSegment(text.substring(cursor), match = false))
    return segments.ifEmpty { listOf(HighlightSegment(text, match = false)) }
}
