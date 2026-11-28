package ru.tinyops.deepreader.core.lemma

import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.text.lowercaseCodePoints

/** Maps an inflected English word form to its dictionary lemma. */
interface Lemmatizer {
    /**
     * Returns the dictionary form of [word], lowercased. Unknown forms come
     * back as their own lowercased self, never empty.
     */
    fun lemma(word: String): String

    /**
     * Returns copies of [tokens] with the lemma filled in. The lemma is left
     * null when it equals the lowercased token text, which is the common case
     * and keeps the serialized payload small.
     */
    fun annotate(tokens: List<Token>): List<Token>
}

/**
 * Dictionary-backed English lemmatizer.
 *
 * The dictionary is a gzipped two-column TSV of form and lemma pairs loaded
 * once from the classpath on first use.
 */
object EnglishLemmatizer : Lemmatizer {
    private const val RESOURCE_PATH = "/lemma/en_lemmas.tsv.gz"
    private const val INITIAL_CAPACITY = 1 shl 17

    private val dictionary: Map<String, String> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        loadDictionary()
    }

    /** Number of form-to-lemma entries in the bundled dictionary. */
    val size: Int get() = dictionary.size

    override fun lemma(word: String): String {
        if (word.isEmpty()) return ""
        val lower = lowercaseCodePoints(word)
        if (!isAsciiAlpha(lower)) return lower
        return dictionary[lower] ?: lower
    }

    override fun annotate(tokens: List<Token>): List<Token> {
        if (tokens.isEmpty()) return tokens
        val annotated = ArrayList<Token>(tokens.size)
        for (token in tokens) {
            val lower = lowercaseCodePoints(token.text)
            val lemma = if (isAsciiAlpha(lower)) dictionary[lower] ?: lower else lower
            annotated.add(token.copy(lemma = lemma.takeIf { it != lower }))
        }
        return annotated
    }

    private fun loadDictionary(): Map<String, String> {
        val stream = EnglishLemmatizer::class.java.getResourceAsStream(RESOURCE_PATH)
            ?: error("missing lemmatization dictionary: $RESOURCE_PATH")
        val map = HashMap<String, String>(INITIAL_CAPACITY)
        GZIPInputStream(stream).use { gzip ->
            InputStreamReader(gzip, Charsets.UTF_8).buffered().use { reader ->
                reader.forEachLine { line -> storeEntry(map, line) }
            }
        }
        return map
    }

    private fun storeEntry(map: MutableMap<String, String>, line: String) {
        val separator = line.indexOf('\t')
        if (separator <= 0 || separator >= line.length - 1) return
        map[line.substring(0, separator)] = line.substring(separator + 1)
    }

    private fun isAsciiAlpha(value: String): Boolean = value.all { it in 'a'..'z' }
}
