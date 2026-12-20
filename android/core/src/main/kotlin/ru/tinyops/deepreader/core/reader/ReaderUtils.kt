package ru.tinyops.deepreader.core.reader

import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.TranslationSource
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.model.lemmaOf

// Pure helpers behind the plain reader: token lookup maps, sentence and
// glossary lookups, popover resolution, and the word/gap/image/link render
// segments.

/** Difficult words indexed by the token they annotate. */
typealias DifficultWordMap = Map<Int, DifficultWord>

/** Phrases indexed by every token index they cover. */
typealias PhraseMap = Map<Int, Phrase>

/** Indexes difficult words by token index. */
fun buildDifficultWordMap(enrichment: Enrichment): DifficultWordMap =
    enrichment.difficultWords.associateBy { it.tokenIndex }

/**
 * Maps every token index in a phrase range to that phrase.
 *
 * When annotations overlap, the phrase that starts earliest wins, because the
 * first phrase covering an index is the one the map keeps.
 */
fun buildPhraseMap(enrichment: Enrichment): PhraseMap {
    val map = mutableMapOf<Int, Phrase>()
    for (phrase in enrichment.phrases) {
        for (index in phrase.startIndex..phrase.endIndex) {
            if (index !in map) map[index] = phrase
        }
    }
    return map
}

/** Finds the tightest sentence containing [tokenIndex]. */
fun findCoveringSentence(tokenIndex: Int, sentences: List<SentenceTranslation>): SentenceTranslation? =
    sentences.filter { tokenIndex in it.startIndex..it.endIndex }
        .minByOrNull { it.endIndex - it.startIndex }

/** Finds the tightest sentence spanning the whole [selStart]..[selEnd] range. */
fun findCoveringSentenceForRange(
    selStart: Int,
    selEnd: Int,
    sentences: List<SentenceTranslation>
): SentenceTranslation? {
    val low = minOf(selStart, selEnd)
    val high = maxOf(selStart, selEnd)
    return sentences.filter { it.startIndex <= low && it.endIndex >= high }
        .minByOrNull { it.endIndex - it.startIndex }
}

/** Finds the first glossary entry whose term occurs in [phraseText], ignoring case. */
fun findGlossaryItem(phraseText: String, glossary: List<GlossaryEntry>): GlossaryEntry? {
    val text = phraseText.lowercase(Locale.ROOT)
    return glossary.firstOrNull { entry ->
        val term = entry.term.lowercase(Locale.ROOT)
        term.isNotEmpty() && text.contains(term)
    }
}

/** One renderable unit of a plain article. */
sealed interface RenderSegment {
    /** An interactive word, carrying its global token index. */
    data class Word(val text: String, val index: Int) : RenderSegment

    /** Whitespace or punctuation reconstructed from the original text. */
    data class Gap(val text: String) : RenderSegment

    /** A markdown image found in the prose. */
    data class Image(val alt: String, val url: String) : RenderSegment

    /** A markdown link found in the prose. */
    data class Link(val text: String, val url: String, val sourceStart: Int? = null) : RenderSegment
}

/** Whether a detected markdown span is an image or a link. */
enum class MarkdownSpanKind { IMAGE, LINK }

/** A markdown image or link located in the source text, in string indices. */
data class MarkdownSpan(
    val start: Int,
    val end: Int,
    val kind: MarkdownSpanKind,
    /** Alt text of an image or label of a link. */
    val text: String,
    val url: String
)

/** What a tap on a word or phrase opens. */
sealed interface PopoverContent {
    /** A single word with its translation. */
    data class Word(
        val tokenIndex: Int,
        val original: String,
        val translation: String,
        val lemma: String,
        val cefrLevel: String,
        /** True when the translation was recovered from the glossary. */
        val fromGlossary: Boolean,
        /** True when the content came from the vocabulary overlay. */
        val fromVocab: Boolean = false,
        /** Times the entry was looked up before; null unless from the overlay. */
        val seenCount: Int? = null
    ) : PopoverContent

    /** A phrase with its translation or definition. */
    data class Phrase(
        val original: String,
        val phraseType: String,
        val translationOrDefinition: String,
        val startIndex: Int,
        val endIndex: Int,
        /** True when the content came from the vocabulary overlay. */
        val fromVocab: Boolean = false,
        /** Times the entry was looked up before; null unless from the overlay. */
        val seenCount: Int? = null
    ) : PopoverContent
}

/** A vocabulary phrase occurrence found in the article's tokens. */
data class VocabPhraseMatch(
    val entry: VocabEntry,
    val startIndex: Int,
    val endIndex: Int
)

