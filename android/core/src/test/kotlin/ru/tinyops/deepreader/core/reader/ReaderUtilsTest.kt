package ru.tinyops.deepreader.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.TranslationSource
import ru.tinyops.deepreader.core.model.VocabEntry

class ReaderUtilsTest {
    private val emptyEnrichment = Enrichment()

    @Test
    fun indexesDifficultWordsByTokenIndex() {
        val map = buildDifficultWordMap(
            Enrichment(
                difficultWords = listOf(
                    DifficultWord(tokenIndex = 2, lemma = "run", translation = "бежать", cefrLevel = "B1"),
                    DifficultWord(tokenIndex = 5, lemma = "quick", translation = "быстрый", cefrLevel = "A2")
                )
            )
        )

        assertEquals("run", map[2]?.lemma)
        assertEquals("быстрый", map[5]?.translation)
        assertFalse(map.containsKey(0))
    }

    @Test
    fun mapsEveryTokenIndexOfAPhraseToIt() {
        val map = buildPhraseMap(
            Enrichment(
                phrases = listOf(
                    phrase(3, 5, PhraseType.IDIOM, text = "phrase", translation = "идиома")
                )
            )
        )

        assertEquals("идиома", map[3]?.translation)
        assertEquals("идиома", map[4]?.translation)
        assertEquals("идиома", map[5]?.translation)
        assertFalse(map.containsKey(2))
        assertFalse(map.containsKey(6))
    }

    @Test
    fun keepsTheFirstPhraseWhenRangesOverlap() {
        val map = buildPhraseMap(
            Enrichment(
                phrases = listOf(
                    phrase(0, 2, PhraseType.IDIOM, text = "first", translation = "first"),
                    phrase(2, 4, PhraseType.TERM, text = "second", translation = "second")
                )
            )
        )

        assertEquals("first", map[2]?.translation)
    }

    @Test
    fun buildsMapsFromAnEmptyEnrichment() {
        assertTrue(buildDifficultWordMap(emptyEnrichment).isEmpty())
        assertTrue(buildPhraseMap(emptyEnrichment).isEmpty())
    }

    @Test
    fun returnsTheTightestSentenceContainingTheIndex() {
        val sentences = listOf(
            SentenceTranslation(startIndex = 0, endIndex = 10, translation = "wide"),
            SentenceTranslation(startIndex = 3, endIndex = 6, translation = "tight")
        )

        assertEquals("tight", findCoveringSentence(5, sentences)?.translation)
        assertEquals("wide", findCoveringSentence(1, sentences)?.translation)
        assertNull(findCoveringSentence(99, sentences))
    }

    @Test
    fun returnsTheTightestSentenceSpanningTheSelection() {
        val sentences = listOf(
            SentenceTranslation(startIndex = 0, endIndex = 10, translation = "wide"),
            SentenceTranslation(startIndex = 2, endIndex = 5, translation = "tight")
        )

        assertEquals("tight", findCoveringSentenceForRange(2, 5, sentences)?.translation)
        assertEquals("wide", findCoveringSentenceForRange(4, 8, sentences)?.translation)
        assertNull(findCoveringSentenceForRange(5, 20, sentences))
    }

    @Test
    fun matchesAGlossaryTermInsideAPhraseIgnoringCase() {
        val glossary = listOf(
            GlossaryEntry(term = "API", definition = "application programming interface"),
            GlossaryEntry(term = "token", definition = "a unit of text")
        )

        assertEquals("API", findGlossaryItem("the public api surface", glossary)?.term)
        assertNull(findGlossaryItem("nothing relevant here", glossary))
    }

