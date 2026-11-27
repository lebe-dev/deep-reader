package ru.tinyops.deepreader.core.vocab

import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.lemmaOf

/**
 * Normalization keeps letters and numbers, collapses every other run of
 * characters into a single space, trims the edges, and lowercases.
 *
 * Case conversion and character classes follow the server implementation:
 * simple per-code-point lowercasing and the full Unicode letter and number
 * categories. The canonical form is what entry keys and stored surface forms
 * are built from.
 */
fun normalize(input: String): String {
    val out = StringBuilder(input.length)
    var pendingSpace = false
    var index = 0
    while (index < input.length) {
        val codePoint = input.codePointAt(index)
        index += Character.charCount(codePoint)
        val lower = Character.toLowerCase(codePoint)
        if (isWordCodePoint(lower)) {
            if (pendingSpace && out.isNotEmpty()) out.append(' ')
            out.appendCodePoint(lower)
            pendingSpace = false
        } else {
            pendingSpace = true
        }
    }
    return out.toString()
}

/** Whether the code point is a Unicode letter (L) or number (N). */
private fun isWordCodePoint(codePoint: Int): Boolean {
    if (Character.isLetter(codePoint)) return true
    return when (Character.getType(codePoint)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(),
        Character.LETTER_NUMBER.toInt(),
        Character.OTHER_NUMBER.toInt()
        -> true
        else -> false
    }
}

/** Builds the aggregate key `kind:targetLang:normalize(base)`. */
fun buildEntryKey(kind: String, targetLang: String, base: String): String = "$kind:$targetLang:${normalize(base)}"

/** Entry key for a single tapped token, folding every inflection onto its lemma. */
fun wordEntryKey(targetLang: String, token: Token): String = buildEntryKey(LookupKind.WORD, targetLang, lemmaOf(token))

/**
 * Entry key for the inclusive token range, built from the space-joined lemmas
 * it covers. Returns an empty string for an out-of-range or inverted span.
 */
fun phraseEntryKey(targetLang: String, tokens: List<Token>, start: Int, end: Int): String {
    if (start < 0 || end < start || end >= tokens.size) return ""
    val base = (start..end).joinToString(" ") { lemmaOf(tokens[it]) }
    return buildEntryKey(LookupKind.PHRASE, targetLang, base)
}
