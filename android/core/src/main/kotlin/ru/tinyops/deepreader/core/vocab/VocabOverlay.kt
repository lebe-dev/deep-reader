package ru.tinyops.deepreader.core.vocab

import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.model.lemmaOf

/**
 * Matcher indices built once per article and vocabulary pair.
 *
 * Reader resolution order is enrichment phrase, enrichment difficult word,
 * vocabulary phrase, vocabulary word. This index supplies the last two: the
 * enrichment wins because its translation is contextual to the current article.
 */
data class VocabIndex(
    /** Normalized lemma to entry, the primary word matcher. */
    val words: Map<String, VocabEntry> = emptyMap(),
    /**
     * Normalized surface form to entry. The fallback for forms the lemmatizer
     * did not recognize, where the key came from a model-provided lemma and the
     * observed form would not fold onto it.
     */
    val wordSurfaces: Map<String, VocabEntry> = emptyMap(),
    /** First lemma of a phrase to candidate entries, longest sequence first. */
    val phrases: Map<String, List<PhraseCandidate>> = emptyMap(),
    /** Length of the longest phrase sequence, so callers do not rescan every bucket. */
    val longestPhrase: Int = 0
)

/** A phrase entry pre-split into the lemma sequence the matcher compares. */
data class PhraseCandidate(
    val entry: VocabEntry,
    /** The entry key's lemma sequence. */
    val lemmas: List<String>
)

/** A phrase occurrence found in the article tokens. */
data class PhraseMatch(
    val entry: VocabEntry,
    val startIndex: Int,
    val endIndex: Int
)

/** A vocabulary match at one token: a phrase always outranks a single word. */
sealed interface VocabMatch {
    data class Word(val entry: VocabEntry) : VocabMatch

    data class Phrase(val entry: VocabEntry, val startIndex: Int, val endIndex: Int) : VocabMatch
}

/** An empty index, what the reader uses when the overlay is off. */
fun emptyVocabIndex(): VocabIndex = VocabIndex()

/**
 * Builds the matcher indices from the local vocabulary. Tombstoned entries are
 * skipped so a deleted word leaves the overlay immediately.
 */
fun buildVocabIndex(entries: List<VocabEntry>): VocabIndex {
    val words = LinkedHashMap<String, VocabEntry>()
    val surfaces = LinkedHashMap<String, VocabEntry>()
    val phrases = LinkedHashMap<String, MutableList<PhraseCandidate>>()

    for (entry in entries) {
        if (entry.deletedAt == null) addEntry(entry, words, surfaces, phrases)
    }

    // Longest first, so a longer phrase wins over a shorter prefix.
    val sortedPhrases = LinkedHashMap<String, List<PhraseCandidate>>()
    var longest = 0
    for ((head, bucket) in phrases) {
        sortedPhrases[head] = bucket.sortedByDescending { it.lemmas.size }
        longest = maxOf(longest, bucket.maxOf { it.lemmas.size })
    }
    return VocabIndex(words = words, wordSurfaces = surfaces, phrases = sortedPhrases, longestPhrase = longest)
}

private fun addEntry(
    entry: VocabEntry,
    words: MutableMap<String, VocabEntry>,
    surfaces: MutableMap<String, VocabEntry>,
    phrases: MutableMap<String, MutableList<PhraseCandidate>>
) {
    if (entry.kind == LookupKind.PHRASE) {
        val lemmas = phraseLemmasOf(entry)
        if (lemmas.isNotEmpty()) {
            phrases.getOrPut(lemmas.first()) { mutableListOf() }
                .add(PhraseCandidate(entry, lemmas))
        }
        return
    }

    val lemma = normalize(entry.lemma)
    if (lemma.isNotEmpty() && !words.containsKey(lemma)) words[lemma] = entry
    for (form in entry.surfaceForms) {
        val normalized = normalize(form)
        if (normalized.isNotEmpty() && !surfaces.containsKey(normalized)) {
            surfaces[normalized] = entry
        }
    }
}

