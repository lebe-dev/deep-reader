package ru.tinyops.deepreader.core.vocab

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.LookupSource
import ru.tinyops.deepreader.core.model.RequestLimits
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.model.lemmaOf
import ru.tinyops.deepreader.core.reader.Utf8OffsetMapper
import ru.tinyops.deepreader.core.serialization.TimestampUtils

/** Context sentences are truncated to this many characters on a word boundary. */
const val MAX_CONTEXT_LEN: Int = 300

private const val MAX_ENTRY_KEY_BYTES = 300
private const val MAX_SURFACE_BYTES = 200
private const val MAX_LEMMA_BYTES = 200
private const val MAX_TITLE_BYTES = 500
private const val MAX_TRANSLATION_BYTES = 500

/** ISO form with milliseconds and a `Z` suffix, matching the wire timestamps. */
private val ISO_MILLIS: DateTimeFormatter =
    DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

/** The resolved term a capture works from: one token or an inclusive range. */
sealed interface CaptureTarget {
    val kind: String
    val spanStart: Int
    val spanEnd: Int

    /** Verbatim article text of the term. */
    val surface: String

    /** Translation already shown to the user; empty when none is known. */
    val translation: String

    val cefrLevel: String?
    val phraseType: String?

    /** A single tapped token. */
    data class Word(
        val tokenIndex: Int,
        override val surface: String,
        override val translation: String,
        override val cefrLevel: String? = null
    ) : CaptureTarget {
        override val kind: String get() = LookupKind.WORD
        override val spanStart: Int get() = tokenIndex
        override val spanEnd: Int get() = tokenIndex
        override val phraseType: String? get() = null
    }

    /** An inclusive token range. */
    data class Phrase(
        val startIndex: Int,
        val endIndex: Int,
        override val surface: String,
        override val translation: String,
        override val phraseType: String? = null
    ) : CaptureTarget {
        override val kind: String get() = LookupKind.PHRASE
        override val spanStart: Int get() = startIndex
        override val spanEnd: Int get() = endIndex
        override val cefrLevel: String? get() = null
    }
}

/** Everything a passive capture needs from the reader page. */
data class CaptureInput(
    val articleId: String,
    val articleTitle: String,
    val target: CaptureTarget,
    val tokens: List<Token>,
    val originalText: String,
    val enrichment: Enrichment,
    /** Target translation language, baked into the entry key. */
    val targetLang: String
)

/**
 * Builds the lookup event for a resolved term. Pure apart from the clock, so
 * it is testable without storage.
 *
 * Returns null when the term cannot be keyed: an out-of-range span, or a lemma
 * that normalizes to nothing.
 */
fun buildLookupEvent(
    input: CaptureInput,
    now: Instant = Instant.now(),
    id: String = UUID.randomUUID().toString()
): LookupEvent? {
    val tokens = input.tokens
    val target = input.target
    val token = tokens.getOrNull(target.spanStart) ?: return null

    val entryKey =
        when (target) {
            is CaptureTarget.Phrase -> phraseEntryKey(input.targetLang, tokens, target.startIndex, target.endIndex)
            is CaptureTarget.Word -> wordEntryKey(input.targetLang, token)
        }
    if (!VocabCaptureBounds.isValidEntryKey(entryKey)) {
        return null
    }

    val lemma =
        when (target) {
            is CaptureTarget.Phrase ->
                (target.startIndex..target.endIndex).joinToString(" ") { lemmaOf(tokens[it]) }
            is CaptureTarget.Word -> lemmaOf(token)
        }

    return LookupEvent(
        id = id,
        entryKey = entryKey,
        kind = target.kind,
        articleId = input.articleId,
        articleTitle = VocabCaptureBounds.truncateBytes(input.articleTitle, MAX_TITLE_BYTES),
        spanStart = target.spanStart,
        spanEnd = target.spanEnd,
        surface = VocabCaptureBounds.truncateBytes(target.surface, MAX_SURFACE_BYTES),
        lemma = VocabCaptureBounds.truncateBytes(lemma, MAX_LEMMA_BYTES),
        translation = VocabCaptureBounds.truncateBytes(target.translation, MAX_TRANSLATION_BYTES),
        cefrLevel = target.cefrLevel?.takeIf { it.isNotEmpty() },
        phraseType = target.phraseType?.takeIf { it.isNotEmpty() },
        context = contextFor(target.spanStart, tokens, input.originalText, input.enrichment),
        occurredAt = ISO_MILLIS.format(now)
    )
}

