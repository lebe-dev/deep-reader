package ru.tinyops.deepreader.ui.reader

import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.reader.DifficultWordMap
import ru.tinyops.deepreader.core.reader.PhraseMap
import ru.tinyops.deepreader.core.reader.Utf8OffsetMapper
import ru.tinyops.deepreader.core.reader.buildDifficultWordMap
import ru.tinyops.deepreader.core.reader.buildPhraseMap

/**
 * The lookup structures one article payload resolves taps with.
 *
 * They depend only on the payload, so they are built once off the main thread
 * and reused until a different payload arrives.
 */
internal class ReaderTapMaps private constructor(
    val payload: ArticlePayload,
    val difficultWords: DifficultWordMap,
    val phrases: PhraseMap,
    val byteToCharIndex: IntArray
) {
    companion object {
        fun build(payload: ArticlePayload): ReaderTapMaps {
            val enrichment = payload.enrichment ?: Enrichment()
            return ReaderTapMaps(
                payload = payload,
                difficultWords = buildDifficultWordMap(enrichment),
                phrases = buildPhraseMap(enrichment),
                byteToCharIndex = Utf8OffsetMapper.buildByteToCharIndexMap(payload.originalText)
            )
        }
    }
}

/** Keeps the maps of the current payload, keyed by identity. */
internal class ReaderTapMapsCache {
    private var cached: ReaderTapMaps? = null

    @Synchronized
    fun of(payload: ArticlePayload): ReaderTapMaps {
        val current = cached
        if (current != null && current.payload === payload) return current
        return ReaderTapMaps.build(payload).also { cached = it }
    }
}
