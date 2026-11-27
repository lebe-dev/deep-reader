package ru.tinyops.deepreader.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.Token

class Utf8OffsetMapperTest {
    @Test
    fun mapsAsciiOneToOne() {
        val text = "abc"

        val map = Utf8OffsetMapper.buildByteToCharIndexMap(text)

        assertEquals(4, map.size)
        assertEquals(listOf(0, 1, 2, 3), map.toList())
    }

    @Test
    fun mapsTwoByteAccentedLetters() {
        // "café": the é occupies bytes 3-4 but characters 3-3.
        val map = Utf8OffsetMapper.buildByteToCharIndexMap("café")

        assertEquals(6, map.size)
        assertEquals(listOf(0, 1, 2, 3, 3, 4), map.toList())
    }

    @Test
    fun mapsThreeByteCjkCharacters() {
        val map = Utf8OffsetMapper.buildByteToCharIndexMap("日本")

        assertEquals(7, map.size)
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 2), map.toList())
    }

    @Test
    fun mapsFourByteEmojiToTheirSurrogatePairStart() {
        // The emoji is 4 bytes but two UTF-16 characters (a surrogate pair).
        val map = Utf8OffsetMapper.buildByteToCharIndexMap("a\uD83D\uDE00b")

        assertEquals(7, map.size)
        assertEquals(listOf(0, 1, 1, 1, 1, 3, 4), map.toList())
    }

    @Test
    fun mapsCyrillicAndEmojiOffsetsToTheRightCharacters() {
        val text = "Привет \uD83D\uDE00 мир"
        val map = Utf8OffsetMapper.buildByteToCharIndexMap(text)

        assertEquals(text.toByteArray(Charsets.UTF_8).size + 1, map.size)
        assertEquals(text.length, map.last())
        assertEquals(0, Utf8OffsetMapper.charIndex(map, 0))

        var byte = 0
        var charIndex = 0
        while (charIndex < text.length) {
            val codePoint = text.codePointAt(charIndex)
            assertEquals(charIndex, Utf8OffsetMapper.charIndex(map, byte))
            val codePointBytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size
            for (offset in 1 until codePointBytes) {
                assertEquals(charIndex, Utf8OffsetMapper.charIndex(map, byte + offset))
            }
            byte += codePointBytes
            charIndex += Character.charCount(codePoint)
        }
        assertEquals(text.length, Utf8OffsetMapper.charIndex(map, byte))
    }

    @Test
    fun countsAnUnpairedSurrogateAsOneByteLikeThePlatformEncoder() {
        val text = "a\uD800b"

        val map = Utf8OffsetMapper.buildByteToCharIndexMap(text)

        assertEquals(text.toByteArray(Charsets.UTF_8).size + 1, map.size)
        assertEquals(listOf(0, 1, 2, 3), map.toList())
    }

    @Test
    fun clampsByteOffsetsOutsideTheMap() {
        val map = Utf8OffsetMapper.buildByteToCharIndexMap("abc")

        assertEquals(0, Utf8OffsetMapper.charIndex(map, -5))
        assertEquals(3, Utf8OffsetMapper.charIndex(map, 99))
        assertEquals(3, Utf8OffsetMapper.charIndex(map, 3))
    }

    @Test
    fun reconstructsATokenRangePreservingSpacing() {
        val text = "the quick brown fox"

        assertEquals("quick brown", Utf8OffsetMapper.sliceText(spaceTokens(text), 1, 2, text))
    }

    @Test
    fun slicesByByteOffsetsAfterMultibyteText() {
        val text = "café naïve word"
        val tokens = spaceTokens(text)

        assertEquals("word", Utf8OffsetMapper.sliceText(tokens, 2, 2, text))
        assertEquals("café naïve word", Utf8OffsetMapper.sliceText(tokens, 0, 2, text))
    }

    @Test
    fun slicesCyrillicText() {
        val text = "Привет мир"
        val tokens = spaceTokens(text)

        assertEquals("Привет", Utf8OffsetMapper.sliceText(tokens, 0, 0, text))
        assertEquals("мир", Utf8OffsetMapper.sliceText(tokens, 1, 1, text))
    }

    @Test
    fun keepsSurrogatePairsIntactWhenSlicing() {
        val text = "hi \uD83D\uDE00 there"
        val tokens = spaceTokens(text)

        assertEquals("hi \uD83D\uDE00 there", Utf8OffsetMapper.sliceText(tokens, 0, 2, text))
        assertEquals("\uD83D\uDE00", Utf8OffsetMapper.sliceText(tokens, 1, 1, text))
    }

    @Test
    fun returnsEmptyStringForOutOfRangeIndicesOrEmptyTokens() {
        val text = "one two"
        val tokens = spaceTokens(text)

        assertEquals("", Utf8OffsetMapper.sliceText(tokens, 0, 9, text))
        assertEquals("", Utf8OffsetMapper.sliceText(tokens, 9, 9, text))
        assertEquals("", Utf8OffsetMapper.sliceText(tokens, 1, 0, text))
        assertEquals("", Utf8OffsetMapper.sliceText(emptyList(), 0, 0, text))
    }

    @Test
    fun clampsTokenOffsetsThatExceedTheText() {
        val text = "short"
        val tokens = listOf(Token(0, "short", 0, 999))

        assertEquals("short", Utf8OffsetMapper.sliceText(tokens, 0, 0, text))
        assertTrue(Utf8OffsetMapper.sliceText(tokens, 0, 0, "").isEmpty())
    }

    @Test
    fun mapsAnEmptyTextToASingleZeroEntry() {
        val map = Utf8OffsetMapper.buildByteToCharIndexMap("")

        assertEquals(1, map.size)
        assertEquals(0, map[0])
    }
}
