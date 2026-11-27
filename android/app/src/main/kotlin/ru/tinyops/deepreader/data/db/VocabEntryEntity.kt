package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One vocabulary aggregate row.
 *
 * Deleted entries travel as explicit tombstones on the wire and are removed
 * from this table, so no tombstone flag is stored.
 */
@Entity(
    tableName = "vocab_entries",
    indices = [
        Index(value = ["kind"]),
        Index(value = ["last_seen"]),
        Index(value = ["count"])
    ]
)
data class VocabEntryEntity(
    @PrimaryKey @ColumnInfo(name = "entry_key") val entryKey: String,
    val kind: String,
    val lemma: String,
    @ColumnInfo(name = "target_lang") val targetLang: String,
    @ColumnInfo(name = "surface_forms_json") val surfaceForms: List<String>,
    val count: Int,
    @ColumnInfo(name = "first_seen") val firstSeen: String,
    @ColumnInfo(name = "last_seen") val lastSeen: String,
    @ColumnInfo(name = "latest_translation") val latestTranslation: String,
    @ColumnInfo(name = "latest_cefr_level") val latestCefrLevel: String?,
    @ColumnInfo(name = "latest_phrase_type") val latestPhraseType: String?,
    @ColumnInfo(name = "latest_context") val latestContext: String,
    @ColumnInfo(name = "latest_article_id") val latestArticleId: String,
    @ColumnInfo(name = "latest_article_title") val latestArticleTitle: String,
    @ColumnInfo(name = "latest_source") val latestSource: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: String
)
