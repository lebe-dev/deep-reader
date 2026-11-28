package ru.tinyops.deepreader.ui.reader

import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.vocab.VocabIndex
import ru.tinyops.deepreader.core.vocab.buildOverlayIndices

/**
 * Per-token reading marks the reader decorates.
 *
 * Enrichment annotations win over the vocabulary overlay, so a word the model
 * translated for this article keeps its own mark.
 */
data class ReaderMarks(
    /** Tokens with an enrichment difficult-word translation. */
    val difficult: Set<Int> = emptySet(),
    /** Token index to the inclusive phrase range it belongs to. */
    val phraseOf: Map<Int, IntRange> = emptyMap(),
    /** Tokens matched by the local vocabulary overlay. */
    val vocab: Set<Int> = emptySet()
) {
    companion object {
        val EMPTY = ReaderMarks()
    }
}

/** Builds the marks of one article from its enrichment and the vocabulary overlay. */
fun buildReaderMarks(payload: ArticlePayload?, vocabIndex: VocabIndex): ReaderMarks {
    if (payload == null) return ReaderMarks.EMPTY
    val enrichment = payload.enrichment ?: Enrichment()

    val difficult = enrichment.difficultWords.mapTo(LinkedHashSet()) { it.tokenIndex }
    val phraseOf = LinkedHashMap<Int, IntRange>()
    for (phrase in enrichment.phrases) {
        val range = phrase.startIndex..phrase.endIndex
        for (index in range) phraseOf.putIfAbsent(index, range)
    }

    val vocab = when {
        vocabIndex.isEmpty() -> emptySet()
        else -> buildOverlayIndices(vocabIndex, payload.tokens) { index -> index in difficult || index in phraseOf }
    }
    return ReaderMarks(difficult = difficult, phraseOf = phraseOf, vocab = vocab)
}

/** Whether the index holds no entries at all. */
fun VocabIndex.isEmpty(): Boolean = words.isEmpty() && wordSurfaces.isEmpty() && phrases.isEmpty()

/**
 * Keeps the marks of the current payload and vocabulary, keyed by identity.
 *
 * Folding a comment branch re-flattens the rows but leaves the payload and the
 * vocabulary untouched, so the marks are reused instead of scanning every
 * token again.
 */
internal class ReaderMarksCache {
    private data class Entry(val payload: ArticlePayload, val vocabIndex: VocabIndex, val marks: ReaderMarks)

    private var cached: Entry? = null

    @Synchronized
    fun of(payload: ArticlePayload, vocabIndex: VocabIndex): ReaderMarks {
        val current = cached
        if (current != null && current.payload === payload && current.vocabIndex === vocabIndex) {
            return current.marks
        }
        return buildReaderMarks(payload, vocabIndex).also { marks ->
            cached = Entry(payload, vocabIndex, marks)
        }
    }
}
