package ru.tinyops.deepreader.core.publish

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.PublishLimits

class PublishUtilsTest {
    @Test
    fun reportsZeroOrNegativeLifetimeAsNever() {
        assertEquals("never", PublishUtils.formatTtl(0))
        assertEquals("never", PublishUtils.formatTtl(-5))
    }

    @Test
    fun keepsSubDayLifetimesInHours() {
        assertEquals("1 hour", PublishUtils.formatTtl(1))
        assertEquals("12 hours", PublishUtils.formatTtl(12))
        assertEquals("23 hours", PublishUtils.formatTtl(23))
    }

    @Test
    fun scalesTheUnitWithTheLifetime() {
        assertEquals("1 day", PublishUtils.formatTtl(24))
        assertEquals("3 days", PublishUtils.formatTtl(72))
        assertEquals("2 weeks", PublishUtils.formatTtl(24 * 14))
        assertEquals("2 months", PublishUtils.formatTtl(24 * 60))
        assertEquals("1 year", PublishUtils.formatTtl(8760))
    }

    @Test
    fun roundsDayLifetimesLikeTheDialog() {
        assertEquals("2 days", PublishUtils.formatTtl(36))
        assertEquals("2 days", PublishUtils.formatTtl(48))
        assertEquals("1 day", PublishUtils.formatTtl(35))
    }

    @Test
    fun acceptsZeroOrTheServerBounds() {
        assertTrue(PublishUtils.isValidTtl(0))
        assertTrue(PublishUtils.isValidTtl(1))
        assertTrue(PublishUtils.isValidTtl(72))
        assertTrue(PublishUtils.isValidTtl(8760))
        assertFalse(PublishUtils.isValidTtl(-1))
        assertFalse(PublishUtils.isValidTtl(8761))
    }

    @Test
    fun ttlBoundsMatchTheWireContract() {
        assertEquals(PublishLimits.MIN_TTL_HOURS, PublishUtils.MIN_TTL_HOURS)
        assertEquals(PublishLimits.MAX_TTL_HOURS, PublishUtils.MAX_TTL_HOURS)
    }

    @Test
    fun returnsNullWhenTheLinkNeverExpires() {
        val now = Instant.parse("2026-07-31T12:00:00Z")

        assertNull(PublishUtils.formatExpiry(null, now))
        assertNull(PublishUtils.formatExpiry("", now))
        assertNull(PublishUtils.formatExpiry("   ", now))
    }

    @Test
    fun returnsNullForAnUnparseableDeadline() {
        val now = Instant.parse("2026-07-31T12:00:00Z")

        assertNull(PublishUtils.formatExpiry("not a date", now))
    }

    @Test
    fun countsDownInTheLargestSensibleUnit() {
        val now = Instant.parse("2026-07-31T12:00:00Z")

        assertEquals("Expires in 3 days", PublishUtils.formatExpiry("2026-08-03T12:00:00Z", now))
        assertEquals("Expires in 6 hours", PublishUtils.formatExpiry("2026-07-31T18:00:00Z", now))
        assertEquals("Expires in 30 minutes", PublishUtils.formatExpiry("2026-07-31T12:30:00Z", now))
    }

    @Test
    fun reportsAnElapsedDeadlineAsExpired() {
        val now = Instant.parse("2026-07-31T12:00:00Z")

        assertEquals("Expired", PublishUtils.formatExpiry("2026-07-31T11:00:00Z", now))
        assertEquals("Expired", PublishUtils.formatExpiry("2026-07-31T12:00:00Z", now))
    }

    @Test
    fun neverShowsZeroMinutes() {
        val now = Instant.parse("2026-07-31T12:00:00Z")

        assertEquals("Expires in 1 minute", PublishUtils.formatExpiry("2026-07-31T12:00:10Z", now))
    }

    @Test
    fun acceptsNanosecondTimestamps() {
        val now = Instant.parse("2026-07-31T12:00:00Z")

        assertEquals(
            "Expires in 1 hour",
            PublishUtils.formatExpiry("2026-07-31T13:00:00.123456789Z", now)
        )
    }

    @Test
    fun formatsTheMaximumLifetimeAsOneYear() {
        val now = Instant.parse("2026-07-31T12:00:00Z")

        assertEquals(
            "Expires in 1 year",
            PublishUtils.formatExpiry(now.plusSeconds(PublishUtils.MAX_TTL_HOURS * 3600L).toString(), now)
        )
    }

    @Test
    fun promotesSixtyRoundedMinutesToOneHour() {
        val now = Instant.parse("2026-07-31T12:00:00Z")
        assertEquals("Expires in 1 hour", PublishUtils.formatExpiry("2026-07-31T12:59:45Z", now))
    }
}
