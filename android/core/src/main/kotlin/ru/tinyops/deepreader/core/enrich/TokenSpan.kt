package ru.tinyops.deepreader.core.enrich

/** An inclusive range of token indices. */
data class TokenSpan(val startIndex: Int, val endIndex: Int) {
    init {
        require(startIndex <= endIndex) { "span start $startIndex must not exceed end $endIndex" }
    }

    /** Number of tokens the span covers. */
    val length: Int get() = endIndex - startIndex + 1

    /** Whether the inclusive index falls inside the span. */
    operator fun contains(index: Int): Boolean = index in startIndex..endIndex
}
