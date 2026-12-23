package ru.tinyops.deepreader.core.markdown

/** Thresholds for flagging degraded Markdown conversions. */
const val MAX_LINK_DENSITY = 0.55
const val MIN_PROSE_SENTENCES = 2
const val MAX_AVG_WORDS_PER_SENTENCE = 60.0
const val MIN_WORDS_FOR_SENTENCE_CHECK = 40
const val GLUED_LINK_THRESHOLD = 4
const val MAX_WORDS_FOR_GLUED_LINKS = 1000
const val MIN_SENTENCES_FOR_GLUED = 4
const val MIN_WORDS_FOR_TRUNCATION_CHECK = 20
const val MAX_TRAILING_FOOTER_WORDS = 6
const val FALLBACK_HEALTHY_MIN_WORD_RATIO = 0.9
const val FALLBACK_MIN_WORD_RATIO = 1.5

private val QUALITY_IMAGE_REGEX = Regex("""!\[[^\]]*\]\([^)]*\)""")
private val QUALITY_LINK_REGEX = Regex("""\[([^\]]*)\](?:\([^)]*\)|\[[^\]]*\])""")
private val SENTENCE_ENDING_CHARS = setOf(
    '.', '!', '?', '"', '\'', ')', ']', '>',
    '\u2026', '\u201D', '\u2019', '\u00BB', '\u203A',
    '\u300D', '\u300F', '\u3011', '\uFF09'
)

/** Quality metrics computed for an extracted article. */
data class ExtractionQuality(
    val wordCount: Int,
    val sentenceCount: Int,
    val linkCount: Int,
    val linkDensity: Double,
    val gluedLinkCount: Int,
    val trailingTruncated: Boolean,
    val reason: String
) {
    val isSuspect: Boolean get() = reason.isNotEmpty()
}

/**
 * Evaluates extracted Markdown and plain text for common conversion failures
 * such as navigation dumps, glued link lists, and truncated endings.
 */
fun evaluateExtractionQuality(markdown: String, plainText: String): ExtractionQuality {
    val wordCount = countWords(plainText)
    val sentenceCount = countSentences(plainText)
    val totalChars = countNonSpaceChars(plainText)
    val links = inspectLinks(markdown)
    val linkDensity = if (totalChars > 0) {
        (links.labelChars.toDouble() / totalChars).coerceIn(0.0, 1.0)
    } else {
        0.0
    }
    val trailingTruncated = wordCount >= MIN_WORDS_FOR_TRUNCATION_CHECK && isTrailingTruncated(plainText)
    val reason = suspectReason(wordCount, sentenceCount, linkDensity, links.gluedCount, trailingTruncated)

    return ExtractionQuality(
        wordCount = wordCount,
        sentenceCount = sentenceCount,
        linkCount = links.count,
        linkDensity = linkDensity,
        gluedLinkCount = links.gluedCount,
        trailingTruncated = trailingTruncated,
        reason = reason
    )
}

/** Whether a fallback extraction should replace a suspect primary extraction. */
fun shouldChooseFallback(primary: ExtractionQuality, fallback: ExtractionQuality): Boolean {
    if (fallback.wordCount <= 0) return false
    if (!fallback.isSuspect && primary.isSuspect &&
        fallback.wordCount.toDouble() >= FALLBACK_HEALTHY_MIN_WORD_RATIO * primary.wordCount
    ) {
        return true
    }
    return fallback.wordCount.toDouble() >= FALLBACK_MIN_WORD_RATIO * primary.wordCount
}

private fun suspectReason(
    wordCount: Int,
    sentenceCount: Int,
    linkDensity: Double,
    gluedLinkCount: Int,
    trailingTruncated: Boolean
): String = when {
    linkDensity > MAX_LINK_DENSITY && (
        sentenceCount < MIN_PROSE_SENTENCES ||
            (wordCount > 0 && wordCount.toDouble() / maxOf(sentenceCount, 1) > MAX_AVG_WORDS_PER_SENTENCE)
        ) -> "high_link_density"

    wordCount >= MIN_WORDS_FOR_SENTENCE_CHECK && (
        sentenceCount == 0 || wordCount.toDouble() / sentenceCount > MAX_AVG_WORDS_PER_SENTENCE
        ) -> "low_sentence_density"

    gluedLinkCount >= GLUED_LINK_THRESHOLD &&
        (wordCount < MAX_WORDS_FOR_GLUED_LINKS || sentenceCount < MIN_SENTENCES_FOR_GLUED) -> "glued_links"

    trailingTruncated -> "truncated_ending"

    else -> ""
}

private fun countWords(text: String): Int {
    var count = 0
    var inWord = false
    var hasAlphaNum = false
    for (ch in text) {
        if (ch.isWhitespace()) {
            if (inWord && hasAlphaNum) count++
            inWord = false
            hasAlphaNum = false
        } else {
            inWord = true
            if (ch.isLetterOrDigit()) hasAlphaNum = true
        }
    }
    if (inWord && hasAlphaNum) count++
    return count
}

private fun countSentences(text: String): Int {
    var count = 0
    for (index in text.indices) {
        val ch = text[index]
        if (ch == '.' || ch == '!' || ch == '?') {
            if (index == text.lastIndex || text[index + 1].isWhitespace()) {
                count++
            }
        }
    }
    return count
}

private fun countNonSpaceChars(text: String): Int {
    var count = 0
    for (ch in text) {
        if (!ch.isWhitespace()) count++
    }
    return count
}

private data class LinkStats(val count: Int, val labelChars: Int, val gluedCount: Int)

private fun inspectLinks(markdown: String): LinkStats {
    if (markdown.isEmpty()) return LinkStats(0, 0, 0)
    val normalized = stripFrontmatter(markdown.replace("\r\n", "\n"))
    val cleaned = QUALITY_IMAGE_REGEX.replace(unescapeMarkdown(normalized), "")
    var count = 0
    var labelChars = 0
    var gluedCount = 0
    var prevEnd = -1
    var prevNonEmpty = false
    for (match in QUALITY_LINK_REGEX.findAll(cleaned)) {
        if (match.range.first != prevEnd) {
            prevNonEmpty = false
        }
        val label = match.groupValues[1]
        if (label.isNotBlank()) {
            if (prevNonEmpty && match.range.first == prevEnd) {
                gluedCount++
            }
            labelChars += countNonSpaceChars(cleanInline(label))
            prevNonEmpty = true
        }
        count++
        prevEnd = match.range.last + 1
    }
    return LinkStats(count, labelChars, gluedCount)
}

private fun isTrailingTruncated(text: String): Boolean {
    val lines = text.split('\n')
    val lastIdx = lines.indexOfLast { it.isNotBlank() }
    if (lastIdx < 0) return false

    val lastLine = lines[lastIdx].trim()
    if (endsWithSentenceChar(lastLine)) return false

    // Ignore a short trailing line (e.g. a footer label) when the preceding
    // non-empty line ends cleanly as a sentence.
    val prevLine = lines.subList(0, lastIdx).lastOrNull { it.isNotBlank() }?.trim()
    val isFooterAfterSentence = countWords(lastLine) <= MAX_TRAILING_FOOTER_WORDS &&
        prevLine != null && endsWithSentenceChar(prevLine)
    return !isFooterAfterSentence
}

private fun endsWithSentenceChar(line: String): Boolean = line.isNotEmpty() && line.last() in SENTENCE_ENDING_CHARS
