package ru.tinyops.deepreader.ui.reader

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.reader.CommentNode
import ru.tinyops.deepreader.core.reader.QuoteNode
import ru.tinyops.deepreader.core.reader.RenderNode
import ru.tinyops.deepreader.core.reader.Utf8OffsetMapper
import ru.tinyops.deepreader.core.reader.buildMarkdownBlocks
import ru.tinyops.deepreader.core.reader.groupComments
import ru.tinyops.deepreader.core.reader.nestBlocks
import ru.tinyops.deepreader.core.reader.resolveClickContent
import ru.tinyops.deepreader.core.vocab.buildVocabIndex
import ru.tinyops.deepreader.core.vocab.matchPhraseAt

/**
 * Timing checks over article-sized fixtures.
 *
 * The budgets are deliberately loose: they catch an order of magnitude
 * regression on a loaded CI machine, while the printed medians are what the
 * tuning work is compared against.
 */
class ReaderPerformanceTest {
    @Test
    fun longMarkdownArticleStaysWithinBudget() {
        val text = markdownArticle()
        val tokens = wordTokens(text)
        assertTrue(tokens.size >= MIN_ARTICLE_TOKENS, "fixture has ${tokens.size} tokens")
        println("[perf] article fixture: ${tokens.size} tokens, ${text.length} chars")

        val byteMap = medianMillis("Utf8OffsetMapper.buildByteToCharIndexMap") {
            Utf8OffsetMapper.buildByteToCharIndexMap(text)
        }
        val blocks = buildMarkdownBlocks(tokens, text)
        val parse = medianMillis("buildMarkdownBlocks") { buildMarkdownBlocks(tokens, text) }
        val nesting = medianMillis("nestBlocks") { nestBlocks(blocks) }
        val flattened = flattenReader(articleInput(tokens, text))
        val flatten = medianMillis("ReaderFlattener (markdown)") { flattenReader(articleInput(tokens, text)) }
        val marks = articleMarks(tokens)
        val styles = TokenTextStyles.of(ReaderPalette.LIGHT)
        val models = medianMillis("buildTokenTextModels") {
            buildTokenTextModels(flattened, marks, styles, copyLinks = false)
        }
        val vocabIndex = buildVocabIndex(vocabEntries())
        val payload = ArticlePayload(
            id = "a",
            status = ArticleStatus.ENRICHED,
            title = "A long article",
            author = "Writer",
            lang = "en",
            originalText = text,
            tokens = tokens,
            enrichment = articleEnrichment(tokens),
            enrichmentVersion = 1,
            enrichmentCoverage = 1.0
        )
        val readerMarks = medianMillis("buildReaderMarks (overlay scan)") { buildReaderMarks(payload, vocabIndex) }
        val marksCache = ReaderMarksCache()
        marksCache.of(payload, vocabIndex)
        val marksHit = medianMillis("ReaderMarksCache hit x 1000") {
            repeat(1_000) { marksCache.of(payload, vocabIndex) }
        }
        val vocabBuild = medianMillis("buildVocabIndex (500 entries)") { buildVocabIndex(vocabEntries()) }

        assertTrue(byteMap < BYTE_MAP_BUDGET_MS, "byte map took $byteMap ms")
        assertTrue(parse < PARSE_BUDGET_MS, "markdown parse took $parse ms")
        assertTrue(nesting < PARSE_BUDGET_MS, "quote nesting took $nesting ms")
        assertTrue(flatten < FLATTEN_BUDGET_MS, "flatten took $flatten ms")
        assertTrue(models < MODELS_BUDGET_MS, "text models took $models ms")
        assertTrue(readerMarks < MARKS_BUDGET_MS, "marks took $readerMarks ms")
        assertTrue(marksHit < MARKS_HIT_BUDGET_MS, "cached marks took $marksHit ms for 1000 hits")
        assertTrue(vocabBuild < VOCAB_BUDGET_MS, "vocab index took $vocabBuild ms")
    }

    @Test
    fun largeCommentThreadStaysWithinBudget() {
        val text = commentThread()
        val tokens = wordTokens(text)
        val blocks = buildMarkdownBlocks(tokens, text)
        val grouped = groupComments(nestBlocks(blocks))
        assertEquals(COMMENT_COUNT, countComments(grouped))
        println("[perf] thread fixture: ${tokens.size} tokens, $COMMENT_COUNT comments")

        val parse = medianMillis("thread buildMarkdownBlocks") { buildMarkdownBlocks(tokens, text) }
        val nesting = medianMillis("thread nestBlocks") { nestBlocks(blocks) }
        val grouping = medianMillis("groupComments") { groupComments(nestBlocks(blocks)) }
        val flatten = medianMillis("ReaderFlattener (thread)") { flattenReader(threadInput(tokens, text)) }

        assertTrue(parse < PARSE_BUDGET_MS, "thread parse took $parse ms")
        assertTrue(nesting < PARSE_BUDGET_MS, "thread nesting took $nesting ms")
        assertTrue(grouping < PARSE_BUDGET_MS, "comment grouping took $grouping ms")
        assertTrue(flatten < FLATTEN_BUDGET_MS, "thread flatten took $flatten ms")
    }

