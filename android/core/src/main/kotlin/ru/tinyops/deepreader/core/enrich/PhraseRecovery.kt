package ru.tinyops.deepreader.core.enrich

import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.vocab.normalize

internal fun realignPhrase(phrase: Phrase, tokens: List<Token>): Phrase? {
    val wanted = normalize(phrase.text)
    val length = wanted.split(' ').size
    if (wanted.isBlank() || length !in 1..8) return null
    val first = (phrase.startIndex - 3).coerceAtLeast(0)
    val last = (phrase.endIndex + 3).coerceAtMost(tokens.size - length)
    val matches = (first..last).filter { start ->
        normalize((start until start + length).joinToString(" ") { tokens[it].text }) == wanted
    }
    if (matches.size != 1) return null
    return phrase.copy(startIndex = matches.single(), endIndex = matches.single() + length - 1)
}
