package ru.tinyops.deepreader.core.transcript

/**
 * Keeps spoken prose from being parsed as Markdown blocks.
 *
 * A sentence that happens to start with a heading or list marker must stay a
 * paragraph, so the marker is escaped when it would open a block at line start.
 */
internal object TranscriptMarkdown {
    private val BULLET_MARKERS = setOf('-', '*', '+')

    /** Escapes a block opening marker at the start of [text]. */
    fun escapeLeadingMarkers(text: String): String {
        val first = text.firstOrNull() ?: return text
        if (first == '#' || first == '>' || first == '`') return "\\$text"
        val listMarker = listMarkerIndex(text)
        if (listMarker != null) return text.substring(0, listMarker) + "\\" + text.substring(listMarker)
        if (isThematicBreak(text)) return "\\$text"
        return text
    }

    /** Whether [text] ends with sentence-ending punctuation. */
    fun endsSentence(text: String): Boolean {
        val last = text.trimEnd('"', '\'', ')', ']').lastOrNull() ?: return false
        return last == '.' || last == '?' || last == '!'
    }

    /** Index of a leading list marker character, or null when the line is not a list item. */
    private fun listMarkerIndex(text: String): Int? {
        val digits = text.takeWhile { it.isDigit() }
        if (digits.isNotEmpty()) {
            val index = digits.length
            val marker = text.getOrNull(index)
            val spaced = text.getOrNull(index + 1)?.isWhitespace() == true
            return if ((marker == '.' || marker == ')') && spaced) index else null
        }
        val marker = text.firstOrNull()
        val spaced = text.getOrNull(1)?.isWhitespace() == true
        return if (marker in BULLET_MARKERS && spaced) 0 else null
    }

    private fun isThematicBreak(text: String): Boolean {
        var marker = ' '
        var count = 0
        for (character in text) {
            if (character == ' ') continue
            if (character != '-' && character != '*' && character != '_') return false
            if (count == 0) marker = character
            if (character != marker) return false
            count++
        }
        return count >= 3
    }
}
