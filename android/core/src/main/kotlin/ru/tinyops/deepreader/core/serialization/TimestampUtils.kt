package ru.tinyops.deepreader.core.serialization

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * Parsing and ordering helpers for wire timestamps.
 *
 * The server emits Go RFC3339Nano values (for example
 * `2026-07-31T12:00:00.123456789Z`), while locally created records use
 * millisecond ISO strings. Both are valid RFC 3339 instants, so ordering must
 * compare parsed instants instead of raw text.
 */
object TimestampUtils {
    /** Parses an RFC 3339 instant, returning null for blank or malformed input. */
    fun parseOrNull(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(value).toInstant()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    /** Whether the value parses and is later than the Unix epoch. */
    fun isAfterEpoch(value: String?): Boolean {
        val instant = parseOrNull(value) ?: return false
        return instant.isAfter(Instant.EPOCH)
    }

    /**
     * Chooses the sync cursor.
     *
     * The server keeps `cursor` at the Go zero time until it starts emitting a
     * real one, so a zero or unparsable cursor falls back to `server_time`.
     */
    fun resolveSyncCursor(cursor: String?, serverTime: String?): String? {
        return if (isAfterEpoch(cursor)) cursor else serverTime
    }

    /**
     * Last-writer-wins comparison across timestamp formats.
     *
     * An unparsable candidate is never newer. A missing or unparsable reference
     * makes any parsable candidate newer.
     */
    fun isNewer(candidate: String?, reference: String?): Boolean {
        val candidateInstant = parseOrNull(candidate) ?: return false
        val referenceInstant = parseOrNull(reference) ?: return true
        return candidateInstant.isAfter(referenceInstant)
    }
}
