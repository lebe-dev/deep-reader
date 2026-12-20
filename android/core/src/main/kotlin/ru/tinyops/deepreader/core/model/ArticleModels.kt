package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.tinyops.deepreader.core.serialization.DifficultWordListSerializer
import ru.tinyops.deepreader.core.serialization.GlossaryEntryListSerializer
import ru.tinyops.deepreader.core.serialization.IntListSerializer
import ru.tinyops.deepreader.core.serialization.PhraseListSerializer
import ru.tinyops.deepreader.core.serialization.SentenceTranslationListSerializer
import ru.tinyops.deepreader.core.serialization.TokenListSerializer

/** A token produced by the server tokenizer. */
@Serializable
data class Token(
    val index: Int,
    val text: String,
    /** Start byte offset in the UTF-8 encoded original text. */
    val start: Int,
    /** End byte offset, exclusive, in the UTF-8 encoded original text. */
    val end: Int,
    /**
     * Dictionary form of [text]. The server omits it when it equals the
     * lowercased text, so read it through [lemmaOf].
     */
    val lemma: String? = null
)

/** Resolves the lemma the server implies when it omits the field. */
fun lemmaOf(token: Token): String = token.lemma?.takeIf { it.isNotBlank() } ?: lowercaseCodePoints(token.text)

private fun lowercaseCodePoints(input: String): String {
    val out = StringBuilder(input.length)
    var index = 0
    while (index < input.length) {
        val codePoint = input.codePointAt(index)
        out.appendCodePoint(Character.toLowerCase(codePoint))
        index += Character.charCount(codePoint)
    }
    return out.toString()
}

/** Library listing projection of an article. */
@Serializable
data class ArticleMeta(
    val id: String,
    @SerialName("source_url") val sourceUrl: String,
    val title: String,
    val author: String,
    @SerialName("source_domain") val sourceDomain: String,
    @SerialName("source_type") val sourceType: String = SourceType.ARTICLE,
    val status: String,
    val pinned: Boolean,
    @SerialName("created_at") val createdAt: String,
    /** Omitted until the article is enriched. */
    @SerialName("enriched_at") val enrichedAt: String? = null,
    @SerialName("enrichment_version") val enrichmentVersion: Int,
    @SerialName("token_count") val tokenCount: Int,
    @SerialName("enrichment_coverage") val enrichmentCoverage: Double,
    val summary: String = "",
    @SerialName("llm_model") val llmModel: String = "",
    @SerialName("progress_stage") val progressStage: String = "",
    @SerialName("public_url") val publicUrl: String = ""
)

/** A word above the user's level with its contextual translation. */
@Serializable
data class DifficultWord(
    @SerialName("token_index") val tokenIndex: Int,
    val lemma: String,
    val translation: String,
    @SerialName("cefr_level") val cefrLevel: String,
    /** Empty for model translations; [TranslationSource.GLOSSARY] or [TranslationSource.VOCAB] otherwise. */
    val source: String = ""
)

/** An idiom, phrasal verb, or domain term spanning an inclusive token range. */
@Serializable
data class Phrase(
    @SerialName("start_index") val startIndex: Int,
    @SerialName("end_index") val endIndex: Int,
    val type: String,
    val text: String,
    val translation: String
)

/** A full-sentence translation spanning an inclusive token range. */
@Serializable
data class SentenceTranslation(
    @SerialName("start_index") val startIndex: Int,
    @SerialName("end_index") val endIndex: Int,
    val translation: String
)

/** A domain term with a definition rather than a plain translation. */
@Serializable
data class GlossaryEntry(
    val term: String,
    val definition: String
)

/** The structured LLM annotation layer of an article. */
@Serializable
data class Enrichment(
    @Serializable(with = DifficultWordListSerializer::class)
    @SerialName("difficult_words")
    val difficultWords: List<DifficultWord> = emptyList(),
    @Serializable(with = PhraseListSerializer::class)
    val phrases: List<Phrase> = emptyList(),
    @Serializable(with = SentenceTranslationListSerializer::class)
    val sentences: List<SentenceTranslation> = emptyList(),
    @Serializable(with = GlossaryEntryListSerializer::class)
    val glossary: List<GlossaryEntry> = emptyList()
)

