package ru.tinyops.deepreader.core.export

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.reader.isHttpUrl

private const val SCHEMA = "deep-reader/article"
private const val SCHEMA_VERSION = 1

private val ExportJson = Json {
    prettyPrint = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * The article as a Markdown document: title, author/source byline, then the
 * original text. Plain-text articles stay plain; they are still valid Markdown.
 */
fun articleMarkdown(meta: ArticleMeta?, payload: ArticlePayload): String {
    val blocks = mutableListOf<String>()
    val title = meta?.title.orEmpty().trim()
    if (title.isNotEmpty()) blocks += "# $title"
    val byline = articleByline(meta)
    if (byline.isNotEmpty()) blocks += "> $byline"
    val body = payload.originalText.trim()
    if (body.isNotEmpty()) blocks += body
    return blocks.joinToString("\n\n") + "\n"
}

/**
 * A self-contained JSON bundle for an agent: article metadata, the Markdown
 * body, the full enrichment (including the glossary), and the reading state.
 */
fun articleAgentJson(meta: ArticleMeta?, payload: ArticlePayload, progress: Progress?): String =
    ExportJson.encodeToString(buildExport(meta, payload, progress))

/** Author and source domain as one Markdown-safe line, or an empty string. */
private fun articleByline(meta: ArticleMeta?): String {
    val author = meta?.author.orEmpty().trim()
    val domain = meta?.sourceDomain.orEmpty().trim()
    val url = meta?.sourceUrl.orEmpty().trim()
    val source = sourceLink(domain, url)
    return listOf(author, source).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** The source as a link when it is http(s), else its bare domain. */
private fun sourceLink(domain: String, url: String): String = when {
    !isHttpUrl(url) -> domain
    domain.isEmpty() -> url
    else -> "[$domain]($url)"
}

private fun buildExport(meta: ArticleMeta?, payload: ArticlePayload, progress: Progress?): AgentExport = AgentExport(
    article = AgentArticle(
        id = meta?.id ?: payload.id,
        title = meta?.title.orEmpty(),
        author = meta?.author.orEmpty(),
        sourceUrl = meta?.sourceUrl.orEmpty(),
        sourceDomain = meta?.sourceDomain.orEmpty(),
        language = payload.lang,
        sourceType = payload.sourceType.ifBlank { meta?.sourceType ?: SourceType.ARTICLE },
        contentFormat = payload.contentFormat.ifBlank { ContentFormat.PLAIN },
        status = payload.status.ifBlank { meta?.status.orEmpty() },
        summary = payload.summary.ifBlank { meta?.summary.orEmpty() },
        llmModel = payload.llmModel.ifBlank { meta?.llmModel.orEmpty() },
        createdAt = meta?.createdAt.orEmpty(),
        enrichedAt = meta?.enrichedAt?.takeIf { it.isNotBlank() },
        tokenCount = meta?.tokenCount ?: payload.tokens.size,
        enrichmentCoverage = payload.enrichmentCoverage
    ),
    content = AgentContent(markdown = payload.originalText),
    enrichment = payload.enrichment ?: Enrichment(),
    reading = progress?.let { AgentReading(position = it.position, isRead = it.isRead) }
)

@Serializable
private data class AgentExport(
    val schema: String = SCHEMA,
    @SerialName("schema_version") val schemaVersion: Int = SCHEMA_VERSION,
    val article: AgentArticle,
    val content: AgentContent,
    val enrichment: Enrichment,
    val reading: AgentReading? = null
)

@Serializable
private data class AgentArticle(
    val id: String,
    val title: String,
    val author: String,
    @SerialName("source_url") val sourceUrl: String,
    @SerialName("source_domain") val sourceDomain: String,
    val language: String,
    @SerialName("source_type") val sourceType: String,
    @SerialName("content_format") val contentFormat: String,
    val status: String,
    val summary: String,
    @SerialName("llm_model") val llmModel: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("enriched_at") val enrichedAt: String? = null,
    @SerialName("token_count") val tokenCount: Int,
    @SerialName("enrichment_coverage") val enrichmentCoverage: Double
)

@Serializable
private data class AgentContent(val markdown: String)

@Serializable
private data class AgentReading(
    val position: Int,
    @SerialName("is_read") val isRead: Boolean
)