/** Everything a manual save needs from the reader page. */
data class ManualSaveInput(
    val articleId: String,
    val articleTitle: String,
    val kind: String,
    /** First token of the term. */
    val startIndex: Int,
    /** Last token of the term; equal to [startIndex] for a word. */
    val endIndex: Int,
    val tokens: List<Token>,
    val originalText: String,
    val enrichment: Enrichment,
    /** Target translation language, baked into the entry key. */
    val targetLang: String
)

/** What a manual save produced. */
sealed interface ManualSaveResult {
    data class Saved(val event: LookupEvent) : ManualSaveResult

    data object Duplicate : ManualSaveResult

    data object Rejected : ManualSaveResult
}

/**
 * Builds the event for a manually saved term. Pure, like [buildLookupEvent].
 *
 * The translation is filled in only when the article enrichment already covers
 * exactly this span, so saving an already annotated word spends no translation
 * call. Otherwise it stays empty and the outbox resolves it.
 *
 * Returns null when the span cannot be keyed.
 */
fun buildManualEvent(
    input: ManualSaveInput,
    now: Instant = Instant.now(),
    id: String = UUID.randomUUID().toString()
): LookupEvent? {
    val tokens = input.tokens
    if (input.startIndex < 0 || input.endIndex < input.startIndex || input.endIndex >= tokens.size) {
        return null
    }
    val token = tokens[input.startIndex]

    val entryKey =
        if (input.kind == LookupKind.PHRASE) {
            phraseEntryKey(input.targetLang, tokens, input.startIndex, input.endIndex)
        } else {
            wordEntryKey(input.targetLang, token)
        }
    if (!VocabCaptureBounds.isValidEntryKey(entryKey)) {
        return null
    }

    val lemma = (input.startIndex..input.endIndex).joinToString(" ") { lemmaOf(tokens[it]) }
    val known = knownTranslation(input)

    return LookupEvent(
        id = id,
        entryKey = entryKey,
        kind = input.kind,
        articleId = input.articleId,
        articleTitle = VocabCaptureBounds.truncateBytes(input.articleTitle, MAX_TITLE_BYTES),
        spanStart = input.startIndex,
        spanEnd = input.endIndex,
        surface = VocabCaptureBounds.truncateBytes(
            sliceText(tokens, input.startIndex, input.endIndex, input.originalText),
            MAX_SURFACE_BYTES
        ),
        lemma = VocabCaptureBounds.truncateBytes(lemma, MAX_LEMMA_BYTES),
        translation = VocabCaptureBounds.truncateBytes(known?.translation ?: "", MAX_TRANSLATION_BYTES),
        cefrLevel = known?.cefrLevel?.takeIf { it.isNotEmpty() },
        phraseType = known?.phraseType?.takeIf { it.isNotEmpty() },
        context = contextFor(input.startIndex, tokens, input.originalText, input.enrichment),
        source = LookupSource.MANUAL,
        occurredAt = ISO_MILLIS.format(now)
    )
}

private data class KnownTranslation(
    val translation: String,
    val cefrLevel: String? = null,
    val phraseType: String? = null
)

/**
 * The translation the article enrichment already holds for this exact span. A
 * phrase must match the annotated range exactly, because a partial overlap
 * describes a different term.
 */
private fun knownTranslation(input: ManualSaveInput): KnownTranslation? {
    if (input.kind == LookupKind.PHRASE) {
        val phrase =
            input.enrichment.phrases.find {
                it.startIndex == input.startIndex && it.endIndex == input.endIndex
            } ?: return null
        if (phrase.translation.isEmpty()) return null
        return KnownTranslation(phrase.translation, phraseType = phrase.type)
    }

    val word = input.enrichment.difficultWords.find { it.tokenIndex == input.startIndex } ?: return null
    if (word.translation.isEmpty()) return null
    return KnownTranslation(word.translation, cefrLevel = word.cefrLevel)
}