    @Test
    fun prefersAPhraseOverADifficultWordAtTheSameIndex() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)
        val difficultWordMap = buildDifficultWordMap(
            Enrichment(
                difficultWords = listOf(
                    DifficultWord(tokenIndex = 4, lemma = "jump", translation = "прыгать", cefrLevel = "B1")
                )
            )
        )
        val phraseMap = buildPhraseMap(
            Enrichment(
                phrases = listOf(
                    phrase(4, 4, PhraseType.IDIOM, text = "phrase", translation = "фраза")
                )
            )
        )

        val content = resolveClickContent(4, tokens, text, difficultWordMap, phraseMap)

        assertIs<PopoverContent.Phrase>(content)
    }

    @Test
    fun resolvesAPhraseWithItsReconstructedTextAndRange() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)
        val phraseMap = buildPhraseMap(
            Enrichment(
                phrases = listOf(
                    phrase(1, 2, PhraseType.TERM, text = "phrase", translation = "фраза")
                )
            )
        )

        val content = assertIs<PopoverContent.Phrase>(
            resolveClickContent(1, tokens, text, emptyMap(), phraseMap)
        )

        assertEquals("quick brown", content.original)
        assertEquals("фраза", content.translationOrDefinition)
        assertEquals(PhraseType.TERM, content.phraseType)
        assertEquals(1, content.startIndex)
        assertEquals(2, content.endIndex)
        assertFalse(content.fromVocab)
    }

    @Test
    fun resolvesADifficultWordWhenNoPhraseCoversTheIndex() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)
        val difficultWordMap = buildDifficultWordMap(
            Enrichment(
                difficultWords = listOf(
                    DifficultWord(tokenIndex = 4, lemma = "jump", translation = "прыгать", cefrLevel = "B1")
                )
            )
        )
        val phraseMap = buildPhraseMap(
            Enrichment(
                phrases = listOf(
                    phrase(1, 2, PhraseType.TERM, text = "phrase", translation = "фраза")
                )
            )
        )

        val content = assertIs<PopoverContent.Word>(
            resolveClickContent(4, tokens, text, difficultWordMap, phraseMap)
        )

        assertEquals("jumps", content.original)
        assertEquals("прыгать", content.translation)
        assertEquals("jump", content.lemma)
        assertEquals("B1", content.cefrLevel)
        assertFalse(content.fromGlossary)
        assertFalse(content.fromVocab)
    }

    @Test
    fun flagsAWordWhoseTranslationCameFromTheGlossary() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)
        val glossaryMap = buildDifficultWordMap(
            Enrichment(
                difficultWords = listOf(
                    DifficultWord(
                        tokenIndex = 4,
                        lemma = "jump",
                        translation = "определение",
                        cefrLevel = "B1",
                        source = TranslationSource.GLOSSARY
                    )
                )
            )
        )

        val content = assertIs<PopoverContent.Word>(resolveClickContent(4, tokens, text, glossaryMap, emptyMap()))

        assertTrue(content.fromGlossary)
    }

    @Test
    fun fallsBackToTheTokenLemmaWhenTheEnrichmentOmitsIt() {
        val text = "the Quick Fox"
        val tokens = listOf(
            Token(0, "the", 0, 3),
            Token(1, "Quick", 4, 9),
            Token(2, "Fox", 10, 13)
        )
        val map = buildDifficultWordMap(
            Enrichment(
                difficultWords = listOf(
                    DifficultWord(tokenIndex = 1, lemma = "", translation = "быстрый", cefrLevel = "A2")
                )
            )
        )

        val content = assertIs<PopoverContent.Word>(resolveClickContent(1, tokens, text, map, emptyMap()))

        assertEquals("quick", content.lemma)
    }

    @Test
    fun returnsNullForAPlainTokenWithNoEnrichment() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)

        assertNull(resolveClickContent(0, tokens, text, emptyMap(), emptyMap()))
    }

    @Test
    fun resolvesAPhraseFromTheVocabularyOverlay() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)
        val entry = vocabEntry(
            entryKey = "phrase:ru:quick brown",
            kind = "phrase",
            lemma = "quick brown",
            translation = "быстрый коричневый",
            phraseType = PhraseType.TERM
        )
        val vocab = StubVocab(
            wordResult = null,
            phraseResult = VocabPhraseMatch(entry, 1, 2)
        )

        val content = assertIs<PopoverContent.Phrase>(
            resolveClickContent(1, tokens, text, emptyMap(), emptyMap(), vocab)
        )

        assertEquals("quick brown", content.original)
        assertEquals("быстрый коричневый", content.translationOrDefinition)
        assertEquals(PhraseType.TERM, content.phraseType)
        assertEquals(1, content.startIndex)
        assertEquals(2, content.endIndex)
        assertTrue(content.fromVocab)
        assertEquals(4, content.seenCount)
    }

    @Test
    fun fallsBackToAVocabularyWordWhenNoPhraseMatches() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)
        val entry = vocabEntry(
            entryKey = "word:ru:jump",
            kind = "word",
            lemma = "jump",
            translation = "прыгать",
            cefr = "B1"
        )
        val vocab = StubVocab(wordResult = entry)

        val content = assertIs<PopoverContent.Word>(
            resolveClickContent(4, tokens, text, emptyMap(), emptyMap(), vocab)
        )

        assertEquals("jumps", content.original)
        assertEquals("прыгать", content.translation)
        assertEquals("jump", content.lemma)
        assertEquals("B1", content.cefrLevel)
        assertFalse(content.fromGlossary)
        assertTrue(content.fromVocab)
        assertEquals(4, content.seenCount)
    }

    @Test
    fun keepsEnrichmentAboveTheVocabularyOverlay() {
        val text = "the quick brown fox jumps"
        val tokens = spaceTokens(text)
        val difficultWordMap = buildDifficultWordMap(
            Enrichment(
                difficultWords = listOf(
                    DifficultWord(tokenIndex = 4, lemma = "jump", translation = "прыгать", cefrLevel = "B1")
                )
            )
        )
        val vocab = StubVocab(
            wordResult = vocabEntry("word:ru:jump", "word", "jump", "прыгать (словарь)")
        )

        val content = assertIs<PopoverContent.Word>(
            resolveClickContent(4, tokens, text, difficultWordMap, emptyMap(), vocab)
        )

        assertEquals("прыгать", content.translation)
        assertFalse(content.fromVocab)
    }

    @Test
    fun theEmptyVocabLookupNeverMatches() {
        val token = Token(0, "word", 0, 4)

        assertNull(VocabLookup.EMPTY.wordAt(token))
        assertNull(VocabLookup.EMPTY.phraseAt(listOf(token), 0))
    }

    @Test
    fun listsDifficultWordsAndVocabularyMatchesInReadingOrder() {
        val tokens = spaceTokens("the quick brown fox jumps over the lazy dog")

        val indices = InteractiveTokens.indices(tokens, setOf(7), emptyMap(), setOf(1, 3))

        assertEquals(listOf(1, 3, 7), indices)
    }

    @Test
    fun stopsOncePerPhraseRatherThanOncePerPhraseToken() {
        val tokens = spaceTokens("the quick brown fox jumps over the lazy dog")
        val phraseMap = buildPhraseMap(
            Enrichment(
                phrases = listOf(
                    phrase(2, 4, PhraseType.IDIOM, text = "brown fox jumps", translation = "x")
                )
            )
        )

        val indices = InteractiveTokens.indices(tokens, setOf(6), phraseMap, emptySet())

        assertEquals(listOf(2, 6), indices)
    }

    @Test
    fun doesNotEmitATokenTwiceWhenSeveralAnnotationsCoverIt() {
        val tokens = spaceTokens("the quick brown fox jumps over the lazy dog")
        val phraseMap = buildPhraseMap(
            Enrichment(
                phrases = listOf(
                    phrase(1, 2, PhraseType.TERM, text = "quick brown", translation = "x")
                )
            )
        )

        val indices = InteractiveTokens.indices(tokens, setOf(1, 2), phraseMap, setOf(2))

        assertEquals(listOf(1), indices)
    }

    @Test
    fun returnsAnEmptyInteractiveListWhenNothingIsAnnotated() {
        val tokens = spaceTokens("the quick brown fox")

        assertEquals(emptyList(), InteractiveTokens.indices(tokens, emptySet(), emptyMap(), emptySet()))
    }

    @Test
    fun stepsThroughInteractiveIndicesWithoutWrapping() {
        val indices = listOf(2, 5, 9)
        val cases = listOf(
            Triple(null, InteractiveTokens.Direction.FORWARD, 2),
            Triple(null, InteractiveTokens.Direction.BACKWARD, 9),
            Triple(2, InteractiveTokens.Direction.FORWARD, 5),
            Triple(9, InteractiveTokens.Direction.BACKWARD, 5),
            Triple(9, InteractiveTokens.Direction.FORWARD, 9),
            Triple(2, InteractiveTokens.Direction.BACKWARD, 2),
            Triple(6, InteractiveTokens.Direction.FORWARD, 9),
            Triple(6, InteractiveTokens.Direction.BACKWARD, 5),
            Triple(0, InteractiveTokens.Direction.FORWARD, 2),
            Triple(42, InteractiveTokens.Direction.BACKWARD, 9)
        )

        for ((current, direction, expected) in cases) {
            assertEquals(
                expected,
                InteractiveTokens.step(indices, current, direction),
                "current=$current direction=$direction"
            )
        }
    }

    @Test
    fun returnsNullWhenThereIsNothingToStepThrough() {
        assertNull(InteractiveTokens.step(emptyList(), null, InteractiveTokens.Direction.FORWARD))
        assertNull(InteractiveTokens.step(emptyList(), 3, InteractiveTokens.Direction.BACKWARD))
    }

    @Test
    fun rendersProseWithNoMarkdownAsWordsAndGaps() {
        val text = "Hello brave world"

        val segments = buildRenderSegments(wordTokens(text), text)

        assertEquals(
            listOf("word", "gap", "word", "gap", "word"),
            segments.map {
                when (it) {
                    is RenderSegment.Word -> "word"
                    is RenderSegment.Gap -> "gap"
                    is RenderSegment.Image -> "image"
                    is RenderSegment.Link -> "link"
                }
            }
        )
        assertEquals(listOf("Hello", "brave", "world"), wordTexts(segments))
    }

    @Test
    fun turnsAMarkdownImageIntoASingleImageSegment() {
        val text = "See ![Cat photo](https://ex.com/cat.png) here."

        val segments = buildRenderSegments(wordTokens(text), text)

        assertEquals(
            RenderSegment.Image(alt = "Cat photo", url = "https://ex.com/cat.png"),
            segments.filterIsInstance<RenderSegment.Image>().single()
        )
        val words = wordTexts(segments)
        assertTrue(words.contains("See"))
        assertTrue(words.contains("here"))
        assertFalse(words.contains("Cat"))
        assertFalse(words.contains("png"))
    }

    @Test
    fun turnsAMarkdownLinkIntoASingleLinkSegment() {
        val text = "Read [the blog](https://ex.com/post) now."

        val segments = buildRenderSegments(wordTokens(text), text)

        assertEquals(
            RenderSegment.Link(text = "the blog", url = "https://ex.com/post", sourceStart = text.indexOf("the blog")),
            segments.filterIsInstance<RenderSegment.Link>().single()
        )
        assertFalse(wordTexts(segments).contains("blog"))
    }

    @Test
    fun mapsByteOffsetsCorrectlyWhenMultibyteTextPrecedesASpan() {
        val text = "привет ![x](https://ex.com/a.png)"

        val segments = buildRenderSegments(wordTokens(text), text)

        assertEquals(
            RenderSegment.Image(alt = "x", url = "https://ex.com/a.png"),
            segments.filterIsInstance<RenderSegment.Image>().single()
        )
        assertTrue(wordTexts(segments).contains("привет"))
    }

    @Test
    fun leavesNonHttpImageReferencesAsRawProse() {
        val text = "![x](javascript:alert(1))"

        val segments = buildRenderSegments(wordTokens(text), text)

        assertTrue(segments.none { it is RenderSegment.Image })
        assertTrue(wordTexts(segments).contains("javascript"))
    }

    @Test
    fun supportsAnEmptyImageAlt() {
        val text = "![](https://ex.com/a.png)"

        val segments = buildRenderSegments(wordTokens(text), text)

        assertEquals(
            RenderSegment.Image(alt = "", url = "https://ex.com/a.png"),
            segments.filterIsInstance<RenderSegment.Image>().single()
        )
    }

    @Test
    fun preservesTheOriginalTokenIndexAfterASpan() {
        val text = "a ![x](https://e.com/p.png) b"
        val tokens = wordTokens(text)
        val lastToken = tokens.last()
        assertEquals("b", lastToken.text)

        val segments = buildRenderSegments(tokens, text)

        val segment = segments.filterIsInstance<RenderSegment.Word>().single { it.text == "b" }
        assertEquals(lastToken.index, segment.index)
    }

    @Test
    fun returnsAnEmptySegmentListForNoTokens() {
        assertEquals(emptyList(), buildRenderSegments(emptyList(), ""))
    }

    @Test
    fun detectsOnlyHttpMarkdownSpans() {
        val spans = findMarkdownSpans("[a](https://ex.com) [b](ftp://ex.com) [c](http://ex.com)")

        assertEquals(2, spans.size)
        assertEquals(0, spans[0].start)
        assertEquals("https://ex.com", spans[0].url)
        assertEquals(MarkdownSpanKind.LINK, spans[0].kind)
        assertEquals("http://ex.com", spans[1].url)
    }

    @Test
    fun reportsTheImageMarkerOfAMarkdownSpan() {
        val spans = findMarkdownSpans("![alt](https://ex.com/a.png)")

        assertEquals(1, spans.size)
        assertEquals(MarkdownSpanKind.IMAGE, spans.single().kind)
        assertEquals("alt", spans.single().text)
    }

    @Test
    fun acceptsOnlyHttpAndHttpsUrls() {
        assertTrue(isHttpUrl("https://ex.com"))
        assertTrue(isHttpUrl("HTTP://ex.com"))
        assertFalse(isHttpUrl("javascript:alert(1)"))
        assertFalse(isHttpUrl("/relative"))
    }

    private fun wordTexts(segments: List<RenderSegment>): List<String> =
        segments.filterIsInstance<RenderSegment.Word>().map { it.text }

    private fun phrase(
        startIndex: Int,
        endIndex: Int,
        type: String,
        text: String = "phrase",
        translation: String = "x"
    ): Phrase = Phrase(
        startIndex = startIndex,
        endIndex = endIndex,
        type = type,
        text = text,
        translation = translation
    )

    private fun vocabEntry(
        entryKey: String,
        kind: String,
        lemma: String,
        translation: String,
        cefr: String? = null,
        phraseType: String? = null,
        count: Int = 4
    ): VocabEntry = VocabEntry(
        entryKey = entryKey,
        kind = kind,
        lemma = lemma,
        targetLang = "ru",
        surfaceForms = emptyList(),
        count = count,
        firstSeen = "2026-01-01T00:00:00Z",
        lastSeen = "2026-01-01T00:00:00Z",
        latestTranslation = translation,
        latestCefrLevel = cefr,
        latestPhraseType = phraseType,
        latestContext = "",
        latestArticleId = "article",
        latestArticleTitle = "Article",
        latestSource = null,
        deletedAt = null,
        updatedAt = "2026-01-01T00:00:00Z"
    )

    private class StubVocab(
        private val wordResult: VocabEntry? = null,
        private val phraseResult: VocabPhraseMatch? = null
    ) : VocabLookup {
        override fun wordAt(token: Token): VocabEntry? = wordResult

        override fun phraseAt(tokens: List<Token>, tokenIndex: Int): VocabPhraseMatch? = phraseResult
    }
}
