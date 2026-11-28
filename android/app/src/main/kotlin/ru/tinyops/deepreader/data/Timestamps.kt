package ru.tinyops.deepreader.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** ISO-8601 instant for locally created rows, matching the wire timestamp format. */
internal fun nowIsoTimestamp(): String = Instant.now().toString()

/** Today as a `YYYY-MM-DD` UTC date, the key of the daily extraction counters. */
internal fun todayUtcDay(): String = LocalDate.now(ZoneOffset.UTC).toString()
