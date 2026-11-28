package ru.tinyops.deepreader.core.enrich

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NormalizeGuardTest {
    private val original = "The quick brown fox jumps over the lazy dog. " +
        "Pack my box with five dozen liquor jugs. " +
        "How vexingly quick daft zebras jump."

    @Test
    fun rendersTheDefaultPromptWithTheTargetLanguage() {
        val prompt = renderNormalizePrompt("", "ru")
        assertTrue(prompt.contains("ru"))
        assertFalse(prompt.contains("{{target_language}}"))
        assertTrue(prompt.contains("content-cleaning"))
    }

    @Test
    fun aCustomTemplateWinsAndIsRendered() {
        assertEquals(
            "Clean this for de learners.",
            renderNormalizePrompt("Clean this for {{target_language}} learners.", "de")
        )
    }

    @Test
    fun defaultsTheTargetLanguage() {
        assertTrue(renderNormalizePrompt("").contains("ru"))
    }

    @Test
    fun acceptsAReasonableCleanup() {
        val cleaned = "The quick brown fox jumps over the lazy dog. " +
            "Pack my box with five dozen liquor jugs."
        val result = applyNormalized(original, cleaned)
        assertTrue(result.accepted)
        assertEquals(cleaned, result.text)
    }

    @Test
    fun rejectsAnEmptyResultAndKeepsTheOriginal() {
        val result = applyNormalized(original, "   \n  ")
        assertFalse(result.accepted)
        assertEquals(original, result.text)
    }

    @Test
    fun rejectsOverDeletionBelowTheKeepRatio() {
        val result = applyNormalized(original, "The quick brown fox.")
        assertFalse(result.accepted)
        assertEquals(original, result.text)
    }

    @Test
    fun rejectsAPunctuationOnlyResult() {
        val result = applyNormalized(original, "--- *** ___")
        assertFalse(result.accepted)
        assertEquals(original, result.text)
    }

    @Test
    fun acceptsTheExactKeepRatioBoundary() {
        val tenWords = "one two three four five six seven eight nine ten"
        val result = applyNormalized(tenWords, "one two three four five")
        assertTrue(result.accepted)
        assertEquals("one two three four five", result.text)
    }

    @Test
    fun trimsAnAcceptedResult() {
        val result = applyNormalized(original, "  $original  ")
        assertTrue(result.accepted)
        assertEquals(original, result.text)
    }

    @Test
    fun acceptsAnyNonEmptyCleanedTextWhenTheOriginalIsEmpty() {
        val result = applyNormalized("", "anything")
        assertTrue(result.accepted)
        assertEquals("anything", result.text)
    }
}
