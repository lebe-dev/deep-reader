package ru.tinyops.deepreader.core.enrich

import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.model.lemmaOf
import ru.tinyops.deepreader.core.vocab.normalize
import ru.tinyops.deepreader.core.vocab.phraseEntryKey
import ru.tinyops.deepreader.core.vocab.wordEntryKey

/** Cap on the number of known terms injected into one request. */
const val MAX_KNOWN_TERMS_IN_PROMPT = 200

/**
 * The per-article view of the reader's collected vocabulary.
 *
 * The prompt receives a narrowed list of terms that occur in the tokens being
 * sent, ranked by occurrence count. The post-filter uses the full key set and is
 * authoritative, so it still works when the model ignores the instruction.
 */
class KnownVocabulary(
    entries: List<VocabEntry>,
    private val targetLanguage: String = SettingsDefaults.TARGET_LANGUAGE
) {
    private val keys: MutableSet<String> = HashSet()
    private val byKey: MutableMap<String, VocabEntry> = LinkedHashMap()
    private val surfaceKeys: MutableMap<String, String> = HashMap()

    init {
        for (entry in entries) {
            if (entry.entryKey.isEmpty()) continue
            keys.add(entry.entryKey)
            byKey[entry.entryKey] = entry
            for (form in entry.surfaceForms) {
                val normalized = normalize(form)
                if (normalized.isEmpty()) continue
                // Entries arrive ranked count-desc, so the first writer is the
                // better-established entry for a shared surface form.
                if (!surfaceKeys.containsKey(normalized)) surfaceKeys[normalized] = entry.entryKey
            }
        }
    }

    /** Whether the vocabulary holds no entries. */
    fun isEmpty(): Boolean = keys.isEmpty()

    /**
     * Whether the token is already known, matching by its lemma first and
     * falling back to the observed surface forms.
     */
    fun knowsWord(token: Token): Boolean {
        if (keys.isEmpty()) return false
        if (keys.contains(wordEntryKey(targetLanguageOrDefault(), token))) return true
        val key = surfaceKeys[normalize(token.text)] ?: return false
        return byKey[key]?.kind == LookupKind.WORD
    }

    /** Whether the inclusive token range is already a known phrase. */
    fun knowsPhrase(tokens: List<Token>, start: Int, end: Int): Boolean {
        if (keys.isEmpty()) return false
        val key = phraseEntryKey(targetLanguageOrDefault(), tokens, start, end)
        return key.isNotEmpty() && keys.contains(key)
    }

    /**
     * Intersects the vocabulary with the lemmas of the tokens being sent and
     * returns at most [maxTerms] display terms, most-established first.
     *
     * A phrase entry is relevant when its first lemma occurs in the tokens; an
     * over-inclusive prompt list is harmless, an incomplete one is not.
     */
    fun narrowForTokens(tokens: List<Token>, maxTerms: Int = MAX_KNOWN_TERMS_IN_PROMPT): List<String> {
        if (keys.isEmpty() || tokens.isEmpty() || maxTerms <= 0) return emptyList()
        val matched = matchTokenTerms(tokens, targetLanguageOrDefault())
        addPhraseMatches(tokens, matched)

        return matched.values
            .sortedWith(compareByDescending<VocabEntry> { it.count }.thenBy { it.entryKey })
            .take(maxTerms)
            .mapNotNull { it.lemma.ifEmpty { null } }
    }

    private fun matchTokenTerms(tokens: List<Token>, lang: String): LinkedHashMap<String, VocabEntry> {
        val matched = LinkedHashMap<String, VocabEntry>()
        for (token in tokens) {
            val key = wordEntryKey(lang, token)
            val entry = byKey[key]
            if (entry != null) {
                matched[key] = entry
            } else {
                val surfaceKey = surfaceKeys[normalize(token.text)]
                val surfaceEntry = surfaceKey?.let { byKey[it] }
                if (surfaceKey != null && surfaceEntry != null) matched[surfaceKey] = surfaceEntry
            }
        }
        return matched
    }

    private fun addPhraseMatches(tokens: List<Token>, matched: MutableMap<String, VocabEntry>) {
        val firstLemmas = tokens.mapTo(HashSet()) { normalize(lemmaOf(it)) }
        for ((key, entry) in byKey) {
            if (entry.kind != LookupKind.PHRASE) continue
            val head = firstLemmaOfKey(key)
            if (head.isNotEmpty() && firstLemmas.contains(head)) matched[key] = entry
        }
    }

    private fun targetLanguageOrDefault(): String = targetLanguage.ifEmpty { SettingsDefaults.TARGET_LANGUAGE }

    private fun firstLemmaOfKey(key: String): String {
        val parts = key.split(':', limit = 3)
        if (parts.size < 3) return ""
        return parts[2].substringBefore(' ')
    }
}
