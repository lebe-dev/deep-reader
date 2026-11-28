package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Daily counter for the external Markdown extraction budget.
 *
 * [dayUtc] is a `YYYY-MM-DD` UTC date and [unitsUsed] counts requests spent on
 * that day, so the standalone pipeline can respect the same daily limit as the
 * backend.
 */
@Entity(tableName = "markdown_usage")
data class MarkdownUsageEntity(
    @PrimaryKey @ColumnInfo(name = "day_utc") val dayUtc: String,
    @ColumnInfo(name = "units_used", defaultValue = "0") val unitsUsed: Int = 0
)
