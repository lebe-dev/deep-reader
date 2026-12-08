package ru.tinyops.deepreader.core.enrich

import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.TranslationSource
import ru.tinyops.deepreader.core.vocab.normalize

/**
 * The accept/reject authority for model-produced annotations.
 *
 * A token index must fall inside the article, every range must satisfy
 * `start <= end`, translations must be non-empty, and a phrase's echoed text must
 * spell the same word sequence as its range. Already-known vocabulary is
 * filtered out. Glossary entries pass through unchanged. The input is never
 * mutated.
 */
fun sanitizeEnrichment(enrichment: Enrichment, tokens: List<Token>, known: KnownVocabulary? = null): Enrichment =
    Enrichment(
        difficultWords = sanitizeWords(enrichment.difficultWords, tokens, enrichment.glossary, known),
        phrases = sanitizePhrases(enrichment.phrases, tokens, known),
        sentences = sanitizeSentences(enrichment.sentences, tokens),
        glossary = enrichment.glossary
    )

private fun sanitizeWords(
    words: List<DifficultWord>,
    tokens: List<Token>,
    glossary: List<GlossaryEntry>,
    known: KnownVocabulary?
): List<DifficultWord> = words.mapNotNull { word ->
    if (word.tokenIndex !in tokens.indices || word.translation.isBlank()) return@mapNotNull null
    val token = tokens[word.tokenIndex]
    if (known?.knowsWord(token) == true) return@mapNotNull null
    recoverEchoedTranslation(word, token, glossary)
}

/**
 * Replaces a translation that merely echoes the source word with the glossary
 * definition when one exists, and returns null when the entry has to be dropped.
 */
private fun recoverEchoedTranslation(word: DifficultWord, token: Token, glossary: List<GlossaryEntry>): DifficultWord? {
    val normalized = normalize(word.translation)
    val echoesSource = normalized.isNotEmpty() && normalized == normalize(token.text)
    if (!echoesSource) return word
    val definition = glossaryDefinitionFor(token.text, word.lemma, glossary) ?: return null
    return word.copy(translation = definition, source = TranslationSource.GLOSSARY)
}

private fun sanitizePhrases(phrases: List<Phrase>, tokens: List<Token>, known: KnownVocabulary?): List<Phrase> =
    phrases.mapNotNull { phrase ->
        if (phrase.startIndex !in tokens.indices || phrase.endIndex !in tokens.indices) {
            return@mapNotNull null
        }
        if (phrase.startIndex > phrase.endIndex || phrase.translation.isBlank()) {
            return@mapNotNull null
        }
        val spanText = (phrase.startIndex..phrase.endIndex).joinToString(" ") { tokens[it].text }
        val recovered = if (phrase.text.isBlank()) {
            if (phrase.endIndex - phrase.startIndex + 1 !in 1..6) return@mapNotNull null
            phrase.copy(text = spanText)
        } else if (normalize(phrase.text) != normalize(spanText)) {
            realignPhrase(phrase, tokens) ?: return@mapNotNull null
        } else {
            phrase
        }
        recovered.takeUnless { known?.knowsPhrase(tokens, it.startIndex, it.endIndex) == true }
    }

private fun sanitizeSentences(sentences: List<SentenceTranslation>, tokens: List<Token>): List<SentenceTranslation> =
    sentences.mapNotNull { sentence ->
        if (sentence.startIndex !in tokens.indices || sentence.translation.isBlank()) return@mapNotNull null
        val recovered = if (sentence.endIndex == tokens.size) {
            sentence.copy(endIndex = tokens.lastIndex)
        } else {
            sentence
        }
        recovered.takeIf { it.endIndex in tokens.indices && it.startIndex <= it.endIndex }
    }

/**
 * Combines an existing enrichment with the additions of an incremental pass.
 *
 * Merging is additive and the existing data wins on conflict, so re-running a
 * top-up is idempotent: words are keyed by token index, phrases by range,
 * glossary entries by term, and sentences are kept non-overlapping so the
 * reader maps every token to a single sentence. Inputs are never mutated.
 */