/**
 * Positions already captured during one reader session, keyed by
 * `articleId:kind:spanStart`. It only avoids redundant queue rows while a page
 * is open; storage-level uniqueness stays authoritative across sessions.
 */
class CaptureSession {
    private val captured = mutableSetOf<String>()

    /** Claims a position, returning false when it was already captured. */
    fun tryClaim(event: LookupEvent): Boolean = captured.add(dedupeKey(event))

    /** Releases a claim so a failed capture can be retried. */
    fun release(event: LookupEvent) {
        captured.remove(dedupeKey(event))
    }

    /** Clears every claim, called when the reader loads an article. */
    fun reset() {
        captured.clear()
    }

    private fun dedupeKey(event: LookupEvent): String = "${event.articleId}:${event.kind}:${event.spanStart}"
}

/**
 * Applies a lookup to the local aggregate so other occurrences of the same
 * lemma light up at once.
 *
 * With [incrementCount] the stored count owns the occurrence and the row is
 * stamped with the event time, which is what local mode needs because it has no
 * pending outbox row to add. Without it the row mirrors server state: a new entry
 * starts at count 0 with an empty updatedAt, the pending outbox row supplies the
 * displayed +1, and the next pull replaces the row wholesale.
 */
fun mergeLookupEntry(existing: VocabEntry?, event: LookupEvent, incrementCount: Boolean = false): VocabEntry {
    if (existing != null) {
        val lastSeen = if (TimestampUtils.isNewer(event.occurredAt, existing.lastSeen)) {
            event.occurredAt
        } else {
            existing.lastSeen
        }
        return existing.copy(
            surfaceForms = VocabCaptureBounds.mergeSurfaceForms(existing.surfaceForms, event.surface),
            count = if (incrementCount) existing.count + 1 else existing.count,
            lastSeen = lastSeen,
            // An empty translation means pending, not none: never blank a known one.
            latestTranslation = event.translation.ifEmpty { existing.latestTranslation },
            latestCefrLevel = event.cefrLevel ?: existing.latestCefrLevel,
            latestPhraseType = event.phraseType ?: existing.latestPhraseType,
            latestContext = event.context,
            latestArticleId = event.articleId,
            latestArticleTitle = event.articleTitle,
            latestSource = VocabCaptureBounds.sourceOf(event),
            updatedAt = if (incrementCount) event.occurredAt else existing.updatedAt,
            deletedAt = null
        )
    }

    return VocabEntry(
        entryKey = event.entryKey,
        kind = event.kind,
        lemma = event.lemma,
        targetLang = event.entryKey.split(':').getOrNull(1) ?: "",
        surfaceForms = listOf(event.surface),
        count = if (incrementCount) 1 else 0,
        firstSeen = event.occurredAt,
        lastSeen = event.occurredAt,
        latestTranslation = event.translation,
        latestCefrLevel = event.cefrLevel,
        latestPhraseType = event.phraseType,
        latestContext = event.context,
        latestArticleId = event.articleId,
        latestArticleTitle = event.articleTitle,
        latestSource = VocabCaptureBounds.sourceOf(event),
        updatedAt = if (incrementCount) event.occurredAt else ""
    )
}

/**
 * Writes a translation that arrived after the fact onto the local aggregate, so
 * the popover and the words screen stop showing the pending state.
 */
fun applyTranslationToEntry(existing: VocabEntry, event: LookupEvent): VocabEntry = existing.copy(
    latestTranslation = event.translation.ifEmpty { existing.latestTranslation },
    latestCefrLevel = event.cefrLevel ?: existing.latestCefrLevel,
    latestPhraseType = event.phraseType ?: existing.latestPhraseType
)

/**
 * The covering sentence, truncated to [MAX_CONTEXT_LEN] on a word boundary and
 * capped to the server's UTF-8 byte budget. Empty when no sentence covers the token.
 */
fun contextFor(tokenIndex: Int, tokens: List<Token>, originalText: String, enrichment: Enrichment): String {
    val sentence = findCoveringSentence(tokenIndex, enrichment.sentences) ?: return ""
    val text = sliceText(tokens, sentence.startIndex, sentence.endIndex, originalText).trim()
    val shortened = truncateOnWordBoundary(text, MAX_CONTEXT_LEN)
    return if (Utf8OffsetMapper.utf8ByteLength(shortened) <= RequestLimits.MAX_TRANSLATE_CONTEXT_LEN) {
        shortened
    } else {
        VocabCaptureBounds.truncateOnWordBoundaryBytes(text, RequestLimits.MAX_TRANSLATE_CONTEXT_LEN)
    }
}

