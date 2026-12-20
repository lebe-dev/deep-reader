package ru.tinyops.deepreader.ui.reader

import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.reader.PopoverContent
import ru.tinyops.deepreader.core.reader.Utf8OffsetMapper
import ru.tinyops.deepreader.core.reader.VocabLookup
import ru.tinyops.deepreader.core.reader.VocabPhraseMatch
import ru.tinyops.deepreader.core.reader.extractSentenceQuote
import ru.tinyops.deepreader.core.reader.findCoveringSentence
import ru.tinyops.deepreader.core.reader.resolveClickContent
import ru.tinyops.deepreader.core.vocab.VocabIndex
import ru.tinyops.deepreader.core.vocab.matchPhraseAt
import ru.tinyops.deepreader.core.vocab.matchWord
import ru.tinyops.deepreader.core.vocab.phraseEntryKey

/**
 * Pure helpers behind the reader overlays: what a selection resolves to, what
 * the sentence menu offers, and which row a reading position belongs to.
 */

/** The word or phrase the popover describes, with the token range it covers. */
data class ReaderPopover(
    val content: PopoverContent,
    val startIndex: Int,
    val endIndex: Int
) {
    /** True while the translation is still on its way from the server. */
    val pending: Boolean
        get() = when (content) {
            is PopoverContent.Word -> content.translation.isEmpty()
            is PopoverContent.Phrase -> content.translationOrDefinition.isEmpty()
        }

    /** The selection highlight the range produces. */
    fun highlight(): TokenHighlight = if (startIndex == endIndex) {
        TokenHighlight.Word(startIndex)
    } else {
        TokenHighlight.Phrase(startIndex, endIndex)
    }

    /** Returns a copy with [seenCount] pinned to the value captured at tap time. */
    fun withSeenCount(seenCount: Int?): ReaderPopover = when (content) {
        is PopoverContent.Word -> copy(content = content.copy(seenCount = seenCount))
        is PopoverContent.Phrase -> copy(content = content.copy(seenCount = seenCount))
    }
}

/** What a long-press offers for one token. */
data class ReaderSentenceMenu(
    val tokenIndex: Int,
    val word: String,
    val alreadySaved: Boolean,
    /** The covering sentence, empty when none covers the token. */
    val original: String,
    val translation: String,
    val quote: String = original,
    /** Token range of the covering sentence, null when none covers the token. */
    val sentenceRange: IntRange? = null
) {
    val hasSentence: Boolean get() = original.isNotBlank()

    val hasTranslation: Boolean get() = translation.isNotBlank()

    val hasQuote: Boolean get() = quote.isNotBlank()
}

/** One sentence pair shown in the bottom sheet. */
data class ReaderSentenceSheet(val original: String, val translation: String)

/** The token range of a resolved popover content. */
fun PopoverContent.tokenRange(): IntRange = when (this) {
    is PopoverContent.Word -> tokenIndex..tokenIndex
    is PopoverContent.Phrase -> startIndex..endIndex
}

/** The pre-tap seen count of a resolved popover content, if any. */
fun PopoverContent.seenCountOrNull(): Int? = when (this) {
    is PopoverContent.Word -> seenCount
    is PopoverContent.Phrase -> seenCount
}

/** Exposes the vocabulary index through the reader resolution contract. */
fun vocabLookupOf(index: VocabIndex): VocabLookup = object : VocabLookup {
    override fun wordAt(token: Token): VocabEntry? = matchWord(index, token)

    override fun phraseAt(tokens: List<Token>, tokenIndex: Int): VocabPhraseMatch? =
        matchPhraseAt(index, tokens, tokenIndex)?.let { match ->
            VocabPhraseMatch(match.entry, match.startIndex, match.endIndex)
        }
}

/**
 * Resolves what the popover shows for a selected range.
 *
 * A range selection is a saved phrase, so the vocabulary phrase covering that
 * exact range wins; a tapped word falls through the usual resolution chain.
 */
internal fun resolvePopover(
    payload: ArticlePayload,
    index: VocabIndex,
    startIndex: Int,
    endIndex: Int,
    maps: ReaderTapMaps
): ReaderPopover? {
    if (endIndex > startIndex) {
        val exact = findExactVocabPhrase(index, payload.tokens, startIndex, endIndex)
        if (exact != null) {
            val original = Utf8OffsetMapper.sliceText(
                payload.tokens,
                startIndex,
                endIndex,
                payload.originalText,
                maps.byteToCharIndex
            )
            val content = PopoverContent.Phrase(
                original = original,
                phraseType = exact.latestPhraseType.orEmpty(),
                translationOrDefinition = exact.latestTranslation,
                startIndex = startIndex,
                endIndex = endIndex,
                fromVocab = true,
                seenCount = exact.count
            )
            return ReaderPopover(content, startIndex, endIndex)
        }
    }

    val content = resolveClickContent(
        tokenIndex = startIndex,
        tokens = payload.tokens,
        originalText = payload.originalText,
        difficultWordMap = maps.difficultWords,
        phraseMap = maps.phrases,
        vocab = vocabLookupOf(index),
        byteToCharIndex = maps.byteToCharIndex
    ) ?: return null
    val range = content.tokenRange()
    return ReaderPopover(content, range.first, range.last)
}

