@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.data.db

import ru.tinyops.deepreader.core.model.ArticleChat
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.model.VocabEntry

/** Converts between stored rows and the shared wire models. */

fun ArticleMetaEntity.toModel(): ArticleMeta = ArticleMeta(
    id = id,
    sourceUrl = sourceUrl,
    title = title,
    author = author,
    sourceDomain = sourceDomain,
    sourceType = sourceType,
    status = status,
    pinned = pinned,
    createdAt = createdAt,
    enrichedAt = enrichedAt,
    enrichmentVersion = enrichmentVersion,
    tokenCount = tokenCount,
    enrichmentCoverage = enrichmentCoverage,
    summary = summary,
    llmModel = llmModel,
    progressStage = progressStage,
    publicUrl = publicUrl
)

/**
 * Builds a row from the wire model.
 *
 * The wire model carries no local-only detail, so [error], [urlHash],
 * [updatedAt] and [rawResponse] are supplied by the caller that owns them.
 */
fun ArticleMeta.toEntity(
    error: String = "",
    urlHash: String = "",
    updatedAt: String = "",
    rawResponse: String = "",
    retryStage: String = "",
    localPipeline: String = ""
): ArticleMetaEntity = ArticleMetaEntity(
    id = id,
    sourceUrl = sourceUrl,
    title = title,
    author = author,
    sourceDomain = sourceDomain,
    sourceType = sourceType,
    status = status,
    pinned = pinned,
    createdAt = createdAt,
    enrichedAt = enrichedAt,
    enrichmentVersion = enrichmentVersion,
    tokenCount = tokenCount,
    enrichmentCoverage = enrichmentCoverage,
    summary = summary,
    llmModel = llmModel,
    progressStage = progressStage,
    error = error,
    publicUrl = publicUrl,
    urlHash = urlHash,
    updatedAt = updatedAt,
    rawResponse = rawResponse,
    retryStage = retryStage,
    localPipeline = localPipeline
)

fun ArticlePayloadEntity.toModel(): ArticlePayload = ArticlePayload(
    id = id,
    status = status,
    title = title,
    author = author,
    lang = lang,
    originalText = originalText,
    tokens = tokens,
    contentFormat = contentFormat,
    sourceType = sourceType,
    summary = summary,
    enrichment = enrichment,
    enrichmentVersion = enrichmentVersion,
    enrichmentCoverage = enrichmentCoverage,
    llmModel = llmModel,
    progressStage = progressStage
)

/**
 * Builds a cached payload row.
 *
 * [syncedUpdatedAt] is the article timestamp the payload was fetched for; it
 * feeds the cache freshness check, see [ArticlePayloadDao.stalePayloadIds].
 */
fun ArticlePayload.toEntity(syncedUpdatedAt: String): ArticlePayloadEntity = ArticlePayloadEntity(
    id = id,
    status = status,
    title = title,
    author = author,
    lang = lang,
    originalText = originalText,
    tokens = tokens,
    contentFormat = contentFormat,
    sourceType = sourceType,
    summary = summary,
    enrichment = enrichment,
    enrichmentVersion = enrichmentVersion,
    enrichmentCoverage = enrichmentCoverage,
    llmModel = llmModel,
    progressStage = progressStage,
    syncedUpdatedAt = syncedUpdatedAt
)

fun ProgressEntity.toModel(): Progress = Progress(
    articleId = articleId,
    position = position,
    isRead = isRead,
    updatedAt = updatedAt,
    readBoundary = readBoundary
)

fun Progress.toEntity(): ProgressEntity = ProgressEntity(
    articleId = articleId,
    position = position,
    isRead = isRead,
    updatedAt = updatedAt,
    readBoundary = readBoundary
)

fun ThreadCollapseEntity.toModel(): ThreadCollapse = ThreadCollapse(
    articleId = articleId,
    collapsed = collapsed,
    updatedAt = updatedAt
)

fun ThreadCollapse.toEntity(): ThreadCollapseEntity = ThreadCollapseEntity(
    articleId = articleId,
    collapsed = collapsed,
    updatedAt = updatedAt
)

fun ArticleChatEntity.toModel(): ArticleChat = ArticleChat(
    articleId = articleId,
    messages = messages,
    updatedAt = updatedAt
)

fun ArticleChat.toEntity(): ArticleChatEntity = ArticleChatEntity(
    articleId = articleId,
    messages = messages,
    updatedAt = updatedAt
)

fun VocabEntryEntity.toModel(): VocabEntry = VocabEntry(
    entryKey = entryKey,
    kind = kind,
    lemma = lemma,
    targetLang = targetLang,
    surfaceForms = surfaceForms,
    count = count,
    firstSeen = firstSeen,
    lastSeen = lastSeen,
    latestTranslation = latestTranslation,
    latestCefrLevel = latestCefrLevel,
    latestPhraseType = latestPhraseType,
    latestContext = latestContext,
    latestArticleId = latestArticleId,
    latestArticleTitle = latestArticleTitle,
    latestSource = latestSource,
    updatedAt = updatedAt
)

/** Builds a row from the wire model. Tombstones are applied by the caller. */
fun VocabEntry.toEntity(): VocabEntryEntity = VocabEntryEntity(
    entryKey = entryKey,
    kind = kind,
    lemma = lemma,
    targetLang = targetLang,
    surfaceForms = surfaceForms,
    count = count,
    firstSeen = firstSeen,
    lastSeen = lastSeen,
    latestTranslation = latestTranslation,
    latestCefrLevel = latestCefrLevel,
    latestPhraseType = latestPhraseType,
    latestContext = latestContext,
    latestArticleId = latestArticleId,
    latestArticleTitle = latestArticleTitle,
    latestSource = latestSource,
    updatedAt = updatedAt
)
