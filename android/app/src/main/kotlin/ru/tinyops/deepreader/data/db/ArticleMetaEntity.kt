package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Library listing row mirroring the server article metadata.
 *
 * [urlHash], [updatedAt] and [rawResponse] are maintained locally: the first
 * two support local deduplication and modification ordering in standalone mode,
 * and the third keeps the truncated provider output for offline inspection of
 * failed enrichments.
 */
@Entity(
    tableName = "articles_meta",
    indices = [
        Index(value = ["status"]),
        Index(value = ["created_at"]),
        Index(value = ["url_hash"])
    ]
)
data class ArticleMetaEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "source_url") val sourceUrl: String,
    val title: String,
    val author: String,
    @ColumnInfo(name = "source_domain") val sourceDomain: String,
    @ColumnInfo(name = "source_type") val sourceType: String,
    val status: String,
    val pinned: Boolean,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "enriched_at") val enrichedAt: String?,
    @ColumnInfo(name = "enrichment_version") val enrichmentVersion: Int,
    @ColumnInfo(name = "token_count") val tokenCount: Int,
    @ColumnInfo(name = "enrichment_coverage") val enrichmentCoverage: Double,
    val summary: String,
    @ColumnInfo(name = "llm_model") val llmModel: String,
    @ColumnInfo(name = "progress_stage") val progressStage: String,
    val error: String,
    @ColumnInfo(name = "public_url") val publicUrl: String,
    @ColumnInfo(name = "url_hash", defaultValue = "''") val urlHash: String = "",
    @ColumnInfo(name = "updated_at", defaultValue = "''") val updatedAt: String = "",
    @ColumnInfo(name = "raw_response", defaultValue = "''") val rawResponse: String = "",
    @ColumnInfo(name = "retry_stage", defaultValue = "''") val retryStage: String = "",
    /** Local-only routing marker, see [LocalPipelineMode]. */
    @ColumnInfo(name = "local_pipeline", defaultValue = "''") val localPipeline: String = ""
)
