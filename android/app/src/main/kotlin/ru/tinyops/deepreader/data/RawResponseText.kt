package ru.tinyops.deepreader.data

/** Provider output is stored up to this many UTF-8 bytes. */
private const val MAX_RAW_RESPONSE_BYTES = 64 * 1024
private const val UTF8_CONTINUATION_MASK = 0xC0
private const val UTF8_CONTINUATION_BYTE = 0x80

/**
 * Caps stored provider output at the raw response budget.
 *
 * The cut never splits a multi-byte character, so the stored text stays
 * readable in the raw response dialog.
 */
internal fun truncateRawResponse(raw: String): String {
    val bytes = raw.toByteArray(Charsets.UTF_8)
    if (bytes.size <= MAX_RAW_RESPONSE_BYTES) return raw
    var end = MAX_RAW_RESPONSE_BYTES
    while (end > 0 && (bytes[end].toInt() and UTF8_CONTINUATION_MASK) == UTF8_CONTINUATION_BYTE) end--
    return String(bytes, 0, end, Charsets.UTF_8)
}