/**
 * Cut [text] to at most [limit] characters, preferring the last whitespace so a
 * word is not sliced in half. An ellipsis marks that something was removed.
 */
fun truncateOnWordBoundary(text: String, limit: Int): String {
    if (text.length <= limit) return text
    val safeEnd = VocabCaptureBounds.safeCodePointBoundary(text, limit)
    val head = text.substring(0, safeEnd)
    val lastSpace = head.lastIndexOf(' ')
    // Only honor the boundary when it is not absurdly early: a single very long
    // word would otherwise truncate to almost nothing.
    val cut = if (lastSpace > limit * 0.5) head.substring(0, lastSpace) else head
    return cut.trimEnd() + "\u2026"
}

private object VocabCaptureBounds {
    fun isValidEntryKey(entryKey: String): Boolean = entryKey.isNotEmpty() &&
        !entryKey.endsWith(':') &&
        Utf8OffsetMapper.utf8ByteLength(entryKey) <= MAX_ENTRY_KEY_BYTES

    fun mergeSurfaceForms(existing: List<String>, surface: String): List<String> {
        if (surface.isBlank()) return existing
        if (existing.any { it.equals(surface, ignoreCase = true) }) return existing
        return (listOf(surface) + existing).take(RequestLimits.MAX_SURFACE_FORMS)
    }

    fun sourceOf(event: LookupEvent): String =
        if (event.source == LookupSource.MANUAL) LookupSource.MANUAL else LookupSource.TAP

    fun truncateOnWordBoundaryBytes(text: String, maxBytes: Int): String {
        if (Utf8OffsetMapper.utf8ByteLength(text) <= maxBytes) return text
        val ellipsisBytes = 3
        val head = truncateBytes(text, (maxBytes - ellipsisBytes).coerceAtLeast(0))
        val lastSpace = head.lastIndexOf(' ')
        val cut = if (lastSpace > head.length / 2) head.substring(0, lastSpace) else head
        return cut.trimEnd() + "\u2026"
    }

    fun truncateBytes(text: String, maxBytes: Int): String {
        if (Utf8OffsetMapper.utf8ByteLength(text) <= maxBytes) return text
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            val cpBytes = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> if (codePoint in 0xD800..0xDFFF) 1 else 3
                else -> 4
            }
            if (bytes + cpBytes > maxBytes) break
            bytes += cpBytes
            index += charCount
        }
        return text.substring(0, index)
    }

    fun safeCodePointBoundary(text: String, index: Int): Int {
        if (index <= 0 || index >= text.length) return index.coerceIn(0, text.length)
        return if (Character.isLowSurrogate(text[index]) && Character.isHighSurrogate(text[index - 1])) {
            index - 1
        } else {
            index
        }
    }
}

/**
 * The tightest sentence covering a token index.
 */
private fun findCoveringSentence(tokenIndex: Int, sentences: List<SentenceTranslation>): SentenceTranslation? {
    var best: SentenceTranslation? = null
    for (sentence in sentences) {
        if (tokenIndex < sentence.startIndex || tokenIndex > sentence.endIndex) continue
        val current = best
        if (current == null || sentence.endIndex - sentence.startIndex < current.endIndex - current.startIndex) {
            best = sentence
        }
    }
    return best
}

/**
 * Reconstructs the display text of an inclusive token range. Token offsets are
 * UTF-8 byte offsets into [originalText], so the slice is taken on bytes.
 */
private fun sliceText(tokens: List<Token>, startIndex: Int, endIndex: Int, originalText: String): String {
    if (tokens.isEmpty()) return ""
    val first = tokens.getOrNull(startIndex) ?: return ""
    val last = tokens.getOrNull(endIndex) ?: return ""
    val bytes = originalText.toByteArray(Charsets.UTF_8)
    if (first.start < 0 || last.end > bytes.size || first.start > last.end) return ""
    return String(bytes, first.start, last.end - first.start, Charsets.UTF_8)
}
