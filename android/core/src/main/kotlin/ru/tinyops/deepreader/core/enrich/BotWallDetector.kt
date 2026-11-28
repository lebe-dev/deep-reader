package ru.tinyops.deepreader.core.enrich

import ru.tinyops.deepreader.core.pipeline.PipelineDefaults

/** Upper bound on the body word count for content to count as a bot-wall page. */
const val BOT_WALL_MAX_WORDS = 120

/**
 * Splits the newline-separated signature list into the trimmed, lowercased,
 * non-empty substrings used for matching.
 */
fun parseBotWallSignatures(raw: String): List<String> = raw.split('\n')
    .map { it.trim().lowercase() }
    .filter { it.isNotEmpty() }

/**
 * Resolves the signature list to match against: the user's override when it
 * yields at least one signature, otherwise the built-in defaults.
 */
fun botWallSignaturesOrDefault(raw: String): List<String> =
    parseBotWallSignatures(raw).ifEmpty { PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES }

/**
 * Returns the matched signature when the extracted content looks like a
 * bot-verification or captcha interstitial, or an empty string for real content.
 *
 * A challenge page is a handful of words, so a body longer than
 * [BOT_WALL_MAX_WORDS] words is never treated as one even when it mentions a
 * signature: a long article discussing captchas is still an article. Signatures
 * are expected lowercased, as produced by [parseBotWallSignatures].
 */
fun detectBotWall(title: String, text: String, signatures: List<String>): String {
    if (text.split(WHITESPACE).count { it.isNotEmpty() } > BOT_WALL_MAX_WORDS) return ""
    val haystack = "$title\n$text".lowercase()
    return signatures.firstOrNull { it.isNotEmpty() && haystack.contains(it) } ?: ""
}

private val WHITESPACE = Regex("\\s+")
