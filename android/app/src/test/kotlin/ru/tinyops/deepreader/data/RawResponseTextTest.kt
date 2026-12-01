package ru.tinyops.deepreader.data

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

private const val LIMIT_BYTES = 64 * 1024

class RawResponseTextTest {
    @Test
    fun keepsResponsesWithinTheByteBudget() {
        val raw = "a".repeat(LIMIT_BYTES)
        assertEquals(raw, truncateRawResponse(raw))
        assertEquals("", truncateRawResponse(""))
    }

    @Test
    fun cutsAsciiAtTheExactBudget() {
        val raw = "a".repeat(LIMIT_BYTES + 100)

        val truncated = truncateRawResponse(raw)

        assertEquals(LIMIT_BYTES, truncated.toByteArray(Charsets.UTF_8).size)
        assertEquals("a".repeat(LIMIT_BYTES), truncated)
    }

    @Test
    fun neverSplitsATwoByteCharacter() {
        val raw = "a".repeat(LIMIT_BYTES - 1) + "é" + "tail"

        val truncated = truncateRawResponse(raw)

        assertEquals("a".repeat(LIMIT_BYTES - 1), truncated)
    }

    @Test
    fun neverSplitsAFourByteCharacter() {
        val raw = "a".repeat(LIMIT_BYTES - 2) + "\uD83D\uDE80" + "tail"

        val truncated = truncateRawResponse(raw)

        assertEquals("a".repeat(LIMIT_BYTES - 2), truncated)
        assertTrue(truncated.toByteArray(Charsets.UTF_8).size < LIMIT_BYTES)
    }

    @Test
    fun keepsACharacterThatFitsEntirely() {
        val raw = "a".repeat(LIMIT_BYTES - 2) + "é" + "tail"

        val truncated = truncateRawResponse(raw)

        assertEquals("a".repeat(LIMIT_BYTES - 2) + "é", truncated)
        assertEquals(LIMIT_BYTES, truncated.toByteArray(Charsets.UTF_8).size)
    }
}