    @Test
    fun phraseMatcherScalesWithTheVocabularyNotTheArticle() {
        val index = buildVocabIndex(vocabEntries())
        val tokens = wordTokens("A paragraph with a 0 line and a paragraph with a 1 line.")
        var found = 0
        val elapsed = medianMillis("matchPhraseAt x $PROBES", runs = 3) {
            found = 0
            repeat(PROBES) { offset ->
                if (matchPhraseAt(index, tokens, offset % tokens.size) != null) found++
            }
        }
        println("[perf] phrase matches: $found of $PROBES")
        assertTrue(elapsed < MATCH_BUDGET_MS, "phrase matching took $elapsed ms for $PROBES probes")
    }

    @Test
    fun tapResolutionUsesPrebuiltMaps() {
        val text = markdownArticle()
        val tokens = wordTokens(text)
        val enrichment = articleEnrichment(tokens)
        val payload = ArticlePayload(
            id = "a",
            status = ArticleStatus.ENRICHED,
            title = "A long article",
            author = "Writer",
            lang = "en",
            originalText = text,
            tokens = tokens,
            enrichment = enrichment,
            enrichmentVersion = 1,
            enrichmentCoverage = 1.0
        )
        val maps = ReaderTapMaps.build(payload)
        val withoutMaps = medianMillis("resolveClickContent (builds byte map)") {
            repeat(TAPS) {
                resolveClickContent(TOKEN_PROBE, tokens, text, maps.difficultWords, maps.phrases)
            }
        }
        val withMaps = medianMillis("resolveClickContent (prebuilt maps)") {
            repeat(TAPS) {
                resolveClickContent(
                    TOKEN_PROBE,
                    tokens,
                    text,
                    maps.difficultWords,
                    maps.phrases,
                    byteToCharIndex = maps.byteToCharIndex
                )
            }
        }
        val buildMaps = medianMillis("ReaderTapMaps.build") { ReaderTapMaps.build(payload) }
        val ratio = withoutMaps.toDouble() / withMaps.coerceAtLeast(1).toDouble()
        println("[perf] tap resolution: ${String.format(Locale.US, "%.1f", ratio)}x faster with prebuilt maps")
        assertTrue(withMaps < TAP_BUDGET_MS, "tap resolution took $withMaps ms for $TAPS taps")
        assertTrue(buildMaps < TAP_MAPS_BUDGET_MS, "tap maps took $buildMaps ms")
    }

    private fun medianMillis(label: String, warmups: Int = 2, runs: Int = 5, block: () -> Unit): Long {
        repeat(warmups) { block() }
        val samples = LongArray(runs) {
            val started = System.nanoTime()
            block()
            (System.nanoTime() - started) / 1_000
        }
        samples.sort()
        val median = samples[samples.size / 2]
        println("[perf] $label: ${samples.joinToString(",")} us median=$median us")
        return median / 1_000
    }

    private fun articleInput(tokens: List<Token>, text: String) = ReaderFlattenInput(
        header = testHeader(),
        content = ReaderContent(tokens, text, ContentFormat.MARKDOWN, SourceType.ARTICLE),
        summary = "A short summary of the article.",
        glossary = emptyList(),
        collapsed = emptySet(),
        showLegend = true,
        showEndActions = true
    )

    private fun threadInput(tokens: List<Token>, text: String) = ReaderFlattenInput(
        header = testHeader(),
        content = ReaderContent(tokens, text, ContentFormat.MARKDOWN, SourceType.COMMENTS),
        summary = "",
        glossary = emptyList(),
        collapsed = emptySet(),
        showLegend = false,
        showEndActions = true
    )

    private fun articleMarks(tokens: List<Token>): ReaderMarks {
        val difficult = tokens.filterIndexed { index, _ -> index % 40 == 7 }.mapTo(LinkedHashSet()) { it.index }
        val phrases = LinkedHashMap<Int, IntRange>()
        var start = 20
        while (start + 2 < tokens.size) {
            val range = start..start + 2
            range.forEach { phrases.putIfAbsent(it, range) }
            start += 60
        }
        val vocab = tokens.filterIndexed { index, _ -> index % 55 == 3 }.mapTo(LinkedHashSet()) { it.index }
        return ReaderMarks(difficult = difficult, phraseOf = phrases, vocab = vocab)
    }

    private fun articleEnrichment(tokens: List<Token>) = Enrichment(
        difficultWords = tokens.filterIndexed { index, _ -> index % 40 == 7 }.map { token ->
            DifficultWord(
                tokenIndex = token.index,
                lemma = token.text.lowercase(),
                translation = "translation",
                cefrLevel = "B2"
            )
        },
        phrases = (20 until tokens.size step 60).map { start ->
            Phrase(
                startIndex = start,
                endIndex = minOf(start + 2, tokens.lastIndex),
                type = PhraseType.TERM,
                text = "phrase",
                translation = "phrase translation"
            )
        }
    )

