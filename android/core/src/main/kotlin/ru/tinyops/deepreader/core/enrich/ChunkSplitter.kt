package ru.tinyops.deepreader.core.enrich

import ru.tinyops.deepreader.core.model.Token

/**
 * Splits the article's token range into contiguous, non-overlapping spans of
 * roughly [maxTokens] tokens, snapping every boundary to the end of a sentence
 * so no sentence is split across two chunks.
 *
 * Boundary detection reads the byte gap between consecutive tokens: the
 * tokenizer drops pure punctuation but keeps exact UTF-8 byte offsets, so a
 * sentence terminator in the gap means the preceding token ends a sentence.
 * A stretch without sentence punctuation is force-closed at 1.5x [maxTokens].
 * The returned spans cover every token exactly once and in order.
 */
fun chunkSpans(text: String, tokens: List<Token>, maxTokens: Int): List<TokenSpan> {
    if (tokens.isEmpty()) return emptyList()
    val limit = maxTokens.coerceAtLeast(1)
    val hardCap = limit + limit / 2
    val bytes = text.toByteArray(Charsets.UTF_8)

    val spans = mutableListOf<TokenSpan>()
    var start = 0
    while (start < tokens.size) {
        var end = start
        while (!shouldCloseChunk(bytes, tokens, start, end, limit, hardCap)) end++
        spans.add(TokenSpan(start, end))
        start = end + 1
    }
    return spans
}

/**
 * Widens each span to the enclosing sentence boundaries and coalesces the
 * result into ascending, non-overlapping spans.
 *
 * The incremental pass starts from gaps that may begin or end mid-sentence;
 * expanding them guarantees the model is asked for complete sentences only.
 */
fun expandSpansToSentences(text: String, tokens: List<Token>, spans: List<TokenSpan>): List<TokenSpan> {
    if (tokens.isEmpty() || spans.isEmpty() || text.isEmpty()) return spans
    val bytes = text.toByteArray(Charsets.UTF_8)
    val expanded = spans.map { span ->
        var start = span.startIndex
        while (start > 0 && !isSentenceEnd(bytes, tokens, start - 1)) start--
        var end = span.endIndex
        while (end < tokens.size - 1 && !isSentenceEnd(bytes, tokens, end)) end++
        TokenSpan(start, end)
    }
    return coalesceSpans(expanded)
}

/**
 * Sorts spans ascending by start and merges every overlapping or adjacent pair
 * into a minimal set of non-overlapping spans.
 */
fun coalesceSpans(spans: List<TokenSpan>): List<TokenSpan> {
    if (spans.size <= 1) return spans
    val sorted = spans.sortedBy { it.startIndex }
    val out = mutableListOf(sorted.first())
    for (span in sorted.drop(1)) {
        val last = out.last()
        if (span.startIndex <= last.endIndex + 1) {
            if (span.endIndex > last.endIndex) out[out.lastIndex] = TokenSpan(last.startIndex, span.endIndex)
            continue
        }
        out.add(span)
    }
    return out
}

private fun shouldCloseChunk(
    bytes: ByteArray,
    tokens: List<Token>,
    start: Int,
    end: Int,
    limit: Int,
    hardCap: Int
): Boolean {
    if (end == tokens.size - 1) return true
    if (end - start + 1 >= hardCap) return true
    return end - start + 1 >= limit && isSentenceEnd(bytes, tokens, end)
}

private fun isSentenceEnd(bytes: ByteArray, tokens: List<Token>, index: Int): Boolean {
    if (index >= tokens.size - 1) return true
    val from = tokens[index].end.coerceIn(0, bytes.size)
    val to = tokens[index + 1].start.coerceIn(from, bytes.size)
    for (position in from until to) {
        when (bytes[position].toInt().toChar()) {
            '.', '!', '?' -> return true
        }
    }
    return false
}
