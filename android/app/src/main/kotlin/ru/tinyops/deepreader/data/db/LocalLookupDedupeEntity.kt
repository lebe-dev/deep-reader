package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * One counted lookup in standalone mode.
 *
 * The composite key makes repeated taps on the same span idempotent, matching
 * the unique lookup rule the backend applies.
 */
@Entity(tableName = "local_lookup_dedupe", primaryKeys = ["article_id", "kind", "span_start"])
data class LocalLookupDedupeEntity(
    @ColumnInfo(name = "article_id") val articleId: String,
    val kind: String,
    @ColumnInfo(name = "span_start") val spanStart: Int
)
