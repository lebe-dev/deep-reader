package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.Token

/**
 * Cached full article body.
 *
 * [syncedUpdatedAt] records the timestamp the payload was fetched for, so a
 * re-enrichment that keeps [enrichmentVersion] but bumps the article timestamp
 * still invalidates the cache.
 */
@Entity(tableName = "articles_payload")
data class ArticlePayloadEntity(
    @PrimaryKey val id: String,
    val status: String,
    val title: String,
    val author: String,
    val lang: String,
    @ColumnInfo(name = "original_text") val originalText: String,
    @ColumnInfo(name = "content_format") val contentFormat: String,
    @ColumnInfo(name = "source_type") val sourceType: String,
    val summary: String,
    @ColumnInfo(name = "tokens_json") val tokens: List<Token>,
    @ColumnInfo(name = "enrichment_json") val enrichment: Enrichment?,
    @ColumnInfo(name = "enrichment_version") val enrichmentVersion: Int,
    @ColumnInfo(name = "enrichment_coverage") val enrichmentCoverage: Double,
    @ColumnInfo(name = "llm_model") val llmModel: String,
    @ColumnInfo(name = "progress_stage") val progressStage: String,
    @ColumnInfo(name = "synced_updated_at") val syncedUpdatedAt: String,
    @ColumnInfo(name = "completed_spans_json", defaultValue = "''") val completedSpansJson: String = ""
)
