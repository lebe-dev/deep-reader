package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Non-secret metadata for a model provider profile used in standalone mode.
 *
 * The API key stays in the encrypted secret store; [hasKey] and [keyPreview]
 * describe it so the settings UI can list providers without decrypting.
 */
@Entity(tableName = "local_providers")
data class LocalProviderEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "base_url") val baseUrl: String,
    val model: String,
    @ColumnInfo(name = "is_active", defaultValue = "0") val isActive: Boolean = false,
    @ColumnInfo(name = "force_json_object", defaultValue = "0") val forceJsonObject: Boolean = false,
    @ColumnInfo(name = "reasoning_effort", defaultValue = "'medium'") val reasoningEffort: String = "medium",
    @ColumnInfo(name = "has_key", defaultValue = "0") val hasKey: Boolean = false,
    @ColumnInfo(name = "key_preview", defaultValue = "''") val keyPreview: String = "",
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String
)
