package ru.tinyops.deepreader.core.lemma

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.lemmaOf

class EnglishLemmatizerTest {
    @Test
    fun loadsTheBundledDictionary() {
        assertEquals(67_041, EnglishLemmatizer.size)
    }

    @Test
    fun mapsRegularInflectionsToTheirBaseForm() {
        val cases = mapOf(
            "cars" to "car",
            "boxes" to "box",
            "cities" to "city",
            "walked" to "walk",
            "walking" to "walk",
            "bigger" to "big",
            "studies" to "study",
            "leaves" to "leaf",
            "data" to "datum",
            "analyses" to "analyse",
            "indices" to "index",
            "resilient" to "resilient",
            "ubiquitous" to "ubiquitous"
        )
        assertLemmas(cases)
    }

    @Test
    fun mapsIrregularFormsToTheirBaseForm() {
        val cases = mapOf(
            "ran" to "run",
            "went" to "go",
            "gone" to "go",
            "children" to "child",
            "mice" to "mouse",
            "geese" to "goose",
            "teeth" to "tooth",
            "oxen" to "ox",
            "criteria" to "criterion",
            "phenomena" to "phenomenon",
            "better" to "good",
            "was" to "be",
            "were" to "be",
            "is" to "be",
            "are" to "be",
            "has" to "have",
            "does" to "do",
            "made" to "make",
            "saw" to "see",
            "thought" to "think",
            "bought" to "buy"
        )
        assertLemmas(cases)
    }

    @Test
    fun lowercasesInputAndPassesUnknownFormsThrough() {
        assertEquals("run", EnglishLemmatizer.lemma("Running"))
        assertEquals("the", EnglishLemmatizer.lemma("The"))
        assertEquals("i", EnglishLemmatizer.lemma("I"))

        val unknown = listOf("Kubernetes", "zzzqqx", "3.14", "well-known", "don't", "it's", "", "café", "naïve")
        for (word in unknown) {
            val expected = word.lowercase()
            assertEquals(expected, EnglishLemmatizer.lemma(word), word)
        }
    }

    @Test
    fun annotateFillsLemmasAndOmitsTheOnesEqualToLoweredText() {
        val tokens = listOf(
            Token(index = 0, text = "The", start = 0, end = 3),
            Token(index = 1, text = "children", start = 4, end = 12),
            Token(index = 2, text = "ran", start = 13, end = 16),
            Token(index = 3, text = "home", start = 17, end = 21)
        )

        val annotated = EnglishLemmatizer.annotate(tokens)

        assertEquals(4, annotated.size)
        assertNull(annotated[0].lemma)
        assertEquals("child", annotated[1].lemma)
        assertEquals("run", annotated[2].lemma)
        assertNull(annotated[3].lemma)
        assertEquals("child", lemmaOf(annotated[1]))
    }

    @Test
    fun annotatePreservesIndicesTextAndOffsets() {
        val tokens = listOf(
            Token(index = 0, text = "Mice", start = 0, end = 4),
            Token(index = 1, text = "were", start = 5, end = 9)
        )

        val annotated = EnglishLemmatizer.annotate(tokens)

        assertEquals(tokens.size, annotated.size)
        for ((original, result) in tokens.zip(annotated)) {
            assertEquals(original.index, result.index)
            assertEquals(original.text, result.text)
            assertEquals(original.start, result.start)
            assertEquals(original.end, result.end)
        }
        assertEquals("mouse", annotated[0].lemma)
        assertEquals("be", annotated[1].lemma)
    }

    @Test
    fun annotateIsIdempotentAndHandlesEmptyInput() {
        assertTrue(EnglishLemmatizer.annotate(emptyList()).isEmpty())

        val once = EnglishLemmatizer.annotate(listOf(Token(index = 0, text = "children", start = 0, end = 8)))
        val twice = EnglishLemmatizer.annotate(once)
        assertEquals(once, twice)
        assertEquals("child", twice.single().lemma)
    }

    @Test
    fun lemmaIsConcurrencySafe() {
        val failures = AtomicInteger()
        val pool = Executors.newFixedThreadPool(16)
        try {
            val tasks = (0 until 16).map {
                Runnable {
                    repeat(500) {
                        if (EnglishLemmatizer.lemma("children") != "child") failures.incrementAndGet()
                    }
                }
            }
            val futures = tasks.map { pool.submit(it) }
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(0, failures.get())
    }

    private fun assertLemmas(cases: Map<String, String>) {
        for ((word, expected) in cases) {
            assertEquals(expected, EnglishLemmatizer.lemma(word), word)
        }
    }
}
