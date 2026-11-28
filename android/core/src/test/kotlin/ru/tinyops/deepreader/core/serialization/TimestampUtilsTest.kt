package ru.tinyops.deepreader.core.serialization

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimestampUtilsTest {
    @Test
    fun parsesGoNanosecondTimestamps() {
        assertEquals(
            Instant.parse("2026-07-31T12:00:00.123456789Z"),
            TimestampUtils.parseOrNull("2026-07-31T12:00:00.123456789Z")
        )
        assertEquals(
            Instant.parse("2026-07-31T12:00:00Z"),
            TimestampUtils.parseOrNull("2026-07-31T12:00:00Z")
        )
    }

    @Test
    fun parsesJavaScriptMillisecondTimestamps() {
        assertEquals(
            Instant.parse("2026-07-31T12:00:00.123Z"),
            TimestampUtils.parseOrNull("2026-07-31T12:00:00.123Z")
        )
    }

    @Test
    fun parsesOffsetTimestamps() {
        assertEquals(
            Instant.parse("2026-07-31T12:00:00Z"),
            TimestampUtils.parseOrNull("2026-07-31T15:00:00+03:00")
        )
    }

    @Test
    fun rejectsNonInstantInput() {
        assertNull(TimestampUtils.parseOrNull(null))
        assertNull(TimestampUtils.parseOrNull(""))
        assertNull(TimestampUtils.parseOrNull("   "))
        assertNull(TimestampUtils.parseOrNull("2026-07-31"))
        assertNull(TimestampUtils.parseOrNull("2026-07-31 12:00:00Z"))
        assertNull(TimestampUtils.parseOrNull("not a date"))
    }

    @Test
    fun treatsPreEpochAndUnparsableValuesAsBeforeEpoch() {
        assertFalse(TimestampUtils.isAfterEpoch("0001-01-01T00:00:00Z"))
        assertFalse(TimestampUtils.isAfterEpoch("1970-01-01T00:00:00Z"))
        assertFalse(TimestampUtils.isAfterEpoch("garbage"))
        assertFalse(TimestampUtils.isAfterEpoch(null))
        assertTrue(TimestampUtils.isAfterEpoch("1970-01-01T00:00:00.000000001Z"))
    }

    @Test
    fun keepsARealCursor() {
        assertEquals(
            "2026-07-31T12:00:00.123456789Z",
            TimestampUtils.resolveSyncCursor(
                "2026-07-31T12:00:00.123456789Z",
                "2026-07-31T12:00:01Z"
            )
        )
    }

    @Test
    fun fallsBackToServerTimeForTheGoZeroCursor() {
        assertEquals(
            "2026-07-31T12:00:00Z",
            TimestampUtils.resolveSyncCursor("0001-01-01T00:00:00Z", "2026-07-31T12:00:00Z")
        )
    }

    @Test
    fun fallsBackToServerTimeForBlankOrMalformedCursor() {
        assertEquals("2026-07-31T12:00:00Z", TimestampUtils.resolveSyncCursor(null, "2026-07-31T12:00:00Z"))
        assertEquals("2026-07-31T12:00:00Z", TimestampUtils.resolveSyncCursor("", "2026-07-31T12:00:00Z"))
        assertEquals("2026-07-31T12:00:00Z", TimestampUtils.resolveSyncCursor("  ", "2026-07-31T12:00:00Z"))
        assertEquals("2026-07-31T12:00:00Z", TimestampUtils.resolveSyncCursor("bad", "2026-07-31T12:00:00Z"))
    }

    @Test
    fun returnsNullWhenNeitherCursorNorServerTimeIsUsable() {
        assertNull(TimestampUtils.resolveSyncCursor(null, null))
        assertNull(TimestampUtils.resolveSyncCursor("0001-01-01T00:00:00Z", null))
    }

    @Test
    fun comparesNanosecondsAgainstMilliseconds() {
        assertTrue(
            TimestampUtils.isNewer(
                "2026-07-31T12:00:00.123456789Z",
                "2026-07-31T12:00:00.123Z"
            )
        )
        assertFalse(
            TimestampUtils.isNewer(
                "2026-07-31T12:00:00.123Z",
                "2026-07-31T12:00:00.123456789Z"
            )
        )
    }

    @Test
    fun comparesFractionalPrecisionInsteadOfRawText() {
        assertFalse(
            TimestampUtils.isNewer(
                "2026-07-31T12:00:00.10Z",
                "2026-07-31T12:00:00.9Z"
            )
        )
        assertTrue(
            TimestampUtils.isNewer(
                "2026-07-31T12:00:00.9Z",
                "2026-07-31T12:00:00.10Z"
            )
        )
    }

    @Test
    fun treatsMissingReferenceAsOlder() {
        assertTrue(TimestampUtils.isNewer("2026-07-31T12:00:00Z", null))
        assertTrue(TimestampUtils.isNewer("2026-07-31T12:00:00Z", "garbage"))
        assertFalse(TimestampUtils.isNewer(null, "2026-07-31T12:00:00Z"))
        assertFalse(TimestampUtils.isNewer("garbage", "2026-07-31T12:00:00Z"))
    }

    @Test
    fun equalInstantsAcrossFormatsAreNotNewer() {
        assertFalse(
            TimestampUtils.isNewer(
                "2026-07-31T12:00:00.000Z",
                "2026-07-31T12:00:00Z"
            )
        )
    }

    @Test
    fun parsesNumericTimezoneOffsets() {
        assertFalse(
            TimestampUtils.isNewer(
                "2026-07-31T14:00:00+02:00",
                "2026-07-31T12:00:00Z"
            )
        )
        assertTrue(
            TimestampUtils.isNewer(
                "2026-07-31T14:00:01+02:00",
                "2026-07-31T12:00:00Z"
            )
        )
    }
}