/** Looks up the vocabulary phrase entry matching the exact [startIndex]..[endIndex] token span. */
private fun findExactVocabPhrase(index: VocabIndex, tokens: List<Token>, startIndex: Int, endIndex: Int): VocabEntry? {
    val exact = matchPhraseAt(index, tokens, startIndex)?.takeIf {
        it.startIndex == startIndex && it.endIndex == endIndex
    }?.entry
    if (exact != null) return exact
    val keySuffix = phraseEntryKey("", tokens, startIndex, endIndex).substringAfter("::", missingDelimiterValue = "")
    if (keySuffix.isEmpty()) return null
    val wantedLemmas = keySuffix.split(' ').filter { it.isNotEmpty() }
    val head = wantedLemmas.firstOrNull() ?: return null
    return index.phrases[head]?.firstOrNull { it.lemmas == wantedLemmas }?.entry
}

/** Builds the long-press menu of one token, or null when the token does not exist. */
fun buildReaderSentenceMenu(
    payload: ArticlePayload,
    index: VocabIndex,
    tokenIndex: Int,
    byteToCharIndex: IntArray = Utf8OffsetMapper.buildByteToCharIndexMap(payload.originalText)
): ReaderSentenceMenu? {
    val token = payload.tokens.getOrNull(tokenIndex) ?: return null
    val enrichment = payload.enrichment ?: Enrichment()
    val sentence = findCoveringSentence(tokenIndex, enrichment.sentences)
    val original = if (sentence == null) {
        ""
    } else {
        Utf8OffsetMapper.sliceText(
            payload.tokens,
            sentence.startIndex,
            sentence.endIndex,
            payload.originalText,
            byteToCharIndex
        ).trim()
    }
    val quote = original.ifBlank {
        extractSentenceQuote(
            tokenIndex = tokenIndex,
            tokens = payload.tokens,
            originalText = payload.originalText,
            sentences = enrichment.sentences,
            byteToCharIndex = byteToCharIndex
        )
    }
    return ReaderSentenceMenu(
        tokenIndex = tokenIndex,
        word = token.text,
        alreadySaved = matchWord(index, token) != null,
        original = original,
        translation = sentence?.translation.orEmpty(),
        quote = quote,
        sentenceRange = sentence?.let { it.startIndex..it.endIndex }
    )
}

/**
 * The row that covers a reading position.
 *
 * Rows without tokens (headers, rules, glossary) report a zero range, so a
 * position past the start always lands on the first body block at or before it.
 */
fun readerItemIndexForPosition(items: List<ReaderListItem>, position: Int): Int {
    if (items.isEmpty() || position <= 0) return 0
    val covering = items.indexOfFirst { position in it.firstTokenIndex..it.lastTokenIndex }
    if (covering >= 0 && items[covering].lastTokenIndex > items[covering].firstTokenIndex) return covering
    val preceding = items.indexOfLast { it.firstTokenIndex in 1..position }
    return if (preceding >= 0) preceding else 0
}

/** Viewport geometry of one visible row, used to interpolate progress inside tall blocks. */
data class ReaderVisibleItem(
    val index: Int,
    val offset: Int = 0,
    val size: Int = 0
)

/**
 * Pixel offset within [item] for restoring [position] inside a tall block.
 */
fun readerScrollOffsetForPosition(item: ReaderListItem, position: Int, itemSizePx: Int): Int {
    if (itemSizePx <= 0 || item.lastTokenIndex <= item.firstTokenIndex) return 0
    val span = item.lastTokenIndex - item.firstTokenIndex
    val delta = (position - item.firstTokenIndex).coerceIn(0, span)
    return ((delta.toFloat() / span.toFloat()) * itemSizePx).toInt()
}

/**
 * The token that anchors the reading position.
 *
 * The first visible row that carries text anchors it, interpolating across
 * tall blocks based on how much of the row has scrolled past the top edge.
 * At the end of the list the last token wins, so a finished body reports full
 * progress even though its final block cannot reach the top of the viewport.
 */
fun readerProgressPosition(items: List<ReaderListItem>, visibleIndices: List<Int>, atEnd: Boolean): Int =
    readerProgressPositionFromItems(items, visibleIndices.map { ReaderVisibleItem(it) }, atEnd)

/**
 * The token that anchors the reading position, accounting for intra-row scroll
 * offsets on tall paragraphs.
 */
fun readerProgressPositionFromItems(
    items: List<ReaderListItem>,
    visibleItems: List<ReaderVisibleItem>,
    atEnd: Boolean
): Int {
    if (atEnd) return items.lastOrNull { it.lastTokenIndex > 0 }?.lastTokenIndex ?: 0
    if (items.isEmpty()) return 0
    for (visible in visibleItems) {
        val item = items.getOrNull(visible.index)?.takeIf { it.lastTokenIndex > 0 } ?: continue
        if (visible.offset < 0 && visible.size > 0 && item.lastTokenIndex > item.firstTokenIndex) {
            val fraction = (-visible.offset.toFloat() / visible.size.toFloat()).coerceIn(0f, 1f)
            val span = item.lastTokenIndex - item.firstTokenIndex
            return item.firstTokenIndex + (span * fraction).toInt()
        }
        return item.firstTokenIndex
    }
    return 0
}
