package ru.tinyops.deepreader.data

import java.time.Instant

/** ISO-8601 instant for locally created rows, matching the wire timestamp format. */
internal fun nowIsoTimestamp(): String = Instant.now().toString()
