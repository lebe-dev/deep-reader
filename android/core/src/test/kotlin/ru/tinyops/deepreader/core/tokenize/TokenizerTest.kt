package ru.tinyops.deepreader.core.tokenize

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.Token

class TokenizerTest {
    @Test
    fun splitsPlainWordsAndDropsPunctuation() {
        assertTokens("Hello world", listOf("Hello", "world"))
        assertTokens("Hello, world! How are you?", listOf("Hello", "world", "How", "are", "you"))
        assertTokens("one   two\t\tthree", listOf("one", "two", "three"))
        assertTokens("Hello. World.", listOf("Hello", "World"))
        assertTokens("one: two; three", listOf("one", "two", "three"))
        assertTokens("word (annotation) end", listOf("word", "annotation", "end"))
        assertTokens("first\nsecond\nthird", listOf("first", "second", "third"))
    }

    @Test
    fun joinsAsciiContractions() {
        assertTokens("I don't know", listOf("I", "don't", "know"))
        assertTokens("it's fine", listOf("it's", "fine"))
        assertTokens("we're ready", listOf("we're", "ready"))
        assertTokens("I can't stop", listOf("I", "can't", "stop"))
        assertTokens("won't work", listOf("won't", "work"))
        assertTokens("he'll come", listOf("he'll", "come"))
        assertTokens("they've gone", listOf("they've", "gone"))
        assertTokens("I'm here", listOf("I'm", "here"))
        assertTokens("at 5 o'clock sharp", listOf("at", "5", "o'clock", "sharp"))
        assertTokens("rock'n'roll", listOf("rock'n'roll"))
    }

    @Test
    fun joinsTypographicApostrophes() {
        assertTokens("don\u2019t worry", listOf("don\u2019t", "worry"))
        assertTokens("it\u2019s okay", listOf("it\u2019s", "okay"))
        assertTokens("I don\u2019t know", listOf("I", "don\u2019t", "know"))
    }

    @Test
    fun stripsApostrophesAtTokenEdges() {
        assertTokens("'hello'", listOf("hello"))
        assertTokens("\u2019quoted\u2019", listOf("quoted"))
    }

    @Test
    fun joinsHyphenatedCompounds() {
        assertTokens("well-known fact", listOf("well-known", "fact"))
        assertTokens("state-of-the-art design", listOf("state-of-the-art", "design"))
        assertTokens("some- thing", listOf("some", "thing"))
        assertTokens("foo -bar", listOf("foo", "bar"))
        assertTokens("1-x", listOf("1-x"))
        assertTokens("x-1", listOf("x", "1"))
        assertTokens("1-2", listOf("1", "2"))
    }

    @Test
    fun joinsDecimalPoints() {
        assertTokens("pi is 3.14 approximately", listOf("pi", "is", "3.14", "approximately"))
        assertTokens("1.2.3", listOf("1.2.3"))
        assertTokens("a.b.c", listOf("a", "b", "c"))
        assertTokens("a.1", listOf("a", "1"))
        assertTokens("1.a", listOf("1", "a"))
        assertTokens("earned 1,000 dollars", listOf("earned", "1", "000", "dollars"))
    }

    @Test
    fun emitsNothingForEmptyOrPunctuationOnlyText() {
        assertTrue(Tokenizer.tokenize("").isEmpty())
        assertTrue(Tokenizer.tokenize("... --- !!!").isEmpty())
        assertTrue(Tokenizer.tokenize("   \n\t").isEmpty())
    }

    @Test
    fun keepsByteOffsetsForMultiByteText() {
        assertTokens("café résumé naïve", listOf("café", "résumé", "naïve"))
        val cyrillic = "Привет, мир! 世界 3.14 🚀 test"
        assertTokens(cyrillic, listOf("Привет", "мир", "世界", "3.14", "test"))
        assertEquals(
            listOf(0 to 12, 14 to 20, 22 to 28, 29 to 33, 39 to 43),
            Tokenizer.tokenize(cyrillic).map { it.start to it.end }
        )

        val emoji = "emoji 😀 word 🚀🚀 end"
        assertTokens(emoji, listOf("emoji", "word", "end"))
        assertEquals(
            listOf(0 to 5, 11 to 15, 25 to 28),
            Tokenizer.tokenize(emoji).map { it.start to it.end }
        )

        val mixed = "na\u00efve\u2014dash"
        assertTokens(mixed, listOf("na\u00efve", "dash"))
        assertEquals(listOf(0 to 6, 9 to 13), Tokenizer.tokenize(mixed).map { it.start to it.end })
    }

    @Test
    fun numbersIndicesInReadingOrder() {
        val tokens = Tokenizer.tokenize("The quick brown fox jumps over the lazy dog.")
        assertEquals(9, tokens.size)
        assertEquals((0 until 9).toList(), tokens.map { it.index })
        assertTokens(
            "The quick brown fox jumps over the lazy dog.",
            listOf("The", "quick", "brown", "fox", "jumps", "over", "the", "lazy", "dog")
        )
    }

    @Test
    fun roundTripsEveryOffsetThroughUtf8() {
        val texts = listOf(
            "It's a well-known fact that 3.14 ≈ π, and we're all o'clock fans.",
            "Привет, мир! 世界 3.14 🚀 test",
            "emoji 😀 word 🚀🚀 end",
            "a1 1a 3.14.15 1-2 x-1 1-x",
            "rock'n'roll -- dash --- triple"
        )
        for (text in texts) {
            val tokens = Tokenizer.tokenize(text)
            assertTrue(tokens.isNotEmpty(), text)
            assertOffsets(text, tokens)
        }
    }

    private fun assertTokens(text: String, expected: List<String>) {
        val tokens = Tokenizer.tokenize(text)
        assertEquals(expected, tokens.map { it.text }, text)
        assertOffsets(text, tokens)
    }

    private fun assertOffsets(text: String, tokens: List<Token>) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        tokens.forEachIndexed { index, token ->
            assertEquals(index, token.index, text)
            assertTrue(token.start <= token.end && token.end <= bytes.size, "$text: $token")
            assertEquals(
                token.text,
                String(bytes, token.start, token.end - token.start, Charsets.UTF_8),
                "$text: $token"
            )
        }
    }
}