/**
 * Vocabulary matcher the reader supplies from the local vocabulary, so a tap
 * resolves vocabulary content in the same precedence chain as enrichment
 * content.
 */
interface VocabLookup {
    /** Vocabulary entry for a single token, matched by lemma and then surface form. */
    fun wordAt(token: Token): VocabEntry?

    /** Vocabulary phrase covering [tokenIndex], if any. */
    fun phraseAt(tokens: List<Token>, tokenIndex: Int): VocabPhraseMatch?

    companion object {
        /** No vocabulary, which is what the reader uses while the overlay is off. */
        val EMPTY: VocabLookup = object : VocabLookup {
            override fun wordAt(token: Token): VocabEntry? = null

            override fun phraseAt(tokens: List<Token>, tokenIndex: Int): VocabPhraseMatch? = null
        }
    }
}

/**
 * Determines what a tap on the token at [tokenIndex] opens.
 *
 * The precedence is enrichment phrase, enrichment difficult word, vocabulary
 * phrase, vocabulary word. Enrichment wins because its translation is
 * contextual to this article, while a vocabulary translation was captured
 * elsewhere.
 */
fun resolveClickContent(
    tokenIndex: Int,
    tokens: List<Token>,
    originalText: String,
    difficultWordMap: DifficultWordMap,
    phraseMap: PhraseMap,
    vocab: VocabLookup = VocabLookup.EMPTY,
    byteToCharIndex: IntArray = Utf8OffsetMapper.buildByteToCharIndexMap(originalText)
): PopoverContent? {
    val phrase = phraseMap[tokenIndex]
    if (phrase != null) {
        return PopoverContent.Phrase(
            original = Utf8OffsetMapper.sliceText(
                tokens,
                phrase.startIndex,
                phrase.endIndex,
                originalText,
                byteToCharIndex
            ),
            phraseType = phrase.type,
            translationOrDefinition = phrase.translation,
            startIndex = phrase.startIndex,
            endIndex = phrase.endIndex
        )
    }

    val difficultWord = difficultWordMap[tokenIndex]
    if (difficultWord != null) {
        val token = tokens.getOrNull(tokenIndex)
        return PopoverContent.Word(
            tokenIndex = tokenIndex,
            original = token?.text.orEmpty(),
            translation = difficultWord.translation,
            lemma = difficultWord.lemma.ifBlank { token?.let(::lemmaOf).orEmpty() },
            cefrLevel = difficultWord.cefrLevel,
            fromGlossary = difficultWord.source == TranslationSource.GLOSSARY
        )
    }

    val vocabPhrase = vocab.phraseAt(tokens, tokenIndex)
    if (vocabPhrase != null) {
        return PopoverContent.Phrase(
            original = Utf8OffsetMapper.sliceText(
                tokens,
                vocabPhrase.startIndex,
                vocabPhrase.endIndex,
                originalText,
                byteToCharIndex
            ),
            phraseType = vocabPhrase.entry.latestPhraseType.orEmpty(),
            translationOrDefinition = vocabPhrase.entry.latestTranslation,
            startIndex = vocabPhrase.startIndex,
            endIndex = vocabPhrase.endIndex,
            fromVocab = true,
            seenCount = vocabPhrase.entry.count
        )
    }

    val token = tokens.getOrNull(tokenIndex) ?: return null
    val vocabWord = vocab.wordAt(token) ?: return null
    return PopoverContent.Word(
        tokenIndex = tokenIndex,
        original = token.text,
        translation = vocabWord.latestTranslation,
        lemma = vocabWord.lemma,
        cefrLevel = vocabWord.latestCefrLevel.orEmpty(),
        fromGlossary = false,
        fromVocab = true,
        seenCount = vocabWord.count
    )
}

/**
 * Keyboard navigation over the tokens that answer to activation.
 *
 * The reader treats its interactive words as one composite widget: navigation
 * enters the text once and then steps between the words that respond to
 * activation, instead of making every token a stop.
 */
object InteractiveTokens {
    /** Direction of a step over the interactive token indices. */
    enum class Direction { FORWARD, BACKWARD }

