package ru.tinyops.deepreader.core.enrich

import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults

/** Fraction of the original word count a cleaned text must retain. */
const val MIN_KEEP_RATIO = 0.5

/** Outcome of the fail-open normalization guard. */
data class NormalizeResult(
    /** The text to use: the cleaned body when accepted, otherwise the original. */
    val text: String,
    /** Whether [text] is the model-cleaned body rather than the original. */
    val accepted: Boolean
)

/**
 * Resolves the effective normalization system prompt: the custom template when
 * set, otherwise [PipelineDefaults.DEFAULT_NORMALIZE_PROMPT], with
 * `{{target_language}}` substituted.
 */
fun renderNormalizePrompt(customPrompt: String, targetLanguage: String = SettingsDefaults.TARGET_LANGUAGE): String {
    val template = customPrompt.ifEmpty { PipelineDefaults.DEFAULT_NORMALIZE_PROMPT }
    return template.replace("{{target_language}}", targetLanguage)
}

/**
 * Decides whether to accept the cleaned text. The guard is fail-open: an empty
 * result, or one that retains fewer than [MIN_KEEP_RATIO] of the original's
 * words, keeps the original so a bad pass can never destroy the article.
 */
fun applyNormalized(original: String, cleaned: String): NormalizeResult {
    val trimmed = cleaned.trim()
    if (trimmed.isEmpty()) return NormalizeResult(original, accepted = false)
    val originalWords = countContentWords(original)
    if (originalWords == 0) return NormalizeResult(trimmed, accepted = true)
    if (countContentWords(trimmed) < MIN_KEEP_RATIO * originalWords) {
        return NormalizeResult(original, accepted = false)
    }
    return NormalizeResult(trimmed, accepted = true)
}

/**
 * Counts whitespace-separated runs that contain at least one letter or digit.
 * Punctuation-only runs are not words.
 */
private fun countContentWords(text: String): Int {
    var count = 0
    var inWord = false
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        index += Character.charCount(codePoint)
        if (Character.isWhitespace(codePoint)) {
            inWord = false
        } else if (!inWord && (Character.isLetter(codePoint) || Character.isDigit(codePoint))) {
            inWord = true
            count++
        }
    }
    return count
}