    private fun vocabEntries(): List<VocabEntry> = buildList {
        repeat(VOCAB_WORDS) { index -> add(wordEntry("word$index")) }
        repeat(VOCAB_PHRASES) { index -> add(phraseEntry("paragraph with a $index")) }
    }

    private fun wordEntry(lemma: String) = VocabEntry(
        entryKey = "word:ru:$lemma",
        kind = LookupKind.WORD,
        lemma = lemma,
        targetLang = "ru",
        surfaceForms = listOf(lemma),
        count = 1,
        firstSeen = TIMESTAMP,
        lastSeen = TIMESTAMP,
        latestTranslation = "perevod",
        latestCefrLevel = "B1",
        latestContext = "context",
        latestArticleId = "a",
        latestArticleTitle = "Article",
        updatedAt = TIMESTAMP
    )

    private fun phraseEntry(lemma: String) = VocabEntry(
        entryKey = "phrase:ru:$lemma",
        kind = LookupKind.PHRASE,
        lemma = lemma,
        targetLang = "ru",
        surfaceForms = emptyList(),
        count = 1,
        firstSeen = TIMESTAMP,
        lastSeen = TIMESTAMP,
        latestTranslation = "perevod",
        latestPhraseType = "term",
        latestContext = "context",
        latestArticleId = "a",
        latestArticleTitle = "Article",
        updatedAt = TIMESTAMP
    )

    private fun countComments(nodes: List<RenderNode>): Int = nodes.sumOf { node ->
        when (node) {
            is CommentNode -> 1 + countComments(node.children)
            is QuoteNode -> countComments(node.children)
            else -> 0
        }
    }

    private fun markdownArticle(): String = buildString {
        append("# A long article\n\n")
        append("Opening paragraph with **strong** and *emphasis* and `inline code` and ")
        append("[a first link](https://example.com/start) inside ordinary prose.\n\n")
        repeat(ARTICLE_BLOCKS) { index ->
            when (index % 12) {
                0 -> append("## Section ${index / 12}\n\n")
                1 -> append(
                    "A paragraph of plain prose that carries enough words to wrap across " +
                        "several lines on a phone screen and to exercise segmentation.\n\n"
                )

                2 -> append("- First bullet with a **bold** word\n- Second bullet with *slanted* text\n\n")
                3 -> append("> A quoted paragraph that belongs to someone else and sits on a rail.\n\n")
                4 -> append("```kotlin\nval answer = 42\nprintln(answer)\n```\n\n")
                5 -> append("1. Ordered one\n2. Ordered two\n3. Ordered three\n\n")
                6 -> append("| Term | Meaning |\n| --- | --- |\n| alpha | first |\n| beta | second |\n\n")
                7 -> append("Paragraph with an image ![A diagram](https://example.com/diagram.png) inside it.\n\n")
                8 -> append("> Quoted line.\n>\n> > Deeper quoted line with a few more words.\n\n")
                9 -> append("A paragraph with ~~struck text~~ and a second [link](https://example.com/x).\n\n")
                10 -> append("## Another heading ${index / 12}\n\nText under it with `code` and emphasis.\n\n")
                else -> append(
                    "Closing paragraph with a sentence long enough to translate, followed by " +
                        "another sentence and a final clause about reading.\n\n"
                )
            }
        }
        append("---\n\nThe end.\n")
    }

    private fun commentThread(): String = buildString {
        repeat(CHAINS) { chain ->
            append("#### Author $chain\n\n")
            append("Top level comment $chain with a few words of prose to translate.\n\n")
            for (depth in 1 until CHAIN_DEPTH) {
                val prefix = "> ".repeat(depth)
                append(prefix).append("#### Author $chain.$depth\n")
                append(prefix).append('\n')
                append(prefix).append("Reply $depth with words that belong to the branch.\n")
                append(prefix).append('\n')
            }
            append('\n')
        }
    }

    private companion object {
        const val MIN_ARTICLE_TOKENS = 10_000
        const val ARTICLE_BLOCKS = 1_200
        const val CHAINS = 50
        const val CHAIN_DEPTH = 12
        const val COMMENT_COUNT = CHAINS * CHAIN_DEPTH
        const val VOCAB_WORDS = 400
        const val VOCAB_PHRASES = 100
        const val PROBES = 20_000
        const val TAPS = 200
        const val TOKEN_PROBE = 4_000
        const val TIMESTAMP = "2026-01-01T00:00:00Z"

        const val BYTE_MAP_BUDGET_MS = 500L
        const val PARSE_BUDGET_MS = 5_000L
        const val FLATTEN_BUDGET_MS = 5_000L
        const val MODELS_BUDGET_MS = 5_000L
        const val MARKS_BUDGET_MS = 5_000L
        const val MARKS_HIT_BUDGET_MS = 100L
        const val VOCAB_BUDGET_MS = 1_000L
        const val MATCH_BUDGET_MS = 2_000L
        const val TAP_MAPS_BUDGET_MS = 1_000L
        const val TAP_BUDGET_MS = 500L
    }
}
