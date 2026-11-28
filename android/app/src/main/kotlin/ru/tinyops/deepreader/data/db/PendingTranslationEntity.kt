package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A saved word or phrase waiting for an on-device translation.
 *
 * [entryKey] matches the vocabulary aggregate key, so a queued translation maps
 * back to its saved entry. A unique index keeps repeated saves from stacking up.
 */
@Entity(
    tableName = "pending_translations",
    indices = [Index(value = ["entry_key"], unique = true)]
)
data class PendingTranslationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "entry_key") val entryKey: String,
    val kind: String,
    val surface: String,
    val lemma: String,
    val context: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(defaultValue = "0") val attempts: Int = 0
)
