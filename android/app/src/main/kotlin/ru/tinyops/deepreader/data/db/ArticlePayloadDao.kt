package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ru.tinyops.deepreader.core.model.ArticleStatus

/** Cached article bodies. */
@Dao
abstract class ArticlePayloadDao {
    private val converters = StorageTypeConverters()

    fun observeById(id: String): Flow<ArticlePayloadEntity?> =
        observePayloadId(id).map { cachedId -> cachedId?.let { getById(it) } }

    @Query("SELECT id FROM articles_payload WHERE id = :id")
    protected abstract fun observePayloadId(id: String): Flow<String?>

    @Transaction
    open suspend fun getById(id: String): ArticlePayloadEntity? {
        val header = getPayloadHeader(id) ?: return null
        val chunks = getPayloadChunks(id, PAYLOAD_CHUNK_BYTES)
        return header.copy(
            originalText = chunks.decode { it.originalText }.orEmpty(),
            summary = chunks.decode { it.summary }.orEmpty(),
            tokens = checkNotNull(converters.decodeTokens(chunks.decode { it.tokens })),
            enrichment = converters.decodeEnrichment(chunks.decode { it.enrichment }),
            completedSpansJson = chunks.decode { it.completedSpans }.orEmpty()
        )
    }

    @Query(
        """
        SELECT id, status, title, author, lang, '' AS original_text, content_format, source_type,
               '' AS summary, '[]' AS tokens_json, NULL AS enrichment_json,
               enrichment_version, enrichment_coverage, llm_model, progress_stage, synced_updated_at,
               '' AS completed_spans_json
        FROM articles_payload WHERE id = :id
        """
    )
    protected abstract suspend fun getPayloadHeader(id: String): ArticlePayloadEntity?

    // Slice in bytes to bound each cursor row. Decode only after rejoining UTF-8 sequences.
    @Query(
        """
        WITH RECURSIVE payload AS (
            SELECT CAST(original_text AS BLOB) AS originalText, CAST(summary AS BLOB) AS summary,
                   CAST(tokens_json AS BLOB) AS tokens, CAST(enrichment_json AS BLOB) AS enrichment,
                   CAST(completed_spans_json AS BLOB) AS completedSpans
            FROM articles_payload WHERE id = :id
        ), offsets(pos, size) AS (
            SELECT 1, MAX(length(originalText), length(summary), length(tokens),
                          IFNULL(length(enrichment), 0), length(completedSpans))
            FROM payload
            UNION ALL
            SELECT pos + :chunkBytes, size FROM offsets WHERE pos + :chunkBytes <= size
        )
        SELECT substr(originalText, pos, :chunkBytes) AS originalText,
               substr(summary, pos, :chunkBytes) AS summary, substr(tokens, pos, :chunkBytes) AS tokens,
               substr(enrichment, pos, :chunkBytes) AS enrichment,
               substr(completedSpans, pos, :chunkBytes) AS completedSpans
        FROM offsets CROSS JOIN payload ORDER BY pos
        """
    )
    protected abstract suspend fun getPayloadChunks(id: String, chunkBytes: Int): List<PayloadChunk>

    protected class PayloadChunk(
        val originalText: ByteArray?,
        val summary: ByteArray?,
        val tokens: ByteArray?,
        val enrichment: ByteArray?,
        val completedSpans: ByteArray?
    )

    private fun List<PayloadChunk>.decode(column: (PayloadChunk) -> ByteArray?): String? {
        val first = column(first()) ?: return null
        if (size == 1) return first.decodeToString()
        val bytes = ByteArrayOutputStream()
        for (chunk in this) {
            val part = column(chunk)
            if (part == null || part.isEmpty()) break
            bytes.write(part)
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    /** Ids with a cached body, used to mark library rows that are readable offline. */
    @Query("SELECT id FROM articles_payload")
    abstract fun observeCachedIds(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM articles_payload")
    abstract suspend fun count(): Int

    /** Idempotent, so a payload re-fetched at the inclusive cursor boundary is a no-op. */
    @Upsert
    abstract suspend fun upsert(payload: ArticlePayloadEntity)

    /**
     * Ids of articles whose cached payload must be fetched again.
     *
     * A payload is stale when it is absent, was built for a different enrichment
     * version, or was synced for a different article timestamp. The article
     * timestamp stands in for the missing metadata column and is compared
     * against [ArticlePayloadEntity.syncedUpdatedAt].
     */
    @Query(
        "SELECT m.id FROM articles_meta AS m LEFT JOIN articles_payload AS p ON p.id = m.id " +
            "WHERE m.status = :status AND (p.id IS NULL " +
            "OR p.enrichment_version != m.enrichment_version " +
            "OR IFNULL(p.synced_updated_at, '') != IFNULL(m.enriched_at, ''))"
    )
    abstract suspend fun stalePayloadIds(status: String = ArticleStatus.ENRICHED): List<String>

    private companion object {
        const val PAYLOAD_CHUNK_BYTES = 64 * 1024
    }
}