fun mergeEnrichment(existing: Enrichment, addition: Enrichment): Enrichment {
    val words = existing.difficultWords.toMutableList()
    val seenWord = existing.difficultWords.mapTo(HashSet()) { it.tokenIndex }
    for (word in addition.difficultWords) {
        if (seenWord.add(word.tokenIndex)) words.add(word)
    }

    val phrases = existing.phrases.toMutableList()
    val seenPhrase = existing.phrases.mapTo(HashSet()) { it.startIndex to it.endIndex }
    for (phrase in addition.phrases) {
        if (seenPhrase.add(phrase.startIndex to phrase.endIndex)) phrases.add(phrase)
    }

    val glossary = existing.glossary.toMutableList()
    val seenTerm = existing.glossary.mapTo(HashSet()) { it.term }
    for (entry in addition.glossary) {
        if (seenTerm.add(entry.term)) glossary.add(entry)
    }

    val sentences = existing.sentences.toMutableList()
    val covered = HashSet<Int>()
    for (sentence in existing.sentences) covered.addAll(sentence.startIndex..sentence.endIndex)
    for (sentence in addition.sentences) {
        val overlaps = (sentence.startIndex..sentence.endIndex).any { it in covered }
        if (sentence.startIndex > sentence.endIndex || overlaps) continue
        sentences.add(sentence)
        covered.addAll(sentence.startIndex..sentence.endIndex)
    }

    return Enrichment(
        difficultWords = words,
        phrases = phrases,
        sentences = sentences,
        glossary = glossary
    )
}

/**
 * The contiguous token ranges no sentence covers, the only ranges an
 * incremental pass re-sends to the model. Empty when every token is covered.
 */
fun uncoveredSpans(enrichment: Enrichment, tokenCount: Int): List<TokenSpan> {
    if (tokenCount <= 0) return emptyList()
    val covered = BooleanArray(tokenCount)
    for (sentence in enrichment.sentences) {
        val start = sentence.startIndex.coerceAtLeast(0)
        val end = sentence.endIndex.coerceAtMost(tokenCount - 1)
        for (index in start..end) covered[index] = true
    }

    val spans = mutableListOf<TokenSpan>()
    var index = 0
    while (index < tokenCount) {
        if (covered[index]) {
            index++
            continue
        }
        val start = index
        while (index < tokenCount && !covered[index]) index++
        spans.add(TokenSpan(start, index - 1))
    }
    return spans
}

/** Whether every token of the span is covered by a sentence translation. */
fun spanCovered(enrichment: Enrichment, span: TokenSpan): Boolean = (span.startIndex..span.endIndex)
    .all { index -> enrichment.sentences.any { index in it.startIndex..it.endIndex } }

/**
 * Fraction of the article's tokens covered by at least one sentence
 * translation, in `0.0..1.0`. Zero for an article without tokens.
 */
fun sentenceCoverage(enrichment: Enrichment, tokenCount: Int): Double {
    if (tokenCount <= 0) return 0.0
    val covered = BooleanArray(tokenCount)
    var count = 0
    for (sentence in enrichment.sentences) {
        val start = sentence.startIndex.coerceAtLeast(0)
        val end = sentence.endIndex.coerceAtMost(tokenCount - 1)
        for (index in start..end) {
            if (!covered[index]) {
                covered[index] = true
                count++
            }
        }
    }
    return count.toDouble() / tokenCount
}

private fun glossaryDefinitionFor(word: String, lemma: String, glossary: List<GlossaryEntry>): String? {
    val wordNormalized = normalize(word)
    val lemmaNormalized = normalize(lemma)
    for (entry in glossary) {
        val term = normalize(entry.term)
        if (term.isEmpty()) continue
        if (term == wordNormalized || (lemmaNormalized.isNotEmpty() && term == lemmaNormalized)) {
            return entry.definition.trim()
        }
    }
    return null
}
