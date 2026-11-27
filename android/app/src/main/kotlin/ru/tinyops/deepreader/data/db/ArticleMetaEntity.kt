package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Library listing row mirroring the server article metadata.
 *
 * The wire model carries no article modification time, so freshness of a cached
 * payload is tracked through [enrichedAt], [enrichmentVersion] and [status]
 * instead of a dedicated timestamp column.
 */
@Entity(
    tableName = "articles_meta",
    indices = [
        Index(value = ["status"]),
        Index(value = ["created_at"])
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
    @ColumnInfo(name = "public_url") val publicUrl: String
)