/**
 * The lemma sequence a phrase entry matches on, taken from its entry key
 * because that is the normalized, lemmatized form; the entry lemma holds the
 * verbatim display text.
 */
private fun phraseLemmasOf(entry: VocabEntry): List<String> {
    val parts = entry.entryKey.split(':')
    val base = if (parts.size >= 3) parts.subList(2, parts.size).joinToString(":") else normalize(entry.lemma)
    return base.split(' ').filter { it.isNotEmpty() }
}

/** Finds the entry for a token: by lemma first, then by observed surface form. */
fun matchWord(index: VocabIndex, token: Token): VocabEntry? =
    index.words[normalize(lemmaOf(token))] ?: index.wordSurfaces[normalize(token.text)]

/**
 * Finds the phrase occurrence covering [tokenIndex], if any.
 *
 * Candidates are keyed by their first lemma, so the scan walks backwards over
 * at most the longest candidate length instead of the whole article.
 */
fun matchPhraseAt(index: VocabIndex, tokens: List<Token>, tokenIndex: Int): PhraseMatch? {
    if (index.phrases.isEmpty() || tokenIndex !in tokens.indices) return null

    val longest = index.longestPhrase
    if (longest <= 0) return null

    // A phrase covering tokenIndex can start at most longest - 1 tokens before it.
    for (start in tokenIndex downTo maxOf(0, tokenIndex - longest + 1)) {
        val candidates = index.phrases[normalize(lemmaOf(tokens[start]))] ?: continue
        findMatch(candidates, tokens, start, tokenIndex)?.let { return it }
    }
    return null
}

/** The first candidate with a full sequence covering [tokenIndex], if any. */
private fun findMatch(
    candidates: List<PhraseCandidate>,
    tokens: List<Token>,
    start: Int,
    tokenIndex: Int
): PhraseMatch? {
    val match =
        candidates.firstOrNull { candidate ->
            val end = start + candidate.lemmas.size - 1
            // Longest-first ordering means the first full match wins.
            end >= tokenIndex && end < tokens.size && sequenceMatches(tokens, start, candidate.lemmas)
        } ?: return null
    return PhraseMatch(match.entry, start, start + match.lemmas.size - 1)
}

/** Whether the tokens starting at [start] have exactly this lemma sequence. */
private fun sequenceMatches(tokens: List<Token>, start: Int, lemmas: List<String>): Boolean {
    for (offset in lemmas.indices) {
        val token = tokens.getOrNull(start + offset) ?: return false
        if (normalize(lemmaOf(token)) != lemmas[offset]) return false
    }
    return true
}

/** Resolves a vocabulary match at one token, preferring a phrase over a word. */
fun matchVocabAt(index: VocabIndex, tokens: List<Token>, tokenIndex: Int): VocabMatch? {
    val phrase = matchPhraseAt(index, tokens, tokenIndex)
    if (phrase != null) {
        return VocabMatch.Phrase(phrase.entry, phrase.startIndex, phrase.endIndex)
    }
    val token = tokens.getOrNull(tokenIndex) ?: return null
    return matchWord(index, token)?.let { VocabMatch.Word(it) }
}

/**
 * The token indices the overlay decorates in this article: every token matched
 * as a known word, plus every token inside a matched phrase.
 *
 * Tokens the enrichment already annotated are excluded, because enrichment
 * outranks the overlay and decorating them twice would be misleading.
 */
fun buildOverlayIndices(index: VocabIndex, tokens: List<Token>, annotated: (tokenIndex: Int) -> Boolean): Set<Int> {
    val marked = LinkedHashSet<Int>()
    if (index.words.isEmpty() && index.wordSurfaces.isEmpty() && index.phrases.isEmpty()) {
        return marked
    }

    for (option in tokens.indices) {
        if (annotated(option)) continue

        val phrase = matchPhraseAt(index, tokens, option)
        if (phrase != null) {
            marked.addAll((phrase.startIndex..phrase.endIndex).filterNot { annotated(it) })
        } else if (matchWord(index, tokens[option]) != null) {
            marked.add(option)
        }
    }
    return marked
}