    /**
     * Lists the token indices that answer to activation, in reading order.
     *
     * A multi-token phrase contributes only its first token, so one translation
     * costs one stop rather than one per word.
     */
    fun indices(tokens: List<Token>, difficultSet: Set<Int>, phraseMap: PhraseMap, vocabSet: Set<Int>): List<Int> {
        val indices = mutableListOf<Int>()
        val seenPhrases: MutableSet<Phrase> = Collections.newSetFromMap(IdentityHashMap())
        for (token in tokens) {
            val phrase = phraseMap[token.index]
            if (phrase != null) {
                if (seenPhrases.add(phrase)) indices += token.index
                continue
            }
            if (token.index in difficultSet || token.index in vocabSet) indices += token.index
        }
        return indices
    }

    /**
     * Returns the interactive token index one step away from [current].
     *
     * A [current] that is not itself interactive selects the nearest index on
     * that side. Movement clamps at both ends instead of wrapping.
     */
    fun step(indices: List<Int>, current: Int?, direction: Direction): Int? {
        if (indices.isEmpty()) return null
        if (current == null) {
            return if (direction == Direction.FORWARD) indices.first() else indices.last()
        }
        if (direction == Direction.FORWARD) {
            return indices.firstOrNull { it > current } ?: indices.last()
        }
        return indices.lastOrNull { it < current } ?: indices.first()
    }
}

/**
 * Builds the ordered render segments for a plain article: word tokens, the gaps
 * between them, and any markdown image or link spans.
 *
 * Tokens starting inside a markdown span are dropped, because they only existed
 * as fragments of the span's URL or alt text.
 */
fun buildRenderSegments(tokens: List<Token>, originalText: String): List<RenderSegment> {
    if (tokens.isEmpty() && originalText.isEmpty()) return emptyList()
    return RenderSegmentBuilder(tokens, originalText).build()
}

/** Locates markdown image and link spans with safe URLs, in source order. */
fun findMarkdownSpans(text: String): List<MarkdownSpan> = MARKDOWN_SPAN_REGEX.findAll(text).mapNotNull { match ->
    val url = match.groupValues[3]
    if (!isHttpUrl(url)) {
        null
    } else {
        MarkdownSpan(
            start = match.range.first,
            end = match.range.last + 1,
            kind = if (match.groupValues[1] == "!") MarkdownSpanKind.IMAGE else MarkdownSpanKind.LINK,
            text = match.groupValues[2],
            url = url
        )
    }
}.toList()

/**
 * Whether [url] may be rendered as a link or image.
 *
 * Only http(s) URLs qualify, so `javascript:` and `data:` references stay
 * visible as raw prose instead of becoming activatable.
 */
fun isHttpUrl(url: String): Boolean = HTTP_URL_REGEX.containsMatchIn(url)

// `(!?)[text](url "optional title")`: text has no `]` or newline, url no space or `)`.
private val MARKDOWN_SPAN_REGEX = Regex("""(!?)\[([^\]\n]*)]\(\s*([^)\s]+)(?:\s+[^)]*)?\)""")

private val HTTP_URL_REGEX = Regex("^https?://", RegexOption.IGNORE_CASE)

/** Emits the segments of a plain article while walking the tokens and spans once. */
private class RenderSegmentBuilder(
    private val tokens: List<Token>,
    private val text: String
) {
    private val byteToChar = Utf8OffsetMapper.buildByteToCharIndexMap(text)
    private val spans = findMarkdownSpans(text)
    private val segments = mutableListOf<RenderSegment>()
    private var tokenPosition = 0
    private var cursor = 0

    fun build(): List<RenderSegment> {
        for (span in spans) {
            if (span.start < cursor) continue
            emitWordsUntil(span.start)
            segments += when (span.kind) {
                MarkdownSpanKind.IMAGE -> RenderSegment.Image(span.text, span.url)
                MarkdownSpanKind.LINK -> RenderSegment.Link(span.text, span.url, span.start + 1)
            }
            while (tokenPosition < tokens.size && charIndex(tokens[tokenPosition].start) < span.end) {
                tokenPosition++
            }
            cursor = span.end
        }
        emitWordsUntil(text.length)
        return segments
    }

    private fun emitWordsUntil(limit: Int) {
        while (tokenPosition < tokens.size) {
            val token = tokens[tokenPosition]
            val start = charIndex(token.start)
            if (start >= limit) break
            if (start > cursor) segments += RenderSegment.Gap(text.substring(cursor, start))
            segments += RenderSegment.Word(token.text, token.index)
            cursor = charIndex(token.end)
            tokenPosition++
        }
        if (cursor < limit) {
            segments += RenderSegment.Gap(text.substring(cursor, limit))
            cursor = limit
        }
    }

    private fun charIndex(byteOffset: Int): Int = Utf8OffsetMapper.charIndex(byteToChar, byteOffset)
}
