package ru.tinyops.deepreader.core.publish

import java.time.Duration
import java.time.Instant
import kotlin.math.max
import kotlin.math.round
import ru.tinyops.deepreader.core.serialization.TimestampUtils

/**
 * Helpers shared by the publish dialog, the public pages settings, and the
 * globe affordance in the library and reader.
 *
 * The wording of a link lifetime is defined once so both the dialog and the
 * library agree on what the user is about to hand out.
 */
object PublishUtils {
    /** Lower bound the server accepts for a non-zero link lifetime, in hours. */
    const val MIN_TTL_HOURS: Int = 1

    /** Upper bound the server accepts for a link lifetime, in hours (one year). */
    const val MAX_TTL_HOURS: Int = 8760

    private const val HOURS_PER_DAY = 24
    private const val DAYS_PER_WEEK = 7
    private const val DAYS_PER_MONTH = 30
    private const val DAYS_PER_YEAR = 365
    private const val MILLIS_PER_HOUR = 3_600_000.0

    /** Whether the server accepts this lifetime. Zero means no expiry. */
    fun isValidTtl(hours: Int): Boolean = hours == 0 || hours in MIN_TTL_HOURS..MAX_TTL_HOURS

    /** Formats a lifetime in hours as a short human phrase ("3 days", "12 hours"). */
    fun formatTtl(hours: Int): String {
        if (hours <= 0) return "never"
        if (hours < HOURS_PER_DAY) return plural(hours.toLong(), "hour")

        val days = round(hours / HOURS_PER_DAY.toDouble()).toLong()
        if (days < DAYS_PER_WEEK) return plural(days, "day")
        if (days < 31) return plural(round(days / DAYS_PER_WEEK.toDouble()).toLong(), "week")
        if (days < DAYS_PER_YEAR) return plural(round(days / DAYS_PER_MONTH.toDouble()).toLong(), "month")
        return plural(round(days / DAYS_PER_YEAR.toDouble()).toLong(), "year")
    }

    /**
     * Describes when a published link stops working, relative to [now].
     *
     * Returns null when the link never expires or the timestamp cannot be
     * parsed, and reports an elapsed deadline as expired rather than as a
     * negative duration.
     */
    fun formatExpiry(expiresAt: String?, now: Instant = Instant.now()): String? {
        if (expiresAt.isNullOrBlank()) return null
        val deadline = TimestampUtils.parseOrNull(expiresAt) ?: return null

        val hours = Duration.between(now, deadline).toMillis() / MILLIS_PER_HOUR
        if (hours <= 0.0) return "Expired"
        if (hours < 1.0) {
            val minutes = max(1L, round(hours * 60).toLong())
            if (minutes >= 60L) return "Expires in " + formatTtl(1)
            return "Expires in " + plural(minutes, "minute")
        }
        return "Expires in " + formatTtl(round(hours).toInt())
    }

    private fun plural(n: Long, unit: String): String = "$n $unit" + if (n == 1L) "" else "s"
}
