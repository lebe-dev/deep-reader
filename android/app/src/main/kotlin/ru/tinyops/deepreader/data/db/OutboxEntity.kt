package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Queued offline write discriminator.
 *
 * [wireName] matches the names the sync engine uses, and is the stored column
 * value so the table stays readable.
 */
enum class OutboxKind(val wireName: String) {
    LOOKUP("lookup"),
    PROGRESS("progress"),
    COLLAPSE("collapse"),
    CHAT("chat"),
    SETTINGS("settings"),
    ADD_ARTICLE("add_article"),
    ADD_TEXT("add_text"),
    IMPORT_ARTICLE("import_article"),
    DELETE_ARTICLE("delete_article"),
    RETRY("retry"),
    REENRICH("reenrich"),
    PIN("pin"),
    MANUAL_LOOKUP("manual_lookup"),
    VOCAB_DELETE("vocab_delete"),
    UNKNOWN("unknown")
    ;

    companion object {
        /** Resolves a stored value, mapping unrecognized kinds to [UNKNOWN] so drain can drop them safely. */
        fun fromWireName(value: String): OutboxKind = entries.firstOrNull { it.wireName == value } ?: UNKNOWN
    }
}

/**
 * A queued mutation.
 *
 * [id] is auto-generated and preserves enqueue order, which is the drain order.
 * [payloadJson] holds the kind-specific body documented in [OutboxPayloads].
 */
@Entity(tableName = "outbox", indices = [Index(value = ["kind"])])
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: OutboxKind,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "created_at") val createdAt: String
)
