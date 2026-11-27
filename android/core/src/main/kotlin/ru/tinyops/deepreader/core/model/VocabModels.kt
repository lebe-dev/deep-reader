package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.tinyops.deepreader.core.serialization.StringListSerializer

/** One recorded translation lookup. */
@Serializable
data class LookupEvent(
    val id: String,
    @SerialName("entry_key") val entryKey: String,
    val kind: String,
    @SerialName("article_id") val articleId: String,
    @SerialName("article_title") val articleTitle: String,
    @SerialName("span_start") val spanStart: Int,
    @SerialName("span_end") val spanEnd: Int,
    val surface: String,
    val lemma: String,
    val translation: String,
    @SerialName("cefr_level") val cefrLevel: String? = null,
    @SerialName("phrase_type") val phraseType: String? = null,
    val context: String,
    /** [LookupSource.TAP] or [LookupSource.MANUAL]; empty is read as tap. */
    val source: String? = null,
    @SerialName("occurred_at") val occurredAt: String
)

/** Aggregate of every lookup event sharing an entry key. */
@Serializable
data class VocabEntry(
    @SerialName("entry_key") val entryKey: String,
    val kind: String,
    val lemma: String,
    @SerialName("target_lang") val targetLang: String,
    @Serializable(with = StringListSerializer::class)
    @SerialName("surface_forms")
    val surfaceForms: List<String>,
    val count: Int,
    @SerialName("first_seen") val firstSeen: String,
    @SerialName("last_seen") val lastSeen: String,
    @SerialName("latest_translation") val latestTranslation: String,
    @SerialName("latest_cefr_level") val latestCefrLevel: String? = null,
    @SerialName("latest_phrase_type") val latestPhraseType: String? = null,
    @SerialName("latest_context") val latestContext: String,
    @SerialName("latest_article_id") val latestArticleId: String,
    @SerialName("latest_article_title") val latestArticleTitle: String,
    @SerialName("latest_source") val latestSource: String? = null,
    /** Tombstone; non-null means the entry was deleted. */
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String
)

/** POST /api/lookups body, at most [RequestLimits.MAX_LOOKUP_BATCH] events. */
@Serializable
data class LookupBatchRequest(
    val events: List<LookupEvent>
)

/** Response of POST /api/lookups. */
@Serializable
data class LookupBatchResponse(
    val accepted: Int
)

/** POST /api/vocab/delete body. */
@Serializable
data class VocabDeleteRequest(
    @SerialName("entry_key") val entryKey: String
)

/** POST /api/translate body. */
@Serializable
data class TranslateRequest(
    val kind: String,
    val text: String,
    val lemma: String,
    val context: String
)

/** POST /api/translate response. */
@Serializable
data class TranslateResponse(
    val translation: String,
    @SerialName("cefr_level") val cefrLevel: String? = null,
    @SerialName("phrase_type") val phraseType: String? = null
)