/** Full enriched article payload. */
@Serializable
data class ArticlePayload(
    val id: String,
    val status: String,
    val title: String,
    val author: String,
    val lang: String,
    @SerialName("original_text") val originalText: String,
    @Serializable(with = TokenListSerializer::class)
    val tokens: List<Token>,
    @SerialName("content_format") val contentFormat: String = ContentFormat.PLAIN,
    @SerialName("source_type") val sourceType: String = SourceType.ARTICLE,
    val summary: String = "",
    /** Null while the article is not enriched; a 409 response carries the live status. */
    val enrichment: Enrichment? = null,
    @SerialName("enrichment_version") val enrichmentVersion: Int,
    @SerialName("enrichment_coverage") val enrichmentCoverage: Double,
    @SerialName("llm_model") val llmModel: String = "",
    @SerialName("progress_stage") val progressStage: String = ""
)

/** Reading progress for one article, merged last-writer-wins on [updatedAt]. */
@Serializable
data class Progress(
    @SerialName("article_id") val articleId: String,
    val position: Int,
    @SerialName("is_read") val isRead: Boolean,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("read_boundary") val readBoundary: Int? = null
) {
    companion object {
        const val CLEARED_BOUNDARY = -1
    }
}

/** The comment branches folded in one article. */
@Serializable
data class ThreadCollapse(
    @SerialName("article_id") val articleId: String,
    @Serializable(with = IntListSerializer::class)
    val collapsed: List<Int> = emptyList(),
    @SerialName("updated_at") val updatedAt: String
)

/** POST /api/articles body for an article fetched from a URL. */
@Serializable
data class AddArticleRequest(
    val url: String,
    val text: String = "",
    val title: String = ""
)

/** POST /api/articles body for pasted text. */
@Serializable
data class AddTextRequest(
    val text: String,
    val title: String = "",
    val url: String = "",
    val author: String = "",
    @SerialName("source_type") val sourceType: String = ""
)

/** Response of the article create and retry endpoints. */
@Serializable
data class AddArticleResponse(
    val id: String,
    val status: String
)

/** POST /api/articles/extract body: ask the server to fetch one page. */
@Serializable
data class ExtractArticleRequest(
    val url: String
)

/**
 * Content the server fetched without storing it.
 *
 * The text is the extractor output before entity decoding, normalization, and
 * tokenization; the caller applies those steps locally.
 */
@Serializable
data class ExtractArticleResponse(
    @SerialName("canonical_url") val canonicalUrl: String = "",
    val title: String = "",
    val author: String = "",
    @SerialName("source_domain") val sourceDomain: String = "",
    val lang: String = "",
    val text: String = "",
    @SerialName("source_type") val sourceType: String = SourceType.ARTICLE,
    @SerialName("content_format") val contentFormat: String = ContentFormat.PLAIN
)

/**
 * POST /api/articles/import body: an article the client already extracted and
 * optionally enriched.
 *
 * A new row is answered 201, a deduplication hit 200, and both carry the stored
 * meta. [createdAt] and [enrichedAt] are RFC3339 timestamps preserved from the
 * client library; they are left out when empty.
 */
@Serializable
data class ImportArticleRequest(
    /** Optional client ULID, so a local row keeps its id server-side. */
    val id: String = "",
    @SerialName("source_url") val sourceUrl: String = "",
    val title: String = "",
    val author: String = "",
    val lang: String = "",
    @SerialName("source_domain") val sourceDomain: String = "",
    @SerialName("source_type") val sourceType: String = SourceType.ARTICLE,
    @SerialName("content_format") val contentFormat: String = ContentFormat.PLAIN,
    @SerialName("original_text") val originalText: String,
    /** Byte offsets point into [originalText], so the text travels verbatim. */
    val tokens: List<Token>,
    /** Presence stores the server row as enriched; absence leaves it to the server. */
    val enrichment: Enrichment? = null,
    /** Ask the server to normalize imported fetched text before enriching it. */
    val normalize: Boolean = false,
    @SerialName("enrichment_version") val enrichmentVersion: Int = 0,
    @SerialName("enrichment_coverage") val enrichmentCoverage: Double = 0.0,
    val summary: String = "",
    @SerialName("llm_model") val llmModel: String = "",
    val pinned: Boolean = false,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("enriched_at") val enrichedAt: String? = null
)

/** POST /api/articles/:id/reenrich body. */
@Serializable
data class ReEnrichRequest(
    val mode: String
)

/** PUT /api/articles/:id/pin body. */
@Serializable
data class PinRequest(
    val pinned: Boolean
)

/** GET /api/articles/:id/raw response. */
@Serializable
data class RawResponse(
    val id: String,
    val status: String,
    val error: String = "",
    val raw: String
)
